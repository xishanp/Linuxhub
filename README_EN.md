<h1 align="center">LinuxHub</h1>

<p align="center">
  <strong>Near-native performance overhead without root — turn an ARM64 Android phone into an Ubuntu desktop.</strong>
</p>

<p align="center">
  Real glibc userland · official GNOME 46 · native on-device rendering, not streaming · Adreno / Mali GPU<br>
  Vendor-neutral native Android app windows · audio and clipboard work normally<br>
  Broadest Dimensity Mali GPU support in the ecosystem: built-in universal PanVK covers Mali arch v6–v14; Mali-G77, G610, G615, G720 and G925 (v9–v13) are confirmed entering the GNOME desktop on real devices.
</p>

<p align="center">
  Ubuntu 24.04.4 · GNOME 46 · Husk 0.0.41 · HuskWD · Adreno / Mali · native Android app windows · USB / LAN remote desktop
</p>

<p align="center">
  <a href="README.md">简体中文</a> ·
  <b>English</b> ·
  <a href="ARCHITECTURE.md">Architecture</a> ·
  <a href="CHANGELOG.md">Changelog</a> ·
  <a href="CONTRIBUTING.md">Contributing</a> ·
  <a href="SECURITY.md">Security</a>
</p>

<p align="center">
  <a href="https://github.com/xishanp/Linuxhub/releases/tag/myth-hades"><img alt="Release: Myth-Hades" src="https://img.shields.io/badge/release-Myth--Hades-7C3AED?style=flat-square"></a>
  <img alt="versionCode 203" src="https://img.shields.io/badge/versionCode-203-2563EB?style=flat-square">
  <img alt="package com.linuxhub.myth" src="https://img.shields.io/badge/package-com.linuxhub.myth-0F766E?style=flat-square">
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img alt="ARM64" src="https://img.shields.io/badge/Architecture-ARM64-334155?style=flat-square">
</p>

<p align="center">
  <img alt="Ubuntu 24.04.4" src="https://img.shields.io/badge/Ubuntu-24.04.4-E95420?style=flat-square&logo=ubuntu&logoColor=white">
  <img alt="GNOME 46" src="https://img.shields.io/badge/Desktop-GNOME%2046-4A86CF?style=flat-square&logo=gnome&logoColor=white">
  <img alt="Husk 0.0.41" src="https://img.shields.io/badge/Runtime-Husk%200.0.41%20%2B%20HuskWD-6B7280?style=flat-square">
  <img alt="Adreno / Mali GPU" src="https://img.shields.io/badge/GPU-Adreno%20%2F%20Mali-7C3AED?style=flat-square">
  <img alt="USB / LAN remote desktop" src="https://img.shields.io/badge/Remote-USB%20%2F%20LAN-0F766E?style=flat-square">
  <img alt="GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-2563EB?style=flat-square">
</p>

<p align="center">
  <sub>No root · No bootloader unlock · No VM · No second kernel · No ptrace tracing</sub>
</p>

<p align="center">
  <img src="assets/screenshots/screenshot.jpg" alt="LinuxHub 2.0 running an Ubuntu 24.04 GNOME 46 desktop on an Android phone" width="100%">
</p>

<p align="center">
  <img src="assets/screenshots/screenshot-2.jpg" alt="VS Code and Codex desktop apps running side by side on the same phone, with native app icons in the Dock" width="100%">
</p>

## Two product lines

One runtime (Husk 0.0.41 + HuskWD 0.1.9), two desktop product lines released in parallel. **GNOME is the mainline**; new work lands there first and the KDE build follows one version behind.

| Product line | Desktop | Version | Status |
| --- | --- | --- | --- |
| LinuxHub 2.0 · Myth-Hades | Ubuntu 24.04.4 + GNOME 46 | versionCode `203` | **current release in this repository** |
| LinuxHub 2.0 · KDE | Ubuntu 26.04 + KDE Plasma (KWin 6.6 Anland backend consuming HuskWD dmabufs directly, no DRM) | version name and versionCode TBD | grayscale test |

Both lines share the same HuskWD protocol, the same relay daemon and the same host-side presentation/input interfaces; only the **guest-side compositor backend** differs (`mutter 46.2 + Anland backend` here, `KWin 6.6 + Anland output backend` there). A device therefore runs one desktop, never both: installing GNOME means not installing KDE.

---

## LinuxHub 2.0 · Myth-Hades

> **The Ubuntu userland runs directly on the Android kernel under ordinary app permissions: no root, no virtual machine, no second kernel. Desktop, apps, terminal and files all run on the phone; USB / LAN remote desktop is an optional entry point.**

> [!IMPORTANT]
> **The Android non-root app-sandbox ceiling (one root cause):** the host exposes only restricted Android APIs to ordinary apps; it does not expose `MediaCodec / Codec2 / V4L2` hardware-decoding nodes to the Linux userland, does not guarantee user namespaces, and enforces seccomp / SELinux constraints. **4K hardware decoding, browser DRM/GPU acceleration, Chromium's built-in sandbox and static glibc** are therefore different symptoms of the same platform permission gap, not separate LinuxHub bugs. Every Linux-container approach at the same privilege level hits the same wall. The current no-root, no-vendor-privilege path has reached its practical ceiling; going further requires root, vendor privileges or an Android-side dedicated hardware bridge.

"Near-native" is a measurable claim, not an adjective: path-related syscalls go from "re-translate every time" to "mostly cache hits", and on the same rootfs `stat` costs a fraction of PRoot's. But the multiplier is device-scoped — an Android 16 syscall floor is roughly four times higher than an Android 13 one, which eats most of the cache gain. Numbers in [Performance](#performance); the methodology is stated in that section.

> Browsing this repo with an agent: read [`AGENTS.md`](AGENTS.md) first — positioning, red lines, repo map and reading order live there.

| Release | Value |
| --- | --- |
| Desktop family | `Myth` |
| Version name | `Myth-Hades` |
| Display name | `LinuxHub` |
| applicationId | `com.linuxhub.myth` |
| versionCode | `203` |
| Android | 9 / API 28 and above |
| Architecture | ARM64 |
| Desktop | Official GNOME Shell 46 / Mutter 46 / Wayland |
| Runtime | Husk 0.0.41 (loader `91711f0b…`) + Ubuntu 24.04.4 ARM64 + HuskWD 0.1.9 |
| GPU | Qualcomm Adreno Zink / Turnip, MediaTek Mali Zink / PanVK (per-family status: [GPU compatibility matrix](docs/gpu-compat-matrix.md)) |
| Distribution | [GitHub Releases](https://github.com/xishanp/Linuxhub/releases/tag/myth-hades) |

---

## Runtime mechanisms (Husk 0.0.41)

This release actually changed the **path layer and the process-launch layer**. Nothing about it is visible in the UI, but every app launch inside the desktop and every `stat` goes through it.

### 1. Three-layer path cache

Every `stat` / `open` in the guest has to translate a guest path into a real host path. This runtime caches the three most expensive repeated computations on that chain:

| Layer | Cached | Saving |
| --- | --- | --- |
| cwd cache | host path of the current working directory | `getcwd` + full re-translation on every relative path |
| fd → host path | real path behind an open fd | repeated `readlinkat` for `dirfd`-relative paths |
| stat parent-dir fd | directory fd of the parent | re-`openat(..., O_DIRECTORY)` per component |

`NR_PERF_CACHE` is a bitmask: `1` = cwd, `2` = fd→path, `4` = parent dir, `7` = all, `0` = off. `NR_NOCACHE=1` overrides everything and forces it off.

Correctness side of the same coin — the boundaries of "cache may" and "cache may not":

- fd numbers get reused, so `close` / `dup2` / `dup3` / `fcntl(F_DUPFD)` / `close_range` all drop the matching entry; the fd table went from 8 to 64 slots.
- Structural changes — `rename` / `unlink` / `mkdir` / `mount` / `chdir` — invalidate the whole table.
- Mount-table throttling 128 → 32, and it only answers for mounts **this process** can see. A mount performed by another process is not observed immediately. That is a trade-off, not a bug, and it is documented as such.
- The parent-dir fast path no longer swallows `AT_SYMLINK_NOFOLLOW` (previously `lstat` could hit the `stat` fast path, which is simply wrong).
- First boot uses a conservative "cache off → warm up → all on" sequence: this cache was once the other face of a first-frame SIGSEGV, **confirmed resolved on 2026-12-06** (repeated cold starts with no 139, `stat` verified to take the cached path), but the fallback stays.

### 2. `execve` policy injection

Per-app wrapper scripts used to add the required flags, which meant a bypassed wrapper lost them. This runtime moves this into the exec layer: one rule for every child, and it survives `env -i` (the loader re-injects its own runtime parameters into the child).

| Target | Injected | Why |
| --- | --- | --- |
| Chromium / Electron | `--no-sandbox` (idempotent, once) | this kernel has no user namespace — `unshare --user` returns `EINVAL`; without the flag you get `No usable sandbox!` + SIGTRAP |
| Static ELF (no `PT_INTERP`) | `HOME` / `CODEX_HOME` / `XDG_*` / `TMPDIR` / `PWD` rewritten to real rootfs paths | a static program never loads our loader, so paths are not translated; handing it guest paths only produces `ENOENT` / `EROFS` |
| Static ELF | `SSL_CERT_FILE` / `SSL_CERT_DIR` / `CODEX_CA_CERTIFICATE` / `REQUESTS_CA_BUNDLE` / `CURL_CA_BUNDLE` → `$NR_ROOTFS/etc/ssl/certs` | a statically linked TLS stack finds no trust anchors on Android (`/etc/ssl/certs` does not exist) and **every** HTTPS request fails. Injected only when the bundle file actually exists |

Chromium-like targets are recognised by three independent traits (any one is enough): a sibling `chrome-sandbox`, an executable name in the known list, or a sibling `chrome_100_percent.pak` / `resources/app.asar` next to an ELF. The third exists for packaged Electron apps (ChatGPT desktop, VSCode, Claude Desktop).

### 3. Lexical `..` folding on `/sdcard`

`..` under shared storage used to be rejected outright (to stop escapes from the host root), at the cost of breaking every `mkdir -p`, `realpath` and `cd ..` on `/sdcard`. Now it is folded lexically **inside the tree** and allowed, while folding out of the tree (`/sdcard/../../system`) is still rejected.

### 4. `env -i` no longer dies to seccomp

Any program that cleared its environment and forked a child used to kill that child with `Bad system call` (rc=159): the loader's own parameters (`NR_ROOTFS` / `NR_LD` / `NR_LIBRARY_PATH`) disappeared with the environment, so the child bypassed the loader and hit the kernel raw. The loader now restores them itself.

### 5. What is explicitly out of reach

- **No user namespace** → Chromium-based apps must use `--no-sandbox`. Not "temporarily disabled": the kernel here does not support it.
- **glibc static programs cannot run on Android.** This device's seccomp blocks `rseq`(293) / `set_robust_list`(99) / `get_robust_list`(100) / `open_by_handle_at`(265) / `kcmp`(272) / `clone3`(435) / `futex_waitv`(449) / `io_uring_setup`(425), and glibc calls the first two at startup → `rc=159`. Dynamic programs survive because the libc patch bypasses those two calls inside the library; static ones have no such layer, and seccomp lives in the kernel where the loader cannot reach. **Static binaries must be musl / Rust.**
- **Not a security sandbox.** The path layer guarantees a self-consistent world for the program, not that untrusted code cannot reach the host. Use real virtualisation for that.
- Mounts performed by another process are not observed immediately (see above).

---

## Performance

**Device: RMX3357 (Dimensity / Mali-G77).** Same phone, same rootfs, same app sandbox, Husk and PRoot run round-robin for 5 rounds, median reported (**the 2026-11-24 baseline**):

| Workload | Husk | PRoot | Husk vs PRoot |
|---|---:|---:|---:|
| `stat` × 20,000 | 650 ms | 3,734 ms | **5.7×** |
| `open` + `close` × 20,000 | 1,252 ms | 8,481 ms | **6.8×** |
| `make -j4`, 200 link targets | 5,194 ms | 24,182 ms | **4.7×** |
| Sequential 256 MB write | 1,294 ms | 1,321 ms | **1.0×** |

The more path- and syscall-heavy the workload, the wider the gap; large sequential I/O is a wash.

Loader-vs-loader micro-benchmarks are a different method and are **never mixed with PRoot numbers**:

| Test | Old loader (0.0.39) | New loader | Gain | Note |
|---|---:|---:|---:|---|
| Absolute-path `stat` | 19.13 µs | 3.77 µs | 5.1× | 2026-12-03, **not reproduced on the same device** |
| Absolute-path `stat` | 23.63 µs | 13.39 µs | **1.76×** | 2026-12-06, RMX3357 re-run (cache 0 → 7) |
| Absolute-path `stat` | 22.73 µs | 15.67 µs | **1.45×** | PLE110 (SM8735 / Android 16) re-run |
| Bare `getpid()` (control) | 0.26 µs | 0.26 µs | none | the gain is in the path layer, not the whole machine |

**Scope:** `5.1×` is a historical number from one specific build and could not be reproduced on the same RMX3357 on 2026-12-06; what reproduces today is **1.76×**. Syscall floors differ by more than 2× across SoCs (Android 16 here ≈ 15.7 µs, four times RMX3357), which eats most of the cache gain. **So the claim is "N× faster on device X", never "5× faster".**

---

## Ubuntu GNOME desktop

- Ubuntu 24.04.4 ARM64.
- Official GNOME Shell 46, Mutter 46, Wayland compositor.
- Runs locally through the Husk native userland: no PRoot, no virtual machine.
- Full Chinese environment, Yaru theme, Ubuntu Dock, desktop icons, window management.
- Nautilus, GNOME Settings, terminal, text editor, screenshot tool.
- Multiple windows, workspaces, app grid, desktop icons, drag and drop, two-way clipboard, back gesture.
- Terminal tabs; tapping anywhere in the terminal raises the keyboard; the tab bar follows the current window.
- File transfer with side-by-side Android / Linux panes, long-press multi-select, copy, move, up, back, forward, new folder, refresh.
- The system layer ships a ~1.5 GB whole-image archive inside the APK (Ubuntu 24.04 + GNOME 46 + desktop apps + both GPU driver stacks). Electron-family apps (VSCode / Claude Desktop / ChatGPT desktop / Chromium) are **not** in the image; they are delivered incrementally as `.lhapp` packages and the desktop boots with or without them.

## Husk and the bridge layers

LinuxHub is not "a terminal plus a fake desktop". The capabilities missing between Android and a glibc Ubuntu are filled in by Husk, HuskWD and the session bridge, layer by layer.

### 1. Husk native userland

- No `ptrace` syscall interception as in PRoot.
- No second kernel: Android is the only kernel on the device.
- No root, no unlocked bootloader, no Magisk, no writes to system partitions.
- The Husk loader establishes the guest root view and loads Ubuntu's glibc dynamic linker.
- It reads the guest's own `/etc/ld.so.cache` so the host's library cache is never used by mistake.
- `/proc/version`, `/proc/sys/kernel/osrelease` and friends are synthesised, and `stat()` / `statx()` agree with what a read returns.
- Guest user, group and process identity views are provided; `su` only lets the desktop user become guest root, never system root.
- Children re-enter the same loader via `execve`; argument injection, path translation and caching all live there (see [Runtime mechanisms](#runtime-mechanisms-husk-0041)).

### 2. Wayland / HuskWD presentation

- GNOME Shell, Mutter and Linux apps speak Wayland.
- HuskWD handles the protocol, window lifecycle, buffer import, input, clipboard and presentation.
- Frames go straight to Android's SurfaceFlinger — no X11 forwarding, no remote encoding.
- Xwayland exists only for apps that still need X11; it is not the main path.
- Window move, resize, stacking, workspace switching and the back gesture are supported.
- First-frame visibility, surface resizing and the "empty frame after a window disappears" problem are handled centrally in the presentation chain.

### 3. GNOME session and D-Bus

- A dedicated LinuxHub GNOME session mode.
- Private session D-Bus plus system D-Bus.
- Release and legacy test packages use different session buses so identically named abstract sockets never collide.
- Boot order, session mode and first-frame detection are aligned with GNOME 46.
- DING desktop-icon clipboard and drag-and-drop compatibility is fixed.
- Stop, restart and failure-log capture are supported.

### 4. App launching and desktop entries

- The renderer is no longer chosen per app: the session writes the GPU environment into the whole process tree (`etc/husk/gpu-env` → `DORO_GPU_RUNTIME=1`) and desktop apps inherit it.
- `doro-gpu-run` survives as an entry-point name but is a pass-through: `exec "$@"` when `DORO_GPU_RUNTIME=1`.
- Drivers are matched per SoC (Qualcomm → Zink / Turnip, MediaTek → Zink / PanVK), with explicit fallback rather than pretending to be hardware accelerated.
- `--no-sandbox` for Chromium / Electron is injected at the exec layer, not by wrapper scripts — so launching from the Dock, the file manager, a terminal or another app behaves identically.
- Desktop entries and icons are refreshed by the app at every session start (`patchApplicationLaunchers`).
- Double-clicking a `.deb` is handled by the LinuxHub installer, which refreshes launchers immediately afterwards.

### 5. Input and display bridge

- Touch, touchpad, mouse, wheel, hardware keyboard and soft keyboard all enter the session.
- Single-finger movement drives the pointer; tap, long-press and drag map to mouse buttons.
- Pointer capture, stylus-as-mouse and emulated touch are supported. Direct-touch remains in code but is no longer exposed in the UI.
- Native resolution, scaling, exact resolution and custom resolution are supported.
- Nearest-neighbour and bilinear filtering; display compression when the keyboard is up.
- Clipboard syncs both ways between Android and the Wayland desktop.
- Residual processes are cleaned up after the session stops — "the process is still there" is never treated as "the desktop works".

### 6. Hardware bridges

- Camera: Camera2 NDK → V4L2 / camera session endpoint.
- Microphone: AAudio capture → PulseAudio / PipeWire.
- Audio out: AAudio output → PulseAudio / PipeWire.
- Sensors: Android SensorManager → IIO views.
- Location: Android LocationManager → gpsd / location endpoint.
- Video: MediaCodec decode / encode endpoints for desktop apps and the remote service.
- Battery and storage: Android system services → desktop status and file views.
- Every bridge runs under the LinuxHub app UID and only uses permissions the user has granted; none of it is a privilege-escalation channel.

### 7. Native Android app windows (vendor-neutral)

- Open **Lab → Native APK apps**, authorise Shizuku, then use the dedicated selector to search and tick individual apps; nothing is added by default and the drawer can be cleared at any time.
- Each selected app runs in its own GNOME window: Shizuku creates a virtual display, MediaCodec streams H.264, and GNOME / Mutter provides the title bar, move, resize and multi-window behaviour. This is not a mirrored phone screen.
- It does not require the vendor `FEATURE_FREEFORM_WINDOW_MANAGEMENT` feature or a per-ROM freeform whitelist. Shizuku is the only external prerequisite; no root, unlocked bootloader or system-partition writes are needed.
- The default content area is roughly 9:20 and remains freely resizable. The virtual display follows the real content allocation, DPI scales with the window, the picture keeps its aspect ratio, and widening the window no longer rotates the whole image automatically.
- Mouse / touchpad clicks, drag, wheel, hardware keyboard and text input are injected into that app's display. Dock entries use the real app icon and Wayland `app_id`; up to four windows can be open at once.
- Display, input, audio and clipboard work normally; the native Android app window path has been verified on a real device.

## Download, networking and installation

| Stage | Implementation |
| --- | --- |
| Network | Android interfaces reach the userland through the Husk network bridge; the guest and the host **share one network namespace**, so `127.0.0.1` is literally the same loopback |
| Home directories | Standard XDG Downloads / Documents / Pictures / Music / Videos |
| Localised names | GTK file manager shows Chinese directory names |
| Android shared storage | `/storage/emulated/0` is bound into the userland |
| Path compatibility | `/sdcard` and `/sdcard/Download` work inside Ubuntu; `..` folds lexically inside the tree and is still rejected when it folds out |
| Android → Linux | Files downloaded on Android open directly in the Linux file manager |
| Linux → Android | Files downloaded or generated in Linux come back through `/sdcard` |
| HTTPS | `openssl` and `ca-certificates` ship with the image; static programs get their trust anchors injected at the exec layer |
| DNS | `/etc/hosts`, hostname and `localhost` resolution fixed |
| APT sources | Pinned to Ubuntu 24.04 `noble`, no foreign distributions mixed in |
| `.deb` install | Associated with the LinuxHub package installer |
| Install checks | ARM64, package name, version and system `apt-get` are verified before install |
| Post-install | The installer refreshes launchers once (no APT `Post-Invoke` hook) |
| Third-party apps | MIME associations added after install; GPU flags injected by the session |
| APK upgrade migration | New or updated vendor apps are installed by content fingerprint |
| Upgrading from 1.2.0 / Myth-Prometheus (201) | **Uninstall first.** That generation predates the formal release signing key (`c8624295`), so its certificate differs from Zeus 202 / Hades 203 and the system rejects an overwrite install (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Uninstalling wipes container data |
| Do not re-sign | Re-signing or repacking (MT Manager, APK Editor, …) can rewrite bundled assets; the initializer then reports `内置资源校验失败` (asset digest mismatch). That is the integrity check catching a modified package, not a bug |
| Self-repair | Initialisation, upgrade or missing assets are re-verified and completed by content fingerprint |
| Repeat-check control | Later desktop starts do not re-run a completed full verification |

`doro-fetch` is not a downloader — it is the system-info welcome card in the terminal. This release fits it to narrow phone screens with a two-block layout and adds a plain-text fallback when fastfetch is unavailable.

## Dual-vendor GPU

| Platform | Render chain | Strategy |
| --- | --- | --- |
| Qualcomm Adreno | Mesa Zink + Turnip | `Adreno → Zink → Turnip → KGSL` |
| MediaTek Mali | Mesa Zink + PanVK | `Mali → Zink → PanVK → kbase` |
| Presentation | HuskWD | Qualcomm and legacy Mali use the original presentation path; new-generation Mali uses a host-owned linear AHB ring before `eglSwapBuffers` |
| Session | Shared | one GNOME, Wayland, input and launch path |

- The two chains diverge only at the GPU driver, Vulkan ICD and device-node layer.
- Apps never need to know whether they run on Qualcomm or MediaTek.
- Broadest Dimensity Mali GPU support in the ecosystem: built-in universal PanVK covers Mali arch v6–v14; Mali-G77, G610, G615, G720 and G925 (v9–v13) are verified on real devices, while G710, G715 and Mali v14 still have no successful real-device sample.
- MediaTek routing reads `RAW_GPU_ID` through kbase. The universal new driver is the default; only an authoritative `arch <= 9` result selects the legacy driver. Probe failures retain the new driver and write an explicit reason instead of silently switching.
- For authoritative Mali `arch >= 10`, the local presenter reuses the mature remote-presenter AHB ring: the guest renders into host-owned linear buffers, the host locks and cache-syncs them, uploads through GLES (direct stride upload in GLES3, row packing fallback in GLES2), and publishes with `eglSwapBuffers`. Settings still control desktop resolution and `desktopFps`; Qualcomm, legacy v9 Mali and the remote encoder ES2 path are unchanged.
- On 2026-12-14, users confirmed both the **whole v12 family** (Mali-G720 MC12: Dimensity 9300 / 9300+ / 9400E) and the **whole v13 family** (Mali-G925 MC12: Dimensity 9400 / 9500S) as usable end to end. The 9500S driver probe reports 41 pass / 0 fail. Earlier v12 window exit-139 and white-scanline reports are no longer blockers. These remain user reports; lab-captured renderer, frame-rate and 30-minute stability logs can still be added later.
- The Dimensity 8300 family (Mali-G615 / v11) has passed on-device. The devices still without a successful end-to-end sample are **G710 (v10)**, **G715 / Dimensity 9200 (v11)** and **v14**; G710 is untested, not known-broken. The global 32/16 client-area alignment added on 2026-12-13 remains reverted so it cannot alter `exact / custom / scaled` desktop dimensions for Qualcomm or MediaTek.
- GPU failures fall back explicitly; software rendering is never presented as hardware acceleration.
- Mesa 27 fixes the Qualcomm AArch64 CPU capability read bug, the SVE illegal-instruction `SIGILL` and the first-frame timeout.
- Chromium-based apps currently run with `--disable-gpu` (no ANGLE path, SwiftShader software rasterisation). **Zink working does not mean browser GPU acceleration works.**

## USB and LAN remote desktop

- Connect from a desktop browser; no client to install.
- USB port forwarding and same-LAN access are both supported.
- HTTPS with a self-signed certificate and a six-digit pairing code.
- One-line connect commands for macOS and Windows.
- The desktop surface feeds a MediaCodec Surface and is encoded as H.264 in hardware.
- The browser decodes via WebCodecs.
- Keyboard, mouse, touch, wheel and dynamic frame size are supported.
- Bitrate adapts to latency and backlog; on congestion old frames are dropped and a keyframe is requested.
- `drop-input-frames` reduces latency under input backlog.
- Both USB and LAN pages can route remote audio to the phone speaker or the computer speaker. Computer playback uses a dedicated audio WebSocket plus Web Audio scheduling, while local phone output is paused.
- The local desktop does not depend on the remote service: closing it leaves the native session running.

## Initialisation and in-place upgrades

- Graphical setup for permissions, Linux user name and password.
- Six checklist items (system image unpack / desktop environment and apps / login account / Claude Code CLI / admin rights / GPU path), each showing done, failed, timed out or why; the unpack item reports "unpacked N% · M s elapsed" live.
- Overall timeout plus a "no output for too long" process watchdog.
- Cancelled or failed installs leave a recoverable state.
- APK in-place installs keep the rootfs, home directories and existing configuration.
- The system layer only changes with the whole-image archive: a new content version re-unpacks the image once instead of patching package by package.
- Runtime assets refresh by loader SHA-256 and asset revision; no re-initialisation required.
- Symlinks, SUID / SGID and the merged `/usr` are prebuilt in the image; initialisation no longer fixes permissions on the fly.
- First initialisation needs about 6 GB free (≈1.5 GB image carried by the APK + ≈4.3 GB unpacked; wiping an old container frees the previous rootfs first).

## Android console and UI

- LinuxHub home dashboard: Ubuntu version, user, device, architecture, GPU path, live memory / storage / network / desktop state, resolution, uptime, connected remote clients.
- Direct entry points to terminal, desktop, file transfer, USB remote, LAN remote and about.
- Liquid-glass visuals, a local glass toolbar and a translucent LinuxHub mark.
- The desktop service runs under a foreground notification and can be force-stopped.
- Picture-in-picture, fullscreen, portrait/landscape and cutout handling.
- Keep-screen-on; Android user activity is refreshed every 120 s so the screen does not sleep after two to three minutes.

## Input and display settings

- Native resolution, scaling, exact resolution, custom resolution.
- Nearest-neighbour and bilinear filtering; display compression when the keyboard is up.
- Touchpad and emulated touch; pointer speed, pointer capture and capture-direction conversion. Direct-touch implementation remains in code but is no longer exposed in the UI.
- Stylus as mouse; hardware keyboard compatibility, scan codes, DeX Meta key and character input.
- Clipboard sync; up-swipe, down-swipe and back-key actions.

## Stability fixes

- Missing Qualcomm vendor GIDs are added to `/etc/group`; the long `groups: cannot find name` spew after `su` is gone.
- First-frame timeout and invisible GNOME windows fixed.
- Empty frames after a window disappears or resizes (black screen) fixed.
- Ghosting from stale cursor damage fixed.
- Residual processes after the desktop stops fixed.
- The init watchdog's "last activity" timestamp fixed.
- App launch environment and shared-library conflicts fixed.
- `mkdir -p` / `realpath` / `cd ..` on `/sdcard` fixed (lexical `..` folding).
- `env -i` children no longer die with `Bad system call` (rc=159).
- The Rust `linuxhub-sessiond` owns the launch plan, environment checks, helper orchestration and session restarts.
- Release builds hard-verify the bundled loader and runtime assets so an old build cannot be shipped by accident.

## Version and release

- Display name `LinuxHub`; desktop family `Myth`; version name `Myth-Hades`
- Package `com.linuxhub.myth`, versionCode `203`, ARM64 only
- APK Signature Scheme v3, installer 1,957,430,258 B
- APK SHA-256: `e80fc50a9ee224433244bb0226b460ce87451fd37ed6d5c92b1f8376d4dbbc09`
- Distributed directly through GitHub Releases, not on Google Play

```text
Husk runtime         0.0.41 (asset revision husk-runtime-pathfast-20261214)
Husk loader SHA-256  91711f0b3c1182303a64f65f4afa8c656acfa6e4e277a764fce11101e031ed6f
                     identical to assets/husk/arm64-v8a/libld.so inside the APK
Husk libc   SHA-256  49a8d4150510a263f572eb689b7e642253d9baafe38bb03b04c989e307ee8d45
                     identical to assets/husk/arm64-v8a/libc.so.6 inside the APK
```

Runtime asset correspondence is authoritative in `SHA256SUMS` on [Husk Releases](https://github.com/xishanp/Husk/releases/tag/v0.0.41).

## Architecture

```mermaid
flowchart TB
    Android[Android console / input / audio / storage]
    Surface[Android SurfaceFlinger]
    Husk[Husk native glibc userland<br/>loader + path layer + exec policy]
    Ubuntu[Ubuntu 24.04.4 ARM64]
    GNOME[GNOME Shell 46 / Mutter 46 Wayland]
    Apps[Linux apps]
    WD[HuskWD direct presentation]
    GPU[Adreno Zink/Turnip or Mali Zink/PanVK]
    Remote[USB / LAN H.264 remote service]

    Android --> Husk
    Husk --> Ubuntu
    Ubuntu --> GNOME
    Ubuntu --> Apps
    Apps --> GPU
    GNOME --> WD
    Apps --> WD
    WD --> Surface
    Surface --> Remote
    Remote --> Browser[Desktop browser + WebCodecs]
```

## Quick start

1. Download the ARM64 APK from [Releases](https://github.com/xishanp/Linuxhub/releases).
2. Install it and grant the requested permissions (files, notifications, camera, location).
3. Create the Ubuntu user name and password.
4. Keep LinuxHub in the foreground and let the offline initialisation finish.
5. Open the GNOME desktop, terminal or file transfer from the home screen.
6. Enable USB / LAN remote desktop only if you need it.

> [!NOTE]
> The first initialisation unpacks Ubuntu, GNOME and the desktop apps; time depends on storage and CPU. Leave at least 6 GB free.

## Compatibility

| Item | Notes |
| --- | --- |
| Android | API 28 / Android 9 and above |
| CPU | ARM64 / aarch64 only; the Husk loader supports no other ABI |
| Root / bootloader | No root, no unlocked bootloader, no Magisk |
| Husk directory permissions | The app-private directory must be writable and executable; `noexec` or missing permissions prevent startup |
| Husk seccomp / SELinux | The vendor `untrusted_app` policy must allow `execve`, `clone` and `open*` to reach the kernel |
| Husk kernel reference | Android 13 / kernel 4.19 / 4 KiB pages verified; 16 KiB and 64 KiB pages depend on the device (not verified) |
| Static binaries | musl / Rust static ELF works; **glibc static binaries cannot run under Android seccomp** |
| Desktop | Official GNOME Shell 46 / Mutter 46 / Wayland |
| GPU | Adreno and Mali; MediaTek defaults to the universal new driver, with authoritative `arch <= 9` using the legacy driver; every family with real-device data currently has a confirmed end-to-end GNOME desktop result; per-family evidence is in the [GPU compatibility matrix](docs/gpu-compat-matrix.md) |
| Android app windows | Requires Shizuku installed and authorised; no root, no unlocked bootloader, no vendor freeform feature |
| Remote desktop | USB or same LAN |
| Browser | Chrome / Edge 109+ and any browser with WebCodecs |
| Storage | App-private rootfs plus Android shared storage binding |

### GPU real-device status (2026-12-14)

| Status | Families |
| --- | --- |
| ✅ Confirmed to reach the desktop | Adreno 825 / 830v1; Mali-G77 MC9 (v9); Mali-G610 (Dimensity 8200 / v10); Mali-G615 (Dimensity 8300 family / v11); the whole Mali-G720 MC12 v12 family (Dimensity 9300 / 9300+ / 9400E); the whole Mali-G925 MC12 v13 family (Dimensity 9400 / 9500S) |
| 🟡 No successful real-device sample yet; remains UNKNOWN | Mali-G710 (v10), Mali-G715 (Dimensity 9200 / v11), Mali v14 |

"Confirmed" means end-to-end entry into the GNOME desktop and normal use on a user device. Missing raw logs for any of the six evidence stages remain UNKNOWN / 🟡. **No successful sample does not mean the family is known to be broken.**

## Scope

- The local desktop runs natively on the phone, not as a stream; remote desktop is an optional entry point.
- The main path is Wayland + HuskWD; Xwayland only serves compatible apps.
- No root, no unlocked bootloader, no virtual machine.
- Both GPU vendors share one desktop and one presentation interface.
- Android app windows use Shizuku plus virtual displays; a ROM freeform whitelist is not a prerequisite.
- Hardware access only uses permissions Android has granted to LinuxHub.
- Performance is always stated with the device: what reproduces is "N× faster than PRoot on device X", never an unconditional multiplier.
- This is a userland environment, not a security sandbox.

## More documentation

- [Architecture](ARCHITECTURE.md)
- [Path-layer performance notes](docs/performance/path-shim.md)
- [Husk runtime mechanisms](https://github.com/xishanp/Husk/blob/main/docs/MECHANISMS.md)
- [Offline asset inventory](OFFLINE_ASSETS.md)
- [Changelog](CHANGELOG.md)
- [Contributing](CONTRIBUTING.md)
- [Security policy](SECURITY.md)
- [Third-party acknowledgements](ACKNOWLEDGEMENTS.md)

## License

LinuxHub is released under the [GNU General Public License v3.0](LICENSE).

Ubuntu, GNOME, Mutter, Husk, HuskWD, Mesa, PanVK, PipeWire, WirePlumber and other components remain under their own licenses and copyrights. See [ACKNOWLEDGEMENTS.md](ACKNOWLEDGEMENTS.md) for details.

---

<p align="center">
  <strong>LinuxHub · Myth-Hades</strong><br>
  <sub>A native Ubuntu desktop on Android ARM64.</sub>
</p>
