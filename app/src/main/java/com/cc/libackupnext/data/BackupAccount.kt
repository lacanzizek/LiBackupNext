package com.cc.libackupnext.data

/** 可迁移的本机备份配置档；凭据仅由 service 层读取和写入。 */
data class BackupAccount(
    val id: String,
    val name: String,
    val repos: List<SavedRepo> = emptyList(),
    /** 当前账户的默认仓库；备份时仍可另选其它仓库。 */
    val defaultLocation: String = ""
)

/** UI-safe account summary; intentionally carries no repository credentials. */
data class BackupAccountSummary(
    val id: String,
    val name: String,
    val localCount: Int,
    val cloudCount: Int
)

/** Selectable display-only destination; sensitive credentials stay in service storage. */
data class BackupDestination(
    val accountId: String,
    val accountName: String,
    val location: String,
    val name: String,
    val address: String,
    val cloud: Boolean
)
