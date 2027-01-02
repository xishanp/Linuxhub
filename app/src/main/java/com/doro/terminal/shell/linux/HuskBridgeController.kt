package com.doro.terminal.shell.linux

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import java.io.File

/**
 * Starts the native hardware helper (`husk-bridges`) that backs the guest's
 * camera / microphone / speaker / sensors / GNSS.
 *
 * The helper inherits the host app UID, so Camera2, AAudio, the NDK sensor
 * manager and the Android location service see exactly the permissions the
 * user granted to the host app; it does not gain privileges of its own.
 */
object HuskBridgeController {
    private const val TAG = "HuskBridge"
    private const val ASSET = "husk/arm64-v8a/husk-bridges"
    private const val LOCATION_PERIOD_MS = 5_000L

    data class Status(
        val available: Boolean,
        val running: Boolean,
        val logPath: String?,
    )

    @Volatile private var process: Process? = null
    @Volatile private var locationThread: Thread? = null

    fun status(context: Context): Status {
        // The hardware helper (`husk-bridges`) ships in every build and runs
        // under the same app UID, so the published app uses Camera2 / AAudio /
        // sensors / location with exactly the permissions the user granted —
        // it gains no privilege of its own.
        val available = File(context.filesDir, "linux/runtime/husk-bridges").exists() ||
            File(context.filesDir, "linux/distributions/ubuntu-24.04/rootfs").isDirectory
        return Status(
            available = available,
            running = process?.isAlive == true,
            logPath = File(context.filesDir, "linux/logs/husk-bridges.log").absolutePath,
        )
    }

    fun restart(context: Context) {
        stop()
        ensureStarted(context)
    }

    fun stop() {
        synchronized(this) {
            process?.let { managed ->
                managed.destroy()
                if (managed.isAlive) managed.destroyForcibly()
            }
            process = null
            pruneStaleHelpers()
        }
    }

    fun ensureStarted(context: Context) {
        val app = context.applicationContext
        // Runs in the published app too: the helper is bundled, inherits this
        // app's UID, and only reaches hardware the user has already allowed.
        synchronized(this) {
            ensureLocationThread(app)
            val current = process
            if (current != null && current.isAlive) return

            // An app update or activity restart can leave the helper from the
            // previous process behind. It is the same UID, so remove only the
            // stale `husk-bridges` helper and keep this one authoritative.
            pruneStaleHelpers()
            val files = app.filesDir
            val rootfs = File(files, "linux/distributions/ubuntu-24.04/rootfs")
            if (!rootfs.isDirectory) return

            runCatching {
                val helper = installHelper(app)
                val log = File(files, "linux/logs/husk-bridges.log")
                log.parentFile?.mkdirs()
                val started = ProcessBuilder(helper.absolutePath)
                    .directory(rootfs)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
                    .apply {
                        environment()["HUSK_FILES"] = files.absolutePath
                        environment()["HUSK_ROOTFS"] = rootfs.absolutePath
                        // 不传 HUSK_PARENT_PID：厂商「应用速启」会在用户无感时换掉
                        // 进程（同一 UI 换 pid），helper 记录的原父 pid 随即消失，
                        // 于是自检「父进程没了」→ exit(0)，相机/音频随手就没。
                        // 生命周期改由 pruneStaleHelpers() 在下次启动时按 UID 收尸。
                    }
                    .start()
                if (!started.isAlive) error(tr(R.string.final_bridge_exited_on_start))
                process = started
                Log.i(TAG, "bridge helper started")
                Thread({
                    val rc = runCatching { started.waitFor() }.getOrDefault(-1)
                    synchronized(this) {
                        if (process === started) process = null
                    }
                    Log.w(TAG, "bridge helper exited rc=$rc")
                }, "husk-bridge-wait").apply { isDaemon = true; start() }
            }.onFailure {
                Log.e(TAG, "bridge helper failed", it)
            }
        }
    }

    /**
     * Kill a previous helper left by an activity process restart. The match is
     * deliberately narrow: same UID + executable basename, never the app's own
     * process and never a process owned by another package.
     */
    private fun pruneStaleHelpers() {
        val myPid = android.os.Process.myPid()
        val myUid = android.os.Process.myUid()
        File("/proc").listFiles { file -> file.name.all(Char::isDigit) }.orEmpty().forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            if (pid == myPid) return@forEach
            val firstArg = runCatching {
                File(dir, "cmdline").readBytes()
                    .toString(Charsets.UTF_8)
                    .substringBefore('\u0000')
            }.getOrNull().orEmpty()
            if (firstArg.substringAfterLast('/') != "husk-bridges") return@forEach
            val uid = runCatching {
                File(dir, "status").readLines()
                    .firstOrNull { it.startsWith("Uid:") }
                    ?.substringAfter("Uid:")
                    ?.trim()
                    ?.substringBefore(' ')
                    ?.toIntOrNull()
            }.getOrNull()
            if (uid == myUid) {
                runCatching { Os.kill(pid, OsConstants.SIGTERM) }
                Log.w(TAG, "removed stale bridge helper pid=$pid")
            }
        }
    }

    private fun installHelper(context: Context): File {
        val target = File(context.filesDir, "linux/runtime/husk-bridges")
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.tmp-${android.os.Process.myPid()}")
        context.assets.open(ASSET).use { input ->
            temporary.outputStream().use { output -> input.copyTo(output) }
        }
        temporary.setReadable(true, true)
        temporary.setExecutable(true, true)
        Os.rename(temporary.absolutePath, target.absolutePath)
        target.setReadable(true, true)
        target.setExecutable(true, true)
        return target
    }

    private fun ensureLocationThread(context: Context) {
        if (locationThread?.isAlive == true) return
        locationThread = Thread({
            val manager = context.getSystemService(LocationManager::class.java)
            while (true) {
                writeSnapshot(File(context.filesDir, "location.snapshot"), readLastKnown(manager, context))
                SystemClock.sleep(LOCATION_PERIOD_MS)
            }
        }, "husk-location-snapshot").apply {
            isDaemon = true
            start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun readLastKnown(manager: LocationManager, context: Context): String {
        val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        if (coarse != PackageManager.PERMISSION_GRANTED && fine != PackageManager.PERMISSION_GRANTED) {
            return "status=denied\n"
        }
        val fix: Location? = listOf(LocationManager.NETWORK_PROVIDER, "fused", LocationManager.GPS_PROVIDER)
            .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
            .maxByOrNull { it.time }
        if (fix == null) return "status=no-fix\n"
        return buildString {
            append("status=fix\n")
            append("provider=").append(fix.provider.orEmpty()).append('\n')
            append("latitude=").append(fix.latitude).append('\n')
            append("longitude=").append(fix.longitude).append('\n')
            append("accuracy_m=").append(fix.accuracy).append('\n')
            append("timestamp_ms=").append(fix.time).append('\n')
            if (fix.hasAltitude()) append("altitude_m=").append(fix.altitude).append('\n')
            if (fix.hasSpeed()) append("speed_mps=").append(fix.speed).append('\n')
            if (fix.hasBearing()) append("bearing_deg=").append(fix.bearing).append('\n')
            append("mock=").append(fix.isFromMockProvider).append('\n')
        }
    }

    private fun writeSnapshot(target: File, text: String) {
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.tmp")
        temporary.writeText(text)
        Os.rename(temporary.absolutePath, target.absolutePath)
    }
}
