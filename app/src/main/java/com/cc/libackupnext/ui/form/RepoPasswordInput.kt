package com.cc.libackupnext.ui.form

import com.cc.libackupnext.data.RemoteRepo

/** Repository password only: never changes transport credentials or an existing repository key. */
data class RepoPasswordInput(
    val password: String,
    val confirmation: String,
    val noPassword: Boolean = false
) {
    val effectivePassword: String get() = if (noPassword) "" else password
    val passwordsMatch: Boolean get() = noPassword || password == confirmation

    fun canSubmit(repo: RemoteRepo, enabled: Boolean = true, busy: Boolean = false): Boolean =
        enabled && !busy && repo.canInit() && passwordsMatch

    companion object {
        // null means a new repository, not an existing empty-password record.
        fun defaultsToNoPassword(savedPassword: String?): Boolean = savedPassword == ""
    }
}
