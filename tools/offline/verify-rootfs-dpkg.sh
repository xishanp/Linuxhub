#!/bin/sh
# 校验 rootfs 镜像里的 dpkg 数据库是否自洽 —— 不连设备、不起容器，纯离线。
#
# 为什么需要它：2026-12-06 有用户报「apt 装不了东西」。链子是
#   systemd 8.19 + systemd-sysv 8.18 错位
#   → systemd-sysv 判坏 → libpam-systemd 连带失效 → 它 Provides 的 logind 消失
#   → gnome-settings-daemon / polkitd 的 `default-logind | logind` 全部未满足
# 出厂镜像必须保证「所有包 install ok installed」+「同源包版本一致」，否则用户开机就是坏 apt。
#
# 用法:
#   verify-rootfs-dpkg.sh [rootfs-gnome-arm64.bin]     # 从镜像里抽 status 再查
#   DPKG_STATUS=/path/status verify-rootfs-dpkg.sh     # 直接查一份 status（CI / 自测用）
set -eu

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
bad="$tmp/bad"
: > "$bad"          # 先建空文件：没坏包时下面的 awk 不会写它

if [ -n "${DPKG_STATUS:-}" ]; then
    [ -s "$DPKG_STATUS" ] || { printf 'FAIL: DPKG_STATUS 不存在或为空: %s\n' "$DPKG_STATUS" >&2; exit 2; }
    cp "$DPKG_STATUS" "$tmp/status"
    printf '== 读取 %s\n' "$DPKG_STATUS"
else
    img="${1:-app/src/main/assets/offline/rootfs-gnome-arm64.bin}"
    [ -f "$img" ] || { printf '找不到镜像: %s\n' "$img" >&2; exit 2; }
    printf '== 从 %s 抽取 dpkg status\n' "$img"
    gzip -dc "$img" | tar -xO - 'var/lib/dpkg/status' > "$tmp/status" 2>/dev/null || true
    [ -s "$tmp/status" ] || { printf 'FAIL: 抽不出 var/lib/dpkg/status\n' >&2; exit 1; }
fi
printf '   status: %s 字节, %s 行\n' "$(wc -c < "$tmp/status" | tr -d ' ')" "$(wc -l < "$tmp/status" | tr -d ' ')"

fail=0

# 1) 所有包必须 install ok installed（半配置/半卸载会让 apt 全线瘫痪）
awk -v out="$bad" '
  function flush() { if (p != "" && s != "" && s != "install ok installed") print p " | " v " | " s >> out; p = ""; v = ""; s = "" }
  /^Package: /{ flush(); p = substr($0, 10) }
  /^Version: /{ v = substr($0, 10) }
  /^Status: /{ s = substr($0, 9) }
  /^$/{ flush() }
  END{ flush() }
' "$tmp/status"
n_bad=$(grep -c . "$bad" 2>/dev/null || true)
n_bad=${n_bad:-0}
if [ "$n_bad" -ne 0 ]; then
    printf 'FAIL: %s 个包不在 install ok installed 状态\n' "$n_bad" >&2
    head -10 "$bad" | sed 's/^/   /' >&2
    fail=1
else
    printf 'OK  : 全部包 install ok installed\n'
fi

# 2) 同源包版本必须一致
check_group() {
    group="$1"; shift
    vers=""; missing=0
    for p in $*; do
        v=$(awk -v P="$p" '/^Package: /{cur=substr($0,10)} /^Version: /{ if (cur==P) { print substr($0,10); exit } }' "$tmp/status")
        if [ -z "$v" ]; then
            printf 'FAIL: %s 组里缺包 %s\n' "$group" "$p" >&2
            fail=1; missing=1
        fi
        vers="$vers$v
"
    done
    [ "$missing" -eq 0 ] || return
    n_uniq=$(printf '%s' "$vers" | sort -u | sed '/^$/d' | wc -l | tr -d ' ')
    if [ "$n_uniq" -gt 1 ]; then
        printf 'FAIL: %s 组版本不一致\n' "$group" >&2
        i=0
        for p in $*; do
            i=$((i + 1))
            printf '   %-22s %s\n' "$p" "$(printf '%s' "$vers" | sed -n "${i}p")" >&2
        done
        fail=1
    else
        printf 'OK  : %-16s 版本一致 (%s)\n' "$group" "$(printf '%s' "$vers" | sed -n '1p')"
    fi
}

check_group "systemd 全家" systemd systemd-sysv libpam-systemd libsystemd0 libsystemd-shared
check_group "glibc" libc6
check_group "apt 本体" apt libapt-pkg6.0t64

[ "$fail" -eq 0 ] && printf '\nPASS\n' || printf '\nFAIL\n'
exit "$fail"
