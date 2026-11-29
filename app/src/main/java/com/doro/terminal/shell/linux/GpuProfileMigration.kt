package com.doro.terminal.shell.linux

/**
 * One-time migration from the pre-PanVK AUTO -> SOFTWARE fallback.
 *
 * A marker is written after the first migration so a user who later chooses
 * SOFTWARE explicitly is never overridden again.
 */
internal object GpuProfileMigration {
    fun resolve(
        requested: GpuProfile,
        enabled: Boolean,
        markerExists: Boolean,
        detected: GpuRenderMode,
    ): GpuProfile {
        if (!enabled || requested != GpuProfile.SOFTWARE || markerExists) return requested
        return if (detected == GpuRenderMode.PANVK) GpuProfile.MEDIATEK else requested
    }
}
