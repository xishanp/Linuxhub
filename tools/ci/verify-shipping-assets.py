#!/usr/bin/env python3
"""Release gate: shipping image baseline, APT indices, delta and APK runtime assets."""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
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
        "镜像基线 0.0.45，APK 运行时覆盖为 0.0.58" in OFFLINE_DOC.read_text(),
        "OFFLINE_ASSETS missing rootfs baseline / APK overlay statement",
    )
    require(
        "rootfs baseline 0.0.45; APK runtime overlay upgrades it to 0.0.58" in PROFILE_DOC.read_text(),
        "PROJECT_PROFILE missing rootfs baseline / APK overlay statement",
    )


def check_runtime_assets() -> None:
    gradle = GRADLE.read_text()
    require(re.search(r"versionCode\s*=\s*209\b", gradle) is not None,
            "app versionCode is not 209")
    require('versionName = "Myth-NewYearsDay"' in gradle,
            "app versionName is not Myth-NewYearsDay")
    about = ABOUT.read_text()
    require('HuskCoreVersion = "0.0.58"' in about,
            "AboutPage HuskCoreVersion is not 0.0.58")
    text = RUNTIME.read_text()
    require('const val VERSION = "0.0.58"' in text, "HuskRuntime.VERSION != 0.0.58")
    require('husk-runtime-0.0.58-20261231-r228' in text or 'const val ASSET_REVISION = "husk-runtime-$VERSION-20261231-r228"' in text,
            "HuskRuntime asset revision is not 0.0.58")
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


def check_image(lock: dict) -> None:
    require(IMAGE.is_file(), f"missing shipping image {IMAGE}")
    require(IMAGE.stat().st_size == lock["size"], "shipping image size != lock")
    require(sha256_file(IMAGE) == lock["sha256"], "shipping image sha256 != lock")

    required = set(lock["required_entries"])
    apt_required = {name for name in required if "/var/lib/apt/lists/" in name}
    require(len(apt_required) == 20, f"lock must list 20 APT index entries, got {len(apt_required)}")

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
    with tarfile.open(IMAGE, "r:gz") as archive:
        for member in archive:
            entries += 1
            if member.name in required:
                found.add(member.name)
                if member.name == "./etc/husk/runtime-identity":
                    extracted = archive.extractfile(member)
                    identity = extracted.read() if extracted else b""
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


def check_delta() -> None:
    lines = MANIFEST.read_text().splitlines()
    require(lines and lines[0] == "# linuxhub-container-assets-v1", "bad container manifest header")
    require("revision\t2026-12-30-group-fix-v1" in lines, "bad container delta revision")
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
    require(len(file_entries) == 175, f"container delta should contain 175 files, got {len(file_entries)}")
    apt_entries = [p for p in file_entries if p.startswith("var/lib/apt/lists/mirrors.ustc.edu.cn_ubuntu-ports_dists_")]
    require(len(apt_entries) == 20, f"container delta APT list count {len(apt_entries)} != 20")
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


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--source-only",
        action="store_true",
        help="validate tracked manifests/runtime/delta; skip the ignored 1.5 GiB rootfs binary",
    )
    args = parser.parse_args()

    lock = json.loads(LOCK.read_text())
    require(lock.get("release") == "Myth-NewYearsDay", "lock release is not Myth-NewYearsDay")
    require(lock.get("version_code") == 209, "lock version_code is not 209")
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
        print(f"  archive: {lock['archive_entries']} entries, 20 APT indices")
    print("  APK runtime assets: Husk 0.0.58, 10/10 hashes match")
    delta_count = sum(1 for line in MANIFEST.read_text().splitlines() if line.startswith("file\t"))
    print(f"  container delta: {delta_count}/{delta_count} payloads match manifest")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
