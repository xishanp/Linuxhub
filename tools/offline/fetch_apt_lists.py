#!/usr/bin/env python3
import concurrent.futures, hashlib, lzma, pathlib, re, sys, urllib.request

MIRROR = "https://mirrors.ustc.edu.cn/ubuntu-ports/"
PREFIX = "mirrors.ustc.edu.cn_ubuntu-ports_"
SUITES = ["noble", "noble-updates", "noble-security", "noble-backports"]
COMPONENTS = ["main", "restricted", "universe", "multiverse"]
OUT = pathlib.Path(sys.argv[1]).resolve()
OUT.mkdir(parents=True, exist_ok=True)

def fetch(url, retries=4):
    last = None
    for attempt in range(retries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "LinuxHub-Myth-NewYearsDay-build/1"})
            with urllib.request.urlopen(req, timeout=45) as response:
                return response.read()
        except Exception as exc:
            last = exc
            print(f"retry {attempt + 1}/{retries}: {url}: {exc}", file=sys.stderr)
    raise RuntimeError(f"download failed: {url}: {last}")

meta = {}
def one_inrelease(suite):
    data = fetch(f"{MIRROR}dists/{suite}/InRelease")
    path = OUT / f"{PREFIX}dists_{suite}_InRelease"
    path.write_bytes(data)
    text = data.decode("utf-8", "replace")
    hashes = {}
    for line in text.splitlines():
        parts = line.split()
        if len(parts) == 3 and parts[2].endswith("/binary-arm64/Packages"):
            hashes[parts[2]] = (parts[0], int(parts[1]))
    return suite, hashes

with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
    for suite, hashes in pool.map(one_inrelease, SUITES):
        meta[suite] = hashes

jobs = []
for suite in SUITES:
    for comp in COMPONENTS:
        rel = f"{comp}/binary-arm64/Packages"
        if rel not in meta[suite]:
            raise SystemExit(f"InRelease {suite} has no {rel}")
        jobs.append((suite, comp, rel, meta[suite][rel]))

def one_packages(job):
    suite, comp, rel, (want_sha, want_size) = job
    url = f"{MIRROR}dists/{suite}/{rel}.xz"
    compressed = fetch(url)
    raw = lzma.decompress(compressed)
    got_sha = hashlib.sha256(raw).hexdigest()
    if len(raw) != want_size or got_sha != want_sha:
        raise RuntimeError(f"hash/size mismatch {suite}/{comp}: {len(raw)} {got_sha} != {want_size} {want_sha}")
    out = OUT / f"{PREFIX}dists_{suite}_{comp}_binary-arm64_Packages"
    out.write_bytes(raw)
    return suite, comp, len(raw), got_sha

with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
    for suite, comp, size, sha in pool.map(one_packages, jobs):
        print(f"{suite:16} {comp:10} {size:10d} {sha[:12]}")

print("wrote", len(list(OUT.iterdir())), "files", sum(p.stat().st_size for p in OUT.iterdir()), "bytes")
