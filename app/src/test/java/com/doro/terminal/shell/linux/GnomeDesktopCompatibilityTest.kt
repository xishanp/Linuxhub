package com.doro.terminal.shell.linux

import com.doro.terminal.shell.GuestLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GnomeDesktopCompatibilityTest {
    @Test
    fun localizesGuestSessionLocale() {
        val ru = GnomeDesktopCompatibility.sessionScript(
            ":0", "doro", GpuRenderMode.SOFTWARE, guestLocale = GuestLocale.RU,
        )
        assertTrue(ru.contains("export LANG=ru_RU.UTF-8 LC_ALL=ru_RU.UTF-8 LANGUAGE=ru_RU:ru:en"))
        assertFalse(ru.contains("zh_CN.UTF-8"))

        val en = GnomeDesktopCompatibility.sessionScript(
            ":0", "doro", GpuRenderMode.SOFTWARE, guestLocale = GuestLocale.EN,
        )
        assertTrue(en.contains("export LANG=en_US.UTF-8 LC_ALL=en_US.UTF-8 LANGUAGE=en_US:en"))
        assertFalse(en.contains("zh_CN.UTF-8"))

        val zh = GnomeDesktopCompatibility.sessionScript(
            ":0", "doro", GpuRenderMode.SOFTWARE, guestLocale = GuestLocale.ZH,
        )
        assertTrue(zh.contains("export LANG=zh_CN.UTF-8 LC_ALL=zh_CN.UTF-8 LANGUAGE=zh_CN:zh"))
    }

    @Test
    fun usesAnlandWaylandCompositor() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.SOFTWARE)
        assertTrue(script.contains("gnome-shell --wayland \$X11F --mode=linuxhub-ubuntu-min"))
        assertTrue(script.contains("X11F=; [ -f /etc/husk/disable-xwayland ] && X11F=--no-x11"))
        assertFalse(script.contains("/usr/bin/dbus-run-session"))
        assertTrue(script.contains("XDG_SESSION_TYPE=wayland"))
        assertTrue(script.contains("XDG_CURRENT_DESKTOP=ubuntu:GNOME"))
        assertTrue(script.contains("G_RESOURCE_OVERLAYS='/org/gnome/shell=/usr/local/share/linuxhub/gnome-shell-overlay/org/gnome/shell'"))
        assertTrue(script.contains("GDK_BACKEND=wayland CLUTTER_BACKEND=wayland"))
        assertFalse(script.contains("--devkit"))
        assertTrue(script.contains("HUSK_WD_SOCKET=/run/husk/display.sock"))
    }

    @Test
    fun usesThePRootSafePrivateSystemBusContract() {
        val services = GnomeDesktopCompatibility.systemServicesScript()
        val session = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.SOFTWARE)
        assertTrue(services.contains("DBUS_SYSTEM_BUS_ADDRESS='unix:path=/run/dbus/system_bus_socket'"))
        assertTrue(services.contains("/usr/local/share/linuxhub/linuxhub-system-bus.conf"))
        assertTrue(services.contains("system_bus=config_missing"))
        assertFalse(services.contains("dbus-daemon-launch-helper"))
        assertFalse(services.contains("s#<user>messagebus</user>##"))
        assertTrue(services.contains("system_bus=unreachable"))
        assertTrue(services.contains("--address=\"\$DBUS_SYSTEM_BUS_ADDRESS\""))
        assertTrue(services.contains("system_bus=reuse"))
        assertTrue(services.contains("/run/dbus/linuxhub-system-bus.pid"))
        assertFalse(services.contains("pkill -9 -x dbus-daemon"))
        assertTrue(session.contains("DBUS_SYSTEM_BUS_ADDRESS='unix:path=/run/dbus/system_bus_socket'"))
        assertTrue(session.contains("DBUS_SESSION_BUS_ADDRESS='unix:abstract=linuxhub-session-bus-doro'"))
        assertTrue(session.contains("doro_session_bus_abstract='linuxhub-session-bus-doro'"))
        assertTrue(session.contains("s|@SESSION_BUS_ABSTRACT@|\$doro_session_bus_abstract|g"))
        assertTrue(session.contains("linuxhub-session-bus.conf.in"))
        assertTrue(session.contains("dbus-send --bus=\"\$DBUS_SESSION_BUS_ADDRESS\""))
        assertTrue(session.contains("exec /usr/bin/gnome-shell --wayland \$X11F --mode=linuxhub-ubuntu-min"))
        assertTrue(session.contains("linuxhub-session-start.lock"))
        assertTrue(session.contains("session=reuse"))
        assertTrue(session.contains("session_bus=reuse"))
        assertFalse(session.contains("pkill -9 -x dbus-daemon"))
    }

    @Test
    fun bridgesCanonicalPerUserRuntimeDirectory() {
        val template = File("src/main/assets/desktop/gnome/linuxhub-session-bus.conf.in").readText()
        assertTrue(template.contains("<listen>unix:abstract=@SESSION_BUS_ABSTRACT@</listen>"))
        assertTrue(template.contains("<listen>unix:path=@SESSION_BUS_PATH@</listen>"))

        val session = GnomeDesktopCompatibility.sessionScript(":0", "husk", GpuRenderMode.PANVK)
        assertTrue(session.contains("doro_session_uid=\$(awk -F: -v u='husk'"))
        assertTrue(session.contains("doro_user_run_dir=\"/run/user/\$doro_session_uid\""))
        assertTrue(session.contains("doro_session_bus_path=\"\$doro_user_run_dir/bus\""))
        assertTrue(session.contains("mkdir -p /run/user \"\$doro_user_run_dir\""))
        assertTrue(session.contains(".linuxhub-session-owner"))
        assertTrue(session.contains("ln -sfn \"../../..\$XDG_RUNTIME_DIR/wayland-0\" \"\$doro_user_run_dir/wayland-0\""))
        assertTrue(session.contains("ln -sfn \"../../..\$XDG_RUNTIME_DIR/pulse\" \"\$doro_user_run_dir/pulse\""))
        assertTrue(session.contains("rm -f \"\$doro_session_bus_path\""))
        assertTrue(session.contains("s|@SESSION_BUS_PATH@|\$doro_session_bus_path|g"))
        assertTrue(session.contains("session_bus_path=ready path=%s"))
        assertTrue(session.contains("session_bus_path=unreachable path=%s"))

        val stop = GnomeDesktopCompatibility.stopScript("husk")
        assertTrue(stop.contains("doro_stop_uid=\$(awk -F: -v u='husk'"))
        assertTrue(stop.contains(".linuxhub-session-owner"))
        assertTrue(stop.contains("[ \"\$doro_owner\" = '/tmp/runtime-husk' ]"))
        assertTrue(stop.contains("rm -f \"\$doro_user_run_dir/bus\" \"\$doro_user_run_dir/wayland-0\""))
    }

    @Test
    fun startsPolkitdAsGuestRootAndVerifiesBusOwner() {
        val services = GnomeDesktopCompatibility.systemServicesScript()
        assertTrue(services.contains("NameHasOwner string:org.freedesktop.PolicyKit1"))
        assertTrue(services.contains("NR_FAKE_UID=0 NR_FAKE_GID=0 /usr/lib/polkit-1/polkitd --no-debug"))
        assertTrue(services.contains("polkitd=ready owner=org.freedesktop.PolicyKit1"))
        assertTrue(services.contains("polkitd=unavailable owner=missing"))
        assertTrue(services.contains("/tmp/doro-polkitd-status.log"))
        assertFalse(services.contains("pgrep -x polkitd"))
    }

    @Test
    fun packageKitServiceOverridesTheBusActivationToUseFakeRoot() {
        val wrapper = File("src/main/assets/desktop/gnome/linuxhub-packagekitd.sh").readText()
        assertTrue(wrapper.contains("export NR_FAKE_UID=0"))
        assertTrue(wrapper.contains("export NR_FAKE_GID=0"))
        assertTrue(wrapper.contains("exec /usr/libexec/packagekitd"))
        val service = File("src/main/assets/desktop/gnome/org.freedesktop.PackageKit.service").readText()
        assertTrue(service.contains("Name=org.freedesktop.PackageKit"))
        assertTrue(service.contains("Exec=/usr/local/libexec/linuxhub-packagekitd"))
        val bus = File("src/main/assets/desktop/gnome/linuxhub-system-bus.conf").readText()
        val local = bus.indexOf("/usr/local/share/dbus-1/system-services")
        val system = bus.indexOf("/usr/share/dbus-1/system-services")
        assertTrue(local >= 0 && system >= 0 && local < system)
        assertTrue(GnomeDesktopCompatibility.PACKAGEKIT_SERVICE_REFRESH.contains("NR_FAKE_UID=0"))
        assertTrue(GnomeDesktopCompatibility.PACKAGEKIT_SERVICE_REFRESH.contains("kill -HUP"))
        assertShellSyntax(GnomeDesktopCompatibility.PACKAGEKIT_SERVICE_REFRESH + "; true")
    }

    @Test
    fun doesNotAdvertiseLogindWithoutADbusOwner() {
        val services = GnomeDesktopCompatibility.systemServicesScript()
        assertTrue(services.contains("org.freedesktop.DBus.NameHasOwner string:org.freedesktop.login1"))
        assertTrue(services.contains("grep -q 'boolean true'"))
        assertTrue(services.contains("rmdir /run/systemd/seats"))
        assertTrue(services.contains("action=refuse_to_fake_logind"))
        assertTrue(services.contains("logind_features=disabled"))
    }

    @Test
    fun runsGnomeShellInTheForeground() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.SOFTWARE)
        assertTrue(script.contains("exec /usr/bin/gnome-shell --wayland \$X11F --mode=linuxhub-ubuntu-min"))
        assertFalse(script.contains("doro_shell_pid"))
        assertFalse(script.contains("gnome-shell --wayland \$X11F --mode=linuxhub-ubuntu-min &"))
    }

    @Test
    fun generatedLaunchScriptsAreValidPosixShell() {
        assertShellSyntax(GnomeDesktopCompatibility.systemServicesScript())
        assertShellSyntax(GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.SOFTWARE))
        assertShellSyntax(GnomeDesktopCompatibility.stopScript("doro"))
    }

    @Test
    fun scopesTheSessionBusPerInstallation() {
        // 同一台设备上两个安装（正式包 + 旧测试包）各跑各的会话总线，抽象 socket
        // 不能共用；否则第二个 GNOME 起不来（Address already in use，退出码 1）。
        val scoped = GnomeDesktopCompatibility.sessionScript(
            ":0", "husk", GpuRenderMode.PANVK, busScope = "myth",
        )
        assertTrue(scoped.contains("linuxhub-session-bus-myth-husk"))
        assertFalse(scoped.contains("linuxhub-session-bus-husk'"))
        val unscoped = GnomeDesktopCompatibility.sessionScript(":0", "husk", GpuRenderMode.PANVK)
        assertTrue(unscoped.contains("linuxhub-session-bus-husk"))
    }

    @Test
    fun runsDirectlyInAPrivateSessionBus() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.SOFTWARE)
        assertTrue(script.contains("exec /usr/bin/gnome-shell --wayland \$X11F --mode=linuxhub-ubuntu-min"))
        assertTrue(script.contains("dbus-daemon"))
        assertTrue(script.contains("--config-file"))
        assertTrue(script.contains("session_bus=ready"))
        assertTrue(script.contains("XDG_RUNTIME_DIR='/tmp/runtime-doro'"))
        assertTrue(script.contains("doro_outer_display=':0'"))
        assertFalse(script.contains("gnome-session --session"))
    }

    @Test
    fun desktopSessionLeavesOptionalHelpersOutsideTheShellLaunchPath() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.SOFTWARE)
        assertFalse(script.contains("launch.fifo"))
        assertFalse(script.contains("clipboard-daemon"))
        assertFalse(script.contains("dbus-update-activation-environment"))
    }

    @Test
    fun startsAudioAtLaunch() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.SOFTWARE)
        assertTrue(script.contains("export PULSE_SERVER=\"unix:\$XDG_RUNTIME_DIR/pulse/native\""))
        assertTrue(script.contains("pulseaudio.pa"))
        assertTrue(script.contains("doro-pulseaudio.log"))
    }

    @Test
    fun startsNativeInputAndDesktopHelpersThatCanSurviveProot() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.SOFTWARE)
        assertTrue(script.contains("fcitx5 -d --disable dbus >/tmp/doro-fcitx5.log"))
        assertTrue(script.contains("unset XMODIFIERS GTK_IM_MODULE QT_IM_MODULE"))
        assertFalse(script.contains("GTK_IM_MODULE=xim"))
        assertTrue(script.contains("/usr/libexec/gsd-media-keys >/tmp/doro-gsd-media-keys.log"))
        assertTrue(script.contains("/usr/libexec/gsd-color >/tmp/doro-gsd-color.log"))
        assertTrue(script.contains("/usr/libexec/gsd-xsettings >/tmp/doro-gsd-xsettings.log"))
        assertTrue(script.contains("string:org.gnome.Shell"))
        assertTrue(script.contains("-x gsd-color"))
        assertTrue(script.contains("-x gsd-xsettings"))
        assertTrue(script.contains("-x fcitx5"))
        assertFalse(script.contains("/usr/libexec/gsd-power"))
        assertFalse(script.contains("/usr/libexec/gsd-rfkill"))
    }

    @Test
    fun desktopSessionUsesSoftwareRenderingOnlyWhenExplicitlySelected() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.DEFAULT)
        assertTrue(script.contains("doro_gpu_mode=software"))
        assertTrue(script.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"))
        assertTrue(script.contains("GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1"))
        assertFalse(script.contains("MESA_LOADER_DRIVER_OVERRIDE=kgsl"))
    }

    @Test
    fun sharedPanVkResultIsNotOverriddenByLegacySoftwareExports() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.PANVK)
        assertTrue(script.contains("doro_gpu_mode=panvk"))
        assertTrue(script.contains("MESA_LOADER_DRIVER_OVERRIDE=zink"))
        assertFalse(script.contains("doro_gpu_mode=software"))
        assertFalse(script.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"))
        assertFalse(script.contains("GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1"))
    }

    @Test
    fun desktopSessionDisablesSpiderMonkeyJitUnderProot() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.ZINK)
        assertTrue(script.contains("GJS_DISABLE_JIT=1"))
    }

    @Test
    fun qualcommSessionKeepsItsCapabilityButDoesNotOverrideSharedGpuMode() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.KGSL)
        assertTrue(script.contains("doro_gpu_capability=kgsl"))
        assertTrue(script.contains("doro_gpu_mode=zink"))
        assertFalse(script.contains("doro_gpu_mode=software"))
        assertFalse(script.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"))
    }

    @Test
    fun panvkSelectionScriptHasValidShellSyntax() {
        assertShellSyntax(GpuRuntimeEnvironment.gnomeSessionShell(GpuRenderMode.PANVK))
        assertShellSyntax(GpuRuntimeEnvironment.profileScript())
    }

    @Test
    fun guestSessionInheritsSharedGpuEnvWithoutRunningASecondGpuSelection() {
        val guest = GpuRuntimeEnvironment.inheritedGuestSessionShell(GpuRenderMode.PANVK)
        assertTrue(guest.contains("printf 'gpu=inherit mode=%s\\n' 'panvk'"))
        assertTrue(guest.contains("export SAL_USE_VCLPLUGIN=gtk3;"))
        assertShellSyntax(guest)
        // /etc/husk/gpu-env is injected by the Husk loader. The guest helper
        // must not probe, choose, unset, or overwrite any GPU variable.
        assertFalse(guest.contains("husk-gpu-probe"))
        assertFalse(guest.contains("doro_icd="))
        assertFalse(guest.contains("doro_vk_rc"))
        assertFalse(guest.contains("VK_ICD_FILENAMES="))
        assertFalse(guest.contains("VK_DRIVER_FILES="))
        assertFalse(guest.contains("MESA_LOADER_DRIVER_OVERRIDE="))
        assertFalse(guest.contains("GALLIUM_DRIVER="))
        assertFalse(guest.contains("LIBGL_ALWAYS_SOFTWARE=1"))
        assertFalse(guest.contains("DORO_GPU_RUNTIME="))
        assertFalse(guest.contains("doro_gpu_mode="))
    }

    @Test
    fun sharedGpuEnvCarriesOldgenPanVkOptInForAllSessions() {
        val source = java.io.File("src/main/java/com/doro/terminal/shell/linux/HuskRuntime.kt").readText()
        assertTrue(source.contains("PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1"))
        assertTrue(source.contains("MESA_VK_IGNORE_CONFORMANCE_WARNING=1"))
        assertTrue(source.contains("husk_panvk_guest.json"))
    }

    @Test
    fun sharedGpuEnvCarriesFirefoxNoSealsCompatibilityForEveryGuestProcess() {
        val source = java.io.File("src/main/java/com/doro/terminal/shell/linux/HuskRuntime.kt").readText()
        assertTrue(source.contains("add(\"!MOZ_SHM_NO_SEALS=1\")"))
    }

    @Test
    fun hardwareSessionProfilesNeverFallBackToSoftware() {
        listOf(
            GpuRenderMode.PANVK to "doro_gpu_mode=panvk",
            GpuRenderMode.KGSL to "doro_gpu_mode=zink doro_gpu_capability=kgsl",
            GpuRenderMode.ZINK to "doro_gpu_mode=zink doro_gpu_capability=kgsl",
            GpuRenderMode.VIRGL to "doro_gpu_mode=virgl doro_gpu_capability=virgl",
        ).forEach { (mode, marker) ->
            val script = GpuRuntimeEnvironment.gnomeSessionShell(mode)
            assertTrue(script, script.contains(marker))
            assertFalse(script, script.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"))
            assertFalse(script, script.contains("GALLIUM_DRIVER=llvmpipe"))
            assertFalse(script, script.contains("LIBGL_ALWAYS_SOFTWARE=1"))
        }
        val profile = GpuRuntimeEnvironment.profileScript()
        listOf("panvk)", "zink|kgsl)", "virgl)", "software)").forEach {
            assertTrue(profile, profile.contains(it))
        }
        assertTrue(profile, profile.contains("GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1"))
    }

    @Test
    fun panvkMakesTheWholeDesktopSessionUseMaliHardware() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.PANVK)
        assertTrue(script.contains("DORO_GPU_RUNTIME=1"))
        assertTrue(script.contains("doro_gpu_mode=panvk"))
        assertTrue(script.contains("doro_gpu_capability=panvk"))
        assertTrue(script.contains("MESA_LOADER_DRIVER_OVERRIDE=zink"))
        assertTrue(script.contains("GALLIUM_DRIVER=zink"))
        assertTrue(script.contains("doro_icd=/usr/share/vulkan/icd.d/husk_panvk_newgen.json"))
        assertTrue(script.contains("reason=default_newgen"))
        assertTrue(script.contains("-ge 10"))
        assertTrue(script.contains("authority"))
        assertTrue(script.contains("--vk"))
        assertTrue(script.contains("newgen_vk_unavailable_default_newgen"))
        assertTrue(script.contains("husk_panvk_newgen.json"))
        assertTrue(script.contains("PANVK_DXVK_COMPAT=0"))
        assertTrue(script.contains("MESA_GLES_VERSION_OVERRIDE=3.2"))
        assertFalse(script.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"))
        assertFalse(script.contains("GALLIUM_DRIVER=llvmpipe"))
        assertFalse(script.contains("LIBGL_ALWAYS_SOFTWARE=1"))
    }

    @Test
    fun hardwareCapabilityDoesNotOverrideMutterComposition() {
        // ZINK 是 Adreno 的旧 id，sessionScript 里统一映射成 KGSL（同一个 Qualcomm
        // 渲染器）。共享 GPU 结果只能有一套：不再由会话脚本强制写回 software。
        listOf(
            GpuRenderMode.KGSL to "kgsl",
            GpuRenderMode.ZINK to "kgsl",
        ).forEach { (mode, capability) ->
            val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", mode)
            assertTrue(script.contains("doro_gpu_capability=$capability"))
            assertFalse(script.contains("doro_gpu_mode=software"))
            assertFalse(script.contains("MESA_LOADER_DRIVER_OVERRIDE=swrast"))
            assertFalse(script.contains("GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1"))
            assertTrue(script.contains("gnome-shell --wayland \$X11F --mode=linuxhub-ubuntu-min"))
        }
    }

    @Test
    fun ubuntuSessionKeepsNativeQuickSettings() {
        val sessionMode = File("src/main/assets/desktop/gnome/overlay/org/gnome/shell/ui/sessionMode.js")
            .readText()
        assertTrue(
            sessionMode.contains(
                "right: ['screenRecording', 'screenSharing', 'dwellClick', 'a11y', 'keyboard', 'quickSettings']",
            ),
        )
    }

    @Test
    fun dingIgnoresUnreadableProotProcEntries() {
        val extension = File("src/main/assets/desktop/gnome/overlay/ding/extension.js").readText()
        assertTrue(extension.contains("One denied entry must not abort DING"))
        assertTrue(extension.contains("processUser.load_bytes(null)"))
        assertFalse(extension.contains("let [binaryData, etag] = processUser.load_bytes(null);"))
    }

    @Test
    fun offlineBundleShipsTheYaruIconTheme() {
        val packages = File("src/main/assets/offline/gnome-packages.txt").readLines()
        assertTrue(packages.any { it.startsWith("yaru-theme-icon_") })
    }

    @Test
    fun offlineBundleShipsSharedLibatomicRuntime() {
        val packageFile = File(
            "src/main/assets/offline/common/" +
                "libatomic1_14.2.0-4ubuntu2~24.04.1_arm64.deb",
        )
        assertTrue(packageFile.isFile)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(packageFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        assertEquals(
            "fdeab74e7ad8572cf69c7024e8040c7ac851f6e667d35f0d429e7a0352840f73",
            digest,
        )
    }

    @Test
    fun containsNoLegacyDesktopOrReplacementCompositor() {
        val script = GnomeDesktopCompatibility.sessionScript(":0", "doro", GpuRenderMode.SOFTWARE)
        assertFalse(script.contains("startxfce4"))
        assertFalse(script.contains("xfce4-panel"))
        assertFalse(script.contains("plank"))
        assertFalse(script.contains("weston"))
    }

    @Test
    fun activeRuntimeHasNoRetiredDesktopDependencies() {
        val forbidden = Regex("""(?i)xfce|thunar|plank|genmon|xfwm|xfdesktop|xfconf""")
        val roots = listOf(
            File("src/main/java/com/doro/terminal/shell"),
            File("src/main/assets/desktop/gnome"),
            File("src/main/assets/desktop/profile"),
        )
        val hits = roots.asSequence()
            .flatMap { root -> root.walkTopDown().filter(File::isFile) }
            .filter { file -> file.name != "LegacyDesktopCleanup.kt" }
            .filter { file ->
                file.extension in setOf("kt", "java", "py", "sh", "desktop", "css", "xml", "ini", "txt", "json")
            }
            .filter { file -> forbidden.containsMatchIn(file.readText()) }
            .map { it.path }
            .toList()
        assertTrue("retired desktop runtime remains in active code: $hits", hits.isEmpty())

        val cleanup = File("src/main/java/com/doro/terminal/shell/linux/LegacyDesktopCleanup.kt").readText()
        listOf(
            "xfce4-terminal.xml",
            "doro-start-plank",
            "doro-refresh-launchers",
            "plank.desktop",
            "doro-x11-control",
            "doro-x11-input",
            "doro-x11-screenshot",
        ).forEach {
            assertTrue("upgrade cleanup must cover $it", cleanup.contains(it))
        }
    }

    private fun assertShellSyntax(script: String) {
        val process = ProcessBuilder("sh", "-n").redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.write(script) }
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exitCode = process.waitFor()
        assertEquals(output, 0, exitCode)
    }
}
