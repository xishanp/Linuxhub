#!/usr/bin/env bash
# Backend-only acceptance test for the baked Electron/Chromium runtime.
# Runs through scripts/guest-exec.sh; no Android UI coordinate clicks.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GUEST_EXEC="$ROOT/scripts/guest-exec.sh"
GUEST_EXEC_TIMEOUT="${GUEST_EXEC_TIMEOUT:-900}" "$GUEST_EXEC" <<'GUEST'
set -u
export XDG_RUNTIME_DIR=/tmp/runtime-husk
export XDG_SESSION_TYPE=wayland
export XDG_CURRENT_DESKTOP=ubuntu:GNOME
export WAYLAND_DISPLAY=wayland-0
export DISPLAY=
export DBUS_SESSION_BUS_ADDRESS=unix:abstract=linuxhub-session-bus-myth-husk
fail=0
check_fail() { echo "FAIL $*"; fail=$((fail + 1)); }

echo "=== identity ==="
id
printf 'runtime='; cat /.doro-electron-apps-v1

echo "=== packages ==="
for pkg in code claude-desktop chromium chromium-common; do
  dpkg-query -W -f='${Package} ${Version} ${Status}\n' "$pkg" || check_fail "package $pkg"
done
for path in /usr/bin/code /usr/bin/claude-desktop /usr/bin/chromium; do
  test -e "$path" || check_fail "missing $path"
done
chromium --version
# `code --version` still initializes Electron in this runtime and can leave a
# permanent event loop. A bare `... | head` then deadlocks because dash waits
# for the still-running producer. Bound it and read the captured output.
code_version_out=/tmp/electron-validate-code-version.out
timeout -s KILL 20s /usr/share/code/code --version >"$code_version_out" 2>&1 || true
head -3 "$code_version_out"

echo "=== chromium headless 5x ==="
pass=0
for i in 1 2 3 4 5; do
  d="/tmp/electron-validate-chromium-$i"
  rm -rf "$d"
  mkdir -p "$d"
  out="/tmp/electron-validate-chromium-$i.out"
  err="/tmp/electron-validate-chromium-$i.err"
  timeout 90 chromium --headless=new --user-data-dir="$d" \
    --dump-dom "data:text/html,<html><body>CHROMIUM_POLICY_$i</body></html>" \
    >"$out" 2>"$err"
  rc=$?
  if [ "$rc" -eq 0 ] && grep -q "CHROMIUM_POLICY_$i" "$out"; then
    pass=$((pass + 1)); echo "RUN=$i RC=$rc DOM=1"
  else
    echo "RUN=$i RC=$rc DOM=0"; tail -20 "$err"; check_fail "chromium run $i"
  fi
  rm -rf "$d"
done
echo "PASS_RUNS=$pass/5"
[ "$pass" -eq 5 ] || check_fail "chromium headless $pass/5"

echo "=== chromium wayland window ==="
pkill -f '/usr/lib/chromium/chromium.*electron-validate-chromium-window' 2>/dev/null || true
cat >/tmp/electron-validate-chromium-window.html <<'HTML'
<!doctype html><meta charset="utf-8"><title>LinuxHub Chromium OK 中文</title>
<body><h1 id="status">INIT</h1><script>document.getElementById('status').textContent='DOM installed OK 中文'; document.title='LinuxHub Chromium OK 中文';</script></body>
HTML
rm -rf /tmp/electron-validate-chromium-window-profile
rm -f /tmp/electron-validate-chromium-window.{out,err,targets.json}
nohup chromium \
  --user-data-dir=/tmp/electron-validate-chromium-window-profile \
  --remote-debugging-port=9443 --remote-allow-origins='*' \
  file:///tmp/electron-validate-chromium-window.html \
  >/tmp/electron-validate-chromium-window.out 2>/tmp/electron-validate-chromium-window.err &
chromium_pid=$!
echo "CHROMIUM_PID=$chromium_pid"
ready=0
for i in $(seq 1 120); do
  if curl -fsS http://127.0.0.1:9443/json/list >/tmp/electron-validate-chromium-window.targets.json 2>/dev/null; then ready=1; break; fi
  if ! kill -0 "$chromium_pid" 2>/dev/null; then break; fi
  sleep 0.25
done
echo "DEVTOOLS_READY=$ready"
window_ready=0
if [ "$ready" -eq 1 ]; then
  # /json/list can answer before the renderer commits the document. Poll until
  # the title proves that HTML and its inline script actually ran.
  for i in $(seq 1 120); do
    curl -fsS http://127.0.0.1:9443/json/list >/tmp/electron-validate-chromium-window.targets.json 2>/dev/null || true
    if grep -q 'LinuxHub Chromium OK' /tmp/electron-validate-chromium-window.targets.json 2>/dev/null; then
      window_ready=1
      break
    fi
    if ! kill -0 "$chromium_pid" 2>/dev/null; then break; fi
    sleep 0.25
  done
  cat /tmp/electron-validate-chromium-window.targets.json
  echo "WINDOW_READY=$window_ready"
  [ "$window_ready" -eq 1 ] || check_fail "chromium window title"
else
  tail -40 /tmp/electron-validate-chromium-window.err
  check_fail "chromium window devtools"
fi
chromium_pid=$(pgrep -n -f 'electron-validate-chromium-window-profile' || true)
if [ -n "$chromium_pid" ] && [ -r "/proc/$chromium_pid/cmdline" ]; then
  echo "CHROMIUM_MAIN_PID=$chromium_pid"
  tr '\0' ' ' <"/proc/$chromium_pid/cmdline" | grep -oE -- '--(no-sandbox|in-process-gpu|ozone-platform=wayland|disable-gpu|password-store=basic)' | sort -u
fi
kill "$chromium_pid" 2>/dev/null || true

echo "=== vscode edit + integrated terminal ==="
BASE=/home/husk/VSCodeReverify
EXT="$BASE/ext"
rm -rf "$BASE"
rm -f /tmp/vscode-reverify-edit.txt /tmp/vscode-reverify-terminal.txt /tmp/vscode-reverify-done.txt /tmp/vscode-reverify.stdout /tmp/vscode-reverify.stderr
mkdir -p "$EXT" /tmp/vscode-reverify/user /tmp/vscode-reverify/extensions /home/husk/VSCodeTest
cat >"$EXT/package.json" <<'JSON'
{
  "name": "linuxhub-vscode-reverify",
  "publisher": "linuxhub",
  "version": "1.0.0",
  "engines": { "vscode": "^1.80.0" },
  "main": "./extension.js",
  "activationEvents": ["*"]
}
JSON
cat >"$EXT/extension.js" <<'JS'
const vscode = require('vscode');
const fs = require('fs');
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
async function activate() {
  const target = '/home/husk/VSCodeTest/reverify.txt';
  const editResult = '/tmp/vscode-reverify-edit.txt';
  const terminalResult = '/tmp/vscode-reverify-terminal.txt';
  const doneResult = '/tmp/vscode-reverify-done.txt';
  try {
    fs.writeFileSync(target, 'BEFORE\n', 'utf8');
    const doc = await vscode.workspace.openTextDocument(vscode.Uri.file(target));
    const editor = await vscode.window.showTextDocument(doc, { preview: false });
    const applied = await editor.edit(builder => {
      builder.insert(new vscode.Position(0, 0), 'DEFAULT_EDIT_OK\n');
    });
    const saved = await doc.save();
    const disk = fs.readFileSync(target, 'utf8');
    fs.writeFileSync(editResult, `applied=${applied} saved=${saved}\n${disk}`, 'utf8');
    const terminal = vscode.window.createTerminal({ name: 'LinuxHub Reverify', shellPath: '/bin/sh' });
    terminal.show();
    terminal.sendText("printf 'INTEGRATED_TERMINAL_OK\\n' > /tmp/vscode-reverify-terminal.txt; printf 'TERMINAL_PID=%s\\n' \"$$\" >> /tmp/vscode-reverify-terminal.txt; ps -o comm= -p \"$$\" >> /tmp/vscode-reverify-terminal.txt");
    let terminalSeen = false;
    for (let i = 0; i < 160; i++) {
      await sleep(250);
      if (fs.existsSync(terminalResult)) { terminalSeen = true; break; }
    }
    fs.writeFileSync(doneResult, `edit_applied=${applied}\nedit_saved=${saved}\nterminal_seen=${terminalSeen}\n`, 'utf8');
  } catch (error) {
    fs.writeFileSync(doneResult, `ERROR ${error && error.stack ? error.stack : String(error)}\n`, 'utf8');
  }
}
module.exports = { activate };
JS
timeout -s TERM -k 5s 180s /usr/share/code/code \
  --user-data-dir=/tmp/vscode-reverify/user \
  --extensions-dir=/tmp/vscode-reverify/extensions \
  --extensionDevelopmentPath="$EXT" \
  --disable-workspace-trust \
  --skip-welcome --skip-release-notes --skip-sessions-welcome \
  /home/husk/VSCodeTest \
  >/tmp/vscode-reverify.stdout 2>/tmp/vscode-reverify.stderr &
vscode_pid=$!
echo "VSCODE_LAUNCH_PID=$vscode_pid"
ready=0
for i in $(seq 1 240); do
  if [ -f /tmp/vscode-reverify-done.txt ]; then ready=1; break; fi
  if ! kill -0 "$vscode_pid" 2>/dev/null; then break; fi
  sleep 0.5
done
echo "VSCODE_DONE_FILE=$ready"
cat /tmp/vscode-reverify-done.txt 2>/dev/null || true
cat /tmp/vscode-reverify-edit.txt 2>/dev/null || check_fail "vscode edit artifact"
cat /tmp/vscode-reverify-terminal.txt 2>/dev/null || check_fail "vscode terminal artifact"
grep -q 'DEFAULT_EDIT_OK' /tmp/vscode-reverify-edit.txt 2>/dev/null || check_fail "vscode edit marker"
grep -q 'INTEGRATED_TERMINAL_OK' /tmp/vscode-reverify-terminal.txt 2>/dev/null || check_fail "vscode terminal marker"
vlog=$(find /tmp/vscode-reverify/user/logs -type f -name main.log 2>/dev/null | sort | tail -1)
if [ -n "$vlog" ]; then
  echo "VSCODE_LOG=$vlog"
  echo -n 'crash_markers='; grep -Eic 'SIGSEGV|SIGTRAP|code 11|crashed' "$vlog" || true
  echo -n 'unrecognized_no_sandbox='; grep -Eic "unrecognized option '--no-sandbox'" "$vlog" || true
fi
kill "$vscode_pid" 2>/dev/null || true

echo "=== claude desktop ==="
pkill -f '/usr/lib/claude-desktop/claude-desktop' 2>/dev/null || true
sleep 1
rm -f /tmp/claude-reverify.stdout /tmp/claude-reverify.stderr
nohup claude-desktop >/tmp/claude-reverify.stdout 2>/tmp/claude-reverify.stderr &
claude_pid=$!
echo "CLAUDE_LAUNCH_PID=$claude_pid"
alive=0
for i in $(seq 1 80); do
  if kill -0 "$claude_pid" 2>/dev/null; then alive=1; break; fi
  sleep 0.25
done
echo "ALIVE=$alive"
sleep 8
clog=$(find /home/husk/.config/Claude -type f -name main.log -printf '%T@ %p\n' 2>/dev/null | sort -n | tail -1 | cut -d' ' -f2-)
echo "CLAUDE_LOG=$clog"
echo -n 'boot_done='; grep -c 'boot: done' "$clog" 2>/dev/null || true
echo -n 'claude_url='; grep -c "topFrameUrl: 'https://claude.ai'" "$clog" 2>/dev/null || true
echo -n 'refusing_start='; grep -c 'refusing to start' /tmp/claude-reverify.stderr 2>/dev/null || true
[ "$alive" -eq 1 ] || check_fail "claude alive"
[ -n "$clog" ] && grep -q "topFrameUrl: 'https://claude.ai'" "$clog" || check_fail "claude login page"
if grep -q 'refusing to start' /tmp/claude-reverify.stderr 2>/dev/null; then check_fail "claude refused start"; fi
kill "$claude_pid" 2>/dev/null || true

echo "=== summary ==="
if [ "$fail" -eq 0 ]; then
  echo "ELECTRON_RUNTIME_PASS chromium=5/5 vscode=edit+terminal claude=login-page"
  exit 0
fi
echo "ELECTRON_RUNTIME_FAIL count=$fail"
exit 1
GUEST
