package com.java.myapplication

import android.Manifest
import android.content.Context
import android.content.Intent
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Rational
import android.view.KeyEvent
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationManagerCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
// X11 remains embedded in the Compose desktop page.

import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.doro.terminal.shell.R
import com.doro.terminal.shell.L10n
import com.doro.terminal.shell.tr
import com.doro.terminal.shell.desktop.DesktopForegroundNotification
import com.doro.terminal.shell.desktop.DesktopSessionService
import com.doro.terminal.shell.linux.ContainerAssetUpdateResult
import com.doro.terminal.shell.apps.GuestGuiApps
import com.doro.terminal.shell.linux.GpuProfile
import com.doro.terminal.shell.linux.HuskBridgeController
import com.doro.terminal.shell.linux.InitializationProgress
import com.doro.terminal.shell.linux.InstallComponent
import com.doro.terminal.shell.linux.InstallationTaskProgress
import com.doro.terminal.shell.linux.InstallationTaskStatus
import com.doro.terminal.shell.linux.LinuxAccount
import com.doro.terminal.shell.linux.HuskPreflight
import com.doro.terminal.shell.linux.LinuxContainerManager
import com.doro.terminal.shell.linux.LinuxProcessSession
import com.doro.terminal.shell.linux.SetupCatalog
import com.doro.terminal.shell.linux.TerminalLaunchSpec
import com.doro.terminal.shell.x11.LorieX11Runtime
import com.doro.terminal.shell.x11.X11RuntimeManager

import com.java.myapplication.ui.theme.MyApplicationTheme
import com.termux.x11.LorieView
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
// No external X11 activity launch dependencies.

private val Accent: Color get() = AppleInk
private val PageBackground: Color get() = AppleCanvas
private val MainText: Color get() = AppleInk

private enum class SetupPage { PERMISSIONS, WELCOME, ENV_CHECK, ACCOUNT, INSTALLING, COMPLETE, UPDATE_COMPLETE, HOME, TERMINAL, SETTINGS, APPEARANCE, APPEARANCE_CROP, ABOUT, FILE_TRANSFER, LOCAL_DESKTOP, USB_DESKTOP, LAN_DESKTOP, REPAIR, LABS, LAB_NATIVE_APPS, LAB_NATIVE_APP_PICKER, LAB_GUEST_APPS, LAB_GUEST_APP_PICKER, LAB_ANDROID_BRIDGE, LAB_STAGE_MANAGER, LAB_ISLAND, LAB_TAP_KEYBOARD, LAB_CHROMIUM_GPU }

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(L10n.wrap(newBase))
    }

    private lateinit var containerManager: LinuxContainerManager
    private val desktopRequestToken = mutableIntStateOf(0)
    private val containerAssetUpdate = mutableStateOf<ContainerAssetUpdateResult?>(null)
    @Volatile private var desktopVisible = false
    @Volatile private var pipEnabled = false
    @Volatile private var desktopInPictureInPicture = false
    @Volatile private var desktopInMultiWindow = false

    @Volatile private var desktopBackAction: (() -> Unit)? = null

    fun setDesktopBackAction(action: (() -> Unit)?) {
        desktopBackAction = action
    }

    /**
     * 键盘最外层拦截。
     *
     * 只挂 Activity.dispatchKeyEvent / View.OnKeyListener 都不够：ColorOS 上实测
     * ACTION_DOWN 根本到不了这里（只有 UP 到），按键就永远发不出去。所以包一层
     * Window.Callback —— 它是 DecorView 分发键事件的第一站，先于 Compose 与 View 层级。
     * 语义仍与上游一致（MainActivity.java:205 的 lorieView OnKeyListener）。
     */
    private fun installKeyCallback() {
        val base = window.callback
        window.callback = object : android.view.Window.Callback by base {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                Log.i("LinuxHubWD", "winKey code=${event.keyCode} action=${event.action} visible=$desktopVisible")
                return handleWdKey(event) || base.dispatchKeyEvent(event)
            }
        }
    }

    private fun handleWdKey(event: KeyEvent): Boolean {
        // 上游 Anland：鼠标右键/侧键常被 ROM 合成成 KEYCODE_BACK，必须吞掉。
        // 鼠标按键本身已经走 MotionEvent（BUTTON_SECONDARY/BACK → BTN_RIGHT/SIDE），
        // 这里再当返回键处理就会退出桌面，桌面没显示时甚至会直接 finish 整个应用。
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            com.doro.terminal.shell.wd.WdKeyRouter.isMouseKeyEvent(event)
        ) {
            Log.i("LinuxHubWD", "swallow mouse KEYCODE_BACK source=${event.source}")
            return true
        }
        if (desktopVisible && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                desktopBackAction?.invoke()
            }
            return true
        }
        if (desktopVisible &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_MUTE &&
            (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)
        ) {
            if (com.doro.terminal.shell.wd.WdKeyRouter.sink?.invoke(event) == true) return true
        }
        return false
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        com.doro.terminal.shell.linux.SystemControlBridge.detachActivity(this)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(GuestAppActivity.EXTRA_GUEST_APP)?.let { source ->
            GuestAppActivity.launch(this, source)
            finish()
            return
        }
        if (intent.getBooleanExtra(DiagnosticsActivity.EXTRA_START_DESKTOP, false) ||
            intent.getBooleanExtra(DesktopForegroundNotification.EXTRA_OPEN_DESKTOP, false)
        ) {
            desktopRequestToken.intValue += 1
        }
    }

    fun updateDesktopWindowState(visible: Boolean, allowPip: Boolean) {
        com.doro.terminal.shell.linux.SystemControlBridge.updateDesktopVisibility(this, visible)
        com.doro.terminal.shell.wd.WdKeyRouter.desktopVisible = visible
        val visibilityChanged = desktopVisible != visible
        desktopVisible = visible
        pipEnabled = allowPip
        if (visibilityChanged) {
            if (!visible) com.doro.terminal.shell.wd.WdIme.cancelComposing("desktop-hidden")
            if (!visible) com.doro.terminal.shell.wd.WdKeyRouter.releaseForwardedKeys()
            // 硬键盘走外部输入法：桌面可见就 arm 锚点（会话常驻），离开桌面就放下。
            if (visible) com.doro.terminal.shell.wd.WdIme.armForHardwareIme()
            else com.doro.terminal.shell.wd.WdIme.disarmForHardwareIme()
            desktopRuntime()?.setVisibleSurfaceActive(visible, this)
            applyPreferredRefreshRate(visible)
        }
        // AccessibilityService 通常先于桌面启动连接；当时 desktopVisible=false，
        // FLAG_REQUEST_FILTER_KEY_EVENTS 不会开启。状态变化后必须重新评估过滤位。
        com.doro.terminal.shell.wd.KeyInterceptor.recheck()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val builder = PictureInPictureParams.Builder().setAspectRatio(currentPictureInPictureRatio())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder
                    .setAutoEnterEnabled(visible && allowPip)
                    .setSeamlessResizeEnabled(true)
            }
            setPictureInPictureParams(builder.build())
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (desktopVisible && pipEnabled && Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S) {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(currentPictureInPictureRatio()).build())
        }
    }

    private fun currentPictureInPictureRatio(): Rational {
        val (width, height) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
        }
        val longSide = maxOf(width, height).coerceAtLeast(1)
        val shortSide = minOf(width, height).coerceAtLeast(1)
        val divisor = gcd(longSide, shortSide)
        return Rational(longSide / divisor, shortSide / divisor)
    }

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        desktopInPictureInPicture = isInPictureInPictureMode
        updateDesktopFloatingMode()
        notifyDesktopMetricsChanged("pictureInPictureChanged")
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        desktopInMultiWindow = isInMultiWindowMode
        updateDesktopFloatingMode()
        notifyDesktopMetricsChanged("multiWindowChanged")
    }

    private fun updateDesktopFloatingMode() {
        desktopRuntime()?.setFloatingWindow(desktopInPictureInPicture || desktopInMultiWindow)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        notifyDesktopMetricsChanged("configurationChanged")
    }

    override fun onStart() {
        super.onStart()
        if (desktopVisible) desktopRuntime()?.setVisibleSurfaceActive(true, this)
    }

    override fun onResume() {
        super.onResume()
        // 回前台时重新快照一次当前默认网络：进程在后台被冻结期间可能错过了
        // ConnectivityManager 的回调，尤其是 Wi-Fi <-> 5G / VPN 切换之后。
        runCatching {
            com.doro.terminal.shell.linux.HuskNetworkConfig.refresh(applicationContext)
        }
        // B2：如果桌面进程还活着但前台服务被系统/厂商收走了，回前台立刻补起来，
        // 否则下次再切后台时既没有 FGS 也没有网络豁免。
        if (!com.doro.terminal.shell.desktop.DesktopSessionService.isRunning &&
            com.doro.terminal.shell.desktop.LinuxHubDesktopSession.isAlive()
        ) {
            runCatching { com.doro.terminal.shell.desktop.DesktopSessionService.start(applicationContext) }
            runCatching {
                com.doro.terminal.shell.desktop.DesktopDiagnostics.append(
                    applicationContext,
                    "net",
                    "DesktopSessionService was not running while desktop alive; restarted on resume",
                )
            }
        }
        if (desktopVisible) {
            desktopRuntime()?.requestVisibleRedraw("activityResumed", this)
            notifyDesktopMetricsChanged("activityResumed")
            // 「外面复制 → 回到桌面」：Android 10+ 后台读不到剪贴板，前台补一次。
            wdRuntime()?.syncClipboardFromAndroid("activityResumed")
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) com.doro.terminal.shell.wd.WdIme.cancelComposing("window-blur")
        if (!hasFocus) com.doro.terminal.shell.wd.WdKeyRouter.releaseForwardedKeys()
        com.doro.terminal.shell.wd.WdKeyRouter.windowFocused = hasFocus
        com.doro.terminal.shell.wd.KeyInterceptor.recheck()
        if (hasFocus && desktopVisible) {
            // 硬键盘先给 Android 外部输入法：窗口一有焦点就把 WdIme 锚点拿住焦点
            // （不弹软键盘），输入法会话常驻（Termux:X11 onWindowFocusChanged 同款）。
            com.doro.terminal.shell.wd.WdIme.armForHardwareIme()
            window.decorView.postDelayed({
                desktopRuntime()?.requestVisibleRedraw("windowFocusGained", this)
                notifyDesktopMetricsChanged("windowFocusGained")
                wdRuntime()?.syncClipboardFromAndroid("windowFocusGained")
            }, 100L)
        }
    }

    override fun onPause() {
        super.onPause()
        // 上游 Anland onPause：窗口离开前台时把还按着的键/鼠标键全部抬起。
        com.doro.terminal.shell.wd.WdKeyRouter.windowFocused = false
        com.doro.terminal.shell.wd.WdKeyRouter.releaseForwardedKeys()
    }

    override fun onStop() {
        if (desktopVisible) desktopRuntime()?.setVisibleSurfaceActive(false, this)
        super.onStop()
    }

    private fun desktopRuntime(): LorieX11Runtime? =
        runCatching { X11RuntimeManager.get(this).runtime as LorieX11Runtime }.getOrNull()

    /** WD 后端时 [desktopRuntime] 的 cast 会失败，身份要用这个取。 */
    private fun wdRuntime(): com.doro.terminal.shell.wd.WdRuntime? =
        runCatching {
            X11RuntimeManager.get(this).runtime as? com.doro.terminal.shell.wd.WdRuntime
        }.getOrNull()

    private fun notifyDesktopMetricsChanged(reason: String) {
        if (desktopVisible) desktopRuntime()?.notifyWindowMetricsChanged(reason)
    }

    /**
     * 把设置里的桌面帧率申请给系统。
     *
     * Surface.setFrameRate 只是"来源帧率"，ColorOS/MTK 不会因为它就切显示模式；
     * 真正切 90/120Hz 要走窗口的 preferredRefreshRate。只在桌面可见时申请，
     * 容器 UI 本身不需要高刷（省电）。
     */
    private fun applyPreferredRefreshRate(desktop: Boolean) {
        runCatching {
            /* 0 = 不限：不设我们自己的上限，直接申请这块屏支持的最高刷新率。 */
            val configured = com.doro.terminal.shell.wd.WdRuntime.refreshHzOf(this)
            val fps = if (!desktop) {
                0f
            } else if (configured > 0) {
                configured.toFloat()
            } else {
                runCatching {
                    val d = getSystemService(android.hardware.display.DisplayManager::class.java)
                        ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    d?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 0f
                }.getOrDefault(0f)
            }
            val attrs = window.attributes
            if (attrs.preferredRefreshRate != fps) {
                attrs.preferredRefreshRate = fps
                window.attributes = attrs
                Log.i("LinuxHubWD", "preferredRefreshRate=${fps}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppUiPreferences.load(applicationContext)
        com.doro.terminal.shell.linux.SystemControlBridge.attachActivity(this)
        intent?.getStringExtra(GuestAppActivity.EXTRA_GUEST_APP)?.let { source ->
            GuestAppActivity.launch(this, source)
            finish()
            return
        }
        if (intent?.getBooleanExtra(DiagnosticsActivity.EXTRA_START_DESKTOP, false) == true ||
            intent?.getBooleanExtra(DesktopForegroundNotification.EXTRA_OPEN_DESKTOP, false) == true
        ) {
            desktopRequestToken.intValue = 1
        }
        installKeyCallback()
        enableEdgeToEdge()
        // ColorOS 上 enableEdgeToEdge + setDecorFitsSystemWindows(false) 仍然把窗口压在
        // 系统栏以内（实测窗口只有 2239/2400 高），底部就露出 161px 白。
        // 用旧标志再强制一次"画到导航栏下面"，窗口才会真的到 2400。
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
        // 页面都铺到状态栏下面了：把系统栏图标固定成深色，并让背景透明。
        // 不这样做的话，浅色页面上的状态栏图标会按启动主题的浅色来画，直接看不见。
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        // 无障碍（键盘拦截）自愈：覆盖安装后系统不会自动重绑，全新初始化会把条目
        // 直接清掉。这里每次启动核对一次，缺了就重绑——不依赖用户手动去设置里开关。
        Thread({
            runCatching {
                com.doro.terminal.shell.wd.AccessibilityBootstrap.ensureBound(applicationContext)
            }
        }, "linuxhub-a11y-bootstrap").apply {
            isDaemon = true
            start()
        }
        containerManager = LinuxContainerManager(this)
        val initializedAtLaunch = containerManager.isInitialized()
        if (initializedAtLaunch) {
            // Package/profile repair can involve dpkg. Keep it off the
            // Compose main thread; terminal launch must stay responsive.
            Thread({
                runCatching {
                    containerManager.prepareContainerRuntime { result ->
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            containerAssetUpdate.value = result
                        }
                    }
                }.onFailure { Log.e("LinuxHubRuntime", "启动维护失败", it) }
                runCatching { HuskBridgeController.ensureStarted(applicationContext) }
                    .onFailure { Log.e("LinuxHubRuntime", "硬件桥启动失败", it) }
            }, "linuxhub-runtime-maintenance").apply {
                isDaemon = true
                start()
            }
        }
        val uiState = getSharedPreferences(
            DesktopSessionService.UI_STATE_PREFERENCES,
            MODE_PRIVATE,
        )
        val forceTerminalOnLaunch = uiState.getBoolean(
            DesktopSessionService.RETURN_TO_TERMINAL_KEY,
            false,
        )
        if (forceTerminalOnLaunch) {
            uiState.edit().remove(DesktopSessionService.RETURN_TO_TERMINAL_KEY).apply()
        }
        setContent {
            MyApplicationTheme {
                var launchSplashVisible by rememberSaveable {
                    mutableStateOf(savedInstanceState == null)
                }
                LaunchedEffect(Unit) {
                    if (launchSplashVisible) {
                        delay(1_100)
                        launchSplashVisible = false
                    }
                }
                if (launchSplashVisible) {
                    LinuxHubLaunchSplash()
                } else {
                    SetupApp(
                        initialized = containerManager.isInitialized(),
                        systemUsable = containerManager.hasUsableSystem(),
                        savedUsername = containerManager.loadConfig()?.username
                            ?: containerManager.loadInitializationState()?.username.orEmpty(),
                        interruptedMessage = containerManager.loadInitializationState()?.let {
                            it.failedMessage ?: tr(R.string.main_init_interrupted_message)
                        },
                        forceTerminalOnLaunch = forceTerminalOnLaunch,
                        desktopRequestToken = desktopRequestToken.intValue,
                        containerAssetUpdate = containerAssetUpdate.value,
                        initialize = ::initializeLinux
                    )
                }
            }
        }
    }

    private fun initializeLinux(
        username: String,
        password: String,
        components: Set<InstallComponent>,
        gpuProfile: GpuProfile,
        onProgress: (InitializationProgress) -> Unit,
        onComplete: () -> Unit,
        onFailure: (String) -> Unit
    ) {
        Thread {
            runCatching {
                containerManager.initialize(username, password.toCharArray(), components, gpuProfile) { progress ->
                    runOnUiThread { onProgress(progress) }
                }
            }.onSuccess {
                runCatching { HuskBridgeController.ensureStarted(applicationContext) }
                    .onFailure { Log.e("LinuxHubRuntime", "硬件桥启动失败", it) }
                /* 键盘：无障碍服务的绑定不属于 APK 数据，重装/清数据后排障会丢。
                 * 初始化最后一步无条件补回来（幂等，只加不减，不动用户的输入法）。 */
                runCatching { com.doro.terminal.shell.wd.KeyInterceptor.launch(applicationContext) }
                    .onFailure { Log.e("LinuxHubRuntime", "键盘拦截绑定失败", it) }
                runOnUiThread(onComplete)
            }.onFailure { error ->
                runOnUiThread { onFailure(error.message ?: tr(R.string.main_init_failed_fallback)) }
            }
        }.start()
    }
}

@Composable
private fun SetupApp(
    initialized: Boolean,
    systemUsable: Boolean,
    savedUsername: String,
    interruptedMessage: String?,
    forceTerminalOnLaunch: Boolean,
    desktopRequestToken: Int,
    containerAssetUpdate: ContainerAssetUpdateResult?,
    initialize: (
        String,
        String,
        Set<InstallComponent>,
        GpuProfile,
        (InitializationProgress) -> Unit,
        () -> Unit,
        (String) -> Unit
    ) -> Unit
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        AppWallpaper.load(context)
        AppAvatar.load(context)
    }
    val terminalManager = remember { LinuxContainerManager(context) }
    val hasFileAccess = remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
            else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        )
    }
    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasFileAccess.value = result.values.all { it }
    }
    fun cameraGranted(): Boolean =
        context.checkSelfPermission(Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    fun microphoneGranted(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    fun locationGranted(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    val hasCameraAccess = remember { mutableStateOf(cameraGranted()) }
    val hasMicrophoneAccess = remember { mutableStateOf(microphoneGranted()) }
    val hasLocationAccess = remember { mutableStateOf(locationGranted()) }
    // 相册路径跟着「所有文件访问」走：MANAGE_EXTERNAL_STORAGE 已覆盖 DCIM / Pictures /
    // Download，Android 13+ 也不再单独要 READ_MEDIA_*，所以这里不重复申请。
    val hardwarePermissions = remember {
        arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
    }
    val hardwarePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasCameraAccess.value = cameraGranted()
        hasMicrophoneAccess.value = microphoneGranted()
        hasLocationAccess.value = locationGranted()
    }
    val permissionPrefs = remember {
        context.getSharedPreferences("husk-permissions", Context.MODE_PRIVATE)
    }
    fun notificationsAllowed(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED &&
                NotificationManagerCompat.from(context).areNotificationsEnabled()
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    fun batteryUnrestricted(): Boolean =
        context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName)
    val hasNotifications = remember { mutableStateOf(notificationsAllowed()) }
    val batteryWhitelisted = remember { mutableStateOf(batteryUnrestricted()) }

    // 键盘拦截（无障碍）。系统态不在 APK 里：覆盖安装后条目还在但不会重绑、
    // 全新初始化会直接清掉，所以这里既显示真实状态，也允许在准备页一键补上。
    fun keyboardAccessEnabled(): Boolean {
        val services = android.provider.Settings.Secure.getString(
            context.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        val on = android.provider.Settings.Secure.getInt(
            context.contentResolver,
            android.provider.Settings.Secure.ACCESSIBILITY_ENABLED,
            0,
        ) == 1
        return on && services.split(':').any {
            it.endsWith("/com.doro.terminal.shell.wd.KeyInterceptor")
        }
    }
    val hasKeyboardAccess = remember { mutableStateOf(keyboardAccessEnabled()) }
    var selectedGpuProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedGpuProfile = GpuProfile.entries.firstOrNull { it.id == selectedGpuProfileId }
    var page by rememberSaveable {
        mutableStateOf(
            when {
                initialized && desktopRequestToken > 0 -> SetupPage.LOCAL_DESKTOP
                initialized -> SetupPage.HOME
                // 上一次初始化没走完，但系统层和桌面层都已经落到盘上了：
                // 直接进系统用，问题挂在首页「未完成初始化」里，不再把人堵在引导页。
                systemUsable && interruptedMessage != null -> SetupPage.HOME
                // 上一次没初始化完：必须回到准备页。
                // GPU 芯片线路只在那里选，而 startInitialization() 没有线路就直接拒绝，
                // 所以这里进 ACCOUNT 会让用户填完用户名又被踢回准备页。
                interruptedMessage != null -> SetupPage.PERMISSIONS
                else -> SetupPage.WELCOME
            }
        )
    }
    // 预测性返回的来向：右缘返回时父页从右边进入，提交后才复位成默认左缘。
    val backEdgeState = remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    LaunchedEffect(page) {
        // 等当前转场读完方向后再复位，避免右缘返回的提交瞬间被改成左缘方向。
        delay(360)
        backEdgeState.intValue = BackEventCompat.EDGE_LEFT
    }
    // 每次切页都换一份新的 overlap state：新页首帧从“无重叠”开始，
    // 旧页在 AnimatedContent 退场动画里写到它自己的 detached state，绝不污染新页。
    val scrollOverlapState = remember(page) { LinuxHubScrollOverlapState() }
    // 暗壁纸（或 M3 深色主题）自动切浅色系统栏图标；裁剪页整体是深色遮罩，也强制浅色图标。
    val useLightSystemBarIcons =
        (if (isMaterial3Ui) AppPalette.isDark else AppPalette.darkBackdrop) ||
            page == SetupPage.APPEARANCE_CROP
    val hostActivity = remember(context) { context.findActivity() }
    SideEffect {
        hostActivity?.window?.let { hostWindow ->
            androidx.core.view.WindowCompat.getInsetsController(hostWindow, hostWindow.decorView).apply {
                isAppearanceLightStatusBars = !useLightSystemBarIcons
                isAppearanceLightNavigationBars = !useLightSystemBarIcons
            }
        }
    }
    LaunchedEffect(desktopRequestToken) {
        if (desktopRequestToken > 0 && initialized) {
            page = SetupPage.LOCAL_DESKTOP
        }
    }
    val pendingUpdateKey = containerAssetUpdate
        ?.takeIf { it.shouldNotify }
        ?.let { "${it.revision}:${it.added}:${it.updated}:${it.removed}" }
    var shownUpdateKey by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(pendingUpdateKey, page, initialized, desktopRequestToken, forceTerminalOnLaunch) {
        if (!initialized || pendingUpdateKey == null || pendingUpdateKey == shownUpdateKey) return@LaunchedEffect
        if (desktopRequestToken > 0 || forceTerminalOnLaunch) return@LaunchedEffect
        // Let the home screen land first, matching the initialization flow's
        // deliberate page-to-page animation instead of replacing the splash.
        if (page != SetupPage.HOME) return@LaunchedEffect
        delay(360)
        if (page == SetupPage.HOME) {
            shownUpdateKey = pendingUpdateKey
            page = SetupPage.UPDATE_COMPLETE
        }
    }

    var username by remember { mutableStateOf(savedUsername) }
    var password by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(0) }
    var progressFraction by remember { mutableFloatStateOf(0f) }
    var progressMessage by remember { mutableStateOf(tr(R.string.main_progress_preparing_init)) }
    var installationTasks by remember { mutableStateOf(emptyList<InstallationTaskProgress>()) }
    var error by remember { mutableStateOf(interruptedMessage) }

    fun beginInitialization(user: String, pass: String, profile: GpuProfile) {
        username = user
        password = pass
        error = null
        progress = 5
        progressFraction = 0.05f
        progressMessage = tr(R.string.main_progress_preparing_ubuntu)
        installationTasks = emptyList()
        page = SetupPage.INSTALLING
        initialize(
            user,
            pass,
            SetupCatalog.resolveSelection(emptySet()),
            profile,
            { state ->
                val nextFraction = (state.fraction ?: (state.percent / 100f)).coerceIn(0f, 1f)
                progress = maxOf(progress, state.percent)
                progressFraction = maxOf(progressFraction, nextFraction)
                progressMessage = state.message
                installationTasks = state.tasks
            },
            {
                password = ""
                progress = 100
                progressFraction = 1f
                page = SetupPage.COMPLETE
            },
            { message ->
                error = tr(R.string.main_error_with_build, message, apkBuildStamp(context))
                // 系统层/桌面层已经可用就让人进去用，报错挂到首页的「未完成初始化」上；
                // 真的什么都没落盘才退回账号页。
                if (terminalManager.hasUsableSystem()) {
                    page = SetupPage.HOME
                } else {
                    password = ""
                    page = SetupPage.ACCOUNT
                }
            }
        )
    }

    fun startInitialization(user: String, pass: String) {
        val profile = selectedGpuProfile
        if (profile == null) {
            error = tr(R.string.main_error_select_gpu_route)
            page = SetupPage.PERMISSIONS
            return
        }
        beginInitialization(user, pass, profile)
    }

    // 初始化一开始就申请一次相机与定位。授权结果由系统持久保存，卸载重装才会清掉；
    // 同一个安装只自动弹这一次，用户拒绝后不再反复弹，只能在卡片上手动补。
    LaunchedEffect(page) {
        if (page != SetupPage.PERMISSIONS) return@LaunchedEffect
        hasCameraAccess.value = cameraGranted()
        hasMicrophoneAccess.value = microphoneGranted()
        hasLocationAccess.value = locationGranted()
        if (hasCameraAccess.value && hasMicrophoneAccess.value && hasLocationAccess.value) return@LaunchedEffect
        if (permissionPrefs.getBoolean("hardware_requested", false)) return@LaunchedEffect
        permissionPrefs.edit().putBoolean("hardware_requested", true).apply()
        hardwarePermissionLauncher.launch(hardwarePermissions)
    }

    LaunchedEffect(forceTerminalOnLaunch, initialized) {
        if (forceTerminalOnLaunch && initialized) {
            page = SetupPage.TERMINAL
        }
    }
    val terminalWorkspace = remember { TerminalWorkspace() }
    var terminalShortcutBarVisible by remember { mutableStateOf(false) }
    var terminalCtrlLocked by remember { mutableStateOf(false) }
    var terminalAltLocked by remember { mutableStateOf(false) }
    LaunchedEffect(page) {
        if (page != SetupPage.TERMINAL) {
            terminalShortcutBarVisible = false
            terminalCtrlLocked = false
            terminalAltLocked = false
            terminalWorkspace.terminalViews.values.forEach {
                it.setCtrlLocked(false)
                it.setAltLocked(false)
            }
        }
    }
    val containerConfig = remember { terminalManager.loadConfig() }
    val homeCacheHintFile = remember(context) {
        java.io.File(
            java.io.File(context.filesDir, "linux"),
            com.doro.terminal.shell.linux.HuskRuntime.CACHE_RESTART_HINT,
        )
    }
    var homeCacheRestartHint by remember { mutableStateOf(homeCacheHintFile.isFile) }
    LaunchedEffect(homeCacheHintFile) {
        while (true) {
            homeCacheRestartHint = withContext(Dispatchers.IO) { homeCacheHintFile.isFile }
            delay(2_000)
        }
    }
    val homeInitialized = containerConfig?.initialized == true
    val homeInitIssue = if (initialized) null else (error ?: interruptedMessage)
    val homeStatusText: String
    val homeStatusColor: Color
    val homeStatusAction: (() -> Unit)?
    when {
        homeInitIssue != null -> {
            homeStatusText = tr(R.string.main_home_status_incomplete)
            homeStatusColor = HomeWarning
            homeStatusAction = { page = SetupPage.REPAIR }
        }
        homeCacheRestartHint -> {
            homeStatusText = tr(R.string.main_home_status_restart_needed)
            homeStatusColor = HomeWarning
            homeStatusAction = {
                runCatching { homeCacheHintFile.delete() }
                homeCacheRestartHint = false
                page = SetupPage.LOCAL_DESKTOP
            }
        }
        homeInitialized -> {
            homeStatusText = tr(R.string.main_home_status_initialized)
            homeStatusColor = HomeReady
            homeStatusAction = null
        }
        else -> {
            homeStatusText = tr(R.string.main_home_status_pending)
            homeStatusColor = HomeWarning
            homeStatusAction = { page = SetupPage.REPAIR }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, page) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (page == SetupPage.PERMISSIONS) {
                    hasFileAccess.value = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
                    else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    hasNotifications.value = notificationsAllowed()
                    batteryWhitelisted.value = batteryUnrestricted()
                    hasCameraAccess.value = cameraGranted()
                    hasLocationAccess.value = locationGranted()
                    hasKeyboardAccess.value = keyboardAccessEnabled()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val showPrimaryNavigation =
        (page == SetupPage.HOME ||
            page == SetupPage.TERMINAL ||
            page == SetupPage.SETTINGS ||
            (isMaterial3Ui && page == SetupPage.FILE_TRANSFER)) &&
            !(page == SetupPage.TERMINAL && terminalShortcutBarVisible)
    val dockDestination = when {
        page == SetupPage.HOME -> AppleDockDestination.HOME
        page == SetupPage.TERMINAL -> AppleDockDestination.TERMINAL
        isMaterial3Ui && page == SetupPage.FILE_TRANSFER -> AppleDockDestination.TRANSFER
        else -> AppleDockDestination.SETTINGS
    }

    // 两套外壳共享同一份页面内容与业务回调；只替换外层背景、标题栏、导航和材质。
    val renderPageContent: @Composable () -> Unit = {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = Color.Transparent,
                contentColor = MainText,
            ) {
                CompositionLocalProvider(LocalLinuxHubBackEdge provides backEdgeState) {
                androidx.compose.animation.AnimatedContent(
                    targetState = page,
                    transitionSpec = {
                        linuxHubPageTransition(initialState, targetState, backEdgeState.intValue)
                    },
                    label = "linuxhub-page",
                ) { current ->
                val detachedOverlapState = remember(current) { LinuxHubScrollOverlapState() }
                val pageOverlapState =
                    if (current == page) scrollOverlapState else detachedOverlapState
                CompositionLocalProvider(LocalLinuxHubScrollOverlap provides pageOverlapState) {
                when (current) {
            SetupPage.PERMISSIONS -> PermissionPage(
                hasFileAccess = hasFileAccess.value,
                notificationsEnabled = hasNotifications.value,
                batteryWhitelisted = batteryWhitelisted.value,
                keyboardAccess = hasKeyboardAccess.value,
                cameraGranted = hasCameraAccess.value,
                microphoneGranted = hasMicrophoneAccess.value,
                locationGranted = hasLocationAccess.value,
                selectedGpuProfile = selectedGpuProfile,
                onGpuProfileSelected = { selectedGpuProfileId = it.id },
                onRequestHardware = {
                    val missing = buildList {
                        if (!hasCameraAccess.value) add(Manifest.permission.CAMERA)
                        if (!hasMicrophoneAccess.value) add(Manifest.permission.RECORD_AUDIO)
                        if (!hasLocationAccess.value) {
                            add(Manifest.permission.ACCESS_FINE_LOCATION)
                            add(Manifest.permission.ACCESS_COARSE_LOCATION)
                        }
                    }
                    if (missing.isEmpty()) {
                        // 系统已经记住「拒绝且不再询问」时，运行时申请不会再弹框，
                        // 只能把用户送到本应用的权限页自己打开。
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                    .setData(Uri.parse("package:${context.packageName}"))
                            )
                        }
                    } else {
                        hardwarePermissionLauncher.launch(missing.toTypedArray())
                    }
                },
                onRequestFiles = {
                    if (Build.VERSION.SDK_INT >= 30) {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                            )
                        }
                    } else {
                        storagePermissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.READ_EXTERNAL_STORAGE,
                                Manifest.permission.WRITE_EXTERNAL_STORAGE
                            )
                        )
                    }
                },
                onRequestNotifications = {
                    // targetSdk 28 does not produce a useful POST_NOTIFICATIONS
                    // runtime dialog on Android 13+. Open the per-app page so
                    // the user can grant notifications on every OEM.
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        )
                    }.onFailure {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                    .setData(Uri.parse("package:${context.packageName}"))
                            )
                        }
                    }
                },
                onRequestBattery = {
                    // ColorOS/realme often suppress the request-ignore dialog.
                    // Open the system battery-optimization list and let the user
                    // select LinuxHub manually.
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        )
                    }.onFailure {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
                        }
                    }
                },
                onRequestKeyboard = {
                    // 先自己写（有 WRITE_SECURE_SETTINGS 时一条都不用用户点）；
                    // 写不进去再把人送到系统的无障碍页，绝不假报"已开启"。
                    Thread({
                        runCatching {
                            com.doro.terminal.shell.wd.AccessibilityBootstrap
                                .ensureBound(context.applicationContext)
                        }
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            val now = keyboardAccessEnabled()
                            hasKeyboardAccess.value = now
                            if (!now) {
                                runCatching {
                                    context.startActivity(
                                        Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    )
                                }
                            }
                        }
                    }, "linuxhub-a11y-request").apply {
                        isDaemon = true
                        start()
                    }
                },
                onContinue = { page = SetupPage.ENV_CHECK }
            )
            SetupPage.WELCOME -> WelcomePage {
                page = SetupPage.PERMISSIONS
            }
            SetupPage.ENV_CHECK -> EnvCheckPage(
                onPassed = { page = SetupPage.ACCOUNT },
            )
            SetupPage.ACCOUNT -> AccountPage(
                initialUsername = username,
                error = error,
                onExportLog = { terminalManager.exportInitializationLogForUser()?.path },
                onStart = { user, pass ->
                    startInitialization(user, pass)
                }
            )
            SetupPage.INSTALLING -> InstallingPage(
                progressFraction = progressFraction,
                message = progressMessage,
                tasks = installationTasks,
                failureMessage = error,
                onRetry = {
                    error = null
                    page = SetupPage.ACCOUNT
                },
                onReturnToAccount = {
                    page = SetupPage.ACCOUNT
                },
            )
            SetupPage.COMPLETE -> CompletePage { page = SetupPage.HOME }
            SetupPage.UPDATE_COMPLETE -> SwipeBack(onBack = { page = SetupPage.HOME }) {
                UpdateCompletePage(
                    result = containerAssetUpdate ?: ContainerAssetUpdateResult(),
                    onEnter = { page = SetupPage.HOME },
                )
            }
            SetupPage.HOME -> HomePage(
                username = username.ifBlank { "ubuntu" },
                config = containerConfig,
                initIssue = if (initialized) null else (error ?: interruptedMessage),
                onOpenRepair = { page = SetupPage.REPAIR },
                onOpenDesktop = { page = SetupPage.LOCAL_DESKTOP },
                onOpenFileTransfer = { page = SetupPage.FILE_TRANSFER },
                onOpenUsb = { page = SetupPage.USB_DESKTOP },
                onOpenLan = { page = SetupPage.LAN_DESKTOP },
                onOpenAbout = { page = SetupPage.ABOUT },
            )
            SetupPage.REPAIR -> SwipeBack(onBack = { page = SetupPage.HOME }) {
                InitializationRepairPage(
                    manager = terminalManager,
                    username = username.ifBlank { "ubuntu" },
                    onRetry = { page = SetupPage.ACCOUNT },
                    onBack = { page = SetupPage.HOME },
                )
            }
            SetupPage.TERMINAL -> SwipeBack(onBack = { page = SetupPage.HOME }) {
                TerminalPage(
                    username = username.ifBlank { "ubuntu" },
                    manager = terminalManager,
                    workspace = terminalWorkspace,
                    ctrlLocked = terminalCtrlLocked,
                    altLocked = terminalAltLocked,
                )
            }
            SetupPage.SETTINGS -> SwipeBack(onBack = { page = SetupPage.HOME }) {
                TerminalSettingsPage(
                    onOpenLabs = { page = SetupPage.LABS },
                    onOpenAppearance = { page = SetupPage.APPEARANCE },
                )
            }
            SetupPage.APPEARANCE -> SwipeBack(onBack = { page = SetupPage.SETTINGS }) {
                AppearancePage(
                    onBack = { page = SetupPage.SETTINGS },
                    onOpenCrop = { page = SetupPage.APPEARANCE_CROP },
                )
            }
            SetupPage.APPEARANCE_CROP -> {
                val request = remember(current) { AppearanceCropSession.current }
                if (request == null) {
                    LaunchedEffect(Unit) { page = SetupPage.APPEARANCE }
                } else {
                    SwipeBack(onBack = {
                        AppearanceCropSession.clear()
                        page = SetupPage.APPEARANCE
                    }) {
                        AppearanceCropPage(
                            kind = request.kind,
                            bitmap = request.bitmap,
                            onCancel = {
                                AppearanceCropSession.clear()
                                page = SetupPage.APPEARANCE
                            },
                            onDone = {
                                AppearanceCropSession.clear()
                                page = SetupPage.APPEARANCE
                            },
                        )
                    }
                }
            }
            SetupPage.LABS -> SwipeBack(onBack = { page = SetupPage.SETTINGS }) {
                LabsPage(
                    onBack = { page = SetupPage.SETTINGS },
                    onOpenNativeApps = { page = SetupPage.LAB_NATIVE_APPS },
                    onOpenGuestApps = { page = SetupPage.LAB_GUEST_APPS },
                    onOpenStageManager = { page = SetupPage.LAB_STAGE_MANAGER },
                    onOpenIsland = { page = SetupPage.LAB_ISLAND },
                    onOpenTapKeyboard = { page = SetupPage.LAB_TAP_KEYBOARD },
                    onOpenChromiumGpu = { page = SetupPage.LAB_CHROMIUM_GPU },
                )
            }
            SetupPage.LAB_NATIVE_APPS -> SwipeBack(onBack = { page = SetupPage.LABS }) {
                LabsNativeApkPage(
                    onBack = { page = SetupPage.LABS },
                    onOpenPicker = { page = SetupPage.LAB_NATIVE_APP_PICKER },
                )
            }
            SetupPage.LAB_NATIVE_APP_PICKER -> SwipeBack(onBack = { page = SetupPage.LAB_NATIVE_APPS }) {
                LabsNativeApkPickerPage(onBack = { page = SetupPage.LAB_NATIVE_APPS })
            }
            SetupPage.LAB_GUEST_APPS -> SwipeBack(onBack = { page = SetupPage.LABS }) {
                LabsGuestAppsPage(
                    onBack = { page = SetupPage.LABS },
                    onOpenPicker = { page = SetupPage.LAB_GUEST_APP_PICKER },
                    onOpenAndroidBridge = { page = SetupPage.LAB_ANDROID_BRIDGE },
                )
            }
            SetupPage.LAB_GUEST_APP_PICKER -> SwipeBack(onBack = { page = SetupPage.LAB_GUEST_APPS }) {
                LabsGuestAppPickerPage(
                    onBack = { page = SetupPage.LAB_GUEST_APPS },
                )
            }
            SetupPage.LAB_ANDROID_BRIDGE -> SwipeBack(onBack = { page = SetupPage.LAB_GUEST_APPS }) {
                LabsAndroidBridgePage(
                    onBack = { page = SetupPage.LAB_GUEST_APPS },
                )
            }
            SetupPage.LAB_STAGE_MANAGER -> SwipeBack(onBack = { page = SetupPage.LABS }) {
                LabsStageManagerPage(onBack = { page = SetupPage.LABS })
            }
            SetupPage.LAB_ISLAND -> SwipeBack(onBack = { page = SetupPage.LABS }) {
                LabsIslandPage(onBack = { page = SetupPage.LABS })
            }
            SetupPage.LAB_TAP_KEYBOARD -> SwipeBack(onBack = { page = SetupPage.LABS }) {
                LabsTapKeyboardPage(onBack = { page = SetupPage.LABS })
            }
            SetupPage.LAB_CHROMIUM_GPU -> SwipeBack(onBack = { page = SetupPage.LABS }) {
                LabsChromiumGpuPage(onBack = { page = SetupPage.LABS })
            }
            SetupPage.FILE_TRANSFER -> if (isMaterial3Ui) {
                // M3 下「传输」是底部主导航的一级入口，不套二级页返回手势。
                FileTransferPage { page = SetupPage.HOME }
            } else {
                SwipeBack(onBack = { page = SetupPage.HOME }) {
                    FileTransferPage { page = SetupPage.HOME }
                }
            }
            SetupPage.ABOUT -> SwipeBack(onBack = { page = SetupPage.HOME }) {
                LinuxHubAboutPage(onBack = { page = SetupPage.HOME })
            }
            SetupPage.LOCAL_DESKTOP -> X11DesktopPage(autoStartDesktop = true) { page = SetupPage.HOME }
            SetupPage.USB_DESKTOP -> SwipeBack(onBack = { page = SetupPage.HOME }) {
                RemoteDesktopPage(RemoteDesktopMode.USB) { page = SetupPage.HOME }
            }
            SetupPage.LAN_DESKTOP -> SwipeBack(onBack = { page = SetupPage.HOME }) {
                RemoteDesktopPage(RemoteDesktopMode.LAN) { page = SetupPage.HOME }
            }
                }
                }
            }
                }
            }

    }
    val renderOverlay: @Composable BoxScope.() -> Unit = {
            // 顶部吸顶标题的真实模糊层：必须在 overlay 里，才能采样到 page 的滚动内容。
            // 标题只由页面自己注册一次，这里统一绘制一份，不会重复。
            if (
                page == SetupPage.HOME ||
                page == SetupPage.ABOUT ||
                page == SetupPage.FILE_TRANSFER ||
                page == SetupPage.USB_DESKTOP ||
                page == SetupPage.LAN_DESKTOP ||
                page == SetupPage.LABS ||
                page == SetupPage.LAB_NATIVE_APPS ||
                page == SetupPage.LAB_NATIVE_APP_PICKER ||
                page == SetupPage.LAB_GUEST_APPS ||
                page == SetupPage.LAB_GUEST_APP_PICKER ||
                page == SetupPage.LAB_ANDROID_BRIDGE ||
                page == SetupPage.LAB_STAGE_MANAGER ||
                page == SetupPage.LAB_ISLAND ||
                page == SetupPage.LAB_TAP_KEYBOARD ||
                page == SetupPage.LAB_CHROMIUM_GPU ||
                page == SetupPage.SETTINGS ||
                page == SetupPage.APPEARANCE ||
                page == SetupPage.APPEARANCE_CROP
            ) {
                if (page == SetupPage.HOME) {
                    LinuxHubPageHeaderOverlay(
                        title = "LinuxHub",
                        onBack = null,
                        trailing = {
                            HomeStatusBubble(
                                text = homeStatusText,
                                color = homeStatusColor,
                                onClick = homeStatusAction,
                            )
                        },
                        modifier = Modifier.align(Alignment.TopCenter),
                        scrollOverlapState = scrollOverlapState,
                    )
                } else {
                LinuxHubPageHeaderOverlay(
                    title = when (page) {
                        SetupPage.ABOUT -> tr(R.string.main_title_about)
                        SetupPage.FILE_TRANSFER -> if (isMaterial3Ui) tr(R.string.m3_tab_transfer) else tr(R.string.main_title_file_transfer)
                        SetupPage.USB_DESKTOP -> tr(R.string.main_title_usb_desktop)
                        SetupPage.LAN_DESKTOP -> tr(R.string.main_title_lan_desktop)
                        SetupPage.LABS -> tr(R.string.main_title_labs)
                        SetupPage.LAB_NATIVE_APPS -> tr(R.string.main_title_lab_native_apps)
                        SetupPage.LAB_NATIVE_APP_PICKER -> tr(R.string.main_title_select_app)
                        SetupPage.LAB_GUEST_APPS -> tr(R.string.main_title_lab_guest_apps)
                        SetupPage.LAB_GUEST_APP_PICKER -> tr(R.string.main_title_select_app)
                        SetupPage.LAB_ANDROID_BRIDGE -> tr(R.string.main_title_lab_android_bridge)
                        SetupPage.LAB_STAGE_MANAGER -> tr(R.string.main_title_lab_stage_manager)
                        SetupPage.LAB_ISLAND -> tr(R.string.main_title_lab_island)
                        SetupPage.LAB_TAP_KEYBOARD -> tr(R.string.main_title_lab_tap_keyboard)
                        SetupPage.LAB_CHROMIUM_GPU -> tr(R.string.main_title_lab_chromium_gpu)
                        SetupPage.SETTINGS -> tr(R.string.main_title_settings)
                        SetupPage.APPEARANCE -> tr(R.string.main_title_appearance)
                        SetupPage.APPEARANCE_CROP -> {
                            val cropKind = remember(page) { AppearanceCropSession.current?.kind }
                            if (cropKind == AppearanceCropKind.AVATAR) tr(R.string.main_title_appearance_crop_avatar) else tr(R.string.main_title_appearance_crop_wallpaper)
                        }
                        else -> ""
                    },
                    onBack = when (page) {
                        SetupPage.HOME -> null
                        SetupPage.LOCAL_DESKTOP -> null
                        SetupPage.SETTINGS -> null
                        SetupPage.FILE_TRANSFER -> if (isMaterial3Ui) null else {
                            { page = SetupPage.HOME }
                        }
                        else -> {
                            {
                                page = when (page) {
                                    SetupPage.LAB_NATIVE_APP_PICKER -> SetupPage.LAB_NATIVE_APPS
                                    SetupPage.LAB_NATIVE_APPS -> SetupPage.LABS
                                    SetupPage.LAB_GUEST_APP_PICKER -> SetupPage.LAB_GUEST_APPS
                                    SetupPage.LAB_ANDROID_BRIDGE -> SetupPage.LAB_GUEST_APPS
                                    SetupPage.LAB_GUEST_APPS -> SetupPage.LABS
                                    SetupPage.LAB_STAGE_MANAGER -> SetupPage.LABS
                                    SetupPage.LAB_ISLAND -> SetupPage.LABS
                                    SetupPage.LAB_TAP_KEYBOARD -> SetupPage.LABS
                                    SetupPage.LAB_CHROMIUM_GPU -> SetupPage.LABS
                                    SetupPage.LABS -> SetupPage.SETTINGS
                                    SetupPage.APPEARANCE -> SetupPage.SETTINGS
                                    SetupPage.APPEARANCE_CROP -> {
                                        AppearanceCropSession.clear()
                                        SetupPage.APPEARANCE
                                    }
                                    else -> SetupPage.HOME
                                }
                            }
                        }
                    },
                    modifier = Modifier.align(Alignment.TopCenter),
                    scrollOverlapState = scrollOverlapState,
                )
                }
            }
            if (!isMaterial3Ui && showPrimaryNavigation) {
                val destination = when (page) {
                    SetupPage.HOME -> AppleDockDestination.HOME
                    SetupPage.TERMINAL -> AppleDockDestination.TERMINAL
                    else -> AppleDockDestination.SETTINGS
                }
                AppleLiquidGlassDock(
                    destination = destination,
                    onHome = { page = SetupPage.HOME },
                    onTerminal = { page = SetupPage.TERMINAL },
                    onSettings = { page = SetupPage.SETTINGS },
                    onDisplay = { page = SetupPage.LOCAL_DESKTOP },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        // 不要 imePadding：键盘一弹底栏整体上移，用户要它钉死在底部。
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 48.dp),
                )
            }
            AnimatedVisibility(
                visible = page == SetupPage.TERMINAL,
                enter = slideInHorizontally(tween(300)) { full -> full } +
                    fadeIn(tween(220)),
                exit = slideOutHorizontally(tween(300)) { full -> full } +
                    fadeOut(tween(180)),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                TerminalTopBar(
                    username = username.ifBlank { "ubuntu" },
                    workspace = terminalWorkspace,
                    shortcutBarVisible = terminalShortcutBarVisible,
                    onToggleShortcutBar = {
                        val next = !terminalShortcutBarVisible
                        terminalShortcutBarVisible = next
                        if (!next) {
                            terminalCtrlLocked = false
                            terminalAltLocked = false
                            terminalWorkspace.terminalViews.values.forEach {
                                it.setCtrlLocked(false)
                                it.setAltLocked(false)
                            }
                        }
                    },
                    modifier = Modifier.statusBarsPadding(),
                )
            }
            if (page == SetupPage.TERMINAL) {
                if (terminalShortcutBarVisible) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                            .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                    ) {
                        TerminalShortcutBar(
                            ctrlLocked = terminalCtrlLocked,
                            altLocked = terminalAltLocked,
                            onCtrlChanged = {
                                terminalCtrlLocked = it
                                terminalWorkspace.terminalViews[terminalWorkspace.activeSession]
                                    ?.setCtrlLocked(it)
                            },
                            onAltChanged = {
                                terminalAltLocked = it
                                terminalWorkspace.terminalViews[terminalWorkspace.activeSession]
                                    ?.setAltLocked(it)
                            },
                            onSend = {
                                terminalWorkspace.terminalViews[terminalWorkspace.activeSession]
                                    ?.sendTerminalText(it)
                            },
                            onShowKeyboard = {
                                terminalWorkspace.terminalViews[terminalWorkspace.activeSession]
                                    ?.showKeyboard()
                            },
                            onCopy = {
                                terminalWorkspace.terminalViews[terminalWorkspace.activeSession]
                                    ?.copySelectionToClipboard()
                            },
                            onPaste = {
                                terminalWorkspace.terminalViews[terminalWorkspace.activeSession]
                                    ?.pasteClipboardToTerminal()
                            },
                        )
                    }
                }
            }
            // 玻璃弹层统一画在 overlay 的最末尾：只有这一层能采样到 background + page
            // 的合成底片，放在 page 里就只是盖一张白卡、还把下面的内容挡住。
            GlassDialogHost()
            FloatingHostRender()

    }

    if (isMaterial3Ui) {
        Material3AppScaffold(
            showNavigation = showPrimaryNavigation,
            destination = dockDestination,
            onHome = { page = SetupPage.HOME },
            onTerminal = { page = SetupPage.TERMINAL },
            onTransfer = { page = SetupPage.FILE_TRANSFER },
            onSettings = { page = SetupPage.SETTINGS },
        ) {
            renderPageContent()
            renderOverlay()
        }
    } else {
        AppleLiquidGlassScene(
            backgroundArt = {
                // 全应用共用：主页 / 设置 / 关于 / 文件传输 都吃同一张默认背景。
                // 选了自定义壁纸时 [HuskWatermark] 自己让位。
                HuskWatermark()
            },
            page = { renderPageContent() },
            overlay = { renderOverlay() },
        )
    }
}

@Composable
private fun PageFrame(
    currentStep: Int,
    compact: Boolean = false,
    /**
     * true = 内容区一直铺到屏幕最下沿（连导航栏那段也铺），页面底部不留一条白。
     * 只有「列表 + 浮空按钮」这种版式才需要；其它页面保持原来的安全边距。
     */
    bleedBottom: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val shortScreen = maxHeight < 700.dp
        val tablet = maxWidth >= 600.dp
        val landscape = maxWidth > maxHeight
        val horizontalPadding = if (tablet) 40.dp else 20.dp
        val contentWidth = when {
            maxWidth >= 1000.dp -> 720.dp
            tablet -> 600.dp
            else -> maxWidth
        }
        val topPadding = when {
            landscape -> 16.dp
            tablet -> 28.dp
            shortScreen -> 18.dp
            else -> 30.dp
        }
        val bottomPadding = if (shortScreen) 16.dp else 24.dp
        val headerGap = if (shortScreen) 20.dp else 28.dp

        Column(
            modifier = Modifier
                .width(contentWidth)
                .fillMaxHeight()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .then(if (bleedBottom) Modifier else Modifier.navigationBarsPadding())
                .padding(horizontal = horizontalPadding)
                .padding(top = topPadding, bottom = if (bleedBottom) 0.dp else bottomPadding),
            horizontalAlignment = Alignment.Start
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(R.drawable.home_linuxhub_mark),
                    contentDescription = "LinuxHub",
                    modifier = Modifier.size(64.dp),
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    text = "LinuxHub",
                    color = MainText,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(headerGap))
            content()
        }
    }
}

@Composable
private fun StepIndicator(currentStep: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        repeat(5) { index ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(5.dp)
                    .background(
                        color = if (index <= currentStep) Accent else AppleHairline,
                        shape = continuousRoundedShape(50f)
                    )
            )
        }
    }
}

@Composable
private fun PermissionPage(
    hasFileAccess: Boolean,
    notificationsEnabled: Boolean,
    batteryWhitelisted: Boolean,
    keyboardAccess: Boolean,
    cameraGranted: Boolean,
    microphoneGranted: Boolean,
    locationGranted: Boolean,
    selectedGpuProfile: GpuProfile?,
    onGpuProfileSelected: (GpuProfile) -> Unit,
    onRequestHardware: () -> Unit,
    onRequestFiles: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestBattery: () -> Unit,
    onRequestKeyboard: () -> Unit,
    onContinue: () -> Unit,
) {
    PageFrame(currentStep = 1, compact = true, bleedBottom = true) {
        Text(tr(R.string.main_permissions_title), fontSize = 30.sp, color = MainText, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Text(
            tr(R.string.main_permissions_intro),
            color = MainText.copy(alpha = 0.78f),
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(12.dp))
        Box(Modifier.weight(1f)) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                // 底部虚化淡出：卡片滚到视口最下沿时不再被硬切一刀（"电池优化白名单"只剩半张），
                // 而是逐渐透明融进页面。DstIn 遮罩改的是内容自己的 alpha，不叠任何白色遮罩。
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.00f to Color.Black,
                            0.92f to Color.Black,
                            1.00f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
        ) {
            Text(tr(R.string.main_permissions_builtin_heading), color = MainText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                tr(R.string.main_permissions_builtin_desc),
                color = MainText.copy(alpha = 0.68f),
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
            Spacer(Modifier.height(7.dp))
            PermissionCard(
                title = "CodeBuddy Code CLI",
                detail = tr(R.string.main_permissions_codebuddy_detail),
                passed = true,
                action = tr(R.string.main_permissions_builtin_badge),
                onAction = {},
            )
            Spacer(Modifier.height(12.dp))
            Text(tr(R.string.main_permissions_gpu_heading), color = MainText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                tr(R.string.main_permissions_gpu_desc),
                color = MainText.copy(alpha = 0.68f),
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                tr(R.string.main_permissions_gpu_manual_desc),
                color = MainText.copy(alpha = 0.68f),
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
            Spacer(Modifier.height(8.dp))
            GpuRouteCard(
                selected = selectedGpuProfile == GpuProfile.QUALCOMM,
                title = "Qualcomm · Adreno",
                detail = "OpenGL / Zink / Turnip / KGSL",
                onClick = { onGpuProfileSelected(GpuProfile.QUALCOMM) },
            )
            Spacer(Modifier.height(7.dp))
            GpuRouteCard(
                selected = selectedGpuProfile == GpuProfile.MEDIATEK,
                title = "MediaTek · Mali",
                detail = "OpenGL / Zink / PanVK / kbase",
                onClick = { onGpuProfileSelected(GpuProfile.MEDIATEK) },
            )
            Spacer(Modifier.height(12.dp))
            Text(tr(R.string.main_permissions_runtime_heading), color = MainText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(7.dp))
            PermissionCard(
                title = tr(R.string.main_permissions_files_title),
                detail = tr(R.string.main_permissions_files_detail),
                passed = hasFileAccess,
                action = if (hasFileAccess) tr(R.string.main_permissions_action_granted) else tr(R.string.main_permissions_action_grant),
                onAction = onRequestFiles,
            )
            Spacer(Modifier.height(7.dp))
            PermissionCard(
                title = tr(R.string.main_permissions_notifications_title),
                detail = tr(R.string.main_permissions_notifications_detail),
                passed = notificationsEnabled,
                action = if (notificationsEnabled) tr(R.string.main_permissions_action_enabled) else tr(R.string.main_permissions_action_go_grant),
                onAction = onRequestNotifications,
            )
            Spacer(Modifier.height(7.dp))
            PermissionCard(
                title = tr(R.string.main_permissions_camera_title),
                detail = tr(R.string.main_permissions_camera_detail),
                passed = cameraGranted,
                action = if (cameraGranted) tr(R.string.main_permissions_action_granted) else tr(R.string.main_permissions_action_grant),
                onAction = onRequestHardware,
            )
            Spacer(Modifier.height(7.dp))
            PermissionCard(
                title = tr(R.string.main_permissions_microphone_title),
                detail = tr(R.string.main_permissions_microphone_detail),
                passed = microphoneGranted,
                action = if (microphoneGranted) tr(R.string.main_permissions_action_granted) else tr(R.string.main_permissions_action_grant),
                onAction = onRequestHardware,
            )
            Spacer(Modifier.height(7.dp))
            PermissionCard(
                title = tr(R.string.main_permissions_location_title),
                detail = tr(R.string.main_permissions_location_detail),
                passed = locationGranted,
                action = if (locationGranted) tr(R.string.main_permissions_action_granted) else tr(R.string.main_permissions_action_grant),
                onAction = onRequestHardware,
            )
            Spacer(Modifier.height(7.dp))
            PermissionCard(
                title = tr(R.string.main_permissions_battery_title),
                detail = tr(R.string.main_permissions_battery_detail),
                passed = batteryWhitelisted,
                action = if (batteryWhitelisted) tr(R.string.main_permissions_action_joined) else tr(R.string.main_permissions_action_go_settings),
                onAction = onRequestBattery,
            )
            Spacer(Modifier.height(7.dp))
            PermissionCard(
                title = tr(R.string.main_permissions_keyboard_title),
                detail = tr(R.string.main_permissions_keyboard_detail),
                passed = keyboardAccess,
                action = if (keyboardAccess) tr(R.string.main_permissions_action_enabled) else tr(R.string.main_permissions_action_enable),
                onAction = onRequestKeyboard,
            )
            Spacer(Modifier.height(12.dp))
        }
        /* 底部什么都不铺：没有渐隐、没有白底、没有遮罩，卡片一路滚到底从按钮下面穿过。
         * 按钮本身也不能画在这一层 —— page 层的玻璃采不到页内内容，只会是一张白卡。
         * 所以注册到 overlay（FloatingSlot），由 AppleLiquidGlassScene 的 overlay 层画出来。 */
        FloatingSlot {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    PrimaryButton(
                        text = when {
                            !hasFileAccess && selectedGpuProfile == null -> tr(R.string.main_permissions_continue_need_gpu_and_files)
                            !hasFileAccess -> tr(R.string.main_permissions_continue_need_files)
                            selectedGpuProfile == null -> tr(R.string.main_permissions_continue_need_gpu)
                            else -> tr(R.string.main_permissions_continue)
                        },
                        onClick = onContinue,
                        enabled = hasFileAccess && selectedGpuProfile != null,
                        centered = true,
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun GpuRouteCard(
    selected: Boolean,
    title: String,
    detail: String,
    onClick: () -> Unit,
) {
    val shape = continuousRoundedShape(18.dp)
    val press = rowPress(shape, scale = 1.025f, strength = GlassStyle.strength)
    GlassPane(
        modifier = Modifier.fillMaxWidth().then(press.modifier),
        shape = shape,



    ) {
        Column(
            Modifier
                .clickable(
                    interactionSource = press.interaction,
                    indication = null,
                    onClick = onClick,
                )
                .padding(horizontal = 16.dp, vertical = 13.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    modifier = Modifier.weight(1f),
                    color = MainText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (selected) tr(R.string.main_gpu_route_selected) else tr(R.string.main_gpu_route_select),
                    color = if (selected) Accent else AppleSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            Text(detail, color = AppleSecondary, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun PermissionCard(
    title: String,
    detail: String,
    passed: Boolean,
    action: String,
    onAction: () -> Unit,
) {
    GlassPane(
        modifier = Modifier.fillMaxWidth(),
        shape = continuousRoundedShape(18.dp),



    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, color = MainText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(detail, color = AppleSecondary, fontSize = 12.sp, lineHeight = 17.sp)
            }
            InlineGlassAction(
                text = action,
                onClick = onAction,
                color = if (passed) AppleSecondary else Accent,
            )
        }
    }
}

@Composable
private fun WelcomePage(onContinue: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val shortScreen = maxHeight < 700.dp
        val tablet = maxWidth >= 600.dp
        val contentWidth = when {
            maxWidth >= 1000.dp -> 560.dp
            tablet -> 500.dp
            else -> maxWidth
        }
        // 图标跟着屏幕放大，但封顶：手机约 120dp，平板约 180dp。
        val iconSize = (minOf(maxWidth, maxHeight) * 0.30f).coerceIn(104.dp, 180.dp)

        Column(
            modifier = Modifier
                .width(contentWidth)
                .fillMaxHeight()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 28.dp)
                .padding(top = if (shortScreen) 20.dp else 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.weight(0.5f))
            Image(
                painter = painterResource(R.drawable.home_linuxhub_mark),
                contentDescription = "LinuxHub",
                modifier = Modifier.size(iconSize),
            )
            Spacer(Modifier.height(if (shortScreen) 16.dp else 24.dp))
            Text(
                text = "LinuxHub",
                color = MainText,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = tr(R.string.main_welcome_tagline),
                color = MainText.copy(alpha = 0.78f),
                fontSize = 17.sp,
                lineHeight = 24.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = tr(R.string.main_welcome_meta),
                color = MainText.copy(alpha = 0.45f),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.weight(0.85f))
            ArrowNextButton(onClick = onContinue)
            Spacer(Modifier.height(if (shortScreen) 44.dp else 76.dp))
        }
    }
}

/**
 * 首屏唯一的主动作：一颗液态玻璃圆钮 + Material 官方箭头。
 *
 * 箭头是 Google Material Icons 的 arrow_forward（Apache-2.0，见 drawable 里的来源注释），
 * 不手绘 —— 自己画的图形在这套 UI 里一直是扣分项。
 */
@Composable
private fun ArrowNextButton(onClick: () -> Unit, enabled: Boolean = true) {
    if (isMaterial3Ui) {
        FilledIconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.size(76.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_material_arrow_forward),
                contentDescription = tr(R.string.main_action_continue),
                modifier = Modifier.size(28.dp),
            )
        }
        return
    }
    val shape = CircleShape
    val press = rowPress(shape, scale = 1.06f, strength = GlassStyle.strength)
    GlassPane(
        modifier = Modifier
            .size(76.dp)
            .then(if (enabled) press.modifier else Modifier),
        shape = shape,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(1.dp, AppleHairline.copy(alpha = if (enabled) 0.85f else 0.42f), shape)
                .clickable(
                    enabled = enabled,
                    interactionSource = press.interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_material_arrow_forward),
                contentDescription = tr(R.string.main_action_continue),
                modifier = Modifier.size(28.dp),
                colorFilter = ColorFilter.tint(MainText.copy(alpha = if (enabled) 1f else 0.25f)),
            )
        }
    }
}

/**
 * 第三页 · 环境检查。
 *
 * 只回答一个问题：这台机器能不能把 husk 跑起来。**不判断 GPU** —— 软件渲染一样能进
 * 桌面，玄戒 O3 这类没有可识别 GPU 的机器也能用，不该在这里拦人。
 *
 * 三项顺序执行，每拿到一条就点亮一行；有 blocking 失败时箭头变灰、点不动。
 */
@Composable
private fun EnvCheckPage(onPassed: () -> Unit) {
    val context = LocalContext.current
    val passColor = AppPalette.statusGood
    val warnColor = AppPalette.statusWarning
    val failColor = AppPalette.statusDanger
    var items by remember {
        mutableStateOf(
            listOf(
                tr(R.string.main_env_item_loader),
                tr(R.string.main_env_item_storage),
                tr(R.string.main_env_item_memory),
            ).map {
                HuskPreflight.Item(it, tr(R.string.main_env_detail_checking), HuskPreflight.State.RUNNING)
            }
        )
    }
    LaunchedEffect(Unit) {
        val collected = items.toMutableList()
        HuskPreflight.checks(context).forEachIndexed { index, check ->
            collected[index] = withContext(Dispatchers.IO) { check() }
            items = collected.toList()
            delay(200)
        }
    }
    val failed = items.any { it.blocking && it.state == HuskPreflight.State.FAIL }
    val finished = items.all { it.state != HuskPreflight.State.RUNNING }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val contentWidth = when {
            maxWidth >= 1000.dp -> 560.dp
            maxWidth >= 600.dp -> 500.dp
            else -> maxWidth
        }
        Column(
            modifier = Modifier
                .width(contentWidth)
                .fillMaxHeight()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(top = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(tr(R.string.main_env_title), color = MainText, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Text(
                tr(R.string.main_env_subtitle),
                color = MainText.copy(alpha = 0.55f),
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            items.forEach { item ->
                GlassPane(modifier = Modifier.fillMaxWidth(), shape = continuousRoundedShape(18.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.title,
                                color = MainText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                item.detail,
                                color = AppleSecondary,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                        Text(
                            text = when (item.state) {
                                HuskPreflight.State.RUNNING -> tr(R.string.main_env_state_running)
                                HuskPreflight.State.OK -> tr(R.string.main_env_state_ok)
                                HuskPreflight.State.WARN -> tr(R.string.main_env_state_warn)
                                HuskPreflight.State.FAIL -> tr(R.string.main_env_state_fail)
                            },
                            color = when (item.state) {
                                HuskPreflight.State.RUNNING -> AppleSecondary.copy(alpha = 0.7f)
                                HuskPreflight.State.OK -> passColor
                                HuskPreflight.State.WARN -> warnColor
                                HuskPreflight.State.FAIL -> failColor
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Spacer(Modifier.weight(1f))
            if (failed) {
                Text(
                    tr(R.string.main_env_blocked),
                    color = failColor,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
            }
            ArrowNextButton(onClick = onPassed, enabled = finished && !failed)
            Spacer(Modifier.height(64.dp))
        }
    }
}

@Composable
private fun AccountPage(
    initialUsername: String,
    error: String?,
    onExportLog: () -> String? = { null },
    onStart: (String, String) -> Unit
) {
    var username by remember { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    var exportMsg by remember { mutableStateOf<String?>(null) }

    PageFrame(currentStep = 1) {
        Text(tr(R.string.main_account_title), fontSize = 30.sp, color = MainText, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(24.dp))
        Text(tr(R.string.main_account_intro), color = MainText, fontSize = 17.sp)
        Spacer(Modifier.height(28.dp))
        OutlinedTextField(
            value = username,
            onValueChange = { username = it.trim() },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(tr(R.string.main_account_username_label)) },
            singleLine = true
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(tr(R.string.main_account_password_label)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = confirmation,
            onValueChange = { confirmation = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(tr(R.string.main_account_confirm_password_label)) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
        )
        val shownError = localError ?: error
        if (shownError != null) {
            Spacer(Modifier.height(12.dp))
            Text(shownError, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                InlineGlassAction(
                    text = tr(R.string.main_account_pack_logs),
                    onClick = { exportMsg = onExportLog() ?: tr(R.string.main_account_export_no_log_file) },
                    color = Accent,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    exportMsg ?: tr(R.string.main_account_export_hint),
                    color = MainText.copy(alpha = 0.65f),
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        PrimaryButton(
            text = if (shownError != null) tr(R.string.main_account_continue_init) else tr(R.string.main_account_next),
            onClick = {
                localError = when {
                    !LinuxAccount.isValidUsername(username) -> tr(R.string.main_account_error_invalid_username)
                    password.length < 6 -> tr(R.string.main_account_error_password_short)
                    password != confirmation -> tr(R.string.main_account_error_password_mismatch)
                    else -> null
                }
                if (localError == null) onStart(username, password)
            },
        )
    }
}
@Composable
private fun InstallingPage(
    progressFraction: Float,
    message: String,
    tasks: List<InstallationTaskProgress>,
    failureMessage: String?,
    onRetry: () -> Unit,
    onReturnToAccount: () -> Unit,
) {
    val view = LocalView.current
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var activityNowMs by remember { mutableLongStateOf(System.nanoTime() / 1_000_000L) }
    var startedAt by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    LaunchedEffect(Unit) {
        startedAt = SystemClock.elapsedRealtime()
        while (true) {
            now = SystemClock.elapsedRealtime()
            activityNowMs = System.nanoTime() / 1_000_000L
            delay(1_000)
        }
    }
    val elapsedSeconds = ((now - startedAt) / 1_000L).coerceAtLeast(0L)
    val elapsedText = "%02d:%02d".format(elapsedSeconds / 60L, elapsedSeconds % 60L)
    val targetFraction = progressFraction.coerceIn(0f, 1f)
    val shownFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 700),
        label = "offline-install-progress",
    )
    val completedTasks = tasks.count { it.status == InstallationTaskStatus.SUCCESS }
    val failedTasks = tasks.filter {
        it.status == InstallationTaskStatus.FAILED || it.status == InstallationTaskStatus.TIMEOUT
    }
    val deploymentFailed = failureMessage != null || failedTasks.isNotEmpty()
    val runningTask = tasks.lastOrNull { it.status == InstallationTaskStatus.RUNNING }
    val latestActivityMs = tasks.maxOfOrNull { it.updatedAtMs } ?: 0L
    val activityAgeSeconds = if (latestActivityMs > 0L) {
        ((activityNowMs - latestActivityMs).coerceAtLeast(0L) / 1_000L)
    } else {
        null
    }
    val recentActivityText = when {
        activityAgeSeconds == null -> tr(R.string.main_installing_recent_waiting)
        activityAgeSeconds <= 3L -> tr(R.string.main_installing_recent_just_now)
        activityAgeSeconds < 60L -> tr(R.string.main_installing_recent_seconds, activityAgeSeconds)
        activityAgeSeconds < 3_600L -> tr(R.string.main_installing_recent_minutes, activityAgeSeconds / 60L)
        else -> tr(R.string.main_installing_recent_hours, activityAgeSeconds / 3_600L)
    }
    val progressText = String.format(Locale.US, "%.1f%%", shownFraction * 100f)

    PageFrame(currentStep = 3) {
        Text(tr(R.string.main_installing_title), fontSize = 30.sp, color = MainText, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(20.dp))
        Text(
            tr(R.string.main_installing_intro),
            color = MainText,
            fontSize = 17.sp,
            lineHeight = 27.sp,
        )
        Spacer(Modifier.height(22.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.main_installing_current_task), color = Accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            if (tasks.isNotEmpty()) {
                Text(
                    "$completedTasks/${tasks.size}",
                    color = MainText.copy(alpha = 0.7f),
                    fontSize = 13.sp,
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            runningTask?.let { tr(R.string.main_installing_installing_task, it.label) } ?: message,
            color = MainText,
            fontSize = 17.sp,
            lineHeight = 25.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(13.dp))

        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (tasks.isEmpty()) {
                item {
                    Text(message, color = MainText.copy(alpha = 0.72f), fontSize = 14.sp, lineHeight = 21.sp)
                }
            } else {
                items(items = tasks, key = { it.key }) { task ->
                    InstallationTaskRow(task)
                }
            }
        }

        if (deploymentFailed) {
            val failedSummary = failureMessage ?: failedTasks.joinToString("\n") { task ->
                tr(R.string.main_installing_task_failure_line, task.label, task.detail.ifBlank { tr(R.string.main_installing_task_failed) })
            }
            FailurePanel(
                report = failureReportFrom(failedSummary, fallbackHeadline = tr(R.string.main_installing_failed_headline)),
                onRetry = onRetry,
                onBack = onReturnToAccount,
            )
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(R.string.main_installing_watchdog_running), color = AppPalette.statusGood, fontSize = 15.sp)
                Spacer(Modifier.weight(1f))
                Text(recentActivityText, color = MainText.copy(alpha = 0.7f), fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(11.dp))
        LinearProgressIndicator(
            progress = { shownFraction },
            modifier = Modifier.fillMaxWidth().height(6.dp),
            color = Accent,
            trackColor = Accent.copy(alpha = 0.14f),
        )
        Spacer(Modifier.height(9.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.main_installing_progress, progressText), color = MainText, fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            Text(
                if (deploymentFailed) tr(R.string.main_installing_retryable) else tr(R.string.main_installing_elapsed, elapsedText),
                color = MainText.copy(alpha = 0.7f),
                fontSize = 14.sp,
            )
        }
    }
}

@Composable
private fun InstallationTaskRow(task: InstallationTaskProgress) {
    val statusColor = when (task.status) {
        InstallationTaskStatus.PENDING -> MainText.copy(alpha = 0.4f)
        InstallationTaskStatus.RUNNING -> Accent
        InstallationTaskStatus.SUCCESS -> AppPalette.statusGood
        InstallationTaskStatus.FAILED -> AppPalette.statusDanger
        InstallationTaskStatus.TIMEOUT -> AppPalette.statusWarning
    }
    val statusMark = when (task.status) {
        InstallationTaskStatus.PENDING -> "○"
        InstallationTaskStatus.RUNNING -> "●"
        InstallationTaskStatus.SUCCESS -> "✓"
        InstallationTaskStatus.FAILED -> "✕"
        InstallationTaskStatus.TIMEOUT -> "!"
    }
    val statusLabel = when (task.status) {
        InstallationTaskStatus.PENDING -> tr(R.string.main_task_status_pending)
        InstallationTaskStatus.RUNNING -> tr(R.string.main_task_status_running)
        InstallationTaskStatus.SUCCESS -> tr(R.string.main_task_status_success)
        InstallationTaskStatus.FAILED -> tr(R.string.main_task_status_failed)
        InstallationTaskStatus.TIMEOUT -> tr(R.string.main_task_status_timeout)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(statusMark, color = statusColor, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(9.dp))
            Text(
                task.label,
                modifier = Modifier.weight(1f),
                color = if (task.status == InstallationTaskStatus.PENDING) MainText.copy(alpha = 0.55f) else MainText,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(statusLabel, color = statusColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        if (task.detail.isNotBlank() && task.status != InstallationTaskStatus.SUCCESS && task.status != InstallationTaskStatus.PENDING) {
            Text(
                task.detail.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty(),
                modifier = Modifier.padding(start = 24.dp, top = 2.dp, end = 54.dp),
                color = if (task.status == InstallationTaskStatus.FAILED) AppPalette.statusDanger else MainText.copy(alpha = 0.62f),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = if (task.status == InstallationTaskStatus.FAILED || task.status == InstallationTaskStatus.TIMEOUT) 3 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompletePage(onEnter: () -> Unit) {
    PageFrame(currentStep = 4) {
        Text(tr(R.string.main_complete_title), fontSize = 30.sp, color = MainText, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(26.dp))
        Text(tr(R.string.main_complete_subtitle), color = MainText, fontSize = 19.sp)
        Spacer(Modifier.height(18.dp))
        Text(tr(R.string.main_complete_detail), color = MainText, fontSize = 17.sp, lineHeight = 25.sp)
        Spacer(Modifier.weight(1f))
        PrimaryButton(tr(R.string.main_complete_enter), onClick = onEnter)
    }
}


/**
 * Overwrite-install completion page. It intentionally mirrors the first
 * welcome page: white canvas, centered LinuxHub mark, big headline, and the
 * single liquid-glass arrow button at the bottom. Content fades/slides in,
 * and the arrow follows slightly later so the transition has a readable beat.
 */
@Composable
private fun UpdateCompletePage(
    result: ContainerAssetUpdateResult,
    onEnter: () -> Unit,
) {
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val contentAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(520, easing = FastOutSlowInEasing),
        label = "updateContentAlpha",
    )
    val contentScale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.94f,
        animationSpec = tween(620, easing = FastOutSlowInEasing),
        label = "updateContentScale",
    )
    val startOffsetPx = with(LocalDensity.current) { 28.dp.toPx() }
    val contentOffset by animateFloatAsState(
        targetValue = if (entered) 0f else startOffsetPx,
        animationSpec = tween(620, easing = FastOutSlowInEasing),
        label = "updateContentOffset",
    )
    val arrowAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(420, delayMillis = 240, easing = FastOutSlowInEasing),
        label = "updateArrowAlpha",
    )
    val countLabel = buildList {
        if (result.added > 0) add(tr(R.string.main_update_added, result.added))
        if (result.updated > 0) add(tr(R.string.main_update_updated, result.updated))
        if (result.removed > 0) add(tr(R.string.main_update_removed, result.removed))
        if (isEmpty()) add(tr(R.string.main_update_latest))
    }.joinToString(" · ")

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val shortScreen = maxHeight < 700.dp
        val tablet = maxWidth >= 600.dp
        val contentWidth = when {
            maxWidth >= 1000.dp -> 560.dp
            tablet -> 500.dp
            else -> maxWidth
        }
        Column(
            modifier = Modifier
                .width(contentWidth)
                .fillMaxHeight()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 28.dp)
                .padding(top = if (shortScreen) 20.dp else 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(0.5f))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.graphicsLayer {
                    alpha = contentAlpha
                    scaleX = contentScale
                    scaleY = contentScale
                    translationY = contentOffset
                },
            ) {
                Image(
                    painter = painterResource(R.drawable.home_linuxhub_mark),
                    contentDescription = "LinuxHub",
                    modifier = Modifier.size(if (shortScreen) 96.dp else 112.dp),
                )
                Spacer(Modifier.height(if (shortScreen) 16.dp else 24.dp))
                Text(
                    text = tr(R.string.main_update_title),
                    color = MainText,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = tr(R.string.main_update_subtitle),
                    color = MainText.copy(alpha = 0.78f),
                    fontSize = 17.sp,
                    lineHeight = 24.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = countLabel,
                    color = MainText.copy(alpha = 0.45f),
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.weight(0.85f))
            Box(Modifier.graphicsLayer { alpha = arrowAlpha }) {
                ArrowNextButton(onClick = onEnter)
            }
            Spacer(Modifier.height(if (shortScreen) 44.dp else 76.dp))
        }
    }
}

@Composable
private fun TerminalTopBar(
    username: String,
    workspace: TerminalWorkspace,
    shortcutBarVisible: Boolean,
    onToggleShortcutBar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 液态玻璃与 M3 共用同一套终端标签/加号/快捷键实现，只换配色。
    // 之前 M3 另写了一套 ScrollableTabRow，动态加 tab 时框架会 IndexOutOfBounds，已废弃。
    val m3 = isMaterial3Ui
    val sessions = workspace.sessions
    val activeSession = workspace.activeSession
    val barColor = if (m3) MaterialTheme.colorScheme.surfaceContainer else Color(0xFF1C1C1E)
    val activeColor = if (m3) MaterialTheme.colorScheme.primary else Color.White
    val inactiveColor = if (m3) MaterialTheme.colorScheme.onSurfaceVariant
    else Color.White.copy(alpha = 0.5f)
    val closeColor = if (m3) MaterialTheme.colorScheme.onSurfaceVariant
    else Color.White.copy(alpha = 0.6f)
    val closeDisabledColor = if (m3) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f)
    else Color.White.copy(alpha = 0.18f)
    val plusColor = if (m3) MaterialTheme.colorScheme.onSurface else Color.White.copy(alpha = 0.8f)
    val shortcutColor = when {
        m3 && shortcutBarVisible -> MaterialTheme.colorScheme.primary
        m3 -> MaterialTheme.colorScheme.onSurface
        shortcutBarVisible -> Color(0xFFB49CFF)
        else -> Color.White
    }
    val dividerColor = if (m3) MaterialTheme.colorScheme.outlineVariant
    else Color.White.copy(alpha = 0.10f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .background(barColor),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(start = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tabScroll = rememberScrollState()
            // 新建/切换后跟到最右边那一个，别让新 tab 藏在屏幕外。
            LaunchedEffect(sessions.size, activeSession) {
                tabScroll.animateScrollTo(tabScroll.maxValue)
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(tabScroll),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                sessions.forEach { session ->
                    val active = session == activeSession
                    // 一条平线的 tab：名字在前，关闭叉号紧跟其后；最后一个 × 紧挨着 +。
                    Row(
                        modifier = Modifier
                            .height(40.dp)
                            .clickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                            ) { workspace.activeSession = session }
                            .padding(start = 10.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            // 第一个叫 username@Linuxhub，后面的按序号区分，别所有 tab 都叫一个名字。
                            text = if (session == sessions.first()) "$username@Linuxhub"
                            else "$username@Linuxhub:${sessions.indexOf(session) + 1}",
                            color = if (active) activeColor else inactiveColor,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 132.dp),
                        )
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clickable(
                                    enabled = sessions.size > 1,
                                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    workspace.terminalViews.remove(session)?.close()
                                    workspace.sessions = sessions.filterNot { it == session }
                                    if (activeSession == session) {
                                        workspace.activeSession = workspace.sessions.first()
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "×",
                                color = if (sessions.size > 1) closeColor else closeDisabledColor,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Light,
                            )
                        }
                    }
                }
                // 加号紧挨最后一个 tab 的关闭叉号，跟着一起滚（两套皮肤共用）。
                Box(
                    modifier = Modifier
                        .height(40.dp)
                        .width(if (m3) 40.dp else 34.dp)
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                        ) {
                            val next = (sessions.maxOrNull() ?: 0) + 1
                            workspace.sessions = sessions + next
                            workspace.activeSession = next
                        }
                        .semantics { contentDescription = tr(R.string.main_terminal_new_session) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "+",
                        color = plusColor,
                        fontSize = if (m3) 22.sp else 20.sp,
                        fontWeight = FontWeight.Light,
                    )
                }
            }
            if (m3) {
                IconButton(
                    onClick = onToggleShortcutBar,
                    modifier = Modifier.semantics {
                        contentDescription = if (shortcutBarVisible) tr(R.string.main_terminal_shortcut_bar_collapse) else tr(R.string.main_terminal_shortcut_bar_expand)
                    },
                ) {
                    KeyboardGlyph(shortcutColor)
                }
            } else {
                TerminalBarIconButton(
                    onClick = onToggleShortcutBar,
                    description = if (shortcutBarVisible) tr(R.string.main_terminal_shortcut_bar_collapse) else tr(R.string.main_terminal_shortcut_bar_expand),
                ) {
                    KeyboardGlyph(shortcutColor)
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(dividerColor))
    }
}

@Composable
private fun KeyboardGlyph(color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val stroke = 1.6.dp.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.06f, size.height * 0.20f),
            size = Size(size.width * 0.88f, size.height * 0.60f),
            cornerRadius = CornerRadius(2.4.dp.toPx()),
            style = Stroke(stroke),
        )
        val ys = listOf(0.38f, 0.53f)
        ys.forEach { y ->
            var x = 0.19f
            while (x <= 0.72f) {
                drawCircle(color, radius = 0.9.dp.toPx(), center = Offset(size.width * x, size.height * y))
                x += 0.13f
            }
        }
        drawLine(
            color = color,
            start = Offset(size.width * 0.28f, size.height * 0.68f),
            end = Offset(size.width * 0.72f, size.height * 0.68f),
            strokeWidth = stroke,
        )
    }
}

@Composable
private fun TerminalBarIconButton(
    onClick: () -> Unit,
    description: String,
    content: @Composable () -> Unit,
) {
    val shape = CircleShape
    val press = rowPress(shape, scale = 1.08f, strength = GlassStyle.strength)
    GlassPane(
        modifier = Modifier
            .size(42.dp)
            .then(press.modifier)
            .semantics {
                contentDescription = description
                role = Role.Button
            },
        shape = shape,



    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = press.interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

@Composable
private fun TerminalPage(
    username: String,
    manager: LinuxContainerManager,
    workspace: TerminalWorkspace,
    ctrlLocked: Boolean,
    altLocked: Boolean,
) {
    val context = LocalContext.current
    val activeSession = workspace.activeSession
    val terminalViews = workspace.terminalViews
    var launchSpec by remember(manager) { mutableStateOf<Result<TerminalLaunchSpec>?>(null) }
    LaunchedEffect(manager) {
        launchSpec = withContext(Dispatchers.IO) { runCatching { manager.terminalLaunchSpec() } }
    }

    fun createTerminal(id: Int, spec: TerminalLaunchSpec): DoroTerminalPane {
        return terminalViews.getOrPut(id) {
            DoroTerminalPane(
                context,
                spec.shellPath,
                spec.workingDirectory,
                spec.arguments,
                spec.environment
            ).also {
                it.setCtrlLocked(ctrlLocked)
                it.setAltLocked(altLocked)
            }
        }
    }

    LaunchedEffect(workspace.activeSession, ctrlLocked, altLocked) {
        workspace.terminalViews[workspace.activeSession]?.let {
            it.setCtrlLocked(ctrlLocked)
            it.setAltLocked(altLocked)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppleTerminal)
            .statusBarsPadding()
            .imePadding()
            .padding(top = 56.dp)
    ) {
        val preparedLaunchSpec = launchSpec
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            if (preparedLaunchSpec == null) {
                Text(
                    tr(R.string.main_terminal_preparing),
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp
                )
            } else if (preparedLaunchSpec.isSuccess) {
                androidx.compose.runtime.key(activeSession) {
                    AndroidView(
                        factory = { createTerminal(activeSession, preparedLaunchSpec.getOrThrow()) },
                        modifier = Modifier.fillMaxSize().background(AppleTerminal)
                    )
                }
            } else {
                Text(
                    tr(R.string.main_terminal_launch_failed, preparedLaunchSpec.exceptionOrNull()?.message ?: tr(R.string.main_unknown)),
                    modifier = Modifier.padding(16.dp),
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp
                )
            }

        }
    }
}

@Composable
private fun ColumnScope.PrimaryButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    fillWidth: Boolean = false,
    centered: Boolean = false,
) {
    if (isMaterial3Ui) {
        val alignment = when {
            centered || fillWidth -> Alignment.CenterHorizontally
            else -> Alignment.End
        }
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .align(alignment)
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .height(52.dp),
            shape = RoundedCornerShape(100),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        return
    }
    val shape = continuousRoundedShape(32.dp)
    /* 按压反馈只做缩放，**不再叠 liquidGlassPress**。
     * 那个 modifier 会在同一块形状里再 drawBackdrop 一次，等于把底片又糊一层白：
     * 实测卡片文字透过按钮只剩 ~170/255（几乎看不见）。去掉之后只剩面板自己那一次采样。 */
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && enabled) 1.025f else 1f,
        animationSpec = tween(120),
        label = "primaryPress",
    )
    val surfaceModifier = Modifier
        // 贴底的一条满宽玻璃在纯白页面上就是一块"白布"。默认改成内容宽度的小胶囊、
        // 居中浮着；只有明确要通栏的页面才传 fillWidth。
        .align(
            when {
                centered || fillWidth -> Alignment.CenterHorizontally
                else -> Alignment.End
            }
        )
        .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
        .height(58.dp)
        .graphicsLayer { scaleX = pressScale; scaleY = pressScale }

    GlassPane(
        modifier = surfaceModifier,
        shape = shape,



    ) {
        Box(
            modifier = Modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .fillMaxHeight()
                .clickable(
                    enabled = enabled,
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = 26.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = if (enabled) AppleInk else AppleSecondary.copy(alpha = 0.58f),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun InlineGlassAction(
    text: String,
    onClick: () -> Unit,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val shape = continuousRoundedShape(14.dp)
    val press = rowPress(shape, scale = 1.035f, strength = GlassStyle.strength)
    Box(
        modifier = modifier
            .then(press.modifier)
            .clickable(
                interactionSource = press.interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/**
 * 页面层级：安装流程与主页都在第 0 层，其余都是第 1 层的子页。
 *
 * 转场方向由层级决定：进入子页时新页从右滑入、旧页往左退四分之一屏；返回时
 * 正好相反；同层（安装流程内部）只做淡入淡出，免得每一步都像翻页。
 */
private fun pageDepth(page: SetupPage): Int = when (page) {
    SetupPage.WELCOME,
    SetupPage.PERMISSIONS,
    SetupPage.ENV_CHECK,
    SetupPage.ACCOUNT,
    SetupPage.INSTALLING,
    SetupPage.COMPLETE,
    SetupPage.HOME,
    -> 0

    // 一级页（主页直接打开）
    SetupPage.SETTINGS,
    SetupPage.ABOUT,
    SetupPage.FILE_TRANSFER,
    SetupPage.USB_DESKTOP,
    SetupPage.LAN_DESKTOP,
    SetupPage.REPAIR,
    SetupPage.TERMINAL,
    -> 1

    // 设置 → 外观 → 裁剪页
    SetupPage.APPEARANCE -> 2
    SetupPage.APPEARANCE_CROP -> 3

    // 实验室 → 各功能二级页 → 选择应用 / 安卓直通
    SetupPage.LABS -> 2
    SetupPage.LAB_NATIVE_APPS,
    SetupPage.LAB_GUEST_APPS,
    SetupPage.LAB_STAGE_MANAGER,
    SetupPage.LAB_ISLAND,
    -> 3
    SetupPage.LAB_NATIVE_APP_PICKER,
    SetupPage.LAB_GUEST_APP_PICKER,
    SetupPage.LAB_ANDROID_BRIDGE,
    -> 4

    else -> 1
}

/**
 * 初始化流程内部的步骤序号；非流程页返回 null。
 *
 * 这一串页面在 `pageDepth` 里都是第 0 层，所以以前走的是"同层交叉淡入"。
 * 可它们五页全是白底同一个构图，纯淡入在眼睛看来就是"啪一下换了一屏"——
 * 用户直接说"跟其他地方对不齐、生硬"。所以流程内部改成按序号左右滑。
 */
private fun setupStep(page: SetupPage): Int? = when (page) {
    SetupPage.WELCOME -> 0
    SetupPage.PERMISSIONS -> 1
    SetupPage.ENV_CHECK -> 2
    SetupPage.ACCOUNT -> 3
    SetupPage.INSTALLING -> 4
    SetupPage.COMPLETE -> 5
    else -> null
}

private fun linuxHubPageTransition(
    initial: SetupPage,
    target: SetupPage,
    backEdge: Int = BackEventCompat.EDGE_LEFT,
): ContentTransform {
    val fromStep = setupStep(initial)
    val toStep = setupStep(target)
    if (fromStep != null && toStep != null) {
        val slide = tween<androidx.compose.ui.unit.IntOffset>(320, easing = FastOutSlowInEasing)
        val fade = tween<Float>(220, easing = FastOutSlowInEasing)
        return if (toStep >= fromStep) {
            (slideInHorizontally(slide) { full -> full } + fadeIn(fade)).togetherWith(
                slideOutHorizontally(slide) { full -> -full / 4 } + fadeOut(tween(180))
            )
        } else {
            (slideInHorizontally(slide) { full -> -full / 4 } + fadeIn(fade)).togetherWith(
                slideOutHorizontally(slide) { full -> full } + fadeOut(tween(180))
            )
        }
    }
    val forward = pageDepth(target) > pageDepth(initial)
    val backward = pageDepth(target) < pageDepth(initial)
    return when {
        forward -> (
            slideInHorizontally(tween(300)) { full -> full } + fadeIn(tween(220))
            ).togetherWith(
            slideOutHorizontally(tween(300)) { full -> -full / 4 } + fadeOut(tween(180))
        )
        backward -> if (backEdge == BackEventCompat.EDGE_RIGHT) (
            slideInHorizontally(tween(300)) { full -> full / 4 } + fadeIn(tween(220))
            ).togetherWith(
            slideOutHorizontally(tween(300)) { full -> -full } + fadeOut(tween(180))
        ) else (
            slideInHorizontally(tween(300)) { full -> -full / 4 } + fadeIn(tween(220))
            ).togetherWith(
            slideOutHorizontally(tween(300)) { full -> full } + fadeOut(tween(180))
        )
        else -> fadeIn(tween(200)).togetherWith(fadeOut(tween(160)))
    }
}

/**
 * 「未完成初始化」详情页。
 *
 * 初始化失败不再把人堵在引导页：只要 rootfs 和桌面层已经落盘，就正常进主页，
 * 主页顶部挂一张「未完成初始化」，点进来就是这里——卡在哪一步、失败原因、
 * 日志尾部，以及「重试初始化 / 导出日志」。
 */
@Composable
private fun InitializationRepairPage(
    manager: LinuxContainerManager,
    username: String,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    var exportNotice by remember { mutableStateOf<String?>(null) }
    val diagnostics = remember { manager.initializationDiagnostics() }
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 22.dp, vertical = 16.dp),
    ) {
        Text(tr(R.string.main_repair_title), fontSize = 28.sp, color = MainText, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Text(
            tr(R.string.main_repair_detail),
            color = MainText.copy(alpha = 0.8f),
            fontSize = 15.sp,
            lineHeight = 23.sp,
        )
        Spacer(Modifier.height(18.dp))
        Text(tr(R.string.main_repair_stuck_step), color = Accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(5.dp))
        Text(diagnostics.completedStep ?: tr(R.string.main_unknown), color = MainText, fontSize = 15.sp)
        Spacer(Modifier.height(14.dp))
        FailurePanel(
            report = failureReportFrom(
                diagnostics.failedMessage,
                fallbackHeadline = tr(R.string.main_repair_stuck_at, diagnostics.completedStep ?: tr(R.string.main_repair_unknown_step)),
            ),
        )
        Spacer(Modifier.height(14.dp))
        Text(tr(R.string.main_repair_log_tail_title), color = Accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(5.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                diagnostics.logTail.joinToString("\n").ifBlank { tr(R.string.main_repair_log_empty) },
                color = MainText.copy(alpha = 0.72f),
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 18.sp,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            InlineGlassAction(text = tr(R.string.main_repair_retry), onClick = onRetry, color = Accent)
            Spacer(Modifier.width(8.dp))
            InlineGlassAction(
                text = tr(R.string.main_repair_export_logs),
                onClick = {
                    exportNotice = manager.exportInitializationLogForUser()?.path ?: tr(R.string.main_repair_export_failed)
                },
                color = Accent,
            )
            Spacer(Modifier.weight(1f))
            InlineGlassAction(text = tr(R.string.main_action_back), onClick = onBack, color = MainText.copy(alpha = 0.8f))
        }
        exportNotice?.let {
            Spacer(Modifier.height(6.dp))
            Text(tr(R.string.main_repair_log_path, it), color = MainText.copy(alpha = 0.72f), fontSize = 12.sp)
        }
    }
}

/** APK 自己的构建时间，用来确认手机上跑的是哪一版。 */
private fun apkBuildStamp(context: Context): String = runCatching {
    val stamp = java.io.File(context.packageCodePath).lastModified()
    java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(stamp))
}.getOrDefault(tr(R.string.main_unknown))
