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

    private val panvkGuestDrivers = listOf(
        PANVK_ICD to "usr/lib/aarch64-linux-gnu/libvulkan_panfrost_husk.so",
        "usr/share/vulkan/icd.d/husk_panvk_frist370_execva.json" to
            "usr/lib/aarch64-linux-gnu/libvulkan_panfrost_x11.so",
        "usr/share/vulkan/icd.d/panfrost_icd.json" to
            "usr/lib/aarch64-linux-gnu/libvulkan_panfrost.so",
    )
    private val virglGuestDrivers = listOf(
        "usr/lib/aarch64-linux-gnu/dri/virtio_gpu_dri.so",
        "usr/lib/aarch64-linux-gnu/dri/virpipe_dri.so",
    )

    fun select(
        gpuIdentity: String,
        hasKgslDevice: Boolean,
        hasDriverStack: Boolean,
        hasVirglGuestStack: Boolean = false,
        hasMaliDevice: Boolean = false,
        hasPanvkGuestStack: Boolean = false,
    ): GpuRenderMode = when {
        isQualcomm(gpuIdentity) && hasKgslDevice && hasDriverStack -> GpuRenderMode.ZINK
        isMali(gpuIdentity) && hasMaliDevice && hasPanvkGuestStack -> GpuRenderMode.PANVK
        isMediaTek(gpuIdentity) && hasVirglGuestStack -> GpuRenderMode.VIRGL
        else -> GpuRenderMode.SOFTWARE
    }

    fun resolve(profile: GpuProfile, rootfsDir: File): GpuRenderMode {
        val detected = detect(rootfsDir)
        return when (profile) {
            GpuProfile.AUTO -> detected
            GpuProfile.QUALCOMM -> detected.takeIf { it == GpuRenderMode.ZINK } ?: GpuRenderMode.SOFTWARE
            GpuProfile.MEDIATEK -> detected.takeIf {
                it == GpuRenderMode.PANVK || it == GpuRenderMode.VIRGL
            } ?: GpuRenderMode.SOFTWARE
            GpuProfile.SOFTWARE -> GpuRenderMode.SOFTWARE
        }
    }

    fun detect(rootfsDir: File): GpuRenderMode {
        val identity = hardwareIdentity()
        val driverStack = listOf(KGSL_DRI, TURNIP_DRIVER, TURNIP_ICD)
            .all { File(rootfsDir, it).isFile }
        // Device nodes are character devices, so File.isFile() cannot be used.
        val kgslDevice = isUsableKgslDevice(File(KGSL_DEVICE))
        val maliDevice = isUsableMaliDevice(File(MALI_DEVICE))
        val virglGuest = hasVirglGuestDriver(rootfsDir)
        val panvkGuest = hasPanvkGuestDriver(rootfsDir)
        return select(
            gpuIdentity = identity,
            hasKgslDevice = kgslDevice,
            hasDriverStack = driverStack,
            hasVirglGuestStack = virglGuest,
            hasMaliDevice = maliDevice,
            hasPanvkGuestStack = panvkGuest,
        )
    }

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

    fun hasVirglGuestDriver(rootfsDir: File): Boolean =
        virglGuestDrivers.any { File(rootfsDir, it).isFile }

    fun hasPanvkGuestDriver(rootfsDir: File): Boolean =
        panvkGuestDrivers.any { (icd, library) ->
            File(rootfsDir, icd).isFile && File(rootfsDir, library).isFile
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
        identity.contains("mali", ignoreCase = true)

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
