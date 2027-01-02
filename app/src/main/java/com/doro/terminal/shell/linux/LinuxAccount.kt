package com.doro.terminal.shell.linux

import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr

object LinuxAccount {
    private val usernamePattern = Regex("^[a-z_][a-z0-9_-]{0,31}$")

    fun isValidUsername(username: String): Boolean =
        username != "root" && usernamePattern.matches(username)

    fun validate(username: String, password: String, confirmation: String): String? = when {
        !isValidUsername(username) -> tr(R.string.apps_username_invalid)
        password.length < 6 -> tr(R.string.apps_password_too_short)
        password != confirmation -> tr(R.string.apps_password_mismatch)
        else -> null
    }
}