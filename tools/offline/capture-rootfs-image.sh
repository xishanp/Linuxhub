#!/usr/bin/env bash
# Capture an initialized Husk rootfs as LinuxHub's single gzip tar image.
#
# This script is intended to run *inside the guest* after Electron/Chromium
# packages have been installed and verified. It keeps the verified system layer
# and dpkg state, but strips runtime directories and user test data. The clean
# /home/husk baseline from the previous image is appended so a fresh init does
# not inherit browser logins, temporary test files, caches, or credentials.
set -euo pipefail

if (($# != 2)); then
  echo "usage: $0 OUTPUT.tar.gz BASE_HOME.tar.gz" >&2
  exit 64
fi

output=$1
base_home=$2
work=$(mktemp -d /tmp/linuxhub-rootfs-home.XXXXXX)
trap 'rm -rf "$work"' EXIT

for path in \
  /usr/bin/code \
  /usr/bin/claude-desktop \
  /usr/bin/chromium \
  /var/lib/dpkg/status \
  /.doro-rootfs-ready \
  /.doro-vendor-apps-ready; do
  test -e "$path" || { echo "missing required rootfs entry: $path" >&2; exit 65; }
done

tar -xzf "$base_home" -C "$work"
test -f "$work/home/husk/.profile" || {
  echo "base home archive does not contain home/husk/.profile" >&2
  exit 66
}

mkdir -p "$(dirname "$output")"
partial="${output}.part"
rm -f "$partial"
rm -f "$output"

# Keep top-level runtime directories, but never archive mounted/volatile data.
# One tar invocation is mandatory: concatenating two tar streams inside one gzip
# member makes readers stop at the first archive's EOF marker. The second -C
# appends the clean user-home baseline after the verified system layer while
# keeping a single archive stream.
tar --format=gnu --numeric-owner --one-file-system --sort=name \
  --warning=no-file-changed --warning=no-file-removed \
  --exclude='./proc' \
  --exclude='./proc/*' \
  --exclude='./sys/*' \
  --exclude='./dev/*' \
  --exclude='./run/*' \
  --exclude='./tmp/*' \
  --exclude='./home/*' \
  --exclude='./media/*' \
  --exclude='./mnt/*' \
  --exclude='./var/cache/*' \
  --exclude='./var/log/*' \
  --exclude='./var/tmp/*' \
  --exclude='./var/lib/systemd/coredump/*' \
  --exclude='./root/.cache/*' \
  --exclude='./lost+found' \
  --exclude='./opt/claude-code' \
  --exclude='./opt/wechat' \
  --exclude='./opt/etest' \
  --exclude='./opt/e28' \
  --exclude='./opt/firefox/doro-profile/cache2' \
  --exclude='./opt/firefox/doro-profile/startupCache' \
  --exclude='./opt/firefox/doro-profile/storage' \
  --exclude='./opt/firefox/doro-profile/minidumps' \
  --exclude='./opt/firefox/doro-profile/crashes' \
  --exclude='./usr/lib/debug' \
  --exclude='./usr/share/AAVMF' \
  --exclude='./usr/share/applications/*wechat*' \
  --exclude='./usr/share/applications/*weixin*' \
  --exclude='./usr/share/applications/qemu.desktop' \
  --exclude='./usr/share/icons/*/*/apps/*wechat*' \
  --exclude='./usr/bin/wechat' \
  -C / -cf - . \
  -C "$work" home \
  | gzip -6 >"$partial"

gzip -t "$partial"
mv "$partial" "$output"
sha256sum "$output"
stat -c '%s %n' "$output"

# Cheap archive-level acceptance checks. The host repeats these after pulling.
required_entries=$(cat <<'ENTRIES'
./usr/bin/code
./usr/bin/claude-desktop
./usr/bin/chromium
./var/lib/dpkg/status
./.doro-vendor-apps-ready
home/husk/.profile
ENTRIES
)
archive_entries=$(mktemp)
tar -tzf "$output" >"$archive_entries"
while IFS= read -r entry; do
  grep -Fxq "$entry" "$archive_entries" || {
    echo "candidate image missing $entry" >&2
    exit 67
  }
done <<<"$required_entries"
rm -f "$archive_entries"
