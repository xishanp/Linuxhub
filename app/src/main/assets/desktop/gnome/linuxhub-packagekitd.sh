#!/bin/sh
# LinuxHub: PackageKit calls polkit CheckAuthorization() with details.
# polkit only trusts uid 0 or the action owner for that call, while the
# private system bus activates services as the normal session user.
# Start packagekitd under the container's fake root identity so GNOME
# Software can install/update packages without the NotAuthorized dialog.
export NR_FAKE_UID=0
export NR_FAKE_GID=0
export DBUS_SYSTEM_BUS_ADDRESS=unix:path=/run/dbus/system_bus_socket
exec /usr/libexec/packagekitd --keep-environment --disable-timer "$@"
