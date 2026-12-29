package com.doro.terminal.shell.linux

import com.doro.terminal.shell.GuestLocale
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr

/**
 * Ubuntu 24.04 GNOME 46 X11 launch strategy.
 *
 * The official Ubuntu packages provide Mutter 46's X11 compositor backend. The
 * session therefore follows GNOME-Termux's proven principle directly: launch
 * GNOME Shell in a private D-Bus session against the existing Lorie X11
 * display, without GDM, Wayland, Weston, or gnome-session.
 */
internal object GnomeDesktopCompatibility {
    const val SESSION_NAME = "Ubuntu"
    const val SHELL_MODE = "linuxhub-ubuntu-min"
    internal const val SYSTEM_BUS_ADDRESS = "unix:path=/run/dbus/system_bus_socket"
    internal const val OVERLAY_ROOT = "/usr/local/share/linuxhub/gnome-shell-overlay"
    internal const val OVERLAY_RESOURCE_ROOT = "$OVERLAY_ROOT/org/gnome/shell"
    internal const val SYSTEM_BUS_CONFIG = "/usr/local/share/linuxhub/linuxhub-system-bus.conf"
    internal const val SESSION_BUS_CONFIG_TEMPLATE =
        "/usr/local/share/linuxhub/linuxhub-session-bus.conf.in"
    private const val SESSION_BUS_ABSTRACT_PREFIX = "linuxhub-session-bus-"

    /** Resolve a guest account's numeric uid from /etc/passwd (not `id -u`). */
    private fun uidLookupSnippet(username: String, varName: String): String {
        val user = quote(username)
        return "$varName=\$(awk -F: -v u=$user '\$1==u {print \$3; exit}' /etc/passwd 2>/dev/null || true); " +
            "case \"\$$varName\" in ''|*[!0-9]*) $varName=\$(awk -F: '\$3>=1000 && \$3<65534 {print \$3; exit}' /etc/passwd 2>/dev/null || true);; esac; " +
            "case \"\$$varName\" in ''|*[!0-9]*) $varName=1000;; esac; "
    }

    /**
     * Start polkitd on the private system bus as the guest root identity and
     * verify that org.freedesktop.PolicyKit1 is actually owned. A stale
     * non-owning polkitd used to make the pgrep guard skip the restart forever.
     */
    private const val POLKIT_SERVICES_SCRIPT =
        "doro_polkit_owner() { " +
            "dbus-send --system --dest=org.freedesktop.DBus --type=method_call --print-reply " +
            "/ org.freedesktop.DBus.NameHasOwner string:org.freedesktop.PolicyKit1 2>/dev/null " +
            "| grep -q 'boolean true'; }; " +
            "if [ -x /usr/lib/polkit-1/polkitd ]; then " +
            "if ! doro_polkit_owner; then " +
            "pkill -x polkitd 2>/dev/null || true; " +
            "NR_FAKE_UID=0 NR_FAKE_GID=0 /usr/lib/polkit-1/polkitd --no-debug " +
            ">/tmp/doro-polkitd.log 2>&1 & " +
            "doro_polkit_try=0; " +
            "while [ \"\$doro_polkit_try\" -lt 30 ]; do " +
            "if doro_polkit_owner; then break; fi; " +
            "doro_polkit_try=\$((doro_polkit_try + 1)); sleep 0.1; done; fi; " +
            "if doro_polkit_owner; then " +
            "printf 'polkitd=ready owner=org.freedesktop.PolicyKit1\\n' " +
            ">>/tmp/doro-polkitd-status.log; " +
            "else printf 'polkitd=unavailable owner=missing\\n' " +
            ">>/tmp/doro-polkitd-status.log; fi; " +
            "else printf 'polkitd=missing binary=/usr/lib/polkit-1/polkitd\\n' " +
            ">>/tmp/doro-polkitd-status.log; fi"

    /**
     * D-Bus 只在启动或收到 SIGHUP 时读取 servicedir，而且先命中的 service
     * 文件生效。APK 每次起桌面都会更新 linuxhub-system-bus.conf（把
     * /usr/local/share/dbus-1/system-services 排在系统目录之前）和
     * PackageKit 覆盖文件；这里让已经活着的旧系统总线重载一次，并清掉
     * 早期以普通用户身份启动的 packagekitd，保证下一次激活走 fake root
     * 包装脚本。重复执行无副作用。
     */
    const val PACKAGEKIT_SERVICE_REFRESH =
        "doro_pk_dirty=0; " +
            "for doro_pk in \$(pgrep -x packagekitd 2>/dev/null); do " +
            "if ! tr '\\0' '\\n' </proc/\$doro_pk/environ 2>/dev/null " +
            "| grep -qx 'NR_FAKE_UID=0'; then " +
            "kill \$doro_pk 2>/dev/null || true; doro_pk_dirty=1; fi; done; " +
            "if [ -f /run/dbus/linuxhub-system-bus.pid ]; then " +
            "kill -HUP \$(cat /run/dbus/linuxhub-system-bus.pid 2>/dev/null || true) " +
            "2>/dev/null || true; fi; " +
            "printf 'packagekit_refresh stale_killed=%s\\n' \"\$doro_pk_dirty\" " +
            ">>/tmp/doro-packagekitd-status.log 2>/dev/null || true"

    fun systemServicesScript(): String =
        RustSessionControl.systemServicesScript() ?: legacySystemServicesScript()

    private fun legacySystemServicesScript(): String =
        "export DBUS_SYSTEM_BUS_ADDRESS=${quote(SYSTEM_BUS_ADDRESS)}; " +
            "mkdir -p /run/dbus; " +
            "doro_system_bus_ready=0; " +
            "if [ -S /run/dbus/system_bus_socket ] && " +
            "dbus-send --system --dest=org.freedesktop.DBus --type=method_call --print-reply " +
            "/ org.freedesktop.DBus.ListNames >/dev/null 2>&1; then " +
            "doro_system_bus_ready=1; " +
            "printf 'system_bus=reuse\\n' >>/tmp/doro-system-dbus.log; fi; " +
            "if [ \"\$doro_system_bus_ready\" -eq 0 ]; then " +
            "if [ -f /run/dbus/linuxhub-system-bus.pid ]; then " +
            "doro_old_system_pid=\$(cat /run/dbus/linuxhub-system-bus.pid 2>/dev/null || true); " +
            "if [ -n \"\$doro_old_system_pid\" ] && kill -0 \"\$doro_old_system_pid\" 2>/dev/null; then " +
            "kill -TERM \"\$doro_old_system_pid\" 2>/dev/null || true; " +
            "doro_stop_try=0; " +
            "while kill -0 \"\$doro_old_system_pid\" 2>/dev/null && " +
            "[ \"\$doro_stop_try\" -lt 20 ]; do " +
            "doro_stop_try=\$((doro_stop_try + 1)); sleep 0.1; done; " +
            "if kill -0 \"\$doro_old_system_pid\" 2>/dev/null; then " +
            "kill -KILL \"\$doro_old_system_pid\" 2>/dev/null || true; fi; fi; fi; " +
            "rm -f /run/dbus/system_bus_socket /run/dbus/pid /run/dbus/linuxhub-system-bus.pid; " +
            "test -f ${quote(SYSTEM_BUS_CONFIG)} " +
            "|| { printf 'system_bus=config_missing\\n' >>/tmp/doro-system-dbus.log; exit 1; }; " +
            "dbus-daemon --config-file=${quote(SYSTEM_BUS_CONFIG)} --fork --nopidfile --print-pid=1 " +
            "--address=\"\$DBUS_SYSTEM_BUS_ADDRESS\" 2>>/tmp/doro-system-dbus.log " +
            ">/run/dbus/linuxhub-system-bus.pid " +
            "|| { printf 'system_bus=start_failed\\n' >>/tmp/doro-system-dbus.log; exit 1; }; " +
            "doro_bus_try=0; " +
            "while [ \"\$doro_bus_try\" -lt 50 ]; do " +
            "if [ -S /run/dbus/system_bus_socket ] && " +
            "dbus-send --system --dest=org.freedesktop.DBus --type=method_call --print-reply " +
            "/ org.freedesktop.DBus.ListNames >/dev/null 2>&1; then break; fi; " +
            "doro_bus_try=\$((doro_bus_try + 1)); sleep 0.1; done; " +
            "if [ \"\$doro_bus_try\" -ge 50 ]; then " +
            "printf 'system_bus=unreachable attempts=%s\\n' \"\$doro_bus_try\" " +
            ">>/tmp/doro-system-dbus.log; exit 1; fi; " +
            "printf 'system_bus=ready pid=%s\\n' " +
            "\"\$(cat /run/dbus/linuxhub-system-bus.pid 2>/dev/null || true)\" " +
            ">>/tmp/doro-system-dbus.log; fi; " +
            "if ! dbus-send --system --dest=org.freedesktop.DBus --type=method_call --print-reply " +
            "/ org.freedesktop.DBus.NameHasOwner string:org.freedesktop.login1 2>/dev/null " +
            "| grep -q 'boolean true'; then " +
            "if [ -d /run/systemd/seats ] && ! rmdir /run/systemd/seats 2>/dev/null; then " +
            "printf 'logind=unavailable stale_seats=nonempty action=refuse_to_fake_logind\\n' " +
            ">>/tmp/doro-logind-capability.log; exit 1; fi; " +
            "printf 'logind=unavailable stale_seats=removed logind_features=disabled\\n' " +
            ">>/tmp/doro-logind-capability.log; fi; " +
            POLKIT_SERVICES_SCRIPT

    /**
     * 生成桌面会话脚本。**唯一路径是 WD（Wayland 直连）**：X11 已从启动链里移除，
     * 不再提供回退。
     */
    fun sessionScript(
        display: String,
        username: String,
        gpuMode: GpuRenderMode,
        busScope: String? = null,
        agentTmpDir: String = "/tmp",
        guestLocale: GuestLocale = GuestLocale.ZH,
    ): String {
        // 共享 GPU 结果只由 /etc/doro-gpu-mode + /etc/husk/gpu-env 决定。
        // Rust/legacy 会话脚本本身按同一结果选择硬件或显式软件路线。
        val sessionMode = if (gpuMode == GpuRenderMode.ZINK) GpuRenderMode.KGSL else gpuMode
        val rustBase = RustSessionControl.sessionScript(display, username, sessionMode)
        val base = rustBase ?: legacySessionScript(display, username, sessionMode, guestLocale)
        val zhBlock = "export LANG=zh_CN.UTF-8 LC_ALL=zh_CN.UTF-8 LANGUAGE=zh_CN:zh"
        val localizedBase = if (rustBase == null || guestLocale == GuestLocale.ZH) {
            base
        } else {
            base.replace(zhBlock, guestLocale.envExports).also { replaced ->
                check(replaced != base) { "Rust session script has no locale block to replace" }
            }
        }
        // 抽象 socket 名是整台设备共享的（没有 netns / pidns 隔离）。同一个用户名在
        // 两个安装（正式包 + 旧测试包）里会撞车：第二个会话 dbus-daemon 报
        // "Failed to bind socket linuxhub-session-bus-<user>: Address already in use"，
        // 整个 GNOME 以退出码 1 结束。加安装作用域（包名末段）后互不影响。
        val scoped = if (busScope.isNullOrBlank()) {
            localizedBase
        } else {
            localizedBase.replace(
                "$SESSION_BUS_ABSTRACT_PREFIX$username",
                "$SESSION_BUS_ABSTRACT_PREFIX$busScope-$username",
            )
        }
        // 共享 GPU 结果只能有一套：/etc/doro-gpu-mode 与 /etc/husk/gpu-env
        // 已经由完整桌面写入并注入。Rust/legacy 会话脚本本身只按这个结果
        // 选择硬件或显式软件路线，不再做任何二次字符串替换。
        return waylandDirect(scoped, agentTmpDir)
    }

    /**
     * 把 X11 会话脚本改写成 WD（Wayland 直连）会话：
     * gnome-shell 以 **Wayland 合成器**身份启动，通过 `HUSK_WD_SOCKET` 连到应用进程内的
     * 中转 daemon；没有 X server、没有 DISPLAY、没有 X 协议往返。
     *
     * 找不到 X11 启动点时直接抛错 —— 绝不允许「脚本没改成功却假装换了后端」。
     *
     * `--no-x11`：mutter 46 在没有 systemd user session 的环境里
     * （`sd_pid_get_user_unit()` 失败）会把 X11 display policy 判成 MANDATORY，
     * 于是强制拉起 Xwayland；Xwayland 一崩，整个 Shell 跟着 "X Wayland crashed;
     * exiting"。这台设备目前跑的就是「没有 systemd 用户会话」的现场，
     * 所以先显式关掉 Xwayland 让 Wayland 桌面本身跑通。
     * Xwayland（给 GTK3 / Java 老程序用）是下一道门，等 fd 传递那条修好再开。
     */
    /**
     * 进桌面前的「环境自检 + 固化」，幂等，每次会话执行一次。
     *
     * 为什么必须做：这几项以前只存在于我的临时操作里（手敲 gsettings、手拷库），
     * 重装/重进桌面就回到原样，于是同一个 bug 反复出现。这里一次性写死并留证据。
     *
     * 1. 关掉 Ubuntu Tiling Assistant —— 它在 `_onMoveFinished` 接管贴边，
     *    表现为「拖窗口松手回原位 / 缩成最小 / 被推到最左」，还会抛
     *    `Error in size change accounting`（husk-wd 账本 W24）。
     * 2. 把真正生效的桌面环境参数记进 /tmp/doro-desktop-freeze.log：
     *    mutter 库 sha、GPU 型号、gpu-env 行数、扩展禁用表、dock 位置、输入映射。
     */
    private val DESKTOP_FREEZE: String =
        "doro_freeze_desktop() { " +
            "gsettings set org.gnome.shell disabled-extensions \"[\'tiling-assistant@ubuntu.com\']\" " +
            ">/dev/null 2>&1 || true; " +
            "gsettings set org.gnome.mutter dynamic-workspaces true >/dev/null 2>&1 || true; " +
            "gsettings reset org.gnome.mutter num-workspaces >/dev/null 2>&1 || true; " +
            "{ echo \"== desktop freeze \$(date -u +%FT%TZ)\"; " +
            "echo \"mutter=\$(sha256sum /usr/lib/aarch64-linux-gnu/libmutter-14.so.0.0.0 2>/dev/null | cut -c1-16)\"; " +
            "echo \"gpu_model=\$(cat /etc/husk/gpu-model 2>/dev/null)\"; " +
            "echo \"gpu_env_lines=\$(grep -c . /etc/husk/gpu-env 2>/dev/null)\"; " +
            "echo \"ext_disabled=\$(gsettings get org.gnome.shell disabled-extensions 2>/dev/null)\"; " +
            "echo \"dock_pos=\$(gsettings get org.gnome.shell.extensions.dash-to-dock dock-position 2>/dev/null)\"; " +
            "echo \"input_map=\$([ -f /etc/husk/input-map.txt ] && echo ok || echo missing)\"; " +
            "} >>/tmp/doro-desktop-freeze.log 2>&1; }; doro_freeze_desktop; "

    private fun waylandDirect(script: String, agentTmpDir: String): String {
        val target = "exec /usr/bin/gnome-shell --x11 --replace --mode=$SHELL_MODE"
        check(script.contains(target)) { tr(R.string.final_desktop_x11_launch_missing) }
        return script
            .replace(
                target,
                DESKTOP_FREEZE + "unset DISPLAY; " +
                    "export TMPDIR=${quote(agentTmpDir)}; mkdir -p \"${'$'}TMPDIR\"; " +
                    "export HUSK_WD_SOCKET=${com.doro.terminal.shell.wd.WdBridge.GUEST_SOCKET}; " +
                    "export MOZ_ENABLE_WAYLAND=1; " +
                    "X11F=; [ -f /etc/husk/disable-xwayland ] && X11F=--no-x11; " +
                    "exec /usr/bin/gnome-shell --wayland \$X11F --mode=$SHELL_MODE",
            )
            .replace("XDG_SESSION_TYPE=x11", "XDG_SESSION_TYPE=wayland")
            .replace("GDK_BACKEND=x11 CLUTTER_BACKEND=x11", "GDK_BACKEND=wayland CLUTTER_BACKEND=wayland")
            // Rust 会话脚本仍在导出旧 X11 输入法变量。Wayland 下没有 XIM，
            // GTK3/Firefox 会因加载 xim 失败而不注册 Wayland text-input。
            .replace(
                "export XMODIFIERS=@im=fcitx GTK_IM_MODULE=xim QT_IM_MODULE=xim;",
                "unset XMODIFIERS GTK_IM_MODULE QT_IM_MODULE;",
            )
    }

    private fun legacySessionScript(
        display: String,
        username: String,
        gpuMode: GpuRenderMode,
        guestLocale: GuestLocale,
    ): String {
        val runtimeDir = "/tmp/runtime-$username"
        val sessionBusAbstract = "$SESSION_BUS_ABSTRACT_PREFIX$username"
        return "set -e; " +
            "export DISPLAY=${quote(display)}; " +
            "export doro_outer_display=${quote(display)}; " +
            "unset WAYLAND_DISPLAY SESSION_MANAGER; " +
            "${guestLocale.envExports}; " +
            "export XDG_RUNTIME_DIR=${quote(runtimeDir)}; " +
            // 宿主（真实 uid = root）会先预建 /tmp/runtime-<user>/{pulse,husk-media}，
            // 于是这个目录的属主是 **uid 0**。而 guest 的桌面用户是 husk(1000)：
            //   - PulseAudio 直接拒绝启动：XDG_RUNTIME_DIR ... 不属于本进程 (uid 1000)
            //   - Wayland socket 就在这个目录里，husk 打不开 → 新起的应用
            //     "Gtk-WARNING: Failed to open display" → 转圈 → 无声无窗口
            // 归属现在由 shim 按路径给出（P0，真机已核 /tmp/runtime-husk = 1000:1000），
            // 这里只建目录、归模式。
            "mkdir -p \"\$XDG_RUNTIME_DIR\"; " +
            "chmod 700 \"\$XDG_RUNTIME_DIR\"; " +
            uidLookupSnippet(username, "doro_session_uid") +
            "doro_user_run_dir=\"/run/user/\$doro_session_uid\"; " +
            "doro_session_bus_path=\"\$doro_user_run_dir/bus\"; " +
            "mkdir -p /run/user \"\$doro_user_run_dir\" 2>/dev/null || true; " +
            "chmod 755 /run/user 2>/dev/null || true; " +
            "chmod 700 \"\$doro_user_run_dir\" 2>/dev/null || true; " +
            "printf '%s\\n' \"\$XDG_RUNTIME_DIR\" > \"\$doro_user_run_dir/.linuxhub-session-owner\" 2>/dev/null || true; " +
            "ln -sfn \"../../..\$XDG_RUNTIME_DIR/wayland-0\" \"\$doro_user_run_dir/wayland-0\" 2>/dev/null || true; " +
            "ln -sfn \"../../..\$XDG_RUNTIME_DIR/pulse\" \"\$doro_user_run_dir/pulse\" 2>/dev/null || true; " +
            "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games; " +
            "export XDG_CURRENT_DESKTOP=ubuntu:GNOME XDG_SESSION_DESKTOP=ubuntu XDG_SESSION_TYPE=x11 DESKTOP_SESSION=ubuntu; " +
            "export GNOME_SHELL_SESSION_MODE=$SHELL_MODE; " +
            "export XDG_DATA_DIRS=/usr/local/share:/usr/share XDG_CONFIG_DIRS=/etc/xdg; " +
            "export GSETTINGS_SCHEMA_DIR=/usr/share/glib-2.0/schemas; " +
            "export GI_TYPELIB_PATH=/usr/lib/aarch64-linux-gnu/girepository-1.0:/usr/lib/girepository-1.0; " +
            "export GJS_PATH=/usr/share/gnome-shell LD_LIBRARY_PATH=/usr/lib/aarch64-linux-gnu:/usr/lib; " +
            "export XCURSOR_THEME=Yaru XCURSOR_SIZE=24; " +
            "export DBUS_SYSTEM_BUS_ADDRESS=${quote(SYSTEM_BUS_ADDRESS)}; " +
            "export GDK_BACKEND=x11 CLUTTER_BACKEND=x11 MUTTER_DEBUG_FORCE_KMS_MODE=0 MESA_NO_ERROR=1; " +
            "export G_RESOURCE_OVERLAYS=${quote("/org/gnome/shell=$OVERLAY_RESOURCE_ROOT")}; " +
            GpuRuntimeEnvironment.gnomeSessionShell(gpuMode) +
            // Wayland 原生输入法：旧的 xim/fcitx 变量会让 GTK3/Firefox 找不到
            // XIM（XWayland 已关），从而完全不注册 text-input，桌面里所有
            // GTK3 应用都失去输入法焦点。交给 GTK/Qt 默认的 Wayland IM。
            "unset XMODIFIERS GTK_IM_MODULE QT_IM_MODULE; " +
            "unset DBUS_SESSION_BUS_ADDRESS DBUS_SESSION_BUS_PID; " +
            "export doro_session_bus_abstract=${quote(sessionBusAbstract)}; " +
            "export DBUS_SESSION_BUS_ADDRESS=${quote("unix:abstract=$sessionBusAbstract")}; " +
            "doro_session_lock=\"\$XDG_RUNTIME_DIR/linuxhub-session-start.lock\"; " +
            "doro_lock_owned=0; " +
            "doro_release_session_lock() { " +
            "if [ \"\$doro_lock_owned\" -eq 1 ]; then " +
            "rm -f \"\$doro_session_lock/owner\"; " +
            "rmdir \"\$doro_session_lock\" 2>/dev/null || true; doro_lock_owned=0; fi; }; " +
            "doro_session_bus_reachable() { " +
            "dbus-send --bus=\"\$DBUS_SESSION_BUS_ADDRESS\" --dest=org.freedesktop.DBus " +
            "--type=method_call --print-reply / org.freedesktop.DBus.ListNames >/dev/null 2>&1; }; " +
            "doro_reuse_healthy_session() { " +
            "printf 'session=reuse pid=%s address=%s\\n' " +
            "\"\$(cat \"\$XDG_RUNTIME_DIR/linuxhub-session-bus.pid\" 2>/dev/null || true)\" " +
            "\"\$DBUS_SESSION_BUS_ADDRESS\" >>/tmp/doro-session-dbus.log; " +
            "doro_release_session_lock; trap - EXIT; " +
            "exec /bin/sh -c 'while sleep 3600; do :; done'; }; " +
            "doro_lock_try=0; " +
            "while ! mkdir \"\$doro_session_lock\" 2>/dev/null; do " +
            "if pgrep -x gnome-shell >/dev/null 2>&1 && doro_session_bus_reachable; then " +
            "doro_reuse_healthy_session; fi; " +
            "doro_lock_try=\$((doro_lock_try + 1)); " +
            "if [ \"\$doro_lock_try\" -ge 100 ]; then " +
            "doro_lock_owner=\$(cat \"\$doro_session_lock/owner\" 2>/dev/null || true); " +
            "if [ -z \"\$doro_lock_owner\" ] || ! kill -0 \"\$doro_lock_owner\" 2>/dev/null; then " +
            "rm -f \"\$doro_session_lock/owner\"; " +
            "rmdir \"\$doro_session_lock\" 2>/dev/null || true; " +
            "if mkdir \"\$doro_session_lock\" 2>/dev/null; then doro_lock_owned=1; break; fi; fi; " +
            "printf 'session_bus=lock_timeout lock=%s owner=%s\\n' " +
            "\"\$doro_session_lock\" \"\$doro_lock_owner\" >>/tmp/doro-session-dbus.log; exit 1; fi; " +
            "sleep 0.1; done; " +
            "if [ \"\$doro_lock_owned\" -eq 0 ]; then " +
            "doro_lock_owned=1; printf '%s\\n' \"\$\$\" > \"\$doro_session_lock/owner\"; fi; " +
            "trap 'doro_release_session_lock' EXIT; " +
            "if pgrep -x gnome-shell >/dev/null 2>&1 && doro_session_bus_reachable; then " +
            "doro_reuse_healthy_session; fi; " +
            "if doro_session_bus_reachable; then " +
            "printf 'session_bus=reuse pid=%s\\n' " +
            "\"\$(cat \"\$XDG_RUNTIME_DIR/linuxhub-session-bus.pid\" 2>/dev/null || true)\" " +
            ">>/tmp/doro-session-dbus.log; " +
            "else " +
            "if [ -f \"\$XDG_RUNTIME_DIR/linuxhub-session-bus.pid\" ]; then " +
            "doro_old_session_pid=\$(cat \"\$XDG_RUNTIME_DIR/linuxhub-session-bus.pid\" 2>/dev/null || true); " +
            "if [ -n \"\$doro_old_session_pid\" ] && kill -0 \"\$doro_old_session_pid\" 2>/dev/null; then " +
            "kill -TERM \"\$doro_old_session_pid\" 2>/dev/null || true; " +
            "doro_stop_try=0; " +
            "while kill -0 \"\$doro_old_session_pid\" 2>/dev/null && [ \"\$doro_stop_try\" -lt 20 ]; do " +
            "doro_stop_try=\$((doro_stop_try + 1)); sleep 0.1; done; " +
            "if kill -0 \"\$doro_old_session_pid\" 2>/dev/null; then " +
            "kill -KILL \"\$doro_old_session_pid\" 2>/dev/null || true; fi; fi; fi; " +
            "rm -f \"\$XDG_RUNTIME_DIR/linuxhub-session-bus\" " +
            "\"\$XDG_RUNTIME_DIR/linuxhub-session-bus.pid\"; " +
            "rm -f \"\$doro_session_bus_path\"; " +
            "test -f ${quote(SESSION_BUS_CONFIG_TEMPLATE)} " +
            "|| { printf 'session_bus=config_missing\\n' >>/tmp/doro-session-dbus.log; exit 1; }; " +
            "sed -e \"s|@SESSION_BUS_ABSTRACT@|\$doro_session_bus_abstract|g\" " +
            "-e \"s|@SESSION_BUS_PATH@|\$doro_session_bus_path|g\" " +
            "${quote(SESSION_BUS_CONFIG_TEMPLATE)} " +
            "> \"\$XDG_RUNTIME_DIR/linuxhub-session-bus.conf\" " +
            "|| { printf 'session_bus=config_render_failed\\n' >>/tmp/doro-session-dbus.log; exit 1; }; " +
            "doro_session_bus_pid=\$(dbus-daemon " +
            "--config-file=\"\$XDG_RUNTIME_DIR/linuxhub-session-bus.conf\" --fork --nopidfile " +
            "--print-pid=1 2>>/tmp/doro-session-dbus.log) " +
            "|| { printf 'session_bus=start_failed\\n' >>/tmp/doro-session-dbus.log; exit 1; }; " +
            "printf '%s\\n' \"\$doro_session_bus_pid\" > \"\$XDG_RUNTIME_DIR/linuxhub-session-bus.pid\"; " +
            "doro_session_bus_try=0; " +
            "while [ \"\$doro_session_bus_try\" -lt 50 ]; do " +
            "if doro_session_bus_reachable; then break; fi; " +
            "doro_session_bus_try=\$((doro_session_bus_try + 1)); sleep 0.1; done; " +
            "if [ \"\$doro_session_bus_try\" -ge 50 ]; then " +
            "printf 'session_bus=unreachable attempts=%s address=%s\\n' " +
            "\"\$doro_session_bus_try\" \"\$DBUS_SESSION_BUS_ADDRESS\" " +
            ">>/tmp/doro-session-dbus.log; exit 1; fi; fi; " +
            "export DBUS_SESSION_BUS_PID=\$(cat \"\$XDG_RUNTIME_DIR/linuxhub-session-bus.pid\" 2>/dev/null || true); " +
            "printf 'session_bus=ready pid=%s address=%s\\n' " +
            "\"\$DBUS_SESSION_BUS_PID\" \"\$DBUS_SESSION_BUS_ADDRESS\" " +
            ">>/tmp/doro-session-dbus.log; " +
            "if dbus-send --bus=\"unix:path=\$doro_session_bus_path\" " +
            "--dest=org.freedesktop.DBus --type=method_call --print-reply " +
            "/ org.freedesktop.DBus.ListNames >/dev/null 2>&1; then " +
            "printf 'session_bus_path=ready path=%s\\n' \"\$doro_session_bus_path\" " +
            ">>/tmp/doro-session-dbus.log; " +
            "else printf 'session_bus_path=unreachable path=%s\\n' \"\$doro_session_bus_path\" " +
            ">>/tmp/doro-session-dbus.log; fi; " +
            "doro_release_session_lock; trap - EXIT; " +
            "printf 'stage=exec-shell display=%s runtime=%s gpu=%s\\n' " +
            "\"\$DISPLAY\" \"\$XDG_RUNTIME_DIR\" \"\$doro_gpu_mode\" " +
            ">>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            "mkdir -p \"\$XDG_RUNTIME_DIR/pulse\"; " +
            "chmod 700 \"\$XDG_RUNTIME_DIR/pulse\"; " +
            "doro_pulse_config=\"\$XDG_RUNTIME_DIR/pulseaudio.pa\"; " +
            "sed \"s|@PULSE_SOCKET@|\$XDG_RUNTIME_DIR/pulse/native|g\" " +
            "/usr/local/share/linuxhub/pulseaudio.pa > \"\$doro_pulse_config\" 2>/dev/null || true; " +
            "export PULSE_SERVER=\"unix:\$XDG_RUNTIME_DIR/pulse/native\"; " +
            "pkill -9 -u ${quote(username)} -x gnome-shell 2>/dev/null || true; " +
            "pkill -9 -u ${quote(username)} -x gnome-session 2>/dev/null || true; " +
            "pkill -9 -u ${quote(username)} -x Xwayland 2>/dev/null || true; " +
            "pkill -9 -u ${quote(username)} -x pipewire 2>/dev/null || true; " +
            "pkill -9 -u ${quote(username)} -x wireplumber 2>/dev/null || true; " +
            "pulseaudio --kill >/dev/null 2>&1 || true; " +
            "pkill -9 -u ${quote(username)} -x pulseaudio 2>/dev/null || true; " +
            "pkill -9 -x pulseaudio 2>/dev/null || true; " +
            "pkill -9 -u ${quote(username)} -x gsd-media-keys 2>/dev/null || true; " +
            "pkill -9 -u ${quote(username)} -x gsd-color 2>/dev/null || true; " +
            "pkill -9 -u ${quote(username)} -x gsd-xsettings 2>/dev/null || true; " +
            "pkill -9 -u ${quote(username)} -x fcitx5 2>/dev/null || true; " +
            "rm -f \"\$XDG_RUNTIME_DIR/pulse/native\" \"\$XDG_RUNTIME_DIR/pulse/pid\"; " +
            "sleep 1; " +
            mediaSessionStartScript() +
            "if command -v fcitx5 >/dev/null 2>&1; then " +
            "fcitx5 -d --disable dbus >/tmp/doro-fcitx5.log 2>&1 || true; fi; " +
            "if [ -x /usr/libexec/gsd-color ]; then " +
            "/usr/libexec/gsd-color >/tmp/doro-gsd-color.log 2>&1 & fi; " +
            "if [ -x /usr/libexec/gsd-media-keys ]; then " +
            "/usr/libexec/gsd-media-keys >/tmp/doro-gsd-media-keys.log 2>&1 & fi; " +
            "if [ -x /usr/libexec/gsd-xsettings ] && ! pgrep -x gsd-xsettings >/dev/null 2>&1; then " +
            "(doro_xsettings_try=0; while [ \"\$doro_xsettings_try\" -lt 300 ]; do " +
            "if dbus-send --bus=\"\$DBUS_SESSION_BUS_ADDRESS\" --dest=org.freedesktop.DBus " +
            "--type=method_call --print-reply / org.freedesktop.DBus.NameHasOwner string:org.gnome.Shell " +
            "2>/dev/null | grep -q 'boolean true'; then " +
            "exec /usr/libexec/gsd-xsettings >/tmp/doro-gsd-xsettings.log 2>&1; fi; " +
            "doro_xsettings_try=\$((doro_xsettings_try + 1)); sleep 0.1; done) & fi; " +
            "if ! pactl info >/dev/null 2>&1; then " +
            "pulseaudio --daemonize=yes --exit-idle-time=-1 " +
            "--log-target=file:/tmp/doro-pulseaudio.log --log-time=yes " +
            "-nF \"\$doro_pulse_config\" >/dev/null 2>&1 || true; fi; " +
            "sleep 0.2; " +
            // pulse 起没起来、sink 有没有建出来，以前全靠 `|| true` 吞掉，界面上
            // 只有「设置里看不到设备」这一个症状。这里落一份可读的状态文件，
            // 失败时把 pulse 自己的日志尾巴一起带上，下次一眼就能定位。
            "{ sleep 3; if pactl list short sinks 2>/dev/null | grep -q doro_android; " +
            "then printf 'audio_status=ok\\n' >>/tmp/doro-audio-status.log; " +
            "else printf 'audio_status=no_sink\\n' >>/tmp/doro-audio-status.log; " +
            "tail -5 /tmp/doro-pulseaudio.log >>/tmp/doro-audio-status.log 2>/dev/null || true; " +
            "fi; } & " +
            "exec /usr/bin/gnome-shell --x11 --replace " +
            "--mode=$SHELL_MODE >/tmp/doro-gnome-shell.log 2>&1"
    }

    fun stopScript(username: String): String =
        RustSessionControl.stopScript(username) ?: legacyStopScript(username)

    private fun legacyStopScript(username: String): String =
        "XDG_RUNTIME_DIR=${quote("/tmp/runtime-$username")} " +
            "/usr/local/bin/husk-media-session stop 2>/dev/null || true; " +
            // Only the full desktop marker; guest markers carry a session suffix and must survive.
            "for p in /proc/[0-9]*; do " +
            "[ -r \"${'$'}p/environ\" ] || continue; " +
            "if tr '\\0' '\\n' < \"${'$'}p/environ\" 2>/dev/null | grep -Fxq " +
            "\"LH_GUEST_SESSION_MARKER=linuxhub-guest-session-$username\"; then " +
            "kill -TERM \"${'$'}{p#/proc/}\" 2>/dev/null || true; fi; done; " +
            "if [ -f \"/tmp/runtime-$username/linuxhub-session-bus.pid\" ]; then " +
            "kill -TERM \"${'$'}(cat \"/tmp/runtime-$username/linuxhub-session-bus.pid\")\" 2>/dev/null || true; fi; " +
            "sleep 1; " +
            "for p in /proc/[0-9]*; do " +
            "[ -r \"${'$'}p/environ\" ] || continue; " +
            "if tr '\\0' '\\n' < \"${'$'}p/environ\" 2>/dev/null | grep -Fxq " +
            "\"LH_GUEST_SESSION_MARKER=linuxhub-guest-session-$username\"; then " +
            "kill -KILL \"${'$'}{p#/proc/}\" 2>/dev/null || true; fi; done; " +
            "rm -f \"/tmp/runtime-$username/linuxhub-session-bus\" " +
            "\"/tmp/runtime-$username/linuxhub-session-bus.conf\" " +
            "\"/tmp/runtime-$username/linuxhub-session-bus.pid\" " +
            "\"/tmp/runtime-$username/pipewire-0\" " +
            "\"/tmp/runtime-$username/pipewire-0.lock\" " +
            "\"/tmp/runtime-$username/pipewire-0-manager\" " +
            "\"/tmp/runtime-$username/pipewire-0-manager.lock\"; " +
            uidLookupSnippet(username, "doro_stop_uid") +
            "doro_user_run_dir=\"/run/user/\$doro_stop_uid\"; " +
            "doro_owner=\$(cat \"\$doro_user_run_dir/.linuxhub-session-owner\" 2>/dev/null || true); " +
            "if [ -z \"\$doro_owner\" ] || [ \"\$doro_owner\" = ${quote("/tmp/runtime-$username")} ]; then " +
            "rm -f \"\$doro_user_run_dir/bus\" \"\$doro_user_run_dir/wayland-0\" " +
            "\"\$doro_user_run_dir/pulse\" \"\$doro_user_run_dir/.linuxhub-session-owner\"; fi"

    private fun mediaSessionStartScript(): String =
        "if [ -x /usr/local/bin/husk-media-session ]; then " +
            "if XDG_RUNTIME_DIR=\"\$XDG_RUNTIME_DIR\" /usr/local/bin/husk-media-session start >>/tmp/doro-media-session.log 2>&1; then " +
            "printf 'stage=media-ready pipewire=%s wireplumber=%s\\n' " +
            "\"\$(pgrep -x pipewire 2>/dev/null | tr '\\n' ',' || true)\" " +
            "\"\$(pgrep -x wireplumber 2>/dev/null | tr '\\n' ',' || true)\" " +
            ">>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            "else printf 'stage=media-degraded reason=helper_start_failed\\n' " +
            ">>/tmp/doro-startup-stage.log 2>/dev/null || true; " +
            "printf 'media_session=start_failed\\n' >>/tmp/doro-media-session.log; fi; " +
            "else printf 'stage=media-unavailable reason=helper_missing\\n' " +
            ">>/tmp/doro-startup-stage.log 2>/dev/null || true; fi; "

    private fun quote(value: String) = "'${value.replace("'", "'\\''")}'"
}
