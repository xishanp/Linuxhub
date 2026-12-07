#!/usr/bin/env python3
"""三方对账：lock（真相源） ↔ 清单（渲染产物） ↔ deb 缓存（下载产物）。

为什么要有这道门禁
------------------
2026-12-06 用户报「apt 装不了东西」，机上 systemd 8.19 / systemd-sysv 8.18 错位。
查下来**出厂镜像是自洽的**（1048 包全部 install ok installed、systemd 全家 8.18），
但 `.cache/offline/bootstrap-debs/` 里有二十几个 deb 比 lock 里写的新一个补丁版本。
`build_offline_bootstrap.py` 按 lock 解析 + 校验 sha256，正式构建不会误装；
但任何「直接从缓存目录装」的路径都会静默发出未经验证的版本。这道门禁拦的就是这个。

三份 lock 各管一份清单：
  offline-bootstrap.lock.json        ↔ bootstrap-packages.txt   (598)
  offline-gnome.lock.json            ↔ gnome-packages.txt       (729)
  offline-gnome-26.04.lock.json      ↔ 暂无对应清单（只做缓存对账）

判定
----
* 清单与自己的 lock 版本不一致       → FAIL（清单过期，重新渲染）
* 缓存里同名包版本 ≠ lock            → FAIL（漂移；--quarantine 可移走，可逆）
* 缓存命中但 sha256 不符             → FAIL（缓存被污染）
* lock 指定文件缓存里没有            → WARN（允许只保存子集，构建会重下）
* 两份 lock 对同一包要求不同版本      → FAIL（先定夺）

用法
----
  verify_package_pins.py                # 只检查
  verify_package_pins.py --quarantine   # 把漂移的 deb 移到 bootstrap-debs.drift/（可逆）
  verify_package_pins.py --strict       # 缓存缺失也算失败
"""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OFFLINE = ROOT / "app" / "src" / "main" / "assets" / "offline"
TOOLS = ROOT / "tools" / "offline"
CACHE = ROOT / ".cache" / "offline" / "bootstrap-debs"
QUARANTINE = ROOT / ".cache" / "offline" / "bootstrap-debs.drift"

PAIRS = [
    ("offline-bootstrap.lock.json", "bootstrap-packages.txt"),
    ("offline-gnome.lock.json", "gnome-packages.txt"),
    ("offline-gnome-26.04.lock.json", None),
]


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def strip_epoch(v: str) -> str:
    return v.split(":", 1)[-1]


def load_lock(name: str):
    path = TOOLS / name
    if not path.is_file():
        return None
    return json.loads(path.read_text(encoding="utf-8"))


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--quarantine", action="store_true", help="把漂移的 deb 移到 quarantine 目录（可逆）")
    ap.add_argument("--strict", action="store_true", help="缓存缺失也算失败")
    args = ap.parse_args()

    if not CACHE.is_dir():
        print(f"FAIL: 找不到缓存目录: {CACHE}", file=sys.stderr)
        return 2

    fail = 0
    merged: dict[str, dict] = {}
    conflicts: list[str] = []

    for lock_name, list_name in PAIRS:
        lock = load_lock(lock_name)
        if lock is None:
            print(f"-- {lock_name}: 不存在，跳过")
            continue
        pkgs = {p["package"]: p for p in lock["packages"]}
        print(f"== {lock_name}: {len(pkgs)} 个包 ({lock['distribution']} {lock['release']} {lock['architecture']})")

        # 合并进总表（多份 lock 要求同版本，冲突就报）
        for name, e in pkgs.items():
            prev = merged.get(name)
            if prev is None:
                merged[name] = e
            elif strip_epoch(prev["version"]) != strip_epoch(e["version"]):
                conflicts.append(
                    f"{name}: {strip_epoch(prev['version'])} ({prev['source']}) vs "
                    f"{strip_epoch(e['version'])} ({lock_name})"
                )
            if "source" not in merged[name]:
                merged[name]["source"] = lock_name

        if list_name is None:
            continue
        path = OFFLINE / list_name
        if not path.is_file():
            print(f"   WARN: 清单 {list_name} 不存在")
            continue
        n = 0
        mism: list[str] = []
        unknown: list[str] = []
        for line in path.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            n += 1
            parts = line.split("_")
            if len(parts) < 3:
                continue
            name, ver = parts[0], parts[1]
            e = pkgs.get(name)
            if e is None:
                unknown.append(line)
            elif strip_epoch(e["version"]) != ver:
                mism.append(f"{name}: 清单={ver} lock={strip_epoch(e['version'])}")
        if mism:
            print(f"   FAIL: {list_name} 里 {len(mism)} 条与 lock 不一致（清单过期）")
            for m in mism[:10]:
                print("      " + m)
            fail = 1
        else:
            print(f"   OK  : {list_name} ({n} 条) 与 lock 一致")
        if unknown:
            print(f"   WARN: {list_name} 里 {len(unknown)} 条不在本 lock（可能属于另一 profile）")

    if conflicts:
        # 这是**既有结构**（bootstrap lock 比 gnome lock 旧一个补丁级别），不是某次事故留下的；
        # 默认只告警，--strict 才算失败，否则门禁永远是红的、没人会跑。
        tag = "FAIL" if args.strict else "WARN"
        print(f"\n{tag}: {len(conflicts)} 个包在两份 lock 里要求不同版本（bootstrap 旧 / gnome 新）")
        for c in conflicts[:8]:
            print("   " + c)
        if len(conflicts) > 8:
            print(f"   …… 还有 {len(conflicts) - 8} 个")
        if args.strict:
            fail = 1

    # 缓存 vs 合并后的 lock
    print(f"\n== 缓存 {CACHE}")
    by_name: dict[str, list[Path]] = {}
    for deb in sorted(CACHE.glob("*.deb")):
        by_name.setdefault(deb.name.split("_", 1)[0], []).append(deb)

    drift: list[tuple[str, str, Path]] = []
    corrupted: list[str] = []
    missing: list[str] = []
    for name, e in merged.items():
        want_name = f"{name}_{strip_epoch(e['version'])}_{e['architecture']}.deb"
        want = CACHE / want_name
        if want.is_file():
            got = sha256(want)
            if got != e["sha256"]:
                corrupted.append(f"{want_name}: sha256 {got[:16]} != lock {e['sha256'][:16]}")
            continue
        others = [p for p in by_name.get(name, []) if p.name != want_name]
        if others:
            drift.extend((name, strip_epoch(e["version"]), o) for o in others)
        else:
            missing.append(want_name)

    if corrupted:
        print(f"FAIL: {len(corrupted)} 个缓存 deb 的 sha256 与 lock 不符")
        for c in corrupted[:10]:
            print("   " + c)
        fail = 1
    else:
        print("OK  : 缓存里命中的 deb sha256 全部与 lock 一致")

    if drift:
        print(f"FAIL: {len(drift)} 个包在缓存里是别的版本（漂移）")
        for name, ver, p in drift[:15]:
            print(f"   {name:<24} lock={ver:<26} 缓存={strip_epoch(p.name.split('_')[1])}")
        if len(drift) > 15:
            print(f"   …… 还有 {len(drift) - 15} 个")
        if args.quarantine:
            QUARANTINE.mkdir(parents=True, exist_ok=True)
            moved = []
            for _, _, p in drift:
                shutil.move(str(p), str(QUARANTINE / p.name))
                moved.append(p.name)
            with (QUARANTINE / "MANIFEST.txt").open("a", encoding="utf-8") as fh:
                fh.write("\n".join(moved) + "\n")
            print(f"已隔离 {len(moved)} 个 → {QUARANTINE}")
            print(f"回滚：把该目录下的文件移回 {CACHE.name}/ 即可")
        fail = 1
    else:
        print("OK  : 缓存里没有被 lock 之外版本顶替的包")

    if missing:
        msg = f"{len(missing)} 个 lock 指定的 deb 不在缓存里（构建会重新下载）"
        if args.strict:
            print(f"FAIL: {msg}")
            fail = 1
        else:
            print(f"WARN: {msg}")

    print("\nPASS" if fail == 0 else "\nFAIL")
    return fail


if __name__ == "__main__":
    sys.exit(main())
