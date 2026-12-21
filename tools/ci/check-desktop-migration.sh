#!/bin/sh
# Fail if retired XFCE/Plank/X11 runtime code or assets return to the GNOME path.
set -eu
cd "$(dirname "$0")/../.." || exit 1

RETIRED='xfce|thunar|plank|genmon|xfwm|xfdesktop|xfconf|doro-x11'
FAIL=0

check_text_tree() {
    label=$1
    root=$2
    shift 2
    hits=$(find "$root" -type f "$@" -print0 2>/dev/null \
        | xargs -0 grep -nEi "$RETIRED" 2>/dev/null || true)
    if [ -n "$hits" ]; then
        printf 'FAIL: %s still contains retired desktop runtime references:\n%s\n' "$label" "$hits"
        FAIL=1
    else
        printf 'PASS: %s has no retired desktop runtime references\n' "$label"
    fi
}

hits=$(find app/src/main/java -type f \( -name '*.kt' -o -name '*.java' \) \
    ! -name 'LegacyDesktopCleanup.kt' -print0 \
    | xargs -0 grep -nEi "$RETIRED" 2>/dev/null || true)
if [ -n "$hits" ]; then
    printf 'FAIL: active application code contains retired desktop runtime references:\n%s\n' "$hits"
    FAIL=1
else
    printf 'PASS: active application code has no retired desktop runtime references\n'
fi

check_text_tree 'GNOME desktop assets' app/src/main/assets/desktop/gnome \
    \( -name '*.py' -o -name '*.sh' -o -name '*.desktop' -o -name '*.css' -o -name '*.xml' -o -name '*.ini' -o -name '*.json' -o -name '*.txt' \)
check_text_tree 'desktop helper assets' app/src/main/assets/desktop/profile \
    \( -name '*.py' -o -name '*.sh' -o -name '*.desktop' \)

retired_paths='app/src/main/assets/desktop/profile/doro-battery-status.sh
app/src/main/assets/desktop/profile/doro-home.desktop
app/src/main/assets/desktop/profile/doro-start-plank.sh
app/src/main/assets/desktop/profile/doro-terminal.desktop
app/src/main/assets/desktop/profile/doro-user-label.sh
app/src/main/assets/desktop/profile/doro-wallpaper-guard.sh
app/src/main/assets/desktop/profile/genmon-battery-8.rc
app/src/main/assets/desktop/profile/genmon-user-7.rc
app/src/main/assets/desktop/profile/gtk-settings.ini
app/src/main/assets/desktop/profile/gtk-user.css
app/src/main/assets/desktop/profile/gtk.css
app/src/main/assets/desktop/profile/helpers.rc
app/src/main/assets/desktop/profile/linuxhub-material.css
app/src/main/assets/desktop/profile/plank-autostart.desktop
app/src/main/assets/desktop/profile/plank-dock.theme
app/src/main/assets/desktop/profile/xfce4-desktop.xml
app/src/main/assets/desktop/profile/xfce4-panel.xml
app/src/main/assets/desktop/profile/xfce4-terminal.xml
app/src/main/assets/desktop/profile/xfwm4.xml
app/src/main/assets/desktop/profile/xsettings.xml
app/src/main/assets/desktop/gnome/helpers
app/src/main/assets/desktop/zh_CN-translations.tar
app/src/main/assets/desktop/whitesur-gtk.tar
app/src/main/assets/desktop/tela-circle.tar
app/src/main/assets/desktop/linuxhub-icons.bin
app/src/main/assets/offline/bootstrap-packages.txt
tools/plank-arm64
tools/whitesur-desktop
tools/desktop
tools/icons'
for path in $retired_paths; do
    if [ -e "$path" ]; then
        printf 'FAIL: retired asset/build path still exists: %s\n' "$path"
        FAIL=1
    fi
done
[ "$FAIL" -eq 0 ] && printf 'PASS: retired desktop asset and build paths are removed\n'

for path in \
    app/src/main/assets/desktop/profile/husk-android-window.py \
    app/src/main/assets/desktop/profile/linuxhub-deb-installer.desktop \
    app/src/main/assets/desktop/profile/linuxhub-deb-installer.sh; do
    if [ ! -f "$path" ]; then
        printf 'FAIL: required desktop helper missing: %s\n' "$path"
        FAIL=1
    fi
done

for manifest in \
    app/src/main/assets/offline/gnome-packages.txt \
    tools/offline/offline-gnome.lock.json \
    tools/offline/package-roots-ubuntu-gnome.txt; do
    if grep -nEi '"(lib)?(xfce|xfwm|xfdesktop|xfconf|thunar|plank|exo|garcon|tumbler)|^(lib)?(xfce|xfwm|xfdesktop|xfconf|thunar|plank|exo|garcon|tumbler)' "$manifest" >/dev/null 2>&1; then
        printf 'FAIL: GNOME package manifest contains retired desktop packages: %s\n' "$manifest"
        FAIL=1
    else
        printf 'PASS: GNOME package manifest is clean: %s\n' "$manifest"
    fi
done

if [ "$FAIL" -eq 0 ]; then
    echo 'desktop migration: PASS'
else
    echo 'desktop migration: FAIL'
fi
exit "$FAIL"
