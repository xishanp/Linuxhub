package com.doro.terminal.shell.desktop

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import com.doro.terminal.shell.R
import com.doro.terminal.shell.linux.ContainerAudioOutput
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.display.DesktopTransport
import com.doro.terminal.shell.wd.WdBridge
import com.doro.terminal.shell.x11.X11RuntimeManager
import com.doro.terminal.shell.tr
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * LAN/ADB browser gateway for the headless X11 desktop.
 *
 * The video path deliberately does not use screen capture, Bitmap or PNG.
 * Xlorie renders straight into MediaCodec's input Surface and the browser
 * decodes the resulting H.264 packets through WebCodecs.
 */
/* 队列长度直接等于"停手之后画面还继续走多久"：16 帧在 60fps 下是 266ms，用户看到
 * 的就是鼠标松开后指针还沿着轨迹慢慢挪——不是网络慢，是积压回放。压到 6 帧。 */
private const val TAG = "HuskRemote"
private const val VIDEO_QUEUE_CAPACITY = 6

/** 单帧写入超过这个时间就判定连接已死：Java Socket 没有写超时，只能自己看表。 */
private const val WRITE_STALL_TIMEOUT_MS = 4_000L
private const val KEY_FRAME_REQUEST_INTERVAL_MS = 500L

class RemoteDesktopServer private constructor(context: Context) {
    data class Status(
        val running: Boolean,
        val port: Int?,
        val httpsPort: Int?,
        val pairingCode: String?,
        val lanAddress: String?,
        val frameReady: Boolean,
        val inputReady: Boolean,
        val clients: Int,
        val audioOnComputer: Boolean,
        val lastError: String?,
    )

    private class AudioSubscriber {
        private val queue = ArrayBlockingQueue<ByteArray>(8)

        fun offer(samples: ByteArray) {
            if (!queue.offer(samples)) {
                queue.poll()
                queue.offer(samples)
            }
        }

        fun poll(timeout: Long, unit: TimeUnit): ByteArray? = queue.poll(timeout, unit)
    }

    private class VideoSubscriber {
        data class Outbound(
            val message: ByteArray,
            val frameBytes: Int,
        )

        private val queue = ArrayBlockingQueue<Outbound>(VIDEO_QUEUE_CAPACITY)
        @Volatile private var waitingForKeyFrame = true

        fun reset() {
            queue.clear()
            waitingForKeyFrame = true
        }

        fun offerControl(message: ByteArray) {
            // A new decoder configuration must be followed by a keyframe. Drop
            // stale frames instead of letting them consume the low-latency path.
            queue.clear()
            waitingForKeyFrame = true
            queue.offer(Outbound(message, 0))
        }

        /* 纯文本控制消息（不涉及解码器状态）。不能用 offerControl：那个会清空
         * 队列并等待新关键帧，一条通知就能把画面卡住。 */
        fun offerText(message: ByteArray) {
            queue.offer(Outbound(message, 0))
        }

        fun offerPacket(message: ByteArray, keyFrame: Boolean): Boolean {
            if (waitingForKeyFrame) {
                if (!keyFrame) return false
                waitingForKeyFrame = false
            }
            if (queue.offer(Outbound(message, message.size))) return true

            // The socket is behind. Discard the old GOP; sending the newest
            // inter-frame alone would leave WebCodecs with broken references.
            queue.clear()
            if (keyFrame) {
                queue.offer(Outbound(message, message.size))
                return true
            }
            waitingForKeyFrame = true
            return false
        }

        fun poll(timeout: Long, unit: TimeUnit): Outbound? = queue.poll(timeout, unit)
    }

    private val appContext = context.applicationContext
    private val manager = LinuxContainerManager(appContext)
    private val runtime: DesktopTransport = X11RuntimeManager.get(appContext).transport
    private val lock = Any()
    private val videoDemandLock = Object()
    private val inputLock = Any()
    private val clientWriteLock = Any()
    private val running = AtomicBoolean(false)
    private val clients = CopyOnWriteArraySet<Socket>()
    private val videoSubscribers = CopyOnWriteArraySet<VideoSubscriber>()
    private val logLines = ArrayDeque<String>()
    private val random = SecureRandom()
    private val lastPacketBytes = AtomicLong(0L)
    private val lastKeyFrameRequestAt = AtomicLong(0L)
    /* 浏览器上报的「到帧 -> 上屏」毫秒数（含解码）。和 videoFlow 里的 latency
     * 一起读，就能把网络段和端侧解码段拆开。 */
    @Volatile private var clientRenderMs = -1.0
    @Volatile private var clientRenderP90Ms = -1.0
    /** 线程看门狗：卡死时 logcat 会被 FusionLightNextGen 每秒几十条冲掉，
     *  只有内存里这份记账能留证。 */
    private var watchdogThread: Thread? = null
    @Volatile private var clientHardwareDecode = false
    /** 每个客户端"当前这一帧从什么时候开始写"（elapsedRealtime），用于发现写阻塞。 */
    private val writeStartedAt = java.util.concurrent.ConcurrentHashMap<Socket, Long>()

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var httpsServerSocket: ServerSocket? = null
    @Volatile private var pairingCode: String? = null
    @Volatile private var inputProcess: Process? = null
    @Volatile private var inputWriter: BufferedWriter? = null
    @Volatile private var videoEncoder: RemoteH264Encoder? = null
    @Volatile private var videoConfig: RemoteVideoConfig? = null
    @Volatile private var latestKeyFrame: RemoteVideoPacket? = null
    @Volatile private var frameReady = false
    @Volatile private var inputReady = false
    @Volatile private var lastError: String? = null
    @Volatile private var audioOnComputer = false
    @Volatile private var cachedPageStamp: String? = null
    @Volatile private var requestedVideoWidth = 0
    @Volatile private var requestedVideoHeight = 0
    /* 远端环（= guest 的 set_screen_info 尺寸 = 编码尺寸）最后一次真正装上的大小。
     * 指针换算必须用这个，不能用会中途被置空的 videoConfig：编码器重建那 1 秒里
     * config 是 null，退回去用会话尺寸换算，指针就会整体错位、被夹在屏幕边缘。 */
    @Volatile private var ringWidth = 0
    @Volatile private var ringHeight = 0
    /* 浏览器最后一次报上来的指针位置（帧坐标）。编码器重建 / guest 重新认槽之后
     * 主动再投一次，避免"重配完指针就卡在原地"。 */
    @Volatile private var lastPointerSeen = false
    @Volatile private var lastPointerX = 0f
    @Volatile private var lastPointerY = 0f
    @Volatile private var lastPacketSentAt = 0L
    /* 每次窗口尺寸真的变化就递增。编码器启动是异步的：尺寸请求可能落在
     * createInputSurface() 期间，此时 stop() 还是空操作；启动完必须比对代次，
     * 发现已经过期就立刻停掉重建，绝不能把旧尺寸继续推到浏览器。 */
    private val resizeGeneration = AtomicInteger(0)
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var httpsAcceptThread: Thread? = null
    @Volatile private var videoThread: Thread? = null
    @Volatile private var inputThread: Thread? = null
    @Volatile private var writeWatchdogThread: Thread? = null

    fun start(): Status = synchronized(lock) {
        if (running.get()) return status()
        lastError = null
        pairingCode = "%06d".format(random.nextInt(1_000_000))
        val socket = bindFirstAvailable()
        serverSocket = socket
        val tlsSocket = runCatching {
            bindTlsFirstAvailable(lanAddress())
        }.onFailure { failure ->
            lastError = tr(R.string.remote_https_start_failed, failure.message.orEmpty())
            appendLog(lastError!!)
        }.getOrNull()
        httpsServerSocket = tlsSocket
        running.set(true)
        appendLog(
            tr(
                R.string.remote_service_started,
                socket.localPort,
                tlsSocket?.let { " HTTPS:${it.localPort}" } ?: "",
                pairingCode.orEmpty(),
            ),
        )
        acceptThread = Thread({ acceptLoop(socket) }, "linuxhub-remote-accept").apply {
            isDaemon = true
            start()
        }
        httpsAcceptThread = tlsSocket?.let { tls ->
            Thread({ acceptLoop(tls) }, "linuxhub-remote-https-accept").apply {
                isDaemon = true
                start()
            }
        }
        startThreadWatchdog()
        videoThread = Thread({ videoLoop() }, "linuxhub-video").apply {
            isDaemon = true
            start()
        }
        inputThread = Thread({ inputLoop() }, "linuxhub-remote-input").apply {
            isDaemon = true
            start()
        }
        writeWatchdogThread = Thread({ writeWatchdogLoop() }, "linuxhub-remote-write-watch").apply {
            isDaemon = true
            start()
        }
        status()
    }

    fun stop() {
        synchronized(lock) {
            if (!running.getAndSet(false)) return
            appendLog(tr(R.string.remote_service_stopped))
            runCatching { serverSocket?.close() }
            serverSocket = null
            runCatching { httpsServerSocket?.close() }
            httpsServerSocket = null
            clients.forEach { runCatching { it.close() } }
            clients.clear()
            videoSubscribers.clear()
            runCatching { inputWriter?.close() }
            inputWriter = null
            runCatching { inputProcess?.destroy() }
            inputProcess = null
            setAudioOnComputer(false)
            writeWatchdogThread = null
            writeStartedAt.clear()
            runCatching { videoEncoder?.stop() }
            videoEncoder = null
            runtime.detachRemoteSurface()
            frameReady = false
            inputReady = false
            videoConfig = null
            latestKeyFrame = null
            lastPacketBytes.set(0L)
        }
        synchronized(videoDemandLock) { videoDemandLock.notifyAll() }
    }

    fun status(): Status = Status(
        running = running.get(),
        port = serverSocket?.localPort,
        httpsPort = httpsServerSocket?.localPort,
        pairingCode = pairingCode,
        lanAddress = lanAddress(),
        frameReady = frameReady,
        inputReady = inputReady,
        clients = clients.size,
        audioOnComputer = audioOnComputer,
        lastError = lastError,
    )

    fun setAudioOnComputer(enabled: Boolean) {
        audioOnComputer = enabled
        ContainerAudioOutput.routeToRemote(enabled)
        appendLog(
            if (enabled) tr(R.string.remote_audio_output_computer)
            else tr(R.string.remote_audio_output_phone),
        )
    }

    fun logTail(): String = synchronized(logLines) {
        logLines.joinToString("\n")
    }

    private fun bindFirstAvailable(): ServerSocket {
        for (port in 8080..8089) {
            try {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))
                }
            } catch (failure: Exception) {
                appendLog(tr(R.string.remote_port_unavailable, port, failure.message.orEmpty()))
            }
        }
        throw IllegalStateException(tr(R.string.remote_ports_busy))
    }

    private fun bindTlsFirstAvailable(host: String?): ServerSocket {
        val context = LocalTls.serverContext(appContext, host)
        for (port in 8443..8452) {
            try {
                return context.serverSocketFactory.createServerSocket(port).apply {
                    reuseAddress = true
                }
            } catch (failure: Exception) {
                appendLog(
                    tr(R.string.remote_https_port_unavailable, port, failure.message.orEmpty()),
                )
            }
        }
        throw IllegalStateException(tr(R.string.remote_https_ports_busy))
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (failure: Exception) {
                if (running.get()) {
                    appendLog(tr(R.string.remote_accept_failed, failure.message.orEmpty()))
                }
                break
            }
            /* Nagle 会把首帧和后续小片攒到 40ms 再发一个包，直接吃掉我们所有
             * 低延迟设计（WebCodecs + CBR + 无 B 帧 + ACK 流控）的收益。
             * 这是整条链上唯一还没关掉的缓冲。 */
            runCatching { client.tcpNoDelay = true }
            clients += client
            Thread({ handleClient(client) }, "linuxhub-remote-client").apply {
                isDaemon = true
                start()
            }
        }
    }

    /**
     * 本地桌面页会把 guest 的输出环拿回去（[com.doro.terminal.shell.wd.WdRuntime.attachRemoteSurface]
     * 的反向：本地 SurfaceView 接管时 native 侧会摘掉远程目标）。那种情况下编码线程还活着，
     * 但它手里的 input Surface 已经不再是 guest 的渲染目标，画面会冻住。
     * 用户回到「局域网」页时调这里：停掉当前编码器，videoLoop 会走 finally → detach →
     * 下一轮重新建编码器并重新接管 Surface。
     */
    fun reattachVideoIfDetached() {
        if (!running.get()) return
        if (videoSubscribers.isEmpty()) return
        val current = videoEncoder ?: return
        appendLog(tr(R.string.remote_local_takeover))
        runCatching { current.stop() }
    }

    private fun videoLoop() {
        appendLog(tr(R.string.remote_videoloop_entered))
        while (running.get()) {
            var encoder: RemoteH264Encoder? = null
            var restartImmediately = false
            try {
                appendLog(tr(R.string.remote_videoloop_waiting))
                synchronized(videoDemandLock) {
                    while (running.get() && videoSubscribers.isEmpty()) {
                        videoDemandLock.wait(250)
                    }
                }
                if (!running.get()) break
                appendLog(tr(R.string.remote_videoloop_client, videoSubscribers.size))
                /* 网页 onopen 后马上会发第一份 viewport。等它最多 350ms，避免先按
                 * 手机桌面尺寸起一套编码器、随后又因为窗口尺寸不同整套重建。 */
                awaitInitialViewport(350L)
                val setupGeneration = resizeGeneration.get()
                val desktop = LinuxHubDesktopSession.status(appContext)
                val (width, height) = pickVideoSize(desktop.width, desktop.height)
                appendLog(
                    tr(
                        R.string.remote_videoloop_state,
                        desktop.width,
                        desktop.height,
                        width,
                        height,
                    ),
                )
                /* 帧率跟设置页同一个 key（desktopFps）：桌面、远程一套口径。 */
                val preferredFps = android.preference.PreferenceManager
                    .getDefaultSharedPreferences(appContext)
                    .getString("desktopFps", "60")?.toIntOrNull() ?: 60
                /* 0 = 不限：编码器按硬件上限（120）跑，码率给满。 */
                val effectiveFps = if (preferredFps <= 0) {
                    RemoteVideoProfilePolicy.MAX_FRAME_RATE_CEILING
                } else {
                    preferredFps
                }
                val profile = RemoteVideoProfilePolicy.forSize(width, height, effectiveFps)
                encoder = RemoteH264Encoder(
                    width = width,
                    height = height,
                    bitRate = profile.bitRate,
                    frameRate = profile.frameRate,
                    onConfig = ::publishVideoConfig,
                    onPacket = ::publishVideoPacket,
                    onError = {
                        lastError = it
                        appendLog(it)
                    },
                )
                appendLog(tr(R.string.remote_videoloop_start_encoder, width, height))
                val surface = encoder.start()
                /* 启动期间若窗口尺寸变了，stop() 可能因为 running 还没置位而落空。
                 * 这里用代次补一刀：过期编码器直接丢掉，下一轮按新尺寸重建。 */
                if (resizeGeneration.get() != setupGeneration) {
                    appendLog(tr(R.string.remote_stale_encoder_discarded, width, height))
                    restartImmediately = true
                    continue
                }
                videoEncoder = encoder
                /* WD 枚举编码器 buffer 池时会喂探测帧。先让 codec 丢弃输入并在
                 * Kotlin 侧静音输出，探测帧就绝不会进入浏览器码流（花屏/绿块）。 */
                encoder.beginBootstrap()
                appendLog(tr(R.string.remote_videoloop_encoder_started))
                runtime.ensureHeadlessSize(width, height)
                ringWidth = width
                ringHeight = height
                /* 取帧闸门必须跟着编码器帧率走：guest 是"被请求才画"，
                 * 不限速它就会按我们的请求全速渲染（实测 135~166fps），
                 * 编码器只有 profile.frameRate 的吞吐，多出来的全变成积压。 */
                com.doro.terminal.shell.wd.WdBridge.setRemoteTargetFps(profile.frameRate)
                runtime.attachRemoteSurface(surface, width, height)
                if (resizeGeneration.get() != setupGeneration) {
                    appendLog(tr(R.string.remote_encoder_stale_reattach, width, height))
                    restartImmediately = true
                    continue
                }
                appendLog(tr(R.string.remote_videoloop_surface_attached))
                reassertPointer()
                encoder.setStreamingActive(videoSubscribers.isNotEmpty())
                encoder.endBootstrap()
                requestKeyFrame(force = true)
                nudgeGuestRepaint()
                appendLog(
                    tr(
                        R.string.remote_encoder_ready,
                        width,
                        height,
                        profile.bitRateLabel,
                        profile.frameRate,
                    ),
                )
                encoder.await()
                if (running.get()) appendLog(tr(R.string.remote_encoder_exited))
            } catch (failure: Throwable) {
                if (running.get()) {
                    lastError = failure.message ?: failure.javaClass.simpleName
                    appendLog(
                        tr(R.string.remote_encoder_start_failed, failure.message.orEmpty()),
                    )
                }
            } finally {
                frameReady = false
                videoConfig = null
                latestKeyFrame = null
                runtime.detachRemoteSurface()
                runCatching { encoder?.stop() }
                if (videoEncoder === encoder) videoEncoder = null
            }
            if (running.get() && !restartImmediately) Thread.sleep(1_500)
        }
    }

    /**
     * guest 的合成器是"有脏区才画"的：桌面静止时一帧都不出，网页连上来只会看到
     * 黑屏，要动一下鼠标才有画面。attached 之后和每次有客户端连上时，把指针推
     * 1 个像素再推回来，制造一次极小脏区，逼它立刻提交一帧——这是最轻的触发，
     * 不动窗口、不改后端。
     */
    /* 编码器重建、guest 重新认槽之后，浏览器不会立刻再发一条 move：指针就会停在
     * 旧位置不动（"鼠标卡死"）。这里按宿主记住的最后位置补投一次绝对坐标。 */
    private fun reassertPointer() {
        if (!lastPointerSeen) return
        runCatching { WdBridge.pointerMotion(lastPointerX, lastPointerY) }
    }

    private fun nudgeGuestRepaint() {
        Thread {
            runCatching<Unit> {
                WdBridge.pointerMotion(1f, 1f)
                Thread.sleep(60)
                WdBridge.pointerMotion(3f, 2f)
            }
        }.apply { isDaemon = true; name = "husk-remote-nudge" }.start()
    }

    private fun publishVideoConfig(config: RemoteVideoConfig) {
        videoConfig = config
        appendLog(
            tr(R.string.remote_webcodecs_config, config.codec, config.width, config.height),
        )
        val message = config.toMessage()
        videoSubscribers.forEach { it.offerControl(message) }
    }

    private fun publishVideoPacket(packet: RemoteVideoPacket) {
        lastPacketSentAt = SystemClock.elapsedRealtime()
        lastPacketBytes.set(packet.data.size.toLong())
        if (packet.keyFrame) latestKeyFrame = packet
        if (!frameReady) {
            frameReady = true
            appendLog(
                tr(R.string.remote_first_frame_encoded, packet.data.size, packet.keyFrame),
            )
        }
        val message = packet.toMessage()
        var dropped = false
        videoSubscribers.forEach { subscriber ->
            if (!subscriber.offerPacket(message, packet.keyFrame)) dropped = true
        }
        if (dropped) requestKeyFrame()
    }

    /* 浏览器或代理一侧一旦停止读取，Socket 的 write 就会无限期阻塞——Java 没有写超时。
     * 后果不是"丢一帧"，而是这个客户端的 writer 线程永远挂在 clientWriteLock 上，
     * 页面又收不到 onclose 所以不会重连：表现就是远程画面突然卡死、再也回不来。
     * 这里做一道看门狗：某一帧写了超过 4 秒就断开这条连接，页面 1.8 秒后自动重连。 */
    private fun writeWatchdogLoop() {
        while (running.get()) {
            try {
                Thread.sleep(1_000)
                val now = SystemClock.elapsedRealtime()
                writeStartedAt.entries
                    .filter { now - it.value > WRITE_STALL_TIMEOUT_MS }
                    .forEach { entry ->
                        writeStartedAt.remove(entry.key)
                        appendLog(tr(R.string.remote_write_stuck, now - entry.value))
                        runCatching { entry.key.close() }
                    }
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun inputLoop() {
        /* 输入不再起 guest 里的旧 X11 注入桥（python + XTest）：那是 X11 时代的
         * 东西，WD 这棵树没有 X server，它一启动就 `cannot open X11 display`，
         * 远程变成只能看不能点。现在事件在宿主侧直接投进 anland 的 ABS/BTN/KEY
         * 通道（[RemoteWdInput]），所以这里只需要维护 inputReady 这个状态位。 */
        inputReady = true
        appendLog(tr(R.string.remote_input_host_channel))
        while (running.get()) {
            Thread.sleep(500)
        }
        inputReady = false
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = 10_000
            val input = BufferedInputStream(client.getInputStream())
            val output = BufferedOutputStream(client.getOutputStream())
            val requestLine = readLine(input) ?: return
            val requestParts = requestLine.split(' ')
            if (requestParts.size < 2) return
            val method = requestParts[0]
            val rawPath = requestParts[1]
            val path = rawPath.substringBefore('?')
            val query = parseQuery(rawPath.substringAfter('?', ""))
            val headers = readHeaders(input)

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    /* 把当前脚本版本戳写进页面：页面连上来时报给宿主，宿主发现不一致
                     * 就发 reload。以前换包之后，已经开着的标签页永远跑旧脚本。 */
                    val html = appContext.assets.open("remote/index.html")
                        .readBytes()
                        .toString(StandardCharsets.UTF_8)
                        .replace("__PAGE_STAMP__", pageStamp())
                        .toByteArray(StandardCharsets.UTF_8)
                    writeHttp(output, 200, "text/html; charset=utf-8", html)
                }
                method == "GET" && path == "/status" -> {
                    val json = JSONObject()
                        .put("running", running.get())
                        .put("port", serverSocket?.localPort ?: JSONObject.NULL)
                        .put("httpsPort", httpsServerSocket?.localPort ?: JSONObject.NULL)
                        .put("frameReady", frameReady)
                        .put("inputReady", inputReady)
                        .put("videoCodec", "H.264/AVC")
                        .put("videoFrameBytes", lastPacketBytes.get())
                        .put("videoFlow", videoEncoder?.statusLine() ?: JSONObject.NULL)
                        .put("clientRenderMs", clientRenderMs)
                        .put("clientRenderP90Ms", clientRenderP90Ms)
                        .put("clientHardwareDecode", clientHardwareDecode)
                        .put("clients", clients.size)
                        .apply {
                            /* 调试包和 .test 测试包才回配对码：正式包不带，
                             * 否则任何人扫到端口就能连。 */
                            if ((appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 ||
                                appContext.packageName.endsWith(".test")
                            ) {
                                put("debugPairingCode", pairingCode)
                            }
                        }
                        .toString()
                    writeHttp(output, 200, "application/json; charset=utf-8", json.toByteArray())
                }
                method == "GET" && path == "/diag" -> {
                    val json = JSONObject()
                        .put("threads", threadSnapshot())
                        .put("present", WdBridge.presentDiag())
                        .put("flow", videoEncoder?.statusLine() ?: JSONObject.NULL)
                        .put("renderP50Ms", clientRenderMs)
                        .put("renderP90Ms", clientRenderP90Ms)
                        .put("frameReady", frameReady)
                        .put("clients", clients.size)
                        .put("log", JSONArray(synchronized(logLines) { logLines.toList() }))
                    writeHttp(output, 200, "application/json; charset=utf-8", json.toString().toByteArray())
                }
                method == "GET" && path == "/stream" && isWebSocket(headers) -> {
                    if (!pairingMatches(query["code"])) {
                        writeHttp(
                            output,
                            401,
                            "text/plain; charset=utf-8",
                            tr(R.string.remote_bad_pairing_code).toByteArray(),
                        )
                        return
                    }
                    openWebSocket(client, input, output, headers)
                }
                method == "GET" && path == "/audio" && isWebSocket(headers) -> {
                    if (!pairingMatches(query["code"])) {
                        writeHttp(
                            output,
                            401,
                            "text/plain; charset=utf-8",
                            tr(R.string.remote_bad_pairing_code).toByteArray(),
                        )
                        return
                    }
                    openAudioWebSocket(client, input, output, headers)
                }
                method == "GET" && path == "/frame" -> {
                    writeHttp(
                        output,
                        410,
                        "text/plain; charset=utf-8",
                        tr(R.string.remote_png_capture_removed).toByteArray(),
                    )
                }
                method == "POST" && path == "/input" -> {
                    requirePairing(query, output) ?: return
                    val body = readBody(input, headers)
                    val message = runCatching { JSONObject(body) }.getOrNull()
                    if (message == null) {
                        writeHttp(
                            output,
                            400,
                            "text/plain; charset=utf-8",
                            tr(R.string.remote_invalid_json).toByteArray(),
                        )
                    }
                    else {
                        forwardInput(message)
                        writeHttp(output, 204, "text/plain; charset=utf-8", ByteArray(0))
                    }
                }
                else -> writeHttp(output, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
            }
            output.flush()
        } catch (failure: Exception) {
            if (running.get()) {
                appendLog(tr(R.string.remote_client_error, failure.message.orEmpty()))
            }
        } finally {
            clients.remove(client)
            runCatching { client.close() }
        }
    }

    private fun openWebSocket(
        client: Socket,
        input: BufferedInputStream,
        output: BufferedOutputStream,
        headers: Map<String, String>,
    ) {
        val key = headers["sec-websocket-key"] ?: return
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest(
                (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII),
            ),
        )
        val response = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        synchronized(clientWriteLock) {
            output.write(response.toByteArray(StandardCharsets.US_ASCII))
            output.flush()
        }
        client.soTimeout = 80
        val closed = AtomicBoolean(false)
        val subscriber = VideoSubscriber()
        videoSubscribers += subscriber
        synchronized(videoDemandLock) { videoDemandLock.notifyAll() }
        if (videoSubscribers.size == 1) {
            videoEncoder?.setStreamingActive(true)
            requestKeyFrame(force = true)
            nudgeGuestRepaint()
        }
        val cachedConfig = videoConfig
        val cachedKeyFrame = latestKeyFrame
        cachedConfig?.let { subscriber.offerControl(it.toMessage()) }
        cachedKeyFrame?.let { subscriber.offerPacket(it.toMessage(), true) }
        if (cachedConfig == null || cachedKeyFrame == null) requestKeyFrame()
        appendLog(
            if (cachedConfig != null && cachedKeyFrame != null) {
                tr(R.string.remote_page_connected_cached, cachedKeyFrame.data.size)
            } else {
                tr(R.string.remote_page_connected_waiting)
            },
        )

        /* 只用 guest 自己的光标：宿主鼠标给的是绝对坐标，直接驱动 guest 那个指针，
         * 页面上不再额外画一个本地箭头（否则就是"两个鼠标"）。 */
        val localCursor = false
        runCatching {
            val ui = JSONObject().put("type", "ui").put("localCursor", localCursor)
                .toString().toByteArray(StandardCharsets.UTF_8)
            synchronized(clientWriteLock) { writeWebSocketFrame(output, 0x1, ui) }
        }

        val writer = Thread({
            try {
                while (running.get() && !closed.get()) {
                    val outbound = subscriber.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    writeStartedAt[client] = SystemClock.elapsedRealtime()
                    try {
                        synchronized(clientWriteLock) {
                            writeWebSocketFrame(output, 0x2, outbound.message)
                        }
                    } finally {
                        writeStartedAt.remove(client)
                    }
                    if (outbound.frameBytes > 0) videoEncoder?.onFrameSent(outbound.frameBytes)
                }
            } catch (_: InterruptedException) {
                // A closed browser tab interrupts this thread. That is normal.
            } catch (failure: Exception) {
                if (running.get()) {
                    appendLog(tr(R.string.remote_h264_disconnected, failure.message.orEmpty()))
                }
            } finally {
                closed.set(true)
                videoSubscribers.remove(subscriber)
                writeStartedAt.remove(client)
                if (videoSubscribers.isEmpty()) {
                    videoEncoder?.setStreamingActive(false)
                    /* 最后一个网页断开后必须停掉编码器：它还攥着远程 Surface，不停的话
                     * 本地桌面就再也拿不回输出环，看起来就是"用完全程远程之后本地卡死"。
                     * stop() 会让 videoLoop 退出并 detachRemoteSurface()。 */
                    runCatching { videoEncoder?.stop() }
                }
                runCatching { client.close() }
            }
        }, "linuxhub-remote-ws-writer").apply {
            isDaemon = true
            start()
        }
        try {
            while (running.get() && !closed.get()) {
                val frame = try {
                    readWebSocketFrame(input)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: EOFException) {
                    break
                }
                if (frame == null) break
                when (frame.first) {
                    0x1 -> {
                        val message = runCatching {
                            JSONObject(String(frame.second, StandardCharsets.UTF_8))
                        }.getOrNull()
                        if (message != null) forwardInput(message, subscriber)
                    }
                    0x8 -> break
                    0x9 -> synchronized(clientWriteLock) {
                        runCatching { writeWebSocketFrame(output, 0xA, frame.second) }
                    }
                }
            }
        } finally {
            closed.set(true)
            writer.interrupt()
            videoSubscribers.remove(subscriber)
            if (videoSubscribers.isEmpty()) videoEncoder?.setStreamingActive(false)
            clients.remove(client)
            runCatching { client.close() }
        }
    }

    /** Browser PCM channel used only when the user selects computer speakers. */
    private fun openAudioWebSocket(
        client: Socket,
        input: BufferedInputStream,
        output: BufferedOutputStream,
        headers: Map<String, String>,
    ) {
        val key = headers["sec-websocket-key"] ?: return
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest(
                (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII),
            ),
        )
        synchronized(clientWriteLock) {
            output.write(
                ("HTTP/1.1 101 Switching Protocols\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: $accept\r\n\r\n")
                    .toByteArray(StandardCharsets.US_ASCII),
            )
            output.flush()
        }
        client.soTimeout = 80

        val subscriber = AudioSubscriber()
        val registration = ContainerAudioOutput.addListener { samples -> subscriber.offer(samples) }
        val closed = AtomicBoolean(false)
        val format = JSONObject()
            .put("type", "audio-format")
            .put("format", "s16le")
            .put("sampleRate", ContainerAudioOutput.SAMPLE_RATE)
            .put("channels", ContainerAudioOutput.CHANNELS)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        val writer = Thread({
            try {
                synchronized(clientWriteLock) { writeWebSocketFrame(output, 0x1, format) }
                while (running.get() && !closed.get()) {
                    val pcm = subscriber.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    synchronized(clientWriteLock) { writeWebSocketFrame(output, 0x2, pcm) }
                }
            } catch (failure: Exception) {
                if (running.get()) {
                    appendLog(tr(R.string.remote_audio_disconnected, failure.message.orEmpty()))
                }
            } finally {
                closed.set(true)
                runCatching { client.close() }
            }
        }, "linuxhub-remote-audio-writer").apply {
            isDaemon = true
            start()
        }

        try {
            while (running.get() && !closed.get()) {
                val frame = try {
                    readWebSocketFrame(input)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: EOFException) {
                    break
                }
                if (frame == null) break
                when (frame.first) {
                    0x8 -> break
                    0x9 -> synchronized(clientWriteLock) {
                        runCatching { writeWebSocketFrame(output, 0xA, frame.second) }
                    }
                }
            }
        } finally {
            closed.set(true)
            writer.interrupt()
            registration.close()
            runCatching { client.close() }
        }
    }

    private fun sendToAll(text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        videoSubscribers.forEach { it.offerText(bytes) }
    }

    private fun requestKeyFrame(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force) {
            val previous = lastKeyFrameRequestAt.get()
            if (now - previous < KEY_FRAME_REQUEST_INTERVAL_MS) return
            if (!lastKeyFrameRequestAt.compareAndSet(previous, now)) return
        } else {
            lastKeyFrameRequestAt.set(now)
        }
        val encoder = videoEncoder ?: return
        appendLog(tr(R.string.remote_request_key_frame))
        encoder.requestKeyFrame()
    }

    private fun pageStamp(): String {
        cachedPageStamp?.let { return it }
        val stamp = runCatching {
            val bytes = appContext.assets.open("remote/index.html").readBytes()
            val digest = java.security.MessageDigest.getInstance("SHA-1").digest(bytes)
            digest.take(4).joinToString("") { String.format("%02x", it) } + "-${bytes.size}"
        }.getOrDefault("unknown")
        cachedPageStamp = stamp
        return stamp
    }

    private fun forwardInput(message: JSONObject, subscriber: VideoSubscriber? = null) {
        when (message.optString("type")) {
            "hello" -> {
                /* 网页换了脚本之后，已经开着的标签页不会自己重新加载（只重连
                 * WebSocket），于是"改了等于没改"。这里比对版本戳，不一致就让它刷新。 */
                val client = message.optString("page")
                val stamp = pageStamp()
                if (client == "__PAGE_STAMP__") {
                    appendLog(tr(R.string.remote_page_no_stamp))
                } else if (client != stamp) {
                    appendLog(tr(R.string.remote_page_old_script, client, stamp))
                    sendToAll(JSONObject().put("type", "reload").toString())
                } else {
                    appendLog(tr(R.string.remote_page_script_same, stamp))
                }
                return
            }
            "needkey" -> {
                /* 网页解码器报错（小窗口重配、掉了一帧关键帧）之后主动来要一份
                 * 配置+关键帧。以前没有这条路，一次解码失败就永久黑屏。 */
                appendLog(tr(R.string.remote_page_need_key))
                videoConfig?.let { config ->
                    val bytes = config.toMessage()
                    if (subscriber != null) {
                        subscriber.offerControl(bytes)
                    } else {
                        videoSubscribers.forEach { it.offerControl(bytes) }
                    }
                }
                requestKeyFrame(force = true)
                return
            }
            "ack" -> {
                val sequence = message.optLong("seq", -1L)
                if (sequence >= 0L) videoEncoder?.onClientAck(sequence)
                val rd = message.optDouble("rd", -1.0)
                if (rd >= 0.0) {
                    clientRenderMs = rd
                    clientRenderP90Ms = message.optDouble("rd90", rd)
                }
                if (message.has("hw")) clientHardwareDecode = message.optInt("hw", 1) != 0
                return
            }
            "viewport" -> {
                requestViewport(message.optInt("width"), message.optInt("height"))
                return
            }
            "quality" -> {
                requestQuality(message.optInt("width"), message.optInt("height"))
                return
            }
        }
        val desktop = LinuxHubDesktopSession.status(appContext)
        val config = videoConfig
        /* guest 的屏幕尺寸就是**环尺寸**（set_screen_info 用的就是这个），而环尺寸
         * == 编码尺寸 == 视频帧尺寸。所以浏览器帧坐标和 guest 坐标是 1:1，
         * 用会话尺寸去换算会整体缩小：指针横坐标到 68% 就被夹住，感觉就是
         * "鼠标没真正控制它 / 像触摸板"。 */
        val ringW = ringWidth
        val ringH = ringHeight
        val guestW = if (ringW > 0 && ringH > 0) ringW else config?.width ?: desktop.width
        val guestH = if (ringW > 0 && ringH > 0) ringH else config?.height ?: desktop.height
        if (RemoteWdInput.inject(
                message,
                desktopWidth = guestW,
                desktopHeight = guestH,
                frameWidth = guestW,
                frameHeight = guestH,
            )
        ) {
            if (message.optString("type") == "move") {
                lastPointerX = message.optDouble("x", lastPointerX.toDouble()).toFloat()
                lastPointerY = message.optDouble("y", lastPointerY.toDouble()).toFloat()
                lastPointerSeen = true
            }
            return
        }
        appendLog(tr(R.string.remote_input_unmapped, message.optString("type")))
    }

    /**
     * 网页窗口尺寸变化**不再重配编码器**。
     *
     * 以前这里每收到一次 viewport 就 `videoEncoder.stop()` 重建：编码器一停，
     * 视频线程重来一遍、WD 的远程 Surface 重新 attach、guest 侧 consumer 断开重连，
     * 屏幕就黑一下、闪一下。用户在浏览器里拖一下窗口能连闪好几次，就是这条路。
     *
     * 编码尺寸按网页最后报上来的视口定，而不是永久锁定第一份。浏览器窗口改变
     * （地址栏收起、旋转、全屏）时只重建一次编码器；同一目标尺寸重复上报会被
     * 去重，不会形成重建风暴。
     */
    private fun awaitInitialViewport(timeoutMs: Long) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (running.get() && videoSubscribers.isNotEmpty() && requestedVideoWidth == 0) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) return
            Thread.sleep(minOf(remaining, 20L))
        }
    }

    private fun pickVideoSize(desktopWidth: Int, desktopHeight: Int): Pair<Int, Int> {
        /* 网页窗口尺寸优先——它决定"画面能不能铺满那个格子"。只有网页还没报上来的
         * 时候才退回桌面尺寸，并且强制横屏（桌面上报的是手机竖握的 1080x2400，
         * 直接拿去编码就会变成竖屏一条，铺不满窗口）。 */
        val capW = RemoteVideoProfilePolicy.MAX_WIDTH
        val capH = RemoteVideoProfilePolicy.MAX_HEIGHT
        requestedVideoWidth.takeIf { it in 320..capW }?.let { w ->
            val h = requestedVideoHeight
            if (h in 240..capH) return (w and -2) to (h and -2)
        }
        var srcWidth = desktopWidth.takeIf { it >= 320 } ?: RemoteVideoProfilePolicy.DEFAULT_WIDTH
        var srcHeight = desktopHeight.takeIf { it >= 240 } ?: RemoteVideoProfilePolicy.DEFAULT_HEIGHT
        if (srcHeight > srcWidth) {
            val swap = srcWidth
            srcWidth = srcHeight
            srcHeight = swap
        }
        val scale = minOf(capW.toDouble() / srcWidth, capH.toDouble() / srcHeight, 1.0)
        val width = ((srcWidth * scale).roundToInt() and -2).coerceIn(320, capW)
        val height = ((srcHeight * scale).roundToInt() and -2).coerceIn(240, capH)
        return width to height
    }

    private fun requestViewport(sourceWidth: Int, sourceHeight: Int) {
        if (sourceWidth < 320 || sourceHeight < 240) {
            /* 网页会把画面等比缩进窗口，所以这里不换编码尺寸也不会变形；
             * 只记一行，免得以后当成"窗口变小没反应"。 */
            appendLog(tr(R.string.remote_window_too_small, sourceWidth, sourceHeight))
            return
        }
        val capW = RemoteVideoProfilePolicy.MAX_WIDTH
        val capH = RemoteVideoProfilePolicy.MAX_HEIGHT
        /* 短边兜底：窗口再小，也不把 guest 压到畸形分辨率（gnome-shell 在很矮的
         * 屏上会排不下面板/窗口）。按比例放大到短边 400 再受上限约束，
         * 比例不变，所以浏览器那边是等比缩进窗口，不会变形。 */
        val minShortScale = MIN_REMOTE_SHORT_SIDE.toDouble() / minOf(sourceWidth, sourceHeight)
        val scale = minOf(
            maxOf(1.0, minShortScale),
            capW.toDouble() / sourceWidth,
            capH.toDouble() / sourceHeight,
        )
        val targetWidth = ((sourceWidth * scale).roundToInt().coerceIn(320, capW) and -2)
        val targetHeight = ((sourceHeight * scale).roundToInt().coerceIn(240, capH) and -2)
        /* 迟滞：用"绝对值 + 4%"两个条件，而不是以前的 20%。
         * 20% 太粗 —— 窗口从 898x600 放大到 1920x1200 只差 6.9%，被判成"不用重配"，
         * 于是编码尺寸一直停在窗口变大的旧值上，画面被放大插值，越看越糊。
         * 重配 = 停编码器 + 重挂环 + 网页重建解码器，所以仍要留一点容差防抖。 */
        val curW = requestedVideoWidth
        val curH = requestedVideoHeight
        if (curW > 0 && curH > 0) {
            val tolW = maxOf(16, curW / 25)
            val tolH = maxOf(16, curH / 25)
            if (kotlin.math.abs(targetWidth - curW) <= tolW &&
                kotlin.math.abs(targetHeight - curH) <= tolH) return
        }
        applyRemoteSize(
            targetWidth,
            targetHeight,
            tr(R.string.remote_page_window_label, sourceWidth, sourceHeight),
        )
    }

    private fun requestQuality(width: Int, height: Int) {
        if (width < 320 || height < 240) return
        val targetWidth = (width and -2).coerceIn(320, RemoteVideoProfilePolicy.MAX_WIDTH)
        val targetHeight = (height and -2).coerceIn(240, RemoteVideoProfilePolicy.MAX_HEIGHT)
        applyRemoteSize(
            targetWidth,
            targetHeight,
            tr(R.string.remote_page_window_label, width, height),
        )
    }

    /**
     * 改编码尺寸＝重建编码器＋重挂 WD 远程 Surface。只接受真实变化；
     * 同一尺寸每秒重复上报会被去重，不会重建。尺寸代次让视频线程能识别
     * “编码器启动过程中窗口又变了”的竞态。
     */
    private fun applyRemoteSize(targetWidth: Int, targetHeight: Int, source: String) {
        var changed = false
        synchronized(lock) {
            if (requestedVideoWidth == targetWidth && requestedVideoHeight == targetHeight) return
            requestedVideoWidth = targetWidth
            requestedVideoHeight = targetHeight
            resizeGeneration.incrementAndGet()
            videoConfig = null
            latestKeyFrame = null
            frameReady = false
            videoSubscribers.forEach { it.reset() }
            changed = true
        }
        if (changed) {
            appendLog(
                tr(R.string.remote_switch_remote_view, source, targetWidth, targetHeight),
            )
            runCatching { videoEncoder?.stop() }
        }
    }

    private fun requirePairing(query: Map<String, String>, output: OutputStream): Boolean? {
        if (pairingMatches(query["code"])) return true
        writeHttp(
            output,
            401,
            "text/plain; charset=utf-8",
            tr(R.string.remote_bad_pairing_code).toByteArray(),
        )
        return null
    }

    private fun pairingMatches(value: String?): Boolean =
        value != null && value == pairingCode

    private fun writeHttp(
        output: OutputStream,
        status: Int,
        contentType: String,
        body: ByteArray,
        cache: Boolean = true,
    ) {
        val reason = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            410 -> "Gone"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: ${if (cache) "no-store" else "no-store"}\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        output.write(body)
    }

    private fun readLine(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val current = input.read()
            if (current < 0) return if (bytes.size() == 0) null else bytes.toString(StandardCharsets.US_ASCII.name())
            if (current == '\n'.code) {
                val result = bytes.toString(StandardCharsets.US_ASCII.name())
                return result.removeSuffix("\r")
            }
            bytes.write(current)
            if (bytes.size() > 16 * 1024) {
                throw IllegalStateException(tr(R.string.remote_http_header_too_long))
            }
        }
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val result = linkedMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val index = line.indexOf(':')
            if (index > 0) result[line.substring(0, index).trim().lowercase()] = line.substring(index + 1).trim()
        }
        return result
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): String {
        val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 1_000_000) ?: 0
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(bytes, offset, length - offset)
            if (count < 0) break
            offset += count
        }
        return String(bytes, 0, offset, StandardCharsets.UTF_8)
    }

    private fun isWebSocket(headers: Map<String, String>): Boolean =
        headers["upgrade"]?.equals("websocket", ignoreCase = true) == true

    private fun readWebSocketFrame(input: InputStream): Pair<Int, ByteArray>? {
        val first = input.read()
        val second = input.read()
        if (first < 0 || second < 0) throw EOFException()
        val opcode = first and 0x0f
        val masked = (second and 0x80) != 0
        var length = second and 0x7f
        if (length == 126) length = (input.read() shl 8) or input.read()
        else if (length == 127) {
            var value = 0L
            repeat(8) { value = (value shl 8) or input.read().toLong() }
            require(value <= 32L * 1024 * 1024) {
                tr(R.string.remote_websocket_frame_too_large)
            }
            length = value.toInt()
        }
        val mask = if (masked) ByteArray(4).also { input.readFully(it) } else null
        val payload = ByteArray(length).also { input.readFully(it) }
        if (mask != null) for (index in payload.indices) payload[index] = (payload[index].toInt() xor mask[index % 4].toInt()).toByte()
        return opcode to payload
    }

    private fun writeWebSocketFrame(output: OutputStream, opcode: Int, payload: ByteArray) {
        output.write(0x80 or opcode)
        when {
            payload.size < 126 -> output.write(payload.size)
            payload.size <= 0xffff -> {
                output.write(126)
                output.write((payload.size ushr 8) and 0xff)
                output.write(payload.size and 0xff)
            }
            else -> {
                output.write(127)
                repeat(8) { shift -> output.write(((payload.size.toLong() ushr (56 - shift * 8)) and 0xff).toInt()) }
            }
        }
        output.write(payload)
        output.flush()
    }

    private fun InputStream.readFully(buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val count = read(buffer, offset, buffer.size - offset)
            if (count < 0) throw EOFException()
            offset += count
        }
    }

    private fun parseQuery(raw: String): Map<String, String> =
        raw.split('&').filter(String::isNotBlank).associate { part ->
            val key = part.substringBefore('=')
            val value = part.substringAfter('=', "")
            decode(key) to decode(value)
        }

    /**
     * URL 参数解码。
     *
     * 不能用 `URLDecoder.decode(String, Charset)`：那个重载是 Android 13（API 33）才加的，
     * minSdk 28 的机器（Android 9–12）会直接 NoSuchMethodError 崩进程（issue #25）。
     * `decode(String, String)` 从 API 1 就有；UTF-8 是标准字符集，不会抛 UnsupportedEncodingException。
     */
    private fun decode(value: String): String =
        java.net.URLDecoder.decode(value, StandardCharsets.UTF_8.name())

    private fun lanAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList().asSequence() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress }
            ?.hostAddress
    }.getOrNull()

    /** 本进程线程名快照。只看自己 /proc，不需要任何权限。 */
    private fun taskNames(): List<String> = runCatching {
        File("/proc/self/task").list()?.mapNotNull { tid ->
            runCatching { File("/proc/self/task/$tid/comm").readText().trim() }.getOrNull()
        } ?: emptyList()
    }.getOrDefault(emptyList())

    private fun threadSnapshot(): JSONObject {
        val names = taskNames()
        return JSONObject()
            .put("count", names.size)
            .put("present", names.any { it == "HuskWDPresent" })
            .put("encoderOut", names.any { it.startsWith("linuxhub-h264") })
            .put("videoLoop", names.any { it == "linuxhub-video" })
            .put("names", JSONArray(names.sorted()))
    }

    /**
     * 每秒采一次关键线程在不在，**状态一变就记账**（含当时的 flow）。
     * 远程呈现线程（HuskWDPresent）退出 = 客人失去输出目标 = 画面永久定格，
     * 但心跳线程还会继续对着死环打 frames=0，从日志上看不出来。这条记账就是为它。
     */
    private fun startThreadWatchdog() {
        if (watchdogThread != null) return
        watchdogThread = Thread({
            var lastPresent = -1
            var lastEnc = -1
            var lastLoop = -1
            while (running.get()) {
                val names = taskNames()
                val present = if (names.any { it == "HuskWDPresent" }) 1 else 0
                val encOut = if (names.any { it.startsWith("linuxhub-h264") }) 1 else 0
                val vloop = if (names.any { it == "linuxhub-video" }) 1 else 0
                if (present != lastPresent || encOut != lastEnc || vloop != lastLoop) {
                    if (lastPresent >= 0) {
                        appendLog(
                            tr(
                                R.string.remote_thread_state,
                                lastPresent,
                                present,
                                lastEnc,
                                encOut,
                                lastLoop,
                                vloop,
                                names.size,
                                videoEncoder?.statusLine() ?: "-",
                            ),
                        )
                    }
                    lastPresent = present
                    lastEnc = encOut
                    lastLoop = vloop
                }
                Thread.sleep(1000)
            }
        }, "linuxhub-thread-watch").apply { isDaemon = true; start() }
    }

    private fun appendLog(line: String) {
        Log.i(TAG, line)
        synchronized(logLines) {
            logLines.addLast(line)
            while (logLines.size > 200) logLines.removeFirst()
        }
    }

    companion object {
        /* 出帧之后这么久没有新帧，才允许换编码尺寸（等于"这一路已经停了"）。 */
        private const val RESIZE_IDLE_WINDOW_MS = 900L

        /* 远端编码尺寸的短边下限：窗口更小时按比例放大到这个短边，再由浏览器
         * 等比缩回窗口里显示（黑边由页面处理），避免把 guest 压成畸形分辨率。 */
        private const val MIN_REMOTE_SHORT_SIDE = 400

        @Volatile private var instance: RemoteDesktopServer? = null

        fun get(context: Context): RemoteDesktopServer =
            instance ?: synchronized(this) {
                instance ?: RemoteDesktopServer(context).also { instance = it }
            }
    }
}
