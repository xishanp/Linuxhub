package com.java.myapplication

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import com.doro.terminal.shell.linux.ContainerPaths
import com.doro.terminal.shell.linux.GpuRuntimeEnvironment
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.linux.NetworkDiagnostics

/**
 * DUMP-protected, adb-only bridge for cross-user backend diagnostics.
 *
 * Secondary Android users have separate scoped-storage namespaces, so the
 * normal /sdcard self-check dropbox cannot be reached from the primary adb
 * shell. This provider lets the app process execute the same container command
 * API and return the result over Binder. Normal third-party apps cannot call it:
 * the provider is guarded by android.permission.DUMP.
 */
class DiagnosticsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val manager = LinuxContainerManager(requireNotNull(context))
        return when (method) {
            "status" -> status(manager)
            "execute" -> execute(manager, arg, extras)
            "networkDiagnostics" -> networkDiagnostics(arg)
            else -> bundleResult(2, "unknown diagnostics method: $method")
        }
    }

    /** adb: content call --uri content://com.linuxhub.myth.diagnostics --method networkDiagnostics */
    private fun networkDiagnostics(arg: String?): Bundle {
        val app = requireNotNull(context)
        val wantExport = arg?.trim().equals("export", ignoreCase = true)
        val text = if (wantExport) {
            val (report, file) = NetworkDiagnostics.collectAndExport(app)
            if (file != null) "$report\nEXPORTED=${file.path}\n" else "$report\nEXPORTED=FAILED\n"
        } else {
            NetworkDiagnostics.collect(app)
        }
        return bundleResult(0, text)
    }

    private fun status(manager: LinuxContainerManager): Bundle {
        val config = manager.loadConfig()
        val diagnostics = manager.initializationDiagnostics()
        return Bundle().apply {
            putInt("exitCode", 0)
            putBoolean("initialized", manager.isInitialized())
            putBoolean("systemUsable", manager.hasUsableSystem())
            putString("username", config?.username.orEmpty())
            val sharedGpu = GpuRuntimeEnvironment.sharedMode(ContainerPaths(requireNotNull(context)).rootfsDir)
            // The persisted profile is only the old UI field; the shared file is
            // the result the sessions actually inherit. Prefer it for probes.
            putString("gpuProfile", sharedGpu?.toProfile()?.id ?: config?.gpuProfile?.id.orEmpty())
            putString("gpuMode", sharedGpu?.id.orEmpty())
            putString("completedStep", diagnostics.completedStep.orEmpty())
            putString("failedMessage", diagnostics.failedMessage.orEmpty())
            putString("logPath", diagnostics.logPath)
            putString(
                "logTailB64",
                Base64.encodeToString(
                    diagnostics.logTail.joinToString("\n").toByteArray(Charsets.UTF_8),
                    Base64.NO_WRAP,
                ),
            )
        }
    }

    private fun execute(
        manager: LinuxContainerManager,
        arg: String?,
        extras: Bundle?,
    ): Bundle {
        val command = runCatching {
            if (!arg.isNullOrBlank()) {
                String(Base64.decode(arg, Base64.DEFAULT), Charsets.UTF_8)
            } else {
                extras?.getString(EXTRA_COMMAND).orEmpty()
            }
        }.getOrElse { error ->
            return bundleResult(2, "command decode failed: ${error.message}")
        }
        if (command.isBlank()) {
            return bundleResult(2, "empty command")
        }
        val timeoutMs = (extras?.getInt(EXTRA_TIMEOUT_MS, 300_000) ?: 300_000)
            .coerceIn(1_000, 300_000)
            .toLong()
        val maxOutputChars = (extras?.getInt(EXTRA_MAX_OUTPUT_CHARS, 1_000_000) ?: 1_000_000)
            .coerceIn(1_024, 1_000_000)
        val result = manager.executeContainerCommand(command, timeoutMs, maxOutputChars)
        return bundleResult(
            exitCode = result.exitCode,
            output = result.output,
            timedOut = result.timedOut,
            truncated = result.truncated,
            durationMs = result.durationMs,
        )
    }

    private fun bundleResult(
        exitCode: Int,
        output: String,
        timedOut: Boolean = false,
        truncated: Boolean = false,
        durationMs: Long = 0L,
    ): Bundle = Bundle().apply {
        putInt("exitCode", exitCode)
        putString(
            "outputB64",
            Base64.encodeToString(output.toByteArray(Charsets.UTF_8), Base64.NO_WRAP),
        )
        putBoolean("timedOut", timedOut)
        putBoolean("truncated", truncated)
        putLong("durationMs", durationMs)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY_SUFFIX = ".diagnostics"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_TIMEOUT_MS = "timeoutMs"
        const val EXTRA_MAX_OUTPUT_CHARS = "maxOutputChars"
    }
}
