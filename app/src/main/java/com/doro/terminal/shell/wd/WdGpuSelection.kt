package com.doro.terminal.shell.wd

import java.io.File

/**
 * One line from `/tmp/doro-gpu-selection.log`, written by
 * [com.doro.terminal.shell.linux.GpuRuntimeEnvironment].
 *
 * The WD host-present routing follows the guest's explicit ICD choice. A
 * device-name fallback is diagnostic only and never selects a backend.
 */
internal data class WdGpuSelection(
    val probeRc: Int,
    val source: String,
    val authority: String,
    val arch: Int,
    val icd: String,
    val reason: String,
) {
    /** A complete kbase result, not the shell's temporary default_newgen line. */
    val isAuthoritativeArch: Boolean
        get() = probeRc == 0 &&
            source == "kbase" &&
            authority == "authoritative_arch" &&
            arch >= 0

    val isAuthoritativeOldgen: Boolean
        get() = isAuthoritativeArch &&
            arch <= 9 &&
            icd.endsWith("husk_panvk_guest.json")

    val newgenMaliHostPresent: Boolean
        get() = isAuthoritativeArch &&
            arch >= 10 &&
            icd.endsWith("husk_panvk_newgen.json")
}

internal object WdGpuSelectionLog {
    private const val PREFIX = "probe_rc="

    fun parse(line: String?): WdGpuSelection? {
        if (line.isNullOrBlank() || !line.startsWith(PREFIX)) return null
        val fields = line.trim().split(Regex("\\s+"))
            .mapNotNull { token ->
                val at = token.indexOf('=')
                if (at <= 0) null else token.substring(0, at) to token.substring(at + 1)
            }
            .toMap()
        return WdGpuSelection(
            probeRc = fields["probe_rc"]?.toIntOrNull() ?: return null,
            source = fields["source"] ?: return null,
            authority = fields["authority"] ?: return null,
            arch = fields["arch"]?.toIntOrNull() ?: return null,
            icd = fields["icd"] ?: return null,
            reason = fields["reason"] ?: return null,
        )
    }

    /** The newest complete selection line wins; partial/stale diagnostics are ignored. */
    fun latest(file: File): WdGpuSelection? = runCatching {
        if (!file.isFile) return@runCatching null
        file.useLines { lines ->
            lines.toList().asReversed().firstNotNullOfOrNull(::parse)
        }
    }.getOrNull()
}

/**
 * Host-present routing is intentionally a tri-state policy:
 * - Mali defaults to the newgen host-AHB path immediately, even when probe
 *   data is missing or late;
 * - only a successful authoritative probe that explicitly selected the old
 *   ICD keeps the proven direct path;
 * - authoritative or non-authoritative newgen data uses host AHB on Mali;
 * - Qualcomm never enters this policy.
 */
internal fun shouldUseHostPresent(
    selection: WdGpuSelection?,
    maliFamily: Boolean,
): Boolean {
    if (!maliFamily) return false
    if (selection == null) return true
    return !selection.isAuthoritativeOldgen
}
