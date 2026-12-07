#!/bin/sh
# 出包前/出包后的两道离线门禁，一条命令跑完。任何一道红都不该发版。
#
#   1) verify-package-pins.sh  —— 清单/lock/缓存 三方对账（防「从缓存直接装」发出未验证版本）
#   2) verify-rootfs-dpkg.sh   —— 出厂镜像的 dpkg 自洽性（全包 installed + 同源版本一致）
#
# 用法: preflight.sh [--strict]
set -eu
here=$(cd -- "$(dirname -- "$0")" && pwd)
rc=0

printf '\n########## 1/2  清单 / lock / 缓存 ##########\n'
sh "$here/verify-package-pins.sh" "$@" || rc=1

printf '\n########## 2/2  出厂镜像 dpkg 自洽性 ##########\n'
sh "$here/verify-rootfs-dpkg.sh" || rc=1

if [ "$rc" -eq 0 ]; then printf '\n==== PREFLIGHT PASS ====\n'; else printf '\n==== PREFLIGHT FAIL ====\n'; fi
exit "$rc"
