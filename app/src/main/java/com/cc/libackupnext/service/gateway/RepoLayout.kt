package com.cc.libackupnext.service.gateway

/**
 * 仓库目录结构：决定建库、打开，还是提示缺件。
 *
 * 缺 config 或 keys 时硬 open 会报成「密码错」（本地 backend 列不存在的目录
 * 只记日志、返回空列表），用户会以为自己密码记错了。
 *
 * 远程只有 config 可信（restic 协议对不存在的目录返回 200 + 空列表）：
 * config 在 = 全 true，不在 = 全 false，五类独立判定只对本地成立。
 */
internal data class RepoLayout(
    val config: Boolean,
    val keys: Boolean,
    val data: Boolean,
    val index: Boolean,
    val snapshots: Boolean
) {
    val state: RepoLayoutState get() = when {
        // config + keys 是仓库身份，缺一个都打不开；data/index/snapshots 空着正常
        config && keys -> RepoLayoutState.COMPLETE
        // 一个都没有才是空仓库
        !config && !keys && !data && !index && !snapshots -> RepoLayoutState.EMPTY
        // 其余是缺件：建库会留孤儿数据，打开也打不开
        else -> RepoLayoutState.INCOMPLETE
    }
}

internal enum class RepoLayoutState {
    /** 什么都没有：可以安全建库 */
    EMPTY,

    /** config + keys 都在：直接打开 */
    COMPLETE,

    /** 缺件：只能提示用户 */
    INCOMPLETE
}

/** A failed open is final: never retry create after a password / backend error. */
internal suspend fun verifyRepositoryLayout(
    layout: RepoLayout,
    allowCreate: Boolean,
    open: suspend () -> Result<Unit>,
    create: suspend () -> Result<Unit>
): Result<Unit> = when (layout.state) {
    RepoLayoutState.COMPLETE -> open()
    RepoLayoutState.EMPTY -> if (allowCreate) create() else
        Result.failure(IllegalStateException("此目录没有仓库；已有仓库模式不会新建，请确认目录"))
    RepoLayoutState.INCOMPLETE -> Result.failure(IllegalStateException("仓库结构不完整，请检查 config / keys 和备份文件；不会自动重新初始化"))
}
