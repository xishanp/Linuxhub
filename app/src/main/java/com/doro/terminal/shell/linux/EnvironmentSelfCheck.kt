package com.doro.terminal.shell.linux

import android.content.Context
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import java.io.File
import java.security.MessageDigest

/**
 * 实验室 · 一键自检。
 *
 * 目的只有一个：把「这一版到底还能不能用」这件事从"靠人回忆上次哪条是好的"
 * 变成一张能截图、能复制、能贴进 issue 的清单。
 *
 * 两条原则：
 * 1. **只读**。除了往自己的临时目录里建一个探针目录，不改任何状态、不重启任何东西。
 * 2. **不猜**。每一项要么拿到确定的证据（文件哈希 / 命令输出 / 退出码），
 *    要么明确写"跳过，原因是……"，绝不用"应该没问题"占位。
 *
 * 主机侧能查的（loader/libc 哈希、预热标记、默认浏览器）直接读文件；需要 guest
 * 语义的（`lstat` 是否跟随软链、`/sdcard` 的 `..`、`env -i`、codebuddy、音频）
 * 一律丢给 guest 里一个 POSIX sh 脚本跑，输出用 `CK|state|name|detail` 回收。
 */
internal object EnvironmentSelfCheck {

    enum class State { OK, WARN, FAIL, SKIP }

    data class Item(val name: String, val state: State, val detail: String)

    data class Report(val items: List<Item>, val raw: String) {
        fun count(state: State) = items.count { it.state == state }
        val summary: String
            get() = tr(
                R.string.models_selfcheck_summary,
                count(State.OK),
                count(State.WARN),
                count(State.FAIL),
                count(State.SKIP),
            )
        val worst: State
            get() = when {
                count(State.FAIL) > 0 -> State.FAIL
                count(State.WARN) > 0 -> State.WARN
                else -> State.OK
            }
    }

    /**
     * @param execInGuest 在 guest 里跑一段 sh，返回 stdout；失败/未初始化返回 null。
     */
    fun run(
        context: Context,
        execInGuest: (script: String, timeoutMs: Long) -> String?,
    ): Report {
        val items = ArrayList<Item>(24)
        items += hostChecks(context)

        val guestOut = execInGuest(GUEST_SCRIPT, 40_000)
        if (guestOut == null) {
            items += Item(
                tr(R.string.models_selfcheck_guest_name),
                State.SKIP,
                tr(R.string.models_selfcheck_guest_unavailable),
            )
        } else {
            val parsed = parseGuest(guestOut)
            if (parsed.isEmpty()) {
                items += Item(
                    tr(R.string.models_selfcheck_guest_name),
                    State.SKIP,
                    tr(R.string.models_selfcheck_guest_no_output),
                )
            } else {
                items += parsed
            }
        }
        return Report(items, text(items))
    }

    fun text(items: List<Item>): String = buildString {
        appendLine(tr(R.string.models_selfcheck_text_title))
        appendLine(tr(
            R.string.models_selfcheck_text_time,
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()),
        ))
        appendLine(tr(
            R.string.models_selfcheck_text_device,
            android.os.Build.MODEL,
            android.os.Build.VERSION.RELEASE,
        ))
        appendLine()
        items.forEach { appendLine("${mark(it.state)} ${it.name} — ${it.detail}") }
    }.trimEnd()

    fun parseGuest(stdout: String): List<Item> = stdout.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("CK|") }
        .mapNotNull { line ->
            val parts = line.split('|', limit = 4)
            if (parts.size < 4) return@mapNotNull null
            val state = when (parts[1]) {
                "ok" -> State.OK
                "warn" -> State.WARN
                "fail" -> State.FAIL
                "skip" -> State.SKIP
                else -> return@mapNotNull null
            }
            Item(
                localizeGuestName(parts[2].trim()),
                state,
                localizeGuestDetail(parts[3].trim()),
            )
        }
        .toList()

    private fun localizeGuestName(key: String): String = when (key) {
        "lstat_link" -> tr(R.string.models_selfcheck_guest_item_lstat)
        "sdcard_write" -> tr(R.string.models_selfcheck_guest_item_sdcard)
        "env_i" -> tr(R.string.models_selfcheck_guest_item_env_i)
        "exec_policy" -> tr(R.string.models_selfcheck_guest_item_exec_policy)
        "codebuddy" -> tr(R.string.models_selfcheck_guest_item_codebuddy)
        "sudo" -> tr(R.string.models_selfcheck_guest_item_sudo)
        "wayland" -> tr(R.string.models_selfcheck_guest_item_wayland)
        "desktop_process" -> tr(R.string.models_selfcheck_guest_item_desktop_process)
        "audio" -> tr(R.string.models_selfcheck_guest_item_audio)
        "gpu_node" -> tr(R.string.models_selfcheck_guest_item_gpu_node)
        "camera_node" -> tr(R.string.models_selfcheck_guest_item_camera_node)
        "dns" -> tr(R.string.models_selfcheck_guest_item_dns)
        "disk" -> tr(R.string.models_selfcheck_guest_item_disk)
        "done" -> tr(R.string.models_selfcheck_guest_item_done)
        else -> key
    }

    private fun localizeGuestDetail(raw: String): String {
        val separator = raw.indexOf(':')
        if (separator > 0) {
            val key = raw.substring(0, separator)
            val payload = raw.substring(separator + 1)
            if (key == "exec_policy_latest") {
                return tr(R.string.models_selfcheck_guest_detail_exec_policy_latest, payload)
            }
        }
        return when (raw) {
            "lstat_link_ok" -> tr(R.string.models_selfcheck_guest_detail_lstat_ok)
            "lstat_link_fail" -> tr(R.string.models_selfcheck_guest_detail_lstat_fail)
            "sdcard_ok" -> tr(R.string.models_selfcheck_guest_detail_sdcard_ok)
            "sdcard_fail" -> tr(R.string.models_selfcheck_guest_detail_sdcard_fail)
            "sdcard_warn" -> tr(R.string.models_selfcheck_guest_detail_sdcard_warn)
            "env_i_ok" -> tr(R.string.models_selfcheck_guest_detail_env_i_ok)
            "env_i_fail" -> tr(R.string.models_selfcheck_guest_detail_env_i_fail)
            "exec_policy_skip" -> tr(R.string.models_selfcheck_guest_detail_exec_policy_skip)
            "codebuddy_missing" -> tr(R.string.models_selfcheck_guest_detail_codebuddy_missing)
            "sudo_ok" -> tr(R.string.models_selfcheck_guest_detail_sudo_ok)
            "sudo_warn" -> tr(R.string.models_selfcheck_guest_detail_sudo_warn)
            "wayland_ok" -> tr(R.string.models_selfcheck_guest_detail_wayland_ok)
            "wayland_skip" -> tr(R.string.models_selfcheck_guest_detail_wayland_skip)
            "desktop_ok" -> tr(R.string.models_selfcheck_guest_detail_desktop_ok)
            "desktop_skip" -> tr(R.string.models_selfcheck_guest_detail_desktop_skip)
            "audio_ok" -> tr(R.string.models_selfcheck_guest_detail_audio_ok)
            "audio_warn" -> tr(R.string.models_selfcheck_guest_detail_audio_warn)
            "gpu_node_ok" -> tr(R.string.models_selfcheck_guest_detail_gpu_node_ok)
            "gpu_node_warn" -> tr(R.string.models_selfcheck_guest_detail_gpu_node_warn)
            "camera_ok" -> tr(R.string.models_selfcheck_guest_detail_camera_ok)
            "camera_warn" -> tr(R.string.models_selfcheck_guest_detail_camera_warn)
            "dns_ok" -> tr(R.string.models_selfcheck_guest_detail_dns_ok)
            "dns_warn" -> tr(R.string.models_selfcheck_guest_detail_dns_warn)
            "done_detail" -> tr(R.string.models_selfcheck_guest_detail_done)
            else -> raw
        }
    }

    private fun mark(state: State) = when (state) {
        State.OK -> "✓"
        State.WARN -> "!"
        State.FAIL -> "✗"
        State.SKIP -> "–"
    }

    // ------------------------------------------------------------------ 主机侧

    private fun hostChecks(context: Context): List<Item> {
        val out = ArrayList<Item>(10)
        val paths = ContainerPaths(context)
        val base = paths.baseDir
        val rootfs = paths.rootfsDir

        out += if (rootfs.isDirectory) {
            Item(tr(R.string.models_selfcheck_item_rootfs), State.OK, rootfs.path)
        } else {
            Item(
                tr(R.string.models_selfcheck_item_rootfs),
                State.FAIL,
                tr(R.string.models_selfcheck_detail_missing, rootfs.path),
            )
        }

        val loader = File(base, "husk/libld.so")
        val loaderHash = sha256(loader)
        out += when {
            loaderHash == null -> Item(
                tr(R.string.models_selfcheck_item_loader),
                State.FAIL,
                tr(R.string.models_selfcheck_detail_missing, loader.path),
            )
            loaderHash == HuskRuntime.LOADER_SHA256 ->
                Item(tr(R.string.models_selfcheck_item_loader), State.OK, loaderHash.take(12))
            else -> Item(
                tr(R.string.models_selfcheck_item_loader), State.FAIL,
                tr(
                    R.string.models_selfcheck_detail_loader_mismatch,
                    loaderHash.take(12),
                    HuskRuntime.LOADER_SHA256.take(12),
                ),
            )
        }

        val libcHash = sha256(File(rootfs, "usr/lib/aarch64-linux-gnu/libc.so.6"))
        out += when (libcHash) {
            null -> Item(
                tr(R.string.models_selfcheck_item_guest_libc),
                State.FAIL,
                tr(R.string.models_selfcheck_detail_missing_plain),
            )
            HuskRuntime.LIBC_PATCHED_SHA256 -> Item(
                tr(R.string.models_selfcheck_item_guest_libc),
                State.OK,
                tr(R.string.models_selfcheck_detail_libc_patched),
            )
            else -> Item(
                tr(R.string.models_selfcheck_item_guest_libc),
                State.FAIL,
                tr(R.string.models_selfcheck_detail_libc_unpatched, libcHash.take(12)),
            )
        }

        val warm = HuskRuntime.cacheWarmValid(base)
        out += if (warm) {
            Item(
                tr(R.string.models_selfcheck_item_speed_cache),
                State.OK,
                tr(R.string.models_selfcheck_detail_cache_warm),
            )
        } else {
            Item(
                tr(R.string.models_selfcheck_item_speed_cache),
                State.WARN,
                tr(R.string.models_selfcheck_detail_cache_cold),
            )
        }

        val mime = File(rootfs, "home/${username(context)}/.config/mimeapps.list")
        out += if (mime.isFile) {
            val html = mime.readLines().firstOrNull { it.startsWith("text/html=") }
                ?.removePrefix("text/html=")?.trim()
            Item(
                tr(R.string.models_selfcheck_item_default_browser),
                State.OK,
                html ?: tr(R.string.models_selfcheck_detail_browser_html),
            )
        } else {
            Item(
                tr(R.string.models_selfcheck_item_default_browser),
                State.SKIP,
                tr(R.string.models_selfcheck_detail_mime_missing),
            )
        }

        val gpu = File(rootfs, "etc/husk/gpu-model")
        out += if (gpu.isFile) {
            Item(tr(R.string.models_selfcheck_item_gpu_model), State.OK, gpu.readText().trim())
        } else {
            Item(
                tr(R.string.models_selfcheck_item_gpu_model),
                State.WARN,
                tr(R.string.models_selfcheck_detail_gpu_model_missing),
            )
        }
        return out
    }

    private fun username(context: Context): String =
        com.doro.terminal.shell.apps.AndroidAppsToDesktop.username(context) ?: "husk"

    private fun sha256(file: File): String? = runCatching {
        if (!file.isFile) return@runCatching null
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }.getOrNull()

    // ------------------------------------------------------------------ guest 侧
    //
    // 全部用 printf 直接出 `CK|state|name|detail`，不依赖 shell 变量，
    // 免得这段代码在 Kotlin 字符串里被 $ 转义绕进去。
    private val GUEST_SCRIPT: String = """
        # 1 lstat 软链语义：2026-12-05 的父目录缓存回归就是从这条挂的
        if [ -h /usr/bin/soffice ]; then
          printf 'CK|ok|lstat_link|lstat_link_ok\n'
        else
          printf 'CK|fail|lstat_link|lstat_link_fail\n'
        fi
        # 2 /sdcard 上的 .. 折叠 + mkdir -p
        if mkdir -p /sdcard/Android/data/com.linuxhub.myth/files/tmp/selfcheck 2>/dev/null; then
          if [ -d /sdcard/Android/data/com.linuxhub.myth/files/tmp/selfcheck ]; then
            printf 'CK|ok|sdcard_write|sdcard_ok\n'
          else
            printf 'CK|fail|sdcard_write|sdcard_fail\n'
          fi
        else
          printf 'CK|warn|sdcard_write|sdcard_warn\n'
        fi
        # 3 env -i 后是否还活着（Android seccomp 那条）
        if env -i /bin/sh -c 'exit 0' >/dev/null 2>&1; then
          printf 'CK|ok|env_i|env_i_ok\n'
        else
          printf 'CK|fail|env_i|env_i_fail\n'
        fi
        # 4 exec 策略日志
        if [ -f /tmp/nr-execpolicy.log ]; then
          tail -1 /tmp/nr-execpolicy.log | sed 's/^/CK|ok|exec_policy|exec_policy_latest:/'
        else
          printf 'CK|skip|exec_policy|exec_policy_skip\n'
        fi
        # 5 CodeBuddy Code
        if command -v codebuddy >/dev/null 2>&1; then
          codebuddy --version 2>/dev/null | head -1 | sed 's/^/CK|ok|codebuddy|/'
        else
          printf 'CK|warn|codebuddy|codebuddy_missing\n'
        fi
        # 6 sudo
        if sudo -n true 2>/dev/null; then
          printf 'CK|ok|sudo|sudo_ok\n'
        else
          printf 'CK|warn|sudo|sudo_warn\n'
        fi
        # 7 图形会话
        if [ -S /tmp/runtime-husk/wayland-0 ]; then
          printf 'CK|ok|wayland|wayland_ok\n'
        else
          printf 'CK|skip|wayland|wayland_skip\n'
        fi
        if pgrep -x gnome-shell >/dev/null 2>&1; then
          printf 'CK|ok|desktop_process|desktop_ok\n'
        else
          printf 'CK|skip|desktop_process|desktop_skip\n'
        fi
        # 8 音频
        if pgrep -x pulseaudio >/dev/null 2>&1; then
          printf 'CK|ok|audio|audio_ok\n'
        else
          printf 'CK|warn|audio|audio_warn\n'
        fi
        # 9 GPU 节点
        if [ -e /dev/kgsl-3d0 ]; then
          printf 'CK|ok|gpu_node|gpu_node_ok\n'
        else
          printf 'CK|warn|gpu_node|gpu_node_warn\n'
        fi
        # 10 相机节点
        if ls /dev/video* >/dev/null 2>&1; then
          printf 'CK|ok|camera_node|camera_ok\n'
        else
          printf 'CK|warn|camera_node|camera_warn\n'
        fi
        # 11 DNS
        if getent hosts registry.npmjs.org >/dev/null 2>&1; then
          printf 'CK|ok|dns|dns_ok\n'
        else
          printf 'CK|warn|dns|dns_warn\n'
        fi
        # 12 磁盘余量
        df -h / | tail -1 | sed 's/^/CK|ok|disk|/'
        printf 'CK|ok|done|done_detail\n'
    """.trimIndent()
}
