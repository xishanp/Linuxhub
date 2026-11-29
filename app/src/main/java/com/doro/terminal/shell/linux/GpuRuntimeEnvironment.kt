package com.doro.terminal.shell.linux

/**
 * Rendering policy for the Linux session.
 *
 * Mali/PanVK is the first fully validated global desktop path: Mutter, GNOME
 * Shell and every child process inherit Zink -> PanVK -> kbase. Qualcomm and
 * VirGL remain application-launch capabilities until their compositor paths
 * are validated on a real device. Software remains the explicit fallback.
 */
internal object GpuRuntimeEnvironment {
    const val MODE_FILE = "/etc/doro-gpu-mode"
    private const val PANVK_ICD = "/usr/share/vulkan/icd.d/husk_panvk_guest.json"

    private fun legacySoftwareExports(): String =
        "unset MESA_LOADER_DRIVER_OVERRIDE VK_ICD_FILENAMES VK_DRIVER_FILES " +
            "MESA_VK_WSI_PRESENT_MODE FD_KGSL_ENABLE_DMABUF VTEST_SOCKET " +
            "LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE PANVK_DXVK_COMPAT " +
            "MESA_GLES_VERSION_OVERRIDE; " +
            "export GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1; "

    private fun gnomeSoftwareExports(mode: GpuRenderMode): String =
        "unset VK_ICD_FILENAMES VK_DRIVER_FILES " +
            "MESA_VK_WSI_PRESENT_MODE FD_KGSL_ENABLE_DMABUF VTEST_SOCKET " +
            "LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE ZINK_DESCRIPTORS TU_DEBUG " +
            "PANVK_DXVK_COMPAT MESA_GLES_VERSION_OVERRIDE; " +
            "export MESA_LOADER_DRIVER_OVERRIDE=swrast GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1; " +
            "export GJS_DISABLE_JIT=1; " +
            "export doro_gpu_mode=software doro_gpu_capability=${mode.id}; "

    private fun panvkExports(): String =
        "unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE " +
            "ZINK_DESCRIPTORS TU_DEBUG; " +
            "export DORO_GPU_RUNTIME=1 doro_gpu_mode=panvk doro_gpu_capability=panvk " +
            "MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink " +
            "VK_ICD_FILENAMES=$PANVK_ICD VK_DRIVER_FILES=$PANVK_ICD " +
            "PANVK_DXVK_COMPAT=0 MESA_GLES_VERSION_OVERRIDE=3.2 " +
            "MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512M; " +
            "export GJS_DISABLE_JIT=1; "

    /** Legacy 1.x path: keep desktop helpers on the safe software renderer. */
    fun sessionShell(mode: GpuRenderMode): String =
        "doro_gpu_mode=software; doro_gpu_capability=${mode.id}; " + legacySoftwareExports()

    /**
     * GNOME 2.0 path. PanVK is inherited by the whole session; other hardware
     * modes stay application-scoped until their Mutter/X11 path is proven.
     */
    fun gnomeSessionShell(mode: GpuRenderMode): String = when (mode) {
        GpuRenderMode.PANVK -> panvkExports()
        else -> gnomeSoftwareExports(mode)
    }

    fun profileScript(): String =
        "case \$- in *i*) ;; *) return 0 ;; esac\n" +
            "[ \"\${DORO_GPU_RUNTIME:-}\" = \"1\" ] && return 0\n" +
            "case \"\$(cat /etc/doro-gpu-mode 2>/dev/null || true)\" in\n" +
            "  panvk)\n" +
            "    unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE " +
            "ZINK_DESCRIPTORS TU_DEBUG\n" +
            "    export DORO_GPU_RUNTIME=1 doro_gpu_mode=panvk doro_gpu_capability=panvk " +
            "MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink " +
            "VK_ICD_FILENAMES=$PANVK_ICD VK_DRIVER_FILES=$PANVK_ICD " +
            "PANVK_DXVK_COMPAT=0 MESA_GLES_VERSION_OVERRIDE=3.2 " +
            "MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512M\n" +
            "    return 0\n" +
            "    ;;\n" +
            "esac\n" +
            legacySoftwareExports().trimEnd().replace("; ", "\n").replace(";", "") + "\n"

    /**
     * The executable launcher lives in desktop/profile/doro-gpu-run.sh so its
     * shell behavior and tiered PanVK/Zink/KGSL or virpipe/VirGL -> software
     * fallback are testable.
     */
    val applicationLauncherAsset = "desktop/profile/doro-gpu-run.sh"
}
