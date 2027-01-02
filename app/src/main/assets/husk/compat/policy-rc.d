#!/bin/sh
# Husk: there is no init system to start or stop services, and maintainer
# scripts must not fail trying.  101 = "do not run" (Debian policy; the same
# convention Docker and pbuilder images use).  invoke-rc.d and
# deb-systemd-invoke exit successfully without touching any service.
exit 101
