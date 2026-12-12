package com.cc.libackupnext.service.gateway

import java.io.Closeable

/** Serializes repository work against configuration changes for this process. */
class RepositoryTaskLock {
    companion object {
        /** Process-wide lock shared by tasks, admin and profile transfer. */
        val shared = RepositoryTaskLock()

        /** Convenience for the task runner; instance APIs remain available for tests. */
        fun acquire(): Lease = shared.acquire()
    }

    internal enum class Mode { TASK, CONFIGURATION }
    private data class Held(val token: Any, val mode: Mode)

    private val monitor = Object()
    private var held: Held? = null
    private var commitThread: Thread? = null

    /** Acquire without blocking a caller (typically Android's main thread). */
    fun tryAcquire(): Lease? = synchronized(monitor) {
        if (held != null) return null
        Lease(this, Any(), Mode.TASK).also { held = Held(it.token, Mode.TASK) }
    }

    /** Lease spanning the complete backup/restore/delete task. */
    fun acquire(): Lease = tryAcquire() ?: error("仓库正在执行任务或修改配置")

    /** Reserve repository configuration while suspending verification runs. */
    fun configuration(): Lease = synchronized(monitor) {
        check(held == null) { "仓库正在执行任务或修改配置" }
        Lease(this, Any(), Mode.CONFIGURATION).also { held = Held(it.token, Mode.CONFIGURATION) }
    }

    /** Run a synchronous preference update; allowed during idle or a configuration commit. */
    fun <T> mutate(block: () -> T): T = synchronized(monitor) {
        val current = held
        check(current == null || (current.mode == Mode.CONFIGURATION && commitThread === Thread.currentThread())) {
            "仓库任务或校验期间不能修改配置"
        }
        block()
    }

    val isBusy: Boolean get() = synchronized(monitor) { held != null }

    class Lease internal constructor(
        private val owner: RepositoryTaskLock,
        internal val token: Any,
        private val mode: Mode
    ) : Closeable {
        @Volatile
        internal var closed: Boolean = false
            private set

        @Synchronized
        internal fun isClosed(): Boolean = closed

        /** Explicitly authorize preference mutations after configuration verification. */
        fun <T> commit(block: () -> T): T = owner.commit(this, mode, block)

        override fun close() = owner.release(this)
    }

    private fun <T> commit(lease: Lease, mode: Mode, block: () -> T): T = synchronized(monitor) {
        check(!lease.isClosed()) { "仓库锁租约已关闭" }
        check(mode == Mode.CONFIGURATION) { "任务租约不能提交配置" }
        check(held?.token === lease.token && held?.mode == Mode.CONFIGURATION) { "配置锁租约已失效" }
        check(commitThread == null) { "配置提交不可重入" }
        commitThread = Thread.currentThread()
        try { block() } finally { commitThread = null }
    }

    private fun release(lease: Lease) = synchronized(monitor) {
        if (lease.markClosed()) {
            if (held?.token === lease.token) {
                held = null
                commitThread = null
            }
        }
    }

    private fun Lease.isClosed(): Boolean = closedState()
    private fun Lease.closedState(): Boolean = closed
    private fun Lease.markClosed(): Boolean {
        if (closed) return false
        closed = true
        return true
    }
}
