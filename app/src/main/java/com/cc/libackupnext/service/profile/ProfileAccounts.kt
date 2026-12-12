package com.cc.libackupnext.service.profile

import com.cc.libackupnext.data.json.ProfileAccountDto
import com.cc.libackupnext.data.json.ProfileDto

/** 明文 Profile 的纯迁移/校验层；加密后解码只要通过此校验才可写入设备。 */
object ProfileAccounts {
    const val DEFAULT_ACCOUNT_ID = "default"
    const val DEFAULT_ACCOUNT_NAME = "默认账户"

    /** 兼容旧 profile.repos，并拒绝会导致错账户/错仓库的含糊引用。 */
    fun normalize(profile: ProfileDto): ProfileDto? {
        val accounts = if (profile.accounts.isEmpty()) {
            listOf(
                ProfileAccountDto(
                    id = DEFAULT_ACCOUNT_ID,
                    name = DEFAULT_ACCOUNT_NAME,
                    repos = profile.repos,
                    defaultLocation = profile.repos.firstOrNull()?.let { repoLocation(it) }.orEmpty()
                )
            )
        } else profile.accounts

        if (accounts.any { it.id.isBlank() || it.name.isBlank() }) return null
        if (accounts.map { it.id }.distinct().size != accounts.size) return null
        if (accounts.any { account ->
                account.repos.map { repoLocation(it) }.distinct().size != account.repos.size ||
                    (account.defaultLocation.isNotBlank() &&
                        account.repos.none { repoLocation(it) == account.defaultLocation })
            }
        ) return null

        val activeId = profile.activeAccountId.takeIf { id -> accounts.any { it.id == id } }
            ?: if (accounts.size == 1) accounts.single().id else return null
        val active = accounts.first { it.id == activeId }
        val legacyRepos = profile.repos
        return profile.copy(
            repos = if (legacyRepos.isEmpty()) active.repos else legacyRepos,
            accounts = accounts,
            activeAccountId = activeId
        )
    }

    private fun repoLocation(repo: com.cc.libackupnext.data.json.ProfileRepoDto): String =
        com.cc.libackupnext.data.RemoteRepo(
            id = repo.id, name = repo.name, protocolKey = repo.protocol,
            path = repo.path, values = repo.values
        ).location
}
