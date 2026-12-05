package com.java.myapplication

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import java.io.File

/**
 * Shell-only entry point for repeatable device diagnostics.
 *
 * Protected by android.permission.DUMP in the manifest: adb shell can invoke it,
 * normal apps cannot. It opens MainActivity directly on the local desktop page,
 * which starts the real renderer/session without coordinate-based taps.
 */
class DiagnosticsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val startDesktop = intent?.getBooleanExtra(EXTRA_START_DESKTOP, false) == true
        if (startDesktop) {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                    putExtra(EXTRA_START_DESKTOP, true)
                }
            )
            writeResult("ok\nrequested_start_desktop=true\n")
        } else {
            writeResult("ignored\n")
        }
        finish()
    }

    private fun writeResult(text: String) {
        val dir = getExternalFilesDir(null) ?: filesDir
        runCatching {
            dir.mkdirs()
            File(dir, "linuxhub-diagnostics-start.txt").writeText(text)
        }
    }

    companion object {
        const val EXTRA_START_DESKTOP = "start_desktop"
    }
}
