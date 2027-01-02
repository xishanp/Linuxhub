package com.doro.terminal.shell.desktop

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import com.doro.terminal.shell.linux.LINUXHUB_SSH_PORT
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.linux.SshServerRuntimeInfo
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Shared state and settings for the optional LAN SSH service.
 *
 * The SSH server is an opt-in lab feature. Its process is owned by
 * [SshServerService] (a foreground service), while this object keeps the UI,
 * notification, preferences, and network addresses in one place.
 */
object SshServerManager {
    const val PORT = LINUXHUB_SSH_PORT

    enum class Phase {
        STOPPED,
        STARTING,
        RUNNING,
        ERROR,
    }

    data class Status(
        val enabled: Boolean,
        val backgroundResident: Boolean,
        val phase: Phase,
        val username: String,
        val port: Int,
        val hostAddress: String?,
        val connectCommand: String?,
        val fingerprint: String?,
        val authorizedKeys: Int,
        val error: String?,
        val serviceRunning: Boolean,
    )

    private const val PREFS = "linuxhub_ssh_server"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_BACKGROUND_RESIDENT = "background_resident"
    private const val KEY_USERNAME = "username"
    private const val KEY_FINGERPRINT = "fingerprint"
    private const val KEY_AUTHORIZED_KEYS = "authorized_keys"

    @Volatile
    var phase: Phase = Phase.STOPPED
        private set

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var preparedUsername: String? = null

    @Volatile
    private var preparedFingerprint: String? = null

    @Volatile
    private var authorizedKeys: Int = 0

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun isBackgroundResident(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BACKGROUND_RESIDENT, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) {
            phase = Phase.STARTING
            lastError = null
            SshServerService.start(context)
        } else {
            phase = Phase.STOPPED
            lastError = null
            SshServerService.stop(context)
        }
    }

    fun setBackgroundResident(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BACKGROUND_RESIDENT, enabled).apply()
    }

    fun ensureStartedIfEnabled(context: Context) {
        if (!isEnabled(context)) return
        if (SshServerService.isRunning) return
        phase = Phase.STARTING
        SshServerService.start(context)
    }

    internal fun markStarting() {
        phase = Phase.STARTING
        lastError = null
    }

    internal fun markPrepared(context: Context, info: SshServerRuntimeInfo) {
        preparedUsername = info.username
        preparedFingerprint = info.fingerprint
        authorizedKeys = info.authorizedKeys
        prefs(context).edit()
            .putString(KEY_USERNAME, info.username)
            .putString(KEY_FINGERPRINT, info.fingerprint)
            .putInt(KEY_AUTHORIZED_KEYS, info.authorizedKeys)
            .apply()
    }

    internal fun markRunning(context: Context, info: SshServerRuntimeInfo) {
        markPrepared(context, info)
        phase = Phase.RUNNING
        lastError = null
    }

    internal fun markStopped() {
        phase = Phase.STOPPED
    }

    internal fun markError(message: String) {
        lastError = message.ifBlank { "SSH 服务启动失败" }
        phase = Phase.ERROR
    }

    fun status(context: Context): Status {
        val prefs = prefs(context)
        val enabled = prefs.getBoolean(KEY_ENABLED, false)
        val backgroundResident = prefs.getBoolean(KEY_BACKGROUND_RESIDENT, false)
        val configUser = runCatching { LinuxContainerManager(context).loadConfig()?.username }
            .getOrNull()
            ?.trim()
            .orEmpty()
        val username = preparedUsername?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_USERNAME, null)?.takeIf { it.isNotBlank() }
            ?: configUser.ifBlank { "husk" }
        val fingerprint = preparedFingerprint?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_FINGERPRINT, null)?.takeIf { it.isNotBlank() }
        val keys = authorizedKeys.takeIf { preparedUsername != null }
            ?: prefs.getInt(KEY_AUTHORIZED_KEYS, 0)
        val address = localIpv4Addresses(context).firstOrNull()
        val command = address?.let { "ssh -p $PORT $username@$it" }
        val effectivePhase = when {
            !enabled -> Phase.STOPPED
            phase == Phase.RUNNING && !SshServerService.isRunning -> Phase.STOPPED
            else -> phase
        }
        return Status(
            enabled = enabled,
            backgroundResident = backgroundResident,
            phase = effectivePhase,
            username = username,
            port = PORT,
            hostAddress = address,
            connectCommand = command,
            fingerprint = fingerprint,
            authorizedKeys = keys.coerceAtLeast(0),
            error = if (effectivePhase == Phase.ERROR) lastError else null,
            serviceRunning = SshServerService.isRunning,
        )
    }

    /** Non-loopback IPv4 addresses, with Wi-Fi / RFC1918 addresses preferred first. */
    fun localIpv4Addresses(context: Context): List<String> {
        val addresses = LinkedHashSet<String>()
        val cm = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        if (cm != null) {
            val networks = runCatching { cm.allNetworks }.getOrDefault(emptyArray())
            val ordered = buildList {
                cm.activeNetwork?.let { add(it) }
                addAll(networks)
            }
            ordered.forEach { network ->
                val lp: LinkProperties = runCatching { cm.getLinkProperties(network) }.getOrNull() ?: return@forEach
                lp.linkAddresses.forEach { link ->
                    val address = link.address
                    if (address is Inet4Address && !address.isLoopbackAddress && !address.isLinkLocalAddress) {
                        address.hostAddress?.let(addresses::add)
                    }
                }
            }
        }
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val inet = nif.inetAddresses
                while (inet.hasMoreElements()) {
                    val address = inet.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress && !address.isLinkLocalAddress) {
                        address.hostAddress?.let(addresses::add)
                    }
                }
            }
        }
        return addresses.sortedWith(compareBy<String>({ ipPriority(it) }, { it }))
    }

    private fun ipPriority(address: String): Int = when {
        address.startsWith("192.168.") -> 0
        address.startsWith("10.") -> 1
        address.startsWith("172.16.") || address.startsWith("172.17.") ||
            address.startsWith("172.18.") || address.startsWith("172.19.") ||
            address.startsWith("172.2") || address.startsWith("172.30.") ||
            address.startsWith("172.31.") -> 2
        else -> 3
    }
}
