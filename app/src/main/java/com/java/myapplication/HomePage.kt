package com.java.myapplication

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.StatFs
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import ai.lotus.liquidglass.LiquidGlassSurface
import com.doro.terminal.shell.R
import com.doro.terminal.shell.desktop.LinuxHubDesktopSession
import com.doro.terminal.shell.linux.ContainerConfig
import com.doro.terminal.shell.linux.HuskBridgeController
import com.doro.terminal.shell.linux.HuskEndpointState
import com.doro.terminal.shell.linux.HuskEndpointStatus
import com.doro.terminal.shell.linux.HuskRuntimeSnapshot
import com.doro.terminal.shell.linux.HuskRuntimeStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val HomeReady = Color(0xFF258A4A)
private val HomeWarning = Color(0xFFB25000)
private val HomeMuted = Color(0xFF8A8A8F)
private val HomeHairline = AppleHairline.copy(alpha = 0.62f)

@Immutable
private data class HomeLiveState(
    val availableMemory: Long = 0L,
    val totalMemory: Long = 0L,
    val availableStorage: Long = 0L,
    val totalStorage: Long = 0L,
    val desktop: LinuxHubDesktopSession.Status? = null,
    val network: HomeNetworkState = HomeNetworkState(),
    val husk: HuskRuntimeSnapshot? = null,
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
    terminalCount: Int,
    onOpenTerminal: () -> Unit,
    onOpenDesktop: () -> Unit,
    onOpenUsb: () -> Unit,
    onOpenLan: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var live by remember { mutableStateOf(HomeLiveState()) }

    suspend fun refresh() {
        live = withContext(Dispatchers.IO) { readHomeLiveState(context) }
    }

    LaunchedEffect(context) {
        while (true) {
            refresh()
            delay(4_000)
        }
    }

    val runtime = live.husk
    val initialized = config?.initialized == true
    val desktopRunning = live.desktop?.let {
        it.running || it.captureReady || it.firstFrameReady
    } == true
    val memoryFraction = live.memoryUsedFraction()
    val storageFraction = live.storageUsedFraction()
    val version = config?.version ?: "24.04"
    val gpu = config?.gpuProfile?.label ?: "自动检测"
    val abi = Build.SUPPORTED_ABIS.firstOrNull()?.uppercase() ?: "ARM64"
    val deviceName = listOf(Build.MANUFACTURER, Build.MODEL)
        .filter { it.isNotBlank() }
        .joinToString(" ")
        .replaceFirstChar { it.uppercase() }
    val activeEndpoints = runtime?.endpoints.orEmpty().count {
        it.state == HuskEndpointState.ACTIVE
    }
    val healthText = when {
        !initialized -> "等待初始化"
        live.desktop?.lastError != null -> "桌面需要检查"
        desktopRunning -> "工作区运行中"
        runtime?.runtimeDeployed == true -> "Runtime 就绪"
        else -> "等待 Runtime"
    }
    val healthColor = when {
        !initialized || live.desktop?.lastError != null -> HomeWarning
        else -> HomeReady
    }

    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding()) {
        val wide = maxWidth >= 720.dp
        val contentWidth = when {
            wide -> minOf(maxWidth, 940.dp)
            maxWidth >= 600.dp -> minOf(maxWidth, 640.dp)
            else -> maxWidth
        }
        val horizontalPadding = if (wide) 24.dp else 20.dp

        LazyColumn(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .width(contentWidth)
                .fillMaxHeight(),
            contentPadding = PaddingValues(
                start = horizontalPadding,
                end = horizontalPadding,
                top = 18.dp,
                bottom = 164.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                HomeHeader(
                    status = healthText,
                    statusColor = healthColor,
                    onOpenAbout = onOpenAbout,
                )
            }
            item {
                HomeHeroCard(
                    username = username,
                    version = version,
                    initialized = initialized,
                    desktopRunning = desktopRunning,
                    runtime = runtime,
                    activeEndpoints = activeEndpoints,
                )
            }
            item {
                HomePrimaryActions(
                    desktopRunning = desktopRunning,
                    terminalCount = terminalCount,
                    onOpenDesktop = onOpenDesktop,
                    onOpenTerminal = onOpenTerminal,
                )
            }
            item {
                HomeRuntimeCard(
                    runtime = runtime,
                    desktop = live.desktop,
                    gpu = gpu,
                    onManageBridge = {
                        scope.launch(Dispatchers.IO) {
                            if (runtime?.bridgeRunning == true) {
                                HuskBridgeController.restart(context)
                            } else {
                                HuskBridgeController.ensureStarted(context)
                            }
                            delay(350)
                            refresh()
                        }
                    },
                )
            }
            item {
                HomeSectionHeading(
                    title = "硬件接口",
                    detail = if (activeEndpoints > 0) "$activeEndpoints 条链路正在工作" else "按真实 socket / IIO 视图判定",
                )
            }
            item {
                HomeEndpointGrid(runtime?.endpoints.orEmpty())
            }
            item {
                HomeSectionHeading(title = "本机资源", detail = "实时")
            }
            item {
                HomeMetricsRow(
                    live = live,
                    memoryFraction = memoryFraction,
                    storageFraction = storageFraction,
                )
            }
            item {
                HomeSectionHeading(title = "连接", detail = "USB 与局域网")
            }
            item {
                HomeConnectionsRow(
                    live = live,
                    onOpenUsb = onOpenUsb,
                    onOpenLan = onOpenLan,
                )
            }
            item {
                HomeSectionHeading(title = "运行环境", detail = "设备与版本")
            }
            item {
                HomeSystemInfoCard(
                    deviceName = deviceName,
                    version = version,
                    gpu = gpu,
                    abi = abi,
                    username = username,
                    runtime = runtime,
                )
            }
            item {
                Text(
                    text = "Husk Runtime · Ubuntu $version LTS · Android 本机用户态",
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    color = AppleSecondary.copy(alpha = 0.72f),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun HomeHeader(
    status: String,
    statusColor: Color,
    onOpenAbout: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "Husk",
                color = AppleInk,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1.0).sp,
            )
            Text(
                text = "Android 上的原生 Linux 工作区",
                color = AppleSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        LinuxHubPressable(onClick = onOpenAbout, pressedScale = 0.95f) {
            Row(
                modifier = Modifier
                    .background(AppleSurface.copy(alpha = 0.72f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.size(7.dp).background(statusColor, CircleShape))
                Text(status, color = AppleInk, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun HomeHeroCard(
    username: String,
    version: String,
    initialized: Boolean,
    desktopRunning: Boolean,
    runtime: HuskRuntimeSnapshot?,
    activeEndpoints: Int,
) {
    LinuxHubPressable {
        LiquidGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(30.dp),
            strength = 0.60f,
            rimAlpha = 0.58f,
            elevation = 9.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .background(AppleSurface.copy(alpha = 0.78f), RoundedCornerShape(19.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(R.drawable.home_linuxhub_mark),
                            contentDescription = null,
                            modifier = Modifier.size(76.dp),
                        )
                    }
                    Spacer(Modifier.width(15.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (initialized) "Linux 已经在这里运行" else "准备你的 Linux 工作区",
                            color = AppleInk,
                            fontSize = 21.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.35).sp,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (desktopRunning) {
                                "GNOME 桌面正在本机会话中运行"
                            } else {
                                "glibc · GNOME 46 · zink / PanVK"
                            },
                            color = AppleSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HomeChip("Ubuntu $version", AppleInk)
                    HomeChip("Husk", if (runtime?.runtimeDeployed == true) HomeReady else HomeWarning)
                    HomeChip(
                        "$activeEndpoints 个硬件端点",
                        if (activeEndpoints > 0) HomeReady else HomeMuted,
                        Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(13.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = username,
                        color = AppleInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "  ·  Android 同 UID 硬件桥  ·  无 ptrace",
                        color = AppleSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeChip(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .background(color.copy(alpha = 0.10f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(5.dp).background(color, CircleShape))
        Text(
            text = text,
            color = if (color == AppleInk) AppleInk else color,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomePrimaryActions(
    desktopRunning: Boolean,
    terminalCount: Int,
    onOpenDesktop: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HomePrimaryAction(
            eyebrow = if (desktopRunning) "继续使用" else "主入口",
            title = "进入桌面",
            detail = if (desktopRunning) "GNOME 正在运行" else "GNOME 46 · Wayland（WD）",
            symbol = "D",
            emphasized = true,
            modifier = Modifier.weight(1.2f),
            onClick = onOpenDesktop,
        )
        HomePrimaryAction(
            eyebrow = "命令行",
            title = "终端",
            detail = if (terminalCount > 0) "$terminalCount 个会话在线" else "打开 Linux Shell",
            symbol = ">_",
            emphasized = false,
            modifier = Modifier.weight(0.8f),
            onClick = onOpenTerminal,
        )
    }
}

@Composable
private fun HomePrimaryAction(
    eyebrow: String,
    title: String,
    detail: String,
    symbol: String,
    emphasized: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    LinuxHubPressable(onClick = onClick, modifier = modifier.height(132.dp)) {
        LiquidGlassSurface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(25.dp),
            strength = if (emphasized) 0.64f else 0.54f,
            rimAlpha = if (emphasized) 0.60f else 0.50f,
            elevation = if (emphasized) 8.dp else 6.dp,
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 15.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .background(
                                if (emphasized) AppleInk else AppleSurface.copy(alpha = 0.76f),
                                RoundedCornerShape(11.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = symbol,
                            color = if (emphasized) Color.White else AppleInk,
                            fontFamily = FontFamily.Monospace,
                            fontSize = if (symbol == ">_") 11.sp else 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.width(9.dp))
                    Text(
                        text = eyebrow,
                        color = AppleSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(title, color = AppleInk, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text(
                    detail,
                    color = AppleSecondary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HomeRuntimeCard(
    runtime: HuskRuntimeSnapshot?,
    desktop: LinuxHubDesktopSession.Status?,
    gpu: String,
    onManageBridge: () -> Unit,
) {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        strength = 0.56f,
        rimAlpha = 0.52f,
        elevation = 7.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Runtime 状态", color = AppleInk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "状态来自文件、socket 与进程，不是静态文案",
                        color = AppleSecondary,
                        fontSize = 10.sp,
                    )
                }
                LinuxHubPressable(onClick = onManageBridge, pressedScale = 0.94f) {
                    Text(
                        text = if (runtime?.bridgeRunning == true) "重启硬件桥" else "启动硬件桥",
                        modifier = Modifier
                            .background(AppleSurface.copy(alpha = 0.74f), CircleShape)
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        color = AppleInk,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            HomeRuntimeRow(
                label = "Linux 用户态",
                value = if (runtime?.runtimeDeployed == true) "已部署" else "未就绪",
                detail = runtime?.loaderSha256Prefix?.let { "libld · $it" } ?: "等待 loader 身份",
                ready = runtime?.runtimeDeployed == true,
            )
            HomeDivider()
            HomeRuntimeRow(
                label = "桌面会话",
                value = when {
                    desktop?.running == true || desktop?.captureReady == true -> "运行中"
                    desktop?.lastError != null -> "需要检查"
                    else -> "待启动"
                },
                detail = desktop?.let { "${it.width} × ${it.height} · ${it.x11State}" } ?: "GNOME 46 · Wayland（WD）",
                ready = desktop?.running == true || desktop?.captureReady == true,
            )
            HomeDivider()
            HomeRuntimeRow(
                label = "媒体服务",
                value = if (runtime?.mediaRunning == true) "已连接" else "未启动",
                detail = "PipeWire + WirePlumber",
                ready = runtime?.mediaRunning == true,
            )
            HomeDivider()
            HomeRuntimeRow(
                label = "图形路线",
                value = gpu,
                detail = "Mali 走 Zink → PanVK → kbase（GPU）",
                ready = true,
            )
        }
    }
}

@Composable
private fun HomeRuntimeRow(
    label: String,
    value: String,
    detail: String,
    ready: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(8.dp)
                .background(if (ready) HomeReady else HomeWarning, CircleShape),
        )
        Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
            Text(label, color = AppleInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(
                detail,
                color = AppleSecondary,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            color = if (ready) AppleInk else HomeWarning,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeSectionHeading(title: String, detail: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 1.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(title, color = AppleInk, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Text(detail, color = AppleSecondary, fontSize = 10.sp)
    }
}

@Composable
private fun HomeEndpointGrid(endpoints: List<HuskEndpointStatus>) {
    if (endpoints.isEmpty()) {
        LiquidGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            strength = 0.50f,
            rimAlpha = 0.48f,
            elevation = 5.dp,
        ) {
            Text(
                "正在读取硬件接口状态",
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                color = AppleSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )
        }
        return
    }

    endpoints.chunked(2).forEachIndexed { index, rowItems ->
        if (index > 0) Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            rowItems.forEach { endpoint ->
                HomeEndpointCard(endpoint, Modifier.weight(1f))
            }
            if (rowItems.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun HomeEndpointCard(endpoint: HuskEndpointStatus, modifier: Modifier = Modifier) {
    val color = endpointColor(endpoint.state)
    LinuxHubPressable(modifier = modifier.height(108.dp)) {
        LiquidGlassSurface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(22.dp),
            strength = 0.52f,
            rimAlpha = 0.48f,
            elevation = 5.dp,
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .background(color.copy(alpha = 0.12f), RoundedCornerShape(9.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            endpointSymbol(endpoint.id),
                            color = color,
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        endpoint.title,
                        modifier = Modifier.weight(1f),
                        color = AppleInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Box(Modifier.size(6.dp).background(color, CircleShape))
                }
                Spacer(Modifier.weight(1f))
                Text(
                    endpointStateLabel(endpoint.state),
                    color = color,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    endpoint.detail,
                    color = AppleSecondary,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
            label = "内存",
            value = live.availableMemory.asFileSize(context, "读取中"),
            detail = "共 ${live.totalMemory.asFileSize(context, "读取中")}",
            fraction = memoryFraction,
            modifier = Modifier.weight(1f),
        )
        HomeMetricCard(
            label = "存储",
            value = live.availableStorage.asFileSize(context, "读取中"),
            detail = "共 ${live.totalStorage.asFileSize(context, "读取中")}",
            fraction = storageFraction,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun HomeMetricCard(
    label: String,
    value: String,
    detail: String,
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    LiquidGlassSurface(
        modifier = modifier.height(110.dp),
        shape = RoundedCornerShape(22.dp),
        strength = 0.52f,
        rimAlpha = 0.48f,
        elevation = 5.dp,
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = AppleSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(
                    "${(fraction.coerceIn(0f, 1f) * 100).toInt()}%",
                    color = AppleSecondary,
                    fontSize = 9.sp,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                value,
                color = AppleInk,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(HomeHairline, CircleShape),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .height(3.dp)
                        .background(AppleInk, CircleShape),
                )
            }
            Spacer(Modifier.height(5.dp))
            Text(
                detail,
                color = AppleSecondary,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
            label = "USB",
            value = "端口转发",
            detail = "电脑浏览器 · HTTPS",
            ready = true,
            modifier = Modifier.weight(1f),
            onClick = onOpenUsb,
        )
        HomeConnectionCard(
            label = "局域网",
            value = live.network.transport,
            detail = if (live.network.connected) "同一 Wi‑Fi · HTTPS" else "请先连接 Wi‑Fi",
            ready = live.network.connected,
            modifier = Modifier.weight(1f),
            onClick = onOpenLan,
        )
    }
}

@Composable
private fun HomeConnectionCard(
    label: String,
    value: String,
    detail: String,
    ready: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    LinuxHubPressable(onClick = onClick, modifier = modifier.height(104.dp)) {
        LiquidGlassSurface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(22.dp),
            strength = 0.52f,
            rimAlpha = 0.48f,
            elevation = 5.dp,
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 13.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, color = AppleSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(6.dp).background(if (ready) HomeReady else HomeWarning, CircleShape))
                }
                Spacer(Modifier.weight(1f))
                Text(value, color = AppleInk, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    detail,
                    color = AppleSecondary,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HomeSystemInfoCard(
    deviceName: String,
    version: String,
    gpu: String,
    abi: String,
    username: String,
    runtime: HuskRuntimeSnapshot?,
) {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        strength = 0.52f,
        rimAlpha = 0.50f,
        elevation = 6.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 9.dp)) {
            HomeInfoRow("设备", deviceName.ifBlank { "Android" })
            HomeInfoRow("系统", "Ubuntu $version LTS")
            HomeInfoRow("图形", gpu)
            HomeInfoRow("Android", "Android ${Build.VERSION.RELEASE} · $abi")
            HomeInfoRow("用户", username)
            HomeInfoRow("Loader", runtime?.loaderSha256Prefix ?: "未验证", last = true)
        }
    }
}

@Composable
private fun HomeInfoRow(label: String, value: String, last: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.width(78.dp), color = AppleSecondary, fontSize = 10.sp)
        Text(
            value,
            modifier = Modifier.weight(1f),
            color = AppleInk,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
        )
    }
    if (!last) HomeDivider()
}

@Composable
private fun HomeDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(HomeHairline.copy(alpha = 0.56f)))
}

private fun endpointColor(state: HuskEndpointState): Color = when (state) {
    HuskEndpointState.ACTIVE -> HomeReady
    HuskEndpointState.READY -> Color(0xFF2563A8)
    HuskEndpointState.LIMITED -> HomeWarning
    HuskEndpointState.OFFLINE -> HomeMuted
    HuskEndpointState.NOT_ENABLED -> AppleSecondary
}

private fun endpointStateLabel(state: HuskEndpointState): String = when (state) {
    HuskEndpointState.ACTIVE -> "正在工作"
    HuskEndpointState.READY -> "接口就绪"
    HuskEndpointState.LIMITED -> "受限 / 未启用"
    HuskEndpointState.OFFLINE -> "未连接"
    HuskEndpointState.NOT_ENABLED -> "测试桥未加载"
}

private fun endpointSymbol(id: String): String = when (id) {
    "camera" -> "CAM"
    "audio-in" -> "MIC"
    "audio-out" -> "AUD"
    "sensors" -> "IIO"
    "location" -> "GPS"
    "encoder" -> "ENC"
    "video" -> "VID"
    else -> "HW"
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
    val desktop = runCatching { LinuxHubDesktopSession.status(context) }.getOrNull()
    return HomeLiveState(
        availableMemory = memoryInfo.availMem,
        totalMemory = memoryInfo.totalMem,
        availableStorage = storageStat?.availableBytes ?: 0L,
        totalStorage = storageStat?.totalBytes ?: 0L,
        desktop = desktop,
        network = network,
        husk = runCatching { HuskRuntimeStatus.read(context, desktop) }.getOrNull(),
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
