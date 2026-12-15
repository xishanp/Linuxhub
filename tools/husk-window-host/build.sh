#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/app/src/main/assets/husk/window/husk-window-host.dex"
ANDROID_JAR="${ANDROID_JAR:-}"
if [[ -z "$ANDROID_JAR" ]]; then
  for p in "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/platforms/android-*/android.jar; do
    [[ -f "$p" ]] && ANDROID_JAR="$p"
  done
fi
[[ -f "$ANDROID_JAR" ]] || { echo "android.jar not found; set ANDROID_JAR" >&2; exit 1; }
D8="${D8:-}"
if [[ -z "$D8" ]]; then
  for p in "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/build-tools/*/d8; do
    [[ -x "$p" ]] && D8="$p"
  done
fi
[[ -x "$D8" ]] || { echo "d8 not found; set D8" >&2; exit 1; }
JAVAC="${JAVAC:-${JAVA_HOME:+$JAVA_HOME/bin/javac}}"
JAVAC="${JAVAC:-$(command -v javac)}"
TMP="$(mktemp -d /tmp/husk-window-host.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/classes" "$TMP/dex" "$(dirname "$OUT")"
"$JAVAC" --release 8 -cp "$ANDROID_JAR" -d "$TMP/classes" \
  "$ROOT/tools/husk-window-host/src/com/linuxhub/husk/window/WindowHost.java"
(cd "$TMP/classes" && jar cf "$TMP/host.jar" .)
"$D8" --lib "$ANDROID_JAR" --output "$TMP/dex" "$TMP/host.jar"
cp "$TMP/dex/classes.dex" "$OUT"
echo "built $OUT ($(wc -c < "$OUT") bytes)"
