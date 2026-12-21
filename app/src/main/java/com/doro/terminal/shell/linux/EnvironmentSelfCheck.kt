package com.doro.terminal.shell.linux

import android.content.Context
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
            get() = "正常 ${count(State.OK)} · 注意 ${count(State.WARN)} · " +
                "失败 ${count(State.FAIL)} · 跳过 ${count(State.SKIP)}"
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
            items += Item("guest 自检", State.SKIP, "容器还没初始化，或拿不到 guest 输出")
        } else {
            val parsed = parseGuest(guestOut)
            if (parsed.isEmpty()) {
                items += Item("guest 自检", State.SKIP, "脚本没有产出结果（输出被截断或 shell 起不来）")
            } else {
                items += parsed
            }
        }
        return Report(items, text(items))
    }

    fun text(items: List<Item>): String = buildString {
        appendLine("LinuxHub 环境自检")
        appendLine("时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())}")
        appendLine("设备：${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE}")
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
            Item(parts[2].trim(), state, parts[3].trim())
        }
        .toList()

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
            Item("根文件系统", State.OK, rootfs.path)
        } else {
            Item("根文件系统", State.FAIL, "缺失：${rootfs.path}")
        }

        val loader = File(base, "husk/libld.so")
        val loaderHash = sha256(loader)
        out += when {
            loaderHash == null -> Item("加载器", State.FAIL, "缺失：${loader.path}")
            loaderHash == HuskRuntime.LOADER_SHA256 -> Item("加载器", State.OK, loaderHash.take(12))
            else -> Item(
                "加载器", State.FAIL,
                "不是本版该有的那个：${loaderHash.take(12)} ≠ ${HuskRuntime.LOADER_SHA256.take(12)}",
            )
        }

        val libcHash = sha256(File(rootfs, "usr/lib/aarch64-linux-gnu/libc.so.6"))
        out += when (libcHash) {
            null -> Item("guest libc", State.FAIL, "缺失")
            HuskRuntime.LIBC_PATCHED_SHA256 -> Item("guest libc", State.OK, "自编译补丁版")
            else -> Item("guest libc", State.FAIL, "不是补丁版（${libcHash.take(12)}）：fork 会死在 seccomp")
        }

        val warm = HuskRuntime.cacheWarmValid(base, HuskRuntime.cacheWarmStamp(context))
        out += if (warm) {
            Item("速度缓存", State.OK, "预热已完成，本会话三层全开（NR_PERF_CACHE=7）")
        } else {
            Item("速度缓存", State.WARN, "还没预热：首启故意关缓存（防 139），重开一次桌面即开")
        }

        val mime = File(rootfs, "home/${username(context)}/.config/mimeapps.list")
        out += if (mime.isFile) {
            val html = mime.readLines().firstOrNull { it.startsWith("text/html=") }
                ?.removePrefix("text/html=")?.trim()
            Item("默认浏览器", State.OK, html ?: "没写 text/html（交给系统默认）")
        } else {
            Item("默认浏览器", State.SKIP, "还没有 mimeapps.list（新容器，正常）")
        }

        val gpu = File(rootfs, "etc/husk/gpu-model")
        out += if (gpu.isFile) {
            Item("GPU 型号", State.OK, gpu.readText().trim())
        } else {
            Item("GPU 型号", State.WARN, "没有 /etc/husk/gpu-model（初始化没跑到 GPU 这一步？）")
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
          printf 'CK|ok|lstat 软链|dash [ -h ] 认得出 /usr/bin/soffice 是软链\n'
        else
          printf 'CK|fail|lstat 软链|dash [ -h ] 返回假：父目录缓存快路又把 NOFOLLOW 吃掉了\n'
        fi
        # 2 /sdcard 上的 .. 折叠 + mkdir -p
        if mkdir -p /sdcard/Android/data/com.linuxhub.myth/files/tmp/selfcheck 2>/dev/null; then
          if [ -d /sdcard/Android/data/com.linuxhub.myth/files/tmp/selfcheck ]; then
            printf 'CK|ok|共享存储写入|/sdcard 下 mkdir -p 真的建出来了\n'
          else
            printf 'CK|fail|共享存储写入|mkdir 返回 0 但目录不存在（.. 折叠又坏了）\n'
          fi
        else
          printf 'CK|warn|共享存储写入|/sdcard 不可写（未授权存储权限？）\n'
        fi
        # 3 env -i 后是否还活着（Android seccomp 那条）
        if env -i /bin/sh -c 'exit 0' >/dev/null 2>&1; then
          printf 'CK|ok|env -i|清空环境后子进程仍能起（Bad system call 没回来）\n'
        else
          printf 'CK|fail|env -i|清空环境后子进程被打死（159 / Bad system call）\n'
        fi
        # 4 exec 策略日志
        if [ -f /tmp/nr-execpolicy.log ]; then
          tail -1 /tmp/nr-execpolicy.log | sed 's/^/CK|ok|exec 策略|最新一条：/'
        else
          printf 'CK|skip|exec 策略|还没跑过 Chromium 系程序，没有注入日志\n'
        fi
        # 5 CodeBuddy Code
        if command -v codebuddy >/dev/null 2>&1; then
          codebuddy --version 2>/dev/null | head -1 | sed 's/^/CK|ok|CodeBuddy|/'
        else
          printf 'CK|warn|CodeBuddy|没有 /usr/local/bin/codebuddy（离线资产没装？）\n'
        fi
        # 6 sudo
        if sudo -n true 2>/dev/null; then
          printf 'CK|ok|sudo|免密可用\n'
        else
          printf 'CK|warn|sudo|不可用（apt 安装会失败）\n'
        fi
        # 7 图形会话
        if [ -S /tmp/runtime-husk/wayland-0 ]; then
          printf 'CK|ok|Wayland|/tmp/runtime-husk/wayland-0 在\n'
        else
          printf 'CK|skip|Wayland|桌面没在跑（从 App 里进一次桌面再测）\n'
        fi
        if pgrep -x gnome-shell >/dev/null 2>&1; then
          printf 'CK|ok|桌面进程|gnome-shell 在跑\n'
        else
          printf 'CK|skip|桌面进程|gnome-shell 没在跑\n'
        fi
        # 8 音频
        if pgrep -x pulseaudio >/dev/null 2>&1; then
          printf 'CK|ok|音频|pulseaudio 在跑\n'
        else
          printf 'CK|warn|音频|pulseaudio 没在跑（会没声音）\n'
        fi
        # 9 GPU 节点
        if [ -e /dev/kgsl-3d0 ]; then
          printf 'CK|ok|GPU 节点|/dev/kgsl-3d0 可访问\n'
        else
          printf 'CK|warn|GPU 节点|没有 /dev/kgsl-3d0（软件渲染）\n'
        fi
        # 10 相机节点
        if ls /dev/video* >/dev/null 2>&1; then
          printf 'CK|ok|相机节点|/dev/video* 有设备\n'
        else
          printf 'CK|warn|相机节点|没有 /dev/video*（相机应用会打不开）\n'
        fi
        # 11 DNS
        if getent hosts registry.npmjs.org >/dev/null 2>&1; then
          printf 'CK|ok|DNS|registry.npmjs.org 可解析\n'
        else
          printf 'CK|warn|DNS|解析失败（npm/CodeBuddy 联网会挂）\n'
        fi
        # 12 磁盘余量
        df -h / | tail -1 | sed 's/^/CK|ok|磁盘|/'
        printf 'CK|ok|自检结束|guest 脚本跑完\n'
    """.trimIndent()
}
