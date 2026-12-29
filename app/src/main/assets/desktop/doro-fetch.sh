#!/bin/sh
# LinuxHub Android terminal welcome card. Cosmetic only: never print a traceback.
tmp=$(mktemp /tmp/doro-fetch.XXXXXX 2>/dev/null) || exit 0
trap 'rm -f "$tmp"' EXIT HUP INT TERM

logo=/usr/local/share/linuxhub/fastfetch-logo.txt
# Keep the original compact module list and big 44x22 logo for the Android-side
# terminal. Desktop GNOME Terminal uses the full 29-module config instead.
structure='Title:Separator:OS:Kernel:Uptime:Packages:Shell:Terminal:CPU:GPU:Memory:Colors'

locale=${LC_ALL:-${LC_MESSAGES:-${LANG:-}}}
case "$locale" in
    ru*) ready_message='Контейнер готов · Введите команду, чтобы начать' ;;
    zh*) ready_message='容器已就绪 · 输入命令开始工作' ;;
    '') ready_message='容器已就绪 · 输入命令开始工作' ;;
    *) ready_message='Container ready · Type a command to get started' ;;
esac

fallback() {
    user=$(id -un 2>/dev/null)
    [ -n "$user" ] || user=${USER:-user}
    printf 'LinuxHub  |  %s@Linuxhub\n' "$user"
    printf '%s\n' "$ready_message"
}

if ! command -v fastfetch >/dev/null 2>&1; then
    fallback
    exit 0
fi

cols=${COLUMNS:-}
if [ -z "$cols" ] && [ -t 1 ]; then
    cols=$(tput cols 2>/dev/null || true)
fi
if [ -z "$cols" ]; then
    size=$(stty size 2>/dev/null || true)
    if [ -n "$size" ]; then
        cols=${size#* }
    fi
fi
case "$cols" in
    ''|*[!0-9]*) cols=80 ;;
esac
position=top
if [ "$cols" -ge 90 ] 2>/dev/null; then
    position=left
fi

if [ -s "$logo" ]; then
    fastfetch --pipe false --config none --file "$logo" \
        --logo-color-1 '#fddcd5' \
        --logo-color-2 '#fc6a62' \
        --logo-color-3 '#da1d3e' \
        --logo-color-4 '#fc4929' \
        --logo-color-5 '#fcfaf9' \
        --logo-position "$position" \
        --structure "$structure" >"$tmp" 2>/dev/null && [ -s "$tmp" ] && cat "$tmp" && exit 0
fi

# Deliberately do not fall back to the global/default fastfetch config: the
# Android terminal must stay compact even when the desktop config is full.
fastfetch --pipe false --config none --logo none --structure "$structure" >"$tmp" 2>/dev/null \
    && [ -s "$tmp" ] && cat "$tmp" && exit 0
fallback
