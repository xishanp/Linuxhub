package com.doro.terminal.shell.linux

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.Closeable
import java.io.IOException

internal class ContainerAudioBridge(
    private val pipe: File,
    /**
     * Where the playback telemetry goes. It lives inside the guest (`/tmp`), so
     * the user can read it from a Linux terminal: periodic gaps were reported as
     * "every few seconds the sound pauses", and an underrun counter plus the
     * worst read gap tells us in one run whether the guest starved the track or
     * the track starved itself.
     */
    private val logFile: File? = null,
) : Closeable {
    @Volatile private var generation = 0L
    private var worker: Thread? = null
    private val logLock = Any()
    /** Kernel pipe capacity we managed to reserve (0 = default 64 KiB). */
    @Volatile private var pipeCapacityBytes = 0

    @Synchronized
    fun start() {
        if (worker?.isAlive == true) return
        pipe.parentFile?.mkdirs()
        if (pipe.exists() && !pipe.isFifo()) {
            check(pipe.delete()) { "无法清理音频管道 ${pipe.path}" }
        }
        try {
            Os.mkfifo(pipe.path, 0x1B6)
        } catch (error: ErrnoException) {
            if (error.errno != OsConstants.EEXIST) throw error
        }
        enlargePipe()
        val workerGeneration = ++generation
        worker = Thread({ playLoop(workerGeneration) }, "doro-container-audio").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    override fun close() {
        generation++
        worker?.interrupt()
        wakeBlockedReader()
        worker?.join(1_500L)
        worker = null
    }

    /**
     * A 64 KiB FIFO holds 371 ms at 44.1 kHz stereo. That is the whole jitter
     * budget between the guest's PulseAudio clock and AudioTrack: when the guest
     * writes faster it blocks (a stall the listener hears as a hitch), when it
     * falls behind the track starves. A bigger pipe costs nothing — PulseAudio
     * still only queues what its own sink buffer holds — and gives the reader
     * seconds of headroom. The kernel clamps to /proc/sys/fs/pipe-max-size.
     */
    private fun enlargePipe() {
        val requested = 512 * 1024
        var fd: FileDescriptor? = null
        try {
            fd = Os.open(pipe.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK, 0)
            val granted = Os.fcntlInt(fd, F_SETPIPE_SZ, requested)
            if (granted > 0) {
                pipeCapacityBytes = granted
                appendLog("pipe capacity requested=$requested granted=$granted")
            }
        } catch (failure: ErrnoException) {
            appendLog("pipe capacity change failed: errno=${failure.errno}")
        } finally {
            fd?.let { runCatching { Os.close(it) } }
        }
    }

    private fun appendLog(line: String) {
        val target = logFile ?: return
        synchronized(logLock) {
            runCatching {
                target.parentFile?.mkdirs()
                if (target.isFile && target.length() > MAX_LOG_BYTES) target.delete()
                target.appendText("${System.currentTimeMillis()} $line\n")
            }
        }
    }

    private fun playLoop(workerGeneration: Long) {
        // 这条线程跟桌面里的播放器共用一个时钟：读得越碎，PulseAudio 的写阻塞就越平滑，
        // 播放器拿到的音频时钟才稳，视频才不会「一开声音就一阵一阵」。
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val sampleRate = 44100
        try {
            val minimum = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(sampleRate)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(minimum)   // ~0.25 s：够稳，又不至于把延迟堆到 1 秒
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            // 一次只搬 ~23 ms（1024 帧立体声）：整块 0.25 s 地搬会让 FIFO 忽满忽空，
            // pulsesink 的时钟跟着跳。AudioTrack 自己的缓冲仍然给到 0.25 s 以上。
            val chunkBytes = 4096
            val buffer = ByteArray(chunkBytes)
            var localPlaying = false
            var statReads = 0L
            var statBytes = 0L
            var statMaxGapMs = 0L
            var statLastReadAt = 0L
            var statReportedAt = SystemClock.elapsedRealtime()
            appendLog(
                "start rate=$sampleRate buffer=$minimum bytes chunk=$chunkBytes " +
                    "pipe=$pipeCapacityBytes"
            )
            try {
                while (isCurrent(workerGeneration)) {
                    if (!openPipeUntilReady(workerGeneration)) break
                    try {
                        FileInputStream(pipe).use { input ->
                            while (isCurrent(workerGeneration)) {
                                val count = input.read(buffer)
                                val now = SystemClock.elapsedRealtime()
                                if (count > 0) {
                                    statReads += 1
                                    statBytes += count
                                    if (statLastReadAt != 0L) {
                                        val gap = now - statLastReadAt
                                        if (gap > statMaxGapMs) statMaxGapMs = gap
                                    }
                                    statLastReadAt = now
                                }
                                if (now - statReportedAt >= REPORT_INTERVAL_MS) {
                                    statReportedAt = now
                                    val underruns = if (Build.VERSION.SDK_INT >= 24) {
                                        runCatching { track.underrunCount }.getOrDefault(-1)
                                    } else {
                                        -1
                                    }
                                    appendLog(
                                        "stats reads=$statReads bytes=$statBytes " +
                                            "max_gap_ms=$statMaxGapMs underruns=$underruns"
                                    )
                                    statMaxGapMs = 0L
                                }
                                if (count < 0) break
                                val pcm = buffer.copyOf(count)
                                ContainerAudioOutput.publish(pcm)
                                if (ContainerAudioOutput.remoteEnabled) {
                                    if (localPlaying) {
                                        runCatching { track.pause() }
                                        runCatching { track.flush() }
                                        localPlaying = false
                                    }
                                } else {
                                    if (!localPlaying) {
                                        track.play()
                                        localPlaying = true
                                    }
                                    var offset = 0
                                    while (offset < count && isCurrent(workerGeneration)) {
                                        val written = track.write(buffer, offset, count - offset, AudioTrack.WRITE_BLOCKING)
                                        if (written <= 0) break
                                        offset += written
                                    }
                                }
                            }
                        }
                    } catch (failure: IOException) {
                        if (isCurrent(workerGeneration)) {
                            Log.w(TAG, "Audio pipe read failed; waiting for the next writer", failure)
                            Thread.sleep(RETRY_DELAY_MS)
                        }
                    }
                }
            } finally {
                runCatching { track.pause() }
                runCatching { track.flush() }
                track.release()
            }
        } catch (failure: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (failure: Throwable) {
            if (isCurrent(workerGeneration)) {
                Log.e(TAG, "Audio bridge stopped without killing the app process", failure)
            }
        }
    }

    private fun openPipeUntilReady(workerGeneration: Long): Boolean {
        while (isCurrent(workerGeneration)) {
            if (pipe.isFifo()) return true
            if (pipe.exists()) {
                runCatching { pipe.delete() }
                if (!pipe.exists()) {
                    runCatching { Os.mkfifo(pipe.path, 0x1B6) }
                }
            } else {
                runCatching { Os.mkfifo(pipe.path, 0x1B6) }
            }
            Thread.sleep(RETRY_DELAY_MS)
        }
        return false
    }

    private fun wakeBlockedReader() {
        var fd: FileDescriptor? = null
        try {
            fd = Os.open(
                pipe.path,
                OsConstants.O_WRONLY or OsConstants.O_NONBLOCK,
                0,
            )
            Os.write(fd, ByteArray(1), 0, 1)
        } catch (_: ErrnoException) {
            // ENXIO means no reader is blocked. The worker will notice the
            // generation change when it is interrupted or opens the pipe.
        } catch (_: IOException) {
            // Audio is best effort and must never fail desktop shutdown.
        } finally {
            fd?.let { runCatching { Os.close(it) } }
        }
    }

    private fun isCurrent(workerGeneration: Long): Boolean = generation == workerGeneration

    private fun File.isFifo(): Boolean = runCatching {
        (Os.stat(path).st_mode and OsConstants.S_IFMT) == OsConstants.S_IFIFO
    }.getOrDefault(false)

    private companion object {
        private const val TAG = "LinuxHubAudio"
        private const val RETRY_DELAY_MS = 250L
        /** `F_SETPIPE_SZ` from linux/fcntl.h (same value on arm64). */
        private const val F_SETPIPE_SZ = 1031
        private const val REPORT_INTERVAL_MS = 5_000L
        private const val MAX_LOG_BYTES = 512L * 1024L
    }
}
