//! LinuxHub-owned GNOME session scripts.
//!
//! These scripts are intentionally kept in Rust so Android only performs JNI
//! lookup and process creation. The generated shell remains a compatibility
//! boundary for PRoot; this module does not claim to implement logind/systemd.

use std::fmt::Write as _;

pub const SYSTEM_BUS_ADDRESS: &str = "unix:path=/run/dbus/system_bus_socket";
pub const SESSION_BUS_CONFIG_TEMPLATE: &str =
    "/usr/local/share/linuxhub/linuxhub-session-bus.conf.in";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GpuMode {
    Software,
    Zink,
    Kgsl,
    Panvk,
    Virgl,
}

impl GpuMode {
    pub fn parse(value: &str) -> Self {
        match value.trim() {
            "zink" => Self::Zink,
            "kgsl" => Self::Kgsl,
            "panvk" => Self::Panvk,
            "virgl" => Self::Virgl,
            _ => Self::Software,
        }
    }

    pub fn id(self) -> &'static str {
        match self {
            Self::Software => "software",
            Self::Zink => "zink",
            Self::Kgsl => "kgsl",
            Self::Panvk => "panvk",
            Self::Virgl => "virgl",
        }
    }
}

pub fn system_services_script() -> String {
    let mut script = String::from("export DBUS_SYSTEM_BUS_ADDRESS=");
    script.push_str(&shell_quote(SYSTEM_BUS_ADDRESS));
    script.push_str(
        r#"; mkdir -p /run/dbus;
         doro_system_bus_ready=0;
         if [ -S /run/dbus/system_bus_socket ] &&
            dbus-send --system --dest=org.freedesktop.DBus --type=method_call --print-reply
            / org.freedesktop.DBus.ListNames >/dev/null 2>&1; then
             doro_system_bus_ready=1;
             printf 'system_bus=reuse\n' >>/tmp/doro-system-dbus.log;
         fi;
         if [ "$doro_system_bus_ready" -eq 0 ]; then
             if [ -f /run/dbus/linuxhub-system-bus.pid ]; then
                 doro_old_system_pid=$(cat /run/dbus/linuxhub-system-bus.pid 2>/dev/null || true);
                 if [ -n "$doro_old_system_pid" ] && kill -0 "$doro_old_system_pid" 2>/dev/null; then
                     kill -TERM "$doro_old_system_pid" 2>/dev/null || true;
                     doro_stop_try=0;
                     while kill -0 "$doro_old_system_pid" 2>/dev/null && [ "$doro_stop_try" -lt 20 ]; do
                         doro_stop_try=$((doro_stop_try + 1)); sleep 0.1;
                     done;
                     if kill -0 "$doro_old_system_pid" 2>/dev/null; then
                         kill -KILL "$doro_old_system_pid" 2>/dev/null || true;
                     fi;
                 fi;
             fi;
             rm -f /run/dbus/system_bus_socket /run/dbus/pid /run/dbus/linuxhub-system-bus.pid;
             test -f /usr/local/share/linuxhub/linuxhub-system-bus.conf ||
                 { printf 'system_bus=config_missing\n' >>/tmp/doro-system-dbus.log; exit 1; };
             dbus-daemon --config-file=/usr/local/share/linuxhub/linuxhub-system-bus.conf
                 --fork --nopidfile --print-pid=1
                 --address="$DBUS_SYSTEM_BUS_ADDRESS" 2>>/tmp/doro-system-dbus.log >/run/dbus/linuxhub-system-bus.pid ||
                 { printf 'system_bus=start_failed\n' >>/tmp/doro-system-dbus.log; exit 1; };
             doro_bus_try=0;
             while [ "$doro_bus_try" -lt 50 ]; do
                 if [ -S /run/dbus/system_bus_socket ] &&
                    dbus-send --system --dest=org.freedesktop.DBus --type=method_call --print-reply
                    / org.freedesktop.DBus.ListNames >/dev/null 2>&1; then
                     break;
                 fi;
                 doro_bus_try=$((doro_bus_try + 1)); sleep 0.1;
             done;
             if [ "$doro_bus_try" -ge 50 ]; then
                 printf 'system_bus=unreachable attempts=%s\n' "$doro_bus_try"
                     >>/tmp/doro-system-dbus.log; exit 1;
             fi;
             printf 'system_bus=ready pid=%s\n' "$(cat /run/dbus/linuxhub-system-bus.pid 2>/dev/null || true)"
                 >>/tmp/doro-system-dbus.log;
         fi;
         if ! dbus-send --system --dest=org.freedesktop.DBus --type=method_call --print-reply
            / org.freedesktop.DBus.NameHasOwner string:org.freedesktop.login1 2>/dev/null |
            grep -q 'boolean true'; then
             if [ -d /run/systemd/seats ] && ! rmdir /run/systemd/seats 2>/dev/null; then
                 printf 'logind=unavailable stale_seats=nonempty action=refuse_to_fake_logind\n'
                     >>/tmp/doro-logind-capability.log; exit 1;
             fi;
             printf 'logind=unavailable stale_seats=removed logind_features=disabled\n'
                 >>/tmp/doro-logind-capability.log;
         fi;
         doro_polkit_owner() {
             dbus-send --system --dest=org.freedesktop.DBus --type=method_call --print-reply
                 / org.freedesktop.DBus.NameHasOwner string:org.freedesktop.PolicyKit1 2>/dev/null |
                 grep -q 'boolean true';
         };
         if [ -x /usr/lib/polkit-1/polkitd ]; then
             if ! doro_polkit_owner; then
                 pkill -x polkitd 2>/dev/null || true;
                 NR_FAKE_UID=0 NR_FAKE_GID=0 /usr/lib/polkit-1/polkitd --no-debug
                     >/tmp/doro-polkitd.log 2>&1 &
                 doro_polkit_try=0;
                 while [ "$doro_polkit_try" -lt 30 ]; do
                     if doro_polkit_owner; then break; fi;
                     doro_polkit_try=$((doro_polkit_try + 1)); sleep 0.1;
                 done;
             fi;
             if doro_polkit_owner; then
                 printf 'polkitd=ready owner=org.freedesktop.PolicyKit1\n'
                     >>/tmp/doro-polkitd-status.log;
             else
                 printf 'polkitd=unavailable owner=missing\n'
                     >>/tmp/doro-polkitd-status.log;
             fi;
         else
             printf 'polkitd=missing binary=/usr/lib/polkit-1/polkitd\n'
                 >>/tmp/doro-polkitd-status.log;
         fi"#,
    );
    compact_shell(script)
}

/// Resolve a guest account's numeric uid from `/etc/passwd`.
///
/// Scripts may run as the guest user (desktop session) or as the guest root
/// identity (stop/cleanup via `runAsRoot`), so `id -u` is not authoritative.
/// The passwd lookup works for both and never hardcodes the first account.
fn uid_lookup_snippet(username: &str, var: &str) -> String {
    let user = shell_quote(username);
    format!(
        "{var}=$(awk -F: -v u={user} '$1==u {{print $3; exit}}' /etc/passwd 2>/dev/null || true); \
         case \"${var}\" in ''|*[!0-9]*) {var}=$(awk -F: '$3>=1000 && $3<65534 {{print $3; exit}}' /etc/passwd 2>/dev/null || true);; esac; \
         case \"${var}\" in ''|*[!0-9]*) {var}=1000;; esac; "
    )
}

pub fn session_script(display: &str, username: &str, gpu_mode: GpuMode) -> String {
    let runtime_dir = format!("/tmp/runtime-{username}");
    // A pathname socket can be unlinked by third-party desktop services while
    // the bus daemon is still healthy, leaving every GUI app unable to connect.
    // Bind a private abstract socket instead: its lifetime follows the daemon,
    // not cleanup code operating on /tmp.
    let session_bus_abstract = format!("linuxhub-session-bus-{username}");
    let session_bus_address = format!("unix:abstract={session_bus_abstract}");
    let mut script = String::from("set -e; ");
    script.push_str("export DISPLAY=");
    script.push_str(&shell_quote(display));
    script.push_str("; export doro_outer_display=");
    script.push_str(&shell_quote(display));
    script.push_str(
        "; unset WAYLAND_DISPLAY SESSION_MANAGER;          if locale -a 2>/dev/null | grep -qi '^zh_CN\\.utf8$'; then          export LANG=zh_CN.UTF-8 LC_ALL=zh_CN.UTF-8 LANGUAGE=zh_CN:zh;          else export LANG=C.UTF-8 LC_ALL=C.UTF-8; unset LANGUAGE; fi;          export XDG_RUNTIME_DIR=",
    );
    script.push_str(&shell_quote(&runtime_dir));
    script.push_str(
        "; mkdir -p \"$XDG_RUNTIME_DIR\"; chmod 700 \"$XDG_RUNTIME_DIR\";          export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/usr/games;          export XDG_CURRENT_DESKTOP=ubuntu:GNOME XDG_SESSION_DESKTOP=ubuntu          XDG_SESSION_TYPE=x11 DESKTOP_SESSION=ubuntu GNOME_SHELL_SESSION_MODE=linuxhub-ubuntu-min;          export XDG_DATA_DIRS=/usr/local/share:/usr/share;          export XDG_CONFIG_DIRS=/etc/xdg;          export GSETTINGS_SCHEMA_DIR=/usr/share/glib-2.0/schemas;          export GI_TYPELIB_PATH=/usr/lib/aarch64-linux-gnu/girepository-1.0:/usr/lib/girepository-1.0;          export GJS_PATH=/usr/share/gnome-shell;          export LD_LIBRARY_PATH=/usr/lib/aarch64-linux-gnu:/usr/lib;          export XCURSOR_THEME=Yaru XCURSOR_SIZE=24;          export G_RESOURCE_OVERLAYS='/org/gnome/shell=/usr/local/share/linuxhub/gnome-shell-overlay/org/gnome/shell';          export DBUS_SYSTEM_BUS_ADDRESS=",
    );
    script.push_str(&shell_quote(SYSTEM_BUS_ADDRESS));
    script.push_str(
        "; export GDK_BACKEND=x11 CLUTTER_BACKEND=x11 MUTTER_DEBUG_FORCE_KMS_MODE=0 MESA_NO_ERROR=1; ",
    );
    // Standard per-user runtime bridge: programs that drop the session
    // environment (pkexec, sudo -u, installer scripts) discover the session
    // bus and compositor under /run/user/<uid>. The canonical path listener is
    // added to the bus config; wayland-0 and pulse are relative symlinks into
    // the real runtime directory so they also resolve across the guest root.
    script.push_str(&uid_lookup_snippet(username, "doro_session_uid"));
    script.push_str(
        r#"doro_user_run_dir="/run/user/$doro_session_uid";
         doro_session_bus_path="$doro_user_run_dir/bus";
         mkdir -p /run/user "$doro_user_run_dir" 2>/dev/null || true;
         chmod 755 /run/user 2>/dev/null || true;
         chmod 700 "$doro_user_run_dir" 2>/dev/null || true;
         printf '%s\n' "$XDG_RUNTIME_DIR" > "$doro_user_run_dir/.linuxhub-session-owner" 2>/dev/null || true;
         ln -sfn "../../..$XDG_RUNTIME_DIR/wayland-0" "$doro_user_run_dir/wayland-0" 2>/dev/null || true;
         ln -sfn "../../..$XDG_RUNTIME_DIR/pulse" "$doro_user_run_dir/pulse" 2>/dev/null || true; "#,
    );
    script.push_str(&gpu_environment(gpu_mode));
    script.push_str("export doro_session_bus_abstract=");
    script.push_str(&shell_quote(&session_bus_abstract));
    script.push_str("; ");
    script.push_str(
        r#"export XMODIFIERS=@im=fcitx GTK_IM_MODULE=xim QT_IM_MODULE=xim;
         unset DBUS_SESSION_BUS_ADDRESS DBUS_SESSION_BUS_PID;
         export DBUS_SESSION_BUS_ADDRESS="#,
    );
    script.push_str(&shell_quote(&session_bus_address));
    script.push_str(
        r#";
         doro_session_bus_reachable() {
             dbus-send --bus="$DBUS_SESSION_BUS_ADDRESS" --dest=org.freedesktop.DBus
                 --type=method_call --print-reply / org.freedesktop.DBus.ListNames
                 >/dev/null 2>&1;
         };
         doro_session_lock="$XDG_RUNTIME_DIR/linuxhub-session-start.lock";
         doro_lock_owned=0;
         doro_release_session_lock() {
             if [ "$doro_lock_owned" -eq 1 ]; then
                 rm -f "$doro_session_lock/owner";
                 rmdir "$doro_session_lock" 2>/dev/null || true;
                 doro_lock_owned=0;
             fi;
         };
         doro_reuse_healthy_session() {
             printf 'session=reuse pid=%s address=%s\n' \
                 "$(cat "$XDG_RUNTIME_DIR/linuxhub-session-bus.pid" 2>/dev/null || true)" \
                 "$DBUS_SESSION_BUS_ADDRESS" >>/tmp/doro-session-dbus.log;
             doro_release_session_lock;
             trap - EXIT;
             exec /bin/sh -c 'while sleep 3600; do :; done';
         };
         doro_lock_try=0;
         while ! mkdir "$doro_session_lock" 2>/dev/null; do
             if pgrep -x gnome-shell >/dev/null 2>&1 && doro_session_bus_reachable; then
                 doro_reuse_healthy_session;
             fi;
             doro_lock_try=$((doro_lock_try + 1));
             if [ "$doro_lock_try" -ge 100 ]; then
                 doro_lock_owner=$(cat "$doro_session_lock/owner" 2>/dev/null || true);
                 if [ -z "$doro_lock_owner" ] || ! kill -0 "$doro_lock_owner" 2>/dev/null; then
                     rm -f "$doro_session_lock/owner";
                     rmdir "$doro_session_lock" 2>/dev/null || true;
                     if mkdir "$doro_session_lock" 2>/dev/null; then
                         doro_lock_owned=1;
                         break;
                     fi;
                 fi;
                 printf 'session_bus=lock_timeout lock=%s owner=%s\n' \
                     "$doro_session_lock" "$doro_lock_owner" >>/tmp/doro-session-dbus.log; exit 1;
             fi;
             sleep 0.1;
         done;
         if [ "$doro_lock_owned" -eq 0 ]; then
             doro_lock_owned=1;
             printf '%s\n' "$$" > "$doro_session_lock/owner";
         fi;
         trap 'doro_release_session_lock' EXIT;
         if pgrep -x gnome-shell >/dev/null 2>&1 && doro_session_bus_reachable; then
             doro_reuse_healthy_session;
         fi;
         if doro_session_bus_reachable; then
             printf 'session_bus=reuse pid=%s\n' \
                 "$(cat "$XDG_RUNTIME_DIR/linuxhub-session-bus.pid" 2>/dev/null || true)"
                 >>/tmp/doro-session-dbus.log;
         else
             if [ -f "$XDG_RUNTIME_DIR/linuxhub-session-bus.pid" ]; then
                 doro_old_session_pid=$(cat "$XDG_RUNTIME_DIR/linuxhub-session-bus.pid" 2>/dev/null || true);
                 if [ -n "$doro_old_session_pid" ] && kill -0 "$doro_old_session_pid" 2>/dev/null; then
                     kill -TERM "$doro_old_session_pid" 2>/dev/null || true;
                     doro_stop_try=0;
                     while kill -0 "$doro_old_session_pid" 2>/dev/null && [ "$doro_stop_try" -lt 20 ]; do
                         doro_stop_try=$((doro_stop_try + 1)); sleep 0.1;
                     done;
                     if kill -0 "$doro_old_session_pid" 2>/dev/null; then
                         kill -KILL "$doro_old_session_pid" 2>/dev/null || true;
                     fi;
                 fi;
             fi;
             rm -f "$XDG_RUNTIME_DIR/linuxhub-session-bus"
                 "$XDG_RUNTIME_DIR/linuxhub-session-bus.pid";
             rm -f "$doro_session_bus_path";
             test -f "#,
    );
    script.push_str(&shell_quote(SESSION_BUS_CONFIG_TEMPLATE));
    script.push_str(
        r#" || { printf 'session_bus=config_missing\n' >>/tmp/doro-session-dbus.log; exit 1; };
             sed -e "s|@SESSION_BUS_ABSTRACT@|$doro_session_bus_abstract|g"
                 -e "s|@SESSION_BUS_PATH@|$doro_session_bus_path|g" "#,
    );
    script.push_str(&shell_quote(SESSION_BUS_CONFIG_TEMPLATE));
    script.push_str(
        r#" > "$XDG_RUNTIME_DIR/linuxhub-session-bus.conf" ||
                 { printf 'session_bus=config_render_failed\n' >>/tmp/doro-session-dbus.log; exit 1; };
             doro_session_bus_pid=$(dbus-daemon
                 --config-file="$XDG_RUNTIME_DIR/linuxhub-session-bus.conf" --fork --nopidfile
                 --print-pid=1 2>>/tmp/doro-session-dbus.log) ||
                 { printf 'session_bus=start_failed\n' >>/tmp/doro-session-dbus.log; exit 1; };
             printf '%s\n' "$doro_session_bus_pid" > "$XDG_RUNTIME_DIR/linuxhub-session-bus.pid";
             doro_session_bus_try=0;
             while [ "$doro_session_bus_try" -lt 50 ]; do
                 if doro_session_bus_reachable; then break; fi;
                 doro_session_bus_try=$((doro_session_bus_try + 1)); sleep 0.1;
             done;
             if [ "$doro_session_bus_try" -ge 50 ]; then
                 printf 'session_bus=unreachable attempts=%s address=%s\n'
                     "$doro_session_bus_try" "$DBUS_SESSION_BUS_ADDRESS"
                     >>/tmp/doro-session-dbus.log; exit 1;
             fi;
         fi;
         export DBUS_SESSION_BUS_PID=$(cat "$XDG_RUNTIME_DIR/linuxhub-session-bus.pid" 2>/dev/null || true);
         printf 'session_bus=ready pid=%s address=%s\n'
             "$DBUS_SESSION_BUS_PID" "$DBUS_SESSION_BUS_ADDRESS" >>/tmp/doro-session-dbus.log;
         if dbus-send --bus="unix:path=$doro_session_bus_path" --dest=org.freedesktop.DBus
             --type=method_call --print-reply / org.freedesktop.DBus.ListNames >/dev/null 2>&1; then
             printf 'session_bus_path=ready path=%s\n' "$doro_session_bus_path"
                 >>/tmp/doro-session-dbus.log;
         else
             printf 'session_bus_path=unreachable path=%s\n' "$doro_session_bus_path"
                 >>/tmp/doro-session-dbus.log;
         fi;
         doro_release_session_lock; trap - EXIT; "#,
    );
    let user = shell_quote(username);
    let _ = write!(
        script,
        "printf 'stage=exec-shell display=%s runtime=%s gpu=%s\\n' \
         \"$DISPLAY\" \"$XDG_RUNTIME_DIR\" \"$doro_gpu_mode\" \
         >>/tmp/doro-startup-stage.log 2>/dev/null || true; \
         mkdir -p \"$XDG_RUNTIME_DIR/pulse\"; chmod 700 \"$XDG_RUNTIME_DIR/pulse\"; \
         doro_pulse_config=\"$XDG_RUNTIME_DIR/pulseaudio.pa\"; \
         sed \"s|@PULSE_SOCKET@|$XDG_RUNTIME_DIR/pulse/native|g\" \
         /usr/local/share/linuxhub/pulseaudio.pa > \"$doro_pulse_config\" 2>/dev/null || true; \
         export PULSE_SERVER=\"unix:$XDG_RUNTIME_DIR/pulse/native\"; \
         pkill -9 -u {user} -x gnome-shell 2>/dev/null || true; \
         pkill -9 -u {user} -x gnome-session 2>/dev/null || true; \
         pkill -9 -u {user} -x Xwayland 2>/dev/null || true; \
         pkill -9 -u {user} -x pipewire 2>/dev/null || true; \
         pkill -9 -u {user} -x wireplumber 2>/dev/null || true; \
         pulseaudio --kill >/dev/null 2>&1 || true; \
         pkill -9 -u {user} -x pulseaudio 2>/dev/null || true; \
         pkill -9 -x pulseaudio 2>/dev/null || true; \
         pkill -9 -u {user} -x gsd-media-keys 2>/dev/null || true; \
         pkill -9 -u {user} -x gsd-color 2>/dev/null || true; \
         pkill -9 -u {user} -x gsd-xsettings 2>/dev/null || true; \
         pkill -9 -u {user} -x fcitx5 2>/dev/null || true; \
         rm -f \"$XDG_RUNTIME_DIR/pulse/native\" \"$XDG_RUNTIME_DIR/pulse/pid\"; \
         sleep 1; \
         if [ -x /usr/local/bin/husk-media-session ]; then \
          if XDG_RUNTIME_DIR=\"$XDG_RUNTIME_DIR\" /usr/local/bin/husk-media-session start >>/tmp/doro-media-session.log 2>&1; then \
           printf 'stage=media-ready pipewire=%s wireplumber=%s\n' \
            \"$(pgrep -x pipewire 2>/dev/null | tr '\n' ',' || true)\" \
            \"$(pgrep -x wireplumber 2>/dev/null | tr '\n' ',' || true)\" \
            >>/tmp/doro-startup-stage.log 2>/dev/null || true; \
          else \
           printf 'stage=media-degraded reason=helper_start_failed\n' \
            >>/tmp/doro-startup-stage.log 2>/dev/null || true; \
           printf 'media_session=start_failed\n' >>/tmp/doro-media-session.log; \
          fi; \
         else \
          printf 'stage=media-unavailable reason=helper_missing\n' \
           >>/tmp/doro-startup-stage.log 2>/dev/null || true; \
         fi; \
         if command -v fcitx5 >/dev/null 2>&1; then \
          fcitx5 -d --disable dbus >/tmp/doro-fcitx5.log 2>&1 || true; fi; \
         if [ -x /usr/libexec/gsd-color ]; then \
          /usr/libexec/gsd-color >/tmp/doro-gsd-color.log 2>&1 & fi; \
         if [ -x /usr/libexec/gsd-media-keys ]; then \
          /usr/libexec/gsd-media-keys >/tmp/doro-gsd-media-keys.log 2>&1 & fi; \
         if [ -x /usr/libexec/gsd-xsettings ] && ! pgrep -x gsd-xsettings >/dev/null 2>&1; then \
          (doro_xsettings_try=0; while [ \"$doro_xsettings_try\" -lt 300 ]; do \
           if dbus-send --bus=\"$DBUS_SESSION_BUS_ADDRESS\" --dest=org.freedesktop.DBus \
            --type=method_call --print-reply / org.freedesktop.DBus.NameHasOwner \
            string:org.gnome.Shell 2>/dev/null | grep -q 'boolean true'; then \
            exec /usr/libexec/gsd-xsettings >/tmp/doro-gsd-xsettings.log 2>&1; fi; \
           doro_xsettings_try=$((doro_xsettings_try + 1)); sleep 0.1; done) & fi; \
         if ! pactl info >/dev/null 2>&1; then \
          pulseaudio --daemonize=yes --exit-idle-time=-1 \
          --log-target=file:/tmp/doro-pulseaudio.log --log-time=yes \
          -nF \"$doro_pulse_config\" >/dev/null 2>&1 || true; \
         fi; \
         sleep 0.2; \
         exec /usr/bin/gnome-shell --x11 --replace --mode=linuxhub-ubuntu-min \
         >/tmp/doro-gnome-shell.log 2>&1"
    );
    compact_shell(script)
}

pub fn stop_script(username: &str) -> String {
    let user = shell_quote(username);
    let runtime_dir = format!("/tmp/runtime-{username}");
    let runtime = shell_quote(&runtime_dir);
    let runtime_quoted = shell_quote(&runtime_dir);
    let uid_lookup = uid_lookup_snippet(username, "doro_stop_uid");
    format!(
        "XDG_RUNTIME_DIR={runtime} /usr/local/bin/husk-media-session stop 2>/dev/null || true; \
         pkill -TERM -u {user} -x gnome-shell 2>/dev/null || true; \
         pkill -TERM -u {user} -x gnome-session 2>/dev/null || true; \
         pkill -TERM -u {user} -x Xwayland 2>/dev/null || true; \
         pkill -TERM -u {user} -x wireplumber 2>/dev/null || true; \
         pkill -TERM -u {user} -x pipewire 2>/dev/null || true; \
         pkill -TERM -u {user} -x pulseaudio 2>/dev/null || true; \
         pkill -TERM -u {user} -x gsd-media-keys 2>/dev/null || true; \
         pkill -TERM -u {user} -x gsd-color 2>/dev/null || true; \
         pkill -TERM -u {user} -x gsd-xsettings 2>/dev/null || true; \
         pkill -TERM -u {user} -x fcitx5 2>/dev/null || true; \
         sleep 1; \
         pkill -KILL -u {user} -x gnome-shell 2>/dev/null || true; \
         pkill -KILL -u {user} -x gnome-session 2>/dev/null || true; \
         pkill -KILL -u {user} -x Xwayland 2>/dev/null || true; \
         pkill -KILL -u {user} -x wireplumber 2>/dev/null || true; \
         pkill -KILL -u {user} -x pipewire 2>/dev/null || true; \
         pkill -KILL -u {user} -x pulseaudio 2>/dev/null || true; \
         pkill -KILL -u {user} -x gsd-media-keys 2>/dev/null || true; \
         pkill -KILL -u {user} -x gsd-color 2>/dev/null || true; \
         pkill -KILL -u {user} -x gsd-xsettings 2>/dev/null || true; \
         pkill -KILL -u {user} -x fcitx5 2>/dev/null || true; \
         if [ -f {runtime}/linuxhub-session-bus.pid ]; then \
         kill -TERM \"$(cat {runtime}/linuxhub-session-bus.pid)\" 2>/dev/null || true; fi; \
         rm -f {runtime}/linuxhub-clipboard.pid {runtime}/linuxhub-session-bus \
         {runtime}/linuxhub-session-bus.conf {runtime}/linuxhub-session-bus.pid \
         {runtime}/husk-media-pipewire.pid {runtime}/husk-media-wireplumber.pid \
         {runtime}/pipewire-0 {runtime}/pipewire-0.lock \
         {runtime}/pipewire-0-manager {runtime}/pipewire-0-manager.lock; \
         {uid_lookup} doro_user_run_dir=\"/run/user/$doro_stop_uid\"; \
         doro_owner=$(cat \"$doro_user_run_dir/.linuxhub-session-owner\" 2>/dev/null || true); \
         if [ -z \"$doro_owner\" ] || [ \"$doro_owner\" = {runtime_quoted} ]; then \
         rm -f \"$doro_user_run_dir/bus\" \"$doro_user_run_dir/wayland-0\" \
         \"$doro_user_run_dir/pulse\" \"$doro_user_run_dir/.linuxhub-session-owner\"; \
         fi"
    )
}

fn panvk_icd_exports() -> String {
    String::from(
        r#"doro_icd=/usr/share/vulkan/icd.d/husk_panvk_newgen.json; doro_arch=-1; doro_source=missing; \
         doro_authority=missing; doro_probe_rc=127; doro_reason=default_newgen; \
         doro_vk_rc=127; doro_vk_reason=not_run; \
         if [ -x /usr/local/bin/husk-gpu-probe ]; then \
         if /usr/local/bin/husk-gpu-probe /usr/lib/aarch64-linux-gnu/libvulkan_panfrost_newgen.so \
         >/tmp/doro-gpu-probe.log 2>&1; then doro_probe_rc=0; else doro_probe_rc=$?; fi; \
         doro_arch=$(sed -n 's/^status=ok .*arch=\(-*[0-9][0-9]*\).*/\1/p' \
         /tmp/doro-gpu-probe.log | tail -n1); \
         doro_source=$(sed -n 's/.*source=\([^ ]*\).*/\1/p' /tmp/doro-gpu-probe.log | tail -n1); \
         doro_authority=$(sed -n 's/.*authority=\([^ ]*\).*/\1/p' /tmp/doro-gpu-probe.log | tail -n1); \
         else printf 'status=err reason=missing_probe\n' >/tmp/doro-gpu-probe.log; fi; \
         doro_source=${doro_source:-missing}; doro_authority=${doro_authority:-missing}; \
         doro_dep=missing; \
         if [ -f /usr/share/vulkan/icd.d/husk_panvk_newgen.json ] && \
         [ -f /usr/lib/aarch64-linux-gnu/libvulkan_panfrost_newgen.so ] && \
         [ -f /usr/lib/aarch64-linux-gnu/libSPIRV-Tools.so ] && \
         [ -f /usr/lib/aarch64-linux-gnu/libwayland-client.so.0 ] && \
         [ -f /usr/lib/aarch64-linux-gnu/libxcb-dri3.so.0 ] && \
         [ -f /usr/lib/aarch64-linux-gnu/libxcb-present.so.0 ]; then doro_dep=ok; fi; \
         if [ "$doro_source" = kbase ] && [ "$doro_authority" = authoritative_arch ]; then \
         case ${doro_arch:-none} in \
         none|-1|'') doro_reason=no_arch_default_newgen ;; \
         *) if [ "$doro_arch" -ge 10 ] 2>/dev/null; then \
         if [ "$doro_dep" = ok ]; then \
         if /usr/local/bin/husk-gpu-probe --vk \
         /usr/lib/aarch64-linux-gnu/libvulkan_panfrost_newgen.so \
         >/tmp/doro-gpu-vk-probe.log 2>&1; then \
         doro_vk_rc=0; doro_vk_reason=vk_enumerated; \
         doro_reason=kbase_newgen_vk_enumerated; \
         else doro_vk_rc=$?; \
         doro_vk_reason=$(sed -n 's/.*vk_err=\([^ ]*\).*/\1/p' /tmp/doro-gpu-vk-probe.log | tail -n1); \
         doro_vk_reason=${doro_vk_reason:-vk_probe_failed}; \
         doro_reason=newgen_vk_unavailable_default_newgen; fi; \
         else doro_reason=missing_newgen_runtime_libs_default_newgen; fi; \
         else doro_icd=/usr/share/vulkan/icd.d/husk_panvk_guest.json; doro_reason=kbase_oldgen; doro_vk_rc=0; doro_vk_reason=oldgen_shared; fi ;; esac; \
         else doro_reason=not_authoritative_kbase_default_newgen; fi; \
         printf 'probe_rc=%s source=%s authority=%s arch=%s icd=%s reason=%s vk_rc=%s vk_reason=%s dep=%s\n' \
         "$doro_probe_rc" "$doro_source" "$doro_authority" "$doro_arch" "$doro_icd" \
         "$doro_reason" "$doro_vk_rc" "$doro_vk_reason" "$doro_dep" >>/tmp/doro-gpu-selection.log; \
         if [ "$doro_icd" = /usr/share/vulkan/icd.d/husk_panvk_guest.json ]; then \
         export PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1 MESA_VK_IGNORE_CONFORMANCE_WARNING=1; \
         else unset PAN_I_WANT_A_BROKEN_VULKAN_DRIVER MESA_VK_IGNORE_CONFORMANCE_WARNING; fi; \
         export VK_ICD_FILENAMES="$doro_icd" VK_DRIVER_FILES="$doro_icd"; "#,
    )
}

fn gpu_environment(mode: GpuMode) -> String {
    match mode {
        GpuMode::Panvk => format!(
            "unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE \
             ZINK_DESCRIPTORS TU_DEBUG; \
             export DORO_GPU_RUNTIME=1 doro_gpu_mode=panvk doro_gpu_capability=panvk \
             MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink; \
             {} \
             export PANVK_DXVK_COMPAT=0 MESA_GLES_VERSION_OVERRIDE=3.2 \
             MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512M; \
             export GJS_DISABLE_JIT=1; ",
            panvk_icd_exports()
        ),
        GpuMode::Kgsl => String::from(
            "unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE \
             ZINK_DESCRIPTORS TU_DEBUG; \
             export DORO_GPU_RUNTIME=1 doro_gpu_mode=zink doro_gpu_capability=kgsl \
             MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink \
             GSK_RENDERER=cairo MESA_SHADER_CACHE_MAX_SIZE=512M; \
             export GJS_DISABLE_JIT=1; ",
        ),
        // The legacy `zink` id is still used by older callers; it is the same
        // Qualcomm Zink -> Turnip -> KGSL hardware route as `kgsl`.
        GpuMode::Zink => String::from(
            "unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE \
             ZINK_DESCRIPTORS TU_DEBUG; \
             export DORO_GPU_RUNTIME=1 doro_gpu_mode=zink doro_gpu_capability=kgsl \
             MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink \
             GSK_RENDERER=cairo MESA_SHADER_CACHE_MAX_SIZE=512M; \
             export GJS_DISABLE_JIT=1; ",
        ),
        GpuMode::Virgl => String::from(
            "unset MESA_LOADER_DRIVER_OVERRIDE VK_ICD_FILENAMES VK_DRIVER_FILES \
             LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE \
             FD_KGSL_ENABLE_DMABUF GSK_RENDERER; \
             export DORO_GPU_RUNTIME=1 doro_gpu_mode=virgl doro_gpu_capability=virgl \
             GALLIUM_DRIVER=virpipe VTEST_SOCKET=/tmp/.virgl_test; \
             export GJS_DISABLE_JIT=1; ",
        ),
        // Software is only an explicit user choice. Hardware routes never fall
        // back to swrast/llvmpipe here.
        GpuMode::Software => String::from(
            "unset VK_ICD_FILENAMES VK_DRIVER_FILES MESA_VK_WSI_PRESENT_MODE \
             FD_KGSL_ENABLE_DMABUF LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE ZINK_DESCRIPTORS TU_DEBUG \
             PANVK_DXVK_COMPAT MESA_GLES_VERSION_OVERRIDE; \
             export doro_gpu_mode=software doro_gpu_capability=software \
             MESA_LOADER_DRIVER_OVERRIDE=swrast GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1; \
             export GJS_DISABLE_JIT=1; ",
        ),
    }
}

fn shell_quote(value: &str) -> String {
    format!("'{}'", value.replace('\'', "'\\''"))
}

/// PRoot passes this text through `/bin/sh -c`. Compact generated files so a
/// formatting newline can never silently terminate a multi-line command.
fn compact_shell(script: String) -> String {
    script
        .replace("\\\n", " ")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use std::process::{Command, Stdio};

    #[test]
    fn scripts_are_valid_posix_shell() {
        for script in [
            system_services_script(),
            session_script(":0", "doro", GpuMode::Software),
            stop_script("doro"),
        ] {
            assert_shell_syntax(&script);
        }
    }

    #[test]
    fn session_keeps_official_x11_shell_launch_and_renderer_policy() {
        let software = session_script(":0", "doro", GpuMode::Software);
        assert!(
            software
                .contains("exec /usr/bin/gnome-shell --x11 --replace --mode=linuxhub-ubuntu-min")
        );
        assert!(!software.contains("/usr/bin/dbus-run-session"));
        assert!(software.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"));
        assert!(software.contains("GALLIUM_DRIVER=llvmpipe"));
        assert!(software.contains("LIBGL_ALWAYS_SOFTWARE=1"));
        assert!(software.contains("GJS_DISABLE_JIT=1"));
        assert!(software.contains("XDG_CURRENT_DESKTOP=ubuntu:GNOME"));
        assert!(software.contains("G_RESOURCE_OVERLAYS='/org/gnome/shell=/usr/local/share/linuxhub/gnome-shell-overlay/org/gnome/shell'"));
        assert!(!software.contains("startxfce4"));
        assert!(!software.contains("weston"));
        assert!(!software.contains("plank"));

        // Qualcomm runs the Shell on the hardware path (zink -> Turnip/kgsl).
        // The ICD itself comes from etc/husk/gpu-env through the loader, so the
        // script must not hardcode it.
        let kgsl = session_script(":1", "tester", GpuMode::Kgsl);
        assert!(kgsl.contains("doro_gpu_mode=zink doro_gpu_capability=kgsl"));
        assert!(kgsl.contains("MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink"));
        assert!(kgsl.contains("GSK_RENDERER=cairo"));
        assert!(!kgsl.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"));
        assert!(!kgsl.contains("GALLIUM_DRIVER=llvmpipe"));
        assert!(!kgsl.contains("LIBGL_ALWAYS_SOFTWARE=1"));
        assert!(!kgsl.contains("VK_ICD_FILENAMES="));

        let zink = session_script(":1", "tester", GpuMode::Zink);
        assert!(zink.contains("doro_gpu_mode=zink doro_gpu_capability=kgsl"));
        assert!(zink.contains("MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink"));
        assert!(!zink.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"));
        assert!(!zink.contains("GALLIUM_DRIVER=llvmpipe"));
        assert!(!zink.contains("LIBGL_ALWAYS_SOFTWARE=1"));
        assert!(!zink.contains("VK_ICD_FILENAMES="));

        let panvk = session_script(":1", "tester", GpuMode::Panvk);
        assert!(panvk.contains("DORO_GPU_RUNTIME=1 doro_gpu_mode=panvk doro_gpu_capability=panvk"));
        assert!(panvk.contains("MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink"));
        assert!(panvk.contains("/usr/local/bin/husk-gpu-probe"));
        assert!(panvk.contains("--vk"));
        assert!(panvk.contains("authoritative_arch"));
        assert!(panvk.contains("newgen_vk_unavailable_default_newgen"));
        assert!(panvk.contains("reason=default_newgen"));
        assert!(panvk.contains("doro_icd=/usr/share/vulkan/icd.d/husk_panvk_newgen.json"));
        assert!(panvk.contains("icd=/usr/share/vulkan/icd.d/husk_panvk_newgen.json"));
        assert!(panvk.contains("VK_ICD_FILENAMES=\"$doro_icd\""));
        assert!(panvk.contains("doro_vk_rc=0; doro_vk_reason=oldgen_shared"));
        assert!(panvk.contains("doro_icd=/usr/share/vulkan/icd.d/husk_panvk_guest.json"));
        assert!(!panvk.contains("VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/husk_panvk_guest.json"));
        assert!(panvk.contains("export PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1"));
        assert!(panvk.contains("PANVK_DXVK_COMPAT=0"));
        assert!(panvk.contains("MESA_GLES_VERSION_OVERRIDE=3.2"));
        assert!(!panvk.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"));
        assert!(!panvk.contains("GALLIUM_DRIVER=llvmpipe"));
        assert!(!panvk.contains("LIBGL_ALWAYS_SOFTWARE=1"));
    }

    #[test]
    fn session_exports_private_system_bus_and_runtime_dir() {
        let script = session_script(":0", "doro", GpuMode::Software);
        assert!(script.contains("DBUS_SYSTEM_BUS_ADDRESS='unix:path=/run/dbus/system_bus_socket'"));
        assert!(script.contains("XDG_RUNTIME_DIR='/tmp/runtime-doro'"));
        assert!(
            script.contains("DBUS_SESSION_BUS_ADDRESS='unix:abstract=linuxhub-session-bus-doro'")
        );
        assert!(script.contains("doro_session_bus_abstract='linuxhub-session-bus-doro'"));
        assert!(script.contains("s|@SESSION_BUS_ABSTRACT@|$doro_session_bus_abstract|g"));
        assert!(script.contains("dbus-daemon"));
        assert!(script.contains("--config-file=\"$XDG_RUNTIME_DIR/linuxhub-session-bus.conf\""));
        assert!(script.contains("dbus-send --bus=\"$DBUS_SESSION_BUS_ADDRESS\""));
        assert!(script.contains("linuxhub-session-bus.conf.in"));
        assert!(
            script.contains("exec /usr/bin/gnome-shell --x11 --replace --mode=linuxhub-ubuntu-min")
        );
        assert!(!script.contains("/usr/bin/dbus-run-session"));
        assert!(script.contains("stage=exec-shell"));
        assert!(script.contains("linuxhub-session-start.lock"));
        assert!(script.contains("session=reuse"));
        assert!(script.contains("session_bus=reuse"));
        assert!(script.contains("kill -TERM \"$doro_old_session_pid\""));
        assert!(!script.contains("pkill -9 -x dbus-daemon"));
    }

    #[test]
    fn session_bridges_canonical_per_user_runtime_dir() {
        let script = session_script(":0", "husk", GpuMode::Panvk);
        let template =
            include_str!("../../../app/src/main/assets/desktop/gnome/linuxhub-session-bus.conf.in");
        assert!(template.contains("<listen>unix:abstract=@SESSION_BUS_ABSTRACT@</listen>"));
        assert!(template.contains("<listen>unix:path=@SESSION_BUS_PATH@</listen>"));
        assert!(script.contains("doro_session_uid=$(awk -F: -v u='husk'"));
        assert!(script.contains("doro_user_run_dir=\"/run/user/$doro_session_uid\""));
        assert!(script.contains("doro_session_bus_path=\"$doro_user_run_dir/bus\""));
        assert!(script.contains("mkdir -p /run/user \"$doro_user_run_dir\""));
        assert!(script.contains(".linuxhub-session-owner"));
        assert!(script.contains(
            "ln -sfn \"../../..$XDG_RUNTIME_DIR/wayland-0\" \"$doro_user_run_dir/wayland-0\""
        ));
        assert!(
            script.contains(
                "ln -sfn \"../../..$XDG_RUNTIME_DIR/pulse\" \"$doro_user_run_dir/pulse\""
            )
        );
        assert!(script.contains("rm -f \"$doro_session_bus_path\""));
        assert!(script.contains("-e \"s|@SESSION_BUS_PATH@|$doro_session_bus_path|g\""));
        assert!(script.contains("session_bus_path=ready path=%s"));
        assert!(script.contains("session_bus_path=unreachable path=%s"));
    }

    #[test]
    fn stop_script_removes_only_owned_canonical_bridge() {
        let script = stop_script("husk");
        assert!(script.contains("doro_stop_uid=$(awk -F: -v u='husk'"));
        assert!(script.contains(".linuxhub-session-owner"));
        assert!(script.contains("[ \"$doro_owner\" = '/tmp/runtime-husk' ]"));
        assert!(
            script.contains("rm -f \"$doro_user_run_dir/bus\" \"$doro_user_run_dir/wayland-0\"")
        );
    }

    #[test]
    fn system_services_verify_polkitd_owner_as_root() {
        let script = system_services_script();
        assert!(script.contains("NameHasOwner string:org.freedesktop.PolicyKit1"));
        assert!(
            script.contains("NR_FAKE_UID=0 NR_FAKE_GID=0 /usr/lib/polkit-1/polkitd --no-debug")
        );
        assert!(script.contains("polkitd=ready owner=org.freedesktop.PolicyKit1"));
        assert!(script.contains("polkitd=unavailable"));
        assert!(script.contains("/tmp/doro-polkitd-status.log"));
        assert!(!script.contains("pgrep -x polkitd"));
    }

    #[test]
    fn session_starts_audio_helper() {
        let script = session_script(":0", "doro", GpuMode::Software);
        assert!(script.contains("pulseaudio"));
        assert!(script.contains("pulseaudio.pa"));
        assert!(script.contains("doro-pulseaudio.log"));
        assert!(script.contains("PULSE_SERVER=\"unix:$XDG_RUNTIME_DIR/pulse/native\""));
        assert!(script.contains("fcitx5 -d --disable dbus >/tmp/doro-fcitx5.log"));
        assert!(script.contains("GTK_IM_MODULE=xim QT_IM_MODULE=xim"));
        assert!(script.contains("/usr/libexec/gsd-media-keys >/tmp/doro-gsd-media-keys.log"));
        assert!(script.contains("/usr/libexec/gsd-color >/tmp/doro-gsd-color.log"));
        assert!(script.contains("/usr/libexec/gsd-xsettings >/tmp/doro-gsd-xsettings.log"));
        assert!(script.contains("string:org.gnome.Shell"));
        assert!(!script.contains("/usr/libexec/gsd-power"));
        assert!(!script.contains("/usr/libexec/gsd-rfkill"));
    }

    #[test]
    fn session_starts_standard_media_before_shell() {
        let script = session_script(":0", "doro", GpuMode::Software);
        assert!(script.contains("/usr/local/bin/husk-media-session start"));
        assert!(!script.contains("pipewire -c /etc/pipewire/pipewire.conf"));
        assert!(!script.contains("wireplumber >/tmp/husk-wireplumber.log"));
        assert!(script.contains("stage=media-degraded"));
        assert!(script.contains("stage=media-ready"));
        let media = script.find("stage=media-ready").expect("media stage");
        let shell = script
            .find("exec /usr/bin/gnome-shell --x11 --replace --mode=linuxhub-ubuntu-min")
            .expect("shell exec");
        assert!(media < shell);
    }

    #[test]
    fn system_services_do_not_advertise_logind_without_a_dbus_owner() {
        let script = system_services_script();
        assert!(script.contains("org.freedesktop.DBus.NameHasOwner string:org.freedesktop.login1"));
        assert!(script.contains("grep -q 'boolean true'"));
        assert!(script.contains("rmdir /run/systemd/seats"));
        assert!(script.contains("/usr/local/share/linuxhub/linuxhub-system-bus.conf"));
        assert!(script.contains("system_bus=config_missing"));
        assert!(!script.contains("dbus-daemon-launch-helper"));
        assert!(!script.contains("s#<user>messagebus</user>##"));
        assert!(script.contains("system_bus=unreachable"));
        assert!(script.contains("action=refuse_to_fake_logind"));
        assert!(script.contains("logind_features=disabled"));
        assert!(script.contains("system_bus=reuse"));
        assert!(script.contains("/run/dbus/linuxhub-system-bus.pid"));
        assert!(!script.contains("pkill -9 -x dbus-daemon"));
    }

    #[test]
    fn shell_runs_in_the_foreground_without_background_helpers() {
        let script = session_script(":0", "doro", GpuMode::Software);
        assert!(
            script.contains("exec /usr/bin/gnome-shell --x11 --replace --mode=linuxhub-ubuntu-min")
        );
        assert!(!script.contains("doro_shell_pid"));
        assert!(!script.contains("gnome-shell --x11 --replace &"));
        assert!(!script.contains("launch.fifo"));
        assert!(!script.contains("clipboard-daemon"));
    }

    #[test]
    fn stop_cleans_up_owned_session_helpers() {
        let script = stop_script("doro");
        assert!(!script.contains("lotus"));
        assert!(script.contains("-x pulseaudio"));
        assert!(script.contains("-x gsd-media-keys"));
        assert!(script.contains("-x fcitx5"));
        assert!(script.contains("/usr/local/bin/husk-media-session stop"));
        assert!(script.contains("/pipewire-0.lock"));
        assert!(script.contains("rm -f '/tmp/runtime-doro'/linuxhub-clipboard.pid"));
        assert!(script.contains("'/tmp/runtime-doro'/linuxhub-session-bus.pid"));
    }

    fn assert_shell_syntax(script: &str) {
        let mut child = Command::new("sh")
            .arg("-n")
            .stdin(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .expect("start sh -n");
        child
            .stdin
            .take()
            .expect("stdin")
            .write_all(script.as_bytes())
            .expect("write script");
        let output = child.wait_with_output().expect("wait for sh -n");
        assert!(
            output.status.success(),
            "shell syntax failed: {}",
            String::from_utf8_lossy(&output.stderr)
        );
    }
}
