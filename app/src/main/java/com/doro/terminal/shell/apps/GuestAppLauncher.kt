package com.doro.terminal.shell.apps

import android.content.Context
import com.doro.terminal.shell.linux.LinuxContainerManager

/**
 * 实验室 · 「deb 应用上桌面」点开之后的第一档：**在已经跑起来的会话里，直接把那个
 * 程序拉起来**。
 *
 * 说清楚它不是什么：这一档**不是**"最小链路"——底层还是完整会话（gnome-shell 合成器
 * 已经在跑）。真·最小链路（不启 shell、只起合成器 + 那一个程序）要单独验 mutter 能不能
 * 独立跑，没验之前不假装做到了。
 *
 * 为什么要单独拼环境：`gtk-launch` 从会话外启动时拿不到 `WAYLAND_DISPLAY`
 * / `XDG_RUNTIME_DIR`，GTK 会退回 X11，然后 "Failed to open display"。这里把会话里
 * 那几个变量显式补上，走的就是会话自己那条 Wayland。
 */
internal object GuestAppLauncher {

    /** `~/.local/share/applications` 里的 id 就是文件名去掉 `.desktop`。 */
    fun desktopId(entry: GuestGuiApps.Entry): String = entry.source.removeSuffix(".desktop")

    /** 纯函数，方便单测和排错时逐行对照。 */
    fun script(entry: GuestGuiApps.Entry, user: String): String {
        val id = desktopId(entry)
        val env = "XDG_RUNTIME_DIR=/tmp/runtime-$user " +
            "WAYLAND_DISPLAY=wayland-0 GDK_BACKEND=wayland " +
            "XDG_CURRENT_DESKTOP=ubuntu:GNOME HOME=/home/$user " +
            "XDG_DATA_DIRS=/usr/local/share:/usr/share"
        val exec = entry.exec
            .replace(Regex("""\s*%[fFuUdDnNickvm]"""), "")
            .trim()
            .ifEmpty { "/usr/bin/$id" }
        val quoted = "'" + exec.replace("'", "'\\''") + "'"
        val quotedId = "'" + id.replace("'", "'\\''") + "'"
        return """
            # 会话没在跑就没得开：先看 socket
            if [ ! -S /tmp/runtime-$user/wayland-0 ]; then
              echo "NO_SESSION"
              exit 3
            fi
            if command -v gtk-launch >/dev/null 2>&1; then
              setsid nohup env $env gtk-launch $quotedId >/tmp/linuxhub-guestapp.log 2>&1 &
            else
              setsid nohup env $env /bin/sh -c $quoted >/tmp/linuxhub-guestapp.log 2>&1 &
            fi
            sleep 3
            # 活着的进程（能对上 id 或 exec 里的第一个词）
            pgrep -fa $quotedId 2>/dev/null | head -3
            echo "--- log ---"
            tail -8 /tmp/linuxhub-guestapp.log 2>/dev/null
        """.trimIndent()
    }

    data class LaunchResult(val started: Boolean, val detail: String)

    fun launch(context: Context, entry: GuestGuiApps.Entry, user: String): LaunchResult =
        runCatching {
            val manager = LinuxContainerManager(context.applicationContext)
            val result = manager.executeContainerCommand(script(entry, user), timeoutMs = 30_000)
            val out = result.output.trim()
            when {
                out.contains("NO_SESSION") ->
                    LaunchResult(false, "桌面对话还没起来，先把桌面临起来再点")
                result.exitCode != 0 ->
                    LaunchResult(false, "启动脚本退出码 ${result.exitCode}：${out.takeLast(200)}")
                else -> LaunchResult(true, "已拉起（${entry.name}）")
            }
        }.getOrElse { LaunchResult(false, "启动失败：${it.message}") }
}
