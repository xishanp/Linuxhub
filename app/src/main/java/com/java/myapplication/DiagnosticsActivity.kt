package com.java.myapplication

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.doro.terminal.shell.L10n
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import com.doro.terminal.shell.apps.GuestAppSession
import com.doro.terminal.shell.apps.GuestGuiApps
import com.doro.terminal.shell.desktop.DesktopSessionService
import com.doro.terminal.shell.linux.GpuProfile
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.linux.SetupCatalog
import java.io.File

/**
 * Shell-only entry point for repeatable device diagnostics.
 *
 * Protected by android.permission.DUMP in the manifest: adb shell can invoke it,
 * normal apps cannot. It can start the real desktop or run the existing
 * initialization engine without coordinate-based UI automation.
 */
class DiagnosticsActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(L10n.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when {
            intent?.getBooleanExtra(EXTRA_START_DESKTOP, false) == true -> startDesktop()
            intent?.getBooleanExtra(EXTRA_INITIALIZE_CONTAINER, false) == true -> initializeContainer()
            intent?.getStringExtra(EXTRA_GUEST_APP) != null -> startGuestApp(intent.getStringExtra(EXTRA_GUEST_APP)!!)
            else -> writeText(COMMAND_RESULT_FILE, "ignored\n")
        }
        finish()
    }

    private fun startDesktop() {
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
        writeText("linuxhub-diagnostics-start.txt", "ok\nrequested_start_desktop=true\n")
    }

    /**
     * Runs the exact production initialization path on a clean app data dir.
     *
     * This is intentionally not a reset API: the caller must clear app data
     * first. Keeping reset outside the app makes the destructive boundary
     * explicit and prevents this diagnostic entry from deleting user data by
     * itself.
     */
    private fun initializeContainer() {
        val username = intent?.getStringExtra(EXTRA_INIT_USERNAME)?.trim().orEmpty()
        val resultDir = getExternalFilesDir(null) ?: filesDir
        val password = runCatching {
            val inline = intent?.getStringExtra(EXTRA_INIT_PASSWORD).orEmpty()
            if (inline.isNotEmpty()) {
                inline
            } else {
                val secretPath = intent?.getStringExtra(EXTRA_INIT_PASSWORD_FILE).orEmpty()
                require(secretPath.isNotBlank()) { "password extra is missing" }
                val secret = File(secretPath).canonicalFile
                val root = resultDir.canonicalFile
                require(secret.path.startsWith(root.path + File.separator)) {
                    "password file is outside diagnostics directory"
                }
                secret.readText().trimEnd('\n', '\r')
            }
        }.getOrElse { error ->
            writeText(INIT_RESULT_FILE, "INITIALIZE_FAIL ${error.message.orEmpty()}\n")
            writeText(INIT_RC_FILE, "2\n")
            return
        }
        val progressFile = File(resultDir, INIT_PROGRESS_FILE)
        val outputFile = File(resultDir, INIT_RESULT_FILE)
        val rcFile = File(resultDir, INIT_RC_FILE)

        if (username.isBlank() || password.length < 6) {
            writeText(INIT_RESULT_FILE, "INITIALIZE_FAIL username_blank_or_password_too_short\n")
            writeText(INIT_RC_FILE, "2\n")
            return
        }

        writeText(INIT_PROGRESS_FILE, "stage=bootstrap\n")
        writeText(INIT_RESULT_FILE, "INITIALIZE_STARTED username=$username\n")
        writeText(INIT_RC_FILE, "")

        // The activity finishes immediately, so keep the same process alive via
        // the existing foreground service while the long initialization runs.
        DesktopSessionService.start(applicationContext)
        Thread({
            val startedAt = System.nanoTime()
            try {
                val manager = LinuxContainerManager(applicationContext)
                check(!manager.isInitialized()) {
                    "container already initialized; refusing to overwrite it"
                }
                val config = manager.initialize(
                    username,
                    password.toCharArray(),
                    SetupCatalog.resolveSelection(emptySet()),
                    GpuProfile.AUTO,
                ) { progress ->
                    runCatching {
                        progressFile.writeText(
                            "stage=initialize\n" +
                                "percent=${progress.percent}\n" +
                                "fraction=${progress.fraction ?: ""}\n" +
                                "message=${progress.message.replace('\n', ' ')}\n"
                        )
                    }
                }
                runCatching {
                    com.doro.terminal.shell.linux.HuskBridgeController.ensureStarted(applicationContext)
                }
                runCatching {
                    com.doro.terminal.shell.wd.KeyInterceptor.launch(applicationContext)
                }
                val durationMs = (System.nanoTime() - startedAt) / 1_000_000
                writeText(
                    INIT_PROGRESS_FILE,
                    "stage=complete\npercent=100\nmessage=" + tr(R.string.ui_diag_init_complete) + "\n",
                )
                writeText(
                    INIT_RESULT_FILE,
                    "INITIALIZE_OK\n" +
                        "username=${config.username}\n" +
                        "gpuProfile=${config.gpuProfile.id}\n" +
                        "durationMs=$durationMs\n",
                )
                writeText(INIT_RC_FILE, "0\n")
            } catch (error: Throwable) {
                writeText(
                    INIT_PROGRESS_FILE,
                    "stage=failed\nmessage=${error.message.orEmpty().replace('\n', ' ')}\n",
                )
                writeText(
                    INIT_RESULT_FILE,
                    "INITIALIZE_FAIL\n${error.stackTraceToString()}\n",
                )
                writeText(INIT_RC_FILE, "1\n")
            }
        }, "linuxhub-diagnostics-init").start()
    }

    /**
     * P0 探针入口：只读运行一个最小会话（mutter --wd + 一个 DEB 应用），不启动
     * gnome-shell。`desktop_id` 传 `.desktop` 文件名（含 .desktop 或不含都行）。
     */
    private fun startGuestApp(desktopId: String) {
        val resultDir = getExternalFilesDir(null) ?: filesDir
        val out = File(resultDir, GUEST_APP_RESULT_FILE)
        val rcFile = File(resultDir, GUEST_APP_RC_FILE)
        out.writeText("GUEST_APP_STARTING desktop=$desktopId\n")
        rcFile.writeText("")
        Thread({
            try {
                val manager = LinuxContainerManager(applicationContext)
                val entries = GuestGuiApps.list(applicationContext)
                val entry = entries.firstOrNull {
                    it.source == desktopId || it.source.removeSuffix(".desktop") == desktopId
                } ?: error(tr(R.string.ui_diag_guest_no_desktop, desktopId, entries.size))
                val target = GuestAppSession.targetOf(entry) ?: error(tr(R.string.ui_diag_guest_no_exec, entry.source))
                val status = GuestAppSession.start(applicationContext, target)
                out.appendText("GUEST_APP_STARTED running=${status.running} target=${target.desktopId} exec=${target.exec}\n")
                rcFile.writeText("0\n")
            } catch (error: Throwable) {
                out.appendText("GUEST_APP_FAIL\n${error.stackTraceToString()}\n")
                rcFile.writeText("1\n")
            }
        }, "linuxhub-guest-app-probe").start()
    }

    private fun writeText(name: String, text: String) {
        val dir = getExternalFilesDir(null) ?: filesDir
        runCatching {
            dir.mkdirs()
            File(dir, name).writeText(text)
        }
    }

    companion object {
        const val EXTRA_START_DESKTOP = "start_desktop"
        const val EXTRA_INITIALIZE_CONTAINER = "initialize_container"
        const val EXTRA_INIT_USERNAME = "init_username"
        const val EXTRA_INIT_PASSWORD = "init_password"
        const val EXTRA_INIT_PASSWORD_FILE = "init_password_file"

        const val COMMAND_RESULT_FILE = "linuxhub-diagnostics-command.out"
        const val INIT_PROGRESS_FILE = "linuxhub-diagnostics-init.progress"
        const val INIT_RESULT_FILE = "linuxhub-diagnostics-init.out"
        const val INIT_RC_FILE = "linuxhub-diagnostics-init.rc"

        const val EXTRA_GUEST_APP = "guest_app_desktop_id"
        const val GUEST_APP_RESULT_FILE = "linuxhub-guest-app.out"
        const val GUEST_APP_RC_FILE = "linuxhub-guest-app.rc"
    }
}
