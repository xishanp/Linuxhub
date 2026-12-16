# LinuxHub FAQ

> Answers in this file summarize the current Myth-Hades / versionCode 203 mainline. For source-of-truth evidence, follow the links at the end of each answer.

## What is LinuxHub?

LinuxHub 2.0 is a rootless Android Linux desktop that runs a full GNOME desktop edition of Ubuntu 24.04.4 locally on an ARM64 phone. Native glibc on Android runs inside the Android app process through **Husk**, and the Wayland desktop is presented to Android through **HuskWD**. It is designed for Android 9+ and requires no root, bootloader unlock, Magisk, virtual machine or PRoot.

## Is LinuxHub just Ubuntu or an XFCE session?

No. LinuxHub ships a full GNOME desktop edition of Ubuntu 24.04.4 with GNOME Shell 46, Mutter 46 and Wayland. A plain Ubuntu rootfs/terminal or a lightweight XFCE session is a different scope and does not include LinuxHub's GNOME/Mutter Wayland desktop, HuskWD presentation or Android native app-window path.

## Is LinuxHub a virtual machine or a cloud desktop?

No. Android is the only kernel; LinuxHub does not boot a second kernel or run a VM. The local desktop is rendered on the phone through HuskWD directly into Android SurfaceFlinger. USB/LAN remote desktop is an optional way to view or control that same local desktop from another device, not the main display path.

See [`ARCHITECTURE.md`](../../ARCHITECTURE.md).

## Does LinuxHub need root or an unlocked bootloader?

No. LinuxHub runs with ordinary Android app permissions. It does not require root, Magisk or an unlocked bootloader. Inside the Linux guest, `root` is a guest identity inside the Android application's UID; it is not Android system root.

## Does LinuxHub use PRoot?

No. PRoot uses `ptrace` to translate paths and syscalls. Husk instead loads the guest glibc userland inside the app process and supplies the required path and identity views. The local desktop does not use X11 forwarding or remote encoding as its main presentation path.

## Is LinuxHub compatible with Termux? How is it different?

They are different products with different goals. Termux is a terminal-first Android environment. LinuxHub targets a full GNOME desktop edition of Ubuntu 24.04, local Wayland presentation through HuskWD, desktop applications, and Android native app windows via Shizuku in GNOME.

## How is LinuxHub different from Waydroid?

Waydroid runs Android applications inside a Linux host. LinuxHub runs a Linux desktop inside an Android app: the direction is reversed.

## Which Android versions and CPUs are supported?

- Android 9+ (API 28).
- ARM64 / aarch64 only; the Husk loader does not support another ABI.
- The documented kernel reference is Android 13 / kernel 4.19 / 4 KiB pages. 16 KiB and 64 KiB page sizes are not verified on real devices.
- Vendor seccomp/SELinux policy and executable permissions on the app-private directory must allow the runtime to start.

See [Platform boundaries](../../README_EN.md#platform-boundaries-and-compatibility).

## Does LinuxHub support MediaTek Dimensity and Mali GPUs?

Yes, with family-specific evidence. The bundled universal PanVK driver covers Mali arch **v6–v14**; real-device end-to-end desktop use is confirmed for:

- Mali-G77 MC9 (v9)
- Mali-G610 (v10; Dimensity 8200)
- Mali-G615 (v11; Dimensity 8300 family)
- Mali-G720 MC12 (v12; Dimensity 9300 / 9300+ / 9400E)
- Mali-G925 MC12 (v13; Dimensity 9400 / 9500S)

Mali-G710 (v10), Mali-G715 (Dimensity 9200 / v11) and Mali v14 have no successful real-device sample yet. That is `UNKNOWN`, not a confirmed failure. Do not generalize from a GPU family to every phone model.

See [`COMPATIBILITY.md`](COMPATIBILITY.md) and the [GPU compatibility matrix](../gpu-compat-matrix.md).

## Does Mali use hardware acceleration? How does routing work?

Mali uses `Mali → Zink → PanVK → kbase`: Vulkan goes through PanVK and OpenGL goes through Zink. The shipping default is the universal new driver. The authoritative probe reads kbase `RAW_GPU_ID` to determine arch; only an authoritative `arch <= 9` result selects the legacy driver. A `deviceName` fallback is diagnostic and does not choose the ICD.

Vulkan device enumeration alone does not prove that EGL, Mutter, presentation and long-running stability all pass. Use the six-stage matrix and real-device reports.

## Does LinuxHub support Qualcomm Snapdragon / Adreno?

Yes. Qualcomm uses `Adreno → Zink → Turnip → KGSL`. The current evidence includes Adreno 825 (PLE110), Adreno 830v1 (iQOO Neo 11), and a confirmed vivo S20 (third-generation Snapdragon 7) entry. Check the device matrix before claiming support for a specific model.

## Can LinuxHub run VS Code, Claude Code and Chromium?

- **Claude Code CLI** is included as an offline asset and installed during initialization.
- **VS Code, Claude Desktop and Chromium** are not inside the system image. They are optional `.lhapp` packages from [linuxhub-apps](https://github.com/xishanp/linuxhub-apps).
- Chromium/Electron applications require `--no-sandbox` because the verified no-root path does not provide user namespaces. This is not a security sandbox.
- Browser DRM and 4K hardware decoding are not available through the current no-root Linux userland path.

See [Platform boundaries](../../README_EN.md#platform-boundaries-and-compatibility).

## Can LinuxHub run Android native app windows via Shizuku?

No, not automatically. Current Android app window support is **Lab → Native APK apps**: the user authorises Shizuku, chooses apps in the selector, and each selected app receives its own virtual display and MediaCodec stream inside a GNOME window. It does not require the vendor freeform-window feature, but it is not “install any Android app into Linux”.

## Does LinuxHub require Shizuku for the Linux desktop?

No. Shizuku is required only for the optional Native APK apps feature. The core GNOME desktop edition of Ubuntu uses Husk and HuskWD without Shizuku.

## Is there a standalone Android-desktop mode for DEB applications?

Not in the current release. The plan for a single DEB-app concept (`GuestAppSession`, with `mutter` without `gnome-shell`) is documented in [`PENDING-2026-12-16.md`](../../PENDING-2026-12-16.md). The current shipped native-app window feature is for Android apps, not DEB applications.

## Does LinuxHub support external monitors?

External-monitor output is not a documented or verified feature of the current release. The verified display paths are the local Android desktop and optional USB/LAN remote desktop.

## Is LinuxHub a security sandbox?

No. Husk path isolation is not a malware boundary. Run only trusted software inside the Linux userland. Remote desktop uses a self-signed HTTPS certificate and a pairing code; do not expose it on an untrusted network. See [`SECURITY.md`](../../SECURITY.md).

## What are Husk and HuskWD?

- **LinuxHub** is the Android app, initialization, session orchestration, image assets and remote desktop layer.
- **Husk** is the native glibc runtime and loader.
- **HuskWD** is the Wayland direct-presentation protocol and host bridge.

## What is the current release and where are the authoritative files?

- Current GNOME line: **LinuxHub 2.0 · Myth-Hades**, `versionCode 203`.
- Package: `com.linuxhub.myth`.
- Release asset: [GitHub Releases](https://github.com/xishanp/Linuxhub/releases/tag/myth-hades).
- Version identity: [`app/build.gradle.kts`](../../app/build.gradle.kts).
- Architecture: [`ARCHITECTURE.md`](../../ARCHITECTURE.md).
- GPU evidence: [`docs/gpu-compat-matrix.md`](../gpu-compat-matrix.md).
