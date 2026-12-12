package com.cc.libackupnext.service.gateway

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.Assert.*
import org.junit.Test

class RepositoryOpenPolicyTest {
    private fun runPolicy(layout: RepoLayout, allowCreate: Boolean, failOpen: Boolean = false): Pair<Result<Unit>, List<String>> {
        val calls = mutableListOf<String>()
        var outcome: Result<Unit>? = null
        val block: suspend () -> Result<Unit> = {
            verifyRepositoryLayout(layout, allowCreate,
                open = { calls += "open"; if (failOpen) Result.failure(IllegalStateException("wrong password")) else Result.success(Unit) },
                create = { calls += "create"; Result.success(Unit) })
        }
        block.startCoroutine(object : Continuation<Result<Unit>> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<Result<Unit>>) { outcome = result.getOrThrow() }
        })
        return outcome!! to calls
    }

    @Test fun publicNewCreatesOnlyEmptyLayout() {
        val (result, calls) = runPolicy(RepoLayout(false, false, false, false, false), true)
        assertTrue(result.isSuccess)
        assertEquals(listOf("create"), calls)
    }

    @Test fun existingModesNeverCreateEvenInEmptyDirectory() {
        val (result, calls) = runPolicy(RepoLayout(false, false, false, false, false), false)
        assertTrue(result.isFailure)
        assertTrue(calls.isEmpty())
    }

    @Test fun wrongPasswordNeverFallsBackToInitialization() {
        for (allowCreate in listOf(true, false)) {
            val (result, calls) = runPolicy(RepoLayout(true, true, false, false, false), allowCreate, true)
            assertTrue(result.isFailure)
            assertEquals(listOf("open"), calls)
        }
    }

    @Test fun everyIncompleteLayoutRefusesOpenAndCreate() {
        for (mask in 1..31) {
            val layout = RepoLayout(mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0, mask and 16 != 0)
            if (layout.state != RepoLayoutState.INCOMPLETE) continue
            for (allowCreate in listOf(true, false)) {
                val (result, calls) = runPolicy(layout, allowCreate)
                assertTrue(result.isFailure)
                assertTrue(calls.isEmpty())
            }
        }
    }
}
