package com.doro.terminal.shell.linux

import android.content.Context
import com.doro.terminal.shell.desktop.LinuxHubDesktopSession
import java.io.File
import java.security.MessageDigest

/** User-visible state of one hardware endpoint exposed by the Husk runtime. */
enum class HuskEndpointState {
    ACTIVE,
    READY,
    LIMITED,
    OFFLINE,
    NOT_ENABLED,
}

data class HuskEndpointStatus(
    val id: String,
    val title: String,
    val detail: String,
    val state: HuskEndpointState,
)

data class HuskRuntimeSnapshot(
    val runtimeDeployed: Boolean,
    val loaderDeployed: Boolean,
    val loaderSha256Prefix: String?,
    val bridgeRunning: Boolean,
    val desktopRunning: Boolean,
    val mediaRunning: Boolean,
    val endpoints: List<HuskEndpointStatus>,
)

/**
 * Reads the single app-side Husk status contract used by the home and about
 * screens. A socket or IIO view is the proof that an endpoint is live; a
 * capability row alone is only a declaration and never promotes it to ACTIVE.
 */
object HuskRuntimeStatus {
    private const val CAPABILITIES_FILE = "husk-capabilities.txt"
    private const val ROOTFS_REL = "linux/distributions/ubuntu-24.04/rootfs"
    private const val LOADER_REL = "linux/husk/libld.so"

    private data class DigestCache(
        val path: String,
        val length: Long,
        val modified: Long,
        val digest: String,
    )

    @Volatile private var digestCache: DigestCache? = null

    fun read(
        context: Context,
        desktop: LinuxHubDesktopSession.Status? = null,
    ): HuskRuntimeSnapshot {
        val app = context.applicationContext
        return inspect(
            filesDir = app.filesDir,
            debugHost = app.packageName.endsWith(".husk"),
            desktopRunning = desktop?.let {
                it.running || it.captureReady || it.firstFrameReady
            } == true,
            bridgeRunning = HuskBridgeController.status(app).running,
        )
    }

    internal fun inspect(
        filesDir: File,
        debugHost: Boolean,
        desktopRunning: Boolean,
        bridgeRunning: Boolean,
    ): HuskRuntimeSnapshot {
        val rootfs = File(filesDir, ROOTFS_REL)
        val loader = File(filesDir, LOADER_REL)
        val capabilities = readCapabilities(File(filesDir, CAPABILITIES_FILE))
        val media = mediaState(rootfs)
        val bridge = bridgeRunning || listOf(
            "run/husk/camera.sock",
            "run/husk/audio-out.sock",
            "run/husk/audio-in.sock",
            "run/husk/gps.sock",
        ).any { File(rootfs, it).exists() }

        return HuskRuntimeSnapshot(
            runtimeDeployed = rootfs.isDirectory,
            loaderDeployed = loader.isFile,
            loaderSha256Prefix = loaderSha256(loader),
            bridgeRunning = bridge,
            desktopRunning = desktopRunning,
            mediaRunning = media,
            endpoints = listOf(
                socketEndpoint(
                    rootfs = rootfs,
                    id = "camera",
                    title = "相机",
                    socket = "run/husk/camera.sock",
                    present = capabilities.present("camera"),
                    ready = capabilities.ready("camera"),
                    debugHost = debugHost,
                    bridgeRunning = bridge,
                    readyDetail = "Camera2 → V4L2 façade 已连接",
                    limitedDetail = "Camera2 已授权 · 等待应用取流",
                    offDetail = "未授权，或硬件桥未启动",
                ),
                socketEndpoint(
                    rootfs = rootfs,
                    id = "audio-in",
                    title = "麦克风",
                    socket = "run/husk/audio-in.sock",
                    present = capabilities.present("audio-in"),
                    ready = capabilities.ready("audio-in"),
                    debugHost = debugHost,
                    bridgeRunning = bridge,
                    readyDetail = "AAudio 采集桥已就绪",
                    limitedDetail = "采集权限已声明 · 等待取流",
                    offDetail = "未授权，或采集桥未启动",
                ),
                socketEndpoint(
                    rootfs = rootfs,
                    id = "audio-out",
                    title = "音频输出",
                    socket = "run/husk/audio-out.sock",
                    present = capabilities.present("audio-out"),
                    ready = capabilities.ready("audio-out"),
                    debugHost = debugHost,
                    bridgeRunning = bridge,
                    readyDetail = "AAudio 输出桥已就绪",
                    limitedDetail = "输出接口已声明 · 等待播放",
                    offDetail = "输出桥未启动",
                ),
                fileEndpoint(
                    rootfs = rootfs,
                    id = "sensors",
                    title = "传感器",
                    relativePath = "sys/class/iio/iio:device0",
                    present = capabilities.present("sensors"),
                    ready = capabilities.ready("sensors"),
                    debugHost = debugHost,
                    bridgeRunning = bridge,
                    readyDetail = "IIO 视图已发布",
                    limitedDetail = "传感器接口已声明 · 等待数据",
                    offDetail = "IIO 视图或硬件桥未启动",
                ),
                socketEndpoint(
                    rootfs = rootfs,
                    id = "location",
                    title = "定位",
                    socket = "run/husk/gps.sock",
                    present = capabilities.present("location"),
                    ready = capabilities.ready("location"),
                    debugHost = debugHost,
                    bridgeRunning = bridge,
                    readyDetail = "gpsd 端点已就绪",
                    limitedDetail = "定位已声明 · 仅已验证最后位置",
                    offDetail = "未授权，或定位桥未启动",
                ),
                socketEndpoint(
                    rootfs = rootfs,
                    id = "encoder",
                    title = "视频编码",
                    socket = "run/husk/encoder.sock",
                    present = capabilities.present("encoder") ||
                        capabilities.present("video-encode"),
                    ready = capabilities.ready("encoder") ||
                        capabilities.ready("video-encode"),
                    debugHost = debugHost,
                    bridgeRunning = bridge,
                    readyDetail = "MediaCodec 编码端点已就绪",
                    limitedDetail = "接口已定义 · 编码器未启用",
                    offDetail = "编码桥未启动",
                    allowReadinessWithoutBridge = false,
                ),
                socketEndpoint(
                    rootfs = rootfs,
                    id = "video",
                    title = "视频解码",
                    socket = "run/husk/video.sock",
                    present = capabilities.present("video") ||
                        capabilities.present("video-decode"),
                    ready = capabilities.ready("video") ||
                        capabilities.ready("video-decode"),
                    debugHost = debugHost,
                    bridgeRunning = bridge,
                    readyDetail = "MediaCodec 解码端点已就绪",
                    limitedDetail = "接口已定义 · 解码器未启用",
                    offDetail = "视频桥未启动",
                    allowReadinessWithoutBridge = false,
                ),
            ),
        )
    }

    private fun socketEndpoint(
        rootfs: File,
        id: String,
        title: String,
        socket: String,
        present: Boolean,
        ready: Boolean,
        debugHost: Boolean,
        bridgeRunning: Boolean,
        readyDetail: String,
        limitedDetail: String,
        offDetail: String,
        allowReadinessWithoutBridge: Boolean = true,
    ): HuskEndpointStatus {
        val exists = File(rootfs, socket).exists()
        val state = when {
            !debugHost -> HuskEndpointState.NOT_ENABLED
            exists && bridgeRunning && ready -> HuskEndpointState.ACTIVE
            present && ready && allowReadinessWithoutBridge -> HuskEndpointState.READY
            present -> HuskEndpointState.LIMITED
            else -> HuskEndpointState.OFFLINE
        }
        val detail = when (state) {
            HuskEndpointState.ACTIVE -> readyDetail
            HuskEndpointState.READY -> limitedDetail
            HuskEndpointState.LIMITED -> limitedDetail
            HuskEndpointState.OFFLINE -> offDetail
            HuskEndpointState.NOT_ENABLED -> "正式包不加载测试硬件桥"
        }
        return HuskEndpointStatus(id, title, detail, state)
    }

    private fun fileEndpoint(
        rootfs: File,
        id: String,
        title: String,
        relativePath: String,
        present: Boolean,
        ready: Boolean,
        debugHost: Boolean,
        bridgeRunning: Boolean,
        readyDetail: String,
        limitedDetail: String,
        offDetail: String,
    ): HuskEndpointStatus {
        val exists = File(rootfs, relativePath).exists()
        val state = when {
            !debugHost -> HuskEndpointState.NOT_ENABLED
            exists && bridgeRunning && ready -> HuskEndpointState.ACTIVE
            present && ready -> HuskEndpointState.READY
            present -> HuskEndpointState.LIMITED
            else -> HuskEndpointState.OFFLINE
        }
        val detail = when (state) {
            HuskEndpointState.ACTIVE -> readyDetail
            HuskEndpointState.READY -> limitedDetail
            HuskEndpointState.LIMITED -> limitedDetail
            HuskEndpointState.OFFLINE -> offDetail
            HuskEndpointState.NOT_ENABLED -> "正式包不加载测试硬件桥"
        }
        return HuskEndpointStatus(id, title, detail, state)
    }

    private fun mediaState(rootfs: File): Boolean {
        val runtimeRoot = File(rootfs, "tmp")
        val dirs = runtimeRoot.listFiles { file -> file.isDirectory && file.name.startsWith("runtime-") }
            .orEmpty()
        return dirs.any { dir ->
            File(dir, "pipewire-0").exists() &&
                (File(dir, "husk-media/pipewire.pid").isFile ||
                    File(dir, "husk-media/wireplumber.pid").isFile ||
                    File(dir, "husk-media-pipewire.pid").isFile ||
                    File(dir, "husk-media-wireplumber.pid").isFile)
        }
    }

    private fun readCapabilities(file: File): CapabilityRows = runCatching {
        if (!file.isFile) return@runCatching CapabilityRows.EMPTY
        parseCapabilities(file.readText())
    }.getOrDefault(CapabilityRows.EMPTY)

    internal fun parseCapabilities(text: String): CapabilityRows {
        val rows = linkedMapOf<String, Map<String, String>>()
        text.lineSequence()
            .map(String::trim)
            .filter { it.startsWith("caps|") }
            .forEach { line ->
                val fields = line.split('|')
                if (fields.size < 3) return@forEach
                val id = fields[1].trim()
                if (id.isBlank()) return@forEach
                val values = fields.drop(2).mapNotNull { field ->
                    val separator = field.indexOf('=')
                    if (separator <= 0) null
                    else field.substring(0, separator).trim() to field.substring(separator + 1).trim()
                }.toMap()
                rows[id] = rows[id].orEmpty() + values
            }
        return CapabilityRows(rows)
    }

    private fun loaderSha256(file: File): String? {
        if (!file.isFile) return null
        val cached = digestCache
        if (cached != null &&
            cached.path == file.absolutePath &&
            cached.length == file.length() &&
            cached.modified == file.lastModified()
        ) return cached.digest

        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }.take(12)
        }.getOrNull()?.also { value ->
            digestCache = DigestCache(
                path = file.absolutePath,
                length = file.length(),
                modified = file.lastModified(),
                digest = value,
            )
        }
    }

    internal data class CapabilityRows(
        val rows: Map<String, Map<String, String>>,
    ) {
        fun present(id: String): Boolean =
            rows[id]?.get("present")?.equals("yes", ignoreCase = true) == true

        /**
         * New capability rows carry a `husk=` state. Old rows had only
         * `present=yes`; retain the previous semantics until the helper
         * refreshes the file.
         */
        fun ready(id: String): Boolean {
            val row = rows[id] ?: return false
            val husk = row["husk"]
            return if (husk == null) {
                row["present"]?.equals("yes", ignoreCase = true) == true
            } else {
                husk.equals("ready", ignoreCase = true)
            }
        }

        companion object {
            val EMPTY = CapabilityRows(emptyMap())
        }
    }
}
