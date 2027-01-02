package com.java.myapplication

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.StatFs
import android.text.format.Formatter
import java.io.File
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.doro.terminal.shell.R
import com.doro.terminal.shell.desktop.LinuxHubDesktopSession
import com.doro.terminal.shell.linux.ContainerConfig
import com.doro.terminal.shell.linux.ContainerPaths
import com.doro.terminal.shell.linux.GpuRenderMode
import com.doro.terminal.shell.linux.GpuRuntimeEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale

internal val HomeReady: Color get() = AppPalette.statusGood
internal val HomeWarning: Color get() = AppPalette.statusWarning
private val HomeHairline: Color get() = AppleHairline.copy(alpha = 0.58f)

@Immutable
private data class HomeLiveState(
    val availableMemory: Long = 0L,
    val totalMemory: Long = 0L,
    val availableStorage: Long = 0L,
    val totalStorage: Long = 0L,
    val desktop: LinuxHubDesktopSession.Status? = null,
    val network: HomeNetworkState = HomeNetworkState(),
    val sharedGpuMode: GpuRenderMode? = null,
)

@Immutable
private data class HomeNetworkState(
    val connected: Boolean = false,
    val validated: Boolean = false,
    val transport: String = "离线",
)

@Composable
internal fun HomePage(
    username: String,
    config: ContainerConfig?,
    initIssue: String? = null,
    onOpenRepair: () -> Unit = {},
    onOpenDesktop: () -> Unit,
    onOpenFileTransfer: () -> Unit,
    onOpenUsb: () -> Unit,
    onOpenLan: () -> Unit,
    onOpenAbout: () -> Unit,
    header: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    // 自动检查更新：一进主页立刻发起（网络在 IO 线程，不卡首帧），有新版就弹小玻璃窗；
    // 断网/失败静默。节流在 UpdateCenter.shouldAutoCheck（24 小时最多一次），
    // 点「不再提醒」只屏蔽该 versionCode。
    var pendingUpdate by remember { mutableStateOf(UpdateCenter.available) }
    LaunchedEffect(Unit) {
        if (UpdateCenter.shouldAutoCheck(context)) {
            val found = (UpdateCenter.check(context) as? UpdateCheckResult.Available)?.info
            UpdateCenter.available = found
            pendingUpdate = found
        }
    }
    // "首次桌面预热已完成，请重开"的提示标记，跟 HuskRuntime.CACHE_RESTART_HINT 同一路径。
    val cacheHintFile = remember(context) {
        File(File(context.filesDir, "linux"), com.doro.terminal.shell.linux.HuskRuntime.CACHE_RESTART_HINT)
    }
    var cacheRestartHint by remember { mutableStateOf(cacheHintFile.isFile) }
    val transfers by FileTransferStore.items.collectAsState()
    var live by remember { mutableStateOf(HomeLiveState()) }
    LaunchedEffect(context) {
        while (true) {
            val (nextLive, nextCacheHint) = withContext(Dispatchers.IO) {
                readHomeLiveState(context) to cacheHintFile.isFile
            }
            live = nextLive
            cacheRestartHint = nextCacheHint
            delay(4_000)
        }
    }

    val distro = config?.distribution?.replaceFirstChar { it.uppercase() } ?: "Ubuntu"
    val version = config?.version ?: "24.04"
    val gpu = live.sharedGpuMode?.let { mode ->
        when (mode) {
            GpuRenderMode.ZINK, GpuRenderMode.KGSL -> "高通 Adreno"
            GpuRenderMode.PANVK -> "Mali · PanVK"
            GpuRenderMode.VIRGL -> "Mali · VirGL"
            GpuRenderMode.SOFTWARE -> "软件兼容"
        }
    } ?: config?.gpuProfile?.label ?: "自动检测"
    val initialized = config?.initialized == true
    val abi = Build.SUPPORTED_ABIS.firstOrNull()?.uppercase() ?: "ARM64"
    val deviceName = listOf(Build.MANUFACTURER, Build.MODEL)
        .filter { it.isNotBlank() }
        .joinToString(" ")
        .replaceFirstChar { it.uppercase() }
    val memoryFraction = live.memoryUsedFraction()
    val storageFraction = live.storageUsedFraction()
    val desktopRunning = live.desktop?.let {
        it.running || it.captureReady || it.firstFrameReady
    } == true
    val desktopState = when {
        desktopRunning -> "运行中"
        live.desktop?.lastError != null -> "需要检查"
        else -> "待启动"
    }
    val desktopDetail = when {
        desktopRunning && live.desktop != null -> {
            val uptime = live.desktop!!.uptimeSeconds.formatUptime()
            "${live.desktop!!.width} × ${live.desktop!!.height}" +
                if (uptime.isNotBlank()) " · 已运行 $uptime" else " · Wayland 已连接"
        }
        live.desktop?.lastError != null -> live.desktop!!.lastError.orEmpty()
        else -> "从右下角显示器按钮启动"
    }
    val networkReady = live.network.connected && live.network.validated

    // 首页初始化状态统一收进标题右侧的浮空玻璃球，不再塞进「当前环境」卡片。
    val statusText: String
    val statusColor: Color
    val statusAction: (() -> Unit)?
    when {
        initIssue != null -> {
            statusText = "未完成初始化"
            statusColor = HomeWarning
            statusAction = onOpenRepair
        }
        cacheRestartHint -> {
            statusText = "需重开桌面"
            statusColor = HomeWarning
            statusAction = {
                runCatching { cacheHintFile.delete() }
                cacheRestartHint = false
                onOpenDesktop()
            }
        }
        initialized -> {
            statusText = "已初始化"
            statusColor = HomeReady
            statusAction = null
        }
        else -> {
            statusText = "待初始化"
            statusColor = HomeWarning
            statusAction = onOpenRepair
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 720.dp
        val contentWidth = when {
            wide -> minOf(maxWidth, 980.dp)
            maxWidth >= 600.dp -> minOf(maxWidth, 640.dp)
            else -> maxWidth
        }
        val horizontalPadding = if (wide) 24.dp else 20.dp

        val listState = rememberLinuxHubLazyListState()
        LazyColumn(
            state = listState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .width(contentWidth)
                .fillMaxHeight(),
            contentPadding = PaddingValues(
                start = horizontalPadding,
                end = horizontalPadding,
                top = linuxHubPageContentTopPadding(),
                bottom = if (isMaterial3Ui) 28.dp else 164.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { LinuxHubContentTopProbe() }
            if (wide) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(Modifier.weight(1.15f)) {
                            HomeEnvironmentCard(
                                distro = distro,
                                version = version,
                                username = username,
                                onClick = onOpenAbout,
                            )
                        }
                        Box(Modifier.weight(0.85f)) {
                            HomeServicesCard(
                                desktopState = desktopState,
                                desktopDetail = desktopDetail,
                                desktopWarning = live.desktop?.lastError != null,
                                transferredCount = transfers.count { it.phase == TransferPhase.DONE },
                                transferringCount = transfers.count { it.phase == TransferPhase.RUNNING || it.phase == TransferPhase.PENDING },
                                onOpenFileTransfer = onOpenFileTransfer,
                                onOpenDesktop = onOpenDesktop,
                            )
                        }
                    }
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(
                            modifier = Modifier.weight(1.15f),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            HomeSectionTitle("状态概览")
                            HomeMetricsRow(
                                live = live,
                                memoryFraction = memoryFraction,
                                storageFraction = storageFraction,
                            )
                        }
                        Column(
                            modifier = Modifier.weight(0.85f),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            HomeSectionTitle("连接")
                            HomeConnectionsRow(
                                live = live,
                                onOpenUsb = onOpenUsb,
                                onOpenLan = onOpenLan,
                            )
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HomeSectionTitle("系统信息")
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(Modifier.fillMaxWidth().widthIn(max = 720.dp)) {
                                HomeSystemInfoCard(
                                    deviceName = deviceName,
                                    distro = distro,
                                    version = version,
                                    gpu = gpu,
                                    abi = abi,
                                    username = username,
                                )
                            }
                        }
                    }
                }
            } else {
                item {
                    HomeEnvironmentCard(
                        distro = distro,
                        version = version,
                        username = username,
                        onClick = onOpenAbout,
                    )
                }
                item {
                    HomeDesktopCard(
                        state = desktopState,
                        detail = desktopDetail,
                        warning = live.desktop?.lastError != null,
                        onClick = onOpenDesktop,
                    )
                }
                item {
                    Spacer(Modifier.height(2.dp))
                    HomeSectionTitle("运行状态")
                }
                item {
                    HomeResourceCard(
                        live = live,
                        memoryFraction = memoryFraction,
                        storageFraction = storageFraction,
                        transferredCount = transfers.count { it.phase == TransferPhase.DONE },
                        transferringCount = transfers.count { it.phase == TransferPhase.RUNNING || it.phase == TransferPhase.PENDING },
                        onOpenFileTransfer = onOpenFileTransfer,
                    )
                }
                item {
                    Spacer(Modifier.height(2.dp))
                    HomeSectionTitle("连接")
                }
                item {
                    HomeRemoteCard(
                        live = live,
                        onOpenUsb = onOpenUsb,
                        onOpenLan = onOpenLan,
                    )
                }
                item {
                    Spacer(Modifier.height(2.dp))
                    HomeSectionTitle("系统信息")
                }
                item {
                    HomeSystemInfoCard(
                        deviceName = deviceName,
                        distro = distro,
                        version = version,
                        gpu = gpu,
                        abi = abi,
                        username = username,
                    )
                }
            }

            item {
                Text(
                    text = "LinuxHub · Ubuntu ${config?.version ?: "24.04"} LTS · 本地容器",
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    color = AppleSecondary.copy(alpha = 0.72f),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
        header()
    }
    val update = pendingUpdate
    if (update != null) {
        LinuxHubUpdateDialog(
            info = update,
            onDismiss = {
                pendingUpdate = null
                UpdateCenter.available = null
            },
            onDownload = { info ->
                UpdateCenter.openDownload(context, info)
                pendingUpdate = null
                UpdateCenter.available = null
            },
            onMute = { info ->
                UpdateCenter.mute(context, info.versionCode)
                pendingUpdate = null
                UpdateCenter.available = null
            },
        )
    }
}

@Composable
private fun HomeServicesCard(
    desktopState: String,
    desktopDetail: String,
    desktopWarning: Boolean,
    transferredCount: Int,
    transferringCount: Int,
    onOpenDesktop: () -> Unit,
    onOpenFileTransfer: () -> Unit,
) {
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(24.dp),



    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 7.dp)) {
            HomeServiceRow(
                title = "Ubuntu 桌面",
                value = desktopState,
                detail = desktopDetail,
                icon = { HomeDisplayGlyph(it) },
                warning = desktopWarning,
                onClick = onOpenDesktop,
            )
            if (!isMaterial3Ui) {
                HomeDivider()
                HomeServiceRow(
                    title = "文件传输",
                    value = if (transferringCount > 0) "$transferringCount 个传输中" else "$transferredCount 个",
                    detail = if (transferringCount > 0) "正在搬运，点进去看进度" else "安卓 ↔ Linux 双向搬运",
                    icon = { HomeTransferGlyph(it) },
                    onClick = onOpenFileTransfer,
                )
            }
        }
    }
}

@Composable
private fun HomeDesktopCard(
    state: String,
    detail: String,
    warning: Boolean,
    onClick: () -> Unit,
) {
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(24.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp)) {
            HomeServiceRow(
                title = "Ubuntu 桌面",
                value = state,
                detail = detail,
                icon = { HomeDisplayGlyph(it) },
                warning = warning,
                onClick = onClick,
            )
        }
    }
}

@Composable
private fun HomeResourceCard(
    live: HomeLiveState,
    memoryFraction: Float,
    storageFraction: Float,
    transferredCount: Int,
    transferringCount: Int,
    onOpenFileTransfer: () -> Unit,
) {
    val context = LocalContext.current
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(24.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HomeResourceMetric(
                    label = "可用内存",
                    value = live.availableMemory.asFileSize(context, "读取中"),
                    detail = "共 ${live.totalMemory.asFileSize(context, "读取中")}",
                    fraction = memoryFraction,
                    modifier = Modifier.weight(1f),
                )
                HomeResourceMetric(
                    label = "可用存储",
                    value = live.availableStorage.asFileSize(context, "读取中"),
                    detail = "共 ${live.totalStorage.asFileSize(context, "读取中")}",
                    fraction = storageFraction,
                    modifier = Modifier.weight(1f),
                )
            }
            if (!isMaterial3Ui) {
                Spacer(Modifier.height(10.dp))
                HomeDivider()
                HomeServiceRow(
                    title = "文件传输",
                    value = if (transferringCount > 0) "$transferringCount 个传输中" else "$transferredCount 个",
                    detail = if (transferringCount > 0) "正在搬运，点进去看进度" else "安卓 ↔ Linux 双向搬运",
                    icon = { HomeTransferGlyph(it) },
                    onClick = onOpenFileTransfer,
                )
            }
        }
    }
}

@Composable
private fun HomeResourceMetric(
    label: String,
    value: String,
    detail: String,
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HomeProgressRing(fraction)
        Spacer(Modifier.height(8.dp))
        Text(label, color = AppleSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Text(
            text = value,
            color = AppleInk,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = detail,
            color = AppleSecondary,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeRemoteCard(
    live: HomeLiveState,
    onOpenUsb: () -> Unit,
    onOpenLan: () -> Unit,
) {
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(24.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp)) {
            HomeServiceRow(
                title = "USB 连接",
                value = "端口转发",
                detail = "电脑浏览器 · HTTPS",
                icon = { HomeUsbGlyph(it) },
                onClick = onOpenUsb,
            )
            HomeDivider()
            HomeServiceRow(
                title = "局域网",
                value = "浏览器访问",
                detail = if (live.network.connected) "同一 Wi‑Fi · HTTPS" else "请先连接 Wi‑Fi",
                warning = !live.network.connected,
                icon = { HomeNetworkGlyph(it) },
                onClick = onOpenLan,
            )
        }
    }
}

@Composable
private fun HomeMetricsRow(
    live: HomeLiveState,
    memoryFraction: Float,
    storageFraction: Float,
) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HomeMetricCard(
            label = "可用内存",
            value = live.availableMemory.asFileSize(context, "读取中"),
            detail = "共 ${live.totalMemory.asFileSize(context, "读取中")}",
            fraction = memoryFraction,
            icon = { HomeMemoryGlyph(it) },
            modifier = Modifier.weight(1f),
        )
        HomeMetricCard(
            label = "可用存储",
            value = live.availableStorage.asFileSize(context, "读取中"),
            detail = "共 ${live.totalStorage.asFileSize(context, "读取中")}",
            fraction = storageFraction,
            icon = { HomeStorageGlyph(it) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun HomeConnectionsRow(
    live: HomeLiveState,
    onOpenUsb: () -> Unit,
    onOpenLan: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HomeConnectionCard(
            label = "USB 连接",
            value = "端口转发",
            detail = "电脑浏览器 · HTTPS",
            warning = false,
            icon = { HomeUsbGlyph(it) },
            modifier = Modifier.weight(1f),
            onClick = onOpenUsb,
        )
        HomeConnectionCard(
            label = "局域网",
            value = "浏览器访问",
            detail = if (live.network.connected) "同一 Wi‑Fi · HTTPS" else "请先连接 Wi‑Fi",
            warning = !live.network.connected,
            icon = { HomeNetworkGlyph(it) },
            modifier = Modifier.weight(1f),
            onClick = onOpenLan,
        )
    }
}

@Composable
private fun HomeSystemInfoCard(
    deviceName: String,
    distro: String,
    version: String,
    gpu: String,
    abi: String,
    username: String,
) {
    LinuxHubPressable {
        GlassPane(
            modifier = Modifier.fillMaxWidth(),
            shape = continuousRoundedShape(24.dp),



        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 9.dp)) {
                HomeInfoRow("设备", deviceName.ifBlank { "Android" })
                HomeInfoRow("Ubuntu", "$distro $version LTS")
                HomeInfoRow("GPU 线路", gpu)
                HomeInfoRow("Android", "Android ${Build.VERSION.RELEASE}")
                HomeInfoRow("架构", abi)
                HomeInfoRow("用户", username, last = true)
            }
        }
    }
}

@Composable
private fun HomeHeader(
    statusText: String,
    statusColor: Color,
    onStatusClick: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "LinuxHub",
            modifier = Modifier.weight(1f),
            color = AppleInk,
            fontSize = 29.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(12.dp))
        HomeStatusBubble(
            text = statusText,
            color = statusColor,
            onClick = onStatusClick,
        )
    }
}

/**
 * 首页初始化状态球：独立浮在标题右侧的玻璃，不再占用「当前环境」卡片。
 * 绿色 = 已初始化，橙色 = 待初始化 / 未完成初始化 / 需重开桌面；有动作时整颗可点。
 */
@Composable
internal fun HomeStatusBubble(
    text: String,
    color: Color,
    onClick: (() -> Unit)?,
) {
    GlassPane(
        modifier = Modifier.height(38.dp),
        shape = continuousRoundedShape(50f),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxHeight().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color, CircleShape),
            )
            Text(
                text = text,
                color = color,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HomeEnvironmentCard(
    distro: String,
    version: String,
    username: String,
    onClick: () -> Unit,
) {
    val shape = continuousRoundedShape(28.dp)
    LinuxHubPressable(onClick = onClick) {
        GlassPane(
            modifier = Modifier.fillMaxWidth(),
            shape = shape,



        ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(R.drawable.home_linuxhub_mark),
                    contentDescription = null,
                    modifier = Modifier.size(78.dp),
                )
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(
                        text = "当前环境",
                        color = AppleSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp,
                    )
                    Text(
                        text = "$distro $version LTS",
                        color = AppleInk,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            HomeDivider()
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "$username@Linuxhub",
                    modifier = Modifier.weight(1f),
                    color = AppleInk,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                HomeTag("Husk")
                Spacer(Modifier.size(6.dp))
                HomeTag("GNOME")
            }
        }
        }
    }
}

@Composable
private fun HomeTag(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .background(AppleSurface.copy(alpha = 0.72f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        color = AppleSecondary,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
    )
}

@Composable
private fun HomeMetricCard(
    label: String,
    value: String,
    detail: String,
    fraction: Float,
    icon: @Composable (Color) -> Unit,
    modifier: Modifier = Modifier,
) {
    LinuxHubPressable(modifier = modifier.height(156.dp)) {
        GlassPane(
            modifier = Modifier.fillMaxSize(),
            shape = continuousRoundedShape(24.dp),



        ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 15.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .background(AppleSurface.copy(alpha = 0.74f), continuousRoundedShape(9.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    icon(AppleInk)
                }
                Text(
                    text = label,
                    modifier = Modifier.padding(start = 8.dp),
                    color = AppleSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = value,
                        color = AppleInk,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.4).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "可用",
                        color = AppleSecondary,
                        fontSize = 10.sp,
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = detail,
                        color = AppleSecondary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                HomeProgressRing(fraction)
            }
        }
        }
    }
}

@Composable
private fun HomeProgressRing(fraction: Float) {
    val percentage = (fraction.coerceIn(0f, 1f) * 100).toInt()
    Box(
        modifier = Modifier
            .size(84.dp)
            .semantics { contentDescription = "已使用 $percentage%" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 5.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = AppleHairline.copy(alpha = 0.68f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            drawArc(
                color = AppleInk,
                startAngle = -90f,
                sweepAngle = 360f * fraction.coerceIn(0f, 1f),
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Text(
            text = "$percentage%",
            color = AppleInk,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun HomeServiceRow(
    title: String,
    value: String,
    detail: String,
    icon: @Composable (Color) -> Unit,
    warning: Boolean = false,
    onClick: () -> Unit,
) {
    LinuxHubPressable(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(72.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(AppleSurface.copy(alpha = 0.72f), continuousRoundedShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            icon(if (warning) HomeWarning else AppleInk)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, color = AppleInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = detail,
                color = if (warning) HomeWarning else AppleSecondary,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
            Text(
                text = value,
                color = if (warning) HomeWarning else AppleInk,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HomeConnectionCard(
    label: String,
    value: String,
    detail: String,
    warning: Boolean,
    icon: @Composable (Color) -> Unit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = continuousRoundedShape(22.dp)
    LinuxHubPressable(
        onClick = onClick,
        modifier = modifier.height(116.dp),
    ) {
        GlassPane(
            modifier = Modifier.fillMaxSize(),
            shape = shape,



        ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .background(AppleSurface.copy(alpha = 0.74f), continuousRoundedShape(9.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    icon(if (warning) HomeWarning else AppleInk)
                }
                Text(
                    text = label,
                    modifier = Modifier.padding(start = 8.dp),
                    color = AppleSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = value,
                color = if (warning) HomeWarning else AppleInk,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                color = if (warning) HomeWarning else AppleSecondary,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        }
    }
}

@Composable
private fun HomeSectionTitle(title: String, detail: String? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            color = AppleInk,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.1).sp,
        )
        if (detail != null) {
            Text(detail, color = AppleSecondary, fontSize = 11.sp)
        }
    }
}

@Composable
private fun HomeDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(HomeHairline))
}

@Composable
private fun HomeInfoRow(label: String, value: String, last: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().height(43.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = AppleSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(
            text = value,
            color = AppleInk,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (!last) HomeDivider()
}

@Composable
private fun HomeMemoryGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_memory),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(16.dp),
    )
}

@Composable
private fun HomeStorageGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_storage),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(16.dp),
    )
}


@Composable
private fun HomeTransferGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_transfer),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(18.dp),
    )
}

@Composable
private fun HomeDisplayGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_display),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(18.dp),
    )
}

@Composable
private fun HomeSettingsGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_settings),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(18.dp),
    )
}

@Composable
private fun HomeNetworkGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_lan),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(18.dp),
    )
}

@Composable
private fun HomeUsbGlyph(color: Color) {
    Icon(
        painter = painterResource(R.drawable.ic_msg_usb),
        contentDescription = null,
        tint = color,
        modifier = Modifier.size(18.dp),
    )
}

private fun readHomeLiveState(context: Context): HomeLiveState {
    val memoryInfo = ActivityManager.MemoryInfo()
    runCatching {
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memoryInfo)
    }
    val storageStat = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val activeNetwork = connectivity?.activeNetwork
    val capabilities = activeNetwork?.let(connectivity::getNetworkCapabilities)
    val network = HomeNetworkState(
        connected = capabilities != null,
        validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
        transport = when {
            capabilities == null -> "离线"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动网络"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "已连接"
        },
    )
    return HomeLiveState(
        availableMemory = memoryInfo.availMem,
        totalMemory = memoryInfo.totalMem,
        availableStorage = storageStat?.availableBytes ?: 0L,
        totalStorage = storageStat?.totalBytes ?: 0L,
        desktop = runCatching { LinuxHubDesktopSession.status(context) }.getOrNull(),
        network = network,
        sharedGpuMode = runCatching {
            GpuRuntimeEnvironment.sharedMode(ContainerPaths(context).rootfsDir)
        }.getOrNull(),
    )
}

private fun HomeLiveState.memoryUsedFraction(): Float {
    if (totalMemory <= 0L) return 0f
    return ((totalMemory - availableMemory).toDouble() / totalMemory.toDouble())
        .coerceIn(0.0, 1.0)
        .toFloat()
}

private fun HomeLiveState.storageUsedFraction(): Float {
    if (totalStorage <= 0L) return 0f
    return ((totalStorage - availableStorage).toDouble() / totalStorage.toDouble())
        .coerceIn(0.0, 1.0)
        .toFloat()
}

private fun Long.asFileSize(context: Context, fallback: String = "未知"): String =
    if (this > 0L) Formatter.formatFileSize(context, this) else fallback

private fun Long.formatUptime(): String = when {
    this <= 0L -> ""
    this < 60L -> "${this} 秒"
    this < 3_600L -> "${this / 60L} 分钟"
    this < 86_400L -> "${this / 3_600L} 小时"
    else -> "${this / 86_400L} 天"
}
