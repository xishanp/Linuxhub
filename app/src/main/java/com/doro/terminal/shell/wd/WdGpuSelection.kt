package com.doro.terminal.shell.wd

import java.io.File

/**
 * One line from `/tmp/doro-gpu-selection.log`, written by
 * [com.doro.terminal.shell.linux.GpuRuntimeEnvironment].
 *
 * The WD host-present routing is deliberately allowed only when the guest
 * kbase probe produced an authoritative arch. Device-name fallbacks never
 * select a different presentation backend.
 */
internal data class WdGpuSelection(
    val probeRc: Int,
    val source: String,
    val authority: String,
    val arch: Int,
    val icd: String,
    val reason: String,
) {
    val newgenMaliHostPresent: Boolean
        get() = probeRc == 0 &&
            source == "kbase" &&
            authority == "authoritative_arch" &&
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
