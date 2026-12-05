#!/bin/sh
EXT=/sdcard/Android/data/com.linuxhub.myth/files
CMD="$EXT/linuxhub-guest-exec.sh"
OUT="$EXT/linuxhub-guest-exec.out"
RC="$EXT/linuxhub-guest-exec.rc"

if [ -f "$CMD" ]; then
  rm -f "$OUT" "$RC"
  /bin/sh "$CMD" >"$OUT" 2>&1
  rc=$?
  printf '%s\n' "$rc" >"$RC"
  rm -f "$CMD"
  exit 0
fi

exec /bin/sh "$EXT/linuxhub-selfcheck-worker.sh"
