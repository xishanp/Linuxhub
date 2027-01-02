<h1 align="center">LinuxHub</h1>

<p align="center">
  <img src="assets/linuxhub-icon.png" alt="LinuxHub rounded app icon" width="112">
</p>

<p align="center">
  <strong>Near-native performance overhead without root — run a full GNOME desktop edition of Ubuntu 24.04 as a rootless Android Linux desktop.</strong>
</p>

<p align="center">
  Native glibc on Android · local on-device rendering · Run Android apps (Shizuku) as GNOME window views<br>
  Camera / microphone / sensors / location / battery hardware bridges · USB / LAN remote desktop<br>
  Broadest Dimensity Mali GPU support in the ecosystem: built-in universal PanVK covers Mali arch v6–v14, with v9–v14 confirmed by real-device tests or user feedback; v6/v7 Helio remains untested; Qualcomm Adreno Turnip local GPU is also supported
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
  <a href="https://github.com/xishanp/Linuxhub/releases/tag/myth-hebe"><img alt="Release: Myth-Hebe" src="https://img.shields.io/badge/release-Myth-Hebe-7C3AED?style=flat-square"></a>
  <img alt="versionCode 212" src="https://img.shields.io/badge/versionCode-212-2563EB?style=flat-square">
  <img alt="package com.linuxhub.myth" src="https://img.shields.io/badge/package-com.linuxhub.myth-0F766E?style=flat-square">
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img alt="ARM64" src="https://img.shields.io/badge/Architecture-ARM64-334155?style=flat-square">
  <img alt="GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-2563EB?style=flat-square">
</p>

<p align="center">
  <img alt="Ubuntu 24.04.4" src="https://img.shields.io/badge/Ubuntu-24.04.4-E95420?style=flat-square&logo=ubuntu&logoColor=white">
  <img alt="GNOME 46" src="https://img.shields.io/badge/Desktop-GNOME%2046-4A86CF?style=flat-square&logo=gnome&logoColor=white">
  <img alt="Husk 0.0.65 + HuskWD 1.0.0" src="https://img.shields.io/badge/Runtime-Husk%200.0.65%20%2B%20HuskWD%201.0.0-6B7280?style=flat-square">
  <img alt="Adreno / Mali GPU" src="https://img.shields.io/badge/GPU-Adreno%20%2F%20Mali-7C3AED?style=flat-square">
  <img alt="USB / LAN remote desktop" src="https://img.shields.io/badge/Remote-USB%20%2F%20LAN-0F766E?style=flat-square">
  <img alt="Run Android apps as GNOME window views via Shizuku" src="https://img.shields.io/badge/Android%20apps-GNOME%20window%20views%20%28Shizuku%29-F97316?style=flat-square">
</p>

<p align="center">
  <sub>No bootloader unlock · No VM · No second kernel · Zero ptrace for dynamic programs (static-ELF subtrees only are traced on demand for path translation)</sub>
</p>

<p align="center">
  <img src="assets/screenshots/screenshot.jpg" alt="LinuxHub 2.0 running the GNOME 46 desktop edition of Ubuntu 24.04 on an Android phone" width="100%">
</p>

<p align="center">
  <img src="assets/screenshots/screenshot-2.jpg" alt="VS Code and Codex desktop apps running side by side on the same phone, with native app icons in the Dock" width="100%">
</p>

## Two product lines

One runtime (Husk 0.0.65 + HuskWD 1.0.0), two desktop product lines released in parallel. **GNOME is the mainline**; new work lands there first and the KDE build follows one version behind.

| Product line | Desktop | Version | Status |
| --- | --- | --- | --- |
| LinuxHub 2.0 · Myth-Hebe | GNOME desktop edition of Ubuntu 24.04.4 (GNOME 46) | versionCode `212` | **current release in this repository** |
| LinuxHub 2.0 · KDE | Ubuntu 26.04 + KDE Plasma (KWin 6.6 Anland backend consuming HuskWD dmabufs directly, no DRM) | version name and versionCode TBD | grayscale test |

Both lines share the same HuskWD protocol, the same relay daemon and the same host-side presentation/input interfaces; only the **guest-side compositor backend** differs (`mutter 46.2 + Anland backend` here, `KWin 6.6 + Anland output backend` there). A device therefore runs one desktop, never both: installing GNOME means not installing KDE.

## Quick start

1. Download the ARM64 APK from [GitHub Releases](https://github.com/xishanp/Linuxhub/releases).
2. Install it and grant the requested permissions (files, notifications, camera, location).
3. Complete the device environment check, then create the Ubuntu user name and password.
4. Keep LinuxHub in the foreground and wait for offline initialisation to finish.
5. Open the GNOME desktop, terminal or file transfer from the home screen; enable USB / LAN remote desktop only if needed.

> Initialisation flow and upgrade retention rules are detailed under [Initialisation, upgrades and system integration](#initialisation-upgrades-and-system-integration).

## Core features

### GNOME desktop edition of Ubuntu

- Full GNOME desktop edition of Ubuntu 24.04.4 ARM64 with official GNOME Shell 46, Mutter 46 and the Wayland compositor; not just an Ubuntu userland or terminal.
- Runs locally through the Husk native userland: no PRoot, no virtual machine.
- Statically linked programs (Go, Rust musl, busybox-static — ELFs without `PT_INTERP`) now run too: since Husk 0.0.65, when `execve` hits a static ELF only that process subtree is ptrace-traced on demand to translate paths, while dynamic programs never enter ptrace and pay zero overhead (`NR_STATIC_TRACE=0` turns the layer off). Static glibc remains unavailable under Android seccomp.
- Full Chinese environment, Yaru theme, Ubuntu Dock, desktop icons and window management.
- Nautilus file manager, GNOME Settings, terminal, text editor and screenshot tool.
- Multiple windows, workspaces, app grid, desktop icons, drag and drop, two-way clipboard and back gesture.
- Terminal tabs; tapping anywhere in the terminal raises the keyboard; the tab bar follows the current window. Tab names come first, the close button follows immediately, and the last close button sits next to the plus button; the whole terminal bar animates in and out. The `doro-fetch` welcome card is adapted to narrow phone screens and falls back to plain text when fastfetch is unavailable.
- File transfer with side-by-side Android / Linux panes, long-press multi-select, copy, move, up, back, forward, new folder and refresh; open files with a system app, real image thumbnails, two-pane actions and overlay-glass dialogs.
- The system layer ships a ~1.55 GB whole-image archive inside the APK (Ubuntu 24.04 + GNOME 46 + desktop apps + both GPU driver stacks). Electron-family apps (VSCode / Claude Desktop / ChatGPT desktop / Chromium) are **not** in the image; they are delivered incrementally as `.lhapp` packages and the desktop boots with or without them.

### App and desktop language

- **Settings → Language** offers System default, English, Русский and 中文. The app UI switches when the activity is recreated; the Ubuntu desktop uses the selection on its next start.
- Android strings, runtime messages and desktop helper scripts ship Simplified Chinese, English and Russian resources (`values-zh-rCN`, `values-ru`; English is the default), with untranslated strings falling back to English.
- The guest session exports the matching `LANG` / `LC_ALL` / `LANGUAGE`, updates `~/.config/user-dirs.locale`, GTK bookmark labels and localized `.desktop` names (`Name[ru_RU]` / `Name[ru]`). Missing `en_US.UTF-8`, `ru_RU.UTF-8` and `zh_CN.UTF-8` locales are generated automatically; no re-initialisation is required.
- The **LinuxHub Language** launcher (`linuxhub-language`) switches the Ubuntu language from inside the desktop: it writes `~/.config/linuxhub/locale`, applied after returning to LinuxHub and restarting the desktop.
- The container delta applied on APK overwrites carries the Russian language pack, help pages and the `hunspell-ru` dictionary, so Russian works offline.

### Run Android apps (Shizuku) as GNOME window views

- Open **Lab → Native APK apps**, authorise Shizuku, then use the dedicated selector to search and tick individual apps; nothing is added by default and the drawer can be cleared at any time.
- The feature runs each selected Android app as a GNOME window view, not merely an Android launcher shortcut and not a mirrored phone screen: Shizuku creates a virtual display, MediaCodec streams H.264, and GNOME / Mutter provides the title bar, move, resize and multi-window behaviour.
- It does not require the vendor `FEATURE_FREEFORM_WINDOW_MANAGEMENT` feature or a per-ROM freeform whitelist. Shizuku is the only external prerequisite.
- The default content area is roughly 9:20 and remains freely resizable. The virtual display follows the real content allocation, DPI scales with the window, the picture keeps its aspect ratio, and widening the window no longer rotates the whole image automatically.
- Mouse / touchpad clicks, drag, wheel, hardware keyboard and text input are injected into that app's display. Dock entries use the real app icon and Wayland `app_id`; up to four windows can be open at once.
- The path that runs Android apps (Shizuku) as GNOME window views has been verified on a real device.

### Hardware bridges

- Camera: Camera2 NDK → V4L2 / camera session endpoint.
- Microphone: AAudio capture → PulseAudio / PipeWire.
- Audio out: AAudio output → PulseAudio / PipeWire.
- Sensors: Android SensorManager → IIO views.
- Location: Android LocationManager → gpsd / location endpoint.
- Video: MediaCodec decode / encode endpoints for desktop apps and the remote service.
- Battery and storage: Android system services → desktop status and file views.
- Every bridge runs under the LinuxHub app UID and only uses permissions the user has granted; none of it is a privilege-escalation channel.

### Input and display

- Touch, touchpad, mouse, wheel, hardware keyboard and soft keyboard all enter the session.
- Single-finger movement drives the pointer; tap, long-press and drag map to mouse buttons.
- Pointer speed, pointer capture, capture-direction conversion, stylus-as-mouse and emulated touch are supported; direct-touch remains in code but is no longer exposed in the UI.
- Native resolution, scaling, exact resolution and custom resolution are supported; nearest-neighbour and bilinear filtering, plus display compression when the keyboard is up.
- Clipboard syncs both ways between Android and the Wayland desktop; up-swipe, down-swipe and back-key actions are configurable.
- Residual processes are cleaned up after the session stops — "the process is still there" is never treated as "the desktop works".

### USB and LAN remote desktop

- Connect from a desktop browser; no client to install.
- USB port forwarding and same-LAN access are both supported; HTTPS, a self-signed certificate and a six-digit pairing code are included.
- One-line connect commands for macOS and Windows.
- The desktop surface feeds a MediaCodec Surface and is encoded as H.264 in hardware; the browser decodes via WebCodecs.
- Keyboard, mouse, touch, wheel and dynamic frame size are supported.
- Bitrate adapts to latency and backlog; on congestion old frames are dropped and a keyframe is requested.
- `drop-input-frames` reduces latency under input backlog.
- Both USB and LAN pages can route remote audio to the phone speaker or the computer speaker. Computer playback uses a dedicated audio WebSocket plus Web Audio scheduling, while local phone output is paused.
- The local desktop does not depend on the remote service: closing it leaves the native session running.

### Android console and UI

- LinuxHub home dashboard: Ubuntu version, user, device, architecture, GPU path, live memory / storage / network / desktop state, resolution, uptime and connected remote clients.
- Direct entry points to terminal, desktop, file transfer, USB remote, LAN remote and about.
- Liquid-glass visuals, a local glass toolbar and a translucent LinuxHub mark.
- Two UI styles: the default Liquid Glass, plus an independent Google Material 3 (M3) appearance that you can switch in-place from Settings → Appearance → UI style without restarting or losing page state. Both styles share every page and feature: M3 uses plain tonal surfaces (no wallpaper), a phone bottom bar / tablet navigation rail with the same four destinations (Home / Terminal / Transfer / Settings), and the appearance page offers M3 theme settings (light-dark mode plus dynamic colour / seed colours) while the avatar setting stays unchanged.
- All glass controls use continuous-curvature rounded corners. Press scales with a Snappy spring and releases with Smooth; while held and dragged, the whole glass follows the finger with a small offset and stretches toward the drag direction while the other side contracts and the surface flattens slightly. The whole bottom menu bar follows too; nested glass no longer translates twice, so text and inner content no longer move on their own.
- The top overlay is a full-width, borderless, highlight-free pure blur that fades continuously from top to bottom and only appears once content actually enters the title coverage area; blank pages and the top of a page show no black layer. The 5% black glass surface remains, while the white backing, white veil and old glass masks that blocked backdrop sampling are removed.
- The home initialisation state is a floating glass status bubble to the right of the title. The dock drops the selected liquid bubble in favour of filled / outlined icons with a springy swap and a long-press glow. Liquid-glass overscroll samples the screen-space backdrop so the background no longer stretches with the spring.
- About adds a voluntary Support & appreciation entry: the appreciation code can be saved to the gallery and there is a Bilibili official-site link. Appreciation is optional and never affects features or updates.
- The desktop service runs under a foreground notification and can be force-stopped.
- Picture-in-picture, fullscreen, portrait/landscape and cutout handling.
- Keep-screen-on; Android user activity is refreshed every 120 s so the screen does not sleep after two to three minutes.

### Lab Beta features

- **Standalone app mode (Beta)**: choose a Linux desktop app under Lab → Standalone app mode and launch a minimal Mutter session as its own Android task; each task shows only that app window and supports an independent shortcut, recents card, real icon, custom name / icon and per-session audio / session state. It inherits the full desktop GPU result and does not run a second GPU selection pass.
- **Stage Manager (Beta)**: a GNOME Shell 46 extension provides window grouping, stage switching, sidebar cards, window snapshots, drag merging, empty-stage switching, maximise / fullscreen / workspace state, lock-screen restore and persistence. Its entry point is the desktop Control Center; the Android Lab page only explains it. Minimisation is a fake minimise: windows stay mapped for live snapshots, with fixes for delayed-restore overlap / stale sidebar cards and desktop blank-hit testing.
- **Dynamic Island (Beta)**: after the desktop starts, a public Android Live Updates / promoted-ongoing notification shows the running state and the real startup duration. vivo / iQOO use the private atomic-island channel; unsupported systems fall back to an ordinary foreground notification without requesting extra permissions. Tapping the card enters the desktop; no custom content input is provided.
- Lab entries now read “Open”; Native APK apps, Standalone app mode, Stage Manager and Dynamic Island are all marked Beta, with a Beta note at the bottom of the page.

## Runtime and presentation

LinuxHub is not a terminal plus a fake desktop. The capabilities missing between Android and a glibc Ubuntu are filled in by Husk, HuskWD and the session bridge, layer by layer.

### Husk native userland

- Desktop and everyday dynamic programs never go through `ptrace` (unlike PRoot's whole-process interception); only statically linked ELF subtrees are traced on demand via `PTRACE_TRACEME` at `execve` for path translation (`NR_STATIC_TRACE=0` disables it). Android is the only kernel on the device.
- The Husk loader establishes the guest root view and loads Ubuntu's glibc dynamic linker.
- It reads the guest's own `/etc/ld.so.cache` so the host's library cache is never used by mistake.
- `/proc/version`, `/proc/sys/kernel/osrelease` and friends are synthesised, and `stat()` / `statx()` agree with what a read returns.
- Guest user, group and process identity views are provided; `su` only lets the desktop user become guest root, never system root.
- Children re-enter the same loader via `execve`; argument injection, path translation and caching all live there.

### Runtime mechanisms (Husk 0.0.65)

This release actually changed the **path layer and the process-launch layer**. Nothing about it is visible in the UI, but every app launch inside the desktop and every `stat` goes through it.

#### 1. Three-layer path cache

Every `stat` / `open` in the guest has to translate a guest path into a real host path. This runtime caches the three most expensive repeated computations on that chain:

| Layer | Cached | Saving |
| --- | --- | --- |
| cwd cache | host path of the current working directory | `getcwd` + full re-translation on every relative path |
| fd → host path | real path behind an open fd | repeated `readlinkat` for `dirfd`-relative paths |
| stat parent-dir fd | directory fd of the parent | re-`openat(..., O_DIRECTORY)` per component |

`NR_PERF_CACHE` is a bitmask: `1` = cwd, `2` = fd→path, `4` = parent dir, `7` = all, `0` = off. `NR_NOCACHE=1` overrides everything and forces it off.

**Do not read this as "every `stat` is faster":** the parent-directory fast path is a single-slot shortcut for the most recently hit parent; misses still `openat` component by component, and requests with `AT_SYMLINK_NOFOLLOW` cannot use it. Gains concentrate in workloads that repeatedly `stat` / `open` within the same directory (file-manager listings, package-manager scans); deep cross-directory walks gain much less.

Correctness side of the same coin:

- fd numbers get reused, so `close` / `dup2` / `dup3` / `fcntl(F_DUPFD)` / `close_range` all drop the matching entry; the fd table went from 8 to 64 slots.
- Structural changes — `rename` / `unlink` / `mkdir` / `mount` / `chdir` — invalidate the whole table.
- Mount-table throttling 128 → 32, and it only answers for mounts this process can see; a mount performed by another process is not observed immediately.
- The parent-dir fast path no longer swallows `AT_SYMLINK_NOFOLLOW` (previously `lstat` could hit the `stat` fast path, which is simply wrong).
- First boot uses a conservative "cache off → warm up → all on" sequence; the first-frame SIGSEGV was **confirmed resolved on 2026-12-06**, but the fallback stays.

#### 2. `execve` policy injection

Per-app wrapper scripts used to add the required flags, which meant a bypassed wrapper lost them. This runtime moves this into the exec layer: one rule for every child, and it survives `env -i` (the loader re-injects its own runtime parameters into the child).

| Target | Injected | Why |
| --- | --- | --- |
| Chromium / Electron | `--no-sandbox` (idempotent, once) | this kernel has no user namespace — `unshare --user` returns `EINVAL`; without the flag you get `No usable sandbox!` + SIGTRAP |
| Static ELF (no `PT_INTERP`) | `HOME` / `CODEX_HOME` / `XDG_*` / `TMPDIR` / `PWD` rewritten to real rootfs paths; since 0.0.65 also ptrace path translation (see next section) | a static program never loads our loader, so paths are not translated; handing it guest paths only produces `ENOENT` / `EROFS` |
| Static ELF | `SSL_CERT_FILE` / `SSL_CERT_DIR` / `CODEX_CA_CERTIFICATE` / `REQUESTS_CA_BUNDLE` / `CURL_CA_BUNDLE` → `$NR_ROOTFS/etc/ssl/certs` | a statically linked TLS stack finds no trust anchors on Android (`/etc/ssl/certs` does not exist) and every HTTPS request fails. Injected only when the bundle file actually exists |

Chromium-like targets are recognised by three independent traits (any one is enough): a sibling `chrome-sandbox`, an executable name in the known list, or a sibling `chrome_100_percent.pak` / `resources/app.asar` next to an ELF. The third exists for packaged Electron apps (ChatGPT desktop, VSCode, Claude Desktop).

#### 3. Lexical `..` folding on `/sdcard`

`..` under shared storage used to be rejected outright (to stop escapes from the host root), at the cost of breaking every `mkdir -p`, `realpath` and `cd ..` on `/sdcard`. Now it is folded lexically **inside the tree** and allowed, while folding out of the tree (`/sdcard/../../system`) is still rejected.

#### 4. `env -i` no longer dies to seccomp

Any program that cleared its environment and forked a child used to kill that child with `Bad system call` (rc=159): the loader's own parameters (`NR_ROOTFS` / `NR_LD` / `NR_LIBRARY_PATH`) disappeared with the environment, so the child bypassed the loader and hit the kernel raw. The loader now restores them itself.

#### 5. ptrace path translation for static ELFs (0.0.65)

A statically linked program (Go, Rust musl, busybox-static, … — no `PT_INTERP`) never loads our loader, so its paths reach the kernel untranslated. Since 0.0.65, when `execve` hits a static ELF the loader `fork`s and uses `PTRACE_TRACEME` to follow **that process subtree only** (no attach, no Yama dependency, no seccomp-notify, works on 3.x / 4.19 kernels) and rewrites guest paths to real rootfs paths at syscall entry.

- Covers `openat` / `openat2` (rewritten to `openat` to dodge the Android 13 app-domain seccomp filter) / `newfstatat` / `statx` / `faccessat*` / the `*at` family / `statfs` / `truncate` / `chdir` / `chroot` / `inotify_add_watch` / `execve*`; `readlinkat` / `getcwd` results are folded back to guest paths on exit.
- Registers via `PTRACE_GETREGSET(NT_PRSTATUS)`; on arm64 the syscall number is changed via `NT_ARM_SYSTEM_CALL`; child memory via `process_vm_readv/writev` with `PTRACE_PEEKDATA/POKEDATA` fallback; when no writable buffer exists it injects a single `mmap(64 KiB)` and rewinds the pc to the `svc` instruction to replay the call.
- Dynamic programs (desktop, browsers, everyday apps) **never enter ptrace and pay zero overhead**; a traced process that `exec`s a dynamic ELF or a `#!/bin/sh` script is rewritten into a loader invocation and detached immediately.
- Set `NR_STATIC_TRACE=0` (or `off`) to disable this layer and fall back to the old behaviour.

### Wayland / HuskWD presentation

- GNOME Shell, Mutter and Linux apps speak Wayland; HuskWD handles the protocol, window lifecycle, buffer import, input, clipboard and presentation.
- Frames go straight to Android's SurfaceFlinger — no X11 forwarding, no remote encoding.
- Xwayland exists only for apps that still need X11; it is not the main path.
- Window move, resize, stacking, workspace switching and the back gesture are supported.
- First-frame visibility, surface resizing and the "empty frame after a window disappears" problem are handled centrally in the presentation chain.

### Session service supervision (since 0.0.45)

Since 0.0.45, the Husk runtime provides `husk-init`, a session-level service supervisor for the guest session's own process tree. It is not Android PID 1: it requests no root or `CAP_SYS_ADMIN`, creates no PID namespace or cgroup, and does not manage Android system services. It is only the subreaper and sole reaper for the current guest session.

- Uses `PR_SET_CHILD_SUBREAPER` and `wait4(-1, WNOHANG)` to reap orphaned processes in the session subtree, preventing zombies and leftover service processes.
- Supports up to 16 services and 32 arguments per service, with `always` / `on-failure` / `once` restart policies.
- Supports `after=` dependency ordering, `ready=path:` / `ready_timeout=`, `health=path:` / `health_timeout=`, `restart_limit=` / `restart_window=`, `log_max=` and `stop_timeout=`.
- Each service runs in its own process group; shutdown walks dependencies in reverse order with `SIGTERM` → `stop_timeout` → `SIGKILL`.
- `$NR_ROOTFS/run/husk/init.pid` provides the singleton lock, `$NR_ROOTFS/run/husk/init.status` provides the status snapshot, and `SIGUSR1` forces a refresh.
- The official entry point is `husk-session-init.sh`, with configuration at `/etc/husk/services.conf`; upgrades preserve existing configuration and never overwrite user-defined services.

LinuxHub's Husk 0.0.65 runtime assets install and verify `husk-init`, `husk-session-init.sh` and `services.conf.example`. This is a guest-session capability, not a replacement for Android's system init; the current APK ships and installs these runtime assets, while adopting the supervisor as the entry point for the whole session is not claimed in this release.

### GNOME session and D-Bus

- A dedicated LinuxHub GNOME session mode.
- Private session D-Bus plus system D-Bus; release and legacy test packages use different session buses so identically named abstract sockets never collide.
- Boot order, session mode and first-frame detection are aligned with GNOME 46.
- DING desktop-icon clipboard and drag-and-drop compatibility is fixed.
- Stop, restart and failure-log capture are supported.

### App launching and desktop entries

- The renderer is no longer chosen per app: the session writes the GPU environment into the whole process tree (`etc/husk/gpu-env` → `DORO_GPU_RUNTIME=1`) and desktop apps inherit it.
- `doro-gpu-run` survives as an entry-point name but is a pass-through: `exec "$@"` when `DORO_GPU_RUNTIME=1`.
- Drivers are matched per SoC (Qualcomm → Zink / Turnip, MediaTek → Zink / PanVK), with explicit fallback rather than pretending to be hardware accelerated.
- `--no-sandbox` for Chromium / Electron is injected at the exec layer, not by wrapper scripts — so launching from the Dock, the file manager, a terminal or another app behaves identically.
- Desktop entries and icons are refreshed by the app at every session start (`patchApplicationLaunchers`); double-clicking a `.deb` is handled by the LinuxHub installer, which refreshes launchers immediately afterwards.

### Architecture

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

## Performance

**Device: RMX3357 (Dimensity / Mali-G77).** Same phone, same Ubuntu 24.04 rootfs, same scripts, **Husk 0.0.58**, PRoot and proot-distro run round-robin for 3 rounds, median reported (2026-12-31, 21:13 round):

| Workload | Husk 0.0.58 | PRoot | proot-distro | Husk vs PRoot |
|---|---:|---:|---:|---:|
| `stat` × 20,000 | 106 ms | 3,190 ms | 3,223 ms | **30.1×** |
| `open` + `close` × 20,000 | 391 ms | 8,499 ms | 8,667 ms | **21.7×** |
| `find /usr` | 209 ms | 5,529 ms | 6,529 ms | **26.5×** |
| `tar` `/usr/share/doc` | 174 ms | 2,777 ms | 2,958 ms | **16.0×** |
| `grep -r` header tree | 153 ms | 1,818 ms | 1,976 ms | **11.9×** |
| `git clone` + `status` | 409 ms | 4,134 ms | 3,489 ms | **10.1×** |
| `make -j4`, 200 link targets | 3,829 ms | 14,973 ms | 13,946 ms | **3.9×** |
| fork+exec × 100 | 150 ms | 586 ms | 600 ms | **3.9×** |
| Sequential 256 MB write | 1,140 ms | 1,255 ms | 1,213 ms | **1.1×** |

The more path- and syscall-heavy the workload, the wider the gap; large sequential I/O is a wash. This round Husk is also faster on fork/exec loops (3.9×; 0.0.57 cut the per-exec fixed cost — same-machine A/B 4.36→2.98 ms/exec — and 0.0.58 keeps it). Per-call cost under Husk 0.0.58 (`stat` 2.51 µs, `open` + `close` 3.69 µs), cold start, `apt-get update` and the full methodology live in the Husk repository's [`docs/BENCHMARKS.md`](https://github.com/xishanp/Husk/blob/main/docs/BENCHMARKS.md).

> Methodology: only same-round numbers are compared; the 0.0.56 / 0.0.57 rounds are retired. This is a single round-robin round (median of 3). husk58 rep 1 had outliers (`find` 943 ms, `grep` 1,442 ms, `git clone` 1,796 ms, `apt-get update` 22,985 ms); medians are used and the raw logs are kept. 0.0.59 only adds the /proc observability surface for the system monitor; 0.0.60 / 0.0.61 add the per-chip GPU environment patch, the rtnetlink interface-flags fix, the Deepin package-name shim and the host-side compatibility layer, and 0.0.62 makes the Husk loader resolve ELF DT_RUNPATH itself (one extra path lookup at library load time); none changes the path-layer hot path, so the same 0.0.58 measured baseline applies.

## GPU compatibility

| Platform | Render chain | Strategy |
| --- | --- | --- |
| MediaTek Mali | Mesa Zink + PanVK | `Mali → Zink → PanVK → kbase` |
| Qualcomm Adreno | Mesa Zink + Turnip | `Adreno → Zink → Turnip → KGSL` |
| Presentation | HuskWD | both chains go directly to Android SurfaceFlinger |
| Session | Shared | one GNOME, Wayland, input and launch path |

- Both MediaTek and Qualcomm local-GPU routes are supported; MediaTek has the broader multi-generation coverage.
- The two chains diverge only at the GPU driver, Vulkan ICD and device-node layer; apps never need to know whether they run on MediaTek or Qualcomm.
- GPU failures fall back explicitly; software rendering is never presented as hardware acceleration.
- Mesa 27 fixes the Qualcomm AArch64 CPU capability read bug, the SVE illegal-instruction `SIGILL` and the first-frame timeout.
- Chromium-based apps currently run with `--disable-gpu` (no ANGLE path, SwiftShader software rasterisation). **Zink working does not mean browser GPU acceleration works.**

### Dimensity Mali driver selection (automatic in the Husk runtime)

Dimensity GPU capability is routed by **Mali architecture (arch)**, not by SoC model. The probe selects it automatically after installation:

| GPU architecture | Example | Driver | Real-device status |
| --- | --- | --- | --- |
| v6 / v7 | Helio P60/P30, Helio G70/G80/G85 | Legacy driver | No successful real-device sample yet |
| v9 | G77 MC9 (Dimensity 700 series) | Legacy driver | ✅ Verified on a real device |
| v10 | G610 (Dimensity 8200) | Universal new driver | ✅ Verified on a real device |
| v10 | G710 (Dimensity 9000S user feedback) | Universal new driver | ✅ Short-video platform user feedback says it runs; raw logs not archived |
| v11 | G615 (Dimensity 8300 family) | Universal new driver | ✅ Verified on a real device |
| v11 | G715 (Dimensity 9200 user feedback) | Universal new driver | ✅ Short-video platform user feedback says it runs; raw logs not archived |
| v12 | G720 MC12 (Dimensity 9300 / 9300+ / 9400E) | Universal new driver | ✅ Whole family confirmed on real devices |
| v13 | G925 MC12 (Dimensity 9400 / 9500S) | Universal new driver | ✅ Whole family confirmed on real devices |
| v14 | G1-Ultra (Dimensity 9500 / 9500 Pro user feedback) | Universal new driver | ✅ Short-video platform user feedback says it runs; raw logs not archived |

Driver routing reads `RAW_GPU_ID` through kbase:

```text
husk-gpu-probe libvulkan_panfrost_newgen.so
→ status=ok arch=12 source=kbase authority=authoritative_arch scope=arch gpu_id=0x00000000c8700010 backend=CSF uapi=1.30 vk=skipped
```

`arch` follows Mesa's `pan_arch()` rule (modern Mali: `(gpu_id >> 28) & 0xf`, with the Midgard special case); it never guesses from `deviceName` or a SoC list. **The universal driver is Mali's default path; only an authoritative kbase `arch <= 9` selects the legacy driver.** `authority=authoritative_arch` is authoritative for arch only, not proof that Vulkan / EGL / Mutter work. For `arch >= 10`, a diagnostic `husk-gpu-probe --vk ...` may run, but it never silently swaps back to the legacy driver. When `GET_GPUPROPS` is unavailable, `deviceName` is recorded only as `source=vk_name / authority=fallback_name` diagnostic and never participates in ICD selection.

| Probe result | Driver | Notes |
| --- | --- | --- |
| `arch >= 10` | Universal new driver (Mesa 26.3.1, v6–v14, including `G925-Immortalis`) | Default new path; local presentation uses the host linear AHB ring; `--vk` only logs a diagnostic |
| `arch <= 9` with `authority=authoritative_arch` | Legacy driver (FristOneRR 1.2.0) | Legacy only on an explicit old arch; local presentation keeps the original direct path |
| Probe missing / failed / kbase unavailable / `arch=-1` / missing runtime libs / no Vulkan device | Universal new driver (default) | Never guesses from `deviceName`; the reason is written to `doro-gpu-selection.log` |

- Built-in universal PanVK is Mesa 26.3.1 (`panvk-kbase-v26.3.1`, glibc aarch64, including `G925-Immortalis`, xcb/xlib/wayland WSI), covering Mali arch v6–v14.
- The legacy driver only reaches v13 through model-name matching: it has no `G925` entry and mistakes G925 for `G725`; only the new driver reports the real name.
- For authoritative Mali `arch >= 10`, the local presenter reuses the remote-presenter AHB ring: the guest renders into host-owned linear buffers, the host locks and cache-syncs them, uploads through GLES (direct stride upload in GLES3, row packing fallback in GLES2), and publishes with `eglSwapBuffers`. Settings still control desktop resolution and `desktopFps`; Qualcomm, legacy v9 Mali and the remote encoder ES2 path are unchanged.
- Legacy routing also adds `PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1` and `MESA_VK_IGNORE_CONFORMANCE_WARNING=1` (same as upstream panvk CI). SoC whitelists are not used because the same chip in different models or kernels can land on different arch values.
- A fresh initialisation test on 2026-12-14 (RMX3357 / MT6893 / Mali-G77) reported `arch=9`; WD's first attach logged `hostPresentNewgen=false authority=authoritative_arch waitedForProbe=true`, final selection was `icd=husk_panvk_guest.json reason=kbase_oldgen` with backend `direct`, and GNOME reached the desktop.
- On 2026-12-14, users confirmed both the whole v12 and v13 families end to end; the 9500S driver probe reports 41 pass / 0 fail. On 2026-12-28, short-video platform user feedback reported that Dimensity 9000S (Mali-G710 / v10), Dimensity 9200 (Mali-G715 / v11) and Dimensity 9500 (Mali v14 / v14) work; raw six-stage logs are not archived. Earlier v12 window exit-139 and white-scanline reports are no longer blockers.
- Probe output is written to `/tmp/doro-gpu-probe.log`, Vulkan diagnostics to `/tmp/doro-gpu-vk-probe.log`, and the final selection to `/tmp/doro-gpu-selection.log`, recording `reason / vk_rc / vk_reason / dep`. Diagnostic reasons include `kbase_newgen_vk_enumerated`, `newgen_vk_unavailable_default_newgen`, `not_authoritative_kbase_default_newgen` and `missing_newgen_runtime_libs_default_newgen`; none silently downgrades the universal driver. Universal ICD dependencies (`libSPIRV-Tools.so`, Wayland 1.24 and libxcb 1.17 libraries) ship with the assets.

**Reference devices (all confirmed by real-device tests or user feedback to start GNOME 46 + Wayland):** RMX3357 (Dimensity / Mali-G77, kernel 4.19, 4 KiB pages), PLE110 (SM8735 / Android 16), iQOO Neo 11 (Snapdragon 8 Elite / Oryon 1, Adreno 830v1, kernel 6.6.127-android15, f2fs, 3168×1440, 4 KiB pages, 12 GB / 512 GB), vivo S20 (V2429A / Snapdragon 7 Gen 3, Adreno, Android 16, 12 GB / 512 GB), plus user devices on Dimensity 8200 (G610 / v10), the Dimensity 8300 family (G615 / v11), the v12 family (G720 MC12) and the v13 family (G925 MC12), and short-video platform user feedback for Dimensity 9000S (G710 / v10), Dimensity 9200 (G715 / v11) and Dimensity 9500 (Mali v14 / v14). Page size is a vendor kernel build option (`CONFIG_ARM64_PAGE_SHIFT`), not a SoC property; 16 KiB / 64 KiB devices remain device-dependent.

## Initialisation, upgrades and system integration

- Graphical setup for permissions, Linux user name and password; container creation starts only after the device environment check passes.
- Six checklist items (system image unpack / desktop environment and apps / login account / CodeBuddy Code CLI / admin rights / GPU path), each showing done, failed, timed out or why; the unpack item reports "unpacked N% · M s elapsed" live.
- Overall timeout plus a "no output for too long" process watchdog; cancelled or failed installs leave a recoverable state.
- First initialisation needs about 6 GB free (≈1.55 GB image carried by the APK + ≈4.3 GB unpacked; wiping an old container frees the previous rootfs first).
- APK in-place installs keep the rootfs, home directories and existing configuration; runtime assets refresh by loader SHA-256 and asset revision without re-initialisation.
- APK overwrites also apply a **container delta asset update**: the manifest hash drives only the added / updated / removed entries, without re-unpacking the whole image or re-initialising the rootfs; the completion page shows the number of added, updated and removed entries.
- First initialisation still unpacks the whole image. The cache warm-up marker is keyed by `ASSET_REVISION`, so a new Husk loader generation goes through the cold-cache first-start notice again.
- Symlinks, SUID / SGID and the merged `/usr` are prebuilt in the image; initialisation no longer fixes permissions on the fly.
- **Upgrading from 1.2.0 / Myth-Prometheus (201) requires uninstalling first.** That generation predates the formal release signing key (introduced at `c8624295`), so it is outside the current signing chain and the system rejects an overwrite (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Uninstalling wipes container data.
- **Do not re-sign the APK.** Re-signing or repacking with MT Manager / APK Editor can rewrite bundled assets; initialisation then reports `内置资源校验失败：<asset>（期望 …，实际 …）`. That is the integrity check catching a modified package, not a bug.

### Network, storage and installation

| Stage | Implementation |
| --- | --- |
| Network | Android interfaces reach the userland through the Husk network bridge; guest and host share one network namespace, so `127.0.0.1` is the same loopback |
| Home directories | Standard XDG Downloads / Documents / Pictures / Music / Videos; the GTK file manager shows localised names |
| Android shared storage | `/storage/emulated/0` is bound into the userland; `/sdcard` and `/sdcard/Download` work inside Ubuntu, with lexical `..` folding inside the tree and rejection when leaving it |
| File exchange | Android downloads open directly in the Linux file manager; Linux downloads and generated files return through `/sdcard` |
| HTTPS / DNS | `openssl` and `ca-certificates` ship with the image; static programs get trust anchors injected at the exec layer; `/etc/hosts`, hostname and `localhost` resolution are fixed |
| APT / `.deb` | APT sources are pinned to Ubuntu 24.04 `noble`; `.deb` files open with the LinuxHub installer, which checks ARM64, package name, version and system `apt-get` before install |
| Post-install | The installer refreshes launchers and MIME associations (no APT `Post-Invoke` hook); GPU flags are injected by the session |
| APK upgrade migration | New or updated vendor apps are installed by content fingerprint; missing or changed assets are verified and repaired, and later starts do not repeat a completed full verification |

`doro-fetch` is not a downloader — it is the system-info welcome card in the terminal. This release fits it to narrow phone screens with a two-block layout and adds a plain-text fallback when fastfetch is unavailable.

## Stability fixes

- Missing Qualcomm vendor GIDs are added to `/etc/group`; the long `groups: cannot find name` spew after `su` is gone.
- First-frame timeout and invisible GNOME windows fixed; empty frames after a window disappears or resizes (black screen) fixed.
- Ghosting from stale cursor damage fixed; residual processes after the desktop stops fixed.
- The init watchdog's "last activity" timestamp fixed; app launch environment and shared-library conflicts fixed.
- The Rust `linuxhub-sessiond` owns the launch plan, environment checks, helper orchestration and session restarts.
- Release builds hard-verify the bundled loader and runtime assets so an old build cannot be shipped by accident.
- The global 32/16 client-area alignment added on 2026-12-13 remains reverted so it cannot alter `exact / custom / scaled` desktop dimensions for Qualcomm or MediaTek.

## Platform boundaries and compatibility

> [!IMPORTANT]
> **The Android non-root app-sandbox ceiling (one root cause):** the host exposes only restricted Android APIs to ordinary apps; it does not expose `MediaCodec / Codec2 / V4L2` hardware-decoding nodes to the Linux userland, does not guarantee user namespaces, and enforces seccomp / SELinux constraints. **4K hardware decoding, browser DRM/GPU acceleration, Chromium's built-in sandbox and static glibc** are therefore different symptoms of the same platform permission gap, not separate LinuxHub bugs. Every Linux-container approach at the same privilege level hits the same wall. The current no-root, no-vendor-privilege path has reached its practical ceiling; going further requires root, vendor privileges or an Android-side dedicated hardware bridge.

- **No user namespace** → Chromium-based apps must use `--no-sandbox`. Not "temporarily disabled": the kernel here does not support it.
- **glibc static programs cannot run on Android.** This device's seccomp blocks `rseq`(293) / `set_robust_list`(99) / `get_robust_list`(100) / `open_by_handle_at`(265) / `kcmp`(272) / `clone3`(435) / `futex_waitv`(449) / `io_uring_setup`(425), and glibc calls the first two at startup → `rc=159`. Dynamic programs survive because the libc patch bypasses those two calls inside the library; static ones have no such layer. **Static binaries must be musl / Rust** (since 0.0.65 these `PT_INTERP`-less static ELFs get path translation from the on-demand ptrace layer described above).
- **Not a security sandbox.** The path layer guarantees a self-consistent world for the program, not that untrusted code cannot reach the host. Use real virtualisation for that.
- Mounts performed by another process are not observed immediately.

| Item | Notes |
| --- | --- |
| Android | API 28 / Android 9 and above |
| CPU | ARM64 / aarch64 only; the Husk loader supports no other ABI |
| Root / bootloader | No root, no unlocked bootloader, no Magisk |
| Husk directory permissions | The app-private directory must be writable and executable; `noexec` or missing permissions prevent startup |
| Husk seccomp / SELinux | The vendor `untrusted_app` policy must allow `execve`, `clone` and `open*` to reach the kernel |
| Husk kernel reference | Android 13 / kernel 4.19 / 4 KiB pages verified; 16 KiB and 64 KiB pages depend on the device (not verified) |
| Desktop | Official GNOME Shell 46 / Mutter 46 / Wayland |
| GPU | Adreno and Mali chains; status and evidence are in [GPU compatibility](#gpu-compatibility) and the [GPU compatibility matrix](docs/gpu-compat-matrix.md) |
| Run Android apps as GNOME window views (Shizuku) | Requires Shizuku installed and authorised; no vendor freeform feature is needed |
| Standalone app mode (Beta) | Choose one Linux app and launch a minimal Mutter session as its own Android task |
| Stage Manager (Beta) | GNOME Shell 46 extension; entry point is the desktop Control Center, while the Lab page only explains it |
| Dynamic Island (Beta) | Public Android Live Updates / promoted ongoing; vivo / iQOO use the private atomic island, with ordinary-notification fallback |
| Remote desktop | USB or same LAN; requires a browser with WebCodecs (Chrome / Edge 109+) |
| Storage | App-private rootfs plus Android shared storage binding |

## Version and release

- Display name `LinuxHub`; desktop family `Myth`; version name `Myth-Hebe`
- Package `com.linuxhub.myth`, versionCode `212`, ARM64 only
- APK Signature Scheme v3, installer size 1,912,636,817 bytes (about 1.78 GiB)
- APK SHA-256: 71a3fa2feb804c8bf3744491dedfcb0b9028830fa872e1d9f2419cec32604b46
- Distributed directly through GitHub Releases, not on Google Play

```text
Husk runtime         0.0.65 (asset revision husk-runtime-0.0.65-20270102-r241)
Husk loader SHA-256  22f0645da7c67b1a84d33608a96b9ef1aa121e1557ee75da95efce396cd86695
                     identical to assets/husk/arm64-v8a/libld.so inside the APK
Husk libc   SHA-256  cf5c65f0823b33a62d332830f410df62b6574c4f052211a6af4e5b8e33509b4e
                     identical to assets/husk/arm64-v8a/libc.so.6 inside the APK
```

> Shipping baseline: rootfs baseline 0.0.45; APK runtime overlay upgrades it to 0.0.65. The bundled rootfs has been rebaked so the compatibility shims, Qt dependency packages, APT pins/holds and the default dock entry for Software are baked into the image; its runtime-identity still records the 0.0.45 base. Existing containers are not re-extracted; the container-assets delta and APK startup migration bring them to the same state.

Runtime asset correspondence is authoritative in `SHA256SUMS` on [Husk Releases](https://github.com/xishanp/Husk/releases/tag/v0.0.65).

## More documentation

- [Architecture](ARCHITECTURE.md)
- [Agent entry point](AGENTS.md)
- [AI project index](AI_INDEX.md)
- [llms.txt (AI documentation entry)](llms.txt)
- [Confirmed-device registry and submission guide](docs/device-reports/README.md)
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
  <strong>LinuxHub · Myth-Hebe</strong><br>
  <sub>A native GNOME desktop edition of Ubuntu on Android ARM64.</sub>
</p>
