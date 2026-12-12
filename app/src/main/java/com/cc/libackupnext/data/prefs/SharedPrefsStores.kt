package com.cc.libackupnext.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.cc.libackupnext.data.BackupAccount
import com.cc.libackupnext.data.BackupAccountSummary
import com.cc.libackupnext.data.DefaultBackupDirs
import com.cc.libackupnext.data.MediaPath
import com.cc.libackupnext.data.RemoteRepo
import com.cc.libackupnext.data.SavedRepo
import com.cc.libackupnext.data.json.BackupAccountDto
import com.cc.libackupnext.data.json.RemoteRepoDto
import com.cc.libackupnext.data.json.SavedRepoDto
import com.cc.libackupnext.data.json.toDto
import com.cc.libackupnext.data.json.toModel
import com.cc.libackupnext.service.json.parseJson
import com.cc.libackupnext.service.json.toJsonText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 四个配置接口的 SharedPreferences 实现。
 *
 * 四个类共用一个 [PrefsFile]：同一份 `app_prefs` 文件，只是按职责开了四个窗口。
 * 这样既不会出现「四份文件要同步」的问题，也不会让任何一方看到别人的字段。
 */
private object PrefsFile {

    private const val NAME = "app_prefs"

    @Volatile
    private var cached: SharedPreferences? = null

    fun of(context: Context): SharedPreferences =
        cached ?: context.applicationContext
            .getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .also { cached = it }
}

/** 所有键名集中在这里，避免四个类各写一份字面量。 */
private object Keys {
    const val REPO_PATH = "repo_path"
    const val REPO_PASSWORD = "repo_password"
    const val REPO_OPTIONS = "repo_options"
    const val REMOTE_REPOS = "remote_repos"
    const val SAVED_REPOS = "saved_repos"
    const val ACCOUNTS = "backup_accounts"
    const val ACTIVE_ACCOUNT = "active_account_id"
    const val ACCOUNT_MIGRATED = "backup_accounts_migrated_v1"
    const val DEFAULT_ACCOUNT_ID = "default"
    const val DEFAULT_ACCOUNT_NAME = "默认账户"
    const val SORT_TYPE = "sort_type"
    const val SORT_REVERSE = "sort_reverse"
    const val SHOW_SYSTEM = "show_system_apps"
    const val BACKUP_SELF = "backup_self"
    const val KEEP_SCREEN_ON = "keep_screen_on"
    const val RESCAN_MEDIA_AFTER_RESTORE = "rescan_media_after_restore"
    const val RESTORE_SSAID = "restore_ssaid"
    const val RETENTION_LIMIT = "retention_limit"
    const val FETCH_ICON_FROM_REPO = "fetch_icon_from_repo"
    const val PAUSED_APPS = "paused_apps"
    const val BLOCKLIST = "blocklist"
    const val APP_TAGS = "app_tags"
    const val EXTRA_DIRS = "extra_dirs"
    const val CHECK_UPDATE_ON_LAUNCH = "check_update_on_launch"
    const val COLOR_SEED = "color_seed"
    const val COLOR_STYLE = "color_style"
    const val COLOR_SPEC = "color_spec"
    const val VERBOSE_LOG = "verbose_log"
    const val PENDING_BATCH = "pending_batch"

    const val EMPTY_OPTIONS = "{}"
    const val REMOTE_PREFIX = "remote:"
}

/** 默认保留份数：当前这份 + 两次历史。 */
const val DEFAULT_RETENTION_LIMIT = 0

internal class SharedRepoPrefs(context: Context) : RepoPrefs {
    private val prefs = PrefsFile.of(context)

    init { migrateLegacyRepositoryOnce() }

    private fun decodeLegacyRepos(): List<SavedRepo> =
        prefs.getString(Keys.SAVED_REPOS, "[]").orEmpty().parseJson<List<SavedRepoDto>>().map { it.toModel() }

    private fun decodeLegacyRemoteRepos(): List<RemoteRepo> =
        prefs.getString(Keys.REMOTE_REPOS, "[]").orEmpty().parseJson<List<RemoteRepoDto>>().map { it.toModel() }

    private fun decodeAccounts(): List<BackupAccount> =
        prefs.getString(Keys.ACCOUNTS, "[]").orEmpty().parseJson<List<BackupAccountDto>>().map { it.toModel() }

    private fun migrateLegacyRepositoryOnce() {
        if (prefs.getBoolean(Keys.ACCOUNT_MIGRATED, false)) return
        val repos = decodeLegacyRepos().toMutableList()
        val oldPath = prefs.getString(Keys.REPO_PATH, "").orEmpty()
        val oldPassword = prefs.getString(Keys.REPO_PASSWORD, "").orEmpty()
        val oldOptions = prefs.getString(Keys.REPO_OPTIONS, Keys.EMPTY_OPTIONS).orEmpty()
        val oldRemotes = decodeLegacyRemoteRepos()
        // A legacy current target may never have reached saved_repos (init/save ordering).
        if (oldPath.isNotBlank() && repos.none { it.location == oldPath }) {
            val remoteId = oldPath.removePrefix(Keys.REMOTE_PREFIX).substringBefore(':')
            val remote = if (oldPath.startsWith(Keys.REMOTE_PREFIX)) oldRemotes.firstOrNull { it.id == remoteId } else null
            val location = remote?.location ?: oldPath
            repos += SavedRepo(remote?.id ?: oldPath, remote?.name ?: oldPath, location, oldPassword, remote)
        } else if (oldPath.isNotBlank() && oldPassword.isNotEmpty()) {
            val index = repos.indexOfFirst { it.location == oldPath }
            if (repos[index].password.isEmpty()) repos[index] = repos[index].copy(password = oldPassword)
        }
        val defaultLocation = oldPath.takeIf { path -> repos.any { it.location == path } }
            ?: repos.firstOrNull()?.location.orEmpty()
        val account = BackupAccount(Keys.DEFAULT_ACCOUNT_ID, Keys.DEFAULT_ACCOUNT_NAME, repos, defaultLocation)
        writeAndActivate(listOf(account), account.id, migrated = true, legacyOptions = oldOptions)
    }

    override val accounts: List<BackupAccount> get() = decodeAccounts()
    override val accountSummaries: List<BackupAccountSummary>
        get() = accounts.map { account ->
            BackupAccountSummary(
                id = account.id,
                name = account.name,
                localCount = account.repos.count { it.remote == null },
                cloudCount = account.repos.count { it.remote != null }
            )
        }
    override val activeAccountId: String
        get() = prefs.getString(Keys.ACTIVE_ACCOUNT, Keys.DEFAULT_ACCOUNT_ID).orEmpty()
            .takeIf { id -> accounts.any { it.id == id } } ?: accounts.firstOrNull()?.id.orEmpty()
    override val activeAccountName: String
        get() = accounts.firstOrNull { it.id == activeAccountId }?.name ?: Keys.DEFAULT_ACCOUNT_NAME

    override fun accountById(id: String): BackupAccount? = accounts.firstOrNull { it.id == id }

    private fun validAccounts(all: List<BackupAccount>, selected: String): Boolean =
        all.isNotEmpty() && all.all { account ->
            account.id.isNotBlank() && account.name.isNotBlank() &&
                account.repos.map { it.location }.distinct().size == account.repos.size &&
                (account.defaultLocation.isBlank() || account.repos.any { it.location == account.defaultLocation })
        } && all.map { it.id }.distinct().size == all.size && all.any { it.id == selected }

    private fun writeAndActivate(
        all: List<BackupAccount>, selectedId: String, migrated: Boolean = false,
        legacyOptions: String? = null,
        selectedOptions: String? = null
    ) {
        val active = all.first { it.id == selectedId }
        val location = active.defaultLocation.takeIf { preferred -> active.repos.any { it.location == preferred } }.orEmpty()
        val current = active.repos.firstOrNull { it.location == location }
        val remotes = active.repos.mapNotNull { it.remote }.distinctBy { it.id }
        prefs.edit {
            putString(Keys.ACCOUNTS, all.map { it.toDto() }.toJsonText())
            putString(Keys.ACTIVE_ACCOUNT, active.id)
            putString(Keys.REPO_PATH, location)
            putString(Keys.REPO_PASSWORD, current?.password.orEmpty())
            putString(Keys.REPO_OPTIONS, selectedOptions ?: legacyOptions ?: Keys.EMPTY_OPTIONS)
            putString(Keys.SAVED_REPOS, active.repos.map { it.toDto() }.toJsonText())
            putString(Keys.REMOTE_REPOS, remotes.map { it.toDto() }.toJsonText())
            if (migrated) putBoolean(Keys.ACCOUNT_MIGRATED, true)
        }
    }

    private fun writeAccounts(next: List<BackupAccount>) {
        require(validAccounts(next, activeAccountId)) { "Invalid account set" }
        writeAndActivate(next, activeAccountId)
    }

    private fun activate(account: BackupAccount) {
        val all = accounts.map { if (it.id == account.id) account else it }
        require(validAccounts(all, account.id)) { "Invalid account" }
        writeAndActivate(all, account.id)
    }

    override fun selectAccount(id: String): Boolean {
        val account = accountById(id) ?: return false
        activate(account)
        return true
    }

    override fun addAccount(account: BackupAccount): Boolean {
        val current = accounts
        if (account.id.isBlank() || account.name.isBlank() || current.any { it.id == account.id } ||
            !validAccounts(current + account, activeAccountId)) return false
        writeAndActivate(current + account, activeAccountId)
        return true
    }

    override fun updateAccount(account: BackupAccount): Boolean {
        val current = accounts
        if (account.id.isBlank() || account.name.isBlank() || current.none { it.id == account.id }) return false
        val next = current.map { if (it.id == account.id) account else it }
        if (!validAccounts(next, activeAccountId)) return false
        writeAndActivate(next, activeAccountId)
        return true
    }

    override fun removeAccount(id: String): Boolean {
        val current = accounts
        if (current.size <= 1 || current.none { it.id == id }) return false
        val next = current.filterNot { it.id == id }
        val selected = if (id == activeAccountId) next.first().id else activeAccountId
        writeAndActivate(next, selected)
        return true
    }

    override fun replaceAccounts(all: List<BackupAccount>, activeAccountId: String): Boolean {
        if (!validAccounts(all, activeAccountId)) return false
        // All validation precedes the single SharedPreferences editor transaction.
        writeAndActivate(all, activeAccountId, migrated = true)
        return true
    }

    override fun selectRepository(location: String): Boolean {
        val current = accounts
        val active = current.firstOrNull { it.id == activeAccountId } ?: return false
        val selected = active.repos.firstOrNull { it.location == location } ?: return false
        val updated = active.copy(defaultLocation = location)
        writeAndActivate(current.map { if (it.id == active.id) updated else it }, active.id)
        return true
    }

    private fun active(): BackupAccount? = accountById(activeAccountId)
    override val location: String get() = active()?.defaultLocation.orEmpty()
    override val password: String get() = active()?.repos?.firstOrNull { it.location == location }?.password.orEmpty()
    override val options: String get() = prefs.getString(Keys.REPO_OPTIONS, Keys.EMPTY_OPTIONS).orEmpty()
    override val isRemote: Boolean get() = location.startsWith(Keys.REMOTE_PREFIX)
    override val remoteRepos: List<RemoteRepo> get() = active()?.repos?.mapNotNull { it.remote }.orEmpty()
    override val savedRepos: List<SavedRepo> get() = active()?.repos.orEmpty()
    override val currentAddress: String get() = savedRepos.firstOrNull { it.location == location }?.address ?: location
    override val redactedLocation: String get() = if (!isRemote) location else {
        val id = location.removePrefix(Keys.REMOTE_PREFIX).substringBefore(':')
        remoteRepos.firstOrNull { it.id == id }?.redacted() ?: "远程仓库"
    }
    override fun remoteConfigFor(location: String): RemoteRepo? =
        if (!location.startsWith(Keys.REMOTE_PREFIX)) null else remoteRepos.firstOrNull {
            it.id == location.removePrefix(Keys.REMOTE_PREFIX).substringBefore(':')
        }

    override fun save(location: String, password: String, options: String) {
        val current = accounts.firstOrNull { it.id == activeAccountId } ?: return
        val index = current.repos.indexOfFirst { it.location == location }
        if (index < 0) {
            // Older init callers save before addSavedRepo; keep credentials instead of dropping them.
            if (location.isBlank()) return
            val id = location.removePrefix(Keys.REMOTE_PREFIX).substringBefore(':')
            val remote = if (location.startsWith(Keys.REMOTE_PREFIX))
                current.repos.firstOrNull { it.remote?.id == id }?.remote?.let { form ->
                    form.copy(path = location.removePrefix("remote:$id:"))
                } else null
            val record = SavedRepo(remote?.id ?: location, remote?.name ?: location, location, password, remote)
            val next = current.repos.filterNot { it.location == location } + record
            val updated = current.copy(repos = next, defaultLocation = location)
            if (validAccounts(accounts.map { if (it.id == current.id) updated else it }, current.id))
                writeAndActivate(accounts.map { if (it.id == current.id) updated else it }, current.id)
            return
        }
        val updated = current.copy(
            repos = current.repos.mapIndexed { i, repo -> if (i == index) repo.copy(password = password) else repo },
            defaultLocation = location
        )
        writeAndActivate(accounts.map { if (it.id == current.id) updated else it }, current.id, selectedOptions = options)
    }

    override fun setRemoteRepos(repos: List<RemoteRepo>) {
        val merged = savedRepos.map { saved ->
            val replacement = repos.firstOrNull { it.id == saved.remote?.id }
            if (replacement == null) saved else saved.copy(remote = replacement)
        }
        updateAccount(requireNotNull(active()).copy(repos = merged))
    }

    override fun setSavedRepos(repos: List<SavedRepo>) {
        val current = requireNotNull(active())
        updateAccount(current.copy(repos = repos,
            defaultLocation = current.defaultLocation.takeIf { path -> repos.any { it.location == path } }
                ?: repos.firstOrNull()?.location.orEmpty()))
    }

    override fun addSavedRepo(record: SavedRepo) = setSavedRepos(savedRepos.filterNot { it.location == record.location } + record)
    override fun replaceSavedRepo(oldLocation: String, record: SavedRepo) =
        setSavedRepos(savedRepos.filterNot { it.location == oldLocation || it.location == record.location } + record)
    override fun removeSavedRepo(location: String) = setSavedRepos(savedRepos.filterNot { it.location == location })
}

internal class SharedViewPrefs(context: Context) : ViewPrefs {

    private val prefs = PrefsFile.of(context)

    override var sortType: String
        get() = prefs.getString(Keys.SORT_TYPE, "NAME").orEmpty()
        set(value) = prefs.edit { putString(Keys.SORT_TYPE, value) }

    override var sortReverse: Boolean
        get() = prefs.getBoolean(Keys.SORT_REVERSE, false)
        set(value) = prefs.edit { putBoolean(Keys.SORT_REVERSE, value) }

    override var showSystemApps: Boolean
        get() = prefs.getBoolean(Keys.SHOW_SYSTEM, false)
        set(value) = prefs.edit { putBoolean(Keys.SHOW_SYSTEM, value) }

    override var colorSeed: String
        get() = prefs.getString(Keys.COLOR_SEED, "system").orEmpty()
        set(value) = prefs.edit { putString(Keys.COLOR_SEED, value) }

    override var colorStyle: String
        get() = prefs.getString(Keys.COLOR_STYLE, "TonalSpot").orEmpty()
        set(value) = prefs.edit { putString(Keys.COLOR_STYLE, value) }

    override var colorSpec: String
        get() = prefs.getString(Keys.COLOR_SPEC, "SPEC_2025").orEmpty()
        set(value) = prefs.edit { putString(Keys.COLOR_SPEC, value) }

    override var checkUpdateOnLaunch: Boolean
        get() = prefs.getBoolean(Keys.CHECK_UPDATE_ON_LAUNCH, true)
        set(value) = prefs.edit { putBoolean(Keys.CHECK_UPDATE_ON_LAUNCH, value) }

    override var verboseLog: Boolean
        get() = prefs.getBoolean(Keys.VERBOSE_LOG, false)
        set(value) = prefs.edit { putBoolean(Keys.VERBOSE_LOG, value) }
}

internal class SharedBackupPrefs(context: Context) : BackupPrefs {

    private val prefs = PrefsFile.of(context)

    override var backupSelf: Boolean
        get() = prefs.getBoolean(Keys.BACKUP_SELF, true)
        set(value) = prefs.edit { putBoolean(Keys.BACKUP_SELF, value) }

    override var keepScreenOn: Boolean
        get() = prefs.getBoolean(Keys.KEEP_SCREEN_ON, false)
        set(value) = prefs.edit { putBoolean(Keys.KEEP_SCREEN_ON, value) }

    // 默认关闭：这是恢复之后的额外扫描动作，不是恢复本身的必需环节
    override var rescanMediaAfterRestore: Boolean
        get() = prefs.getBoolean(Keys.RESCAN_MEDIA_AFTER_RESTORE, false)
        set(value) = prefs.edit { putBoolean(Keys.RESCAN_MEDIA_AFTER_RESTORE, value) }

    // 默认关闭：要改系统文件、还要重启，用户明确需要时才打开
    override var restoreSsaid: Boolean
        get() = prefs.getBoolean(Keys.RESTORE_SSAID, false)
        set(value) = prefs.edit { putBoolean(Keys.RESTORE_SSAID, value) }

    override var retentionLimit: Int
        get() = prefs.getInt(Keys.RETENTION_LIMIT, DEFAULT_RETENTION_LIMIT)
        set(value) = prefs.edit { putInt(Keys.RETENTION_LIMIT, value) }

    override var fetchIconFromRepo: Boolean
        get() = prefs.getBoolean(Keys.FETCH_ICON_FROM_REPO, false)
        set(value) = prefs.edit { putBoolean(Keys.FETCH_ICON_FROM_REPO, value) }

    private val extraDirsState = MutableStateFlow(readExtraDirs())

    /**
     * 备份目录（绝对路径），默认的 4 个也在里面。
     *
     * 读出来就按字母序排好 —— 文件页直接拿它渲染，不用再排一次。
     * 写入时同步更新 [extraDirsFlow]：恢复成功把目录加回来这种后台改动，界面要能收到。
     */
    override var extraDirs: Set<String>
        get() = extraDirsState.value
        set(value) {
            val sorted = value.sorted().toSet()
            if (sorted == extraDirsState.value) return
            prefs.edit { putStringSet(Keys.EXTRA_DIRS, sorted) }
            extraDirsState.value = sorted
        }

    override val extraDirsFlow: StateFlow<Set<String>> = extraDirsState.asStateFlow()

    private fun readExtraDirs(): Set<String> =
        (prefs.getStringSet(Keys.EXTRA_DIRS, null) ?: DefaultBackupDirs.toSet())
            // 老版本可能存着 /storage/emulated/10/… 这种带真实用户的路径，读的时候归一，
            // 下次写入自然就落成规范形式了
            .map { MediaPath.normalize(it) }
            .sorted()
            .toSet()

    override fun addPausedApp(key: String) {
        val current = pausedApps()
        if (key in current) return
        prefs.edit { putStringSet(Keys.PAUSED_APPS, current + key) }
    }

    override fun removePausedApp(key: String) {
        val current = pausedApps()
        if (key !in current) return
        prefs.edit { putStringSet(Keys.PAUSED_APPS, current - key) }
    }

    override fun pausedApps(): Set<String> =
        prefs.getStringSet(Keys.PAUSED_APPS, emptySet())?.toSet() ?: emptySet()

    override fun clearPausedApps() {
        prefs.edit { remove(Keys.PAUSED_APPS) }
    }
}

internal class SharedBlocklistPrefs(context: Context) : BlocklistPrefs {

    private val prefs = PrefsFile.of(context)

    private val state = MutableStateFlow(read())

    override val keys: StateFlow<Set<String>> = state.asStateFlow()

    override fun addAll(packageNames: Collection<String>) {
        val cleaned = packageNames.filter { it.isNotBlank() }.toSet()
        if (cleaned.isEmpty()) return
        val next = state.value + cleaned
        // 没有新增就不写盘
        if (next == state.value) return
        prefs.edit { putStringSet(Keys.BLOCKLIST, next) }
        state.value = next
    }

    override fun replace(packageNames: Set<String>) {
        val cleaned = packageNames.filter { it.isNotBlank() }.toSet()
        // 没有变化就不写盘
        if (cleaned == state.value) return
        if (cleaned.isEmpty()) {
            prefs.edit { remove(Keys.BLOCKLIST) }
        } else {
            prefs.edit { putStringSet(Keys.BLOCKLIST, cleaned) }
        }
        state.value = cleaned
    }

    override fun remove(packageName: String) {
        val next = state.value - packageName
        if (next == state.value) return
        prefs.edit { putStringSet(Keys.BLOCKLIST, next) }
        state.value = next
    }

    override fun clear() {
        if (state.value.isEmpty()) return
        prefs.edit { remove(Keys.BLOCKLIST) }
        state.value = emptySet()
    }

    private fun read(): Set<String> =
        // 返回的可能是内部引用，拷贝一份
        prefs.getStringSet(Keys.BLOCKLIST, null)?.toSet() ?: emptySet()
}

internal class SharedAppTagsPrefs(context: Context) : AppTagsPrefs {

    private val prefs = PrefsFile.of(context)

    private val state = MutableStateFlow(read())

    override val tags: StateFlow<Map<String, Set<String>>> = state.asStateFlow()

    override fun replace(tags: Map<String, Set<String>>) {
        val cleaned = tags
            .mapValues { (_, value) -> value.filter { it.isNotBlank() }.toSet() }
            .filterValues { it.isNotEmpty() }
        // 没有变化就不写盘
        if (cleaned == state.value) return
        if (cleaned.isEmpty()) {
            prefs.edit { remove(Keys.APP_TAGS) }
        } else {
            prefs.edit {
                // Set 在 JSON 里没有原生表示，落成数组
                putString(
                    Keys.APP_TAGS,
                    cleaned.mapValues { (_, value) -> value.toList() }.toJsonText()
                )
            }
        }
        state.value = cleaned
    }

    private fun read(): Map<String, Set<String>> = runCatching {
        prefs.getString(Keys.APP_TAGS, null)
            ?.parseJson<Map<String, List<String>>>()
            ?.mapValues { (_, value) -> value.toSet() }
            .orEmpty()
    }.getOrDefault(emptyMap())
}

internal class SharedPendingBatchStore(context: Context) : PendingBatchStore {

    private val prefs = PrefsFile.of(context)

    override var json: String
        get() = prefs.getString(Keys.PENDING_BATCH, "").orEmpty()
        set(value) = prefs.edit {
            if (value.isBlank()) {
                remove(Keys.PENDING_BATCH)
            } else {
                putString(Keys.PENDING_BATCH, value)
            }
        }
}
