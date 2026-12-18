# CodeBuddy Code CLI · provenance

| Field | Value |
| --- | --- |
| Package | `@tencent-ai/codebuddy-code` (official native binary) |
| Version | `2.191.3` (checked 2026-12-18) |
| Artifact | `codebuddy-code-linux-arm64-2.191.3.tgz` |
| Official artifact name | `codebuddy-code_Linux_arm64.tar.gz` |
| Source | https://acc-1258344699.cos.accelerate.myqcloud.com/@tencent-ai/codebuddy-code/releases/download/2.191.3/codebuddy-code_Linux_arm64.tar.gz |
| Checksums | https://acc-1258344699.cos.accelerate.myqcloud.com/@tencent-ai/codebuddy-code/releases/download/2.191.3/checksums.txt |
| SHA-256 (tarball) | `c600d00084bce240a2b65f65a0e52c158d3b83b91b57aa17c5f26801d731cbb3` |
| Size (tarball) | 77,088,035 bytes |
| Size (`codebuddy`) | 185,977,848 bytes |
| Binary | `ELF 64-bit LSB executable, ARM aarch64, dynamically linked`, interpreter `/lib/ld-linux-aarch64.so.1` |
| GLIBC required | `GLIBC_2.17`–`GLIBC_2.28` (Ubuntu 24.04 ships 2.39) |
| Dynamic libraries | `libc.so.6`, `ld-linux-aarch64.so.1`, `libpthread.so.0`, `libdl.so.2`, `libm.so.6` |

## Why it is vendored / 为什么内置

The official native binary is a single self-contained executable and does not need
Node.js, npm, or any package manager. It is installed during container initialization to
`/opt/codebuddy-code/codebuddy` and exposed as `/usr/local/bin/codebuddy`.
The archive in `assets` is the exact official `.tar.gz`; only the local filename uses
`.tgz` so Android's asset packager does not auto-decompress `.gz` resources.

## Limits / 限制

The native binary is currently marked Beta by the official installation documentation.
Running `codebuddy` still needs network access to the CodeBuddy service and user login;
bundling the executable does not bypass authentication or service access.
