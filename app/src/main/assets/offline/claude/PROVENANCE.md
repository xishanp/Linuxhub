# Claude Code CLI · provenance

| Field | Value |
| --- | --- |
| Package | `@anthropic-ai/claude-code-linux-arm64` |
| Version | `2.1.332` |
| npm dist-tag | `stable` (checked 2026-12-03; `latest` was `2.1.335`) |
| Artifact | `claude-code-linux-arm64-2.1.332.tgz` |
| Source | https://registry.npmjs.org/@anthropic-ai/claude-code-linux-arm64/-/claude-code-linux-arm64-2.1.332.tgz |
| SHA-256 (tarball) | `171a15f1192f411094f606a6602d11617e20d69984733ded2a79e85d9f5cc236` |
| Size (tarball) | 183,973,219 bytes |
| Size (`package/claude`) | 385,475,840 bytes |
| Binary | `ELF 64-bit LSB executable, ARM aarch64, dynamically linked`, interpreter `/lib/ld-linux-aarch64.so.1` |
| GLIBC required | `GLIBC_2.17`, `GLIBC_2.26` (Ubuntu 24.04 ships 2.39) |

## Why it is vendored / 为什么内置

`claude` is not a JavaScript package any more: `@anthropic-ai/claude-code` is a 0.2 MB
shim, and the real program is this native aarch64 ELF. Installing it through
`npm -g` inside the container means going through `apt` → `node-babel7` →
`update-alternatives` first; any broken link there aborts the install
(observed on device on 2026-12-02).

Vendoring the platform binary skips the whole chain: the app unpacks it to
`/opt/claude-code/claude` during initialization and links `/usr/local/bin/claude`,
with no `node`, no `npm`, and no network access required. No root login is needed —
the binary is world-readable/executable, so the ordinary desktop user runs it directly.

## Limits / 限制

Bundling only fixes "cannot install". Running `claude` still needs network access to
the Anthropic API (or a custom `base_url`) and credentials; nothing here bypasses that.
