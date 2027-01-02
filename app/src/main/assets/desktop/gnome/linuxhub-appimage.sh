#!/bin/sh
# Husk: /dev/fuse is not usable in the Android app domain, so an AppImage cannot
# mount itself. The official AppImage runtime supports extracting to a temp
# directory and running from there via APPIMAGE_EXTRACT_AND_RUN=1.
export APPIMAGE_EXTRACT_AND_RUN=1
if [ "$#" -lt 1 ]; then
  echo "usage: linuxhub-appimage <file.AppImage> [args...]" >&2
  exit 2
fi
target=$1
shift
if [ ! -f "$target" ]; then
  echo "linuxhub-appimage: not a file: $target" >&2
  exit 2
fi
if [ ! -x "$target" ]; then
  chmod +x "$target" 2>/dev/null || true
fi
if [ ! -x "$target" ]; then
  echo "linuxhub-appimage: not executable: $target" >&2
  exit 126
fi
exec "$target" "$@"
