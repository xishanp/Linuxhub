package com.doro.terminal.shell.linux

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.system.Os
import android.util.Log
import android.view.WindowManager
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * GNOME 控制中心“音量 / 亮度”模块的 Android 宿主桥。
 *
 * GNOME Shell 扩展在 `/run/linuxhub-system-control/` 里写请求：
 *   volume.request / brightness.request   内容：`<毫秒时间戳> <0..100>`
 * 这里在桌面会话存活期间轮询请求，执行真实的 Android 媒体音量 / 屏幕亮度修改，
 * 再把手头的真实值写回 `volume.state` / `brightness.state`，供扩展同步滑条和图标。
 *
 * 音量直接改 `AudioManager.STREAM_MUSIC`。亮度优先写系统亮度（需要
 * WRITE_SETTINGS 授权）；没有授权时使用当前桌面 Activity 的
 * `WindowManager.LayoutParams.screenBrightness`，桌面前台时就是真实面板亮度，
 * 离开桌面页会自动恢复原值，不需要申请额外权限。
 */
internal object SystemControlBridge {
    private const val TAG = "HuskSystemControl"
    private const val POLL_INTERVAL_MS = 80L
    private const val VOLUME_REQUEST = "volume.request"
    private const val VOLUME_STATE = "volume.state"
    private const val BRIGHTNESS_REQUEST = "brightness.request"
    private const val BRIGHTNESS_STATE = "brightness.state"
    private const val TEXT_INPUT_STATE = "text-input.state"

    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var appContext: Context? = null
    @Volatile private var controlDir: File? = null
    @Volatile private var worker: Thread? = null

    @Volatile private var hostActivity: WeakReference<Activity>? = null
    @Volatile private var desktopVisible = false

    /** 当前真实亮度百分比；窗口亮度模式下也保存最近一次设置值。 */
    @Volatile private var currentBrightnessPercent = 50
    /** 用户通过控制中心改过亮度后，桌面前台时才应用窗口覆盖。 */
    @Volatile private var windowOverridePercent: Int? = null
    @Volatile private var usingWindowBrightness = false
    @Volatile private var windowBrightnessApplied = false
    @Volatile private var lastWindowBrightnessPercent = -1
    /**
     * 上一次观察到的系统亮度原始值。
     *
     * 窗口亮度兜底模式下我们不会写系统设置，所以这个值一旦变化，就说明外部
     * （Android 亮度条、自动亮度等）改了亮度：此时必须撤回窗口覆盖，让面板
     * 跟着外部值走，并把新值同步回 GNOME 滑条。
     */
    @Volatile private var lastSystemBrightnessRaw = -1

    fun attachActivity(activity: Activity) {
        hostActivity = WeakReference(activity)
    }

    fun detachActivity(activity: Activity) {
        if (hostActivity?.get() === activity) {
            hostActivity = null
            desktopVisible = false
            restoreWindowBrightness()
        }
    }

    /** MainActivity 进入/离开桌面页时调用，控制窗口亮度覆盖只在桌面前台生效。 */
    fun updateDesktopVisibility(activity: Activity, visible: Boolean) {
        attachActivity(activity)
        desktopVisible = visible
        if (visible) {
            if (running.get() && usingWindowBrightness) {
                val target = windowOverridePercent
                if (target != null) applyWindowBrightness(target, force = true)
            }
        } else {
            restoreWindowBrightness()
        }
    }

    fun start(context: Context, directory: File) {
        if (!running.compareAndSet(false, true)) return
        val ctx = context.applicationContext
        appContext = ctx
        controlDir = directory
        ensureControlDir(directory)
        // 上一会话遗留的请求可能指向已经过期的滑条位置；新会话从真实状态开始。
        directory.listFiles()?.forEach { file ->
            if (file.name.endsWith(".request") || file.name == TEXT_INPUT_STATE) {
                runCatching { file.delete() }
            }
        }

        val volumePercent = readVolumePercent(ctx)
        val initialBrightnessRaw = readSystemBrightnessRaw(ctx)
        lastSystemBrightnessRaw = initialBrightnessRaw
        currentBrightnessPercent = brightnessPercentFromRaw(initialBrightnessRaw)
        usingWindowBrightness = !canWriteSystemBrightness(ctx)
        windowOverridePercent = null
        windowBrightnessApplied = false
        lastWindowBrightnessPercent = -1

        writeState(directory, VOLUME_STATE, volumePercent)
        writeState(directory, BRIGHTNESS_STATE, currentBrightnessPercent)
        Log.i(
            TAG,
            "started volume=$volumePercent brightness=$currentBrightnessPercent " +
                "windowBrightness=$usingWindowBrightness",
        )

        worker = Thread({ pollLoop() }, "husk-system-control").apply {
            isDaemon = true
            start()
        }
    }

    /** 桌面里的 Wayland/IBus 文本框是否正持有输入焦点。 */
    fun isTextInputFocused(context: Context): Boolean {
        val dir = controlDir ?: ContainerPaths(context).systemControlDir
        return readText(File(dir, TEXT_INPUT_STATE)) == "1"
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        worker?.interrupt()
        worker?.join(600L)
        worker = null
        windowOverridePercent = null
        restoreWindowBrightness()
        appContext = null
        controlDir = null
    }

    private fun pollLoop() {
        var lastVolumeRequest: String? = null
        var lastBrightnessRequest: String? = null
        var lastVolumeState: Int? = null
        var lastBrightnessState: Int? = null
        var lastErrorLogAt = 0L

        while (running.get()) {
            try {
                val ctx = appContext ?: break
                val dir = controlDir ?: break

                val volumeRequest = readText(File(dir, VOLUME_REQUEST))
                if (volumeRequest != null && volumeRequest != lastVolumeRequest) {
                    lastVolumeRequest = volumeRequest
                    parseRequestPercent(volumeRequest)?.let { percent ->
                        applyVolumePercent(ctx, percent)
                        lastVolumeState = null
                    }
                }

                val brightnessRequest = readText(File(dir, BRIGHTNESS_REQUEST))
                if (brightnessRequest != null && brightnessRequest != lastBrightnessRequest) {
                    lastBrightnessRequest = brightnessRequest
                    parseRequestPercent(brightnessRequest)?.let { percent ->
                        applyBrightnessPercent(ctx, percent)
                        lastBrightnessState = null
                    }
                }

                val volumePercent = readVolumePercent(ctx)
                if (volumePercent != lastVolumeState) {
                    writeState(dir, VOLUME_STATE, volumePercent)
                    lastVolumeState = volumePercent
                }

                val systemBrightnessRaw = readSystemBrightnessRaw(ctx)
                if (systemBrightnessRaw >= 0) {
                    val changedExternally = lastSystemBrightnessRaw >= 0 &&
                        systemBrightnessRaw != lastSystemBrightnessRaw
                    lastSystemBrightnessRaw = systemBrightnessRaw
                    if (changedExternally && usingWindowBrightness) {
                        // 外部（Android 亮度条 / 自动亮度）改了亮度：撤回桌面窗口的
                        // 亮度覆盖，让面板跟随外部值，并把新值回写给 GNOME 滑条。
                        val externalPercent = brightnessPercentFromRaw(systemBrightnessRaw)
                        currentBrightnessPercent = externalPercent
                        windowOverridePercent = null
                        restoreWindowBrightness()
                        lastBrightnessState = null
                        Log.i(TAG, "external brightness change -> $externalPercent% (window override released)")
                    }
                }

                val brightnessPercent = if (usingWindowBrightness) {
                    currentBrightnessPercent
                } else {
                    if (systemBrightnessRaw >= 0) {
                        brightnessPercentFromRaw(systemBrightnessRaw).also {
                            currentBrightnessPercent = it
                        }
                    } else {
                        currentBrightnessPercent
                    }
                }
                if (brightnessPercent != lastBrightnessState) {
                    writeState(dir, BRIGHTNESS_STATE, brightnessPercent)
                    lastBrightnessState = brightnessPercent
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (failure: Throwable) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastErrorLogAt > 2_000L) {
                    lastErrorLogAt = now
                    Log.w(TAG, "poll failed: ${failure.message}", failure)
                }
            }

            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
    }

    private fun ensureControlDir(directory: File) {
        directory.mkdirs()
        runCatching { Os.chmod(directory.path, 0x1FF) }
        runCatching { directory.setReadable(true, false) }
        runCatching { directory.setWritable(true, false) }
        runCatching { directory.setExecutable(true, false) }
    }

    private fun readText(file: File): String? = runCatching {
        if (!file.isFile) return@runCatching null
        file.readText().trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun parseRequestPercent(text: String): Int? {
        val token = text.trim().split(Regex("\\s+")).lastOrNull() ?: return null
        return token.toIntOrNull()?.coerceIn(0, 100)
    }

    private fun writeState(directory: File, name: String, percent: Int) {
        atomicWrite(File(directory, name), "${percent.coerceIn(0, 100)}\n")
    }

    private fun atomicWrite(target: File, content: String) {
        val parent = target.parentFile ?: return
        ensureControlDir(parent)
        val temporary = File(parent, "${target.name}.tmp-${android.os.Process.myPid()}-${Thread.currentThread().id}")
        try {
            temporary.writeText(content)
            runCatching { Os.chmod(temporary.path, 0x1B6) }
            if (!temporary.renameTo(target)) {
                target.writeText(content)
                temporary.delete()
            }
            runCatching { Os.chmod(target.path, 0x1B6) }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun readVolumePercent(context: Context): Int {
        val audio = context.getSystemService(AudioManager::class.java) ?: return 50
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            audio.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        } else {
            0
        }
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= min) return 0
        if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) return 0
        val index = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((index - min) * 100f / (max - min)).roundToInt().coerceIn(0, 100)
    }

    private fun applyVolumePercent(context: Context, percent: Int) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            audio.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        } else {
            0
        }
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= min) return
        val clamped = percent.coerceIn(0, 100)
        val index = if (clamped == 0) {
            min
        } else {
            min + ((clamped / 100f) * (max - min)).roundToInt().coerceIn(0, max - min)
        }
        runCatching {
            if (clamped > 0 && audio.isStreamMute(AudioManager.STREAM_MUSIC)) {
                audio.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_UNMUTE,
                    0,
                )
            }
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
        }.onFailure { Log.w(TAG, "volume apply failed: ${it.message}") }
    }

    private fun canWriteSystemBrightness(context: Context): Boolean {
        if (runCatching { Settings.System.canWrite(context) }.getOrDefault(false))
            return true
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun brightnessRawMax(raw: Int): Int = when {
        raw <= 255 -> 255
        raw <= 2047 -> 2047
        else -> 4095
    }

    private fun readSystemBrightnessRaw(context: Context): Int = runCatching {
        Settings.System.getInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS,
            -1,
        )
    }.getOrDefault(-1)

    private fun brightnessPercentFromRaw(raw: Int): Int {
        if (raw < 0) return 50
        val max = brightnessRawMax(raw)
        return ((raw * 100f) / max).roundToInt().coerceIn(0, 100)
    }

    private fun applyBrightnessPercent(context: Context, percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        currentBrightnessPercent = clamped
        windowOverridePercent = clamped
        Log.i(TAG, "brightness request=$clamped windowMode=$usingWindowBrightness desktopVisible=$desktopVisible")
        if (!usingWindowBrightness) {
            if (writeSystemBrightness(context, clamped)) return
            // 系统亮度写入没有授权时，自动降级到当前桌面窗口的亮度覆盖。
            usingWindowBrightness = true
        }
        if (desktopVisible) applyWindowBrightness(clamped, force = false)
    }

    private fun writeSystemBrightness(context: Context, percent: Int): Boolean {
        if (!canWriteSystemBrightness(context)) return false
        val raw = runCatching {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                0,
            )
        }.getOrDefault(0)
        val max = brightnessRawMax(raw)
        val target = ((percent / 100f) * max).roundToInt().coerceIn(0, max)
        return runCatching {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                target,
            )
            lastSystemBrightnessRaw = target
            true
        }.getOrElse {
            Log.w(TAG, "system brightness write unavailable: ${it.message}")
            false
        }
    }

    private fun applyWindowBrightness(percent: Int, force: Boolean) {
        val activity = hostActivity?.get() ?: return
        if (!desktopVisible) return
        if (!force && windowBrightnessApplied && lastWindowBrightnessPercent == percent) return
        val fraction = (percent.coerceIn(0, 100) / 100f).coerceIn(0.01f, 1f)
        mainHandler.post {
            if (hostActivity?.get() !== activity) return@post
            val window = activity.window ?: return@post
            val attributes = window.attributes
            attributes.screenBrightness = fraction
            window.attributes = attributes
            windowBrightnessApplied = true
            lastWindowBrightnessPercent = percent
        }
    }

    private fun restoreWindowBrightness() {
        val activity = hostActivity?.get() ?: return
        mainHandler.post {
            val window = activity.window ?: return@post
            if (!windowBrightnessApplied) return@post
            val attributes = window.attributes
            attributes.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = attributes
            windowBrightnessApplied = false
            lastWindowBrightnessPercent = -1
        }
    }
}
