#!/bin/sh
# LinuxHub desktop language switcher (runs inside the Ubuntu guest).
set -eu

config_dir="${XDG_CONFIG_HOME:-$HOME/.config}/linuxhub"
config_file="$config_dir/locale"
mkdir -p "$config_dir"

current=""
[ -f "$config_file" ] && current=$(cat "$config_file" 2>/dev/null || true)
if [ -z "$current" ]; then
    case "${LANG:-}" in
        ru*) current="ru_RU.UTF-8" ;;
        zh*) current="zh_CN.UTF-8" ;;
        *) current="en_US.UTF-8" ;;
    esac
fi

case "$current" in
    ru*) ui_lang=ru ;;
    zh*) ui_lang=zh ;;
    *) ui_lang=en ;;
esac

case "$ui_lang" in
    ru)
        title="Язык LinuxHub"
        text="Выберите язык интерфейса рабочего стола Ubuntu:"
        done="Язык выбран. Вернитесь в LinuxHub и перезапустите рабочий стол."
        ;;
    zh)
        title="LinuxHub 语言"
        text="选择 Ubuntu 桌面界面语言："
        done="语言已选择。请返回 LinuxHub 并重新启动桌面。"
        ;;
    *)
        title="LinuxHub Language"
        text="Choose the interface language for the Ubuntu desktop:"
        done="Language selected. Return to LinuxHub and restart the desktop."
        ;;
esac

en_flag=FALSE; ru_flag=FALSE; zh_flag=FALSE
case "$current" in
    ru*) ru_flag=TRUE ;;
    zh*) zh_flag=TRUE ;;
    *) en_flag=TRUE ;;
esac

choice=$(zenity --list --radiolist --title="$title" --text="$text" \
    --column="Select" \
    --column="Language" \
    "$en_flag" "English" \
    "$ru_flag" "Русский" \
    "$zh_flag" "中文" 2>/dev/null) || exit 0

case "$choice" in
    "Русский") new_locale="ru_RU.UTF-8" ;;
    "中文") new_locale="zh_CN.UTF-8" ;;
    "English") new_locale="en_US.UTF-8" ;;
    *) exit 0 ;;
esac

printf '%s\n' "$new_locale" > "$config_file"

# Ensure the Russian layout is available for typing when Russian is selected.
if [ "$new_locale" = "ru_RU.UTF-8" ] && command -v gsettings >/dev/null 2>&1; then
    current_sources=$(gsettings get org.gnome.desktop.input-sources sources 2>/dev/null || true)
    case "$current_sources" in
        *"'ru'"*) ;;
        "[]"|"@as []") gsettings set org.gnome.desktop.input-sources sources "[('xkb','us'),('xkb','ru')]" 2>/dev/null || true ;;
        \[*\]) gsettings set org.gnome.desktop.input-sources sources "${current_sources%]}, ('xkb','ru')]" 2>/dev/null || true ;;
    esac
fi

zenity --info --title="$title" --text="$done" 2>/dev/null || true
