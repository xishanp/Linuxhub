package com.java.myapplication

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import com.doro.terminal.shell.L10n
import com.doro.terminal.shell.R
import com.doro.terminal.shell.tr
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.doro.terminal.shell.apps.GuestAppSession
import com.doro.terminal.shell.apps.GuestGuiApps
import com.doro.terminal.shell.wd.DesktopKeys
import com.doro.terminal.shell.wd.WdKeyInput
import com.doro.terminal.shell.wd.WdTouchInput
import com.doro.terminal.shell.x11.X11State
import com.java.myapplication.ui.theme.MyApplicationTheme
import com.termux.x11.LorieView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * 独立应用模式的唯一 Android 入口。
 *
 * 这个 Activity 不经过 MainActivity、LinuxHub 启动页、首页、设置或实验室框架：
 * 窗口里只有目标应用的 WD 画面、触摸层、软键盘和可捏合呼出的快捷键条。
 * 目标应用与最小 mutter 由 [GuestAppSession] 管理，这里不启动完整 GNOME 桌面。
 */
class GuestAppActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(L10n.wrap(newBase))
    }

    private var desktopVisible = false
    private var guestLaunchToken by mutableStateOf(0)
    /** 本 Activity 所属 Android 任务，用于会话归属判断，避免旧任务误杀新任务。 */
    internal var guestTaskId: Int = 0
        private set
    /** 本页是否已经成功发起过自己的会话；onResume 只做恢复，不做首次双启动。 */
    internal var sessionStarted: Boolean = false
    internal var isForeground: Boolean = false
        private set
    /** 上一个后台任务退出留下的错误提示，回到前台时清掉并重新启动本任务。 */
    internal var errorStale: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppUiPreferences.load(applicationContext)
        guestTaskId = taskId
        // 旧版把多个应用塞进同一个 Intent；升级后遇到这种遗留调用，拆成
        // 一应用一任务，本 Activity 不继续把多个应用跑在一个窗口里。
        if (splitLegacyMultiIntent()) return
        // 窗口类偏好（全屏 / 方向 / 挖孔 / 常亮）与完整桌面共用同一套键；
        // 鼠标模式例外：独立应用读自己的 guestTouchMode，不和桌面 touchMode 同步。
        setShowWhenLocked(false)
        val prefs = android.preference.PreferenceManager.getDefaultSharedPreferences(this)
        migrateGuestLegacyPreferences(prefs)
        applyGuestWindowPreferences(prefs)
        val windowListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in GUEST_WINDOW_KEYS) {
                runOnUiThread { applyGuestWindowPreferences(prefs) }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(windowListener)
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                prefs.unregisterOnSharedPreferenceChangeListener(windowListener)
            }
        })
        setContent {
            MyApplicationTheme {
                GuestAppScreen(
                    launchToken = guestLaunchToken,
                    taskId = guestTaskId,
                    onWindowState = { visible ->
                        desktopVisible = visible
                        if (!visible) com.doro.terminal.shell.wd.WdIme.cancelComposing("guest-hidden")
                        if (!visible) com.doro.terminal.shell.wd.WdKeyRouter.releaseForwardedKeys()
                        com.doro.terminal.shell.wd.WdKeyRouter.desktopVisible = visible
                        // 硬键盘走外部输入法：可见就 arm 锚点（会话常驻），隐藏就放下。
                        if (visible) com.doro.terminal.shell.wd.WdIme.armForHardwareIme()
                        else com.doro.terminal.shell.wd.WdIme.disarmForHardwareIme()
                    },
                )
            }
        }
    }

    private fun applyGuestWindowPreferences(prefs: SharedPreferences) {
        val window = window ?: return
        val fullscreen = prefs.getBoolean("fullscreen", true)
        val keepScreenOn = prefs.getBoolean("keepScreenOn", true)
        val hideCutout = prefs.getBoolean("hideCutout", true)

        if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (fullscreen) window.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN)
        else window.addFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN)
        WindowCompat.setDecorFitsSystemWindows(window, !fullscreen)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (hideCutout)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                else
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            }
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (fullscreen) hide(WindowInsetsCompat.Type.systemBars())
            else show(WindowInsetsCompat.Type.systemBars())
        }
        // 独立应用模式也要让系统输入法真实参与窗口 inset；否则全屏沉浸态下
        // IME 即使被拉起，按键条和画面也不会为软键盘让位。
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (fullscreen) (
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            ) else android.view.View.SYSTEM_UI_FLAG_VISIBLE

        // 与完整桌面完全相同的两档：只有 portrait 是竖屏，其它一律横屏。
        requestedOrientation = if ((prefs.getString("forceOrientation", "landscape") ?: "landscape") == "portrait") {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // 上游 Anland：鼠标合成的 KEYCODE_BACK 直接吞掉，鼠标键已走 MotionEvent。
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            com.doro.terminal.shell.wd.WdKeyRouter.isMouseKeyEvent(event)
        ) return true
        if (desktopVisible && event.keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && event.keyCode != KeyEvent.KEYCODE_VOLUME_MUTE &&
            (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP)
        ) {
            if (com.doro.terminal.shell.wd.WdKeyRouter.sink?.invoke(event) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        guestTaskId = taskId
        sessionStarted = false
        if (splitLegacyMultiIntent()) return
        guestLaunchToken += 1
    }

    /**
     * 处理升级前已经排队的“多应用一个任务”Intent。
     * 返回 true 表示已拆成独立任务并结束当前合并页。
     */
    private fun splitLegacyMultiIntent(): Boolean {
        val sources = intent?.getStringArrayListExtra(EXTRA_GUEST_APPS).orEmpty()
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (sources.size <= 1) return false
        GuestAppSession.stopTask(applicationContext, guestTaskId)
        launch(applicationContext, sources)
        finish()
        return true
    }

    override fun onResume() {
        super.onResume()
        guestTaskId = taskId
        isForeground = true
        runCatching {
            com.doro.terminal.shell.linux.HuskNetworkConfig.refresh(applicationContext)
        }
        // 首次进入由页面等 Surface 就绪后启动自己的会话；这里只在“已经启动过、
        // 被另一个独立应用任务切走”时按本任务自己的 Intent 恢复。
        if (!sessionStarted) return
        val sources = sourcesFromIntent()
        if (sources.size == 1) {
            GuestAppSession.activateTask(applicationContext, guestTaskId, sources)
            // 本任务重新回到前台：如果上一个任务已退出并把页面停在错误/等待态，
            // 清掉错误让页面重新走自己的启动路径。
            if (errorStale) {
                errorStale = false
                guestLaunchToken += 1
            }
        }
    }

    internal fun sourcesFromIntent(): List<String> {
        val single = intent?.getStringExtra(EXTRA_GUEST_APP)
            ?: intent?.getStringExtra(GuestAppShortcutsCompat.EXTRA_GUEST_APP)
        return listOfNotNull(single?.takeIf { it.isNotBlank() })
    }

    /** 本任务自己的会话真正起来后调用；之后 onResume 才允许做任务恢复。 */
    internal fun markSessionStarted() {
        sessionStarted = true
    }


    /** 按本任务当前应用刷新最近任务卡片上的名称与图标（优先自定义名称/图标）。 */
    internal fun applyTaskDescription(entry: GuestGuiApps.Entry, bitmap: Bitmap? = null) {
        runCatching {
            val label = GuestGuiApps.displayName(this, entry)
            @Suppress("DEPRECATION")
            val description = if (bitmap != null) {
                ActivityManager.TaskDescription(label, bitmap)
            } else {
                ActivityManager.TaskDescription(label)
            }
            setTaskDescription(description)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        com.doro.terminal.shell.wd.WdKeyRouter.windowFocused = hasFocus
        if (!hasFocus) com.doro.terminal.shell.wd.WdIme.cancelComposing("guest-window-blur")
        if (!hasFocus) com.doro.terminal.shell.wd.WdKeyRouter.releaseForwardedKeys()
        // 硬键盘先给 Android 外部输入法：窗口一有焦点就 arm 锚点（不弹软键盘）。
        if (hasFocus && desktopVisible) com.doro.terminal.shell.wd.WdIme.armForHardwareIme()
        // Android 10+ 只有拿到输入焦点的应用才能读剪贴板。回到前台时 ON_START
        // 可能早于窗口焦点，这里补一次同步，避免安卓剪贴板 → 独立应用贴不进来。
        if (hasFocus) {
            runCatching {
                GuestAppSession.runtimeIfExists(guestTaskId)?.syncClipboardFromAndroid("guestWindowFocus")
            }
        }
    }

    override fun onPause() {
        isForeground = false
        super.onPause()
        com.doro.terminal.shell.wd.WdKeyRouter.windowFocused = false
        com.doro.terminal.shell.wd.WdKeyRouter.releaseForwardedKeys()
    }

    override fun onDestroy() {
        // 只有真正结束 Activity（返回键/划掉任务）才释放 WdRuntime/Surface。
        // Home 只是后台切换，会话和 Surface 保持，回来可直接继续显示，避免黑屏。
        if (isFinishing) {
            // 不能无条件 stopTask：同一任务重新打开同一应用时，旧实例的
            // onDestroy 会晚于新实例的 onResume，直接把新起的会话停掉。
            // 只有本安装下再没有其它独立应用任务时才收会话。
            runCatching { GuestAppSession.stopWhenLastGuestTask(applicationContext, guestTaskId) }
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_GUEST_APP = "com.doro.terminal.shell.action.GUEST_APP"
        const val EXTRA_GUEST_APP = "com.doro.terminal.shell.extra.GUEST_APP"
        const val EXTRA_GUEST_APPS = "com.doro.terminal.shell.extra.GUEST_APPS"

        /**
         * 单应用任务的 Intent。一个任务只带一个 source，data URI 以该应用为文档标识；
         * NEW_DOCUMENT 让最近任务里每个应用各占一张卡片，同一应用再次打开复用它的任务。
         */
        fun intent(context: Context, source: String): Intent {
            val clean = source.trim()
            require(clean.isNotEmpty()) { tr(R.string.ui_guest_app_no_source) }
            return Intent(context, GuestAppActivity::class.java).apply {
                action = ACTION_GUEST_APP
                data = android.net.Uri.parse("linuxhub://guest/" + android.net.Uri.encode(clean))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                putExtra(EXTRA_GUEST_APP, clean)
            }
        }

        /** 多选启动：每个应用各发一个独立 Android 任务，不再合并成同一个会话。 */
        fun launch(context: Context, sources: List<String>): Boolean {
            val clean = sources.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (clean.isEmpty()) return false
            return runCatching {
                clean.forEach { source ->
                    context.startActivity(intent(context, source))
                }
                true
            }.getOrDefault(false)
        }

        fun launch(context: Context, source: String): Boolean {
            val clean = source.trim()
            if (clean.isEmpty()) return false
            return runCatching {
                context.startActivity(intent(context, clean))
                true
            }.getOrDefault(false)
        }
    }
}

@Composable
private fun GuestAppScreen(
    launchToken: Int,
    taskId: Int,
    onWindowState: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { android.preference.PreferenceManager.getDefaultSharedPreferences(context) }
    val runtime = remember(taskId) {
        GuestAppSession.runtimeFor(context.applicationContext, taskId)
    }
    val transport = remember(taskId) { runtime as com.doro.terminal.shell.display.DesktopTransport }
    val scope = rememberCoroutineScope()
    val activity = context as? GuestAppActivity
    val sources = remember(launchToken) { activity?.sourcesFromIntent().orEmpty() }
    val foregroundOwner = LocalLifecycleOwner.current
    var resumed by remember {
        mutableStateOf(foregroundOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(foregroundOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> resumed = false
                else -> Unit
            }
        }
        foregroundOwner.lifecycle.addObserver(observer)
        onDispose { foregroundOwner.lifecycle.removeObserver(observer) }
    }
    var entries by remember { mutableStateOf<List<GuestGuiApps.Entry>>(emptyList()) }
    var lookupDone by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(true) }
    var firstFrame by remember { mutableStateOf(false) }
    // 独立应用同样完整播一遍开场动画，不能被首帧提前掐掉。
    var bootSequenceDone by remember { mutableStateOf(false) }
    var keyBarVisible by remember { mutableStateOf(false) }
    var keyBarShift by remember { mutableStateOf(false) }
    var keyBarCtrl by remember { mutableStateOf(false) }
    var keyBarAlt by remember { mutableStateOf(false) }
    var lorieView by remember { mutableStateOf<LorieView?>(null) }
    var attachedSurface by remember { mutableStateOf<android.view.Surface?>(null) }
    var attachedW by remember { mutableStateOf(0) }
    var attachedH by remember { mutableStateOf(0) }
    val lifecycle = remember { AtomicReference<((android.view.Surface?, Int, Int) -> Unit)?>(null) }

    val title = entries.firstOrNull()?.let { GuestGuiApps.displayName(context, it) } ?: tr(R.string.ui_guest_app_fallback_title)

    LaunchedEffect(launchToken, sources) {
        lookupDone = false
        val all = withContext(Dispatchers.IO) {
            runCatching { GuestGuiApps.list(context) }.getOrNull().orEmpty()
        }
        val found = sources.mapNotNull { source ->
            all.firstOrNull { it.source == source || it.source.removeSuffix(".desktop") == source }
        }
        entries = found
        lookupDone = true
        found.firstOrNull()?.let { entry ->
            val icon = withContext(Dispatchers.IO) {
                runCatching { GuestGuiApps.iconBitmap(context, entry, 192) }.getOrNull()
            }
            activity?.applyTaskDescription(entry, icon)
        }
        if (found.isEmpty()) {
            error = if (sources.isEmpty()) tr(R.string.ui_guest_app_none_received)
            else tr(R.string.ui_guest_app_not_found, sources.joinToString())
            starting = false
        } else {
            error = null
        }
    }

    val sendKey: (Int) -> Unit = { code ->
        runtime?.let { wd ->
            DesktopKeys.sequence(
                code,
                com.doro.terminal.shell.wd.WdModLocks.shift,
                com.doro.terminal.shell.wd.WdModLocks.ctrl,
                com.doro.terminal.shell.wd.WdModLocks.alt,
            ).forEach { stroke ->
                WdKeyInput.send(
                    wd,
                    KeyEvent(
                        if (stroke.pressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
                        stroke.keyCode,
                    ),
                )
            }
            // 锁是一次性的：发出这一组组合键之后立刻弹起（键条高亮由回调同步）。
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

    val showKeyboard: () -> Unit = {
        lorieView?.let { view ->
            // WD 画布走挂进窗口的 1x1 转发锚点；只有没有 WD 锚点时（例如 X11
            // 上游 LorieView 自己的 InputConnection）才直接对画布请求输入法。
            if (!com.doro.terminal.shell.wd.WdIme.showForHost(view)) {
                view.requestFocus()
                context.getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    val closeKeyBar = {
        keyBarVisible = false
        com.doro.terminal.shell.wd.WdModLocks.clear()
        keyBarShift = false; keyBarCtrl = false; keyBarAlt = false
    }
    BackHandler {
        if (keyBarVisible) closeKeyBar()
        else (context as? GuestAppActivity)?.finish()
    }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> onWindowState(false)
                Lifecycle.Event.ON_START -> {
                    onWindowState(true)
                    runtime?.syncClipboardFromAndroid("guestAppResume")
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(entries, launchToken, resumed) {
        if (!resumed) return@LaunchedEffect
        val target = entries.firstOrNull()?.let { GuestAppSession.targetOf(it) }
        if (!lookupDone) return@LaunchedEffect
        if (target == null) {
            if (error == null) {
                error = tr(R.string.ui_guest_app_no_exec, title)
                starting = false
            }
            return@LaunchedEffect
        }
        starting = true
        error = null
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline && attachedSurface?.isValid != true) delay(50)
        runCatching {
            withContext(Dispatchers.IO) {
                GuestAppSession.start(
                    context.applicationContext,
                    taskId,
                    target,
                    requestedWidth = attachedW,
                    requestedHeight = attachedH,
                )
            }
            runtime?.reattachLastSurface()
            activity?.markSessionStarted()
            activity?.errorStale = false
        }.onFailure { error = it.message ?: it.javaClass.simpleName }
        starting = false
    }

    LaunchedEffect(taskId, resumed) {
        if (!resumed) return@LaunchedEffect
        while (true) {
            val status = withContext(Dispatchers.IO) {
                GuestAppSession.status(context.applicationContext, taskId)
            }
            firstFrame = status.firstFrameReady
            if (!status.running && status.lastError != null && error == null) {
                error = status.lastError
                activity?.errorStale = true
            }
            delay(500)
        }
    }

    Box(Modifier.fillMaxSize().background(ComposeColor.Black)) {
        AndroidView(
            factory = { ctx ->
                LorieView(ctx).also { view ->
                    lorieView = view
                    view.setSurfaceLifecycleListener(object : LorieView.SurfaceLifecycleListener {
                        override fun onSurfaceAvailable(surface: android.view.Surface, width: Int, height: Int) {
                            lifecycle.get()?.invoke(surface, width, height)
                        }
                        override fun onSurfaceDestroyed() {
                            lifecycle.get()?.invoke(null, 0, 0)
                        }
                    })
                    val dpi = ctx.resources.displayMetrics.densityDpi
                    val wd = runtime
                    fun attachNow() {
                        val surface = view.holder.surface
                        if (!surface.isValid) {
                            if (view.isAttachedToWindow) view.postDelayed({ attachNow() }, 50)
                            return
                        }
                        if (attachedSurface === surface && attachedW == view.width && attachedH == view.height) return
                        if (wd is com.doro.terminal.shell.wd.WdRuntime) {
                            wd.attachSurfaceOwned(view, surface, view.width, view.height, dpi)
                        } else {
                            transport.attachSurface(surface, view.width, view.height, dpi)
                        }
                        if (transport.state == X11State.RUNNING_ATTACHED || transport.state == X11State.ATTACHING) {
                            attachedSurface = surface
                            attachedW = view.width
                            attachedH = view.height
                        } else {
                            attachedSurface = null
                            attachedW = 0
                            attachedH = 0
                            if (view.isAttachedToWindow) view.postDelayed({ attachNow() }, 100)
                        }
                    }
                    runtime?.let { wd ->
                        // 独立应用用自己的 guestTouchMode 键：和完整桌面的 touchMode 分开，互不同步。
                        // 独立应用是纯 Mutter 最小会话，没有 GNOME Shell 扩展写
                        // /run/linuxhub-system-control/text-input.state，拿不到文本焦点
                        // 状态，无法判断点击处是不是输入框；这里不接 onTextInputTap，
                        // 避免任意轻点就弹键盘。需要输入时用键条 ⌨ 唤出系统输入法。
                        val input = WdTouchInput(
                            wd, view, prefs,
                            touchModeKey = com.doro.terminal.shell.wd.WdSettings.GUEST_TOUCH_MODE,
                            onPinch = { keyBarVisible = !keyBarVisible },
                        )
                        view.setOnTouchListener { v, e ->
                            if (e.action == MotionEvent.ACTION_DOWN) v.requestUnbufferedDispatch(e)
                            input.handleEvent(v, e)
                        }
                        view.setOnHoverListener { v, e -> input.handleEvent(v, e) }
                        view.setOnGenericMotionListener { v, e -> input.handleEvent(v, e) }
                    }
                    runCatching { view.setZOrderOnTop(false) }
                    runCatching { view.setBackgroundColor(Color.TRANSPARENT) }
                    view.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                        if (r - l != or - ol || b - t != ob - ot) attachNow()
                    }
                    lifecycle.set { surface, _, _ ->
                        if (surface == null || !surface.isValid) {
                            attachedSurface = null
                            attachedW = 0
                            attachedH = 0
                            // 只摘自己任务挂的 Surface；后台旧任务的迟到 destroy
                            // 不能把新任务刚挂上的唯一显示链摘掉。
                            if (wd is com.doro.terminal.shell.wd.WdRuntime) {
                                wd.detachSurfaceOwned(view)
                            } else {
                                transport.detachSurface()
                            }
                        } else {
                            attachNow()
                        }
                    }
                    attachNow()
                    view.requestFocus()
                    // 画布刚抢过焦点：把 WdIme 锚点焦点拿回来（硬键盘走外部输入法）。
                    com.doro.terminal.shell.wd.WdIme.armForHardwareIme()
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        when {
            error != null -> Box(
                Modifier.fillMaxSize().padding(24.dp).background(ComposeColor.Black),
                contentAlignment = Alignment.Center,
            ) {
                FailurePanel(
                    report = failureReportFrom(error, fallbackHeadline = tr(R.string.ui_guest_app_launch_failed)),
                    onRetry = {
                        error = null
                        scope.launch {
                            val target = entries.firstOrNull()?.let { GuestAppSession.targetOf(it) }
                                ?: return@launch
                            starting = true
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    GuestAppSession.start(
                                        context.applicationContext, taskId, target,
                                        requestedWidth = attachedW, requestedHeight = attachedH,
                                    )
                                }
                                runtime?.reattachLastSurface()
                                activity?.markSessionStarted()
                            }.onFailure { error = it.message ?: it.javaClass.simpleName }
                            starting = false
                        }
                    },
                    onBack = { (context as? GuestAppActivity)?.finish() },
                )
            }
        }
        if (error == null && !(firstFrame && bootSequenceDone)) {
            DesktopBootSplash(
                modifier = Modifier.fillMaxSize(),
                onSequenceComplete = { bootSequenceDone = true },
            )
        }
        if (keyBarVisible) {
            Box(Modifier.align(Alignment.BottomCenter).imePadding().padding(bottom = 8.dp)) {
                DesktopKeyBar(
                    shiftLocked = keyBarShift,
                    ctrlLocked = keyBarCtrl,
                    altLocked = keyBarAlt,
                    onShiftChanged = {
                        keyBarShift = it
                        com.doro.terminal.shell.wd.WdModLocks.shift = it
                    },
                    onCtrlChanged = {
                        keyBarCtrl = it
                        com.doro.terminal.shell.wd.WdModLocks.ctrl = it
                    },
                    onAltChanged = {
                        keyBarAlt = it
                        com.doro.terminal.shell.wd.WdModLocks.alt = it
                    },
                    onKey = sendKey,
                    onShowKeyboard = showKeyboard,
                    onClose = closeKeyBar,
                )
            }
        }
    }
}

internal val GUEST_WINDOW_KEYS = setOf(
    "fullscreen",
    "hideCutout",
    "keepScreenOn",
    "forceOrientation",
)

/** 旧独立应用页的 guestOrientation 迁移到统一键；guestTouchMode 保留为独立应用自己的键。 */
internal fun migrateGuestLegacyPreferences(prefs: SharedPreferences) {
    val edit = prefs.edit()
    var changed = false
    if (!prefs.contains("forceOrientation") && prefs.contains("guestOrientation")) {
        prefs.getString("guestOrientation", null)?.let { edit.putString("forceOrientation", it); changed = true }
    }
    if (prefs.contains("guestOrientation")) { edit.remove("guestOrientation"); changed = true }
    // guestTouchMode 不再并进 touchMode：独立应用的鼠标模式从 208 之后独立保存。
    if (changed) edit.apply()
}

/** 旧快捷方式兼容：旧版本把 EXTRA 放在 MainActivity 的 Intent 上。 */
internal object GuestAppShortcutsCompat {
    const val EXTRA_GUEST_APP = "com.doro.terminal.shell.extra.GUEST_APP"
}
