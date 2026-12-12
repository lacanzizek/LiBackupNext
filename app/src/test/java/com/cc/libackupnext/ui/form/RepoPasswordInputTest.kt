package com.cc.libackupnext.ui.form

import com.cc.libackupnext.data.RemoteRepo
import org.junit.Assert.*
import org.junit.Test

class RepoPasswordInputTest {
    private val local = RemoteRepo(path = "/backup")
    private val ftp = RemoteRepo(
        protocolKey = "ftp", path = "/backups",
        values = mapOf("host" to "nas.example", "user" to "alice", "password" to "ftp-secret")
    )

    @Test fun noPasswordOverridesTypedPasswordAndStaleConfirmation() {
        val input = RepoPasswordInput("typed-password", "stale-confirmation", noPassword = true)
        assertEquals("", input.effectivePassword)
        assertTrue(input.passwordsMatch)
        assertTrue(input.canSubmit(local))
        assertTrue(input.canSubmit(ftp))
    }

    @Test fun emptyPasswordWithStaleConfirmationDoesNotBlockNoPasswordMode() {
        val input = RepoPasswordInput("", "stale", noPassword = true)
        assertEquals("", input.effectivePassword)
        assertTrue(input.canSubmit(local))
        assertTrue(input.canSubmit(ftp))
    }

    @Test fun ordinaryMismatchStillBlocksSubmission() {
        val input = RepoPasswordInput("secret", "different")
        assertEquals("secret", input.effectivePassword)
        assertFalse(input.passwordsMatch)
        assertFalse(input.canSubmit(local))
        assertFalse(input.canSubmit(ftp))
    }

    @Test fun matchingPasswordsAndExistingEmptyPasswordSupportRemain() {
        for (password in listOf("secret", "", "  ")) {
            val input = RepoPasswordInput(password, password)
            assertEquals(password, input.effectivePassword)
            assertTrue(input.canSubmit(local))
            assertTrue(input.canSubmit(ftp))
        }
    }

    @Test fun togglingOffRestoresInputsAndValidation() {
        val original = RepoPasswordInput("typed", "stale")
        val selected = original.copy(noPassword = true)
        assertTrue(selected.canSubmit(local))
        val restored = selected.copy(noPassword = false)
        assertEquals(original, restored)
        assertEquals("typed", restored.effectivePassword)
        assertEquals("stale", restored.confirmation)
        assertFalse(restored.canSubmit(local))
    }

    @Test fun noPasswordNeverBypassesPathsCredentialsRootOrBusyGates() {
        val input = RepoPasswordInput("", "stale", noPassword = true)
        assertFalse(input.canSubmit(local.copy(path = "")))
        assertFalse(input.canSubmit(ftp.copy(path = "")))
        assertFalse(input.canSubmit(ftp.with("host", "")))
        assertFalse(input.canSubmit(ftp.with("user", "")))
        for (repo in listOf(local, ftp)) {
            assertFalse(input.canSubmit(repo, enabled = false))
            assertFalse(input.canSubmit(repo, busy = true))
            assertTrue(input.canSubmit(repo))
        }
    }

    @Test fun onlySavedEmptyPasswordDefaultsToNoPassword() {
        assertFalse(RepoPasswordInput.defaultsToNoPassword(null))
        assertFalse(RepoPasswordInput.defaultsToNoPassword("secret"))
        assertFalse(RepoPasswordInput.defaultsToNoPassword(" "))
        assertTrue(RepoPasswordInput.defaultsToNoPassword(""))
    }

    @Test fun repositoryPasswordModeDoesNotChangeFtpCredentials() {
        val valuesBefore = ftp.values.toMap()
        assertTrue(RepoPasswordInput("repo-secret", "stale", true).canSubmit(ftp))
        assertEquals(valuesBefore, ftp.values)
        assertEquals("ftp-secret", ftp["password"])
    }
}
