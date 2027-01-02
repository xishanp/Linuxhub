#!/usr/bin/env python3
"""Release gate: shipping image baseline, APT indices, delta and APK runtime assets."""
from __future__ import annotations

import argparse
import gzip
import hashlib
import io
import json
import lzma
import re
import sys
import tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LOCK = ROOT / "tools/offline/rootfs-image.lock.json"
MANAGER = ROOT / "app/src/main/java/com/doro/terminal/shell/linux/LinuxContainerManager.kt"
RUNTIME = ROOT / "app/src/main/java/com/doro/terminal/shell/linux/HuskRuntime.kt"
IMAGE = ROOT / "app/src/main/assets/offline/rootfs-gnome-arm64.bin"
MANIFEST = ROOT / "app/src/main/assets/offline/container-assets.manifest"
DELTA = ROOT / "app/src/main/assets/offline/container-assets.tar"
HUSK_DIR = ROOT / "app/src/main/assets/husk/arm64-v8a"
GRADLE = ROOT / "app/build.gradle.kts"
ABOUT = ROOT / "app/src/main/java/com/java/myapplication/AboutPage.kt"
OFFLINE_DOC = ROOT / "OFFLINE_ASSETS.md"
PROFILE_DOC = ROOT / "docs/ai/PROJECT_PROFILE.md"


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(8 * 1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def fail(message: str) -> None:
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)


def require(condition: bool, message: str) -> None:
    if not condition:
        fail(message)


def check_manager(lock: dict) -> None:
    text = MANAGER.read_text()
    size = re.search(r"SYSTEM_IMAGE_SIZE\s*=\s*(\d+)L", text)
    sha = re.search(r'SYSTEM_IMAGE_SHA256\s*=\s*"([0-9a-f]{64})"', text)
    require(size and int(size.group(1)) == lock["size"], "SYSTEM_IMAGE_SIZE != lock")
    require(sha and sha.group(1) == lock["sha256"], "SYSTEM_IMAGE_SHA256 != lock")


def check_shipping_docs(lock: dict) -> None:
    size = f"{lock['size']:,}"
    digest = lock["sha256"]
    for doc in (OFFLINE_DOC, PROFILE_DOC):
        text = doc.read_text()
        require(size in text, f"{doc.relative_to(ROOT)} system image size != lock")
        require(digest in text, f"{doc.relative_to(ROOT)} system image sha256 != lock")
    require(
        "镜像基线 0.0.45，APK 运行时覆盖为 0.0.69" in OFFLINE_DOC.read_text(),
        "OFFLINE_ASSETS missing rootfs baseline / APK overlay statement",
    )
    require(
        "rootfs baseline 0.0.45; APK runtime overlay upgrades it to 0.0.69" in PROFILE_DOC.read_text(),
        "PROJECT_PROFILE missing rootfs baseline / APK overlay statement",
    )


def check_runtime_assets() -> None:
    gradle = GRADLE.read_text()
    require(re.search(r"versionCode\s*=\s*213\b", gradle) is not None,
            "app versionCode is not 213")
    require('versionName = "Myth-Athena"' in gradle,
            "app versionName is not Myth-Athena")
    about = ABOUT.read_text()
    require('HuskCoreVersion = "0.0.69"' in about,
            "AboutPage HuskCoreVersion is not 0.0.69")
    text = RUNTIME.read_text()
    require('const val VERSION = "0.0.69"' in text, "HuskRuntime.VERSION != 0.0.69")
    require('husk-runtime-0.0.69-20270102-r245' in text or 'const val ASSET_REVISION = "husk-runtime-$VERSION-20270102-r245"' in text,
            "HuskRuntime asset revision is not 0.0.69")
    mapping = {
        "libld.so": "LOADER_SHA256",
        "libc.so.6": "LIBC_PATCHED_SHA256",
        "husk-usermgr": "USERMGR_SHA256",
        "husk-ldconfig": "LDCONFIG_SHA256",
        "husk-su": "SU_SHA256",
        "husk-init": "HUSK_INIT_SHA256",
        "husk-session-init.sh": "HUSK_SESSION_INIT_SHA256",
        "services.conf.example": "SERVICES_CONF_TEMPLATE_SHA256",
        "libgstpipewire.so": "GST_PIPEWIRE_SHA256",
        "libhusk_v4l2.so": "V4L2_BRIDGE_SHA256",
    }
    for filename, constant in mapping.items():
        path = HUSK_DIR / filename
        require(path.is_file(), f"missing Husk runtime asset {filename}")
        match = re.search(rf"const val {constant}\s*=\s*\"([0-9a-f]{{64}})\"", text)
        require(match is not None, f"HuskRuntime.{constant} is missing")
        describe = sha256_file(path)
        require(describe == match.group(1),
                f"{filename} sha256 does not match HuskRuntime.{constant}")
    compat = {
        "pkexec": "COMPAT_PKEXEC_SHA256",
        "systemctl": "COMPAT_SYSTEMCTL_SHA256",
        "loginctl": "COMPAT_LOGINCTL_SHA256",
        "systemd-detect-virt": "COMPAT_DETECT_VIRT_SHA256",
        "who": "COMPAT_WHO_SHA256",
        "policy-rc.d": "COMPAT_POLICY_RC_D_SHA256",
        "aria2c": "COMPAT_ARIA2C_SHA256",
        "libaria2.so.0": "COMPAT_LIBARIA2_SHA256",
        "libssh2.so.1": "COMPAT_LIBSSH2_SHA256",
        "notify-send": "COMPAT_NOTIFY_SEND_SHA256",
        "linuxhub-compat-deepin_2.0.0_all.deb": "COMPAT_DEEPIN_DEB_SHA256",
    }
    for filename, constant in compat.items():
        path = ROOT / "app/src/main/assets/husk/compat" / filename
        require(path.is_file(), f"missing compat asset {filename}")
        match = re.search(rf"const val {constant}\s*=\s*\"([0-9a-f]{{64}})\"", text)
        require(match is not None, f"HuskRuntime.{constant} is missing")
        require(sha256_file(path) == match.group(1),
                f"{filename} sha256 does not match HuskRuntime.{constant}")
    gnome_sw = ROOT / "app/src/main/assets/offline/gnome-software/gnome-software-debs.tgz"
    require(gnome_sw.is_file(), "missing gnome-software offline deb asset")
    match = re.search(r'GNOME_SOFTWARE_DEBS_SHA256\s*=\s*"([0-9a-f]{64})"', MANAGER.read_text())
    require(match is not None, "LinuxContainerManager.GNOME_SOFTWARE_DEBS_SHA256 is missing")
    require(sha256_file(gnome_sw) == match.group(1),
            "gnome-software offline deb sha256 mismatch")
    with tarfile.open(gnome_sw, "r:gz") as archive:
        names = archive.getnames()
    require(len(names) == 42, f"gnome-software offline pack should contain 42 debs, got {len(names)}")
    require(any(n.startswith("gnome-software_") for n in names),
            "gnome-software offline pack missing gnome-software deb")
    require(not any(n.startswith("libssl3t64_") for n in names),
            "gnome-software offline pack must not downgrade libssl3t64")
    ssh_runtime = ROOT / "app/src/main/assets/offline/ssh/ssh-server-runtime.tgz"
    require(ssh_runtime.is_file(), "missing SSH server runtime asset")
    match = re.search(r'SSH_SERVER_RUNTIME_SHA256\s*=\s*"([0-9a-f]{64})"', MANAGER.read_text())
    require(match is not None, "LinuxContainerManager.SSH_SERVER_RUNTIME_SHA256 is missing")
    require(sha256_file(ssh_runtime) == match.group(1),
            "SSH server runtime sha256 mismatch")
    with tarfile.open(ssh_runtime, "r:gz") as archive:
        ssh_names = {name.removeprefix("./") for name in archive.getnames()}
    for required_name in (
        "usr/sbin/dropbear",
        "usr/bin/dropbearkey",
        "usr/local/bin/linuxhub-sshd",
        "usr/lib/sftp-server",
        "usr/lib/aarch64-linux-gnu/libtomcrypt.so.1",
        "usr/lib/aarch64-linux-gnu/libtommath.so.1",
    ):
        require(required_name in ssh_names,
                f"SSH server runtime missing {required_name}")
    check_compat_deb()


def read_ar_member(path: Path, wanted: str) -> bytes:
    """Read one member from a Debian ar archive without external tools."""
    data = path.read_bytes()
    require(data.startswith(b"!<arch>\n"), f"{path.name} is not an ar archive")
    pos = 8
    while pos + 60 <= len(data):
        header = data[pos:pos + 60]
        name = header[:16].decode("ascii", "replace").strip()
        size_text = header[48:58].decode("ascii", "replace").strip()
        require(size_text.isdigit(), f"{path.name} has a bad ar member header")
        size = int(size_text)
        body = data[pos + 60:pos + 60 + size]
        if name == wanted:
            return body
        pos += 60 + size + (size & 1)
    fail(f"{path.name} has no {wanted} member")


def check_compat_deb() -> None:
    """The dpkg alias shim must stay generic and ABI-safe, not app-specific."""
    deb = ROOT / "app/src/main/assets/husk/compat/linuxhub-compat-deepin_2.0.0_all.deb"
    require(deb.is_file(), "missing linuxhub-compat-deepin_2.0.0_all.deb")
    require(read_ar_member(deb, "debian-binary").strip() == b"2.0",
            "compat deb has a bad debian-binary")
    control_xz = read_ar_member(deb, "control.tar.xz")
    with tarfile.open(fileobj=io.BytesIO(lzma.decompress(control_xz))) as archive:
        member = archive.extractfile("./control")
        require(member is not None, "compat deb control file is unreadable")
        control = member.read().decode("utf-8")
    for token in (
        "Version: 2.0.0",
        "Provides: libqt5qml-graphicaleffects (= 5.15.13), qtbase-abi-5-15-8 (= 5.15.13), libsane (= 1.2.1), libturbojpeg0 (= 1:2.1.5)",
        "Depends: qml-module-qtgraphicaleffects, libqt5core5t64, libsane1, libturbojpeg",
    ):
        require(token in control, f"compat deb control is missing: {token}")
    data_xz = read_ar_member(deb, "data.tar.xz")
    with tarfile.open(fileobj=io.BytesIO(lzma.decompress(data_xz))) as archive:
        entries = {member.name: member for member in archive.getmembers()}
    for name in (".", "./usr", "./usr/share", "./usr/share/doc",
                 "./usr/share/doc/linuxhub-compat-deepin"):
        member = entries.get(name)
        require(member is not None and member.isdir(),
                f"compat deb entry {name} must be a real directory (dpkg rejects non-directory /usr)")
    readme = entries.get("./usr/share/doc/linuxhub-compat-deepin/README")
    require(readme is not None and readme.isfile(), "compat deb README is missing")


def check_image(lock: dict) -> None:
    require(IMAGE.is_file(), f"missing shipping image {IMAGE}")
    require(IMAGE.stat().st_size == lock["size"], "shipping image size != lock")
    require(sha256_file(IMAGE) == lock["sha256"], "shipping image sha256 != lock")

    required = set(lock["required_entries"])
    apt_required = {name for name in required if "/var/lib/apt/lists/" in name}
    require(len(apt_required) == 35, f"lock must list 35 APT index entries, got {len(apt_required)}")

    entries = 0
    found: set[str] = set()
    forbidden: set[str] = set()
    retired = {
        "./usr/local/bin/doro-battery-status",
        "./usr/local/bin/doro-user-label",
        "./usr/local/bin/doro-wallpaper-guard",
        "./usr/local/bin/doro-start-plank",
        "./usr/local/bin/doro-refresh-launchers",
        "./usr/local/bin/doro-x11-control",
        "./usr/local/bin/doro-x11-input",
        "./usr/local/bin/doro-x11-screenshot",
        "./usr/share/applications/doro-home.desktop",
        "./usr/share/applications/doro-terminal.desktop",
        "./usr/share/backgrounds/xfce/doro-ubuntu.png",
    }
    retired_prefixes = (
        "./usr/share/plank",
    )
    identity = b""
    compiled_schemas = b""
    with tarfile.open(IMAGE, "r:gz") as archive:
        for member in archive:
            entries += 1
            if member.name in required:
                found.add(member.name)
                if member.name == "./etc/husk/runtime-identity":
                    extracted = archive.extractfile(member)
                    identity = extracted.read() if extracted else b""
                if member.name == "./usr/share/glib-2.0/schemas/gschemas.compiled":
                    extracted = archive.extractfile(member)
                    compiled_schemas = extracted.read() if extracted else b""
            if member.name in retired or any(member.name == p or member.name.startswith(p + "/") for p in retired_prefixes):
                forbidden.add(member.name)
    require(entries == lock["archive_entries"], f"archive entries {entries} != {lock['archive_entries']}")
    missing = sorted(required - found)
    require(not missing, f"shipping image is missing required entries: {missing[:8]}")
    require(not forbidden, f"shipping image still contains retired desktop entries: {sorted(forbidden)[:8]}")
    require(b"version=0.0.45" in identity, "shipping image baseline runtime is not Husk 0.0.45")
    require(b"loader_sha256=9d8554432e71235a953c309393b375e9e04a52967534e2c7bde626308ce5703b" in identity,
            "shipping image baseline loader hash is stale")
    require(b"libc_sha256=49a8d4150510a263f572eb689b7e642253d9baafe38bb03b04c989e307ee8d45" in identity,
            "shipping image libc hash is stale")
    require(b"org.gnome.software" in compiled_schemas,
            "shipping image compiled schemas do not include org.gnome.software")


def payload_text(path: Path, rel: str) -> str:
    with tarfile.open(path, "r:gz") as archive:
        for member in archive:
            if member.name.removeprefix("payload/") == rel:
                stream = archive.extractfile(member)
                require(stream is not None, f"unreadable delta payload {rel}")
                return stream.read().decode("utf-8", errors="replace")
    raise AssertionError(f"delta payload missing: {rel}")


def check_delta() -> None:
    lines = MANIFEST.read_text().splitlines()
    require(lines and lines[0] == "# linuxhub-container-assets-v1", "bad container manifest header")
    require("revision\t2027-01-03-husk069-ssh-v1" in lines, "bad container delta revision")
    require("delete\topt/kingsoft/wps-office/office6/addons/cef/libm.so.6" in lines,
            "container delta missing WPS bundled libm removal")
    require("delete\tusr/bin/fcitx5" in lines,
            "container delta missing fcitx5 removal")
    require(any(line.startswith("file\tetc/apt/preferences.d/90-linuxhub-bundled-glibc\t") for line in lines),
            "container delta missing bundled-glibc apt pin")
    require(any(line.startswith("file\tetc/apt/preferences.d/90-linuxhub-no-fcitx5\t") for line in lines),
            "container delta missing fcitx5 apt pin")
    file_entries = {}
    for line in lines:
        if line.startswith("file\t"):
            _, path, mode, digest = line.split("\t")
            file_entries[path] = (mode, digest)
    require(len(file_entries) == 203, f"container delta should contain 203 files, got {len(file_entries)}")
    # 家目录归用户所有：增量包不得写/删 home/ 下的任何文件（以前 .bashrc、dconf
    # 每次 APK 更新都被覆盖回默认值）。
    home_targets = [p for p in list(file_entries) + [l.split("\t")[1] for l in lines if l.startswith("delete\t")]
                    if p == "home" or p.startswith("home/")]
    require(not home_targets, f"container delta must not touch user home: {home_targets[:5]}")
    require("etc/skel/.bashrc" in file_entries, "container delta missing etc/skel/.bashrc seed")
    require("usr/share/glib-2.0/schemas/gschemas.compiled" not in file_entries,
            "container delta must not overwrite the compiled schema cache")
    require(file_entries.get("usr/bin/gnome-control-center", ("", ""))[0] == "0755",
            "container delta must keep usr/bin/gnome-control-center executable (0644 hides GNOME Settings)")
    require(file_entries.get("usr/local/bin/doro-fetch", ("", ""))[0] == "0711",
            "container delta must keep usr/local/bin/doro-fetch executable")
    # B9/B8 这一轮的运行时文件必须同时进增量镜像，不能只靠 APK 启动时现场写。
    for path, mode in (
        ("usr/local/bin/linuxhub-appimage", "0755"),
        ("usr/share/applications/linuxhub-appimage.desktop", "0644"),
        ("usr/local/libexec/linuxhub-packagekitd", "0755"),
        ("usr/local/share/dbus-1/system-services/org.freedesktop.PackageKit.service", "0644"),
        ("usr/local/share/linuxhub/linuxhub-system-bus.conf", "0600"),
        ("etc/xdg/mimeapps.list", "0644"),
    ):
        require(file_entries.get(path, ("", ""))[0] == mode,
                f"container delta missing {path} ({mode})")
    for path, mode in (
        ("usr/sbin/dropbear", "0755"),
        ("usr/bin/dropbearkey", "0755"),
        ("usr/bin/dbclient", "0755"),
        ("usr/bin/dropbearconvert", "0755"),
        ("usr/local/bin/linuxhub-sshd", "0755"),
        ("usr/lib/sftp-server", "0755"),
        ("usr/lib/openssh/sftp-server", "0755"),
        ("usr/lib/aarch64-linux-gnu/libtomcrypt.so.1", "0644"),
        ("usr/lib/aarch64-linux-gnu/libtomcrypt.so.1.0.1", "0644"),
        ("usr/lib/aarch64-linux-gnu/libtommath.so.1", "0644"),
        ("usr/lib/aarch64-linux-gnu/libtommath.so.1.2.1", "0644"),
    ):
        require(file_entries.get(path, ("", ""))[0] == mode,
                f"container delta missing SSH file {path} ({mode})")
    apt_entries = [p for p in file_entries if p.startswith("var/lib/apt/lists/mirrors.ustc.edu.cn_ubuntu-ports_dists_")]
    require(len(apt_entries) == 35, f"container delta APT list count {len(apt_entries)} != 35")
    require("etc/apt/sources.list" in file_entries, "container delta missing etc/apt/sources.list")

    # Verify the actual delta tar is identical to the manifest claims.
    seen: set[str] = set()
    with tarfile.open(DELTA, "r:gz") as archive:
        for member in archive:
            rel = member.name.removeprefix("payload/")
            require(rel in file_entries, f"unexpected delta payload {rel}")
            digest = hashlib.sha256()
            stream = archive.extractfile(member)
            require(stream is not None, f"unreadable delta payload {rel}")
            for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(chunk)
            require(digest.hexdigest() == file_entries[rel][1], f"delta hash mismatch for {rel}")
            seen.add(rel)
    require(seen == set(file_entries), "container delta has missing payloads")
    mimeapps = payload_text(DELTA, "etc/xdg/mimeapps.list")
    require("application/vnd.appimage=linuxhub-appimage.desktop" in mimeapps,
            "container delta mimeapps.list missing AppImage handler registration")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--source-only",
        action="store_true",
        help="validate tracked manifests/runtime/delta; skip the ignored 1.5 GiB rootfs binary",
    )
    args = parser.parse_args()

    lock = json.loads(LOCK.read_text())
    require(lock.get("release") == "Myth-Athena", "lock release is not Myth-Athena")
    require(lock.get("version_code") == 213, "lock version_code is not 213")
    require(lock.get("runtime_version") == "0.0.45", "shipping image baseline runtime_version is not 0.0.45")
    require(re.fullmatch(r"[0-9a-f]{64}", lock["sha256"]) is not None, "lock sha256 invalid")
    check_manager(lock)
    check_shipping_docs(lock)
    check_runtime_assets()
    if args.source_only:
        print("NOTE: ignored shipping image bytes are absent from a git checkout; ")
        print("      lock / manager constants are checked here, full image bytes only in the release workspace.")
    else:
        check_image(lock)
    check_delta()
    print("shipping assets: PASS")
    if args.source_only:
        print("  image: tracked lock + manager constants checked; binary bytes skipped")
    else:
        print(f"  image: {lock['size']} bytes, {lock['sha256']}")
        print(f"  archive: {lock['archive_entries']} entries, 35 APT indices")
    print("  APK runtime assets: Husk 0.0.69, 10/10 hashes match")
    delta_count = sum(1 for line in MANIFEST.read_text().splitlines() if line.startswith("file\t"))
    print(f"  container delta: {delta_count}/{delta_count} payloads match manifest")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
