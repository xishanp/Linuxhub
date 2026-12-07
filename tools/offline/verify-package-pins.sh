#!/bin/sh
# 薄包装：真正的逻辑在 verify_package_pins.py（三方对账需要解析 json + sha256）。
# 保留 .sh 入口是为了跟 verify-rootfs-dpkg.sh 成对使用。
here=$(cd -- "$(dirname -- "$0")" && pwd)
exec python3 "$here/verify_package_pins.py" "$@"
