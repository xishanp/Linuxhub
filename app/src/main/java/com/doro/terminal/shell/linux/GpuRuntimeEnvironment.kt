package com.doro.terminal.shell.linux

import java.io.File

/**
 * Rendering policy for the Linux session.
 *
 * Mali/PanVK and Qualcomm/Turnip both have validated WD desktop paths.
 * Mali sessions inherit Zink -> PanVK -> kbase, with universal PanVK as the
 * default for arch >= 10 and FristOneRR only for authoritative arch <= 9.
 * Software remains the explicit fallback.
 */
internal object GpuRuntimeEnvironment {
    const val MODE_FILE = "/etc/doro-gpu-mode"

    /**
     * Reads the one shared GPU result written by the full desktop session.
     * Returns null when the shared result has not been created yet.
     */
    fun sharedMode(rootfsDir: File): GpuRenderMode? {
        val enabledFile = File(rootfsDir, "etc/doro-gpu-enabled")
        val enabled = runCatching {
            if (enabledFile.isFile) enabledFile.readText().trim() != "0" else true
        }.getOrDefault(true)
        if (!enabled) return GpuRenderMode.SOFTWARE
        val modeFile = File(rootfsDir, MODE_FILE.removePrefix("/"))
        if (!modeFile.isFile) return null
        return runCatching {
            GpuRenderMode.fromId(modeFile.readText())
        }.getOrNull()
    }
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
            append("else doro_icd=$PANVK_ICD; doro_reason=kbase_oldgen; doro_vk_rc=0; doro_vk_reason=oldgen_shared; fi ;; esac; ")
            append("else doro_reason=not_authoritative_kbase_default_newgen; fi; ")
            append("printf \'probe_rc=%s source=%s authority=%s arch=%s icd=%s reason=%s vk_rc=%s vk_reason=%s dep=%s\\n\' ")
            append("\"$d{doro_probe_rc}\" \"$d{doro_source}\" \"$d{doro_authority}\" ")
            append("\"$d{doro_arch}\" \"$d{doro_icd}\" \"$d{doro_reason}\" ")
            append("\"$d{doro_vk_rc}\" \"$d{doro_vk_reason}\" \"$d{doro_dep}\" >>$SELECTION_LOG; ")
            append("if [ \"$d{doro_icd}\" = \"$PANVK_ICD\" ]; then ")
            append("export PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1 ")
            append("MESA_VK_IGNORE_CONFORMANCE_WARNING=1; ")
            append("else unset PAN_I_WANT_A_BROKEN_VULKAN_DRIVER MESA_VK_IGNORE_CONFORMANCE_WARNING; fi; ")
            append("if [ \"$d{doro_vk_rc}\" = 0 ]; then ")
            append("export VK_ICD_FILENAMES=$d{doro_icd} VK_DRIVER_FILES=$d{doro_icd}; ")
            append("else unset VK_ICD_FILENAMES VK_DRIVER_FILES; fi; ")
        }
    }

    private fun panvkExports(): String {
        val d = "$"
        return "unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE " +
            "ZINK_DESCRIPTORS TU_DEBUG; " +
            "export DORO_GPU_RUNTIME=1 doro_gpu_mode=panvk doro_gpu_capability=panvk " +
            panvkIcdExports() +
            "if [ \"$d{doro_vk_rc}\" = 0 ]; then " +
            "export MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink " +
            "PANVK_DXVK_COMPAT=0 MESA_GLES_VERSION_OVERRIDE=3.2 " +
            "MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512M; " +
            "else " +
            "unset VK_ICD_FILENAMES VK_DRIVER_FILES PAN_I_WANT_A_BROKEN_VULKAN_DRIVER " +
            "MESA_VK_IGNORE_CONFORMANCE_WARNING; " +
            // Keep the hardware route explicit. Do not silently switch the
            // session to llvmpipe when a probe fails; logs must show the failure.
            "unset LIBGL_ALWAYS_SOFTWARE; " +
            "export MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink; " +
            "fi; " +
            "export GJS_DISABLE_JIT=1; "
    }

    private fun kgslExports(): String =
        "unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE " +
            "ZINK_DESCRIPTORS TU_DEBUG; " +
            "export DORO_GPU_RUNTIME=1 doro_gpu_mode=zink doro_gpu_capability=kgsl " +
            "MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink " +
            "GSK_RENDERER=cairo MESA_SHADER_CACHE_MAX_SIZE=512M; " +
            "export GJS_DISABLE_JIT=1; "

    private fun virglExports(): String =
        "unset MESA_LOADER_DRIVER_OVERRIDE VK_ICD_FILENAMES VK_DRIVER_FILES " +
            "LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE " +
            "FD_KGSL_ENABLE_DMABUF GSK_RENDERER; " +
            "export DORO_GPU_RUNTIME=1 doro_gpu_mode=virgl doro_gpu_capability=virgl " +
            "GALLIUM_DRIVER=virpipe VTEST_SOCKET=/tmp/.virgl_test; " +
            "export GJS_DISABLE_JIT=1; "

    /**
     * 唯一一套会话 GPU 策略。硬件模式直接继承共享的 /etc/husk/gpu-env，
     * 不再由会话脚本覆盖成 llvmpipe；只有显式 SOFTWARE 才允许软件导出。
     */
    fun sessionShell(mode: GpuRenderMode): String = gnomeSessionShell(mode)

    /**
     * GNOME 2.0 path. 所有硬件模式都由共享 GPU 结果驱动；只有显式 SOFTWARE
     * 才走 llvmpipe。
     */
    fun gnomeSessionShell(mode: GpuRenderMode): String =
        // `SAL_USE_VCLPLUGIN=gtk3` 以前由逐应用的 `doro-gpu-run` 包装设置，只给
        // LibreOffice 用（原生 GTK3 后端，否则会落到需要 X11 的 gen 后端）。
        // 包装层整体去掉之后改成会话级导出：只有 LibreOffice 会读它。
        (when (mode) {
            GpuRenderMode.PANVK -> panvkExports()
            GpuRenderMode.KGSL, GpuRenderMode.ZINK -> kgslExports()
            GpuRenderMode.VIRGL -> virglExports()
            GpuRenderMode.SOFTWARE -> gnomeSoftwareExports(mode)
        }) + "export SAL_USE_VCLPLUGIN=gtk3; "

    /**
     * 独立应用会话的 GPU 入口：只记录继承关系，不运行第二套 GPU 选择。
     *
     * `/etc/husk/gpu-env` 由完整桌面生成，Husk loader 在进入 guest 进程时
     * 已经把它注入整棵进程树。这里不能再调用 [gnomeSessionShell]（那会再次
     * 执行 `husk-gpu-probe`、重写 VK_ICD_FILENAMES / MESA / GALLIUM），也不能
     * unset 或覆盖任何 GPU 变量；只保留独立的 LibreOffice 非 GPU 导出。
     */
    fun inheritedGuestSessionShell(mode: GpuRenderMode): String =
        // /etc/husk/gpu-env is generated by the full desktop and injected by
        // the Husk loader into the whole guest process tree. Do not probe,
        // select, unset or overwrite any GPU variable here. The only export
        // below is the non-GPU LibreOffice toolkit choice.
        "printf 'gpu=inherit mode=%s\\n' " + quoteShell(mode.id) + " >&2; " +
            "export SAL_USE_VCLPLUGIN=gtk3; "

    private fun quoteShell(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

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
            "  zink|kgsl)\n" +
            "    unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE " +
            "ZINK_DESCRIPTORS TU_DEBUG\n" +
            "    export DORO_GPU_RUNTIME=1 doro_gpu_mode=zink doro_gpu_capability=kgsl " +
            "MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink " +
            "GSK_RENDERER=cairo MESA_SHADER_CACHE_MAX_SIZE=512M\n" +
            "    return 0\n" +
            "    ;;\n" +
            "  virgl)\n" +
            "    unset MESA_LOADER_DRIVER_OVERRIDE VK_ICD_FILENAMES VK_DRIVER_FILES " +
            "LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT LIBGL_DRI3_DISABLE " +
            "FD_KGSL_ENABLE_DMABUF GSK_RENDERER\n" +
            "    export DORO_GPU_RUNTIME=1 doro_gpu_mode=virgl doro_gpu_capability=virgl " +
            "GALLIUM_DRIVER=virpipe VTEST_SOCKET=/tmp/.virgl_test\n" +
            "    return 0\n" +
            "    ;;\n" +
            "  software)\n" +
            "    " + legacySoftwareExports().trimEnd().replace("; ", "\n").replace(";", "") + "\n" +
            "    export doro_gpu_mode=software doro_gpu_capability=software\n" +
            "    return 0\n" +
            "    ;;\n" +
            "esac\n" +
            "return 0\n"
}
