package com.doro.terminal.shell.linux

/** Fixed port for the unprivileged, LAN-facing LinuxHub SSH server. */
const val LINUXHUB_SSH_PORT = 2222

/**
 * Result of preparing the guest-side Dropbear runtime and the current user's
 * ~/.ssh directory. The authenticated user is always the active container
 * user from container.properties, never a hard-coded name.
 */
data class SshServerRuntimeInfo(
    val username: String,
    val port: Int,
    val fingerprint: String,
    val authorizedKeys: Int,
    val hostKeyPath: String,
)
