#!/usr/bin/env bash
# Destructive release-gate test: clear app data, run the production
# initialization engine through the DUMP-protected diagnostics activity, then
# exercise the installed Electron apps entirely through backend channels.
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PACKAGE=com.linuxhub.myth
ACTIVITY="$PACKAGE/com.java.myapplication.DiagnosticsActivity"
EXT=/sdcard/Android/data/$PACKAGE/files
BACKUP="${LINUXHUB_PREINIT_BACKUP:-$ROOT/.cache/backups/preinit-home-20261206.tar.gz}"
USERNAME="${LINUXHUB_INIT_USERNAME:-husk}"

if [[ "${1:-}" != "--yes-destroy-container" ]]; then
  cat >&2 <<'USAGE'
Refusing to clear the container without explicit confirmation.
Run:
  scripts/provision-from-scratch.sh --yes-destroy-container

Optional:
  LINUXHUB_INIT_USERNAME=husk
  LINUXHUB_INIT_PASSWORD=...       # otherwise a random password file is created
  LINUXHUB_PREINIT_BACKUP=/path/to/home-backup.tar.gz
USAGE
  exit 2
fi

command -v adb >/dev/null || { echo "adb not found" >&2; exit 127; }
adb get-state >/dev/null
[[ -s "$BACKUP" ]] || {
  echo "pre-init backup missing or empty: $BACKUP" >&2
  exit 3
}

if [[ -n "${LINUXHUB_INIT_PASSWORD:-}" ]]; then
  password="$LINUXHUB_INIT_PASSWORD"
  password_file="(environment)"
else
  mkdir -p "$ROOT/.cache/backups"
  password_file="$ROOT/.cache/backups/fresh-init-password-$(date +%Y%m%d-%H%M%S).txt"
  openssl rand -base64 24 | tr -d '\n' >"$password_file"
  chmod 600 "$password_file"
  password="$(cat "$password_file")"
fi

cleanup_secret() {
  adb shell "rm -f '$EXT/linuxhub-init.secret'" >/dev/null 2>&1 || true
}
trap cleanup_secret EXIT

echo "WARNING: this deletes the current container data for $PACKAGE"
echo "backup=$BACKUP"
echo "password_file=$password_file"
adb shell pm clear "$PACKAGE"
adb shell mkdir -p "$EXT"

secret_tmp="$(mktemp)"
printf '%s' "$password" >"$secret_tmp"
adb push "$secret_tmp" "$EXT/linuxhub-init.secret" >/dev/null
rm -f "$secret_tmp"
adb shell "chmod 644 '$EXT/linuxhub-init.secret'"

adb shell am start -W -n "$ACTIVITY" \
  --ez initialize_container true \
  --es init_username "$USERNAME" \
  --es init_password_file "$EXT/linuxhub-init.secret" >/dev/null
cleanup_secret
unset password

progress="$EXT/linuxhub-diagnostics-init.progress"
result="$EXT/linuxhub-diagnostics-init.out"
rc_file="$EXT/linuxhub-diagnostics-init.rc"
deadline=$((SECONDS + 1800))
while (( SECONDS < deadline )); do
  if adb shell "[ -f '$rc_file' ]" >/dev/null 2>&1; then
    rc="$(adb shell "cat '$rc_file'" | tr -d '\r\n')"
    [[ -n "$rc" ]] && break
  fi
  adb shell "cat '$progress' 2>/dev/null" || true
  sleep 5
done

if ! adb shell "[ -f '$rc_file' ]" >/dev/null 2>&1; then
  echo "fresh initialization timed out after 1800s" >&2
  adb shell "cat '$result' 2>/dev/null" >&2 || true
  exit 124
fi

echo "=== initialization result ==="
adb shell "cat '$result'; printf 'rc='; cat '$rc_file'"
if [[ "$rc" != "0" ]]; then
  echo "fresh initialization failed" >&2
  exit 1
fi

# Install the backend self-check hook before the new desktop session starts.
adb push "$ROOT/scripts/linuxhub-selfcheck-wrapper.sh" "$EXT/linuxhub-selfcheck.sh" >/dev/null
adb shell "chmod 755 '$EXT/linuxhub-selfcheck.sh'"
adb shell am start -W -n "$ACTIVITY" --ez start_desktop true >/dev/null

echo "=== fresh guest identity and baked apps ==="
GUEST_EXEC_TIMEOUT=300 "$ROOT/scripts/guest-exec.sh" <<'GUEST'
id
cat /.doro-electron-apps-v1
dpkg-query -W -f='${Package} ${Version} ${Status}\n' code claude-desktop chromium chromium-common
test -x /usr/bin/code
test -x /usr/bin/claude-desktop
test -x /usr/bin/chromium
GUEST

echo "=== Electron runtime acceptance ==="
GUEST_EXEC_TIMEOUT=900 "$ROOT/scripts/validate-electron-runtime.sh"
