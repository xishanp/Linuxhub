#!/usr/bin/env bash
# Run a diagnostic command inside the initialized Husk guest without touching UI.
#
# This uses the app's existing session self-check trigger as a one-shot command
# channel. The trigger runs under the real guest user and session environment.
#
# Usage:
#   scripts/guest-exec.sh 'id; pwd; echo "$DISPLAY"'
#   printf '%s\n' 'long command' | scripts/guest-exec.sh
#   LINUXHUB_ANDROID_USER=10 scripts/guest-exec.sh 'id'  # secondary user
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
EXT=/sdcard/Android/data/com.linuxhub.myth/files
CMD="$EXT/linuxhub-guest-exec.sh"
OUT="$EXT/linuxhub-guest-exec.out"
RC="$EXT/linuxhub-guest-exec.rc"
TRIGGER="$EXT/linuxhub-selfcheck.run"
WRAPPER="$EXT/linuxhub-selfcheck.sh"
TIMEOUT_SEC="${GUEST_EXEC_TIMEOUT:-300}"
ANDROID_USER="${LINUXHUB_ANDROID_USER:-0}"
TMP="$(mktemp)"
trap 'rm -f "$TMP"' EXIT

if (($#)); then
  printf '%s\n' "$*" >"$TMP"
else
  cat >"$TMP"
fi

command -v adb >/dev/null || { echo "adb not found" >&2; exit 127; }
adb get-state >/dev/null

# Secondary users have an isolated /sdcard namespace. Route through the
# app's DUMP-protected ContentProvider instead of the primary-user dropbox.
if [[ "$ANDROID_USER" != "0" ]]; then
  DIAGNOSTICS_TIMEOUT_MS=$((TIMEOUT_SEC * 1000)) \
    "$ROOT/scripts/diagnostics-call.sh" --user "$ANDROID_USER" exec --command-file "$TMP"
  exit $?
fi

# Serialize diagnostics so two callers cannot overwrite each other's command.
LOCK="/tmp/linuxhub-guest-exec.$(adb get-serialno).lock"
if ! mkdir "$LOCK" 2>/dev/null; then
  echo "another guest command is already running: $LOCK" >&2
  exit 75
fi
trap 'rmdir "$LOCK" 2>/dev/null || true; rm -f "$TMP"' EXIT

# Publish the session-start hook before triggering it. This also makes the
# channel survive a clean app-data reset, where Android removes the app's
# external files directory.
adb push "$ROOT/scripts/linuxhub-selfcheck-wrapper.sh" "$WRAPPER" >/dev/null
adb push "$TMP" "$CMD" >/dev/null
adb shell "chmod 755 '$WRAPPER' '$CMD'; rm -f '$OUT' '$RC' '$TRIGGER'; touch '$TRIGGER'"

deadline=$((SECONDS + TIMEOUT_SEC))
while (( SECONDS < deadline )); do
  if adb shell "[ -f '$RC' ]" >/dev/null 2>&1; then
    break
  fi
  sleep 0.25
done

if ! adb shell "[ -f '$RC' ]" >/dev/null 2>&1; then
  echo "guest command timed out after ${TIMEOUT_SEC}s" >&2
  adb shell "tail -80 '$EXT/linuxhub-selfcheck.out'" 2>/dev/null || true
  exit 124
fi

adb shell "cat '$OUT'" || true
rc="$(adb shell "cat '$RC'" | tr -d '\r\n')"
adb shell "rm -f '$OUT' '$RC'" >/dev/null 2>&1 || true
exit "${rc:-1}"
