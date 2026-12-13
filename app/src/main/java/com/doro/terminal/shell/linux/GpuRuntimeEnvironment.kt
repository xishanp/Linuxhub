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

    /* 新一代 Mali（arch v11 起）用 universal 驱动；v9/v10 仍走已验证的旧驱动。
     * 选路靠探针问驱动"你是什么 arch"，不靠 SoC 名单 —— 和高通那条一样是能力探测。 */
    private const val PANVK_ICD_NEWGEN = "/usr/share/vulkan/icd.d/husk_panvk_newgen.json"
    private const val PANVK_NEWGEN_LIB =
        "/usr/lib/aarch64-linux-gnu/libvulkan_panfrost_newgen.so"
    private const val GPU_PROBE = "/usr/local/bin/husk-gpu-probe"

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

    /**
     * 按 arch 选 ICD。探针输出 `status=ok arch=13 name=...`，这里只取 arch 与 11 比较。
     *
     * 失败即回旧路径：探针不存在 / 跑不起来 / arch=-1 / 小于 11 → husk_panvk_guest.json。
     * 这条路最坏等于今天，不会让任何现有机器变差。
     */
    private fun panvkIcdExports(): String {
        val d = "\$"
        return "doro_icd=$PANVK_ICD; " +
            "if [ -x $GPU_PROBE ]; then " +
            "doro_arch=$d($GPU_PROBE $PANVK_NEWGEN_LIB 2>/dev/null " +
            "| sed -n 's/.*arch=\\(-*[0-9][0-9]*\\).*/\\1/p'); " +
            "case $d{doro_arch:-none} in none|-1|'') ;; " +
            "*) [ $d{doro_arch} -ge 11 ] 2>/dev/null && doro_icd=$PANVK_ICD_NEWGEN ;; esac; " +
            "fi; " +
            /* 旧驱动只在 v6/v7/v9/v14 上要求显式放行（上游 CI 同款）；新一代驱动不需要。 */
            "if [ \"$d{doro_icd}\" = \"$PANVK_ICD\" ]; then " +
            "export PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1 " +
            "MESA_VK_IGNORE_CONFORMANCE_WARNING=1; fi; " +
            "export VK_ICD_FILENAMES=$d{doro_icd} VK_DRIVER_FILES=$d{doro_icd}; "
    }

    private fun panvkExports(): String =
        "unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE " +
            "ZINK_DESCRIPTORS TU_DEBUG; " +
            "export DORO_GPU_RUNTIME=1 doro_gpu_mode=panvk doro_gpu_capability=panvk " +
            "MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink " +
            panvkIcdExports() +
            "export PANVK_DXVK_COMPAT=0 MESA_GLES_VERSION_OVERRIDE=3.2 " +
            "MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512M; " +
            "export GJS_DISABLE_JIT=1; "

    /** Legacy 1.x path: keep desktop helpers on the safe software renderer. */
    fun sessionShell(mode: GpuRenderMode): String =
        "doro_gpu_mode=software; doro_gpu_capability=${mode.id}; " + legacySoftwareExports()

    /**
     * GNOME 2.0 path. PanVK is inherited by the whole session; other hardware
     * modes stay application-scoped until their Mutter/X11 path is proven.
     */
    fun gnomeSessionShell(mode: GpuRenderMode): String =
        // `SAL_USE_VCLPLUGIN=gtk3` 以前由逐应用的 `doro-gpu-run` 包装设置，只给
        // LibreOffice 用（原生 GTK3 后端，否则会落到需要 X11 的 gen 后端）。
        // 包装层整体去掉之后改成会话级导出：只有 LibreOffice 会读它。
        (when (mode) {
            GpuRenderMode.PANVK -> panvkExports()
            else -> gnomeSoftwareExports(mode)
        }) + "export SAL_USE_VCLPLUGIN=gtk3; "

    fun profileScript(): String =
        "case \$- in *i*) ;; *) return 0 ;; esac\n" +
            "[ \"\${DORO_GPU_RUNTIME:-}\" = \"1\" ] && return 0\n" +
            "case \"\$(cat /etc/doro-gpu-mode 2>/dev/null || true)\" in\n" +
            "  panvk)\n" +
            "    unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE " +
            "ZINK_DESCRIPTORS TU_DEBUG\n" +
            "    export DORO_GPU_RUNTIME=1 doro_gpu_mode=panvk doro_gpu_capability=panvk " +
            "MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink\n" +
            "    " + panvkIcdExports() + "\n" +
            "    export PANVK_DXVK_COMPAT=0 MESA_GLES_VERSION_OVERRIDE=3.2 " +
            "MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512M\n" +
            "    return 0\n" +
            "    ;;\n" +
            "esac\n" +
            legacySoftwareExports().trimEnd().replace("; ", "\n").replace(";", "") + "\n"

}
