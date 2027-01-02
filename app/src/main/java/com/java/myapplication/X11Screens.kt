package com.java.myapplication

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Build
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.doro.terminal.shell.desktop.DesktopForegroundNotification
import com.doro.terminal.shell.L10n
import com.doro.terminal.shell.GuestLocale
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import com.doro.terminal.shell.findActivity
import com.doro.terminal.shell.desktop.DesktopSessionService
import com.doro.terminal.shell.desktop.PublicIslandNotifier
import com.doro.terminal.shell.desktop.LinuxHubDesktopSession
import com.doro.terminal.shell.linux.DeviceGpuProbe
import com.doro.terminal.shell.linux.GpuRuntimeEnvironment
import com.doro.terminal.shell.apps.AndroidAppsToDesktop
import com.doro.terminal.shell.apps.AndroidBridgeAuth
import com.doro.terminal.shell.apps.AndroidBridgeSettings
import com.doro.terminal.shell.apps.GuestGuiApps
import com.doro.terminal.shell.apps.GuestAppShortcuts
import com.doro.terminal.shell.linux.ContainerPaths
import java.io.File
import com.doro.terminal.shell.apps.AndroidAppBridge
import com.doro.terminal.shell.apps.ShizukuBridge
import com.doro.terminal.shell.desktop.GuestCursor
import com.doro.terminal.shell.linux.GpuRenderMode
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.x11.LorieX11Runtime
import com.doro.terminal.shell.wd.DesktopKeys
import com.doro.terminal.shell.wd.WdRuntime
import com.doro.terminal.shell.wd.WdKeyInput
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

internal val XAccent: Color get() = AppPalette.accent
internal val XBackground: Color get() = AppPalette.canvas
internal val XText: Color get() = AppPalette.ink

@Composable
fun TerminalSettingsPage(
    onOpenLabs: () -> Unit,
    onOpenAppearance: () -> Unit = {},
) {
    val context = LocalContext.current
    val prefs = remember { android.preference.PreferenceManager.getDefaultSharedPreferences(context) }
    val displayMode = rememberStringPreference(prefs, "displayResolutionMode", "native")
    val touchMode = rememberStringPreference(prefs, "touchMode", "1")
    val availability = settingsAvailability(displayMode, touchMode)
    // 老版本存过 "auto"（自动旋转，会直接把桌面弄死）：一次性改成横屏，
    // 否则这一项会显示成原始值 "auto"，用户以为还是自动。
    LaunchedEffect(Unit) {
        if (!prefs.getBoolean("doroOrientationNoAutoV1", false)) {
            val cur = prefs.getString("forceOrientation", "landscape")
            if (cur != "landscape" && cur != "portrait") {
                prefs.edit().putString("forceOrientation", "landscape").apply()
            }
            prefs.edit().putBoolean("doroOrientationNoAutoV1", true).apply()
        }
    }
    // 图形路线由设备能力探测决定，不由用户选择。换机型、换 ROM 后自动跟着变，
    // 不存在「选错了就黑屏」这种状态。高通和天玑共用这一个字段。
    var detectedGpu by remember { mutableStateOf<GpuRenderMode?>(null) }
    LaunchedEffect(Unit) {
        detectedGpu = withContext(Dispatchers.IO) {
            runCatching {
                val rootfs = File(context.filesDir, "linux/distributions/ubuntu-24.04/rootfs")
                // Prefer the one shared GPU result written by the full desktop.
                // Only fall back to a read-only host probe before that file exists.
                GpuRuntimeEnvironment.sharedMode(rootfs) ?: DeviceGpuProbe.detect(rootfs)
            }.getOrDefault(GpuRenderMode.SOFTWARE)
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(
        Modifier.fillMaxSize().widthIn(max = 720.dp)
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = if (isMaterial3Ui) 28.dp else 130.dp)
                .padding(top = linuxHubPageContentTopPadding())
        ) {
            LinuxHubContentTopProbe()
            SettingSection(tr(R.string.settings_language_section))
            SettingGlassGroup {
                ChoiceSetting(
                    tr(R.string.settings_language_title),
                    L10n.KEY,
                    listOf(tr(R.string.settings_language_system) to L10n.SYSTEM) +
                        GuestLocale.entries.map { it.nativeName to it.languageTag },
                    prefs,
                ) { tag ->
                    L10n.setLanguage(context, tag)
                    context.findActivity()?.recreate()
                }
            }

            SettingSection(tr(R.string.x11_section_appearance))
            SettingGlassGroup {
                ActionSetting(tr(R.string.x11_appearance_entry_title), tr(R.string.x11_action_enter)) { onOpenAppearance() }
            }

            SettingSection(tr(R.string.x11_section_labs))
            SettingGlassGroup {
                ActionSetting(tr(R.string.x11_labs_entry_title), tr(R.string.x11_action_enter)) { onOpenLabs() }
            }

            SettingSection(tr(R.string.x11_section_graphics))
            val gpu = detectedGpu
            SettingGlassGroup {
                if (gpu == null) {
                    NoteSetting(tr(R.string.x11_gpu_detecting), tr(R.string.x11_gpu_detecting_detail))
                } else {
                    NoteSetting("GPU", gpuTitle(gpu))
                    SettingDivider()
                    NoteSetting(tr(R.string.x11_gpu_driver_stack), gpuDriverStack(gpu))
                    SettingDivider()
                    NoteSetting(tr(R.string.x11_gpu_present_path), gpuPresentPath(gpu))
                }
            }
            // Chromium 硬件加速（实验）已挪到「实验室」页（LabsPage），设置页只留设备信息。

            SettingSection(tr(R.string.x11_section_display))
            SettingGlassGroup {
                // 这里以前写的是 "X11 显示输出"：X11 已经从启动链里整个移除了，
                // 设置页继续挂旧名字会让人以为还能切回去。
                NoteSetting(tr(R.string.x11_display_backend), tr(R.string.x11_display_backend_value))
                SettingDivider()
                NoteSetting(tr(R.string.x11_compositor), "GNOME Shell 46 · mutter 46.2 · Wayland")
                SettingDivider()
                ChoiceSetting(
                    tr(R.string.x11_resolution_mode),
                    "displayResolutionMode",
                    listOf(
                        tr(R.string.x11_resolution_native) to "native",
                        tr(R.string.x11_resolution_scaled) to "scaled",
                        tr(R.string.x11_resolution_exact) to "exact",
                        tr(R.string.x11_resolution_custom) to "custom",
                    ),
                    prefs,
                )
                if (availability.showDisplayScale) {
                    SettingDivider()
                    SliderSetting(tr(R.string.x11_display_scale), "displayScale", 30f, 300f, 100f, prefs)
                }
                if (availability.showExactResolution) {
                    SettingDivider()
                    ChoiceSetting(
                        tr(R.string.x11_exact_resolution),
                        "displayResolutionExact",
                        listOf(
                            "1280×720" to "1280x720",
                            "1280×800" to "1280x800",
                            "1280×1024" to "1280x1024",
                            "1600×900" to "1600x900",
                            "1920×1080" to "1920x1080",
                            "1920×1200" to "1920x1200",
                        ),
                        prefs,
                    )
                }
                if (availability.showCustomResolution) {
                    SettingDivider()
                    TextSetting(tr(R.string.x11_custom_resolution), "displayResolutionCustom", "1280x800", prefs)
                }
                // WD 不暴露「过滤模式」：像素由 SurfaceFlinger 合成，宿主侧没有滤波开关
                // （对应 anland/X11 的 displayFilteringMode，在 WD 下无消费者）。
                if (availability.showDisplaySizingControls) {
                    SettingDivider()
                    SwitchSetting(tr(R.string.x11_adjust_resolution), "adjustResolution", false, prefs)
                    SettingDivider()
                    SwitchSetting(tr(R.string.x11_display_stretch), "displayStretch", false, prefs)
                }
                /* 帧率：桌面和远程共用这一个设置。60 是默认；90/120 需要屏幕本身支持，
                 * 同时也要求编码器和 Wi-Fi 跟得上，所以放在显示输出里，改完重启桌面生效。 */
                SettingDivider()
                ChoiceSetting(
                    tr(R.string.x11_desktop_fps),
                    "desktopFps",
                    listOf(
                        tr(R.string.x11_fps_60) to "60",
                        tr(R.string.x11_fps_90) to "90",
                        tr(R.string.x11_fps_120) to "120",
                        tr(R.string.x11_fps_unlimited) to "0",
                    ),
                    prefs,
                )
                // 自动方向（SCREEN_ORIENTATION_UNSPECIFIED）在 WD 路径上必死：桌面尺寸在建环时
                // 固定，转屏只是把同一份画面贴到新 Surface 上，mutter 侧直接崩。只留能用的两档。
                SettingDivider()
                ChoiceSetting(
                    tr(R.string.x11_force_orientation),
                    "forceOrientation",
                    listOf(
                        tr(R.string.x11_orientation_landscape) to "landscape",
                        tr(R.string.x11_orientation_portrait) to "portrait",
                    ),
                    prefs,
                )
                SettingDivider()
                SwitchSetting(tr(R.string.x11_hide_cutout), "hideCutout", true, prefs)
                SettingDivider()
                SwitchSetting(tr(R.string.x11_keep_screen_on), "keepScreenOn", true, prefs)
            }

            SettingSection(tr(R.string.x11_section_pointer))
            SettingGlassGroup {
                ChoiceSetting(
                    tr(R.string.x11_touch_mode),
                    "touchMode",
                    listOf(
                        tr(R.string.x11_touchpad) to "1",
                        tr(R.string.x11_emulated_touch) to "2",
                        tr(R.string.x11_direct_touch) to "3",
                    ),
                    prefs,
                )
                if (availability.showScaleTouchpad) {
                    SettingDivider()
                    SwitchSetting(tr(R.string.x11_scale_touchpad), "scaleTouchpad", true, prefs)
                }
                SettingDivider()
                SwitchSetting(tr(R.string.x11_natural_scroll), "naturalScroll", true, prefs)
                // 只留 WD 真读的项：手写笔/轻触移动/忽略手柄/指针捕获/捕获变换在 WD 路径没有消费者，
                // 已从页面摘掉（选了不生效的开关比没有更糟），差异记录见 husk-wd 账本。
                SettingDivider()
                SliderSetting(tr(R.string.x11_pointer_speed), "capturedPointerSpeedFactor", 1f, 300f, 100f, prefs)
                SettingDivider()
                ChoiceSetting(
                    tr(R.string.x11_back_key),
                    "desktopBackAction",
                    listOf(
                        tr(R.string.x11_back_key_keyboard) to "keyboard",
                        tr(R.string.x11_back_key_home) to "home",
                    ),
                    prefs,
                )
            }

            // 键盘（外接键盘使用系统输入法）与诊断（网络诊断导出）两节已从设置页摘掉：
            // 硬键盘走输入法已是固定默认行为（没启用输入法时自动回落 evdev），不需要开关；
            // 网络诊断只是排查期的一次性工具，不再占设置页。
            Spacer(Modifier.height(112.dp))
        }
    }
    }
}

@Composable
internal fun ActionSetting(title: String, value: String, onClick: () -> Unit) {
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
    ShizukuBridge.State.READY -> tr(R.string.x11_shizuku_ready)
    ShizukuBridge.State.NO_PERMISSION -> tr(R.string.x11_shizuku_no_permission)
    ShizukuBridge.State.NOT_RUNNING -> tr(R.string.x11_shizuku_not_running)
    ShizukuBridge.State.NOT_INSTALLED -> tr(R.string.x11_shizuku_not_installed)
}

/**
 * 实验室 · 原生 APK 应用（设置页的二级页面）。
 *
 * 页面本身就是应用选择器：上方只保留 Shizuku 状态，下面是可搜索、可滚到底的
 * 应用列表。不再把所有内容塞进设置页的纵向滚动区，也不自动选择全部应用。
 */
/**
 * 实验室功能 Beta 标记。
 *
 * 只给还在高频迭代、已知问题较多的实验功能使用；不改变功能本身的行为。
 */
@Composable
private fun LabsBetaBadge() {
    Box(
        modifier = Modifier
            .clip(continuousRoundedShape(50.dp))
            .background(XAccent.copy(alpha = 0.10f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            "Beta",
            color = XAccent,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** 实验室底部说明：明确标注实验功能测试期与已知不稳定范围。 */
@Composable
private fun LabsBetaFootnote() {
    Spacer(Modifier.height(18.dp))
    GlassPane(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        shape = continuousRoundedShape(20.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                tr(R.string.x11_beta_note_title),
                color = XText,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(5.dp))
            Text(
                tr(R.string.x11_beta_note_body),
                color = XText.copy(alpha = 0.62f),
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
        }
    }
}

/**
 * 实验室（二级页）。
 *
 * 由设置页通过 SetupPage.LABS 真正导航进来，不叠加在设置页里，所以底部导航栏不会出现。
 */
@Composable
internal fun LabsPage(
    onBack: () -> Unit,
    onOpenNativeApps: () -> Unit,
    onOpenGuestApps: () -> Unit = {},
    onOpenStageManager: () -> Unit = {},
    onOpenIsland: () -> Unit = {},
    onOpenTapKeyboard: () -> Unit = {},
    onOpenChromiumGpu: () -> Unit = {},
) {
    val context = LocalContext.current
    val selectedCount = AndroidAppsToDesktop.selected(context).size

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
                .navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(top = linuxHubPageContentTopPadding(), bottom = 20.dp)
        ) {
            LinuxHubContentTopProbe()
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                LinuxHubPressable(
                    onClick = onOpenNativeApps,
                    modifier = Modifier.fillMaxWidth(),
                    pressedScale = 0.985f,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    tr(R.string.x11_labs_native_apk_title),
                                    color = XText,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.width(8.dp))
                                LabsBetaBadge()
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                if (selectedCount > 0) tr(R.string.x11_labs_selected_apps_count, selectedCount) else tr(R.string.x11_labs_native_apk_subtitle),
                                color = XText.copy(alpha = 0.56f),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                        Text(
                            tr(R.string.x11_action_enter),
                            color = XAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                LinuxHubPressable(
                    onClick = onOpenGuestApps,
                    modifier = Modifier.fillMaxWidth(),
                    pressedScale = 0.985f,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    tr(R.string.x11_labs_standalone_title),
                                    color = XText,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                tr(R.string.x11_labs_standalone_subtitle),
                                color = XText.copy(alpha = 0.56f),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                        Text(
                            tr(R.string.x11_action_enter),
                            color = XAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                LinuxHubPressable(
                    onClick = onOpenStageManager,
                    modifier = Modifier.fillMaxWidth(),
                    pressedScale = 0.985f,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    tr(R.string.x11_stage_manager_title),
                                    color = XText,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                tr(R.string.x11_stage_manager_subtitle),
                                color = XText.copy(alpha = 0.56f),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                        Text(
                            tr(R.string.x11_action_enter),
                            color = XAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                LinuxHubPressable(
                    onClick = onOpenIsland,
                    modifier = Modifier.fillMaxWidth(),
                    pressedScale = 0.985f,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    tr(R.string.x11_island_title),
                                    color = XText,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                tr(R.string.x11_island_subtitle),
                                color = XText.copy(alpha = 0.56f),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                        Text(
                            tr(R.string.x11_action_enter),
                            color = XAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                LinuxHubPressable(
                    onClick = onOpenTapKeyboard,
                    modifier = Modifier.fillMaxWidth(),
                    pressedScale = 0.985f,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    tr(R.string.x11_labs_tap_keyboard_title),
                                    color = XText,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.width(8.dp))
                                LabsBetaBadge()
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                tr(R.string.x11_labs_tap_keyboard_subtitle),
                                color = XText.copy(alpha = 0.56f),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                        Text(
                            tr(R.string.x11_action_enter),
                            color = XAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                LinuxHubPressable(
                    onClick = onOpenChromiumGpu,
                    modifier = Modifier.fillMaxWidth(),
                    pressedScale = 0.985f,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    tr(R.string.x11_labs_chromium_gpu_title),
                                    color = XText,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.width(8.dp))
                                LabsBetaBadge()
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                tr(R.string.x11_labs_chromium_gpu_subtitle),
                                color = XText.copy(alpha = 0.56f),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                        Text(
                            tr(R.string.x11_action_enter),
                            color = XAccent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }

            LabsBetaFootnote()
        }
    }
}

/**
 * 实验室 · 点按即弹键盘（Beta 二级页）。
 *
 * 开关写进默认 SharedPreferences：开启后点输入框、文本光标亮起时才弹系统键盘，
 * 点空白处不弹；关闭后不再自动弹，只能用键条的 ⌨ / 双击返回键。
 * 完整桌面在触摸回调里每次实时读取，改完立刻生效。
 * 独立应用是纯 Mutter 最小会话，拿不到文本焦点状态，不自动弹键盘。
 */
@Composable
internal fun LabsTapKeyboardPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember {
        android.preference.PreferenceManager.getDefaultSharedPreferences(context)
    }
    var enabled by remember {
        mutableStateOf(prefs.getBoolean("experimentalTapInputKeyboard", true))
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
                .navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(top = linuxHubPageContentTopPadding(), bottom = 24.dp)
        ) {
            LinuxHubContentTopProbe()
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr(R.string.x11_labs_tap_keyboard_title),
                            color = XText,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(8.dp))
                        LabsBetaBadge()
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tr(R.string.x11_labs_tap_keyboard_detail),
                        color = XText.copy(alpha = 0.62f),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                    Spacer(Modifier.height(14.dp))
                    LinuxHubPressable(
                        onClick = {
                            enabled = !enabled
                            prefs.edit()
                                .putBoolean("experimentalTapInputKeyboard", enabled)
                                .apply()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        pressedScale = 0.97f,
                    ) {
                        GlassPane(
                            modifier = Modifier.fillMaxWidth(),
                            shape = continuousRoundedShape(18.dp),
                        ) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 15.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (enabled) tr(R.string.x11_tap_keyboard_disable) else tr(R.string.x11_tap_keyboard_enable),
                                    color = XText,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 实验室 · Chromium 硬件加速（Beta 二级页）。
 *
 * 写的是设置页同一个键 chromiumHardwareAccel：开启后 LinuxContainerManager 给桌面注入
 * LINUXHUB_CHROMIUM_GPU=1，Husk execpolicy 不再对 Chromium/Electron 注入 --disable-gpu。
 * 默认关闭（保持当前稳定路径），重启桌面生效。
 */
@Composable
internal fun LabsChromiumGpuPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember {
        android.preference.PreferenceManager.getDefaultSharedPreferences(context)
    }
    var enabled by remember {
        mutableStateOf(prefs.getBoolean("chromiumHardwareAccel", false))
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
                .navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(top = linuxHubPageContentTopPadding(), bottom = 24.dp)
        ) {
            LinuxHubContentTopProbe()
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr(R.string.x11_labs_chromium_gpu_title),
                            color = XText,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(8.dp))
                        LabsBetaBadge()
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tr(R.string.x11_labs_chromium_gpu_detail),
                        color = XText.copy(alpha = 0.62f),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                    Spacer(Modifier.height(14.dp))
                    LinuxHubPressable(
                        onClick = {
                            enabled = !enabled
                            prefs.edit()
                                .putBoolean("chromiumHardwareAccel", enabled)
                                .apply()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        pressedScale = 0.97f,
                    ) {
                        GlassPane(
                            modifier = Modifier.fillMaxWidth(),
                            shape = continuousRoundedShape(18.dp),
                        ) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 15.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (enabled) tr(R.string.x11_tap_keyboard_disable) else tr(R.string.x11_tap_keyboard_enable),
                                    color = XText,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 实验室 · 台前调度。
 *
 * 台前调度真正运行在 GNOME 桌面会话里，入口在桌面控制中心；安卓侧这一页只做说明，
 * 不伪造一个无效开关。
 */
@Composable
internal fun LabsStageManagerPage(onBack: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
                .navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(top = linuxHubPageContentTopPadding(), bottom = 20.dp)
        ) {
            LinuxHubContentTopProbe()
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr(R.string.x11_stage_manager_title),
                            color = XText,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        tr(R.string.x11_stage_manager_notice),
                        color = XText,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                    Text(
                        tr(R.string.x11_note_title),
                        color = XText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        tr(R.string.x11_stage_manager_beta_body),
                        color = XText.copy(alpha = 0.62f),
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LabsIslandPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(IslandSettings.enabled(context)) }
    var promotionAllowed by remember { mutableStateOf(PublicIslandNotifier.canPostPromoted(context)) }
    var permissionNote by remember { mutableStateOf<String?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    fun refreshPromotionState() {
        promotionAllowed = PublicIslandNotifier.canPostPromoted(context)
        if (enabled && promotionAllowed) {
            permissionNote = null
            if (LinuxHubDesktopSession.status(context).running) {
                DesktopSessionService.start(context)
            }
            DesktopForegroundNotification.refresh(context)
        } else if (enabled && !promotionAllowed) {
            permissionNote = tr(R.string.x11_island_permission_note)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshPromotionState()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun apply() {
        IslandSettings.setEnabled(context, enabled)
        if (enabled) {
            promotionAllowed = PublicIslandNotifier.canPostPromoted(context)
            if (!promotionAllowed) {
                permissionNote = tr(R.string.x11_island_allow_note)
                PublicIslandNotifier.openPromotionSettings(context)
                return
            }
        } else {
            permissionNote = null
            DesktopForegroundNotification.refresh(context)
        }
        refreshPromotionState()
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
                .navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(top = linuxHubPageContentTopPadding(), bottom = 24.dp)
        ) {
            LinuxHubContentTopProbe()
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(24.dp),
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr(R.string.x11_island_title),
                            color = XText,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    LinuxHubPressable(
                        onClick = {
                            enabled = !enabled
                            apply()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        pressedScale = 0.97f,
                    ) {
                        GlassPane(
                            modifier = Modifier.fillMaxWidth(),
                            shape = continuousRoundedShape(18.dp),
                        ) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 15.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (enabled) tr(R.string.x11_island_disable) else tr(R.string.x11_island_enable),
                                    color = XText,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    if (enabled && !promotionAllowed) {
                        Spacer(Modifier.height(10.dp))
                        LinuxHubPressable(
                            onClick = {
                                PublicIslandNotifier.openPromotionSettings(context)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            pressedScale = 0.97f,
                        ) {
                            GlassPane(
                                modifier = Modifier.fillMaxWidth(),
                                shape = continuousRoundedShape(16.dp),
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        tr(R.string.x11_island_open_settings),
                                        color = XText,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                    permissionNote?.let { note ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            note,
                            color = XText.copy(alpha = 0.7f),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        tr(R.string.x11_island_description),
                        color = XText.copy(alpha = 0.62f),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LabsNativeApkPage(
    onBack: () -> Unit,
    onOpenPicker: () -> Unit,
) {
    val context = LocalContext.current
    var shizuku by remember { mutableStateOf(ShizukuBridge.state(context)) }
    var selectedCount by remember { mutableStateOf(AndroidAppsToDesktop.selected(context).size) }
    var note by remember { mutableStateOf<String?>(null) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
        ) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
                    .padding(top = linuxHubPageContentTopPadding())
            ) {
                LinuxHubContentTopProbe()
                SettingSection(tr(R.string.x11_section_shizuku))
                SettingGlassGroup {
                    NoteSetting("Shizuku", shizukuText(shizuku))
                    SettingDivider()
                    ActionSetting(
                        tr(R.string.x11_shizuku_action),
                        when (shizuku) {
                            ShizukuBridge.State.READY -> tr(R.string.x11_shizuku_authorized)
                            ShizukuBridge.State.NO_PERMISSION -> tr(R.string.x11_shizuku_request)
                            else -> tr(R.string.x11_action_refresh)
                        },
                    ) {
                        if (shizuku != ShizukuBridge.State.READY) {
                            ShizukuBridge.request()
                            note = tr(R.string.x11_shizuku_request_note)
                        }
                        shizuku = ShizukuBridge.state(context)
                    }
                }

                SettingSection(tr(R.string.x11_section_apps))
                SettingGlassGroup {
                    ActionSetting(
                        tr(R.string.x11_action_select_apps),
                        if (selectedCount > 0) tr(R.string.x11_selected_count, selectedCount) else tr(R.string.x11_not_selected),
                    ) { onOpenPicker() }
                    SettingDivider()
                    NoteSetting(
                        tr(R.string.x11_drawer_status),
                        if (selectedCount > 0) tr(R.string.x11_drawer_written) else tr(R.string.x11_drawer_not_written),
                    )
                }

                SettingSection(tr(R.string.x11_section_drawer))
                SettingGlassGroup {
                    NoteSetting(tr(R.string.x11_selected_label), tr(R.string.x11_apps_count, selectedCount))
                    SettingDivider()
                    ActionSetting(tr(R.string.x11_clear_drawer), tr(R.string.x11_remove_all)) {
                        AndroidAppsToDesktop.clear(context)
                        selectedCount = 0
                        note = tr(R.string.x11_drawer_cleared_note)
                    }
                }

                note?.let {
                    Spacer(Modifier.height(16.dp))
                    Text(it, color = XAccent, fontSize = 13.sp)
                }
                Spacer(Modifier.height(24.dp))
                Text(
                    tr(R.string.x11_native_apk_page_hint),
                    color = XText,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(112.dp))
            }
        }
    }
}

/**
 * 选择应用（第三级页面）。
 *
 * 搜索框和完整应用列表只在这里出现；主页面只保留 Shizuku、选择应用入口和抽屉控制。
 */
@Composable
internal fun LabsNativeApkPickerPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var selected by remember { mutableStateOf(AndroidAppsToDesktop.selected(context)) }
    var apps by remember { mutableStateOf<List<AndroidAppBridge.Entry>?>(null) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val scanApps: () -> Unit = {
        if (!busy) {
            busy = true
            error = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { AndroidAppBridge.list(context) }.getOrNull()
                }
                apps = result
                busy = false
                if (result == null) error = tr(R.string.x11_load_android_apps_failed)
            }
        }
    }

    val toggleApp: (AndroidAppBridge.Entry, Boolean) -> Unit = { entry, choose ->
        val flattened = entry.component.flattenToString()
        selected = AndroidAppsToDesktop.setSelected(context, flattened, choose)
        scope.launch {
            val result = withContext(Dispatchers.IO) { AndroidAppsToDesktop.sync(context) }
            error = result.error?.let { tr(R.string.x11_drawer_write_failed, it) }
        }
    }

    val clearSelection: () -> Unit = {
        AndroidAppsToDesktop.clear(context)
        selected = emptySet()
        error = null
    }

    LaunchedEffect(Unit) { scanApps() }

    val normalizedQuery = query.trim()
    val filteredApps = remember(apps, normalizedQuery) {
        val all = apps.orEmpty()
        if (normalizedQuery.isEmpty()) {
            all
        } else {
            all.filter { entry ->
                entry.label.contains(normalizedQuery, ignoreCase = true) ||
                    entry.packageName.contains(normalizedQuery, ignoreCase = true)
            }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
                .navigationBarsPadding().imePadding()
                .padding(top = linuxHubPageContentTopPadding())
        ) {
            GlassPane(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                shape = continuousRoundedShape(20.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                        singleLine = true,
                        textStyle = TextStyle(color = XText, fontSize = 15.sp),
                        cursorBrush = SolidColor(XAccent),
                        decorationBox = { innerTextField ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (query.isEmpty()) {
                                    Text(
                                        tr(R.string.x11_search_android_apps_hint),
                                        color = XText.copy(alpha = 0.42f),
                                        fontSize = 14.sp,
                                    )
                                }
                                innerTextField()
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    )
                    if (query.isNotEmpty()) {
                        LinuxHubPressable(
                            onClick = { query = "" },
                            modifier = Modifier.padding(start = 4.dp),
                            pressedScale = 0.94f,
                        ) {
                            Text(
                                tr(R.string.x11_action_clear),
                                color = XAccent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            GlassPane(
                modifier = Modifier.fillMaxWidth().weight(1f)
                    .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 12.dp),
                shape = continuousRoundedShape(26.dp),
            ) {
                Column(Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 6.dp)) {
                    val total = apps?.size ?: 0
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            when {
                                apps == null && busy -> tr(R.string.x11_loading_android_apps)
                                apps == null -> tr(R.string.x11_android_apps_not_loaded)
                                normalizedQuery.isNotEmpty() ->
                                    tr(R.string.x11_selected_and_found, selected.size, filteredApps.size)
                                else -> tr(R.string.x11_selected_and_total, selected.size, total)
                            },
                            color = XText.copy(alpha = 0.58f),
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected.isNotEmpty()) {
                            LinuxHubPressable(
                                onClick = clearSelection,
                                modifier = Modifier.padding(start = 4.dp),
                                pressedScale = 0.94f,
                            ) {
                                Text(
                                    tr(R.string.x11_action_clear_all),
                                    color = XAccent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                                )
                            }
                        }
                        LinuxHubPressable(
                            onClick = { if (!busy) scanApps() },
                            modifier = Modifier.padding(start = 4.dp),
                            pressedScale = 0.94f,
                        ) {
                            Text(
                                if (busy) tr(R.string.x11_loading_short) else tr(R.string.x11_action_refresh),
                                color = if (busy) XText.copy(alpha = 0.32f) else XAccent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                            )
                        }
                    }
                    error?.let {
                        Text(
                            it,
                            color = AppPalette.statusDanger,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }

                    val loaded = apps
                    when {
                        loaded == null -> {
                            Box(
                                Modifier.fillMaxWidth().weight(1f),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (busy) tr(R.string.x11_loading_android_apps) else tr(R.string.x11_android_apps_not_loaded_short),
                                    color = XText.copy(alpha = 0.48f),
                                    fontSize = 14.sp,
                                )
                            }
                        }
                        loaded.isEmpty() -> {
                            Box(
                                Modifier.fillMaxWidth().weight(1f),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    tr(R.string.x11_no_android_apps),
                                    color = XText.copy(alpha = 0.48f),
                                    fontSize = 14.sp,
                                )
                            }
                        }
                        filteredApps.isEmpty() -> {
                            Box(
                                Modifier.fillMaxWidth().weight(1f),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    tr(R.string.x11_no_matching_apps),
                                    color = XText.copy(alpha = 0.48f),
                                    fontSize = 14.sp,
                                )
                            }
                        }
                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                contentPadding = PaddingValues(
                                    start = 8.dp,
                                    end = 8.dp,
                                    top = 2.dp,
                                    bottom = 20.dp,
                                ),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(filteredApps) { entry ->
                                    val flattened = entry.component.flattenToString()
                                    val checked = flattened in selected
                                    val iconKey = flattened + "#" + entry.user.hashCode()
                                    val iconBitmap = remember(iconKey, entry.icon) {
                                        entry.icon?.let { drawable ->
                                            runCatching { drawable.toAppIconBitmap(128) }.getOrNull()
                                        }
                                    }
                                    LinuxHubPressable(
                                        onClick = { toggleApp(entry, !checked) },
                                        modifier = Modifier.fillMaxWidth(),
                                        pressedScale = 0.985f,
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .clip(continuousRoundedShape(16.dp))
                                                .background(
                                                    if (checked) {
                                                        XAccent.copy(alpha = 0.09f)
                                                    } else {
                                                        Color.Transparent
                                                    }
                                                )
                                                .padding(horizontal = 8.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Checkbox(
                                                checked = checked,
                                                onCheckedChange = null,
                                                colors = CheckboxDefaults.colors(
                                                    checkedColor = XAccent,
                                                    uncheckedColor = XText.copy(alpha = 0.32f),
                                                ),
                                            )
                                            if (iconBitmap != null) {
                                                Image(
                                                    bitmap = iconBitmap,
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.size(42.dp)
                                                        .clip(continuousRoundedShape(11.dp)),
                                                )
                                            } else {
                                                Box(
                                                    Modifier.size(42.dp)
                                                        .clip(continuousRoundedShape(11.dp))
                                                        .background(XAccent.copy(alpha = 0.10f)),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(
                                                        entry.label.take(1).uppercase(),
                                                        color = XAccent,
                                                        fontSize = 16.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                    )
                                                }
                                            }
                                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                                Text(
                                                    entry.label,
                                                    color = XText,
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Spacer(Modifier.height(2.dp))
                                                Text(
                                                    entry.packageName,
                                                    color = XText.copy(alpha = 0.50f),
                                                    fontSize = 11.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Drawable.toAppIconBitmap(size: Int): ImageBitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    setBounds(0, 0, size, size)
    draw(canvas)
    return bitmap.asImageBitmap()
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
internal fun SettingGlassGroup(content: @Composable () -> Unit) {
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(24.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            content()
        }
    }
}

@Composable
internal fun SettingDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .height(1.dp)
            .background(
                if (isMaterial3Ui) MaterialTheme.colorScheme.outlineVariant
                else AppleInk.copy(alpha = 0.08f)
            ),
    )
}

@Composable
internal fun SettingSection(title: String) {
    Spacer(Modifier.height(if (isMaterial3Ui) 18.dp else 20.dp))
    Text(
        text = title,
        color = if (isMaterial3Ui) MaterialTheme.colorScheme.primary else XAccent,
        fontSize = if (isMaterial3Ui) 14.sp else 19.sp,
        fontWeight = if (isMaterial3Ui) FontWeight.SemiBold else FontWeight.Normal,
        letterSpacing = if (isMaterial3Ui) 0.4.sp else 0.sp,
        modifier = if (isMaterial3Ui) Modifier.padding(horizontal = 4.dp) else Modifier,
    )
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
    if (isMaterial3Ui) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) {
                    checked = !checked
                    prefs.edit().putBoolean(key, checked).apply()
                }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                title,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = {
                    checked = it
                    prefs.edit().putBoolean(key, it).apply()
                },
            )
        }
        return
    }
    val press = rowPress(continuousRoundedShape(14.dp), scale = 1.012f, strength = GlassStyle.strength)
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
        Text(title, color = XText, fontSize = 15.sp, modifier = Modifier.weight(1f))
        CapsuleSwitch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = {
                checked = it
                prefs.edit().putBoolean(key, it).apply()
            },
        )
    }
}

/**
 * 胶囊开关：设置页的开启 / 关闭统一用它，替代原来的打勾 Checkbox。
 * 轨道是胶囊（关：半透明底色；开：强调色填充），白色圆形滑块左右滑动。
 */
@Composable
internal fun CapsuleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    if (isMaterial3Ui) {
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = modifier,
        )
        return
    }
    val fraction by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
        label = "capsule_switch_thumb",
    )
    val trackW = 48.dp
    val trackH = 28.dp
    val inset = 3.dp
    val thumb = trackH - inset * 2
    val travel = trackW - inset * 2 - thumb
    val trackColor = when {
        checked && enabled -> XAccent
        checked -> XAccent.copy(alpha = 0.35f)
        enabled -> XText.copy(alpha = 0.14f)
        else -> XText.copy(alpha = 0.08f)
    }
    Box(
        modifier = modifier
            .size(trackW, trackH)
            .clip(continuousRoundedShape(14.dp))
            .background(trackColor)
            .padding(inset),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = travel * fraction)
                .size(thumb)
                .clip(continuousRoundedShape(11.dp))
                .background(Color.White.copy(alpha = if (enabled) 1f else 0.7f)),
        )
    }
}

@Composable
private fun ChoiceSetting(
    title: String,
    key: String,
    choices: List<*>,
    prefs: android.content.SharedPreferences,
    onChanged: (String) -> Unit = {},
) {
    val options = choices.map { option ->
        if (option is Pair<*, *>) option.first.toString() to option.second.toString()
        else option.toString() to option.toString()
    }
    var value by remember(key) { mutableStateOf(prefs.getString(key, options.first().second) ?: options.first().second) }
    DisposableEffect(prefs, key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == key) value = prefs.getString(key, options.first().second) ?: options.first().second
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    if (isMaterial3Ui) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable {
                    val index = options.indexOfFirst { it.second == value }.coerceAtLeast(0)
                    value = options[(index + 1) % options.size].second
                    prefs.edit().putString(key, value).apply()
                }
                .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
            Text(
                options.firstOrNull { it.second == value }?.first ?: value,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }
    val press = rowPress(continuousRoundedShape(14.dp), scale = 1.012f, strength = GlassStyle.strength)
    Row(
        Modifier
            .fillMaxWidth()
            .then(press.modifier)
            .clickable(interactionSource = press.interaction, indication = null) {
                val index = options.indexOfFirst { it.second == value }.coerceAtLeast(0)
                value = options[(index + 1) % options.size].second
                prefs.edit().putString(key, value).apply()
                onChanged(value)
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
    GpuRenderMode.ZINK, GpuRenderMode.KGSL -> tr(R.string.x11_gpu_adreno)
    GpuRenderMode.PANVK -> "Mali · PanVK"
    GpuRenderMode.VIRGL -> "Mali · VirGL"
    GpuRenderMode.SOFTWARE -> tr(R.string.x11_gpu_software)
}

private fun gpuDriverStack(mode: GpuRenderMode): String = when (mode) {
    GpuRenderMode.ZINK -> "Zink → Turnip → KGSL"
    GpuRenderMode.KGSL -> tr(R.string.x11_gpu_stack_kgsl)
    GpuRenderMode.PANVK -> "Zink → PanVK → kbase"
    GpuRenderMode.VIRGL -> tr(R.string.x11_gpu_stack_virgl)
    GpuRenderMode.SOFTWARE -> tr(R.string.x11_gpu_stack_software)
}

private fun gpuPresentPath(mode: GpuRenderMode): String = when (mode) {
    GpuRenderMode.ZINK, GpuRenderMode.KGSL, GpuRenderMode.PANVK -> tr(R.string.x11_gpu_present_zero_copy)
    GpuRenderMode.VIRGL -> tr(R.string.x11_gpu_present_translated)
    GpuRenderMode.SOFTWARE -> tr(R.string.x11_gpu_present_software)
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
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)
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
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp)) {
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

/**
 * 实验室 · 独立应用模式 → 安卓直通（第三级页面）。
 *
 * 授权支持 Root 或 Shizuku；授权后启用，再进入 [LabsGuestAppPickerPage]
 * 勾选哪些 Linux 应用走安卓直通。只有被勾选的应用在独立窗口里运行时才接桥。
 */
@Composable
internal fun LabsAndroidBridgePage(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var shizuku by remember { mutableStateOf(ShizukuBridge.state(context)) }
    var rootOk by remember { mutableStateOf(AndroidBridgeAuth.rootState()) }
    var authMode by remember { mutableStateOf(AndroidBridgeSettings.authMode(context)) }
    var enabled by remember { mutableStateOf(AndroidBridgeSettings.enabled(context)) }
    var selected by remember { mutableStateOf(AndroidBridgeSettings.selected(context)) }
    var independent by remember { mutableStateOf(GuestGuiApps.selected(context)) }
    var apps by remember { mutableStateOf<List<GuestGuiApps.Entry>?>(null) }

    LaunchedEffect(Unit) {
        if (rootOk == null) {
            rootOk = withContext(Dispatchers.IO) { AndroidBridgeAuth.checkRoot() }
        }
        apps = withContext(Dispatchers.IO) {
            runCatching { GuestGuiApps.list(context) }.getOrNull()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                shizuku = ShizukuBridge.state(context)
                authMode = AndroidBridgeSettings.authMode(context)
                enabled = AndroidBridgeSettings.enabled(context)
                selected = AndroidBridgeSettings.selected(context)
                independent = GuestGuiApps.selected(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val rootAuthorized = rootOk == true
    val shizukuAuthorized = shizuku == ShizukuBridge.State.READY
    val authorized = if (authMode == AndroidBridgeSettings.AUTH_ROOT) rootAuthorized else shizukuAuthorized

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
        ) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
                    .padding(top = linuxHubPageContentTopPadding())
            ) {
                LinuxHubContentTopProbe()
                SettingSection(tr(R.string.x11_bridge_section_auth))
                SettingGlassGroup {
                    ActionSetting(
                        tr(R.string.x11_bridge_root_auth),
                        when {
                            rootOk == null -> tr(R.string.x11_bridge_checking)
                            rootOk == true && authMode == AndroidBridgeSettings.AUTH_ROOT -> tr(R.string.x11_bridge_authorized_selected)
                            rootOk == true -> tr(R.string.x11_bridge_authorized_tap)
                            else -> tr(R.string.x11_bridge_not_authorized_tap)
                        },
                    ) {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { AndroidBridgeAuth.checkRoot() }
                            rootOk = ok
                            if (ok) {
                                authMode = AndroidBridgeSettings.AUTH_ROOT
                                AndroidBridgeSettings.setAuthMode(context, authMode)
                            }
                        }
                    }
                    SettingDivider()
                    ActionSetting(
                        tr(R.string.x11_bridge_shizuku_auth),
                        when (shizuku) {
                            ShizukuBridge.State.READY ->
                                if (authMode == AndroidBridgeSettings.AUTH_SHIZUKU) tr(R.string.x11_bridge_authorized_selected)
                                else tr(R.string.x11_bridge_authorized_tap)
                            ShizukuBridge.State.NO_PERMISSION -> tr(R.string.x11_bridge_request_auth)
                            else -> shizukuText(shizuku)
                        },
                    ) {
                        if (shizuku == ShizukuBridge.State.READY) {
                            authMode = AndroidBridgeSettings.AUTH_SHIZUKU
                            AndroidBridgeSettings.setAuthMode(context, authMode)
                        } else {
                            ShizukuBridge.request()
                            shizuku = ShizukuBridge.state(context)
                        }
                    }
                }

                SettingSection(tr(R.string.x11_bridge_section_enable))
                SettingGlassGroup {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable(enabled = authorized) {
                                if (authorized) {
                                    enabled = !enabled
                                    AndroidBridgeSettings.setEnabled(context, enabled)
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                tr(R.string.x11_bridge_enable_title),
                                color = if (authorized) XText else XText.copy(alpha = 0.4f),
                                fontSize = 15.sp,
                            )
                            Text(
                                when {
                                    !authorized -> tr(R.string.x11_bridge_need_auth)
                                    enabled -> tr(R.string.x11_bridge_enabled)
                                    else -> tr(R.string.x11_bridge_disabled)
                                },
                                color = if (authorized) XAccent else XText.copy(alpha = 0.4f),
                                fontSize = 12.sp,
                            )
                        }
                        CapsuleSwitch(
                            checked = enabled && authorized,
                            enabled = authorized,
                            onCheckedChange = {
                                if (authorized) {
                                    enabled = it
                                    AndroidBridgeSettings.setEnabled(context, it)
                                }
                            },
                        )
                    }
                }

                SettingSection(tr(R.string.x11_bridge_section_select_apps))
                SettingGlassGroup {
                    val known = apps
                    val visible = known?.filter { it.source in independent }.orEmpty()
                    when {
                        independent.isEmpty() -> NoteSetting(tr(R.string.x11_apps_label), tr(R.string.x11_bridge_select_in_standalone))
                        known == null -> NoteSetting(tr(R.string.x11_apps_label), tr(R.string.x11_bridge_loading))
                        visible.isEmpty() -> NoteSetting(tr(R.string.x11_apps_label), tr(R.string.x11_bridge_standalone_empty))
                        else -> {
                            NoteSetting(tr(R.string.x11_selected_label), tr(R.string.x11_apps_count, selected.count { it in independent }))
                            visible.forEach { entry ->
                                SettingDivider()
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable {
                                            selected = AndroidBridgeSettings.setSelected(
                                                context, entry.source, entry.source !in selected,
                                            )
                                        }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = entry.source in selected,
                                        onCheckedChange = { choose ->
                                            selected = AndroidBridgeSettings.setSelected(
                                                context, entry.source, choose,
                                            )
                                        },
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = XAccent,
                                            uncheckedColor = XText.copy(alpha = 0.32f),
                                        ),
                                    )
                                    Column(Modifier.padding(start = 4.dp)) {
                                        Text(
                                            GuestGuiApps.displayName(context, entry),
                                            color = XText, fontSize = 15.sp,
                                        )
                                        Text(
                                            entry.source,
                                            color = XText.copy(alpha = 0.45f), fontSize = 11.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 实验室 · 独立应用模式（二级页面）。
 *
 * 对齐「原生 APK 应用」的分层：这里只保留入口和选项，完整应用列表与搜索
 * 全部放到三级页面 [LabsGuestAppPickerPage]。独立会话默认全屏、只显示所选
 * Linux 应用，不再露出桌面背景。
 */
@Composable
internal fun LabsGuestAppsPage(
    onBack: () -> Unit,
    onOpenPicker: () -> Unit,
    onOpenAndroidBridge: () -> Unit = {},
) {
    val context = LocalContext.current
    val prefs = remember { android.preference.PreferenceManager.getDefaultSharedPreferences(context) }
    var selected by remember { mutableStateOf(GuestGuiApps.selected(context)) }
    val selectedCount = selected.size
    val lifecycleOwner = LocalLifecycleOwner.current
    var bridgeAuthorized by remember { mutableStateOf(AndroidBridgeAuth.authorized(context)) }
    var bridgeEnabled by remember { mutableStateOf(AndroidBridgeSettings.enabled(context)) }
    var bridgeCount by remember { mutableStateOf(AndroidBridgeSettings.selected(context).size) }

    // 从三级选择页返回时，选择状态必须立即反映到本页；不能只在“清空”时刷新。
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                selected = GuestGuiApps.selected(context)
                bridgeAuthorized = AndroidBridgeAuth.authorized(context)
                bridgeEnabled = AndroidBridgeSettings.enabled(context)
                bridgeCount = AndroidBridgeSettings.selected(context).size
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        if (AndroidBridgeSettings.authMode(context) == AndroidBridgeSettings.AUTH_ROOT &&
            AndroidBridgeAuth.rootState() == null
        ) {
            withContext(Dispatchers.IO) { AndroidBridgeAuth.checkRoot() }
            bridgeAuthorized = AndroidBridgeAuth.authorized(context)
        }
    }

    LaunchedEffect(Unit) { migrateGuestLegacyPreferences(prefs) }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
        ) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
                    .padding(top = linuxHubPageContentTopPadding())
            ) {
                LinuxHubContentTopProbe()
                SettingSection(tr(R.string.x11_section_selected_apps))
                SettingGlassGroup {
                    NoteSetting(tr(R.string.x11_selected_label), tr(R.string.x11_apps_count, selectedCount))
                    if (selectedCount > 0) {
                        SettingDivider()
                        ActionSetting(tr(R.string.x11_clear_selected), tr(R.string.x11_remove_all)) {
                            GuestGuiApps.clearSelected(context)
                            selected = emptySet()
                        }
                    }
                    SettingDivider()
                    ActionSetting(
                        tr(R.string.x11_edit_selected_apps),
                        tr(R.string.x11_name_icon),
                    ) { onOpenPicker() }
                }

                SettingSection(tr(R.string.x11_guest_section_display))
                SettingGlassGroup {
                    // 与完整桌面共用同一套窗口偏好键，不另存一份 guest* 值。
                    SwitchSetting(tr(R.string.x11_fullscreen), "fullscreen", true, prefs)
                    SettingDivider()
                    ChoiceSetting(
                        tr(R.string.x11_orientation),
                        "forceOrientation",
                        listOf(tr(R.string.x11_orientation_landscape) to "landscape", tr(R.string.x11_orientation_portrait) to "portrait"),
                        prefs,
                    )
                    SettingDivider()
                    SwitchSetting(tr(R.string.x11_hide_cutout), "hideCutout", true, prefs)
                    SettingDivider()
                    SwitchSetting(tr(R.string.x11_keep_screen_on), "keepScreenOn", true, prefs)
                }

                SettingSection(tr(R.string.x11_section_mouse))
                SettingGlassGroup {
                    ChoiceSetting(
                        tr(R.string.x11_mouse_mode),
                        com.doro.terminal.shell.wd.WdSettings.GUEST_TOUCH_MODE,
                        listOf(tr(R.string.x11_touchpad_alt) to "1", tr(R.string.x11_emulated_touch) to "2", tr(R.string.x11_direct_touch) to "3"),
                        prefs,
                    )
                    SettingDivider()
                    SwitchSetting(tr(R.string.x11_natural_scroll), "naturalScroll", true, prefs)
                }

                SettingSection(tr(R.string.x11_guest_section_keyboard))
                SettingGlassGroup {
                    // 与完整桌面同一个键：外接硬键盘先给 Android 系统输入法（默认开）。
                    SwitchSetting(tr(R.string.x11_hardware_kbd_use_ime), "hardwareKbdUseIme", true, prefs)
                }

                SettingSection(tr(R.string.x11_section_android_bridge))
                SettingGlassGroup {
                    ActionSetting(
                        tr(R.string.x11_android_bridge),
                        when {
                            bridgeEnabled && bridgeCount > 0 -> tr(R.string.x11_bridge_enabled_count, bridgeCount)
                            !bridgeAuthorized -> tr(R.string.x11_bridge_requires_auth)
                            bridgeEnabled -> tr(R.string.x11_bridge_enabled_no_apps)
                            else -> tr(R.string.x11_bridge_disabled)
                        },
                    ) { onOpenAndroidBridge() }
                }

                Spacer(Modifier.height(26.dp))
                LinuxHubPressable(
                    onClick = { onOpenPicker() },
                    modifier = Modifier.fillMaxWidth(),
                    pressedScale = 0.97f,
                ) {
                    GlassPane(
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        shape = continuousRoundedShape(16.dp),
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                tr(R.string.x11_action_select_apps),
                                color = XAccent,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(112.dp))
            }
        }
    }
}

/**
 * 选择 Linux 应用（第三级页面）。
 *
 * 搜索、完整应用列表、真实图标、多选、编辑名称/图标和固定到安卓桌面都只在这里。
 */
@Composable
internal fun LabsGuestAppPickerPage(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var apps by remember { mutableStateOf<List<GuestGuiApps.Entry>?>(null) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(GuestGuiApps.selected(context)) }
    var pickerVersion by remember { mutableStateOf(0) }
    val pickerLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(pickerLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                selected = GuestGuiApps.selected(context)
            }
        }
        pickerLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { pickerLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var pinning by remember { mutableStateOf<String?>(null) }
    var pinNote by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<GuestGuiApps.Entry?>(null) }
    var editName by remember { mutableStateOf("") }
    var editIcon by remember { mutableStateOf<String?>(null) }
    var editVersion by remember { mutableStateOf(0) }

    val iconPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = editing ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.filesDir, "guest-app-icons").apply { mkdirs() }
                    val out = File(dir, "${GuestAppShortcuts.id(target)}-${System.currentTimeMillis()}.img")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    } ?: error(tr(R.string.x11_read_image_failed))
                    GuestGuiApps.setCustomIcon(context, target, out)
                    out.absolutePath
                }.getOrNull()
            }
            if (saved != null) editIcon = saved
            editVersion++
        }
    }

    val scan: () -> Unit = {
        if (!busy) {
            busy = true
            error = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { GuestGuiApps.list(context) }.getOrNull()
                }
                apps = result
                busy = false
                if (result == null) error = tr(R.string.x11_load_linux_apps_failed)
            }
        }
    }
    LaunchedEffect(Unit) { scan() }
    LaunchedEffect(editVersion) { apps = apps?.toList() }

    BackHandler {
        if (editing != null) editing = null else onBack()
    }

    val normalized = query.trim()
    val filtered = remember(apps, normalized, editVersion) {
        val all = apps.orEmpty()
        if (normalized.isEmpty()) all
        else all.filter {
            val display = GuestGuiApps.displayName(context, it)
            display.contains(normalized, ignoreCase = true) ||
                it.name.contains(normalized, ignoreCase = true) ||
                it.source.contains(normalized, ignoreCase = true) ||
                it.exec.contains(normalized, ignoreCase = true)
        }
    }

    val toggleEntry: (GuestGuiApps.Entry, Boolean) -> Unit = { entry, choose ->
        GuestGuiApps.setSelected(context, entry, choose)
        selected = GuestGuiApps.selected(context)
        // 取消独立应用时，同时取消它的安卓直通，避免留下看不见的旧勾选。
        if (!choose) {
            AndroidBridgeSettings.setSelected(context, entry.source, false)
        }
    }

    val pinEntry: (GuestGuiApps.Entry) -> Unit = { entry ->
        if (pinning == null) {
            pinning = entry.source
            pinNote = null
            scope.launch {
                val displayName = GuestGuiApps.displayName(context, entry)
                val icon = withContext(Dispatchers.IO) {
                    val raster: (File, File) -> Boolean = { svg, out ->
                        runCatching {
                            val paths = ContainerPaths(context)
                            val guestSvg = "/" + svg.relativeTo(paths.rootfsDir).path
                            val guestOut = "/tmp/linuxhub-icon-${GuestAppShortcuts.id(entry)}.png"
                            val hostOut = File(paths.rootfsDir, guestOut.trimStart('/'))
                            val manager = LinuxContainerManager(context.applicationContext)
                            val rsvg = manager.executeContainerCommand(
                                "command -v rsvg-convert >/dev/null 2>&1 && " +
                                    "rsvg-convert -w 192 -h 192 '$guestSvg' -o '$guestOut'",
                                timeoutMs = 20_000,
                            )
                            var ok = rsvg.exitCode == 0 && hostOut.isFile && hostOut.length() > 0
                            if (!ok) {
                                val gdk = manager.executeContainerCommand(
                                    "gdk-pixbuf-thumbnailer -s 192 '$guestSvg' '$guestOut'",
                                    timeoutMs = 20_000,
                                )
                                ok = gdk.exitCode == 0 && hostOut.isFile && hostOut.length() > 0
                            }
                            if (!ok) return@runCatching false
                            hostOut.copyTo(out, overwrite = true)
                            true
                        }.getOrDefault(false)
                    }
                    GuestAppShortcuts.prepareIcon(context, entry, raster)
                }
                val pin = withContext(Dispatchers.Main) {
                    GuestAppShortcuts.requestPin(context, entry, icon)
                }
                pinning = null
                pinNote = buildString {
                    append(tr(R.string.x11_pin_note, displayName, pin.message))
                    if (icon == null) append(tr(R.string.x11_pin_no_icon_suffix))
                }
            }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.fillMaxSize().widthIn(max = 720.dp)
        ) {
            if (editing != null) {
                val target = editing!!
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(start = 24.dp, end = 24.dp, bottom = 130.dp)
                        .padding(top = linuxHubPageContentTopPadding())
                ) {
                    LinuxHubContentTopProbe()
                    SettingSection(tr(R.string.x11_section_display_name))
                    GlassPane(
                        modifier = Modifier.fillMaxWidth(),
                        shape = continuousRoundedShape(18.dp),
                    ) {
                        BasicTextField(
                            value = editName,
                            onValueChange = { editName = it.take(80) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            singleLine = true,
                            textStyle = TextStyle(color = XText, fontSize = 16.sp),
                            cursorBrush = SolidColor(XAccent),
                            decorationBox = { inner ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (editName.isEmpty()) Text(
                                        GuestGuiApps.displayName(context, target),
                                        color = XText.copy(alpha = 0.42f), fontSize = 15.sp,
                                    )
                                    inner()
                                }
                            },
                        )
                    }

                    SettingSection(tr(R.string.x11_section_icon))
                    SettingGlassGroup {
                        ActionSetting(tr(R.string.x11_custom_icon), if (editIcon != null) tr(R.string.x11_selected_label) else tr(R.string.x11_choose_image)) {
                            iconPicker.launch("image/*")
                        }
                        if (editIcon != null) {
                            SettingDivider()
                            ActionSetting(tr(R.string.x11_remove_custom_icon), tr(R.string.x11_restore_original_icon)) {
                                GuestGuiApps.setCustomIcon(context, target, null)
                                editIcon = null
                                editVersion++
                            }
                        }
                        SettingDivider()
                        ActionSetting(tr(R.string.x11_restore_defaults), tr(R.string.x11_name_and_icon)) {
                            GuestGuiApps.clearCustomization(context, target)
                            editName = ""
                            editIcon = null
                            editVersion++
                        }
                    }

                    Spacer(Modifier.height(24.dp))
                    LinuxHubPressable(
                        onClick = {
                            GuestGuiApps.setDisplayName(context, target, editName.ifBlank { null })
                            editVersion++
                            editing = null
                            pinNote = tr(R.string.x11_saved_note, GuestGuiApps.displayName(context, target))
                        },
                        modifier = Modifier.fillMaxWidth(),
                        pressedScale = 0.97f,
                    ) {
                        GlassPane(
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = continuousRoundedShape(16.dp),
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(tr(R.string.x11_action_save), color = XAccent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    Spacer(Modifier.height(112.dp))
                }
            } else {
                Column(
                    Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp)
                        .padding(top = linuxHubPageContentTopPadding())
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            tr(R.string.x11_selected_count, selected.size),
                            color = XText, fontSize = 13.sp,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        Row {
                            LinuxHubPressable(
                                onClick = {
                                    GuestGuiApps.clearSelected(context)
                                    AndroidBridgeSettings.clearSelected(context)
                                    selected = emptySet()
                                },
                                pressedScale = 0.94f,
                            ) {
                                Text(
                                    tr(R.string.x11_action_clear_all), color = XAccent, fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                            LinuxHubPressable(onClick = { scan() }, pressedScale = 0.94f) {
                                Text(
                                    if (busy) tr(R.string.x11_loading_short) else tr(R.string.x11_action_refresh),
                                    color = XAccent, fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    GlassPane(
                        modifier = Modifier.fillMaxWidth(),
                        shape = continuousRoundedShape(18.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                                singleLine = true,
                                textStyle = TextStyle(color = XText, fontSize = 15.sp),
                                cursorBrush = SolidColor(XAccent),
                                decorationBox = { inner ->
                                    Box(contentAlignment = Alignment.CenterStart) {
                                        if (query.isEmpty()) Text(
                                            tr(R.string.x11_search_linux_apps_hint),
                                            color = XText.copy(alpha = 0.42f), fontSize = 14.sp,
                                        )
                                        inner()
                                    }
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                            )
                            if (query.isNotEmpty()) {
                                LinuxHubPressable(onClick = { query = "" }, pressedScale = 0.94f) {
                                    Text(
                                        tr(R.string.x11_action_clear), color = XAccent, fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                    error?.let {
                        Text(it, color = AppPalette.statusDanger, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                    }
                    pinNote?.let {
                        Text(it, color = XAccent, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                    }

                    when {
                        apps == null -> NoteSetting(tr(R.string.x11_apps_label), if (busy) tr(R.string.x11_loading_linux_apps) else tr(R.string.x11_not_loaded))
                        apps?.isEmpty() == true -> NoteSetting(tr(R.string.x11_apps_label), tr(R.string.x11_no_linux_apps))
                        filtered.isEmpty() -> NoteSetting(tr(R.string.x11_search_label), tr(R.string.x11_no_matching_linux_apps))
                        else -> LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(top = 8.dp, bottom = 120.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(filtered, key = { it.source }) { entry ->
                                val checked = entry.source in selected
                                val displayName = GuestGuiApps.displayName(context, entry)
                                val pinningThis = pinning == entry.source
                                var icon by remember(entry.source, editVersion) {
                                    mutableStateOf<ImageBitmap?>(null)
                                }
                                LaunchedEffect(entry.source, editVersion) {
                                    icon = withContext(Dispatchers.IO) {
                                        GuestGuiApps.iconBitmap(context, entry, 96)?.asImageBitmap()
                                    }
                                }
                                GlassPane(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = continuousRoundedShape(20.dp),
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                        LinuxHubPressable(
                                            onClick = { toggleEntry(entry, !checked) },
                                            modifier = Modifier.fillMaxWidth(),
                                            pressedScale = 0.985f,
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth()
                                                    .clip(continuousRoundedShape(16.dp))
                                                    .background(
                                                        if (checked) XAccent.copy(alpha = 0.09f)
                                                        else Color.Transparent
                                                    )
                                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Checkbox(
                                                    checked = checked,
                                                    onCheckedChange = null,
                                                    colors = CheckboxDefaults.colors(
                                                        checkedColor = XAccent,
                                                        uncheckedColor = XText.copy(alpha = 0.32f),
                                                    ),
                                                )
                                                if (icon != null) {
                                                    Image(
                                                        bitmap = icon!!,
                                                        contentDescription = null,
                                                        contentScale = ContentScale.Fit,
                                                        modifier = Modifier.size(44.dp)
                                                            .clip(continuousRoundedShape(12.dp)),
                                                    )
                                                } else {
                                                    Box(
                                                        Modifier.size(44.dp)
                                                            .clip(continuousRoundedShape(12.dp))
                                                            .background(XAccent.copy(alpha = 0.10f)),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            displayName.take(1).uppercase(),
                                                            color = XAccent, fontSize = 17.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                        )
                                                    }
                                                }
                                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                                    Text(
                                                        displayName, color = XText, fontSize = 16.sp,
                                                        fontWeight = FontWeight.Medium, maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        entry.source, color = XText.copy(alpha = 0.48f),
                                                        fontSize = 12.sp, maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                if (checked) {
                                                    LinuxHubPressable(
                                                        onClick = {
                                                            editing = entry
                                                            editName = GuestGuiApps.displayName(context, entry)
                                                                .takeIf { it != entry.name }.orEmpty()
                                                            editIcon = GuestGuiApps.customIconPath(context, entry)
                                                        },
                                                        pressedScale = 0.94f,
                                                    ) {
                                                        Text(
                                                            tr(R.string.x11_action_edit), color = XAccent, fontSize = 13.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                                        )
                                                    }
                                                }
                                                LinuxHubPressable(
                                                    onClick = { pinEntry(entry) },
                                                    pressedScale = 0.94f,
                                                ) {
                                                    Text(
                                                        if (pinningThis) tr(R.string.x11_action_processing) else tr(R.string.x11_action_pin),
                                                        color = XAccent, fontSize = 13.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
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
    // 开场动画必须完整播完才允许撤掉加载页，防止桌面首帧提前回来时画面突然消失。
    var bootSequenceDone by remember { mutableStateOf(initialDesktopStatus.firstFrameReady) }
    var serverReady by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val desktopScope = rememberCoroutineScope()
    val desktopLaunchGuard = remember { AtomicBoolean(false) }

    // 双指捏合呼出的功能键条。默认收起；捏合一次开、再捏一次关，键条本身不抢焦点。
    var keyBarVisible by remember { mutableStateOf(false) }
    var keyBarShift by remember { mutableStateOf(false) }
    var keyBarCtrl by remember { mutableStateOf(false) }
    var keyBarAlt by remember { mutableStateOf(false) }
    var keyBarRuntime by remember { mutableStateOf<com.doro.terminal.shell.wd.WdRuntime?>(null) }
    // 修饰键锁存在 WdModLocks 里（键条、输入法、硬件键盘三条路共享同一份状态），
    // keyBarShift 等只是给 UI 画选中态用的镜像。
    val sendDesktopKey: (Int) -> Unit = { code ->
        keyBarRuntime?.let { wd ->
            DesktopKeys.sequence(
                code,
                com.doro.terminal.shell.wd.WdModLocks.shift,
                com.doro.terminal.shell.wd.WdModLocks.ctrl,
                com.doro.terminal.shell.wd.WdModLocks.alt,
            ).let { strokes ->
                // 同毫秒连发（down/up 同批）会被 guest 当一批吞掉 —— 软键盘回车就是这个坑。
                // 这里逐条错开 15ms，既让回车/方向键稳，也让修饰键（Ctrl+← 等）真正生效。
                val handler = android.os.Handler(android.os.Looper.getMainLooper())
                strokes.forEachIndexed { index, stroke ->
                    handler.postDelayed({
                        WdKeyInput.send(
                            wd,
                            android.view.KeyEvent(
                                if (stroke.pressed) android.view.KeyEvent.ACTION_DOWN
                                else android.view.KeyEvent.ACTION_UP,
                                stroke.keyCode,
                            ),
                        )
                    }, index * 15L)
                }
            }
            // 组合键发完即弹起锁（与输入法路径共用同一份状态），并把键条高亮同步回去。
            com.doro.terminal.shell.wd.WdModLocks.clear()
        }
    }

    DisposableEffect(Unit) {
        com.doro.terminal.shell.wd.WdModLocks.onChanged = {
            keyBarShift = com.doro.terminal.shell.wd.WdModLocks.shift
            keyBarCtrl = com.doro.terminal.shell.wd.WdModLocks.ctrl
            keyBarAlt = com.doro.terminal.shell.wd.WdModLocks.alt
        }
        onDispose { com.doro.terminal.shell.wd.WdModLocks.onChanged = null }
    }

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
                    error = failure.message ?: tr(R.string.x11_desktop_start_failed)
                }
            }
        }
    }

    val showPhoneKeyboard: () -> Unit = {
        lorieView?.let { view ->
            // WD 画布走挂进窗口的 1x1 锚点；X11 LorieView 自己具备 InputConnection。
            if (!com.doro.terminal.shell.wd.WdIme.showForHost(view)) {
                view.requestFocus()
                context.getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    // 第一次返回只拦截；2 秒内再按一次才执行设置里的动作，避免误触直接叫出键盘或离开桌面。
    val lastDesktopBackAt = remember { mutableLongStateOf(0L) }
    val handleDesktopBack: () -> Unit = {
        val now = SystemClock.elapsedRealtime()
        val previous = lastDesktopBackAt.longValue
        val withinDoubleBackWindow = previous != 0L && now >= previous && now - previous <= 2_000L
        if (!withinDoubleBackWindow) {
            lastDesktopBackAt.longValue = now
        } else {
            lastDesktopBackAt.longValue = 0L
            when (prefs.getString("desktopBackAction", "keyboard")) {
                "home" -> onBack()
                else -> showPhoneKeyboard()
            }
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
            // 设置里不再提供「全屏」开关：桌面固定全屏沉浸，避免隐藏开关残留 false 导致系统栏常驻。
            val fullscreen = true
            if (window != null) {
                WindowCompat.setDecorFitsSystemWindows(window, !fullscreen)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    if (fullscreen) hide(WindowInsetsCompat.Type.systemBars())
                    else show(WindowInsetsCompat.Type.systemBars())
                }
            }
            // 只有横/竖两档。历史遗留的 "auto" 或任何未知值都按横屏处理 ——
            // SCREEN_ORIENTATION_UNSPECIFIED 在 WD 路径上会随系统转屏，桌面直接死。
            when (prefs.getString("forceOrientation", "landscape")) {
                "portrait" -> activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else -> activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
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
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    show(WindowInsetsCompat.Type.systemBars())
                    isAppearanceLightStatusBars = !AppPalette.isDark
                    isAppearanceLightNavigationBars = !AppPalette.isDark
                }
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
            error != null -> Box(
                Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                FailurePanel(
                    report = failureReportFrom(error, fallbackHeadline = tr(R.string.x11_desktop_failure_headline)),
                    onRetry = {
                        error = null
                        desktopLaunchGuard.set(false)
                        launchDesktopSession()
                    },
                    onBack = onBack,
                )
            }
            // 桌面还没就绪时不创建桌面视图；加载动画由外层单独叠在上面，
            // 这样 serverReady 翻转时视频不会重建或重播。
            !serverReady -> Unit
            !desktopFrameReady && transport.backend != com.doro.terminal.shell.wd.WdRuntime.BACKEND -> Unit
            else -> androidx.compose.foundation.layout.Box(
                modifier = Modifier.fillMaxSize().background(Color.Black),
            ) {
                // SurfaceView 永远铺满 Compose 这一层，摆放由 WdDesktopLayout 用
                // onLayout 拿到的真实宽高决定（不碰 Compose 约束）：
                //   · 宿主 AHB 路径：View 全屏，黑边由 native 视口在画布里刷出来；
                //   · direct 路径：View 摆成等比视口矩形（黑边是容器底色）。
                // 208 的 660/-660 错位就是拿旧的竖屏 Compose 约束去算尺寸+居中。
                AndroidView(
                factory = { ctx ->
                    val container = com.java.myapplication.WdDesktopLayout(ctx).apply {
                        childRectProvider = { w, h ->
                            val wd = runtime as? com.doro.terminal.shell.wd.WdRuntime
                            if (wd == null || wd.isHostPresent) {
                                null
                            } else {
                                val (dw, dh) = com.doro.terminal.shell.wd.WdGeometry.desktopSize(prefs, w, h)
                                com.doro.terminal.shell.wd.WdGeometry.viewportRect(prefs, w, h, dw, dh)
                            }
                        }
                    }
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
                                val hostActivity = requireNotNull(activity) { tr(R.string.x11_host_required) }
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
                                                // 首次 layout 时还不知道是 host-AHB 还是 direct
                                                // （attach 之后才定），按真实模式再排一次。
                                                container.post { container.requestLayout() }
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
                                            keyBarRuntime = wd
                                            val input = com.doro.terminal.shell.wd.WdTouchInput(
                                                wd, view, prefs,
                                                onPinch = { keyBarVisible = !keyBarVisible },
                                                onTextInputTap = {
                                                    // 原生行为：直接触摸模式下点输入框，等 Wayland 客户端完成
                                                    // focus-in、GNOME 扩展把 text-input.state 写成 1 后再弹
                                                    // 系统输入法。点空白处不会拿到文本焦点，因此不会弹键盘。
                                                    // 两次检查覆盖 120ms 轮询写文件的最坏延迟。
                                                    if (prefs.getBoolean("experimentalTapInputKeyboard", true)) {
                                                        val hostView = view
                                                        val ctx = hostView.context
                                                        var shown = false
                                                        val tryShow = {
                                                            if (!shown && hostView.isAttachedToWindow &&
                                                                com.doro.terminal.shell.linux.SystemControlBridge
                                                                    .isTextInputFocused(ctx) &&
                                                                !com.doro.terminal.shell.wd.WdIme.imeVisible()
                                                            ) {
                                                                shown = true
                                                                showPhoneKeyboard()
                                                            }
                                                        }
                                                        hostView.postDelayed({ tryShow() }, 140L)
                                                        hostView.postDelayed({ tryShow() }, 380L)
                                                    }
                                                },
                                            )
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
                                // 画布刚抢过焦点：把 WdIme 锚点焦点拿回来（硬键盘走外部输入法）。
                                com.doro.terminal.shell.wd.WdIme.armForHardwareIme()
                            }.onFailure {
                                transport.markInputControllerReady(false)
                                error = it.message ?: tr(R.string.x11_desktop_bind_failed)
                            }
                        }
                        container.addDesktopView(view)
                    }
                    container
                },
                modifier = Modifier.fillMaxSize(),
            )
            }
        }
        // 打开桌面后的横屏加载页：视频播一遍 → 图标缩小上移 → 进度圈 + Ubuntu 标识，
        // 直到 GNOME 首帧真正出来才撤掉。放在 when 外面，切换阶段不会重建重播。
        if (error == null && !(desktopFrameReady && bootSequenceDone)) {
            DesktopBootSplash(
                modifier = Modifier.fillMaxSize(),
                onSequenceComplete = { bootSequenceDone = true },
            )
        }
        if (keyBarVisible) {
            // 底部居中、wrap content（一窄条，不占满整宽）。
            // `imePadding()` 必须在 `padding(bottom=…)` **之前**：先抬到键盘上沿，
            // 再留 8dp 呼吸位。之前完全没有 IME inset，键盘弹起来就把整条压在下面。
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .imePadding()
                    .padding(bottom = 8.dp),
            ) {
                DesktopKeyBar(
                    shiftLocked = keyBarShift,
                    ctrlLocked = keyBarCtrl,
                    altLocked = keyBarAlt,
                    onShiftChanged = {
                        keyBarShift = it
                        com.doro.terminal.shell.wd.WdModLocks.shift = it
                    },
                    onCtrlChanged = {
                        android.util.Log.i("LinuxHubLocks", "键条点击 Ctrl -> $it")
                        keyBarCtrl = it
                        com.doro.terminal.shell.wd.WdModLocks.ctrl = it
                    },
                    onAltChanged = {
                        keyBarAlt = it
                        com.doro.terminal.shell.wd.WdModLocks.alt = it
                    },
                    onKey = sendDesktopKey,
                    onShowKeyboard = { showPhoneKeyboard() },
                    onClose = {
                        keyBarVisible = false
                        // 收条必须清锁：否则 Shift/Ctrl/Alt 会粘在后面的输入上。
                        com.doro.terminal.shell.wd.WdModLocks.clear()
                        keyBarShift = false
                        keyBarCtrl = false
                        keyBarAlt = false
                    },
                )
            }
        }
    }
}
