package com.java.myapplication

import android.os.Handler
import android.os.Looper
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import ai.lotus.liquidglass.LiquidGlassSurface
import ai.lotus.liquidglass.rememberLiquidPress
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.doro.terminal.shell.desktop.LinuxHubDesktopSession
import com.doro.terminal.shell.linux.DeviceGpuProbe
import com.doro.terminal.shell.apps.AndroidAppsToDesktop
import com.doro.terminal.shell.apps.GuestGuiApps
import com.doro.terminal.shell.apps.GuestAppShortcuts
import com.doro.terminal.shell.linux.ContainerPaths
import java.io.File
import com.doro.terminal.shell.apps.AndroidAppBridge
import com.doro.terminal.shell.apps.ShizukuBridge
import com.doro.terminal.shell.desktop.GuestCursor
import com.doro.terminal.shell.linux.GpuRenderMode
import com.doro.terminal.shell.linux.EnvironmentSelfCheck
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.x11.LorieX11Runtime
import com.doro.terminal.shell.x11.X11RuntimeManager
import com.doro.terminal.shell.x11.X11State
import com.termux.x11.LorieView
import com.termux.x11.input.EmbeddedInputController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal val XAccent = AppleInk
internal val XBackground = AppleCanvas
internal val XText = AppleInk

@Composable
fun TerminalSettingsPage() {
    val context = LocalContext.current
    val prefs = remember { android.preference.PreferenceManager.getDefaultSharedPreferences(context) }
    val displayMode = rememberStringPreference(prefs, "displayResolutionMode", "native")
    val touchMode = rememberStringPreference(prefs, "touchMode", "1")
    val availability = settingsAvailability(displayMode, touchMode)
    var labsOpen by remember { mutableStateOf(false) }
    if (labsOpen) {
        LabsPage(onBack = { labsOpen = false })
        return
    }

    // 图形路线由设备能力探测决定，不由用户选择。换机型、换 ROM 后自动跟着变，
    // 不存在「选错了就黑屏」这种状态。高通和天玑共用这一个字段。
    var detectedGpu by remember { mutableStateOf<GpuRenderMode?>(null) }
    LaunchedEffect(Unit) {
        detectedGpu = withContext(Dispatchers.IO) {
            runCatching {
                DeviceGpuProbe.detect(
                    File(context.filesDir, "linux/distributions/ubuntu-24.04/rootfs")
                )
            }.getOrDefault(GpuRenderMode.SOFTWARE)
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(
        Modifier.fillMaxSize().widthIn(max = 720.dp).statusBarsPadding().padding(top = 8.dp)
    ) {
        LinuxHubPageHeader("LinuxHub 设置")
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
        ) {
            SettingSection("实验室")
            ActionSetting("实验室功能", "Shizuku · 自由窗口 · 安卓应用") { labsOpen = true }

            SettingSection("图形路线")
            val gpu = detectedGpu
            if (gpu == null) {
                NoteSetting("检测中", "读取设备 GPU 与驱动栈…")
            } else {
                NoteSetting("GPU", gpuTitle(gpu))
                NoteSetting("驱动链", gpuDriverStack(gpu))
                NoteSetting("上屏", gpuPresentPath(gpu))
            }
            SwitchSetting("应用 GPU 加速（默认开启；关闭后强制软件渲染）", "gpuAcceleration", true, prefs)

            SettingSection("显示输出（WD 直连）")
            // 这里以前写的是 "X11 显示输出"：X11 已经从启动链里整个移除了，
            // 设置页继续挂旧名字会让人以为还能切回去。
            NoteSetting("显示后端", "WD · Wayland 直连")
            NoteSetting("合成器", "GNOME Shell 46 · mutter 46.2 · Wayland")
            ChoiceSetting("分辨率模式", "displayResolutionMode", listOf("原生" to "native", "缩放" to "scaled", "精确" to "exact", "自定义" to "custom"), prefs)
            if (availability.showDisplayScale) {
                SliderSetting("显示缩放", "displayScale", 30f, 300f, 100f, prefs)
            }
            if (availability.showExactResolution) {
                ChoiceSetting("精确分辨率", "displayResolutionExact", listOf("1280×720" to "1280x720", "1280×800" to "1280x800", "1280×1024" to "1280x1024", "1600×900" to "1600x900", "1920×1080" to "1920x1080", "1920×1200" to "1920x1200"), prefs)
            }
            if (availability.showCustomResolution) {
                TextSetting("自定义分辨率", "displayResolutionCustom", "1280x800", prefs)
            }
            // WD 不暴露「过滤模式」：像素由 SurfaceFlinger 合成，宿主侧没有滤波开关
            // （对应 anland/X11 的 displayFilteringMode，在 WD 下无消费者）。
            if (availability.showDisplaySizingControls) {
                SwitchSetting("自动调整分辨率", "adjustResolution", false, prefs)
                SwitchSetting("拉伸显示", "displayStretch", false, prefs)
            }
            /* 帧率：桌面和远程共用这一个设置。60 是默认；90/120 需要屏幕本身支持，
             * 同时也要求编码器和 Wi-Fi 跟得上，所以放在显示输出里，改完重启桌面生效。 */
            ChoiceSetting("桌面帧率", "desktopFps", listOf("60 帧" to "60", "90 帧" to "90", "120 帧" to "120", "不限" to "0"), prefs)
            SwitchSetting("全屏", "fullscreen", true, prefs)
            ChoiceSetting("强制方向", "forceOrientation", listOf("自动" to "auto", "横屏" to "landscape", "竖屏" to "portrait"), prefs)
            SwitchSetting("延伸到挖孔区域", "hideCutout", true, prefs)
            SwitchSetting("保持屏幕常亮", "keepScreenOn", true, prefs)

            SettingSection("指针输入")
            ChoiceSetting("触摸模式", "touchMode", listOf("触摸板" to "1", "模拟触摸" to "2", "直接触摸" to "3"), prefs)
            if (availability.showScaleTouchpad) {
                SwitchSetting("缩放触摸板", "scaleTouchpad", true, prefs)
            }
            // 只留 WD 真读的项：手写笔/轻触移动/忽略手柄/指针捕获/捕获变换在 WD 路径没有消费者，
            // 已从页面摘掉（选了不生效的开关比没有更糟），差异记录见 husk-wd 账本。
            SliderSetting("指针速度", "capturedPointerSpeedFactor", 1f, 300f, 100f, prefs)

            // 键盘：「优先扫描码 / 硬件键盘兼容 / DeX Meta / Esc 拦截 / 强制字符输入」五项是
            // Termux:X11 的遗留开关，WD 键盘通道（evdev 直投）不读这些偏好，已摘掉。
            // 其他行为：「同步剪贴板 / 上滑动作 / 下滑动作 / 返回键动作」同理——剪贴板桥常开，
            // 上滑手势由固定语义接管，故不再给开关。
            Spacer(Modifier.height(112.dp))
        }
    }
    }
}

@Composable
private fun ActionSetting(title: String, value: String, onClick: () -> Unit) {
    LinuxHubPressable(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(title, color = XText, fontSize = 15.sp)
            Text(value, color = XAccent, fontSize = 15.sp)
        }
    }
}

private fun shizukuText(state: ShizukuBridge.State): String = when (state) {
    ShizukuBridge.State.READY -> "已连接 · 已授权"
    ShizukuBridge.State.NO_PERMISSION -> "已连接 · 未授权"
    ShizukuBridge.State.NOT_RUNNING -> "已安装 · 服务未启动"
    ShizukuBridge.State.NOT_INSTALLED -> "未安装"
}

/**
 * 实验室：一个入口，一个功能。
 *
 * 这里只放还没上主线、但已经能用清楚的东西。现在只有一项「原生 APK 应用」——
 * 前置条件（Shizuku、自由窗口）全部收在这一项里面，不单独占位。
 */
@Composable
private fun LabsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var appsOpen by remember { mutableStateOf(false) }
    var supportOpen by remember { mutableStateOf(false) }
    var checkOpen by remember { mutableStateOf(false) }
    if (checkOpen) {
        LabsSelfCheckPage(onBack = { checkOpen = false })
        return
    }
    if (appsOpen) {
        LabsNativeApkPage(onBack = { appsOpen = false })
        return
    }
    if (supportOpen) {
        LabsDebAppsPage(onBack = { supportOpen = false })
        return
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp).statusBarsPadding().padding(top = 8.dp)
        ) {
            Box(Modifier.fillMaxWidth().padding(start = 20.dp)) { LinuxHubBackButton(onBack) }
            LinuxHubPageHeader("实验室")
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
            ) {
                SettingSection("功能")
                ActionSetting("自检", "查一遍这套环境还能不能用") { checkOpen = true }
                ActionSetting(
                    "原生 APK 应用",
                    if (AndroidAppsToDesktop.isEnabled(context)) "已开启" else "未开启",
                ) { appsOpen = true }
                ActionSetting("deb 应用上桌面", "装好的 Linux 应用 → 安卓桌面图标") { supportOpen = true }
                Spacer(Modifier.height(20.dp))
                Text(
                    "把安卓应用放进「打开应用」抽屉，点开就是原生窗口。默认关闭，不写任何东西。",
                    color = XText, fontSize = 12.sp,
                )
                Spacer(Modifier.height(112.dp))
            }
        }
    }
}

/**
 * 实验室 · 自检。
 *
 * 一键把「这套环境还能不能用」查一遍，结果能复制。只读，不改任何状态。
 * 为什么要它：这一版出过太多次"某个入口静默坏了、但界面上一切正常"，
 * 每次都要人肉回忆上一条命令在哪。
 */
@Composable
private fun LabsSelfCheckPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<EnvironmentSelfCheck.Report?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    fun start() {
        if (busy) return
        busy = true
        note = null
        Thread {
            var result: EnvironmentSelfCheck.Report? = null
            var failure: String? = null
            try {
                result = EnvironmentSelfCheck.run(context) { script, timeoutMs ->
                    runCatching {
                        LinuxContainerManager(context.applicationContext)
                            .executeContainerCommand(script, timeoutMs = timeoutMs)
                    }.getOrNull()?.takeIf { it.output.isNotBlank() }?.output
                }
            } catch (t: Throwable) {
                failure = t.message ?: t.toString()
            }
            // 落一份到外部应用目录：adb 能直接取，排障不用用户截图
            result?.let { done ->
                runCatching {
                    val dir = context.getExternalFilesDir(null) ?: context.filesDir
                    File(dir, "selfcheck-last.txt").writeText(done.raw)
                }
            }
            Handler(Looper.getMainLooper()).post {
                busy = false
                report = result
                note = failure?.let { "自检没跑起来：$it" }
            }
        }.apply { isDaemon = true }.start()
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp).statusBarsPadding().padding(top = 8.dp)
        ) {
            Box(Modifier.fillMaxWidth().padding(start = 20.dp)) { LinuxHubBackButton(onBack) }
            LinuxHubPageHeader("自检")
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
            ) {
                ActionSetting("运行自检", if (busy) "正在跑…" else "点这里") { start() }
                if (report != null) {
                    ActionSetting("复制结果", "贴到聊天/issue") {
                        runCatching {
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            clipboard.setPrimaryClip(
                                android.content.ClipData.newPlainText("linuxhub-selfcheck", report!!.raw)
                            )
                            note = "已复制"
                        }.onFailure { note = "复制失败：${it.message}" }
                    }
                }

                note?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, color = XText, fontSize = 13.sp)
                }

                val current = report
                if (current == null) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "只读检查：加载器/libc 版本、缓存预热、默认浏览器、lstat 软链语义、" +
                            "/sdcard 写、env -i、claude、sudo、Wayland、音频、GPU、相机、DNS、磁盘。",
                        color = XText, fontSize = 12.sp,
                    )
                } else {
                    SettingSection("结果")
                    NoteSetting("汇总", current.summary)
                    current.items.forEach { item ->
                        val color = when (item.state) {
                            EnvironmentSelfCheck.State.OK -> Color(0xFF67D98C)
                            EnvironmentSelfCheck.State.WARN -> Color(0xFFE8C468)
                            EnvironmentSelfCheck.State.FAIL -> Color(0xFFE86A6A)
                            EnvironmentSelfCheck.State.SKIP -> XText
                        }
                        val mark = when (item.state) {
                            EnvironmentSelfCheck.State.OK -> "✓"
                            EnvironmentSelfCheck.State.WARN -> "!"
                            EnvironmentSelfCheck.State.FAIL -> "✗"
                            EnvironmentSelfCheck.State.SKIP -> "–"
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("$mark ${item.name}", color = color, fontSize = 14.sp)
                            Text(item.detail, color = XText, fontSize = 12.sp)
                        }
                    }
                }
                Spacer(Modifier.height(112.dp))
            }
        }
    }
}

/**
 * 实验室 · 原生 APK 应用。
 *
 * 一个功能，三段：窗口能力（Shizuku + 自由窗口）→ 读列表 → 写抽屉。
 * 默认什么都不做；读不到应用列表就明确说读不到，不塞一半。
 */
@Composable
private fun LabsNativeApkPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var shizuku by remember { mutableStateOf(ShizukuBridge.state(context)) }
    var freeform by remember { mutableStateOf(ShizukuBridge.freeformEnabled(context)) }
    var resizable by remember { mutableStateOf(ShizukuBridge.forceResizableEnabled(context)) }
    var enabled by remember { mutableStateOf(AndroidAppsToDesktop.isEnabled(context)) }
    var scanned by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp).statusBarsPadding().padding(top = 8.dp)
        ) {
            Box(Modifier.fillMaxWidth().padding(start = 20.dp)) { LinuxHubBackButton(onBack) }
            LinuxHubPageHeader("原生 APK 应用")
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
            ) {
                SettingSection("自检")
                ActionSetting("运行自检", if (busy) "…" else "点这里") {
                    if (busy) return@ActionSetting
                    busy = true
                    note = "自检中…"
                    Thread {
                        val text = ShizukuBridge.probeFreeform(context) +
                            "\n应用列表：" + runCatching { AndroidAppBridge.list(context).size }
                                .getOrDefault(0) + " 个"
                        Handler(Looper.getMainLooper()).post {
                            busy = false
                            note = text
                        }
                    }.apply { isDaemon = true }.start()
                }

                SettingSection("① 窗口能力")
                NoteSetting("Shizuku", shizukuText(shizuku))
                ActionSetting(
                    "授权 / 刷新",
                    if (shizuku == ShizukuBridge.State.READY) "已授权" else "申请",
                ) {
                    if (shizuku != ShizukuBridge.State.READY) {
                        ShizukuBridge.request()
                        note = "已在 Shizuku 里发起授权，回来再点一次本行刷新"
                    }
                    shizuku = ShizukuBridge.state(context)
                }
                NoteSetting("自由窗口", if (freeform && resizable) "已开启" else "未开启")
                ActionSetting("开启自由窗口", "重启后生效") {
                    val ok = ShizukuBridge.setFreeform(context, true)
                    freeform = ShizukuBridge.freeformEnabled(context)
                    resizable = ShizukuBridge.forceResizableEnabled(context)
                    note = if (ok) "已写入，重启一次生效" else "写入失败：需要 Shizuku 授权"
                }

                SettingSection("② 应用列表")
                NoteSetting(
                    "读取状态",
                    when {
                        scanned != null -> "已读取 $scanned 个"
                        enabled -> "已开启"
                        else -> "未读取"
                    },
                )
                ActionSetting(
                    "读取应用列表权限",
                    if (busy) "读取中…" else "点击授权并扫描",
                ) {
                    if (busy) return@ActionSetting
                    busy = true
                    note = null
                    Thread {
                        val count = runCatching { AndroidAppBridge.list(context).size }.getOrDefault(0)
                        val synced = if (count > 0) {
                            AndroidAppsToDesktop.setEnabled(context, true)
                            AndroidAppsToDesktop.sync(context)
                        } else {
                            null
                        }
                        Handler(Looper.getMainLooper()).post {
                            busy = false
                            scanned = count
                            enabled = AndroidAppsToDesktop.isEnabled(context)
                            note = if (count == 0) {
                                "读不到应用列表：确认系统里没有限制本应用查询应用"
                            } else {
                                "已读到 $count 个应用" +
                                    (synced?.error?.let { "；写入：$it" } ?: "；已写入「打开应用」")
                            }
                        }
                    }.apply { isDaemon = true }.start()
                }

                SettingSection("③ 写入抽屉")
                NoteSetting("当前", if (enabled) "已开启" else "未开启")
                ActionSetting("关闭并清理", "撤回已写入的图标") {
                    AndroidAppsToDesktop.setEnabled(context, false)
                    enabled = false
                    note = "已清理，抽屉回到原样"
                }

                note?.let {
                    Spacer(Modifier.height(16.dp))
                    Text(it, color = XAccent, fontSize = 13.sp)
                }
                Spacer(Modifier.height(24.dp))
                Text(
                    "写入位置：~/.local/share/applications（「打开应用」网格读取的目录）。" +
                        "点开图标会起真正的安卓应用窗口，不是嵌进桌面的镜像。",
                    color = XText, fontSize = 12.sp,
                )
                Spacer(Modifier.height(112.dp))
            }
        }
    }
}

/**
 * 实验室 · deb 应用上桌面。
 *
 * 目标：deb 装出来的应用能变成安卓桌面上的图标，点开只起"最小链路"，
 * 而不是整套 GNOME。
 *
 * 现在的进度说实话：**读取已经通了**（这里列的就是 guest 里真实的 .desktop），
 * **快捷方式和最小链路还没接线**。所以这一页只做只读展示，不放假开关。
 */
@Composable
private fun LabsDebAppsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<GuestGuiApps.Entry>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pinning by remember { mutableStateOf<String?>(null) }
    var pinNote by remember { mutableStateOf<String?>(null) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp).statusBarsPadding().padding(top = 8.dp)
        ) {
            Box(Modifier.fillMaxWidth().padding(start = 20.dp)) { LinuxHubBackButton(onBack) }
            LinuxHubPageHeader("deb 应用上桌面")
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
            ) {
                SettingSection("进度")
                NoteSetting("读取已装应用", if (apps == null) "未读取" else "已读取 ${apps?.size} 个")
                NoteSetting("安卓桌面图标", "可生成（系统会弹一次确认）")
                NoteSetting("点开之后", "档 1：在会话里直接拉起该程序")
                NoteSetting("最小链路（不启 shell）", "未做，要真机验合成器")
                pinNote?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, color = XText, fontSize = 13.sp)
                }

                SettingSection("guest 里已装的图形应用")
                ActionSetting("扫描", if (busy) "…" else "读取 .desktop") {
                    if (busy) return@ActionSetting
                    busy = true
                    Thread {
                        val result = GuestGuiApps.list(context)
                        Handler(Looper.getMainLooper()).post {
                            busy = false
                            apps = result
                        }
                    }.apply { isDaemon = true }.start()
                }
                apps?.take(40)?.forEach { entry ->
                    ActionSetting(
                        entry.name,
                        if (pinning == entry.source) "处理中…" else "上桌面",
                    ) {
                        if (pinning != null) return@ActionSetting
                        pinning = entry.source
                        pinNote = null
                        Thread {
                            val user = AndroidAppsToDesktop.username(context) ?: "husk"
                            val paths = ContainerPaths(context)
                            // SVG 交给 guest 里已有的 librsvg 转；产物落在 guest /tmp，
                            // 宿主机从 rootfs/tmp 取，避免把 host 路径喂给 guest。
                            val raster: (File, File) -> Boolean = raster@{ svg, out ->
                                val ok = runCatching {
                                    val guestSvg = "/" + svg.relativeTo(paths.rootfsDir).path
                                    val guestOut = "/tmp/linuxhub-icon-${GuestAppShortcuts.id(entry)}.png"
                                    val hostOut = File(paths.rootfsDir, guestOut.trimStart('/'))
                                    val cmd = "rsvg-convert -w 192 -h 192 '$guestSvg' -o '$guestOut'"
                                    val result = LinuxContainerManager(context.applicationContext)
                                        .executeContainerCommand(cmd, timeoutMs = 20_000)
                                    if (result.exitCode != 0 || !hostOut.isFile) return@runCatching false
                                    hostOut.copyTo(out, overwrite = true)
                                    true
                                }.getOrDefault(false)
                                ok
                            }
                            val icon = GuestAppShortcuts.prepareIcon(context, entry, raster)
                            val pin = GuestAppShortcuts.requestPin(context, entry, icon)
                            Handler(Looper.getMainLooper()).post {
                                pinning = null
                                pinNote = buildString {
                                    append(entry.name).append("：").append(pin.message)
                                    if (icon == null) append("（没找到可用图标，用系统默认图）")
                                }
                            }
                        }.apply { isDaemon = true }.start()
                    }
                }
                if (apps.isNullOrEmpty() && apps != null) {
                    Text("没读到 .desktop：确认容器已初始化", color = XText, fontSize = 12.sp)
                }

                Spacer(Modifier.height(24.dp))
                Text(
                    "下一步（还没做）：把选中的应用生成安卓桌面快捷方式，点开只起该应用所需的最小链路，" +
                        "不启动完整 GNOME。页面上的项都是真实读取结果，没有假开关。",
                    color = XText, fontSize = 12.sp,
                )
                Spacer(Modifier.height(112.dp))
            }
        }
    }
}

@Composable
private fun rememberStringPreference(
    prefs: SharedPreferences,
    key: String,
    default: String,
): String {
    var value by remember(prefs, key) {
        mutableStateOf(prefs.getString(key, default) ?: default)
    }
    DisposableEffect(prefs, key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == key) value = prefs.getString(key, default) ?: default
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}

@Composable
private fun SettingSection(title: String) {
    Spacer(Modifier.height(20.dp))
    Text(title, color = XAccent, fontSize = 19.sp)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun SwitchSetting(
    title: String,
    key: String,
    default: Boolean,
    prefs: android.content.SharedPreferences,
    enabled: Boolean = true
) {
    var checked by remember(key) { mutableStateOf(prefs.getBoolean(key, default)) }
    val press = rememberLiquidPress(RoundedCornerShape(14.dp), scale = 1.012f, strength = 0.45f)
    Row(
        Modifier
            .fillMaxWidth()
            .then(press.modifier)
            .clickable(
                interactionSource = press.interaction,
                indication = null,
                enabled = enabled,
            ) {
                checked = !checked
                prefs.edit().putBoolean(key, checked).apply()
            }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked, enabled = enabled, onCheckedChange = {
            checked = it
            prefs.edit().putBoolean(key, it).apply()
        })
        Text(title, color = XText, fontSize = 15.sp)
    }
}

@Composable
private fun ChoiceSetting(
    title: String,
    key: String,
    choices: List<*>,
    prefs: android.content.SharedPreferences
) {
    val options = choices.map { option ->
        if (option is Pair<*, *>) option.first.toString() to option.second.toString()
        else option.toString() to option.toString()
    }
    var value by remember(key) { mutableStateOf(prefs.getString(key, options.first().second) ?: options.first().second) }
    val press = rememberLiquidPress(RoundedCornerShape(14.dp), scale = 1.012f, strength = 0.45f)
    Row(
        Modifier
            .fillMaxWidth()
            .then(press.modifier)
            .clickable(interactionSource = press.interaction, indication = null) {
                val index = options.indexOfFirst { it.second == value }.coerceAtLeast(0)
                value = options[(index + 1) % options.size].second
                prefs.edit().putString(key, value).apply()
            }
            .padding(horizontal = 12.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, color = XText, fontSize = 15.sp)
        Text(options.firstOrNull { it.second == value }?.first ?: value, color = XAccent, fontSize = 15.sp)
    }
}

/**
 * 图形相关文案一律从 GpuRenderMode 推出来，不在这里判断机型。
 * 换 SoC 只影响 DeviceGpuProbe 的判定，设置页一个字都不用改。
 */
private fun gpuTitle(mode: GpuRenderMode): String = when (mode) {
    GpuRenderMode.ZINK, GpuRenderMode.KGSL -> "高通 Adreno"
    GpuRenderMode.PANVK -> "Mali · PanVK"
    GpuRenderMode.VIRGL -> "Mali · VirGL"
    GpuRenderMode.SOFTWARE -> "未识别"
}

private fun gpuDriverStack(mode: GpuRenderMode): String = when (mode) {
    GpuRenderMode.ZINK -> "Zink → Turnip → KGSL"
    GpuRenderMode.KGSL -> "KGSL 直连"
    GpuRenderMode.PANVK -> "Zink → PanVK → kbase"
    GpuRenderMode.VIRGL -> "VirGL 转译"
    GpuRenderMode.SOFTWARE -> "llvmpipe 软件渲染"
}

private fun gpuPresentPath(mode: GpuRenderMode): String = when (mode) {
    GpuRenderMode.ZINK, GpuRenderMode.KGSL, GpuRenderMode.PANVK -> "WD 零拷贝直连"
    GpuRenderMode.VIRGL -> "WD 直连 · 数据经转译"
    GpuRenderMode.SOFTWARE -> "WD 直连 · 软件合成"
}

@Composable
private fun NoteSetting(title: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, color = XText, fontSize = 15.sp)
        Text(value, color = XAccent, fontSize = 15.sp)
    }
}

@Composable
private fun TextSetting(
    title: String,
    key: String,
    default: String,
    prefs: android.content.SharedPreferences
) {
    var value by remember(key) { mutableStateOf(prefs.getString(key, default) ?: default) }
    OutlinedTextField(
        value = value,
        onValueChange = { next ->
            value = next
            if (Regex("^[1-9]\\d{1,4}x[1-9]\\d{1,4}$").matches(next)) {
                prefs.edit().putString(key, next).apply()
            }
        },
        label = { Text(title) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)
    )
}

@Composable
private fun SliderSetting(
    title: String,
    key: String,
    min: Float,
    max: Float,
    default: Float,
    prefs: android.content.SharedPreferences
) {
    var value by remember(key) { mutableFloatStateOf(prefs.getInt(key, default.toInt()).toFloat()) }
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, color = XText, fontSize = 15.sp)
            Text(value.toInt().toString(), color = XAccent, fontSize = 15.sp)
        }
        Slider(value, { value = it }, valueRange = min..max, onValueChangeFinished = {
            prefs.edit().putInt(key, value.toInt()).apply()
        })
    }
}

private const val DESKTOP_LOG_TAIL_CHARS = 16 * 1024

private const val NATIVE_DISPLAY_MIGRATION = "doroNativeDisplayV2"

private fun migrateLegacyAspectOverride(prefs: SharedPreferences) {
    if (prefs.getBoolean(NATIVE_DISPLAY_MIGRATION, false)) return
    prefs.edit()
        .putString("displayResolutionMode", "native")
        .putInt("displayScale", 100)
        .putBoolean("displayStretch", false)
        .putBoolean("adjustResolution", false)
        .putBoolean("doroDesktopNaturalAspectV1", true)
        .putBoolean(NATIVE_DISPLAY_MIGRATION, true)
        .remove("doroDesktop16x10V2")
        .apply()
}

private fun awaitDesktopProcess(process: Process): Pair<Int, String> {
    val tail = StringBuilder()
    process.inputStream.bufferedReader().useLines { lines ->
        lines.forEach { line ->
            tail.append(line).append('\n')
            val overflow = tail.length - DESKTOP_LOG_TAIL_CHARS
            if (overflow > 0) tail.delete(0, overflow)
        }
    }
    return process.waitFor() to tail.toString()
}

@Composable
fun X11DesktopPage(autoStartDesktop: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val transport = remember { X11RuntimeManager.get(context).transport }
    val runtime = remember { X11RuntimeManager.get(context).runtime }
    val prefs = remember { android.preference.PreferenceManager.getDefaultSharedPreferences(context) }
    migrateLegacyAspectOverride(prefs)
    if (!prefs.getBoolean("doroPhoneKeyboardOnlyV1", false)) {
        prefs.edit()
            .putBoolean("showAdditionalKbd", false)
            .putBoolean("additionalKbdVisible", false)
            .putBoolean("showIMEWhileExternalConnected", true)
            .putBoolean("doroPhoneKeyboardOnlyV1", true)
            .apply()
    }
    if (!prefs.getBoolean("doroTrueFullscreenV2", false)) {
        prefs.edit()
            .putBoolean("fullscreen", true)
            .putBoolean("hideCutout", true)
            .putString("forceOrientation", "landscape")
            .putBoolean("doroTrueFullscreenV2", true)
            .apply()
    }
    val activity = context as? MainActivity
    var lorieView by remember { mutableStateOf<LorieView?>(null) }
    var inputController by remember { mutableStateOf<EmbeddedInputController?>(null) }
    // LorieView 自带的 SurfaceHolder.Callback 会在 surfaceChanged 时连接 X11/EGL
    // renderer。WD 必须抢在第一次 Surface 创建前安装 lifecycle listener，否则
    // BufferQueue 已被 API_EGL 占用，native 再 ANW_API_CONNECT(CPU) 必然失败。
    val wdSurfaceLifecycle = remember {
        java.util.concurrent.atomic.AtomicReference<((android.view.Surface?, Int, Int) -> Unit)?>(null)
    }
    // 设置里的指针/键盘选项必须**实时生效**：改完就去 reload 上游手势管线，
    // 否则改了 touchMode / tapToMove / 指针速度要退出重进桌面才起作用（等于没映射）。
    DisposableEffect(prefs) {
        val liveKeys = setOf(
            "touchMode", "tapToMove", "scaleTouchpad", "pointerCapture",
            "transformCapturedPointer", "capturedPointerSpeedFactor", "stylusIsMouse",
            "preferScancodes", "hardwareKbdScancodesWorkaround", "enforceCharBasedInput",
            "dexMetaKeyCapture", "pauseKeyInterceptingWithEsc", "displayFilteringMode",
        )
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key in liveKeys) {
                activity?.runOnUiThread {
                    runCatching { inputController?.reloadPreferences() }
                    runCatching { lorieView?.applyPreferences() }
                }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val initialDesktopStatus = remember { LinuxHubDesktopSession.status(context) }
    var desktopRunning by remember { mutableStateOf(initialDesktopStatus.running) }
    var desktopStarting by remember { mutableStateOf(false) }
    var desktopFrameReady by remember { mutableStateOf(initialDesktopStatus.firstFrameReady) }
    var serverReady by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val desktopScope = rememberCoroutineScope()
    val desktopLaunchGuard = remember { AtomicBoolean(false) }
    val errorBackShape = RoundedCornerShape(24.dp)
    val errorBackPress = rememberLiquidPress(
        errorBackShape,
        scale = 1.025f,
        strength = 0.58f,
    )

    val launchDesktopSession = {
        if (autoStartDesktop && desktopLaunchGuard.compareAndSet(false, true)) {
            desktopStarting = true
            desktopScope.launch {
                try {
                    val process = withContext(Dispatchers.IO) {
                        LinuxHubDesktopSession.start(context)
                    }
                    desktopRunning = process.running
                    desktopFrameReady = process.firstFrameReady
                    desktopStarting = false
                    error = process.lastError
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    desktopStarting = false
                    desktopLaunchGuard.set(false)
                    error = failure.message ?: "GNOME桌面启动失败"
                }
            }
        }
    }

    val showPhoneKeyboard: () -> Unit = {
        lorieView?.let { view ->
            // 输入法必须指向 WD 的 1x1 锚点：画布是 Surface，没有 InputConnection，
            // 指给画布时系统键盘能弹出来但一个字也进不去。
            val target = com.doro.terminal.shell.wd.WdIme.target ?: view
            target.requestFocus()
            context.getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    val handleDesktopBack: () -> Unit = {
        when (prefs.getString("backButtonAction", "toggle soft keyboard")) {
            "exit" -> onBack()
            "no action" -> Unit
            else -> showPhoneKeyboard()
        }
    }

    BackHandler { handleDesktopBack() }

    LaunchedEffect(runtime) {
        try {
            withContext(Dispatchers.IO) { runtime.start() }
            serverReady = true
            launchDesktopSession()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            error = failure.stackTraceToString()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val status = withContext(Dispatchers.IO) { LinuxHubDesktopSession.status(context) }
            desktopRunning = status.running
            desktopFrameReady = status.firstFrameReady
            if (status.stoppedByUser) {
                desktopLaunchGuard.set(false)
                onBack()
                return@LaunchedEffect
            }
            if (!status.running && status.lastError != null) error = status.lastError
            delay(2_000)
        }
    }

    DisposableEffect(runtime, prefs) {
        activity?.setDesktopBackAction(handleDesktopBack)
        val applyWindowPreferences = {
            val window = activity?.window
            activity?.updateDesktopWindowState(true, prefs.getBoolean("PIP", false))
            window?.setSoftInputMode(
                if (prefs.getBoolean("Reseed", true)) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                else WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            )
            if (prefs.getBoolean("keepScreenOn", true)) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window?.attributes = window?.attributes?.also {
                    it.layoutInDisplayCutoutMode = if (prefs.getBoolean("hideCutout", true))
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                }
            }
            val fullscreen = prefs.getBoolean("fullscreen", true)
            if (window != null) {
                WindowCompat.setDecorFitsSystemWindows(window, !fullscreen)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    if (fullscreen) hide(WindowInsetsCompat.Type.systemBars())
                    else show(WindowInsetsCompat.Type.systemBars())
                }
            }
            when (prefs.getString("forceOrientation", "landscape")) {
                "landscape" -> activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                "portrait" -> activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else -> activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }

        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            inputController?.reloadPreferences()
            applyWindowPreferences()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        applyWindowPreferences()
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            activity?.setDesktopBackAction(null)
            activity?.updateDesktopWindowState(false, false)
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity?.window?.let { window ->
                // 离开桌面页要回到全局的 edge-to-edge（MainActivity 里 enableEdgeToEdge），
                // 之前这里设成 true，等于把窗口缩回系统栏以内，之后每个页面底部都空出一条白。
                WindowCompat.setDecorFitsSystemWindows(window, false)
                WindowCompat.getInsetsController(window, window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                activity?.window?.attributes = activity?.window?.attributes?.also {
                    it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            desktopLaunchGuard.set(false)
            transport.markInputControllerReady(false)
            inputController?.close()
            inputController = null
            wdSurfaceLifecycle.set(null)
            lorieView?.let { view -> (runtime as? LorieX11Runtime)?.unbindView(view) }
            lorieView = null
        }
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(Color.Black)) {
        when {
            error != null -> Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(error.orEmpty(), color = Color.White, fontSize = 12.sp)
                Spacer(Modifier.height(18.dp))
                LiquidGlassSurface(
                    modifier = Modifier
                        .height(48.dp)
                        .then(errorBackPress.modifier),
                    shape = errorBackShape,
                    strength = 0.58f,
                    rimAlpha = 0.66f,
                    elevation = 5.dp,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = errorBackPress.interaction,
                                indication = null,
                                role = androidx.compose.ui.semantics.Role.Button,
                                onClick = onBack,
                            )
                            .padding(horizontal = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("返回 LinuxHub", color = Color(0xFF15161A))
                    }
                }
            }
            !serverReady -> Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("正在启动 GNOME 桌面…", color = Color.White, fontSize = 17.sp)
            }
            !desktopFrameReady && transport.backend != com.doro.terminal.shell.wd.WdRuntime.BACKEND -> Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (desktopStarting) "正在启动 GNOME 桌面…" else "正在等待 GNOME 首帧…",
                    color = Color.White,
                    fontSize = 17.sp,
                )
            }
            else -> AndroidView(
                factory = { ctx ->
                    LorieView(ctx).also { view ->
                        lorieView = view
                        if (runtime is com.doro.terminal.shell.wd.WdRuntime) {
                            // 必须在 view 装进窗口之前替换 LorieView 的默认回调。
                            // 不能继续用 holder.addCallback：默认回调仍会先执行并连接
                            // X11 renderer，WD 的 CPU BufferQueue 连接就会返回失败。
                            view.setSurfaceLifecycleListener(object : LorieView.SurfaceLifecycleListener {
                                override fun onSurfaceAvailable(surface: android.view.Surface, width: Int, height: Int) {
                                    wdSurfaceLifecycle.get()?.invoke(surface, width, height)
                                }
                                override fun onSurfaceDestroyed() {
                                    wdSurfaceLifecycle.get()?.invoke(null, 0, 0)
                                }
                            })
                        }
                        desktopScope.launch {
                            runCatching {
                                val hostActivity = requireNotNull(activity) { "X11输入需要Activity宿主" }
                                when (val backend = runtime) {
                                    is LorieX11Runtime -> {
                                        inputController = EmbeddedInputController(hostActivity, view)
                                        backend.bindView(view, hostActivity)
                                        withContext(Dispatchers.IO) { backend.connectBoundView() }
                                    }
                                    // WD：SurfaceView 的 Surface 直接交给原生呈现链，
                                    // guest 渲染进宿主提供的 dma-buf，不经 X server。
                                    //
                                    // 必须等 SurfaceHolder 回调：factory 里刚 new 出来的
                                    // LorieView 还没有 Surface，`holder.surface` 是不合法的，
                                    // 直接 attach 会立刻失败 → 整屏黑。
                                    else -> run {
                                        val dpi = ctx.resources.displayMetrics.densityDpi
                                        // 同一个 Surface 会被 surfaceChanged 反复回调，
                                        // 每次都重建 SurfaceControl 等于每帧撕一次画面 → 闪屏。
                                        var attachedSurface: android.view.Surface? = null
                                        var attachedW = 0
                                        var attachedH = 0
                                        var attachedPortrait: Boolean? = null
                                        val restarting = java.util.concurrent.atomic.AtomicBoolean(false)
                                        fun attachNow() {
                                            val holder = view.holder
                                            android.util.Log.i(
                                                "LinuxHubWDAttach",
                                                "attachNow valid=${holder.surface.isValid} view=${view.width}x${view.height} attached=${view.isAttachedToWindow}",
                                            )
                                            if (!holder.surface.isValid) {
                                                // SurfaceView 在首次 layout / 权限弹窗恢复后，
                                                // surfaceCreated 可能早于我们注册回调。轮询到
                                                // Surface 真正有效为止，避免画面永远不 attach。
                                                if (view.isAttachedToWindow) {
                                                    view.postDelayed({ attachNow() }, 50)
                                                }
                                                return
                                            }
                                            // 同一个 Surface 只是**尺寸变了**（转屏、全屏、
                                            // 系统栏）也必须再走一次：原生侧会更新目标矩形
                                            // 把缓冲拉伸铺满；跳过就等于竖屏只出上半屏。
                                            val portrait = view.width < view.height
                                            val flipped = attachedPortrait != null && attachedPortrait != portrait
                                            if (flipped && !restarting.get()) {
                                                // 桌面缓冲尺寸在会话启动那一刻就固定了（协议里
                                                // screen_info 只认第一次，producer 直接 return）。
                                                // X11 是 RandR 热改尺寸，WD 做不到，所以转屏 = 重开会话。
                                                restarting.set(true)
                                                attachedPortrait = portrait
                                                transport.detachSurface()
                                                attachedSurface = null
                                                desktopScope.launch(Dispatchers.IO) {
                                                    runCatching {
                                                        com.doro.terminal.shell.desktop.LinuxHubDesktopSession.stop(ctx)
                                                        com.doro.terminal.shell.desktop.LinuxHubDesktopSession.start(ctx)
                                                    }
                                                    restarting.set(false)
                                                    withContext(Dispatchers.Main) { attachNow() }
                                                }
                                                return
                                            }
                                            val same = attachedSurface === holder.surface &&
                                                attachedW == view.width && attachedH == view.height
                                            if (same) return
                                            val attached = transport.attachSurface(holder.surface, view.width, view.height, dpi)
                                            android.util.Log.i("LinuxHubWDAttach", "attachSurface returned=${transport.state.name}")
                                            if (transport.state == X11State.RUNNING_ATTACHED) {
                                                attachedSurface = holder.surface
                                                attachedW = view.width
                                                attachedH = view.height
                                                attachedPortrait = portrait
                                            } else {
                                                // 失败不能把 Surface 记成已附加，否则后续
                                                // surfaceChanged/layout 回调会被 same 分支吞掉。
                                                attachedSurface = null
                                                attachedW = 0
                                                attachedH = 0
                                                if (view.isAttachedToWindow) {
                                                    view.postDelayed({ attachNow() }, 100)
                                                }
                                            }
                                            lorieView = view
                                        }
                                        (runtime as? com.doro.terminal.shell.wd.WdRuntime)?.let { wd ->
                                            // 照上游 MainActivity.java:196-205 —— touch / hover /
                                            // generic motion 三个口都进 handleTouchEvent，否则鼠标
                                            // 的 HOVER_MOVE 收不到（表现为"必须按住左键才能动"）。
                                            val input = com.doro.terminal.shell.wd.WdTouchInput(wd, view, prefs)
                                            view.setOnTouchListener { v, e ->
                                                if (e.action == android.view.MotionEvent.ACTION_DOWN)
                                                    v.requestUnbufferedDispatch(e)
                                                input.handleEvent(v, e)
                                            }
                                            view.setOnHoverListener { v, e -> input.handleEvent(v, e) }
                                            view.setOnGenericMotionListener { v, e -> input.handleEvent(v, e) }
                                        }
                                        // 只设一次：对已存在的 Surface 调 setFormat 会触发
                                        // Surface 重建 → surfaceCreated → 又 setFormat，无限循环。
                                        runCatching { view.setZOrderOnTop(false) }
                                        runCatching { view.setBackgroundColor(android.graphics.Color.TRANSPARENT) }
                                        // WD 不在这里改 holder format；LorieView 的上游
                                        // surfaceCreated 已设 BGRA_8888，native 随后用
                                        // R8G8B8A8_UNORM 统一 BufferQueue 几何。
                                        // 转屏 / 分屏 / 系统栏变化只改变 View 尺寸，
                                        // SurfaceHolder 的回调不一定再来一次；补一个布局监听，
                                        // 让视口跟着新尺寸走（等价 X11 的 viewport 更新）。
                                        runCatching {
                                            view.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                                                if (r - l != or - ol || b - t != ob - ot) attachNow()
                                            }
                                        }
                                        wdSurfaceLifecycle.set { surface, _, _ ->
                                            if (surface == null || !surface.isValid) {
                                                attachedSurface = null
                                                attachedW = 0
                                                attachedH = 0
                                                transport.detachSurface()
                                            } else {
                                                attachNow()
                                            }
                                        }
                                        // 覆盖 listener 安装前刚发生的 surfaceChanged。
                                        attachNow()
                                    }
                                }
                                transport.markInputControllerReady(true)
                                inputController?.reloadPreferences()
                                view.requestFocus()
                            }.onFailure {
                                transport.markInputControllerReady(false)
                                error = it.message ?: "桌面画面绑定失败"
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
