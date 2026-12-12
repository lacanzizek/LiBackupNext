package com.cc.libackupnext.ui.form

import com.cc.libackupnext.data.RemoteRepo

/** Only repository encryption; transport credentials and transfer passphrases are unrelated. */
enum class RepoPasswordMode(val label: String) {
    PUBLIC_DEFAULT("新建 / 默认仓库"),
    EXISTING_CUSTOM("连接已有加密仓库（原密码）"),
    EXISTING_PUBLIC("连接已有默认密码仓库"),
    LEGACY_EMPTY("连接旧版空密码仓库（兼容）")
}

data class RepoPasswordInput(
    val password: String,
    val confirmation: String,
    val mode: RepoPasswordMode = RepoPasswordMode.PUBLIC_DEFAULT
) {
    val effectivePassword: String get() = when (mode) {
        RepoPasswordMode.PUBLIC_DEFAULT, RepoPasswordMode.EXISTING_PUBLIC -> PUBLIC_PASSWORD
        RepoPasswordMode.EXISTING_CUSTOM -> password
        RepoPasswordMode.LEGACY_EMPTY -> ""
    }
    val allowCreate: Boolean get() = mode == RepoPasswordMode.PUBLIC_DEFAULT
    val passwordsMatch: Boolean get() = mode != RepoPasswordMode.EXISTING_CUSTOM ||
        (password.isNotEmpty() && password == confirmation)

    fun canSubmit(repo: RemoteRepo, enabled: Boolean = true, busy: Boolean = false): Boolean =
        enabled && !busy && repo.canInit() && passwordsMatch

    companion object {
        /** Public by design, not a secret. Persist this exact value, never an empty sentinel. */
        const val PUBLIC_PASSWORD = "anonymous"

        // Existing/imported records preserve exact bytes, including empty and whitespace.
        fun modeForSavedPassword(savedPassword: String?): RepoPasswordMode = when (savedPassword) {
            null -> RepoPasswordMode.PUBLIC_DEFAULT
            "" -> RepoPasswordMode.LEGACY_EMPTY
            PUBLIC_PASSWORD -> RepoPasswordMode.EXISTING_PUBLIC
            else -> RepoPasswordMode.EXISTING_CUSTOM
        }
    }
}
