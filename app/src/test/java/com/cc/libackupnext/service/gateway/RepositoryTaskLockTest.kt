package com.cc.libackupnext.service.gateway

import org.junit.Assert.*
import org.junit.Test

class RepositoryTaskLockTest {
    @Test fun rejectsSecondTaskAndConfigurationDuringTask() {
        val lock = RepositoryTaskLock()
        lock.acquire().use {
            assertTrue(lock.isBusy)
            assertFails { lock.acquire() }
            assertFails { lock.configuration() }
            assertFails { lock.mutate { } }
        }
        assertFalse(lock.isBusy)
    }

    @Test fun configurationBlocksTasksAndMutationsUntilCommit() {
        val lock = RepositoryTaskLock()
        lock.configuration().use { lease ->
            assertFails { lock.acquire() }
            assertFails { lock.configuration() }
            assertFails { lock.mutate { } }
            lease.commit { lock.mutate { } }
            assertTrue(lock.isBusy)
        }
        assertFalse(lock.isBusy)
    }

    @Test fun taskCannotCommit() {
        val lock = RepositoryTaskLock()
        lock.acquire().use { lease -> assertFails { lease.commit { } } }
    }

    @Test fun exceptionReleasesCommitAndLease() {
        val lock = RepositoryTaskLock()
        val lease = lock.configuration()
        assertFails { lease.commit { error("failure") } }
        lease.close()
        assertFalse(lock.isBusy)
        lock.acquire().close()
        assertFalse(lock.isBusy)
    }

    @Test fun closeIsIdempotent() {
        val lock = RepositoryTaskLock()
        val lease = lock.acquire()
        lease.close()
        lease.close()
        assertFalse(lock.isBusy)
        lock.acquire().close()
    }

    private fun assertFails(block: () -> Unit) {
        try { block(); fail("expected IllegalStateException") }
        catch (_: IllegalStateException) { }
    }
}
