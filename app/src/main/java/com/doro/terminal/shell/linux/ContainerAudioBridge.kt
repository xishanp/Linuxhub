package com.doro.terminal.shell.linux

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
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
    /** Kernel pipe capacity we managed to reserve (0 = kernel default 64 KiB). */
    @Volatile private var pipeCapacityBytes = 0
    /**
     * Keeps the FIFO's pipe object alive for this bridge's lifetime.
     *
     * Linux destroys a FIFO's pipe buffer (and with it the capacity set by
     * F_SETPIPE_SZ) as soon as the last fd closes. The old code opened the
     * FIFO read-only, resized it and closed it again, so the resize was gone
     * before PulseAudio's module-pipe-sink opened it. Holding this fd makes
     * the size stick; module-pipe-sink reads it via F_GETPIPE_SZ at load time
     * and reports that exact buffer as its sink latency.
     */
    private var pipeAnchorFd: FileDescriptor? = null

    @Synchronized
    fun start() {
        if (worker?.isAlive == true) return
        pipe.parentFile?.mkdirs()
        if (pipe.exists() && !pipe.isFifo()) {
            check(pipe.delete()) { tr(R.string.final_audio_pipe_cleanup_failed, pipe.path) }
        }
        try {
            Os.mkfifo(pipe.path, 0x1B6)
        } catch (error: ErrnoException) {
            if (error.errno != OsConstants.EEXIST) throw error
        }
        configurePipe()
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
        pipeAnchorFd?.let { runCatching { Os.close(it) } }
        pipeAnchorFd = null
    }

    /**
     * PulseAudio's module-pipe-sink uses the FIFO capacity as its own buffer:
     * at 48 kHz stereo S16 a 16 KiB pipe is 85 ms of sink latency instead of
     * the 371 ms a default 64 KiB pipe produces. Keep it small and *anchored*
     * (see [pipeAnchorFd]) so the value is already in place when PulseAudio
     * starts and reads it.
     */
    private fun configurePipe() {
        var fd: FileDescriptor? = null
        try {
            fd = Os.open(pipe.path, OsConstants.O_RDWR or OsConstants.O_NONBLOCK, 0)
            val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    Os.fcntlInt(fd, F_SETPIPE_SZ, FIFO_CAPACITY_BYTES)
                } catch (failure: ErrnoException) {
                    appendLog("pipe capacity change failed: errno=${failure.errno}")
                    0
                }
            } else {
                // Os.fcntlInt 是 API 30 才加的；Android 11 以下保留内核默认 64 KiB
                // 管道容量，音频仍能工作，只多了几十毫秒延迟，不能因此崩进程。
                appendLog("pipe capacity change skipped: API ${Build.VERSION.SDK_INT} < 30")
                0
            }
            pipeCapacityBytes = if (granted > 0) granted else 0
            pipeAnchorFd = fd
            appendLog("pipe capacity requested=$FIFO_CAPACITY_BYTES granted=$pipeCapacityBytes")
        } catch (failure: ErrnoException) {
            appendLog("pipe anchor open failed: errno=${failure.errno}")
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
        val sampleRate = ContainerAudioOutput.SAMPLE_RATE
        try {
            val minimum = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).let { if (it > 0) it else sampleRate / 5 }
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
            var built = buildTrack(attributes, format, TRACK_BUFFER_BYTES)
            var trackBufferBytes = TRACK_BUFFER_BYTES
            if (built == null) {
                built = buildTrack(attributes, format, minimum)
                trackBufferBytes = minimum
            }
            val track = checkNotNull(built) { "AudioTrack 初始化失败" }
            // 一次只搬 ~11 ms（512 帧 @48 kHz）：小步写，AudioTrack 的缓冲只需
            // 容纳调度抖动，不会把几百毫秒的缓冲藏在 PulseAudio 看不见的地方。
            val chunkBytes = CHUNK_BYTES
            val buffer = ByteArray(chunkBytes)
            var localPlaying = false
            var statReads = 0L
            var statBytes = 0L
            var statMaxGapMs = 0L
            var statLastReadAt = 0L
            var statReportedAt = SystemClock.elapsedRealtime()
            var writtenFrames = 0L
            appendLog(
                "start rate=$sampleRate trackFrames=${track.bufferSizeInFrames} " +
                    "trackBytes=$trackBufferBytes minBytes=$minimum chunk=$chunkBytes " +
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
                                    val latencyMs = runCatching {
                                        measureLatencyMs(track, writtenFrames, sampleRate)
                                    }.getOrDefault(-1L)
                                    appendLog(
                                        "stats reads=$statReads bytes=$statBytes " +
                                            "max_gap_ms=$statMaxGapMs underruns=$underruns " +
                                            "latency_ms=$latencyMs"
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
                                        writtenFrames += written / BYTES_PER_FRAME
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

    private fun buildTrack(
        attributes: AudioAttributes,
        format: AudioFormat,
        bufferBytes: Int,
    ): AudioTrack? {
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            if (track.state == AudioTrack.STATE_INITIALIZED) return track
            track.release()
        } catch (failure: Throwable) {
            runCatching { track?.release() }
            Log.w(TAG, "AudioTrack(${bufferBytes}B) build failed", failure)
        }
        return null
    }

    /**
     * How far the audio actually is from audible output: frames already handed
     * to AudioTrack minus the frame the fast mixer reports as currently
     * playing. PulseAudio does not know this number, so the log prints it for
     * diagnostics and the value is written to [LATENCY_FILE] for the guest sync
     * layer.
     */
    private fun measureLatencyMs(track: AudioTrack, writtenFrames: Long, sampleRate: Int): Long {
        if (writtenFrames <= 0) return 0L
        val timestamp = AudioTimestamp()
        if (!track.getTimestamp(timestamp)) return -1L
        val elapsedNanos = System.nanoTime() - timestamp.nanoTime
        val playingFrame = timestamp.framePosition + (elapsedNanos / 1_000_000_000.0 * sampleRate).toLong()
        val behind = writtenFrames - playingFrame
        if (behind <= 0) return 0L
        return behind * 1000L / sampleRate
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
        private const val BYTES_PER_FRAME = 4
        /** 16 KiB @48 kHz stereo S16 = 85.3 ms of PulseAudio sink latency. */
        private const val FIFO_CAPACITY_BYTES = 16 * 1024
        /** 1024 frames = 21.3 ms of AudioTrack buffer; device fast mixer adds ~42 ms. */
        private const val TRACK_BUFFER_BYTES = 4096
        private const val CHUNK_BYTES = 2048
        private const val REPORT_INTERVAL_MS = 5_000L
        private const val MAX_LOG_BYTES = 512L * 1024L
    }
}
