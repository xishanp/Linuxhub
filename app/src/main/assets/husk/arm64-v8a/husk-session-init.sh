#!/bin/sh
# husk-session-init.sh - official entry point for the Husk session supervisor.
#
# usage: husk-session-init.sh <rootfs-dir>
#
# It runs the guest's freestanding static husk-init directly (so the libc loader
# and path shim are not in the supervisor's own dependency path), after making
# sure the guest log socket and runtime/log directories exist. The service list
# lives in <rootfs>/etc/husk/services.conf. This is a session supervisor, not
# PID 1: it reaps and manages only its own session subtree.
set -eu
umask 022
BASE=$(cd "$(dirname "$0")" && pwd -P)
[ $# -ge 1 ] || { echo "usage: husk-session-init.sh <rootfs> [--]" >&2; exit 64; }
ROOTFS=$(cd "$1" && pwd -P); shift
[ "${1:-}" = "--" ] && shift
[ $# -eq 0 ] || { echo "husk-session-init: unexpected argument: $1" >&2; exit 64; }

NR_LD=${NR_LD:-$BASE/libld.so}
[ -x "$NR_LD" ] || { echo "husk-session-init: loader not executable: $NR_LD" >&2; exit 69; }
[ -x "$ROOTFS/usr/bin/husk-init" ] || { echo "husk-session-init: missing $ROOTFS/usr/bin/husk-init" >&2; exit 69; }
[ -f "$ROOTFS/etc/husk/services.conf" ] || {
    echo "husk-session-init: missing $ROOTFS/etc/husk/services.conf" >&2
    exit 65
}

# Do not spawn husk-logd here: this script execs the supervisor, so a child
# started before exec would sit outside the service table and survive stop.
# Add it to services.conf when a session needs /dev/log, or let the caller own it.
mkdir -p "$ROOTFS/run/husk" "$ROOTFS/var/log/husk" 2>/dev/null || true

export NR_ROOTFS="$ROOTFS"
export NR_LD
# The services inherit the caller's DISPLAY/DBUS/XDG/GPU environment. husk-init
# itself replaces PATH and HOME for each service with guest values.
exec "$ROOTFS/usr/bin/husk-init"
