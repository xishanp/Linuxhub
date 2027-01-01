package com.doro.terminal.shell.linux

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.IOException

/**
 * 宿主麦克风桥：AudioRecord 采集的 PCM → guest PulseAudio `module-pipe-source` FIFO。
 *
 * guest 侧在 `pulseaudio.pa` 里用 `module-pipe-source` 把
 * `/run/doro-audio/pulse-input.pcm` 注册成默认录音源 `doro_mic`；PipeWire 又通过
 * `libpipewire-module-pulse-tunnel` 把 PulseAudio 的默认源暴露成 PipeWire 的
 * `Audio/Source`（「Husk 麦克风」）。于是 PulseAudio、ALSA（pulse 插件）、PipeWire
 * 和走 xdg-desktop-portal 的应用看到的是同一个标准麦克风，不为任何单个应用写特判。
 *
 * 两个实现细节：
 *  - FIFO 必须由 PulseAudio 的 `module-pipe-source` 自己 `mkfifo()`（它对已存在的
 *    FIFO 会直接加载失败），宿主只等它出现后打开写端，绝不预建。
 *  - `module-pipe-source` 只在它的 source 处于 RUNNING（真的有应用在录音）时才读
 *    FIFO。这里用一小段静音探测 FIFO 是否被消费：确认在被消费才启动 AudioRecord，
 *    消费停止后释放 AudioRecord，避免桌面待机时麦克风指示灯常亮。
 */
internal class ContainerAudioInputBridge(
    private val pipe: File,
    private val logFile: File? = null,
) : Closeable {
    @Volatile private var generation = 0L
    private var worker: Thread? = null
    private val logLock = Any()

    @Synchronized
    fun start() {
        if (worker?.isAlive == true) return
        val workerGeneration = ++generation
        worker = Thread({ pumpLoop(workerGeneration) }, "doro-container-mic").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    override fun close() {
        generation++
        worker?.interrupt()
        worker?.join(1_500L)
        worker = null
    }

    private fun pumpLoop(workerGeneration: Long) {
        var writer: FileDescriptor? = null
        var record: AudioRecord? = null
        try {
            while (isCurrent(workerGeneration)) {
                if (!pipe.exists() || !pipe.isFifo()) {
                    // FIFO 由 PulseAudio 的 module-pipe-source 创建，等它出现。
                    Thread.sleep(RETRY_DELAY_MS)
                    continue
                }
                if (writer == null) {
                    writer = openWriter()
                    if (writer == null) {
                        Thread.sleep(RETRY_DELAY_MS)
                        continue
                    }
                    appendLog("mic pipe opened path=${pipe.path}")
                }
                val fd = writer
                if (!waitForConsumer(fd, workerGeneration)) {
                    closeQuietly(fd)
                    writer = null
                    continue
                }
                val created = createRecord()
                if (created == null) {
                    // 通常是还没拿到 RECORD_AUDIO 授权，或设备暂时不给采集；稍后重试。
                    appendLog("mic record unavailable (permission/hardware); retrying")
                    closeQuietly(fd)
                    writer = null
                    Thread.sleep(RETRY_DELAY_MS * 4)
                    continue
                }
                record = created
                val started = runCatching { created.startRecording() }.isSuccess &&
                    created.recordingState == AudioRecord.RECORDSTATE_RECORDING
                if (!started) {
                    appendLog("mic capture start failed state=${created.state}/${created.recordingState}")
                    runCatching { created.release() }
                    record = null
                    closeQuietly(fd)
                    writer = null
                    Thread.sleep(RETRY_DELAY_MS * 4)
                    continue
                }
                appendLog("mic capture start")
                val outcome = pumpCapture(created, fd, workerGeneration)
                runCatching { created.stop() }
                runCatching { created.release() }
                record = null
                appendLog("mic capture stop reason=$outcome")
                if (outcome == OUTCOME_ERROR) {
                    closeQuietly(fd)
                    writer = null
                    Thread.sleep(RETRY_DELAY_MS)
                } else {
                    // 录音停止后把 FIFO 里残留的静音/旧数据倒掉，避免下一次录音先放出旧声音。
                    drainBacklog()
                }
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (failure: Throwable) {
            if (isCurrent(workerGeneration)) Log.e(TAG, "mic bridge stopped without killing the app process", failure)
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            writer?.let { closeQuietly(it) }
        }
    }

    /**
     * 探测 PulseAudio 的 module-pipe-source 是否正在读 FIFO（= 有应用在录音）。
     *
     * 写一小段静音，等 [PROBE_DRAIN_WAIT_MS] 再用一个只读 fd 看一眼管道：
     *  - 还能读出字节 → 没人消费（source 不在 RUNNING），顺手把探测数据清掉；
     *  - 已经空了（EAGAIN）→ 有人把探测数据读走了 → 开始采集。
     * 探测期间 AudioRecord 还没启动，所以即使抢在状态切换的瞬间读走几个字节，
     * 读走的也只是静音，不会吃掉用户的真实录音。
     */
    private fun waitForConsumer(fd: FileDescriptor, workerGeneration: Long): Boolean {
        val probe = ByteArray(PROBE_BYTES)
        var drainedRounds = 0
        while (isCurrent(workerGeneration)) {
            try {
                val written = writeNonBlocking(fd, probe, 0, probe.size)
                if (written <= 0) {
                    // 写不进去 = 管道满了没人读：倒掉积压，稍后再试。
                    drainedRounds = 0
                    drainBacklog()
                    Thread.sleep(PROBE_INTERVAL_MS)
                    continue
                }
                Thread.sleep(PROBE_DRAIN_WAIT_MS)
                if (fifoLooksDrained()) {
                    // 连续多轮都被消费才算真正有应用在录音，避免 WirePlumber /
                    // pulse-tunnel 启动瞬间的格式探测让麦克风闪一下。
                    drainedRounds++
                    if (drainedRounds >= DRAIN_CONFIRM_ROUNDS) return true
                    Thread.sleep(PROBE_INTERVAL_MS)
                } else {
                    drainedRounds = 0
                    Thread.sleep(PROBE_INTERVAL_MS)
                }
            } catch (error: ErrnoException) {
                if (error.errno == OsConstants.EAGAIN) {
                    drainedRounds = 0
                    Thread.sleep(PROBE_INTERVAL_MS)
                    continue
                }
                return false
            } catch (error: IOException) {
                return false
            }
        }
        return false
    }

    private fun fifoLooksDrained(): Boolean {
        var reader: FileDescriptor? = null
        return try {
            reader = Os.open(pipe.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK, 0)
            val scratch = ByteArray(8192)
            // n > 0：探测的静音还留在管道里 = 没人消费；
            // 读到 0（无写入方且空）或 EAGAIN（管道空）= 已被消费掉。
            Os.read(reader, scratch, 0, scratch.size) <= 0
        } catch (error: ErrnoException) {
            error.errno == OsConstants.EAGAIN
        } catch (error: IOException) {
            false
        } finally {
            reader?.let { closeQuietly(it) }
        }
    }

    /** 读端与写端握手：把管道里还没人消费的数据读出来丢掉，给下一次探测腾空间。 */
    private fun drainBacklog() {
        var reader: FileDescriptor? = null
        try {
            reader = Os.open(pipe.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK, 0)
            val scratch = ByteArray(8192)
            var total = 0
            while (total < 1 shl 20) {
                val n = Os.read(reader, scratch, 0, scratch.size)
                if (n <= 0) break
                total += n
            }
        } catch (_: ErrnoException) {
            // EAGAIN 表示已经排空。
        } catch (_: IOException) {
        } finally {
            reader?.let { closeQuietly(it) }
        }
    }

    private fun pumpCapture(
        record: AudioRecord,
        fd: FileDescriptor,
        workerGeneration: Long,
    ): String {
        val buffer = ByteArray(CHUNK_BYTES)
        var stallSince = 0L
        var totalBytes = 0L
        var lastReport = SystemClock.elapsedRealtime()
        while (isCurrent(workerGeneration)) {
            val read = try {
                record.read(buffer, 0, buffer.size)
            } catch (failure: Throwable) {
                Log.w(TAG, "AudioRecord read failed", failure)
                return OUTCOME_ERROR
            }
            if (read < 0) return OUTCOME_ERROR
            if (read == 0) continue
            var offset = 0
            while (offset < read) {
                val written = try {
                    writeNonBlocking(fd, buffer, offset, read - offset)
                } catch (error: ErrnoException) {
                    if (error.errno == OsConstants.EAGAIN) {
                        -1
                    } else {
                        Log.w(TAG, "mic pipe write failed errno=${error.errno}")
                        return OUTCOME_ERROR
                    }
                } catch (failure: IOException) {
                    return OUTCOME_ERROR
                }
                if (written > 0) {
                    offset += written
                    totalBytes += written
                    stallSince = 0L
                } else {
                    val now = SystemClock.elapsedRealtime()
                    if (stallSince == 0L) stallSince = now
                    if (now - stallSince >= STALL_TIMEOUT_MS) {
                        // 写端堵住超过 0.3 秒 = 没有应用在读麦克风，停采集。
                        return OUTCOME_STOPPED
                    }
                    try {
                        Thread.sleep(5)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return OUTCOME_STOPPED
                    }
                }
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastReport >= REPORT_INTERVAL_MS) {
                appendLog("mic stats bytes=$totalBytes")
                lastReport = now
            }
        }
        return OUTCOME_STOPPED
    }

    private fun openWriter(): FileDescriptor? = try {
        Os.open(pipe.path, OsConstants.O_WRONLY or OsConstants.O_NONBLOCK, 0)
    } catch (_: ErrnoException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun writeNonBlocking(fd: FileDescriptor, data: ByteArray, offset: Int, count: Int): Int =
        Os.write(fd, data, offset, count)

    private fun createRecord(): AudioRecord? {
        var record: AudioRecord? = null
        return try {
            val min = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val bufferBytes = maxOf(if (min > 0) min else 0, CHUNK_BYTES * 4)
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .build()
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                record
            } else {
                record.release()
                record = null
                null
            }
        } catch (failure: Throwable) {
            runCatching { record?.release() }
            Log.w(TAG, "AudioRecord init failed", failure)
            null
        }
    }

    private fun closeQuietly(fd: FileDescriptor) {
        runCatching { Os.close(fd) }
    }

    private fun isCurrent(workerGeneration: Long): Boolean = generation == workerGeneration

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

    private fun File.isFifo(): Boolean = runCatching {
        (Os.stat(path).st_mode and OsConstants.S_IFMT) == OsConstants.S_IFIFO
    }.getOrDefault(false)

    private companion object {
        private const val TAG = "LinuxHubMic"
        private const val SAMPLE_RATE = 48000
        private const val BYTES_PER_FRAME = 2
        /** 20 ms mono S16 = 960 帧；AudioRecord 读块与探测块都用它。 */
        private const val CHUNK_BYTES = 960 * BYTES_PER_FRAME
        private const val PROBE_BYTES = CHUNK_BYTES
        private const val RETRY_DELAY_MS = 250L
        private const val PROBE_INTERVAL_MS = 120L
        private const val PROBE_DRAIN_WAIT_MS = 70L
        /** 连续确认轮数：真正录音才启动 AudioRecord，短暂探测不算。 */
        private const val DRAIN_CONFIRM_ROUNDS = 6
        private const val STALL_TIMEOUT_MS = 300L
        private const val REPORT_INTERVAL_MS = 5_000L
        private const val MAX_LOG_BYTES = 512L * 1024L
        private const val OUTCOME_STOPPED = "stopped"
        private const val OUTCOME_ERROR = "error"
    }
}
