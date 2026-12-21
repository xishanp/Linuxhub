#!/usr/bin/env python3
"""Pack a delta of APK-owned container files for overwrite-install updates.

Usage:
  pack_container_assets.py --source /tmp/rootfs-stage/files \
      --output app/src/main/assets/offline \
      --revision 2026-12-18-terminal-gnome-v1

The runtime reads container-assets.manifest, compares every listed file's
SHA-256 with the already-installed rootfs, and writes only changed paths.
`home/<home-name>` maps to `home/@HOME@` so the same pack applies to the
active container user recorded in container.properties.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import os
import stat
import tarfile
from pathlib import Path

MANIFEST_NAME = "container-assets.manifest"
PACK_NAME = "container-assets.tar"
HEADER = "# linuxhub-container-assets-v1"


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--revision", required=True)
    parser.add_argument("--home-name", default="husk")
    parser.add_argument("--delete", action="append", default=[])
    args = parser.parse_args()

    source = args.source.resolve()
    output = args.output.resolve()
    if not source.is_dir():
        raise SystemExit(f"source directory does not exist: {source}")
    output.mkdir(parents=True, exist_ok=True)

    files: list[tuple[str, Path, int, str]] = []
    for path in sorted(p for p in source.rglob("*") if p.is_file()):
        rel = path.relative_to(source).as_posix()
        target = rel
        if rel == f"home/{args.home_name}" or rel.startswith(f"home/{args.home_name}/"):
            target = "home/@HOME@" + rel[len(f"home/{args.home_name}"):]
        if any(ch in target for ch in ("\n", "\r", "\t")):
            raise SystemExit(f"unsupported character in target path: {rel!r}")
        mode = stat.S_IMODE(path.stat().st_mode)
        digest = sha256_bytes(path.read_bytes())
        files.append((target, path, mode, digest))

    manifest_lines = [
        HEADER,
        f"revision\t{args.revision}",
    ]
    for target, path, mode, digest in files:
        manifest_lines.append(f"file\t{target}\t{mode:04o}\t{digest}")
    for target in sorted(set(args.delete)):
        manifest_lines.append(f"delete\t{target}")
    manifest_bytes = ("\n".join(manifest_lines) + "\n").encode("utf-8")
    (output / MANIFEST_NAME).write_bytes(manifest_bytes)

    tar_path = output / PACK_NAME
    # Keep the historical .tar suffix (the runtime sniffs gzip itself) while
    # compressing the payload: the arm64 APT indices are ~150 MB uncompressed.
    with tarfile.open(tar_path, "w:gz", format=tarfile.PAX_FORMAT) as archive:
        for target, path, mode, _ in files:
            data = path.read_bytes()
            info = tarfile.TarInfo(name=f"payload/{target}")
            info.size = len(data)
            info.mode = mode
            info.mtime = 0
            info.uid = 0
            info.gid = 0
            info.uname = "root"
            info.gname = "root"
            archive.addfile(info, io.BytesIO(data))

    print(f"wrote {output / MANIFEST_NAME} ({len(files)} files)")
    print(f"wrote {tar_path} ({tar_path.stat().st_size} bytes)")
    print(f"manifest sha256 {sha256_bytes(manifest_bytes)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
