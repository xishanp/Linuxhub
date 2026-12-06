<h1 align="center">LinuxHub</h1>

<p align="center">
  <strong>Run a complete Ubuntu GNOME workstation on an Android ARM64 phone.</strong>
</p>

<p align="center">
  Ubuntu 24.04.4 · GNOME 46 · Husk · HuskWD · Adreno / Mali · USB / LAN remote desktop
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
  <a href="https://github.com/xishanp/Linuxhub/releases/tag/myth-zeus"><img alt="Release: Myth-Zeus" src="https://img.shields.io/badge/release-Myth--Zeus-7C3AED?style=flat-square"></a>
  <img alt="versionCode 202" src="https://img.shields.io/badge/versionCode-202-2563EB?style=flat-square">
  <img alt="package com.linuxhub.myth" src="https://img.shields.io/badge/package-com.linuxhub.myth-0F766E?style=flat-square">
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img alt="ARM64" src="https://img.shields.io/badge/Architecture-ARM64-334155?style=flat-square">
</p>

<p align="center">
  <img alt="Ubuntu 24.04.4" src="https://img.shields.io/badge/Ubuntu-24.04.4-E95420?style=flat-square&logo=ubuntu&logoColor=white">
  <img alt="GNOME 46" src="https://img.shields.io/badge/Desktop-GNOME%2046-4A86CF?style=flat-square&logo=gnome&logoColor=white">
  <img alt="Husk + HuskWD" src="https://img.shields.io/badge/Runtime-Husk%20%2B%20HuskWD-6B7280?style=flat-square">
  <img alt="Adreno / Mali GPU" src="https://img.shields.io/badge/GPU-Adreno%20%2F%20Mali-7C3AED?style=flat-square">
  <img alt="USB / LAN remote desktop" src="https://img.shields.io/badge/Remote-USB%20%2F%20LAN-0F766E?style=flat-square">
  <img alt="GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-2563EB?style=flat-square">
</p>

<p align="center">
  <sub>No Root · Husk native userland · Android local execution · Official GNOME desktop</sub>
</p>

<p align="center">
  <img src="assets/screenshots/screenshot.jpg" alt="LinuxHub 2.0 running Ubuntu 24.04 GNOME 46 on an Android phone" width="100%">
</p>

---

## LinuxHub 2.0 · Myth-Zeus

> **Run a complete Ubuntu GNOME desktop natively on an Android ARM64 phone, with dual-vendor GPU support, the Husk userland, direct Wayland presentation, hardware bridges, USB / LAN remote desktop and offline initialization.**

LinuxHub 2.0 is the production release for Android ARM64 devices. The desktop, applications, terminal and files run locally on the phone, directly on the Android kernel. Remote desktop is an optional capability.

> Reading this repository with an agent? Start with [`AGENTS.md`](AGENTS.md) — positioning, red lines, repository map and reading order live there.

| Release | Value |
| --- | --- |
| Desktop family | `Myth` |
| Version | `Myth-Zeus` |
| Display name | `LinuxHub` |
| applicationId | `com.linuxhub.myth` |
| versionCode | `202` |
| System | Android 9 / API 28 or newer |
| Architecture | ARM64 |
| Desktop | Official GNOME Shell 46 / Mutter 46 / Wayland |
| Runtime | Husk 0.0.40 + Ubuntu 24.04.4 ARM64 + HuskWD |
| GPU | Qualcomm Adreno Zink / Turnip; MediaTek Mali Zink / PanVK |
| Distribution | [GitHub Releases](https://github.com/xishanp/Linuxhub/releases/tag/myth-zeus) |

### Performance

Same phone, same rootfs and same app sandbox. Three runners were rotated for five rounds; the table shows medians:

| Workload | Husk | PRoot | Husk vs PRoot |
|---|---:|---:|---:|
| `stat` × 20,000 | 650 ms | 3,734 ms | **5.7×** |
| `open` + `close` × 20,000 | 1,252 ms | 8,481 ms | **6.8×** |
| `make -j4`, 200 link targets | 5,194 ms | 24,182 ms | **4.7×** |
| Sequential write, 256 MB | 1,294 ms | 1,321 ms | **1.0×** |

The gap grows with path and syscall density; large sequential I/O is effectively unchanged.

## 1. Complete Ubuntu GNOME desktop

- Ubuntu 24.04.4 ARM64.
- Official GNOME Shell 46, Mutter 46 and the Wayland compositor.
- Runs locally on Android through the Husk native userland, without PRoot and without a virtual machine.
- Full Chinese locale, Yaru theme, Ubuntu Dock, desktop icons and window management.
- Nautilus, GNOME Settings, Terminal, Text Editor and screenshot tools.
- Multiple windows, workspaces, application grid, desktop icons, drag and drop, bidirectional clipboard and back gestures.
- Multi-tab terminal; tap anywhere in the terminal to open the keyboard, with the tab strip following the active window.
- File transfer with dual Android / Linux panes, multi-select, copy, move, parent directory, forward / back, new folder and refresh.
- The system layer ships as one 1.4 GB image inside the APK (Ubuntu 24.04 + GNOME 46 + 37 desktop applications + both GPU driver stacks). First initialization unpacks it once and runs no `dpkg` at all; a full fresh initialization takes 132 seconds on the MediaTek test device.

## 2. Husk and the bridge layer

LinuxHub is not a terminal with a desktop skin. The missing pieces between Android and the glibc Ubuntu userland are supplied by Husk, HuskWD and the session bridge layer.

### 2.1 Husk native userland

- No PRoot `ptrace` syscall interception.
- No second kernel; Android remains the only kernel on the device.
- No root, bootloader unlock, Magisk or system-partition write required.
- The Husk loader establishes the guest root view and starts the Ubuntu glibc dynamic loader.
- The guest reads its own `/etc/ld.so.cache` instead of the Android host cache.
- Synthetic `/proc/version` and `/proc/sys/kernel/osrelease` views keep `stat()` / `statx()` consistent with file reads.
- Guest user, group and process identity views are provided; `su` only allows a desktop user to switch to guest root, not system root.

### 2.2 Wayland / HuskWD presentation

- GNOME Shell, Mutter and Linux applications use Wayland.
- HuskWD handles the Wayland protocol, window lifecycle, buffer import, input, clipboard and presentation.
- Frames go directly to Android SurfaceFlinger, without X11 forwarding or remote encoding.
- Xwayland exists only for compatibility applications that still need X11; it is not the main desktop path.
- Window move, resize, stacking, workspace switching and desktop back gestures are supported.
- First-frame visibility, Surface resize and the empty-frame case after a window disappears are handled by the presentation chain.

### 2.3 GNOME session and D-Bus

- A dedicated LinuxHub GNOME session mode.
- Private session D-Bus and system D-Bus.
- The production package and the legacy test package use different session buses to avoid abstract-socket collisions.
- GNOME 46 startup, session mode and first-frame detection are aligned.
- DING desktop icons, clipboard and file drag-and-drop compatibility are fixed.
- Stop, restart and failure-log collection are supported.

### 2.4 Application launch and desktop entries

- Renderers are no longer selected by each application: the session writes the GPU environment into the whole process tree
  (`etc/husk/gpu-env` → `DORO_GPU_RUNTIME=1`), and desktop applications inherit it.
- `doro-gpu-run` remains as the entry name but only passes through: `exec "$@"` when `DORO_GPU_RUNTIME=1`.
- Drivers are matched by SoC (Qualcomm → Zink / Turnip, MediaTek → Zink / PanVK); failure falls back explicitly rather than pretending hardware acceleration exists.
- Desktop entries and icons are refreshed by the app at every session start (`patchApplicationLaunchers`).
- Double-clicking a `.deb` is handled by the LinuxHub installer, which refreshes launchers immediately after installation.

### 2.5 Input and display bridge

- Touch, touchpad, mouse, wheel, hardware keyboard and on-screen keyboard enter the desktop session through one path.
- One finger moves the pointer; tap, long press and drag map to mouse buttons.
- Pointer capture, stylus-as-mouse, direct touch and simulated touch are supported.
- Native, scaled, exact and custom resolutions are supported.
- Nearest-neighbor and bilinear filtering, plus compressed display while the keyboard is open.
- Clipboard is synchronized bidirectionally between Android and the Wayland desktop.
- Residual processes are cleaned up when the desktop session stops; a running process is not treated as a working desktop.

### 2.6 Hardware bridges

- Camera: Camera2 NDK → V4L2 / camera endpoint.
- Microphone: AAudio capture → PulseAudio / PipeWire.
- Audio output: AAudio output → PulseAudio / PipeWire.
- Sensors: Android SensorManager → IIO views.
- Location: Android LocationManager → gpsd / location endpoint.
- Video: MediaCodec decode / encode endpoints for desktop applications and remote desktop.
- Battery and storage: Android system services → desktop status and file views.
- All hardware bridges run under LinuxHub's application UID and use only granted permissions; they are not a privilege-escalation channel.

## 3. Download, networking, and package installation

This release completes the chain from “download to disk” to “find it, open it and install it”.

| Stage | Implementation |
| --- | --- |
| Network | Android network interfaces enter the Linux userland through the Husk network bridge |
| User directories | Standard XDG Downloads, Documents, Pictures, Music and Videos directories |
| Localized names | GTK file managers show Chinese directory names |
| Android shared storage | `/storage/emulated/0` is bound into the userland |
| Path compatibility | `/sdcard` and `/sdcard/Download` are reachable from Ubuntu |
| Android → Linux | Android downloads open directly in the Linux file manager |
| Linux → Android | Linux downloads and generated files return through `/sdcard` |
| HTTPS | `openssl` and `ca-certificates` ship with the package; the CA trust store is generated automatically |
| Name resolution | `/etc/hosts`, hostname and `localhost` resolution are fixed |
| APT source | Pinned to Ubuntu 24.04 `noble` to avoid cross-distribution contamination |
| `.deb` installation | Associated with the LinuxHub package installer |
| Install validation | ARM64, package name, version and system `apt-get` are checked before installation |
| Post-install | The installer refreshes launchers once after `.deb` installation; no APT `Post-Invoke` hook |
| Third-party apps | MIME associations are added; GPU parameters are injected by the session |
| APK upgrade migration | Content fingerprints add new or updated vendor applications |
| Self-repair | Initialization, upgrades and missing-asset recovery verify content fingerprints and fill in required assets |
| Repeat-check control | Later desktop starts do not rerun a completed full validation |

`doro-fetch` is not a downloader; it is the terminal system-information card. This release uses a two-stage layout for narrow phone screens and adds a plain-text fastfetch fallback.

## 4. Dual-vendor GPU

| Platform | Application rendering path | This release |
| --- | --- | --- |
| Qualcomm Adreno | Mesa Zink + Turnip | `Adreno → Zink → Turnip → KGSL` |
| MediaTek Mali | Mesa Zink + PanVK | `Mali → Zink → PanVK → kbase` |
| Presentation | HuskWD | Both paths connect directly to Android SurfaceFlinger |
| Session | Shared | One GNOME, Wayland, input and desktop launch stack |

- The two paths differ only in GPU drivers, Vulkan ICDs and device nodes.
- Applications do not need to know whether the phone is Qualcomm or MediaTek.
- GPU failure falls back explicitly; software rendering is never presented as hardware acceleration.
- Mesa 27 fixes Qualcomm AArch64 CPU feature detection, SVE `SIGILL` and first-frame timeout issues.

## 5. USB and LAN remote desktop

- A computer connects to the phone desktop through a browser, with no client installation.
- USB port forwarding and same-LAN access are supported.
- HTTPS, a self-signed certificate and a six-digit pairing code are supported.
- One-command connection helpers are provided for macOS and Windows.
- Desktop frames enter a MediaCodec Surface and are encoded as hardware H.264.
- The browser decodes with WebCodecs.
- Keyboard, mouse, touch, wheel and dynamic frame size are supported.
- Bitrate adapts to latency and queue backlog.
- Stale frames are dropped and keyframes requested when the queue is congested.
- `drop-input-frames` reduces input backlog latency.
- The local desktop does not depend on remote service; closing remote leaves the native session running.

## 6. Initialization and overwrite upgrades

- Graphical setup for permissions, Linux username and password.
- Five setup steps (image unpack, desktop, account, admin rights, GPU path) with completed, failed, timed-out and diagnostic states; the unpack step shows `unpacked N% · Ms elapsed` live.
- Total timeout and a no-output process watchdog.
- Recoverable state after cancellation or failure.
- APK overwrite upgrades preserve rootfs, home directory and existing configuration.
- The system layer only changes with the image: a new APK content version unpacks the image again instead of installing packages one by one.
- Runtime resources refresh by APK content version without requiring reinitialization.
- Symlinks, SUID / SGID and merged `/usr` are baked into the image, so initialization no longer repairs them in place.
- Obsolete components from older releases are removed.
- About 6 GB of free space is required (1.4 GB image plus ~4.1 GB after unpacking).

## 7. Android control center and interface

- New LinuxHub home dashboard.
- Shows Ubuntu version, user, device, architecture and GPU path.
- Live memory, storage, network and desktop status.
- Desktop resolution, uptime and remote connection count.
- Direct access to Terminal, Desktop, File Transfer, USB Remote, LAN Remote and About.
- Liquid-glass visuals, local glass toolbars and a transparent LinuxHub mark.
- The desktop service uses a foreground notification with an immediate force-stop action.
- Picture-in-picture, fullscreen, orientation and display-cutout support.
- Keep-awake support.
- Android user activity is refreshed every 120 seconds to avoid automatic screen-off during long downloads or builds.

## 8. Input and display settings

- Native, scaled, exact and custom desktop resolutions.
- Nearest-neighbor and bilinear filtering.
- Compressed display while the keyboard is open.
- Touchpad, simulated touch and direct touch.
- Pointer speed, pointer capture and capture-direction transforms.
- Stylus as mouse.
- Hardware keyboard, scancode, DeX Meta key and character input.
- Clipboard synchronization.
- Configurable swipe-up, swipe-down and Back actions.

## 9. Stability fixes

- Missing Qualcomm vendor GID names are filled in `/etc/group`.
- The long `groups: cannot find name` error after `su` is fixed.
- First-frame timeout and invisible GNOME windows are fixed.
- The black screen caused by submitting only an empty frame after a window disappears or resizes is fixed.
- Cursor trails caused by old cursor rectangles not entering damage are fixed.
- Residual processes after desktop stop are cleaned up.
- The initialization watchdog's “last activity” timestamp is fixed.
- Application launch environments and shared-library conflicts are fixed.
- Rust `linuxhub-sessiond` handles launch plans, environment checks, helper orchestration and session restart.
- Release builds verify the bundled loader and runtime assets to prevent shipping old binaries.

## 10. Version and release

- Display name: `LinuxHub`
- GNOME desktop family: `Myth`
- Version: `Myth-Zeus`
- Package: `com.linuxhub.myth`
- versionCode: `202`
- ARM64 only
- APK Signature Scheme v3
- APK size: about 1.8 GB
- Distributed through GitHub Releases, not Google Play

Current release file: `LinuxHub-Myth-Zeus.apk`

```text
APK SHA-256: 914be019b60d7f0a77523e09f300b5262b85df296427bf0897365e88e66e594b（GitHub Releases 现有包）
Certificate SHA-256: c3e84fdc41925dfedaeea114bb9e3acea7205dae45b02428d06696d1fa90fbe4
Husk loader SHA-256: 553be72ae841854ceefd5dff8058cc7b0cc285d4d791fba445400343703a2f31（0.0.40 出厂，与仓库资产 libld.so 同值）
```

## Architecture

```mermaid
flowchart TB
    Android[Android control center / input / audio / storage]
    Surface[Android SurfaceFlinger]
    Husk[Husk native glibc userland]
    Ubuntu[Ubuntu 24.04.4 ARM64]
    GNOME[GNOME Shell 46 / Mutter 46 Wayland]
    Apps[Linux applications]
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
2. Install it and grant the requested file, notification, camera and location permissions.
3. Create the Ubuntu username and password.
4. Keep LinuxHub in the foreground and wait for offline initialization.
5. Open GNOME, the terminal or file transfer from the home screen.
6. Enable USB or LAN remote desktop only when needed.

> [!NOTE]
> First initialization expands Ubuntu, GNOME and desktop applications. Time depends on device storage and CPU. Reserve at least 6 GB of free space.

## Compatibility

| Item | Notes |
| --- | --- |
| Android | API 28 / Android 9 or newer |
| CPU | ARM64 / aarch64; the Husk loader supports this ABI only |
| Root / bootloader | No root, no bootloader unlock and no Magisk required |
| Husk directory permissions | The application-private directory must be writable and executable; `noexec` or missing permissions prevent startup |
| Husk seccomp / SELinux | The vendor `untrusted_app` policy must allow `execve`, `clone` and `open*` to reach the kernel |
| Husk kernel reference | Android 13 / kernel 4.19.191 / 4 KiB pages; 16 KiB and 64 KiB pages depend on real-device compatibility |
| Desktop | Official GNOME Shell 46 / Mutter 46 / Wayland |
| GPU | Adreno or Mali; explicit llvmpipe fallback on failure |
| Remote desktop | USB or the same LAN |
| Browser | Chrome / Edge 109+ or another WebCodecs-capable browser |
| Storage | Private application rootfs + Android shared-storage binding |

## Current scope

- The local desktop runs natively; it is not remote streaming. Remote desktop is an optional entry point.
- The main desktop path is Wayland + HuskWD; Xwayland serves compatibility applications only.
- No root, bootloader unlock or virtual machine is required.
- Both GPU vendors share one desktop and presentation interface.
- Hardware access uses only permissions granted to LinuxHub by Android.

## More documentation

- [Architecture](ARCHITECTURE.md)
- [Offline assets](OFFLINE_ASSETS.md)
- [Changelog](CHANGELOG.md)
- [Contributing](CONTRIBUTING.md)
- [Security](SECURITY.md)
- [Third-party acknowledgements](ACKNOWLEDGEMENTS.md)

## License

LinuxHub is released under the [GNU General Public License v3.0](LICENSE).

Ubuntu, GNOME, Mutter, Husk, HuskWD, Mesa, PanVK, PipeWire, WirePlumber and other components retain their original licenses and copyright notices. See [ACKNOWLEDGEMENTS.md](ACKNOWLEDGEMENTS.md) for details.

---

<p align="center">
  <strong>LinuxHub · Myth-Zeus</strong><br>
  <sub>A native Ubuntu GNOME desktop on Android ARM64.</sub>
</p>
