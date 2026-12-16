# LinuxHub Technical Glossary

Short, implementation-oriented definitions for terms used in LinuxHub, Husk and HuskWD documentation.

| Term | Meaning in LinuxHub |
| --- | --- |
| **LinuxHub 2.0** | The Android application, initialization orchestration, offline assets, session lifecycle, GPU environment selection, hardware bridges and optional remote desktop. |
| **Husk** | The native runtime that loads the Ubuntu glibc userland, dynamic linker, filesystem view and process identity inside the Android app process. It does not run a second kernel and is not a PRoot `ptrace` replacement. |
| **HuskWD** | Wayland direct-presentation bridge. It carries compositor output to Android SurfaceFlinger and returns touch, pointer, keyboard, clipboard and window-visibility events. |
| **Anland** | The upstream protocol/component family used by HuskWD and the patched Mutter/KWin presentation backends. |
| **Mutter** | GNOME's Wayland compositor. LinuxHub ships a patched Mutter 46.2 build with the HuskWD/Anland backend. |
| **GNOME Shell** | The GNOME desktop shell and compositor session on top of Mutter. The current GNOME mainline uses GNOME Shell 46. |
| **Wayland** | The display-server protocol used by GNOME and Linux applications. It is the main local desktop path; Xwayland is compatibility-only. |
| **SurfaceFlinger** | Android's system compositor. HuskWD submits the desktop output to it on the Android side. |
| **AHardwareBuffer / AHB** | Android's shared hardware-buffer object. The new-generation Mali presentation path uses a host AHB ring for local SurfaceView output. |
| **PRoot / ptrace** | A userspace path-translation technique based on `ptrace`. LinuxHub explicitly does not use PRoot as its main desktop route. |
| **glibc** | The GNU C Library used by Ubuntu. LinuxHub runs a patched glibc 2.39 asset inside the Husk userland. |
| **Static glibc binary** | A fully statically linked glibc program with no dynamic loader. On Android seccomp this can fail with `rc=159`; use musl or Rust for static binaries. |
| **Vulkan** | Low-level GPU API. A Vulkan device can enumerate without proving that EGL, Zink, Mutter and presentation all work; check all compatibility stages. |
| **Mesa** | The open-source graphics stack providing Vulkan/OpenGL drivers and supporting libraries. |
| **PanVK** | Mesa's Panfrost-derived Vulkan driver for Mali GPUs. LinuxHub ships both a legacy 1.2.0 ICD for v9 and the universal `panvk-kbase-android` package covering v6–v14. |
| **Turnip** | Mesa's Vulkan driver for Qualcomm Adreno. LinuxHub's Adreno route is `Adreno → Zink → Turnip → KGSL`. |
| **Zink** | Mesa's OpenGL-on-Vulkan translation layer. LinuxHub uses it on both Adreno and Mali so OpenGL applications can use the Vulkan driver. |
| **kbase / KGSL** | MediaTek Mali (`kbase`) and Qualcomm Adreno (`KGSL`) kernel GPU interfaces used by the Vulkan drivers. |
| **VirtualDisplay** | Android API used by the Shizuku-based native Android app window feature to create a per-app virtual display. |
| **MediaCodec** | Android hardware media codec used for the optional native Android app window stream and remote desktop video. |
| **Shizuku** | Optional Android service used by Lab → Native APK apps to create virtual displays. It is not required for the Linux desktop itself. |
| **`.lhapp`** | Optional application package format distributed through `linuxhub-apps`; used for Electron-family and other applications that are not baked into the system image. |
| **Myth-Hades** | Current GNOME desktop release name (`versionCode 203`) for LinuxHub 2.0. |
| **VersionCode / versionName** | Android's monotonically increasing internal upgrade number and the public Greek-mythology release name. The current pair is `203` / `Myth-Hades`. |
| **KDE line** | Ubuntu 26.04 + KDE Plasma / KWin 6.6 Anland output backend sharing HuskWD. It is in grayscale testing and is not the stable shipping desktop. |
| **Universal PanVK** | The new-generation `panvk-kbase-android` Mali Vulkan driver asset covering Mali arch v6–v14; used by default, with legacy FristOneRR only for authoritative `arch <= 9`. |
| **Authoritative probe** | The LinuxHub kbase probe that reads `RAW_GPU_ID` and reports arch with `authority=authoritative_arch`. Device-name fallback is diagnostic only. |
| **No-root platform ceiling** | Limits shared by ordinary Android apps: missing user namespaces, seccomp/SELinux restrictions and no Linux-userland access to Android hardware video decode nodes. |
