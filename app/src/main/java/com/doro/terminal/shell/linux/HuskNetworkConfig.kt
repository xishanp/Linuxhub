package com.doro.terminal.shell.linux

import android.content.Context
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.doro.terminal.shell.desktop.DesktopDiagnostics
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The host's active network, materialised for guest processes.
 *
 * Android already routes ordinary AF_INET / AF_INET6 sockets through the host
 * network stack. This object only publishes the information those sockets do
 * not expose through the guest's unprivileged proc/netlink views:
 *   - resolv.conf with the active network's DNS servers (IPv4 and IPv6),
 *   - network.conf consumed by path-shim's RTM_GETLINK/GETADDR/GETROUTE and
 *     /proc/net/{dev,route,ipv6_route,if_inet6} emulation,
 *   - neutral tool configs (no forced IPv4).
 *
 * The snapshot is refreshed by the default-network callback, so a long-running
 * browser does not keep the DNS of a Wi-Fi network after switching to mobile
 * data or a VPN.
 */
internal object HuskNetworkConfig {
    private const val SNAPSHOT_NAME = "network.conf"
    private const val TAG = "net"
    private val lock = Any()
    private val registered = AtomicBoolean(false)
    private val resolvSkipLogged = AtomicBoolean(false)

    fun register(context: Context) {
        val app = context.applicationContext
        if (!registered.compareAndSet(false, true)) return
        val cm = app.getSystemService(ConnectivityManager::class.java)
        if (cm == null) {
            registered.set(false)
            return
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh(app)
            override fun onLost(network: Network) = refresh(app)
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refresh(app)
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = refresh(app)
            override fun onUnavailable() = refresh(app)
        }
        // 不传 Handler 时回调会绑到调用线程的 Looper；LinuxContainerManager 可能在
        // 没有 Looper 的后台线程首次构造，这时会抛异常并被 runCatching 吞掉，
        // 默认网络回调就再也不会注册（切 Wi-Fi/5G 后 DNS 一直停在旧网络）。
        // 明确绑到主线程 Looper。
        val handler = Handler(Looper.getMainLooper())
        runCatching { cm.registerDefaultNetworkCallback(callback, handler) }
            .onFailure { error ->
                registered.set(false)
                DesktopDiagnostics.append(app, TAG, "registerDefaultNetworkCallback failed: ${error.message}")
            }
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        val paths = ContainerPaths(app)
        if (!paths.rootfsDir.isDirectory) return
        val snapshot = buildSnapshot(app)
        val snapshotFile = File(paths.baseDir, SNAPSHOT_NAME)
        synchronized(lock) {
            val previous = runCatching {
                if (snapshotFile.isFile) snapshotFile.readText() else null
            }.getOrNull()
            writeIfChanged(snapshotFile, snapshot.snapshot)
            writeResolvConfIfOurs(app, paths, snapshot.resolvConf)
            // We used to force IPv4 here. Keep the files that still exist from
            // earlier releases neutral so curl, wget, apt and getaddrinfo can
            // follow the network's actual address families again.
            writeIfChanged(File(paths.rootfsDir, "etc/gai.conf"),
                "# Managed by Husk: use the system RFC 6724 address ordering.\n")
            writeIfChanged(File(paths.rootfsDir, "etc/wgetrc"),
                "timeout = 20\ntries = 3\n")
            writeIfChanged(File(paths.rootfsDir, "etc/curlrc"),
                "--connect-timeout 20\n--retry 3\n--retry-delay 2\n")
            writeIfChanged(File(paths.rootfsDir, "etc/apt/apt.conf.d/99doro-network"),
                "Acquire::Retries \"3\";\n" +
                    "Acquire::http::Timeout \"20\";\n" +
                    "Acquire::https::Timeout \"20\";\n")
            if (previous != null && previous != snapshot.snapshot) {
                val dns = snapshot.resolvConf.lineSequence()
                    .filter { it.startsWith("nameserver") }
                    .joinToString(" ")
                    .ifEmpty { "(no dns)" }
                DesktopDiagnostics.append(app, TAG, "network changed -> $dns")
            }
        }
    }

    /**
     * B4: 宿主 Android 的 HTTP 代理（Wi-Fi 手动代理 / VPN 代理）转成 guest 环境变量。
     * guest 里的 GLib/Chromium/Firefox/apt/curl 只认环境变量，不会读 Android
     * ConnectivityManager；不注入就会出现「宿主能上网、容器里应用无连接」。
     * localhost / 127.0.0.1 / ::1 永不代理，避免 OAuth localhost 回跳被绕进代理。
     * PAC 脚本无法用环境变量表达，不注入并保持静默（仅诊断里记录）。
     */
    fun proxyEnvironment(context: Context): Map<String, String> {
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return emptyMap()
        val proxy = runCatching { cm.defaultProxy }.getOrNull() ?: return emptyMap()
        val host = proxy.host?.trim().orEmpty()
        val port = proxy.port
        if (host.isEmpty() || port <= 0) return emptyMap()
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return emptyMap()
        // ProxyInfo 的用户名/密码 getter 是 @hide，普通应用读不到；认证代理只能
        // 由用户在 guest 里自行设置带凭据的环境变量。这里只接管无认证代理。
        val url = "http://$host:$port"
        val noProxy = "localhost,127.0.0.1,::1"
        return mapOf(
            "http_proxy" to url,
            "https_proxy" to url,
            "HTTP_PROXY" to url,
            "HTTPS_PROXY" to url,
            "all_proxy" to url,
            "ALL_PROXY" to url,
            "no_proxy" to noProxy,
            "NO_PROXY" to noProxy,
        )
    }

    private fun writeResolvConfIfOurs(app: Context, paths: ContainerPaths, desired: String) {
        val target = File(paths.rootfsDir, "etc/resolv.conf")
        val marker = File(paths.baseDir, ".doro-resolv-written")
        val current = runCatching { target.readText() }.getOrNull()
        val lastOurs = runCatching { marker.readText() }.getOrNull()
        // A user-edited resolv.conf is intentionally preserved, but record once so a
        // "no network after switching" report can tell custom DNS from a real fault.
        if (current != null && lastOurs != null && current != lastOurs && current != desired) {
            if (resolvSkipLogged.compareAndSet(false, true)) {
                DesktopDiagnostics.append(app, TAG, "resolv.conf preserved (user-edited); auto DNS not applied")
            }
            return
        }
        writeIfChanged(target, desired)
        writeIfChanged(marker, desired)
    }

    private fun writeIfChanged(file: File, text: String) {
        if (file.isFile && runCatching { file.readText() }.getOrNull() == text) return
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.${System.nanoTime()}.tmp")
        runCatching {
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }.onFailure {
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
        }
    }

    private data class Snapshot(val snapshot: String, val resolvConf: String)

    private fun buildSnapshot(context: Context): Snapshot {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val active = cm?.activeNetwork
        val lp = active?.let { cm.getLinkProperties(it) }
        val linkAddresses = lp?.linkAddresses.orEmpty()
        val has4 = linkAddresses.any { it.address is Inet4Address }
        val has6 = linkAddresses.any { it.address is Inet6Address }

        val interfaceNames = LinkedHashSet<String>()
        lp?.interfaceName?.trim()?.takeIf { it.isNotEmpty() }?.let(interfaceNames::add)
        lp?.routes?.forEach { route ->
            route.`interface`?.trim()?.takeIf { it.isNotEmpty() }?.let(interfaceNames::add)
        }
        if (interfaceNames.isEmpty() && linkAddresses.isNotEmpty()) {
            findInterfaceForAddresses(linkAddresses)?.let(interfaceNames::add)
        }
        val primaryInterface = lp?.interfaceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: interfaceNames.firstOrNull()

        val lines = ArrayList<String>()
        lines += "# husk-network-v1"
        for (name in interfaceNames) {
            val ni = runCatching { NetworkInterface.getByName(name) }.getOrNull()
            val loopback = name == "lo" || ni?.isLoopback == true
            var flags = 0
            if (ni?.isUp == true) flags = flags or 0x1 or 0x40
            if (loopback) {
                flags = flags or 0x8
            } else {
                if (ni?.isPointToPoint == true) flags = flags or 0x10 else flags = flags or 0x2
                flags = flags or 0x1000
            }
            if (!loopback && ni == null) flags = flags or 0x1 or 0x40 or 0x1000
            val mtu = runCatching { ni?.mtu ?: 1500 }.getOrDefault(1500)
            val mac = runCatching { ni?.hardwareAddress }.getOrNull()
                ?.takeIf { it.size == 6 }?.let(::hex) ?: "-"
            val index = runCatching { ni?.index ?: 0 }.getOrDefault(0)
            lines += "I $name $index $flags $mtu ${if (loopback) 772 else 1} $mac"
        }

        val addressInterface = primaryInterface
            ?: findInterfaceForAddresses(linkAddresses)
        if (addressInterface != null) {
            for (la in linkAddresses) {
                val bytes = la.address.address
                when (la.address) {
                    is Inet4Address -> if (bytes.size == 4) {
                        lines += "A4 $addressInterface ${hex(bytes)} ${la.prefixLength.coerceIn(0, 32)}"
                    }
                    is Inet6Address -> if (bytes.size == 16) {
                        lines += "A6 $addressInterface ${hex(bytes)} ${la.prefixLength.coerceIn(0, 128)}"
                    }
                }
            }
        }

        for (route in lp?.routes.orEmpty()) {
            // RouteInfo.getType() 是 API 33（Android 13）才公开的方法；Android 12 及以下
            // 调用会 NoSuchMethodError。旧系统 LinkProperties.routes 暴露的就是单播路由。
            val unicast = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                route.type == RouteInfo.RTN_UNICAST
            } else {
                true
            }
            if (!unicast) continue
            val destination: IpPrefix = route.destination
            val destBytes = destination.address.address
            val family = when (destBytes.size) {
                4 -> 4
                16 -> 6
                else -> continue
            }
            val iface = route.`interface`?.trim()?.takeIf { it.isNotEmpty() } ?: primaryInterface ?: continue
            val gateway = route.gateway
            val gatewayBytes = gateway?.address
            val hasGateway = gatewayBytes != null && gatewayBytes.size == destBytes.size && !gateway.isAnyLocalAddress
            val gwHex = if (hasGateway) hex(gatewayBytes) else "-"
            val addressBits = if (family == 4) 32 else 128
            val prefix = destination.prefixLength.coerceIn(0, addressBits)
            lines += "R$family $iface ${hex(destBytes)} $prefix $gwHex 0"
        }

        val dns = chooseDns(lp, active != null, has4, has6)
        val resolv = buildString {
            if (dns.isEmpty()) {
                append("# Husk: no active DNS server\n")
            } else {
                dns.forEach { append("nameserver ").append(it).append('\n') }
            }
            append("options timeout:3 attempts:2\n")
        }
        return Snapshot(lines.joinToString("\n", postfix = "\n"), resolv)
    }

    private fun findInterfaceForAddresses(addresses: List<LinkAddress>): String? {
        val wanted = addresses.map { it.address.address }.toSet()
        val interfaces = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces())
        }.getOrNull() ?: return null
        return interfaces.firstOrNull { ni ->
            runCatching {
                Collections.list(ni.inetAddresses).any { it.address in wanted }
            }.getOrDefault(false)
        }?.name
    }

    private fun chooseDns(
        lp: LinkProperties?,
        hasNetwork: Boolean,
        has4: Boolean,
        has6: Boolean,
    ): List<String> {
        val ipv4 = ArrayList<String>()
        val ipv6 = ArrayList<String>()
        for (address in lp?.dnsServers.orEmpty()) {
            val host = address.hostAddress?.trim() ?: continue
            when (address) {
                is Inet4Address -> ipv4 += host
                is Inet6Address -> {
                    // A scoped/link-local resolver is only usable with the
                    // interface scope; global and ULA resolvers are portable.
                    if (!address.isLinkLocalAddress) ipv6 += host.substringBefore('%')
                }
            }
        }
        val selected = ArrayList<String>()
        selected += ipv4
        selected += ipv6
        // Only use the neutral fallback when the active network did not give
        // us a resolver. Never inject IPv4 into an IPv6-only network (or vice
        // versa): that turns a working network into a timeout.
        if (selected.isEmpty() && hasNetwork) {
            if (has6 && !has4) {
                selected += listOf("2400:3200::1", "2402:4e00::")
            } else if (has4) {
                selected += listOf("223.5.5.5", "119.29.29.29")
            } else {
                selected += listOf("223.5.5.5", "119.29.29.29", "2400:3200::1")
            }
        }
        return selected.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(3)
    }

    private fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            out.append(digits[v ushr 4])
            out.append(digits[v and 0x0f])
        }
        return out.toString()
    }
}
