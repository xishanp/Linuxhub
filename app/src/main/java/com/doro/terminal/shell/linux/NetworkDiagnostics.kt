package com.doro.terminal.shell.linux

import com.doro.terminal.shell.tr

import com.doro.terminal.shell.R

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import com.doro.terminal.shell.desktop.DesktopDiagnostics
import com.doro.terminal.shell.desktop.DesktopSessionService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * B1：网络诊断与一键导出。
 *
 * 用户报障里有几类只能靠现场日志区分的问题：
 *  - 微信读书“加载存在错误 / 更新提示无连接”；
 *  - ChatGPT 浏览器登录最后一步 `token exchange failed`；
 *  - 切后台后下载停住 / Agent 跑不了。
 *
 * 这份报告同时采集 Android 宿主侧（LinkProperties / NetworkCapabilities /
 * 省电与后台限制 / FGS / procState / 代理 / Private DNS）和容器内部
 * （/etc/resolv.conf、network.conf、ip addr/route、监听端口、DNS→TCP→TLS
 * 分层探测，IPv4 与 IPv6 分开测），写到「下载/LinuxHub-网络诊断-<时间>.txt」。
 * 只读采集，不改任何网络配置（HuskNetworkConfig.refresh 只是把当前网络重新快照一次）。
 */
object NetworkDiagnostics {
    private const val TAG = "net-diag"
    private const val GUEST_TIMEOUT_MS = 90_000L
    private const val MAX_OUTPUT_CHARS = 200_000

    private val stampFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val fileStampFormat = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    /** 收集完整诊断文本（会阻塞调用线程：网络探测最多几十秒，请在 IO 线程调用）。 */
    fun collect(context: Context): String {
        val app = context.applicationContext
        runCatching { HuskNetworkConfig.refresh(app) }
        val out = StringBuilder()
        out.appendLine(tr(R.string.diag_network_title))
        out.appendLine("generated=${stampFormat.format(Date())}")
        out.appendLine("app=${app.packageName} ${appVersion(app)}")
        out.appendLine()
        runCatching { out.append(androidSection(app)) }
            .onFailure { out.appendLine("ANDROID_DIAG_FAILED ${it.stackTraceToString()}") }
        out.appendLine()
        runCatching { out.append(containerHostSection(app)) }
            .onFailure { out.appendLine("HOST_FILES_DIAG_FAILED ${it.stackTraceToString()}") }
        out.appendLine()
        runCatching { out.append(guestSection(app)) }
            .onFailure { out.appendLine("GUEST_DIAG_FAILED ${it.stackTraceToString()}") }
        return out.toString()
    }

    /** 收集并导出到公共下载目录（失败时退回应用外部目录）；返回报告文本与落盘文件。 */
    fun collectAndExport(context: Context): Pair<String, File?> {
        val app = context.applicationContext
        val text = collect(app)
        val file = runCatching { export(app, text) }.getOrNull()
        DesktopDiagnostics.append(
            app,
            TAG,
            "network diagnostics ${if (file != null) "exported" else "export-failed"} " +
                "bytes=${text.length} path=${file?.path ?: "-"}",
        )
        return text to file
    }

    fun export(context: Context, text: String): File? {
        val name = tr(R.string.diag_network_file_prefix, fileStampFormat.format(Date()))
        val targets = ArrayList<File>()
        runCatching {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            targets += File(downloads, name)
        }
        context.getExternalFilesDir(null)?.let { targets += File(it, name) }
        for (target in targets) {
            val ok = runCatching {
                target.parentFile?.mkdirs()
                target.writeText(text, Charsets.UTF_8)
                target.isFile && target.length() > 0L
            }.getOrDefault(false)
            if (ok) return target
        }
        return null
    }

    // ---------------------------------------------------------------- Android

    private fun androidSection(context: Context): String {
        val sb = StringBuilder()
        sb.appendLine("== Android host ==")
        sb.appendLine(
            "device=${Build.MANUFACTURER} ${Build.MODEL} android=${Build.VERSION.RELEASE} " +
                "sdk=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.joinToString("/")}",
        )

        val pm = runCatching { context.getSystemService(PowerManager::class.java) }.getOrNull()
        val ignoringBattery = runCatching {
            pm?.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrNull()
        sb.appendLine(
            "power: batteryWhitelist=$ignoringBattery powerSave=${pm?.isPowerSaveMode} " +
                "interactive=${pm?.isInteractive}",
        )

        val am = runCatching { context.getSystemService(ActivityManager::class.java) }.getOrNull()
        val mem = ActivityManager.RunningAppProcessInfo()
        runCatching { ActivityManager.getMyMemoryState(mem) }
        val backgroundRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { am?.isBackgroundRestricted }.getOrNull()
        } else {
            null
        }
        sb.appendLine(
            "process: importance=${importanceName(mem.importance)}(${mem.importance}) " +
                "lastTrimLevel=${mem.lastTrimLevel} backgroundRestricted=$backgroundRestricted " +
                "desktopServiceRunning=${DesktopSessionService.isRunning}",
        )

        val cr = context.contentResolver
        val airplane = runCatching {
            Settings.Global.getInt(cr, Settings.Global.AIRPLANE_MODE_ON, 0)
        }.getOrDefault(0)
        val privateDnsMode = runCatching {
            Settings.Global.getString(cr, "private_dns_mode")
        }.getOrNull()
        val privateDnsSpec = runCatching {
            Settings.Global.getString(cr, "private_dns_specifier")
        }.getOrNull()
        val phantomMonitor = runCatching {
            Settings.Global.getInt(cr, "settings_enable_monitor_phantom_procs", -1)
        }.getOrDefault(-1)
        val maxPhantom = runCatching {
            Settings.Global.getInt(cr, "max_phantom_processes", -1)
        }.getOrDefault(-1)
        sb.appendLine(
            "settings: airplaneMode=$airplane privateDnsMode=${privateDnsMode ?: "-"} " +
                "privateDnsSpecifier=${privateDnsSpec ?: "-"} " +
                "phantomMonitor=$phantomMonitor maxPhantomProcesses=$maxPhantom",
        )

        val cm = runCatching { context.getSystemService(ConnectivityManager::class.java) }.getOrNull()
        if (cm == null) {
            sb.appendLine("connectivity: ConnectivityManager unavailable")
            return sb.toString()
        }
        sb.appendLine(
            "restrictBackgroundStatus=${restrictBackgroundName(cm.restrictBackgroundStatus)} " +
                "activeNetworkMetered=${cm.isActiveNetworkMetered}",
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { sb.appendLine("defaultProxy=${cm.defaultProxy}") }
        }

        val active = cm.activeNetwork
        sb.appendLine("activeNetwork=${active?.networkHandle ?: "none"}")
        val networks = runCatching { cm.allNetworks }.getOrDefault(emptyArray())
        sb.appendLine("allNetworks=${networks.size}")
        for (network in networks) appendNetwork(sb, cm, network)
        if (networks.isEmpty() && active != null) appendNetwork(sb, cm, active)

        appendProxyAndEnv(sb)
        return sb.toString()
    }

    private fun appendNetwork(sb: StringBuilder, cm: ConnectivityManager, network: Network) {
        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
        val lp = runCatching { cm.getLinkProperties(network) }.getOrNull()
        sb.appendLine(
            "network ${network.networkHandle}: transports=${caps?.let(::transportNames) ?: "?"} " +
                "caps=${caps?.let(::capabilityNames) ?: "?"}",
        )
        if (lp != null) appendLinkProperties(sb, lp)
    }

    private fun appendLinkProperties(sb: StringBuilder, lp: LinkProperties) {
        sb.appendLine(
            "  iface=${lp.interfaceName ?: "-"} mtu=${lp.mtu} dns=${lp.dnsServers.joinToString(",") { it.hostAddress ?: "?" }} " +
                "domains=${lp.domains ?: "-"} proxy=${lp.httpProxy ?: "-"}",
        )
        sb.appendLine(
            "  addrs=${
                lp.linkAddresses.joinToString(",") { "${it.address?.hostAddress ?: "?"}/${it.prefixLength}" }
            }",
        )
        sb.appendLine(
            "  routes=${
                lp.routes.joinToString(" | ") { route ->
                    "${route.destination} iface=${route.`interface` ?: "-"} gw=${route.gateway?.hostAddress ?: "-"}"
                }
            }",
        )
    }

    private fun appendProxyAndEnv(sb: StringBuilder) {
        val props = listOf("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort")
            .mapNotNull { key -> System.getProperty(key)?.let { "$key=$it" } }
        sb.appendLine("jvmProxyProps=${props.joinToString(",").ifEmpty { "-" }}")
        val env = System.getenv().entries
            .filter { it.key.contains("proxy", ignoreCase = true) }
            .sortedBy { it.key }
            .joinToString(",") { "${it.key}=${it.value}" }
        sb.appendLine("appEnvProxy=${env.ifEmpty { "-" }}")
    }

    private fun transportNames(caps: NetworkCapabilities): String {
        val names = ArrayList<String>()
        val known = listOf(
            NetworkCapabilities.TRANSPORT_CELLULAR to "CELLULAR",
            NetworkCapabilities.TRANSPORT_WIFI to "WIFI",
            NetworkCapabilities.TRANSPORT_BLUETOOTH to "BLUETOOTH",
            NetworkCapabilities.TRANSPORT_ETHERNET to "ETHERNET",
            NetworkCapabilities.TRANSPORT_VPN to "VPN",
            NetworkCapabilities.TRANSPORT_WIFI_AWARE to "WIFI_AWARE",
            NetworkCapabilities.TRANSPORT_LOWPAN to "LOWPAN",
            NetworkCapabilities.TRANSPORT_USB to "USB",
        )
        for ((value, name) in known) if (caps.hasTransport(value)) names += name
        return names.joinToString(",").ifEmpty { "NONE" }
    }

    private fun capabilityNames(caps: NetworkCapabilities): String {
        val names = ArrayList<String>()
        val known = listOf(
            NetworkCapabilities.NET_CAPABILITY_INTERNET to "INTERNET",
            NetworkCapabilities.NET_CAPABILITY_VALIDATED to "VALIDATED",
            NetworkCapabilities.NET_CAPABILITY_NOT_METERED to "NOT_METERED",
            NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED to "NOT_RESTRICTED",
            NetworkCapabilities.NET_CAPABILITY_NOT_VPN to "NOT_VPN",
            NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING to "NOT_ROAMING",
            NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL to "CAPTIVE_PORTAL",
        )
        for ((value, name) in known) if (caps.hasCapability(value)) names += name
        return names.joinToString(",").ifEmpty { "NONE" }
    }

    private fun restrictBackgroundName(status: Int): String = when (status) {
        ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED -> "DISABLED"
        ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> "WHITELISTED"
        ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> "ENABLED(data-saver)"
        else -> "UNKNOWN($status)"
    }

    private fun importanceName(importance: Int): String = when (importance) {
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "FOREGROUND"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "FOREGROUND_SERVICE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "PERCEPTIBLE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "VISIBLE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "SERVICE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "CACHED"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_BACKGROUND -> "BACKGROUND"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_EMPTY -> "EMPTY"
        else -> "IMPORTANCE_$importance"
    }

    @Suppress("DEPRECATION")
    private fun appVersion(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "versionName=${info.versionName} versionCode=${info.longVersionCode}"
    }.getOrDefault("version=unknown")

    // ------------------------------------------------------------------ guest

    /**
     * network.conf 是宿主写给 Husk loader 的快照（NR_NETWORK_CONFIG），位于
     * Android 应用的私有目录，guest 里的 `$NR_NETWORK_CONFIG` 只是宿主路径，
     * 容器内读不到，所以只能由宿主读出来放进报告。
     */
    private fun containerHostSection(context: Context): String {
        val paths = ContainerPaths(context)
        val sb = StringBuilder()
        sb.appendLine("== Container host files ==")
        val conf = File(paths.baseDir, "network.conf")
        sb.appendLine("network.conf path=${conf.path} exists=${conf.isFile}")
        if (conf.isFile) {
            val text = runCatching { conf.readText() }.getOrNull()
            if (text != null) {
                text.lineSequence().take(80).forEach { sb.appendLine("  $it") }
            } else {
                sb.appendLine("  (unreadable)")
            }
        }
        return sb.toString()
    }

    private fun guestSection(context: Context): String {
        val manager = LinuxContainerManager(context)
        if (!manager.isInitialized()) {
            return "== Guest ==\nnot initialized\n"
        }
        val script = guestProbeScript()
        val result = manager.executeContainerCommand(
            script,
            timeoutMs = GUEST_TIMEOUT_MS,
            maxOutputChars = MAX_OUTPUT_CHARS,
        )
        return buildString {
            appendLine("== Guest (Husk) ==")
            appendLine("exitCode=${result.exitCode} timedOut=${result.timedOut} truncated=${result.truncated} durationMs=${result.durationMs}")
            if (result.exitCode != 0 && result.output.isBlank()) {
                appendLine("(no output)")
            }
            appendLine(result.output.trimEnd())
        }
    }

    /**
     * 容器内只读探测。用 `@D@` 占位美元符，避免 Kotlin 字符串模板与 shell 变量冲突。
     */
    private fun guestProbeScript(): String = """
        echo "-- user"; id; hostname
        echo "-- os"; grep '^PRETTY_NAME=' /etc/os-release 2>/dev/null || true
        echo "-- resolv.conf"; ls -l /etc/resolv.conf 2>&1; cat /etc/resolv.conf 2>&1
        echo "-- gai.conf"; grep -v '^#' /etc/gai.conf 2>/dev/null | grep -v '^$' | head -20
        echo "-- hosts"; cat /etc/hosts 2>&1
        echo "-- network.conf"; printf 'NR_NETWORK_CONFIG=%s\n' "@D@NR_NETWORK_CONFIG"
        echo "-- ip addr"; ip -br addr 2>&1 | head -30
        echo "-- ip -6 addr"; ip -6 -br addr 2>&1 | head -30
        echo "-- ip route"; ip route 2>&1 | head -30
        echo "-- ip -6 route"; ip -6 route 2>&1 | head -30
        echo "-- if_inet6"; cat /proc/net/if_inet6 2>&1 | head -20
        echo "-- ipv6_route"; head -20 /proc/net/ipv6_route 2>&1
        echo "-- getent v4"; getent ahostsv4 www.baidu.com 2>&1 | head -3
        echo "-- getent v6"; getent ahostsv6 www.baidu.com 2>&1 | head -3
        echo "-- proxy env"; env | grep -iE '^(http|https|all|no)_proxy=' 2>&1 | sed -E 's#(://)[^/@]*@#\1***@#' | head -10
        echo "-- mime"; xdg-mime query default application/vnd.appimage 2>&1; xdg-mime query default application/x-iso9660-appimage 2>&1; xdg-mime query default x-scheme-handler/https 2>&1
        echo "-- open handlers"; command -v xdg-open gio firefox 2>&1
        echo "-- linuxhub env"; env | grep -E '^(QTWEBENGINE_DISABLE_SANDBOX|APPIMAGE_EXTRACT_AND_RUN|LINUXHUB_CHROMIUM_GPU|GLIBC_TUNABLES)=' 2>&1 | sort
        echo "-- listeners"; ss -ltn 2>&1 | head -40
        echo "-- probes"
        for u in https://www.baidu.com https://api.github.com https://auth.openai.com https://weread.qq.com; do
          for fam in 4 6; do
            curl -@D@fam -sS -m 4 -o /dev/null -w "probe v@D@fam @D@u code=%{http_code} dns=%{time_namelookup} conn=%{time_connect} tls=%{time_appconnect} total=%{time_total} err=%{errormsg}\n" "@D@u" 2>&1 || true
          done
        done
        echo "-- openai token endpoint body"
        curl -4 -sS -m 6 -D /tmp/lh-oa-head -o /tmp/lh-oa-body -X POST https://auth.openai.com/oauth/token 2>/dev/null || true
        head -1 /tmp/lh-oa-head 2>/dev/null; head -c 240 /tmp/lh-oa-body 2>/dev/null; echo
        echo "-- done"
    """.trimIndent().replace("@D@", "\u0024")
}
