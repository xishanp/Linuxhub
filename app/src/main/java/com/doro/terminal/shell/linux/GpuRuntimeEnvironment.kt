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

    /* 新一代 Mali universal 驱动覆盖 v6–v14；v10 起用它，v9 及以下保留已验证的旧驱动。
     * 选路靠 kbase 的 GPU_ID 能力探测，不靠 SoC 名单。 */
    private const val PANVK_ICD_NEWGEN = "/usr/share/vulkan/icd.d/husk_panvk_newgen.json"
    private const val PANVK_NEWGEN_LIB =
        "/usr/lib/aarch64-linux-gnu/libvulkan_panfrost_newgen.so"
    private const val PANVK_NEWGEN_SPIRV =
        "/usr/lib/aarch64-linux-gnu/libSPIRV-Tools.so"
    private const val PANVK_NEWGEN_WAYLAND =
        "/usr/lib/aarch64-linux-gnu/libwayland-client.so.0"
    private const val PANVK_NEWGEN_XCB_DRI3 =
        "/usr/lib/aarch64-linux-gnu/libxcb-dri3.so.0"
    private const val PANVK_NEWGEN_XCB_PRESENT =
        "/usr/lib/aarch64-linux-gnu/libxcb-present.so.0"
    private const val GPU_PROBE = "/usr/local/bin/husk-gpu-probe"
    private const val PROBE_LOG = "/tmp/doro-gpu-probe.log"
    private const val SELECTION_LOG = "/tmp/doro-gpu-selection.log"
    private const val VK_PROBE_LOG = "/tmp/doro-gpu-vk-probe.log"

    private fun legacySoftwareExports(): String =
        "unset MESA_LOADER_DRIVER_OVERRIDE VK_ICD_FILENAMES VK_DRIVER_FILES " +
            "MESA_VK_WSI_PRESENT_MODE FD_KGSL_ENABLE_DMABUF VTEST_SOCKET " +
            "LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE PANVK_DXVK_COMPAT " +
            "MESA_GLES_VERSION_OVERRIDE PAN_I_WANT_A_BROKEN_VULKAN_DRIVER " +
            "MESA_VK_IGNORE_CONFORMANCE_WARNING; " +
            "export GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1; "

    private fun gnomeSoftwareExports(mode: GpuRenderMode): String =
        "unset VK_ICD_FILENAMES VK_DRIVER_FILES " +
            "MESA_VK_WSI_PRESENT_MODE FD_KGSL_ENABLE_DMABUF VTEST_SOCKET " +
            "LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE ZINK_DESCRIPTORS TU_DEBUG " +
            "PANVK_DXVK_COMPAT MESA_GLES_VERSION_OVERRIDE " +
            "PAN_I_WANT_A_BROKEN_VULKAN_DRIVER MESA_VK_IGNORE_CONFORMANCE_WARNING; " +
            "export MESA_LOADER_DRIVER_OVERRIDE=swrast GALLIUM_DRIVER=llvmpipe LIBGL_ALWAYS_SOFTWARE=1; " +
            "export GJS_DISABLE_JIT=1; " +
            "export doro_gpu_mode=software doro_gpu_capability=${mode.id}; "

    /**
     * 新版 universal 驱动是 Mali 的默认路径。只有 kbase `RAW_GPU_ID` 得到权威
     * arch 且明确小于 10 时，才选择旧驱动；探针缺失、内核 UAPI 不可用、认不出
     * arch 或候选 Vulkan 初始化失败都保留新版并记录明确原因，不再静默降级。
     *
     * Vulkan `deviceName` 只作为 `source=vk_name / authority=fallback_name` 的
     * 诊断信息，绝不参与 ICD 选择。`--vk` 只负责验证新版是否能枚举物理设备，
     * 结果写入日志供回归判断，不改变“新版默认”的选择。
     */
    private fun panvkIcdExports(): String {
        val d = "$"
        return buildString {
            append("doro_icd=$PANVK_ICD_NEWGEN; doro_arch=-1; doro_source=missing; ")
            append("doro_authority=missing; doro_probe_rc=127; doro_reason=default_newgen; ")
            append("doro_vk_rc=127; doro_vk_reason=not_run; ")
            append("if [ -x $GPU_PROBE ]; then ")
            append("if $GPU_PROBE $PANVK_NEWGEN_LIB >$PROBE_LOG 2>&1; then doro_probe_rc=0; ")
            append("else doro_probe_rc=$d?; fi; ")
            append("doro_arch=$d(sed -n 's/^status=ok .*arch=\\(-*[0-9][0-9]*\\).*/\\1/p' $PROBE_LOG | tail -n1); ")
            append("doro_source=$d(sed -n 's/.*source=\\([^ ]*\\).*/\\1/p' $PROBE_LOG | tail -n1); ")
            append("doro_authority=$d(sed -n 's/.*authority=\\([^ ]*\\).*/\\1/p' $PROBE_LOG | tail -n1); ")
            append("else printf \'status=err reason=missing_probe\\n\' >$PROBE_LOG; fi; ")
            append("doro_source=$d{doro_source:-missing}; ")
            append("doro_authority=$d{doro_authority:-missing}; ")
            append("doro_dep=missing; if [ -f $PANVK_ICD_NEWGEN ] && [ -f $PANVK_NEWGEN_LIB ] && ")
            append("[ -f $PANVK_NEWGEN_SPIRV ] && [ -f $PANVK_NEWGEN_WAYLAND ] && ")
            append("[ -f $PANVK_NEWGEN_XCB_DRI3 ] && [ -f $PANVK_NEWGEN_XCB_PRESENT ]; then doro_dep=ok; fi; ")
            append("if [ \"$d{doro_source}\" = kbase ] && [ \"$d{doro_authority}\" = authoritative_arch ]; then ")
            append("case $d{doro_arch:-none} in ")
            append("none|-1|'') doro_reason=no_arch_default_newgen ;; ")
            append("*) if [ $d{doro_arch} -ge 10 ] 2>/dev/null; then ")
            append("if [ \"$d{doro_dep}\" = ok ]; then ")
            append("if $GPU_PROBE --vk $PANVK_NEWGEN_LIB >$VK_PROBE_LOG 2>&1; then ")
            append("doro_vk_rc=0; doro_vk_reason=vk_enumerated; doro_reason=kbase_newgen_vk_enumerated; ")
            append("else doro_vk_rc=$d?; ")
            append("doro_vk_reason=$d(sed -n 's/.*vk_err=\\([^ ]*\\).*/\\1/p' $VK_PROBE_LOG | tail -n1); ")
            append("doro_vk_reason=$d{doro_vk_reason:-vk_probe_failed}; ")
            append("doro_reason=newgen_vk_unavailable_default_newgen; fi; ")
            append("else doro_reason=missing_newgen_runtime_libs_default_newgen; fi; ")
            append("else doro_icd=$PANVK_ICD; doro_reason=kbase_oldgen; fi ;; esac; ")
            append("else doro_reason=not_authoritative_kbase_default_newgen; fi; ")
            append("printf \'probe_rc=%s source=%s authority=%s arch=%s icd=%s reason=%s vk_rc=%s vk_reason=%s dep=%s\\n\' ")
            append("\"$d{doro_probe_rc}\" \"$d{doro_source}\" \"$d{doro_authority}\" ")
            append("\"$d{doro_arch}\" \"$d{doro_icd}\" \"$d{doro_reason}\" ")
            append("\"$d{doro_vk_rc}\" \"$d{doro_vk_reason}\" \"$d{doro_dep}\" >>$SELECTION_LOG; ")
            append("if [ \"$d{doro_icd}\" = \"$PANVK_ICD\" ]; then ")
            append("export PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1 ")
            append("MESA_VK_IGNORE_CONFORMANCE_WARNING=1; ")
            append("else unset PAN_I_WANT_A_BROKEN_VULKAN_DRIVER MESA_VK_IGNORE_CONFORMANCE_WARNING; fi; ")
            append("export VK_ICD_FILENAMES=$d{doro_icd} VK_DRIVER_FILES=$d{doro_icd}; ")
        }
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
