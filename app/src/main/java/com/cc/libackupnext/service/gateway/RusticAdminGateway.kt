package com.cc.libackupnext.service.gateway

import com.cc.libackupnext.data.BackupAccount
import com.cc.libackupnext.data.BackupAccountSummary
import com.cc.libackupnext.data.BackupDestination
import com.cc.libackupnext.data.SavedRepo
import com.cc.libackupnext.data.prefs.RepoPrefs
import com.cc.libackupnext.service.json.parseJson
import com.cc.libackupnext.service.json.toJsonText
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** Service-side account/destination administration and safe repository switching. */
internal class RusticAdminGateway(
    private val session: RusticSession,
    private val repoPrefs: RepoPrefs,
    private val taskLock: RepositoryTaskLock = RepositoryTaskLock.shared,
) : RepoAdmin {

    override fun accountSummaries(): List<BackupAccountSummary> = repoPrefs.accounts.map { account ->
        BackupAccountSummary(account.id, account.name,
            account.repos.count { !it.isRemote }, account.repos.count { it.isRemote })
    }

    override fun destinations(): List<BackupDestination> = repoPrefs.accounts.flatMap { account ->
        account.repos.map { repo ->
            BackupDestination(account.id, account.name, repo.location, repo.name,
                repo.address, repo.isRemote)
        }
    }

    override fun createAccount(name: String): Result<Unit> = guardedMutation {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "账户名称不能为空" }
        require(repoPrefs.accounts.none { it.name.equals(clean, ignoreCase = true) }) { "账户名称已存在" }
        check(repoPrefs.addAccount(BackupAccount(UUID.randomUUID().toString(), clean))) { "创建账户失败" }
    }

    override fun renameAccount(id: String, name: String): Result<Unit> = guardedMutation {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "账户名称不能为空" }
        val account = repoPrefs.accountById(id) ?: error("账户不存在")
        require(repoPrefs.accounts.none { it.id != id && it.name.equals(clean, ignoreCase = true) }) { "账户名称已存在" }
        check(repoPrefs.updateAccount(account.copy(name = clean))) { "重命名账户失败" }
    }

    override fun deleteAccount(id: String): Result<Unit> = guardedMutation {
        check(repoPrefs.removeAccount(id)) { "删除账户失败：账户不存在或不能删除最后一个账户" }
        Unit
    }

    override fun selectAccount(id: String): Boolean = runCatching {
        taskLock.mutate { repoPrefs.selectAccount(id) }
    }.getOrDefault(false)

    override suspend fun selectDestination(accountId: String, location: String): Result<Unit> {
        val lease = try { taskLock.configuration() } catch (e: CancellationException) { throw e } catch (e: Exception) { return Result.failure(e) }
        return lease.use {
            val repo = repoPrefs.accountById(accountId)?.repos?.firstOrNull { it.location == location }
                ?: return@use Result.failure(IllegalArgumentException("目标仓库不存在"))
            if (repo.location.isBlank() || repo.password.isBlank()) return@use Result.failure(IllegalStateException("仓库位置或密码为空"))
            val options = try {
                repo.remote?.let { remoteOptions(it).getOrThrow() } ?: RusticSession.EMPTY_REQUEST
            } catch (e: CancellationException) { throw e } catch (e: Exception) { return@use Result.failure(e) }
            val verified = try { verifyRepository(repo.location, repo.password, options, allowInit = false) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
            if (verified.isFailure) return@use verified
            lease.commit {
                check(repoPrefs.selectAccount(accountId)) { "账户不存在" }
                check(repoPrefs.selectRepository(location)) { "账户中不存在该仓库" }
                session.invalidateCredentials()
            }
            Result.success(Unit)
        }
    }

    override suspend fun initRepository(path: String, password: String, options: String, remote: com.cc.libackupnext.data.RemoteRepo?, switching: Boolean): Result<Unit> =
        configResult { lease ->
            require(path.isNotBlank()) { "请先选择仓库目录" }
            require(password.isNotBlank()) { "请先输入仓库密码" }
            val result = verifyRepository(path, password, options, allowInit = !switching)
            result.onSuccess {
                lease.commit { taskLock.mutate {
                    if (!switching) repoPrefs.addSavedRepo(SavedRepo.of(path, password, remote, remote?.name.orEmpty()))
                    repoPrefs.save(path, password, if (remote == null) options else RusticSession.EMPTY_REQUEST)
                    remote?.let(::syncRemoteRepos)
                    session.invalidateCredentials()
                } }
            }
            result
        }

    override suspend fun initRemoteRepository(repo: com.cc.libackupnext.data.RemoteRepo, password: String, switching: Boolean): Result<Unit> =
        configResult { lease ->
            if (!repo.protocol.isLocal) testConnection(repo).getOrElse { return@configResult Result.failure(it) }
            val options = remoteOptions(repo).getOrElse { return@configResult Result.failure(it) }
            require(password.isNotBlank()) { "请先输入仓库密码" }
            val result = verifyRepository(repo.location, password, options, !switching)
            result.onSuccess { lease.commit { taskLock.mutate {
                if (!switching) repoPrefs.addSavedRepo(SavedRepo.of(repo.location, password, repo, repo.name))
                repoPrefs.save(repo.location, password, if (repo.protocol.isLocal) options else RusticSession.EMPTY_REQUEST)
                syncRemoteRepos(repo)
                session.invalidateCredentials()
            } } }
            result
        }

    override suspend fun selectRepository(record: SavedRepo): Result<Unit> = configResult { lease ->
        if (record.location.isBlank() || record.password.isBlank()) return@configResult Result.failure(IllegalStateException("仓库位置或密码为空"))
        val options = record.remote?.let { remoteOptions(it).getOrElse { e -> return@configResult Result.failure(e) } } ?: RusticSession.EMPTY_REQUEST
        verifyRepository(record.location, record.password, options, false).onSuccess {
            lease.commit { taskLock.mutate {
                repoPrefs.save(record.location, record.password, if (record.remote == null) options else RusticSession.EMPTY_REQUEST)
                record.remote?.let(::syncRemoteRepos)
                session.invalidateCredentials()
            } }
        }
    }

    override suspend fun updateSavedRepo(old: SavedRepo, form: com.cc.libackupnext.data.RemoteRepo, password: String): Result<Unit> = configResult { lease ->
        val location = form.location
        if (location.isBlank()) return@configResult Result.failure(IllegalStateException("请先选择仓库目录"))
        if (password.isBlank()) return@configResult Result.failure(IllegalStateException("请先输入仓库密码"))
        val remote = form.takeIf { !it.protocol.isLocal }
        val options = remote?.let { remoteOptions(it).getOrElse { e -> return@configResult Result.failure(e) } } ?: RusticSession.EMPTY_REQUEST
        val current = repoPrefs.location == old.location
        verifyRepository(location, password, options, true).onSuccess {
            lease.commit { taskLock.mutate {
                repoPrefs.replaceSavedRepo(old.location, SavedRepo.of(location, password, remote, form.name))
                if (remote != null) syncRemoteRepos(remote)
                if (current) {
                    repoPrefs.save(location, password, if (remote == null) options else RusticSession.EMPTY_REQUEST)
                    session.invalidateCredentials()
                }
            } }
        }
    }

    override fun invalidateCredentials() = session.invalidateCredentials()
    override fun removeSavedRepo(location: String) { taskLock.mutate { repoPrefs.removeSavedRepo(location) } }
    override suspend fun testConnection(repo: com.cc.libackupnext.data.RemoteRepo): Result<Unit> = com.cc.libackupnext.service.rclone.RcloneClient.testRemoteConnection(repo).map { }

    private fun guardedMutation(block: () -> Unit): Result<Unit> = try { taskLock.mutate(block); Result.success(Unit) } catch (e: Exception) { Result.failure(e) }

    private suspend fun configResult(block: suspend (RepositoryTaskLock.Lease) -> Result<Unit>): Result<Unit> {
        val lease = try { taskLock.configuration() } catch (e: Exception) { return Result.failure(e) }
        return try { lease.use { block(it) } } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
    }

    private suspend fun verifyRepository(path: String, password: String, options: String, allowInit: Boolean): Result<Unit> {
        try {
            val layout = readLayout(path, options).getOrElse { return Result.failure(it) }
            val result = when (layout.state) {
                RepoLayoutState.EMPTY -> if (allowInit) openOrInit(path, password, options, true) else Result.failure(notARepository())
                RepoLayoutState.COMPLETE -> openOrInit(path, password, options, false)
                RepoLayoutState.INCOMPLETE -> Result.failure(incompleteRepository())
            }
            return result
        } finally {
            // Candidate init/open can alter root-side state even on failure; force next request to inject prefs truth.
            session.invalidateCredentials()
        }
    }

    private suspend fun openOrInit(path: String, password: String, options: String, forceInit: Boolean): Result<Unit> {
        val failure = parseRusticReply(session.binder().initRepo(path, password, options, forceInit))
        return if (failure == null) Result.success(Unit) else Result.failure(session.remote.backendFailure("initRepo", failure))
    }

    private suspend fun readLayout(path: String, options: String): Result<RepoLayout> = try {
        val request = com.cc.libackupnext.data.json.RepoLayoutRequest(path, runCatching { options.parseJson<Map<String, String>>() }.getOrDefault(emptyMap()))
        val response = session.binder().repoLayout(request.toJsonText()).parseJson<com.cc.libackupnext.data.json.RepoLayoutResponse>()
        if (response.ok) Result.success(RepoLayout(response.config, response.keys, response.data, response.index, response.snapshots))
        else Result.failure(session.remote.backendFailure("repoLayout", failureOf(response.error, response.reason, "读取仓库结构失败")))
    } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }

    private suspend fun remoteOptions(repo: com.cc.libackupnext.data.RemoteRepo): Result<String> =
        com.cc.libackupnext.service.rclone.RcloneClient.ensureServe(repo).map { com.cc.libackupnext.service.rclone.RemoteBackend.optionsFor(it) }

    private fun syncRemoteRepos(repo: com.cc.libackupnext.data.RemoteRepo) { repoPrefs.setRemoteRepos(repoPrefs.remoteRepos.filter { it.id != repo.id } + repo) }
    private fun incompleteRepository(): Throwable = BackendFailureException(com.cc.libackupnext.data.FailureReason.REPO_INCOMPLETE.text)
    private fun notARepository(): Throwable = BackendFailureException("这个目录不是 rustic 仓库")
}
