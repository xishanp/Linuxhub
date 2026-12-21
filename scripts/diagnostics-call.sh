#!/usr/bin/env bash
# Call the DUMP-protected diagnostics provider in a specific Android user.
set -euo pipefail

USER_ID=0
MODE=""
COMMAND_FILE=""
while (($#)); do
  case "$1" in
    --user) USER_ID="$2"; shift 2 ;;
    status) MODE=status; shift ;;
    exec) MODE=exec; shift ;;
    --command-file) COMMAND_FILE="$2"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

[[ -n "$MODE" ]] || { echo "usage: $0 --user ID status|exec [--command-file FILE]" >&2; exit 2; }
command -v adb >/dev/null || { echo "adb not found" >&2; exit 127; }
adb get-state >/dev/null

URI=content://com.linuxhub.myth.diagnostics
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT

if [[ "$MODE" == "status" ]]; then
  adb shell content call --user "$USER_ID" --uri "$URI" --method status >"$tmp"
  python3 - "$tmp" <<'PY'
import base64, re, sys
raw = open(sys.argv[1], encoding='utf-8').read()
def field(name):
    m = re.search(rf'(?:^|[,{{ ]){re.escape(name)}=([^,}}\]]*)', raw)
    return m.group(1) if m else ''
print(f"initialized={field('initialized')}")
print(f"systemUsable={field('systemUsable')}")
print(f"username={field('username')}")
print(f"gpuProfile={field('gpuProfile')}")
print(f"gpuMode={field('gpuMode')}")
print(f"completedStep={field('completedStep')}")
print(f"failedMessage={field('failedMessage')}")
log_b64 = field('logTailB64')
if log_b64:
    try:
        sys.stdout.write('logTail:\n' + base64.b64decode(log_b64).decode('utf-8', 'replace') + '\n')
    except Exception:
        pass
PY
  exit 0
fi

if [[ -n "$COMMAND_FILE" ]]; then
  script="$(cat "$COMMAND_FILE")"
else
  script="$(cat)"
fi
[[ -n "$script" ]] || { echo "empty command" >&2; exit 2; }
arg="$(printf '%s' "$script" | base64 | tr -d '\n')"
adb shell content call --user "$USER_ID" --uri "$URI" --method execute \
  --arg "$arg" \
  --extra "timeoutMs:i:${DIAGNOSTICS_TIMEOUT_MS:-300000}" \
  --extra maxOutputChars:i:1000000 >"$tmp"

python3 - "$tmp" <<'PY'
import base64, re, sys
raw = open(sys.argv[1], encoding='utf-8').read()
def field(name):
    m = re.search(rf'(?:^|[,{{ ]){re.escape(name)}=([^,}}\]]*)', raw)
    return m.group(1) if m else ''
rc_text = field('exitCode')
if not rc_text:
    sys.stderr.write(raw)
    raise SystemExit(2)
rc = int(rc_text)
out_b64 = field('outputB64')
if out_b64:
    sys.stdout.write(base64.b64decode(out_b64).decode('utf-8', 'replace'))
else:
    sys.stderr.write(raw)
raise SystemExit(rc)
PY
