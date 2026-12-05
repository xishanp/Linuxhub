# Babel 7 offline package closure

- Ubuntu 24.04 `node-babel7`: `7.20.15+ds1+~cs214.269.168-6build1`
- Source: Ubuntu noble package index, fetched 2026-12-05
- Archive SHA-256: `21d0aacb4567716bbfe839e49cf97221e75466f9dab6e847ab50f70c91600ae1`
- `packages.txt` records the 115 package names in the archive.

The archive intentionally contains only packages missing from the shipped
rootfs. Base packages including `libc6`, `libnode109`, `nodejs`, and
`libstdc++6` are not replaced; this avoids clobbering the patched guest libc.
