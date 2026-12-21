# CodeBuddy Code CLI · provenance

| Field | Value |
| --- | --- |
| Package | `@tencent-ai/codebuddy-code` (official npm distribution) |
| Version | `2.191.3` (checked 2026-12-18) |
| Artifact | `codebuddy-npm-2.191.3.tgz` |
| Registry source | https://registry.npmjs.org/@tencent-ai/codebuddy-code/-/codebuddy-code-2.191.3.tgz |
| Integrity (SHA-512) | `sha512-/fqF9a50fx2OfAUa0g99TKjvnXpd67QQa3LbPsZw6BFgAOZyWVxSRab9kpmYcnpGUknVabx8uiXj+9h6i7KqPQ==` |
| SHA-1 | `c238529a8ab3d4502017dfd0e61a13a7cd79ff45` |
| SHA-256 (tarball) | `23cb5ba57eb1a99255760ac6d0d94cb5edba422fd123b02bc4e1f24252dd6bb1` |
| Size (tarball) | 85,379,708 bytes |
| Runtime entry | `package/bin/codebuddy` (`#!/usr/bin/env node`, requires Node.js >= 18.20.8) |
| Main module | `package/lib/node/index.js` |

## Why it is vendored / 为什么内置

The official Linux arm64 native CodeBuddy 2.191.3 binary embeds Bun 1.4.4.
On the Android 4.19 / Husk runtime it enters a `gettid` loop and exhausts the
main-thread stack (`SIGSEGV`, exit 139), even with every JSC/JIT environment
override we tested. The official npm package uses the container's existing
Node.js 22 runtime and starts cleanly to the authentication prompt. It is
installed during container initialization to `/opt/codebuddy-code` and exposed
as `/usr/local/bin/codebuddy`; overwrite-install asset updates replace the
entire directory when the packaged SHA-256 changes.

## Limits / 限制

Running `codebuddy` still needs network access to the CodeBuddy service and
user login; bundling the package does not bypass authentication or service
access. The launcher exports `DISABLE_AUTOUPDATER=1` so an automatic npm
global update cannot rewrite the app-owned container tree.
