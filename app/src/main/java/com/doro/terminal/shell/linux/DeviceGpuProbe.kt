package com.doro.terminal.shell.linux

import android.os.Build
import java.io.File

internal enum class GpuRenderMode(val id: String) {
    ZINK("zink"),
    KGSL("kgsl"),
    PANVK("panvk"),
    VIRGL("virgl"),
    SOFTWARE("software");

    val isHardware: Boolean
        get() = this != SOFTWARE

    fun toProfile(): GpuProfile = when (this) {
        ZINK, KGSL -> GpuProfile.QUALCOMM
        PANVK, VIRGL -> GpuProfile.MEDIATEK
        SOFTWARE -> GpuProfile.SOFTWARE
    }

    companion object {
        val DEFAULT = SOFTWARE

        fun fromId(value: String?): GpuRenderMode =
            entries.firstOrNull { it.id == value?.trim()?.lowercase() } ?: DEFAULT
    }
}

/**
 * Selects a renderer only when the host device and guest driver stack both agree.
 *
 * Qualcomm uses Zink -> Turnip -> KGSL. Mali uses Zink -> PanVK -> kbase and is
 * selected only when /dev/mali0 is accessible and a complete guest ICD/library
 * pair exists. MediaTek VirGL remains the final hardware fallback for devices
 * that expose only a virtio/virpipe stack.
 */
internal object DeviceGpuProbe {
    private const val KGSL_DEVICE = "/dev/kgsl-3d0"
    private const val MALI_DEVICE = "/dev/mali0"
    private const val KGSL_DRI = "usr/lib/aarch64-linux-gnu/dri/kgsl_dri.so"
    private const val TURNIP_DRIVER = "usr/lib/aarch64-linux-gnu/libvulkan_freedreno.so"
    private const val TURNIP_ICD = "usr/share/vulkan/icd.d/freedreno_icd.aarch64.json"

    internal const val PANVK_ICD =
        "usr/share/vulkan/icd.d/husk_panvk_guest.json"
    internal const val PANVK_NEWGEN_ICD =
        "usr/share/vulkan/icd.d/husk_panvk_newgen.json"
    internal const val PANVK_NEWGEN_LIB =
        "usr/lib/aarch64-linux-gnu/libvulkan_panfrost_newgen.so"
    internal const val PANVK_NEWGEN_SPIRV =
        "usr/lib/aarch64-linux-gnu/libSPIRV-Tools.so"
    internal val PANVK_NEWGEN_RUNTIME_LIBS = listOf(
        PANVK_NEWGEN_SPIRV,
        "usr/lib/aarch64-linux-gnu/libwayland-client.so.0",
        "usr/lib/aarch64-linux-gnu/libxcb-dri3.so.0",
        "usr/lib/aarch64-linux-gnu/libxcb-present.so.0",
    )

    private val panvkGuestDrivers = listOf(
        PANVK_ICD to "usr/lib/aarch64-linux-gnu/libvulkan_panfrost_husk.so",
        PANVK_NEWGEN_ICD to PANVK_NEWGEN_LIB,
        "usr/share/vulkan/icd.d/husk_panvk_frist370_execva.json" to
            "usr/lib/aarch64-linux-gnu/libvulkan_panfrost_x11.so",
        "usr/share/vulkan/icd.d/panfrost_icd.json" to
            "usr/lib/aarch64-linux-gnu/libvulkan_panfrost.so",
    )
    private val virglGuestDrivers = listOf(
        "usr/lib/aarch64-linux-gnu/dri/virtio_gpu_dri.so",
        "usr/lib/aarch64-linux-gnu/dri/virpipe_dri.so",
    )

    data class Detection(
        val mode: GpuRenderMode,
        val identity: String,
        val kgslDevice: Boolean,
        val maliDevice: Boolean,
        val qualcommStack: Boolean,
        val panvkStack: Boolean,
        val virglStack: Boolean,
    )

    fun select(
        gpuIdentity: String,
        hasKgslDevice: Boolean,
        hasDriverStack: Boolean,
        hasVirglGuestStack: Boolean = false,
        hasMaliDevice: Boolean = false,
        hasPanvkGuestStack: Boolean = false,
    ): GpuRenderMode {
        // Device nodes are stronger evidence than Android's model strings.
        // A device may report a generic SoC name while still exposing a usable
        // /dev/mali0 or /dev/kgsl-3d0; that must not silently force software.
        val preferMali = when {
            hasMaliDevice && !hasKgslDevice -> true
            hasKgslDevice && !hasMaliDevice -> false
            isMali(gpuIdentity) || isMediaTek(gpuIdentity) -> true
            isQualcomm(gpuIdentity) -> false
            else -> hasMaliDevice && hasPanvkGuestStack
        }
        return when {
            preferMali && hasMaliDevice && hasPanvkGuestStack -> GpuRenderMode.PANVK
            !preferMali && hasKgslDevice && hasDriverStack -> GpuRenderMode.ZINK
            isMediaTek(gpuIdentity) && hasVirglGuestStack -> GpuRenderMode.VIRGL
            // Identity strings can be absent or wrong on vendor ROMs. If the
            // kernel node and a complete guest stack are present, trust them.
            hasMaliDevice && hasPanvkGuestStack -> GpuRenderMode.PANVK
            hasKgslDevice && hasDriverStack -> GpuRenderMode.ZINK
            else -> GpuRenderMode.SOFTWARE
        }
    }

    fun resolve(profile: GpuProfile, rootfsDir: File): GpuRenderMode =
        resolve(profile, detect(rootfsDir))

    fun resolve(profile: GpuProfile, detected: GpuRenderMode): GpuRenderMode =
        when (profile) {
            GpuProfile.AUTO -> detected
            GpuProfile.QUALCOMM -> detected.takeIf { it == GpuRenderMode.ZINK } ?: GpuRenderMode.SOFTWARE
            GpuProfile.MEDIATEK -> detected.takeIf {
                it == GpuRenderMode.PANVK || it == GpuRenderMode.VIRGL
            } ?: GpuRenderMode.SOFTWARE
            GpuProfile.SOFTWARE -> GpuRenderMode.SOFTWARE
        }

    fun detectDetails(rootfsDir: File): Detection {
        val identity = hardwareIdentity()
        val driverStack = listOf(KGSL_DRI, TURNIP_DRIVER, TURNIP_ICD)
            .all { File(rootfsDir, it).isFile }
        // Device nodes are character devices, so File.isFile() cannot be used.
        val kgslDevice = isUsableKgslDevice(File(KGSL_DEVICE))
        val maliDevice = isUsableMaliDevice(File(MALI_DEVICE))
        val virglGuest = hasVirglGuestDriver(rootfsDir)
        val panvkGuest = hasPanvkGuestDriver(rootfsDir)
        val mode = select(
            gpuIdentity = identity,
            hasKgslDevice = kgslDevice,
            hasDriverStack = driverStack,
            hasVirglGuestStack = virglGuest,
            hasMaliDevice = maliDevice,
            hasPanvkGuestStack = panvkGuest,
        )
        return Detection(
            mode = mode,
            identity = identity,
            kgslDevice = kgslDevice,
            maliDevice = maliDevice,
            qualcommStack = driverStack,
            panvkStack = panvkGuest,
            virglStack = virglGuest,
        )
    }

    fun detect(rootfsDir: File): GpuRenderMode = detectDetails(rootfsDir).mode

    fun hardwareIdentity(): String = buildList {
        add(readProperty("ro.hardware.egl"))
        add(readProperty("ro.hardware.vulkan"))
        add(readProperty("ro.soc.manufacturer"))
        add(readProperty("ro.soc.model"))
        add(Build.HARDWARE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Build.SOC_MANUFACTURER)
            add(Build.SOC_MODEL)
        }
    }.filter(String::isNotBlank).joinToString(" ")

    /**
     * Host-side family check for presentation routing only. It does not choose
     * the Vulkan ICD or override the authoritative guest probe.
     */
    fun isMaliFamily(): Boolean {
        val identity = hardwareIdentity()
        return isMali(identity) || isUsableMaliDevice(File(MALI_DEVICE))
    }

    fun hasVirglGuestDriver(rootfsDir: File): Boolean =
        virglGuestDrivers.any { File(rootfsDir, it).isFile }

    fun hasPanvkGuestDriver(rootfsDir: File): Boolean =
        panvkGuestDrivers.any { (icd, library) ->
            val baseReady = File(rootfsDir, icd).isFile && File(rootfsDir, library).isFile
            if (!baseReady) false
            else if (library != PANVK_NEWGEN_LIB) true
            else PANVK_NEWGEN_RUNTIME_LIBS.all { File(rootfsDir, it).isFile }
        }

    internal fun isUsableKgslDevice(file: File): Boolean =
        file.exists() && file.canRead() && file.canWrite()

    internal fun isUsableMaliDevice(file: File): Boolean =
        file.exists() && file.canRead() && file.canWrite()

    private fun isQualcomm(identity: String): Boolean =
        identity.contains("adreno", ignoreCase = true) ||
            identity.contains("qualcomm", ignoreCase = true) ||
            identity.contains("qti", ignoreCase = true)

    private fun isMali(identity: String): Boolean =
        identity.contains("mali", ignoreCase = true) ||
            identity.contains("immortalis", ignoreCase = true) ||
            identity.contains("panfrost", ignoreCase = true)

    private fun isMediaTek(identity: String): Boolean =
        identity.contains("mediatek", ignoreCase = true) ||
            identity.contains("dimensity", ignoreCase = true) ||
            identity.contains("mtk", ignoreCase = true) ||
            (identity.contains("mali", ignoreCase = true) &&
                identity.contains("mt", ignoreCase = true))

    private fun readProperty(name: String): String = runCatching {
        ProcessBuilder("getprop", name).start().let { process ->
            val value = process.inputStream.bufferedReader().use { it.readText().trim() }
            process.waitFor()
            value
        }
    }.getOrDefault("")
}
