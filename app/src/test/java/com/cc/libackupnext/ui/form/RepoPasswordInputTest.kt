package com.cc.libackupnext.ui.form

import com.cc.libackupnext.data.RemoteRepo
import org.junit.Assert.*
import org.junit.Test

class RepoPasswordInputTest {
    private val local = RemoteRepo(path = "/backup")
    private val ftp = RemoteRepo(protocolKey = "ftp", path = "/backups",
        values = mapOf("host" to "nas.example", "user" to "alice", "password" to "ftp-secret"))

    @Test fun newRepositoryUsesPersistablePublicPasswordWithoutInput() {
        val input = RepoPasswordInput("", "stale")
        assertEquals("anonymous", input.effectivePassword)
        assertTrue(input.allowCreate)
        assertTrue(input.canSubmit(local))
        assertTrue(input.canSubmit(ftp))
    }

    @Test fun publicModeNeverUsesHiddenCustomInput() {
        assertEquals("anonymous", RepoPasswordInput("old-secret", "different").effectivePassword)
    }

    @Test fun savedAndImportedPasswordsKeepExactValueAndNeverCreate() {
        for (password in listOf("anonymous", "secret", "", "  ", " a\nb ")) {
            val mode = RepoPasswordInput.modeForSavedPassword(password)
            val input = RepoPasswordInput(password, password, mode)
            assertEquals(password, input.effectivePassword)
            assertFalse(input.allowCreate)
            assertTrue(input.canSubmit(local))
        }
        assertEquals(RepoPasswordMode.PUBLIC_DEFAULT, RepoPasswordInput.modeForSavedPassword(null))
        assertEquals(RepoPasswordMode.LEGACY_EMPTY, RepoPasswordInput.modeForSavedPassword(""))
    }

    @Test fun customRequiresOriginalNonemptyPasswordAndConfirmation() {
        for ((password, confirm) in listOf("secret" to "different", "" to "")) {
            val input = RepoPasswordInput(password, confirm, RepoPasswordMode.EXISTING_CUSTOM)
            assertFalse(input.canSubmit(local))
            assertFalse(input.allowCreate)
        }
    }

    @Test fun legacyEmptyIsExplicitAndIgnoresStaleText() {
        val input = RepoPasswordInput("hidden", "stale", RepoPasswordMode.LEGACY_EMPTY)
        assertEquals("", input.effectivePassword)
        assertTrue(input.canSubmit(local))
        assertFalse(input.allowCreate)
    }

    @Test fun modesNeverBypassPathsTransportOrBusyGates() {
        for (mode in RepoPasswordMode.entries) {
            val input = RepoPasswordInput("secret", "secret", mode)
            assertFalse(input.canSubmit(local.copy(path = "")))
            assertFalse(input.canSubmit(ftp.copy(path = "")))
            assertFalse(input.canSubmit(ftp.with("host", "")))
            assertFalse(input.canSubmit(ftp.with("user", "")))
            assertFalse(input.canSubmit(local, enabled = false))
            assertFalse(input.canSubmit(ftp, busy = true))
            assertEquals("ftp-secret", ftp["password"])
        }
    }
}
