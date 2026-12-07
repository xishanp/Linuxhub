#!/bin/sh
# 校验「包清单」与「离线 deb 缓存」的版本是否一致。
#
# 清单（bootstrap-packages.txt / gnome-packages.txt）= 唯一真相源，写的是「要装哪个版本」；
# .cache/offline/bootstrap-debs/ = 只是下载产物。
# 两者一旦分叉，构建时按哪边走取决于脚本细节，就会产出不同版本的镜像 —— 2026-12-06
# 那次 systemd 8.19/8.18 错位事故的直接成因就是这种分叉。
#
# 用法:
#   verify-package-pins.sh [缓存目录] [--strict]
#   --strict 时「清单有、缓存没有」也算失败（默认只告警）
set -eu

here=$(cd -- "$(dirname -- "$0")" && pwd)
root=$(cd -- "$here/../.." && pwd)
lists_dir="$root/app/src/main/assets/offline"
cache="${1:-$root/.cache/offline/bootstrap-debs}"
strict=0
for a in "$@"; do [ "$a" = "--strict" ] && strict=1; done

[ -d "$lists_dir" ] || { printf 'FAIL: 找不到清单目录 %s\n' "$lists_dir" >&2; exit 2; }
[ -d "$cache" ]      || { printf 'FAIL: 找不到缓存目录 %s\n' "$cache" >&2; exit 2; }

tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
: > "$tmp/mismatch"; : > "$tmp/missing"

total=0; matched=0
for list in "$lists_dir"/bootstrap-packages.txt "$lists_dir"/gnome-packages.txt; do
    [ -f "$list" ] || continue
    printf '== %s\n' "$(basename "$list")"
    while IFS= read -r line; do
        case "$line" in ''|'#'*) continue;; esac
        # 形如 systemd_255.4-1ubuntu8.18_arm64.deb
        name=${line%%_*}
        rest=${line#*_}
        ver=${rest%%_*}
        total=$((total + 1))
        if [ -f "$cache/$line" ]; then
            matched=$((matched + 1))
            continue
        fi
        # 同一个包名在缓存里可能是别的版本
        hit=$(ls "$cache" 2>/dev/null | grep -E "^${name}_[^_]+_(all|arm64)\.deb$" | head -1 || true)
        if [ -n "$hit" ]; then
            cver=${hit#*_}; cver=${cver%%_*}
            printf 'MISMATCH  %-24s 清单=%-26s 缓存=%s\n' "$name" "$ver" "$cver" >> "$tmp/mismatch"
        else
            printf 'MISSING   %-24s 清单=%s\n' "$name" "$ver" >> "$tmp/missing"
        fi
    done < "$list"
done

n_mm=$(grep -c . "$tmp/mismatch" 2>/dev/null || true); n_mm=${n_mm:-0}
n_mi=$(grep -c . "$tmp/missing"  2>/dev/null || true); n_mi=${n_mi:-0}

printf '\n清单条目 %s，缓存里版本完全一致 %s\n' "$total" "$matched"
printf '版本不一致 %s，缓存缺失 %s\n' "$n_mm" "$n_mi"

fail=0
if [ "$n_mm" -ne 0 ]; then
    printf '\n[版本不一致] 清单和实际要装的 deb 不是一个版本——构建结果会取决于脚本按哪边走：\n'
    cat "$tmp/mismatch"
    fail=1
fi
if [ "$n_mi" -ne 0 ]; then
    printf '\n[缓存缺失] 前 15 条：\n'
    head -15 "$tmp/missing"
    if [ "$strict" -eq 1 ]; then
        fail=1
        printf '(strict 模式：计为失败)\n'
    else
        printf '(非 strict：仅告警；缓存允许只保存压缩包外的子集)\n'
    fi
fi

[ "$fail" -eq 0 ] && printf '\nPASS\n' || printf '\nFAIL\n'
exit "$fail"
