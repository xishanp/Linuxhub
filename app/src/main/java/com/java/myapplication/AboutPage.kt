package com.java.myapplication

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.lotus.liquidglass.LiquidGlassSurface
import com.doro.terminal.shell.R
import com.doro.terminal.shell.linux.HuskEndpointState
import com.doro.terminal.shell.linux.HuskRuntimeStatus

private const val LinuxHubRepoUrl = "https://github.com/xishanp/Linuxhub"
private const val AuthorUrl = "https://github.com/xishanp"
private const val FeedbackEmail = "g15013815279@outlook.com"

private val AboutReady = Color(0xFF258A4A)
private val AboutWarning = Color(0xFFB25000)

@Composable
internal fun LinuxHubAboutPage(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val packageInfo = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0)
    }
    val versionName = packageInfo.versionName.orEmpty().ifBlank { "Myth-Prometheus" }
    val runtime = remember(context) {
        runCatching { HuskRuntimeStatus.read(context) }.getOrNull()
    }
    val activeEndpoints = runtime?.endpoints.orEmpty().count {
        it.state == HuskEndpointState.ACTIVE
    }

    Box(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().widthIn(max = 760.dp),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 44.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                AboutHeader(title = "关于 Husk", onBack = onBack)
            }
            item {
                AboutHero(
                    versionName = versionName,
                    runtimeDeployed = runtime?.runtimeDeployed == true,
                )
            }
            item {
                AboutNarrative()
            }
            item {
                AboutSectionTitle("架构")
            }
            item {
                AboutArchitectureCard(
                    index = "01",
                    title = "直接运行 Linux 用户态",
                    body = "Husk 在 Android 内核上启动 Ubuntu 的 glibc 用户态。它不是 PRoot，不靠 ptrace 重写系统调用，也不是第二台虚拟机。",
                    chips = listOf("Android 内核", "glibc", "Rootfs"),
                )
            }
            item {
                AboutArchitectureCard(
                    index = "02",
                    title = "GPU 走一条明确的软件栈",
                    body = "桌面呈现走 WD：guest 里的 mutter 把每帧渲染进宿主提供的 dmabuf，宿主用 SurfaceControl 直接交给 SurfaceFlinger，没有读回、没有位图拷贝。失败时显式报错，不把软件渲染伪装成硬件。",
                    chips = listOf("Wayland", "WD", "dmabuf"),
                )
            }
            item {
                AboutArchitectureCard(
                    index = "03",
                    title = "硬件能力用同 UID 桥接入",
                    body = "Camera2、AAudio、IIO 传感器和 GNSS 由 Android 宿主进程按现有权限接入，再以 /run/husk 端点交给 Linux。桥不提升权限。",
                    chips = listOf("Camera2", "AAudio", "IIO", "gpsd"),
                )
            }
            item {
                AboutSectionTitle("当前运行身份")
            }
            item {
                AboutStatusCard(
                    runtimeDeployed = runtime?.runtimeDeployed == true,
                    loaderSha = runtime?.loaderSha256Prefix,
                    bridgeRunning = runtime?.bridgeRunning == true,
                    mediaRunning = runtime?.mediaRunning == true,
                    activeEndpoints = activeEndpoints,
                    endpointTotal = runtime?.endpoints.orEmpty().size,
                )
            }
            item {
                AboutSectionTitle("能力边界")
            }
            item {
                AboutBoundaryCard(
                    items = listOf(
                        "Husk 不是恶意代码安全沙箱；共享内核意味着必须信任 Linux 用户态。",
                        "Mali/PanVK 已有真机验证；其他厂商与 Adreno 路线不能由单机结果代替。",
                        "硬件接口以真实 socket、IIO 视图和进程状态为准，未运行就显示未连接。",
                        "ScreenCast、远程桌面二次呈现与硬解视频管线归后续版本；桌面呈现本体已经切到 WD。",
                        "NFC、指纹和完整 USB Host 尚未映射；连续 GNSS 仍未验证。",
                    ),
                )
            }
            item {
                AboutSectionTitle("项目")
            }
            item {
                AboutLinksCard(
                    versionName = versionName,
                    onOpenRepo = { openUri(context, LinuxHubRepoUrl) },
                    onOpenAuthor = { openUri(context, AuthorUrl) },
                    onFeedback = { sendFeedback(context) },
                )
            }
            item {
                Text(
                    text = "开源依赖\nKyant0 / AndroidLiquidGlass · Apache 2.0\n" +
                        "chrisbanes / haze · Jetpack Compose",
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    color = AppleSecondary.copy(alpha = 0.68f),
                    fontSize = 10.sp,
                    lineHeight = 16.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun AboutHero(versionName: String, runtimeDeployed: Boolean) {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(30.dp),
        strength = 0.60f,
        rimAlpha = 0.58f,
        elevation = 9.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painter = painterResource(R.drawable.home_linuxhub_mark),
                contentDescription = "Husk",
                modifier = Modifier.size(104.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Husk",
                color = AppleInk,
                fontSize = 31.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.8).sp,
            )
            Text(
                text = "Android 上的原生 Linux 工作区",
                color = AppleSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AboutPill(versionName, AppleInk)
                AboutPill(
                    if (runtimeDeployed) "Runtime 已部署" else "Runtime 未就绪",
                    if (runtimeDeployed) AboutReady else AboutWarning,
                )
                AboutPill("无 ptrace", AppleInk)
            }
        }
    }
}

@Composable
private fun AboutPill(text: String, color: Color) {
    Row(
        modifier = Modifier
            .background(color.copy(alpha = 0.10f), CircleShape)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(5.dp).background(color, CircleShape))
        Text(text, color = color, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun AboutNarrative() {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(25.dp),
        strength = 0.54f,
        rimAlpha = 0.50f,
        elevation = 6.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 19.dp, vertical = 19.dp)) {
            Text(
                text = "把 Linux 放进手机，而不是把手机塞进模拟器。",
                color = AppleInk,
                fontSize = 20.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.35).sp,
            )
            Spacer(Modifier.height(9.dp))
            Text(
                text = "你的应用、文件与桌面仍然运行在这台 Android 设备上。Husk 负责 Linux 用户态、图形路线和硬件端点，Android 继续掌握屏幕、相机、音频与系统权限。",
                color = AppleSecondary,
                fontSize = 12.sp,
                lineHeight = 19.sp,
            )
        }
    }
}

@Composable
private fun AboutSectionTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier.fillMaxWidth().padding(start = 2.dp, top = 3.dp),
        color = AppleInk,
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun AboutArchitectureCard(
    index: String,
    title: String,
    body: String,
    chips: List<String>,
) {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        strength = 0.52f,
        rimAlpha = 0.48f,
        elevation = 5.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 17.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    index,
                    color = AppleSecondary.copy(alpha = 0.64f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(10.dp))
                Text(title, color = AppleInk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            Text(body, color = AppleSecondary, fontSize = 11.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                chips.take(4).forEach { chip ->
                    Text(
                        text = chip,
                        modifier = Modifier
                            .background(AppleSurface.copy(alpha = 0.72f), CircleShape)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        color = AppleInk,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun AboutStatusCard(
    runtimeDeployed: Boolean,
    loaderSha: String?,
    bridgeRunning: Boolean,
    mediaRunning: Boolean,
    activeEndpoints: Int,
    endpointTotal: Int,
) {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        strength = 0.54f,
        rimAlpha = 0.50f,
        elevation = 6.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 7.dp)) {
            AboutStatusRow("Linux 用户态", if (runtimeDeployed) "已部署" else "未就绪", runtimeDeployed)
            AboutDivider()
            AboutStatusRow("libld.so", loaderSha ?: "未读取", loaderSha != null, monospace = true)
            AboutDivider()
            AboutStatusRow("硬件桥进程", if (bridgeRunning) "运行中" else "未运行", bridgeRunning)
            AboutDivider()
            AboutStatusRow("媒体服务", if (mediaRunning) "PipeWire 已连接" else "未启动", mediaRunning)
            AboutDivider()
            AboutStatusRow(
                "活动硬件端点",
                if (endpointTotal > 0) "$activeEndpoints / $endpointTotal" else "未读取",
                activeEndpoints > 0,
            )
        }
    }
}

@Composable
private fun AboutStatusRow(
    label: String,
    value: String,
    healthy: Boolean,
    monospace: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(54.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(7.dp)
                .background(if (healthy) AboutReady else AboutWarning, CircleShape),
        )
        Text(
            label,
            modifier = Modifier.padding(start = 10.dp).weight(1f),
            color = AppleSecondary,
            fontSize = 11.sp,
        )
        Text(
            value,
            color = if (healthy) AppleInk else AboutWarning,
            fontSize = 11.sp,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AboutBoundaryCard(items: List<String>) {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        strength = 0.50f,
        rimAlpha = 0.46f,
        elevation = 5.dp,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
            items.forEachIndexed { index, item ->
                Row(Modifier.padding(vertical = 6.dp)) {
                    Box(
                        Modifier
                            .padding(top = 6.dp)
                            .size(5.dp)
                            .background(AboutWarning, CircleShape),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(item, color = AppleSecondary, fontSize = 11.sp, lineHeight = 17.sp)
                }
                if (index != items.lastIndex) AboutDivider()
            }
        }
    }
}

@Composable
private fun AboutLinksCard(
    versionName: String,
    onOpenRepo: () -> Unit,
    onOpenAuthor: () -> Unit,
    onFeedback: () -> Unit,
) {
    AboutGroup {
        AboutRow("版本", versionName)
        AboutDivider()
        AboutRow("项目 GitHub", "xishanp/Linuxhub", onClick = onOpenRepo)
        AboutDivider()
        AboutRow("作者", "xishanp", onClick = onOpenAuthor)
        AboutDivider()
        AboutRow("反馈", FeedbackEmail, onClick = onFeedback)
    }
}

@Composable
private fun AboutHeader(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(66.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LinuxHubBackButton(onClick = onBack)
        Spacer(Modifier.width(12.dp))
        Text(
            text = title,
            color = AppleInk,
            fontSize = 27.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
        )
    }
}

@Composable
private fun AboutGroup(content: @Composable ColumnScope.() -> Unit) {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        strength = 0.54f,
        rimAlpha = 0.50f,
        elevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
            content = content,
        )
    }
}

@Composable
private fun AboutRow(
    label: String,
    value: String,
    onClick: (() -> Unit)? = null,
) {
    LinuxHubPressable(onClick = onClick, pressedScale = 0.985f) {
        Row(
            modifier = Modifier.fillMaxWidth().height(55.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, modifier = Modifier.weight(1f), color = AppleSecondary, fontSize = 12.sp)
            Text(
                text = value,
                modifier = Modifier.weight(1.4f),
                color = AppleInk,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
            )
            if (onClick != null) {
                Spacer(Modifier.width(7.dp))
                Text("›", color = AppleSecondary.copy(alpha = 0.72f), fontSize = 19.sp)
            }
        }
    }
}

@Composable
private fun AboutDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(AppleHairline.copy(alpha = 0.58f)))
}

private fun openUri(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

private fun sendFeedback(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:$FeedbackEmail")
                putExtra(Intent.EXTRA_SUBJECT, "LinuxHub 反馈")
            },
        )
    }
}
