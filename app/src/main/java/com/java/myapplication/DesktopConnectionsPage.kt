package com.java.myapplication

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.doro.terminal.shell.R
import com.doro.terminal.shell.L10n
import com.doro.terminal.shell.tr
import com.doro.terminal.shell.desktop.LinuxHubDesktopSession
import com.doro.terminal.shell.desktop.RemoteDesktopServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class RemoteDesktopMode {
    USB,
    LAN,
}

private enum class UsbHostPlatform {
    MACOS,
    WINDOWS,
}

private val ConnectionReady: Color get() = AppPalette.statusGood
private val ConnectionWarning: Color get() = AppPalette.statusWarning
private val ConnectionDanger: Color get() = AppPalette.statusDanger

private data class RemoteResources(
    val availableMemory: Long = 0L,
    val totalMemory: Long = 0L,
    val availableStorage: Long = 0L,
    val totalStorage: Long = 0L,
    val network: String = tr(R.string.conn_reading),
    val networkAvailable: Boolean = false,
    val desktop: LinuxHubDesktopSession.Status? = null,
)

@Composable
internal fun RemoteDesktopPage(mode: RemoteDesktopMode, onBack: () -> Unit) {
    val context = LocalContext.current
    val server = remember { RemoteDesktopServer.get(context) }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(server.status()) }
    var resources by remember { mutableStateOf(RemoteResources()) }
    var logs by remember { mutableStateOf(server.logTail()) }
    var starting by remember { mutableStateOf(true) }
    var desktopError by remember { mutableStateOf<String?>(null) }
    var adbEnabled by remember { mutableStateOf(readAdbEnabled(context)) }
    var usbHost by remember { mutableStateOf(UsbHostPlatform.MACOS) }

    suspend fun refreshSnapshot() {
        val snapshot = withContext(Dispatchers.IO) {
            Triple(server.status(), server.logTail(), readRemoteResources(context))
        }
        status = snapshot.first
        logs = snapshot.second
        resources = snapshot.third
        adbEnabled = readAdbEnabled(context)
    }

    LaunchedEffect(server) {
        starting = true
        val failure = withContext(Dispatchers.IO) {
            runCatching {
                if (!LinuxHubDesktopSession.status(context).running) {
                    // Keep the desktop at the device's native panel size. A
                    // lower remote-stream profile must scale this session, not
                    // restart GNOME at a smaller root and later resize it under
                    // a live Mutter session (which leaves the desktop clipped).
                    LinuxHubDesktopSession.start(context)
                }
                server.start()
                /* 从桌面页切回来：本地刚把 guest 的输出环拿走过，编码器需要重新接管。 */
                server.reattachVideoIfDetached()
            }.exceptionOrNull()
        }
        desktopError = failure?.message
        starting = false
        refreshSnapshot()
        while (true) {
            delay(1_000)
            refreshSnapshot()
        }
    }
    DisposableEffect(server) {
        /* 离开这个设置页不等于用户要关掉远程服务：浏览器还在 /stream 上。
         * 以前在这里 server.stop()，用户一切页浏览器就断线，回来又看到“等待首帧”。
         * 服务只由页面上的显式开始/停止按钮或 App 进程结束来关闭。 */
        onDispose { }
    }

    val code = status.pairingCode.orEmpty()
    val lang = L10n.resolveLanguage(context).substringBefore('-').let { if (it == "zh") "zh" else it }
    val lanHost = status.lanAddress ?: tr(R.string.conn_phone_ip)
    val httpsPort = status.httpsPort?.toString() ?: "…"
    val lanUrl = if (status.running && status.lanAddress != null && status.httpsPort != null) {
        "https://$lanHost:$httpsPort/?code=$code&lang=$lang"
    } else {
        tr(R.string.conn_lan_address_pending)
    }
    val usbOneClick = if (status.running && status.httpsPort != null && code.isNotBlank()) {
        val target = "https://127.0.0.1:18080/?code=$code&lang=$lang"
        when (usbHost) {
            UsbHostPlatform.MACOS ->
                "adb -d forward tcp:18080 tcp:$httpsPort && open \"$target\""
            UsbHostPlatform.WINDOWS ->
                "adb -d forward tcp:18080 tcp:$httpsPort; if (\$LASTEXITCODE -eq 0) { Start-Process \"$target\" }"
        }
    } else {
        tr(R.string.conn_usb_command_pending)
    }

    // 这里原来还铺了一层 AppleCanvas 纯色底——玻璃卡片背后是死白，看着就是白板，
    // 和主页/关于不是一套。去掉底色，卡片直接铺 LiquidGlassSurface。
    Box(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(Modifier.fillMaxSize().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
                val listState = rememberLinuxHubLazyListState()
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().widthIn(max = 760.dp)
                        .padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(
                        top = linuxHubPageContentTopPadding(),
                        bottom = 132.dp,
                    ),
                ) {
                    item { LinuxHubContentTopProbe() }
                    item {
                        RemoteStatusCard(
                            mode = mode,
                            status = status,
                            starting = starting,
                            desktopError = desktopError,
                            adbEnabled = adbEnabled,
                            onOpenDeveloperSettings = {
                                openDeveloperSettings(context)
                                adbEnabled = readAdbEnabled(context)
                            },
                        )
                    }
                    item { RemoteResourcePanel(resources) }
                    item {
                        SectionTitle(
                            if (mode == RemoteDesktopMode.USB) {
                                tr(R.string.conn_usb_title)
                            } else {
                                tr(R.string.conn_info_title)
                            },
                            if (mode == RemoteDesktopMode.USB) {
                                tr(R.string.conn_usb_subtitle)
                            } else {
                                tr(R.string.conn_lan_subtitle)
                            },
                        )
                    }
                    if (mode == RemoteDesktopMode.USB) {
                        item {
                            UsbPlatformSelector(
                                selected = usbHost,
                                onSelect = { usbHost = it },
                            )
                        }
                        item {
                            ConnectionValueCard(
                                title = when (usbHost) {
                                    UsbHostPlatform.MACOS -> tr(R.string.conn_usb_macos_title)
                                    UsbHostPlatform.WINDOWS -> tr(R.string.conn_usb_windows_title)
                                },
                                value = usbOneClick,
                                monospace = true,
                                onCopy = { copy(context, usbOneClick) },
                            )
                        }
                        item {
                            Text(
                                when (usbHost) {
                                    UsbHostPlatform.MACOS ->
                                        tr(R.string.conn_usb_macos_hint)
                                    UsbHostPlatform.WINDOWS ->
                                        tr(R.string.conn_usb_windows_hint)
                                },
                                color = AppleSecondary,
                                fontSize = 12.sp,
                                lineHeight = 19.sp,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    } else {
                        item {
                            ConnectionValueCard(
                                title = tr(R.string.conn_lan_address_title),
                                value = lanUrl,
                                onCopy = { copy(context, lanUrl) },
                            )
                        }
                        item {
                            Text(
                                tr(R.string.conn_lan_address_hint),
                                color = AppleSecondary,
                                fontSize = 12.sp,
                                lineHeight = 19.sp,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    }
                    item {
                        RemoteAudioRouteCard(
                            onComputer = status.audioOnComputer,
                            onSelect = { onComputer ->
                                server.setAudioOnComputer(onComputer)
                                scope.launch { refreshSnapshot() }
                            },
                        )
                    }
                    item {
                        RemoteActions(
                            running = status.running,
                            onToggle = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        if (status.running) server.stop() else server.start()
                                    }
                                    refreshSnapshot()
                                }
                            },
                            onRefresh = {
                                scope.launch { refreshSnapshot() }
                            },
                        )
                    }
                    item { RemoteStepsCard(mode) }
                    item { RemoteLogCard(logs = logs) }
                }
        }
    }
}

@Composable
private fun RemoteAudioRouteCard(
    onComputer: Boolean,
    onSelect: (Boolean) -> Unit,
) {
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(22.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                tr(R.string.conn_audio_title),
                color = AppleInk,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (onComputer) {
                    tr(R.string.conn_audio_computer_detail)
                } else {
                    tr(R.string.conn_audio_phone_detail)
                },
                color = AppleSecondary,
                fontSize = 11.sp,
                lineHeight = 17.sp,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                AudioRouteButton(
                    label = tr(R.string.conn_audio_phone_speaker),
                    selected = !onComputer,
                    onClick = { onSelect(false) },
                    modifier = Modifier.weight(1f),
                )
                AudioRouteButton(
                    label = tr(R.string.conn_audio_computer_speaker),
                    selected = onComputer,
                    onClick = { onSelect(true) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun AudioRouteButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LinuxHubPressable(
        onClick = onClick,
        modifier = modifier.height(42.dp),
        pressedScale = 0.97f,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(
                if (selected) AppleSelectionFill else AppleSurface.copy(alpha = 0.72f),
                continuousRoundedShape(14.dp),
            ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                color = if (selected) AppleSelectionText else AppleInk,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun SectionTitle(title: String, detail: String) {
    Column(Modifier.padding(horizontal = 4.dp)) {
        Text(title, color = AppleInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(3.dp))
        Text(detail, color = AppleSecondary, fontSize = 12.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun UsbPlatformSelector(
    selected: UsbHostPlatform,
    onSelect: (UsbHostPlatform) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            tr(R.string.conn_computer_os),
            color = AppleSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
        Spacer(Modifier.height(7.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            UsbPlatformOption(
                label = "macOS",
                selected = selected == UsbHostPlatform.MACOS,
                onClick = { onSelect(UsbHostPlatform.MACOS) },
                modifier = Modifier.weight(1f),
            )
            UsbPlatformOption(
                label = "Windows",
                selected = selected == UsbHostPlatform.WINDOWS,
                onClick = { onSelect(UsbHostPlatform.WINDOWS) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun UsbPlatformOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LinuxHubPressable(
        onClick = onClick,
        modifier = modifier.height(42.dp),
        pressedScale = 0.97f,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(
                if (selected) AppleSelectionFill else AppleSurface.copy(alpha = 0.72f),
                continuousRoundedShape(14.dp),
            ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                color = if (selected) AppleSelectionText else AppleInk,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun RemoteStatusCard(
    mode: RemoteDesktopMode,
    status: RemoteDesktopServer.Status,
    starting: Boolean,
    desktopError: String?,
    adbEnabled: Boolean,
    onOpenDeveloperSettings: () -> Unit,
) {
    val stateColor = when {
        desktopError != null -> ConnectionDanger
        status.running -> ConnectionReady
        else -> ConnectionWarning
    }
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(26.dp),



    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(9.dp).height(9.dp).background(stateColor, CircleShape))
                Spacer(Modifier.width(9.dp))
                Text(
                    when {
                        desktopError != null -> tr(R.string.conn_status_start_failed)
                        starting -> tr(R.string.conn_status_starting_desktop)
                        status.running -> tr(R.string.conn_status_running)
                        else -> tr(R.string.conn_status_stopped)
                    },
                    color = AppleInk,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    when {
                        status.clients == 0 -> tr(R.string.conn_status_waiting_browser)
                        status.frameReady && status.inputReady -> tr(R.string.conn_status_ready)
                        status.frameReady -> tr(R.string.conn_status_waiting_input_bridge)
                        else -> tr(R.string.conn_status_waiting_first_frame)
                    },
                    color = if (status.frameReady) AppleSecondary else ConnectionWarning,
                    fontSize = 11.sp,
                )
            }
            Spacer(Modifier.height(10.dp))
            val failureText = desktopError ?: status.lastError
            if (failureText != null) {
                FailurePanel(
                    report = failureReportFrom(
                        failureText,
                        fallbackHeadline = tr(R.string.conn_failure_headline),
                    ),
                )
            } else {
                Text(
                    text = tr(R.string.conn_status_body),
                    color = AppleSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            }
            if (status.pairingCode != null) {
                Spacer(Modifier.height(15.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f)) {
                        Text(tr(R.string.conn_pairing_code), color = AppleSecondary, fontSize = 11.sp)
                        Text(
                            status.pairingCode.chunked(3).joinToString(" "),
                            color = AppleInk,
                            fontSize = 29.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 3.sp,
                        )
                    }
                    Text(
                        tr(R.string.conn_browser_count, status.clients),
                        color = AppleSecondary,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(bottom = 5.dp),
                    )
                }
            }
            if (mode == RemoteDesktopMode.USB) {
                Spacer(Modifier.height(13.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (adbEnabled) {
                            tr(R.string.conn_usb_debug_on)
                        } else {
                            tr(R.string.conn_usb_debug_off)
                        },
                        color = if (adbEnabled) ConnectionReady else ConnectionWarning,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                    ActionButton(
                        text = tr(R.string.conn_developer_options),
                        onClick = onOpenDeveloperSettings,
                        compact = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteResourcePanel(resources: RemoteResources) {
    val context = LocalContext.current
    val memoryUsed = (resources.totalMemory - resources.availableMemory).coerceAtLeast(0L)
    val storageUsed = (resources.totalStorage - resources.availableStorage).coerceAtLeast(0L)
    val desktop = resources.desktop
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(24.dp),



    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 16.dp)) {
            Text(
                tr(R.string.conn_runtime_status),
                color = AppleInk,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ResourceMetric(
                    label = tr(R.string.conn_memory),
                    value = memoryUsed.asSize(context),
                    detail = tr(R.string.conn_total, resources.totalMemory.asSize(context)),
                    modifier = Modifier.weight(1f),
                )
                ResourceMetric(
                    label = tr(R.string.conn_storage),
                    value = storageUsed.asSize(context),
                    detail = tr(R.string.conn_total, resources.totalStorage.asSize(context)),
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(AppleHairline.copy(alpha = 0.48f)))
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ResourceMetric(
                    label = tr(R.string.conn_network),
                    value = resources.network,
                    detail = if (resources.networkAvailable) {
                        tr(R.string.conn_network_available)
                    } else {
                        tr(R.string.conn_network_check)
                    },
                    modifier = Modifier.weight(1f),
                )
                ResourceMetric(
                    label = tr(R.string.conn_desktop),
                    value = desktop?.let { "${it.width} × ${it.height}" }
                        ?: tr(R.string.conn_not_read),
                    detail = when {
                        desktop == null -> tr(R.string.conn_desktop_state_unknown)
                        desktop.running || desktop.firstFrameReady ->
                            tr(R.string.conn_desktop_state_running)
                        desktop.lastError != null -> tr(R.string.conn_desktop_state_check)
                        else -> tr(R.string.conn_desktop_state_idle)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ResourceMetric(
    label: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(label, color = AppleSecondary, fontSize = 11.sp)
        Spacer(Modifier.height(3.dp))
        Text(
            value,
            color = AppleInk,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            detail,
            color = AppleSecondary,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ConnectionValueCard(
    title: String,
    value: String,
    monospace: Boolean = false,
    onCopy: () -> Unit,
) {
    var copied by remember(value) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(22.dp),



    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title, color = AppleSecondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(7.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    value,
                    color = AppleInk,
                    fontSize = if (monospace) 12.sp else 14.sp,
                    fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                    modifier = Modifier.weight(1f),
                )
                ActionButton(
                    text = if (copied) tr(R.string.conn_copied) else tr(R.string.conn_copy),
                    onClick = {
                        onCopy()
                        copied = true
                    },
                    compact = true,
                )
            }
        }
    }
}

@Composable
private fun RemoteActions(
    running: Boolean,
    onToggle: () -> Unit,
    onRefresh: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ActionButton(
            text = if (running) tr(R.string.conn_stop_service) else tr(R.string.conn_start_service),
            onClick = onToggle,
            modifier = Modifier.weight(1f),
            expand = true,
        )
        ActionButton(
            text = tr(R.string.conn_refresh_status),
            onClick = onRefresh,
            modifier = Modifier.weight(1f),
            expand = true,
        )
    }
}

@Composable
private fun RemoteStepsCard(mode: RemoteDesktopMode) {
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(22.dp),



    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                tr(R.string.conn_steps_title),
                color = AppleInk,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (mode == RemoteDesktopMode.USB) {
                    tr(R.string.conn_steps_usb)
                } else {
                    tr(R.string.conn_steps_lan)
                },
                color = AppleSecondary,
                fontSize = 12.sp,
                lineHeight = 20.sp,
            )
        }
    }
}

@Composable
private fun RemoteLogCard(logs: String) {
    val tail = logs.lineSequence().filter { it.isNotBlank() }.toList().takeLast(8).joinToString("\n")
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(22.dp),



    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                tr(R.string.conn_recent_logs),
                color = AppleInk,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(7.dp))
            Text(
                tail.ifBlank { tr(R.string.conn_no_logs) },
                color = AppleSecondary,
                fontSize = 10.sp,
                lineHeight = 16.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 9,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    expand: Boolean = false,
) {
    LinuxHubPressable(
        onClick = onClick,
        modifier = modifier,
        pressedScale = 0.94f,
    ) {
        GlassPane(
            modifier = if (expand) Modifier.fillMaxWidth() else Modifier,
            shape = CircleShape,



        ) {
            Box(
                Modifier
                    .then(if (expand) Modifier.fillMaxWidth() else Modifier)
                    .padding(
                        horizontal = if (compact) 12.dp else 18.dp,
                        vertical = if (compact) 8.dp else 11.dp,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text,
                    color = AppleInk,
                    fontSize = if (compact) 11.sp else 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private fun readRemoteResources(context: Context): RemoteResources {
    val memoryInfo = ActivityManager.MemoryInfo()
    runCatching {
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memoryInfo)
    }
    val storage = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val network = connectivity?.activeNetwork
    val capabilities = network?.let(connectivity::getNetworkCapabilities)
    val networkName = when {
        capabilities == null -> tr(R.string.conn_network_offline)
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
            tr(R.string.conn_network_ethernet)
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
            tr(R.string.conn_network_mobile)
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        else -> tr(R.string.conn_network_connected)
    }
    return RemoteResources(
        availableMemory = memoryInfo.availMem,
        totalMemory = memoryInfo.totalMem,
        availableStorage = storage?.availableBytes ?: 0L,
        totalStorage = storage?.totalBytes ?: 0L,
        network = networkName,
        networkAvailable = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
        desktop = runCatching { LinuxHubDesktopSession.status(context) }.getOrNull(),
    )
}

private fun Long.asSize(context: Context): String =
    if (this > 0L) Formatter.formatFileSize(context, this) else "—"

private fun copy(context: Context, value: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("LinuxHub", value))
}

private fun readAdbEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED) == 1
}.getOrDefault(false)

private fun openDeveloperSettings(context: Context) {
    runCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
    }.onFailure {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(
                    android.net.Uri.parse("package:${context.packageName}"),
                ),
            )
        }
    }
}

