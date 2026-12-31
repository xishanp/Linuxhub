package com.doro.terminal.shell.wd

import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Android 触摸 → anland 虚拟输入设备（guest 里没有 /dev/input，只能走协议）。
 *
 * **手势语义照搬 Termux:X11（Lorie）上游**，不是自创：
 *   `termux_x11_source/lorie/src/main/java/com/termux/x11/input/TouchInputHandler.java`
 *   - `GestureListener.onTap(pointerCount)`：1 指 = 左键，2 指 = 右键，3 指 = 中键
 *   - `GestureListener.onLongPress`：单指长按**不动就抬起** = 右键；长按后移动 = 按住左键拖拽
 *   - `GestureListener.onScroll`：2 指拖动 = 滚轮（`mSuppressCursorMovement = true`，
 *     滚动期间指针**不许动**），1 指 = 移动指针
 *   - `InputStrategyInterface.SimulatedTouchInputStrategy` / `TrackpadInputStrategy`
 *     分别对应「模拟触摸」和「触摸板」
 *
 * 滚轮刻度也用上游的：Lorie 把手指位移 / 120 换成 X11 的一个滚轮格
 * （`cmdentrypoint.c` `case 4: // BUTTON_SCROLL` → `valuator = value / 120`）。
 * 这里一格 = 10 个 wl_pointer 单位，所以 120px ≈ 一格。
 *
 * 三种模式（设置页 `touchMode`）：
 *   * `1` 触摸板（默认）：单指相对移动指针（带速度系数），轻点 = 左键
 *   * `2` 模拟触摸：指针跟手指走（绝对定位），轻点 = 左键
 *   * `3` 直接触摸（平板主力）：不合成指针，忠实镜像触摸事件；单指长按 = 右键菜单
 */
class WdTouchInput(
    private val runtime: WdRuntime,
    private val view: View,
    private val prefs: SharedPreferences,
    /**
     * 读哪个偏好键决定鼠标模式。完整桌面用 [WdSettings.TOUCH_MODE]，独立应用用
     * [WdSettings.GUEST_TOUCH_MODE]——两边各存各的，不互相改。
     */
    private val touchModeKey: String = WdSettings.TOUCH_MODE,
    /**
     * 双指捏合回调：呼出/收起桌面功能键条。
     *
     * 为什么挂在触摸管线里而不是在 Compose 上加一层手势：画布是 SurfaceView，
     * 它自己吃掉所有触摸事件，Compose 那一层在上面再挂 pointerInput 只能拿到
     * "被消费之后"的事件。捏合又必须和「双指滑动 = 滚轮」区分开，所以只能在这条
     * 已经分清单指/双指的地方判断。
     */
    private val onPinch: (() -> Unit)? = null,
    /**
     * 直接触摸模式下“单指轻点”回调。
     *
     * 只负责报告“点了一下”，是否弹软键盘由调用方根据桌面当前是否有
     * 文本输入焦点决定（见 SystemControlBridge.isTextInputFocused）。
     */
    private val onTextInputTap: (() -> Unit)? = null,
) : View.OnTouchListener {

    companion object {
        private const val TAG = "LinuxHubWD"

        /** 上游 calib：120px 手指位移 ≈ 一格滚轮（X11 侧 value/120）。 */
        private const val PX_PER_NOTCH = 120f

        /** 一格滚轮 = 10 个 wl_pointer 连续单位（clutter continuous scroll）。 */
        private const val UNITS_PER_NOTCH = 10f

        private const val TAP_SLOP_DP = 12f

        /** 两指间距相对起始值变化到这个倍数才算捏合（避免手指微抖误触）。 */
        private const val PINCH_IN_RATIO = 0.86f
        private const val PINCH_OUT_RATIO = 1.16f
    }

    init {
        // 真实键盘（USB / 蓝牙 / 外接）：走 anland 的 KEY 通道（ANLAND_DEVICE_IN_KEY）。
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        // 挂点和上游一致：MainActivity.java:205 `lorieView.setOnKeyListener(mLorieKeyListener)`
        view.setOnKeyListener { _, _, event -> WdKeyInput.send(runtime, event) }
        // 不依赖 SurfaceView 生命周期：一建好就把键盘通道挂上（Activity 级通路用）。
        WdKeyRouter.sink = { event -> WdKeyInput.send(runtime, event) }
        WdKeyRouter.releaseSink = { WdKeyInput.releaseAllForwardedKeys(runtime) }
        // 隐藏 Android 自己的鼠标指针，让 guest（GNOME）画它的光标。
        // 照抄上游 X11：
        //   EmbeddedInputController.java:40 / MainActivity.java:866
        //   view.setPointerIcon(PointerIcon.getSystemIcon(activity, PointerIcon.TYPE_NULL));
        // 不设的话，接真实鼠标后屏上会出现**两只**光标（Android 那只 + 桌面那只）。
        hideSystemPointerIcon()
    }

    /** 手机软键盘：画布是 Surface，没有 InputConnection，必须自己挂锚点。 */
    private val ime: WdIme = WdIme(runtime, view)

    /** 上游同款：把系统指针图标设成 TYPE_NULL。 */
    private fun hideSystemPointerIcon() {
        runCatching {
            view.pointerIcon = android.view.PointerIcon.getSystemIcon(
                view.context,
                android.view.PointerIcon.TYPE_NULL,
            )
        }
    }

    private val config = ViewConfiguration.get(view.context)
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val touchSlop = config.scaledTouchSlop.toFloat()
    private val tapSlopPx = TAP_SLOP_DP * view.resources.displayMetrics.density

    private var desktopW = 0f
    private var desktopH = 0f
    private var viewW = 1f
    private var viewH = 1f

    /**
     * 桌面视口矩形（View 坐标系，等价上游 Lorie 的 `inputViewport`）。
     *
     * 宿主 AHB 路径下 View 永远全屏，黑边是 native 在画布里刷出来的，View 自带的
     * 触摸坐标就包含了黑边区域。所以映射到桌面坐标前必须先减 (vpLeft, vpTop)，
     * 再按 vpW/vpH 缩放到 desktopW/desktopH —— 这就是上游
     * `LorieView.getInputTransform()` 的 `postTranslate(-left,-top)` +
     * `postScale(srcW/viewportW)`。
     *
     * native 全屏（native 模式）时 vpLeft=vpTop=0、vpW=viewW，退化成原来的线性映射。
     */
    private var vpLeft = 0f
    private var vpTop = 0f
    private var vpW = 1f
    private var vpH = 1f

    /** 本次手势是否作废（按下点落在黑边上；触控板模式不设）。 */
    private var gestureIgnored = false

    // 手势状态
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var startCX = 0f
    private var startCY = 0f
    private var lastCX = 0f
    private var lastCY = 0f
    private var moved = false
    private var longPress = false
    private var dragging = false
    private var scrolling = false
    private var maxPointers = 0

    /**
     * 一旦出现过第二根手指，本次手势剩下的时间里**不再移动指针**。
     * 上游就是这条（`mSuppressCursorMovement`）：双指滚完抬起一根手指，
     * 剩下那根不能把指针拖走，否则就是「滚轮一滚，鼠标上下乱闪」。
     */
    private var suppressPointer = false

    private var wheelX = 0f
    private var wheelY = 0f

    /** 捏合手势：起始两指间距 + 本次手势是否已经触发过（一次手势只触发一次）。 */
    private var pinchStartSpan = 0f
    private var pinchFired = false

    /** 捏合起始时两指的坐标：同向平移是滚动，只有两指相对位移才算捏合。 */
    private var pinchStartX0 = 0f
    private var pinchStartY0 = 0f
    private var pinchStartX1 = 0f
    private var pinchStartY1 = 0f

    /** 当前按下中的触摸 id：用于松手补位置 + 清理卡住的指针（X11 同款）。 */
    private val activeIds = HashSet<Int>()

    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    private var seen = 0
    private var touchTrace = 0
    private var longPressHapticFired = false

    /** One LONG_PRESS tick per gesture, shared by long-press right-click and
     * long-press-then-drag. It fires when the press becomes a long press, just
     * like Android's native context-menu feedback. */
    private fun fireLongPressHaptic() {
        if (longPressHapticFired)
            return
        longPressHapticFired = true
        runCatching {
            view.isHapticFeedbackEnabled = true
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private val longPressRunnable = Runnable {
        if (!moved && maxPointers <= 1 && !dragging) {
            longPress = true
            fireLongPressHaptic()
        }
    }

    /* ── 真实鼠标：逐行照 X11（Lorie / Termux:X11）`TouchInputHandler.HardwareMouseListener` ──
     *
     * 上游原文（TouchInputHandler.java:917-964）：
     *   boolean onTouch(View v, MotionEvent e) {
     *       if (e.getAction() == MotionEvent.ACTION_SCROLL) {
     *           float scrollY = -100 * e.getAxisValue(MotionEvent.AXIS_VSCROLL);
     *           float scrollX = -100 * e.getAxisValue(MotionEvent.AXIS_HSCROLL);
     *           mInjector.sendMouseWheelEvent(scrollX, scrollY);
     *           return true;
     *       }
     *       if (!v.hasPointerCapture()) {
     *           mRenderData.mapScreenPoint(e.getX(), e.getY(), mappedPoint);
     *           if (mRenderData.setCursorPosition(mappedPoint[0], mappedPoint[1]))
     *               mInjector.sendCursorMove(mappedPoint[0], mappedPoint[1], false);
     *       }
     *       currentBS = e.getButtonState();
     *       for (int[] button: buttons)
     *           if (isMouseButtonChanged(button[0]))
     *               mInjector.sendMouseEvent(null, button[1], mouseButtonDown(button[0]), true);
     *       savedBS = currentBS;
     *       return true;
     *   }
     *
     * 三个注入点一一对应，语义不变（我们只有 anland 协议，没有 X server）：
     *   mInjector.sendCursorMove(x, y, false)  → runtime.moveCursorTo(x, y)   —— 绝对定位
     *   mInjector.sendMouseEvent(null,b,d,true)→ runtime.button(b, d)         —— 不带坐标
     *   mInjector.sendMouseWheelEvent(x, y)    → sendMouseWheelEvent(x, y)    —— 只换单位
     *
     * **绝对定位**（`POINTER_ABSOLUTE | POINTER_SCREEN`），不是相对累加。这是上游写法。
     *
     * 入口也照上游 `MainActivity.java:200-203`：
     *   lorieParent.setOnTouchListener(... handleTouchEvent ...)
     *   lorieParent.setOnHoverListener(... handleTouchEvent ...)
     *   lorieParent.setOnGenericMotionListener(... handleTouchEvent ...)
     * 鼠标的 HOVER_MOVE 是 generic motion / hover 事件，**不走 OnTouchListener**；
     * 只挂 OnTouchListener 就会出现"必须按住左键才能拖动鼠标"。
     */
    private var savedBS = 0
    private var currentBS = 0

    /* 触控板轻触（tap-to-click）——见 trackMouseTap() 的注释。
     *
     * 轻触与物理按压的唯一可靠区别：轻触**不改变 buttonState**，按压一定改变。
     * 所以不能用「有没有 buttonState 变化」来触发点击，得反过来用它来**排除**按压。
     */
    private var tapGateTime = 0L
    private var tapGateX = 0f
    private var tapGateY = 0f
    private var tapGateMoved = false
    private var tapGateButtonHeld = false
    private var tapGateMaxPointers = 0
    /** 轻触判定上限。真轻触一般 60~150 ms；超过这个值就不再算点击（避免「按住不动松手」被当点击）。 */
    private val tapMaxMs = 220L

    private val buttons = arrayOf(
        intArrayOf(MotionEvent.BUTTON_PRIMARY, WdBridge.Input.BTN_LEFT),
        intArrayOf(MotionEvent.BUTTON_TERTIARY, WdBridge.Input.BTN_MIDDLE),
        intArrayOf(MotionEvent.BUTTON_SECONDARY, WdBridge.Input.BTN_RIGHT),
    )

    private fun isMouseButtonChanged(mask: Int): Boolean =
        (savedBS and mask) != (currentBS and mask)

    private fun mouseButtonDown(mask: Int): Boolean =
        ((currentBS and mask) != 0)

    /**
     * 上游判据（TouchInputHandler.java:340-346）：
     *   toolType == TOOL_TYPE_MOUSE
     *   || (source & SOURCE_MOUSE) == SOURCE_MOUSE
     *   || (source & SOURCE_MOUSE_RELATIVE) == SOURCE_MOUSE_RELATIVE
     */
    private fun isMouseEvent(e: MotionEvent): Boolean =
        e.getToolType(e.actionIndex) == MotionEvent.TOOL_TYPE_MOUSE ||
            (e.source and android.view.InputDevice.SOURCE_MOUSE) ==
            android.view.InputDevice.SOURCE_MOUSE ||
            (e.source and android.view.InputDevice.SOURCE_MOUSE_RELATIVE) ==
            android.view.InputDevice.SOURCE_MOUSE_RELATIVE

    /** `mRenderData.setCursorPosition(x, y)`：位置没变就返回 false（不重复注入）。 */
    private fun setCursorPosition(x: Float, y: Float): Boolean {
        val cur = runtime.cursor()
        return cur == null || cur.first != x || cur.second != y
    }

    /** `mInjector.sendCursorMove(x, y, relative=false)`。 */
    private fun sendCursorMove(x: Float, y: Float) {
        runtime.moveCursorTo(x, y)
    }

    /** `mInjector.sendMouseEvent(null, button, down, relative=true)`：不带坐标。 */
    private fun sendMouseEvent(button: Int, down: Boolean) {
        runtime.button(button, down)
    }

    /**
     * `mInjector.sendMouseWheelEvent(distanceX, distanceY)`。
     * 只做单位换算，公式沿用上游 `-100 * getAxisValue(...)`：
     *   X11 侧：valuator = distance / 120（一格 120，cmdentrypoint.c:371）
     *   我们侧：clutter 一格 = 10 连续单位 + 1 整格（meta-anland-input.c:handle_pointer_axis）
     * 符号：XI2 正值 = 向上滚，clutter 正值 = 向下滚 → 取反。
     */
    private fun sendMouseWheelEvent(distanceX: Float, distanceY: Float) {
        if (distanceY != 0f) {
            val notches = -distanceY / 100f
            runtime.scrollUnits(notches * 10f, notches.toInt(), WdBridge.Input.AXIS_VERTICAL)
        }
        if (distanceX != 0f) {
            val notches = -distanceX / 100f
            runtime.scrollUnits(notches * 10f, notches.toInt(), WdBridge.Input.AXIS_HORIZONTAL)
        }
    }

    private fun handleMouse(e: MotionEvent): Boolean {
        hideSystemPointerIcon()
        if (e.action == MotionEvent.ACTION_SCROLL) {
            val scrollY = -100 * e.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val scrollX = -100 * e.getAxisValue(MotionEvent.AXIS_HSCROLL)
            sendMouseWheelEvent(scrollX, scrollY)
            return true
        }

        if (desktopW <= 0f || viewW <= 0f) refreshGeometry()
        // if (!v.hasPointerCapture()) —— 我们不启用 Android 指针捕获，这一支恒成立
        val mx = clampX(toDesktopX(e.x))
        val my = clampY(toDesktopY(e.y))
        if (setCursorPosition(mx, my)) sendCursorMove(mx, my)

        currentBS = e.buttonState
        // 物理按压一定带来 buttonState 变化；轻触不会。这条差异是下面判定轻触的依据。
        val bsChanged = currentBS != savedBS
        for (button in buttons)
            if (isMouseButtonChanged(button[0]))
                sendMouseEvent(button[1], mouseButtonDown(button[0]))
        savedBS = currentBS
        trackMouseTap(e, bsChanged)
        return true
    }

    /**
     * 触控板轻触 → 点击（issue #18）。
     *
     * Android 把触控板的轻触合成为**普通** `ACTION_DOWN / ACTION_UP`，全程 `buttonState` 不变，
     * 而上面那段注入只认 `buttonState` 变化 —— 所以轻触永远不产生点击（指针会动、点不了）。
     *
     * 判据（与上游 Termux:X11 的 tap→click 同构）：
     *   * 按下到抬起之间没有超过 touchSlop 的位移
     *   * 期间没有任何 buttonState 变化（有 = 物理按压，交给上面那段）
     *   * 时长 < [tapMaxMs]
     * 满足则合成一次点击：`maxPointers >= 2` → 右键（双指轻触），否则左键。
     *
     * 单击不做双击合流：触控板轻触双击由系统/应用侧判定即可，这里注入两次完整点击。
     */
    private fun trackMouseTap(e: MotionEvent, bsChanged: Boolean) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapGateTime = SystemClock.uptimeMillis()
                tapGateX = e.x
                tapGateY = e.y
                tapGateMoved = false
                // 按下这一瞬间就已经有键held（真按压/拖拽）→ 本次手势不可能是轻触
                tapGateButtonHeld = bsChanged || currentBS != 0
                tapGateMaxPointers = 1
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE -> {
                tapGateMaxPointers = max(tapGateMaxPointers, e.pointerCount)
                if (bsChanged) tapGateButtonHeld = true
                if (!tapGateMoved &&
                    (abs(e.x - tapGateX) > touchSlop || abs(e.y - tapGateY) > touchSlop)
                ) tapGateMoved = true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                tapGateMaxPointers = max(tapGateMaxPointers, e.pointerCount)
                if (bsChanged) tapGateButtonHeld = true
            }
            MotionEvent.ACTION_UP -> {
                val quick = tapGateTime != 0L && SystemClock.uptimeMillis() - tapGateTime < tapMaxMs
                if (quick && !tapGateMoved && !tapGateButtonHeld) {
                    val right = tapGateMaxPointers >= 2
                    Log.i(TAG, "touchpad tap -> ${if (right) "BTN_RIGHT" else "BTN_LEFT"}")
                    click(if (right) WdBridge.Input.BTN_RIGHT else WdBridge.Input.BTN_LEFT)
                }
                tapGateTime = 0L
                tapGateMaxPointers = 0
            }
            MotionEvent.ACTION_CANCEL -> {
                tapGateTime = 0L
                tapGateMaxPointers = 0
                tapGateMoved = false
                tapGateButtonHeld = false
            }
        }
    }


    private fun mode(): String = prefs.getString(touchModeKey, "1") ?: "1"

    private fun speedFactor(): Float =
        (WdSettings.pointerSpeedFactor(prefs).coerceIn(20, 400)) / 100f

    private fun refreshGeometry() {
        viewW = view.width.coerceAtLeast(1).toFloat()
        viewH = view.height.coerceAtLeast(1).toFloat()
        val st = runtime.status()
        var dw = if (st.width > 0) st.width.toFloat() else viewW
        var dh = if (st.height > 0) st.height.toFloat() else viewH
        // status() 可能停在会话启动那一刻的尺寸：attachSurface 之后 view 转成横屏，
        // 但没人再调用 resize()，于是 status 仍是 1080x2362、view 已是 2362x1080。
        // 此时 scaleTouchpad 会算出 sx=0.46 / sy=2.19，指针纵向快 4.7 倍 = 竖屏手感。
        // WD producer 的缓冲尺寸就是 surface 尺寸，所以横竖关系相反时以 view 为准。
        if ((dw > dh) != (viewW > viewH)) {
            val t = dw
            dw = dh
            dh = t
            Log.i(TAG, "geom fix: status=${st.width}x${st.height} 与 view 横竖相反，按 view 取 ${dw.toInt()}x${dh.toInt()}")
        }
        desktopW = dw
        desktopH = dh
        // 与 native 同一个视口函数（WdRuntime.applyViewport → WdGeometry.viewportRect）：
        // 渲染画到哪一块，触摸就按哪一块减偏移+缩放。
        val r = WdGeometry.viewportRect(
            prefs,
            viewW.toInt().coerceAtLeast(1), viewH.toInt().coerceAtLeast(1),
            desktopW.toInt().coerceAtLeast(1), desktopH.toInt().coerceAtLeast(1),
        )
        vpLeft = r[0].toFloat()
        vpTop = r[1].toFloat()
        vpW = (r[2] - r[0]).coerceAtLeast(1).toFloat()
        vpH = (r[3] - r[1]).coerceAtLeast(1).toFloat()
        // HUSK_DIAG: 指针映射诊断——一次把 view / 桌面 / 设置全打出来，
        // 用来判定“指针只能到屏幕中间”是哪个数少了一半。
        Log.i(TAG, "geom view=${viewW.toInt()}x${viewH.toInt()} " +
            "status=${st.width}x${st.height} " +
            "desktop=${desktopW.toInt()}x${desktopH.toInt()} " +
            "vp=[${vpLeft.toInt()},${vpTop.toInt()} ${vpW.toInt()}x${vpH.toInt()}] " +
            "mode=${mode()} scaleTouchpad=${WdSettings.scaleTouchpad(prefs)} " +
            "speed=${speedFactor()} resMode=${WdSettings.displayResolutionMode(prefs)} " +
            "displayScale=${WdSettings.displayScale(prefs)} " +
            "exact=${WdSettings.displayResolutionExact(prefs)}")
    }

    /** 触摸点是否落在桌面视口内（黑边不算）。 */
    private fun insideViewport(x: Float, y: Float): Boolean =
        x >= vpLeft && x < vpLeft + vpW && y >= vpTop && y < vpTop + vpH

    private fun toDesktopX(x: Float): Float = (x - vpLeft) * desktopW / vpW
    private fun toDesktopY(y: Float): Float = (y - vpTop) * desktopH / vpH
    private fun clampX(x: Float): Float = if (desktopW > 0f) x.coerceIn(0f, desktopW) else x
    private fun clampY(y: Float): Float = if (desktopH > 0f) y.coerceIn(0f, desktopH) else y

    private fun click(button: Int) {
        runtime.button(button, true)
        runtime.button(button, false)
    }

    private fun releaseHeldButton() {
        if (dragging) {
            runtime.button(WdBridge.Input.BTN_LEFT, false)
            dragging = false
        }
    }

    private fun centroid(e: MotionEvent, axisX: Boolean): Float {
        var sum = 0f
        for (i in 0 until e.pointerCount) sum += if (axisX) e.getX(i) else e.getY(i)
        return sum / e.pointerCount
    }

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        if (seen++ < 3 || seen % 300 == 0 ||
            e.actionMasked == MotionEvent.ACTION_UP ||
            e.actionMasked == MotionEvent.ACTION_CANCEL ||
            e.actionMasked == MotionEvent.ACTION_POINTER_UP
        ) {
            Log.i(TAG, "touch #$seen action=${e.actionMasked} ptr=${e.pointerCount} mode=${mode()} " +
                "x=${e.x.toInt()} y=${e.y.toInt()}")
        }
        if (isMouseEvent(e)) return handleMouse(e)
        if (mode() == "3") return rawTouch(e)   // 直接触摸：忠实镜像，见 rawTouch()

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(e)
            MotionEvent.ACTION_POINTER_DOWN -> onPointerDown(e)
            MotionEvent.ACTION_MOVE -> onMove(e)
            MotionEvent.ACTION_POINTER_UP -> onPointerUp(e)
            MotionEvent.ACTION_UP -> onUp(e)
            MotionEvent.ACTION_CANCEL -> onCancel()
        }
        return true
    }

    /**
     * 唯一入口，照上游 `MainActivity.java:196-205`：
     *   lorieParent.setOnTouchListener((v, e) -> mInputHandler.handleTouchEvent(...));
     *   lorieParent.setOnHoverListener((v, e) -> mInputHandler.handleTouchEvent(...));
     *   lorieParent.setOnGenericMotionListener((v, e) -> mInputHandler.handleTouchEvent(...));
     * 触摸 / 悬停 / 通用运动（含鼠标移动、滚轮）全部走这一个口，行为才和 X11 一致。
     */
    fun handleEvent(v: View, e: MotionEvent): Boolean {
        // 照上游 TouchInputHandler.java:330-331 —— 触摸一落下就把焦点抢到画布上，
        // 键盘事件才会送到 view 的 OnKeyListener（否则被上层窗口/输入法吞掉）。
        // 上游 handleTouchEvent 第一句：if (event.getDeviceId() >= 0)
        //     mInjector.releaseStuckModifiers(event.getMetaState());
        if (e.deviceId >= 0) WdKeyInput.releaseStuckModifiers(runtime, e.metaState)
        // 照上游 TouchInputHandler.java:330-331 —— 触摸一落下就把焦点抢到画布上，
        // 键盘事件才会送到 view 的 OnKeyListener（否则被上层窗口/输入法吞掉）。
        // 焦点由 WdIme 的 1x1 锚点常驻持有：左滑弹出的输入法把文字交给它，
        // 再经 INPUT_TYPE_TEXT_INPUT 送进 guest。这里不再抢焦点、不弹键盘。
        return onTouch(v, e)
    }

    private fun onDown(e: MotionEvent) {
        refreshGeometry()
        // 黑边不吃触摸：模拟触摸（mode 2）按下点落在桌面视口外时整个手势作废。
        // 触控板（mode 1）整屏都是触摸板面，本来就允许从黑边开始推指针。
        gestureIgnored = mode() != "1" && !insideViewport(e.x, e.y)
        downTime = SystemClock.uptimeMillis()
        downX = e.x
        downY = e.y
        lastX = e.x
        lastY = e.y
        startCX = e.x
        startCY = e.y
        lastCX = e.x
        lastCY = e.y
        moved = false
        longPress = false
        dragging = false
        scrolling = false
        maxPointers = 1
        longPressHapticFired = false
        suppressPointer = false
        wheelX = 0f
        wheelY = 0f
        pinchStartSpan = 0f
        pinchFired = false
        if (gestureIgnored) return
        view.postDelayed(longPressRunnable, longPressTimeout)
        if (mode() != "1") runtime.moveCursorTo(
            clampX(toDesktopX(e.x)),
            clampY(toDesktopY(e.y)),
        )
    }

    private fun onPointerDown(e: MotionEvent) {
        if (gestureIgnored) return
        maxPointers = max(maxPointers, e.pointerCount)
        view.removeCallbacks(longPressRunnable)
        longPress = false
        // 双指落下 = 滚轮手势；指针整体封死，直到所有手指抬起。
        suppressPointer = true
        releaseHeldButton()
        startCX = centroid(e, true)
        startCY = centroid(e, false)
        lastCX = startCX
        lastCY = startCY
        scrolling = false
        wheelX = 0f
        wheelY = 0f
        pinchStartSpan = spanBetween(e)
        pinchFired = false
        pinchStartX0 = e.getX(0)
        pinchStartY0 = e.getY(0)
        pinchStartX1 = e.getX(1)
        pinchStartY1 = e.getY(1)
    }

    private fun onMove(e: MotionEvent) {
        if (gestureIgnored) return
        if (e.pointerCount >= 2) {
            // 捏合优先于滚轮：捏合期间不再发任何滚轮/指针事件
            if (pinchDetected(e)) return
            val cx = centroid(e, true)
            val cy = centroid(e, false)
            if (!scrolling) {
                if (abs(cx - startCX) > touchSlop || abs(cy - startCY) > touchSlop) {
                    scrolling = true
                    moved = true
                } else {
                    lastCX = cx
                    lastCY = cy
                    return
                }
            }
            // 手指向上/左（dxPx/dyPx > 0）→ 正的 axis 值 = Wayland/Clutter 向下滚动 → 内容跟着手指走。
            // 自然滚动（默认开）= 内容跟手；关掉后两个轴一起取反 = 传统滚轮方向。
            val dir = if (WdSettings.naturalScroll(prefs)) 1f else -1f
            val dxPx = (lastCX - cx) * dir
            val dyPx = (lastCY - cy) * dir
            lastCX = cx
            lastCY = cy
            handleWheel(dxPx, dyPx)
            return
        }

        val dx = e.x - lastX
        val dy = e.y - lastY
        lastX = e.x
        lastY = e.y

        if (!moved && (abs(e.x - downX) > touchSlop || abs(e.y - downY) > touchSlop)) {
            moved = true
            view.removeCallbacks(longPressRunnable)
        }

        if (longPress && !dragging && !suppressPointer) {
            dragging = true
            fireLongPressHaptic()
            runtime.button(WdBridge.Input.BTN_LEFT, true)
        }

        if (suppressPointer) return

        if (mode() == "1") {
            val speed = speedFactor()
            // 与 X11 的 scaleTouchpad 同一个开关：关掉就是 1:1 像素，不按
            // 视图→桌面 的比例放大。
            // 视口内 1 个屏幕像素对应 desktopW/vpW 个桌面像素（黑边不算进桌面）。
            val scale = if (WdSettings.scaleTouchpad(prefs)) desktopW / vpW to desktopH / vpH else 1f to 1f
            runtime.moveCursorBy(
                dx * speed * scale.first,
                dy * speed * scale.second,
                desktopW,
                desktopH,
            )
        } else {
            // 模拟触摸：拖到黑边就钳在视口边缘（与上游 mapScreenPoint + clamp 一致）。
            runtime.moveCursorTo(
                clampX(toDesktopX(e.x)),
                clampY(toDesktopY(e.y)),
            )
        }
    }

    /**
     * 双指捏合 = 呼出/收起功能键条。
     *
     * 只认「两指间距」的变化：同向平移仍然是滚轮（质心在动、间距不变），
     * 捏合要求两指互相靠近/分开。一旦认定，这次手势剩下的 MOVE/UP 都不再
     * 发滚轮 —— 否则"捏一下顺带滚一屏"，比没有手势更难用。
     *
     * 光看间距比例不够：正常双指滑动时两指不会完全同步，间距漂个 16% 很常见，
     * 以前就这么把键条呼出来了（用户实测：正常滑动键条突然冒出）。所以再加一道
     * 方向判据：两指位移点积为正 = 同向在滑（滚动）→ 不呼键条；只有两指都动过
     * 且方向相反（捏合/张开）才认。直接触摸的 rawPinchDetected 是同一条判据。
     */
    private fun pinchDetected(e: MotionEvent): Boolean {
        if (pinchFired) return true
        if (pinchStartSpan <= 0f || e.pointerCount < 2) return false
        val span = spanBetween(e)
        if (span <= 0f) return false
        val ratio = span / pinchStartSpan
        if (ratio >= PINCH_IN_RATIO && ratio <= PINCH_OUT_RATIO) return false

        val dx0 = e.getX(0) - pinchStartX0
        val dy0 = e.getY(0) - pinchStartY0
        val dx1 = e.getX(1) - pinchStartX1
        val dy1 = e.getY(1) - pinchStartY1
        val moved0 = dx0 * dx0 + dy0 * dy0 > touchSlop * touchSlop
        val moved1 = dx1 * dx1 + dy1 * dy1 > touchSlop * touchSlop
        // 两指同向平移是滚动（手指竖着并排也一样）：位移点积为正一律不算捏合。
        // 必须两指都真的动了、而且方向相反（互相靠近/分开），才认成捏合。
        if (!moved0 || !moved1 || dx0 * dx1 + dy0 * dy1 >= 0f) return false

        pinchFired = true
        scrolling = true
        suppressPointer = true
        onPinch?.invoke()
        return true
    }

    private fun spanBetween(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return sqrt(dx * dx + dy * dy)
    }

    /**
     * 滚轮：按上游刻度换算成连续值 + 整格数，横竖两个轴都发。
     * 小数部分累积到下一次，避免慢慢滚的时候丢掉零头。
     */
    private fun handleWheel(dxPx: Float, dyPx: Float) {
        val unitsPerPx = UNITS_PER_NOTCH / PX_PER_NOTCH
        if (dxPx != 0f) {
            wheelX += dxPx * unitsPerPx
            val units = wheelX
            val discrete = (units / UNITS_PER_NOTCH).toInt()
            wheelX -= discrete * UNITS_PER_NOTCH
            runtime.scrollUnits(units, discrete, WdBridge.Input.AXIS_HORIZONTAL)
        }
        if (dyPx != 0f) {
            wheelY += dyPx * unitsPerPx
            val units = wheelY
            val discrete = (units / UNITS_PER_NOTCH).toInt()
            wheelY -= discrete * UNITS_PER_NOTCH
            runtime.scrollUnits(units, discrete, WdBridge.Input.AXIS_VERTICAL)
        }
    }

    private fun onPointerUp(e: MotionEvent) {
        maxPointers = max(maxPointers, e.pointerCount)
    }

    private fun onUp(e: MotionEvent) {
        view.removeCallbacks(longPressRunnable)
        if (gestureIgnored) {
            gestureIgnored = false
            moved = false
            longPress = false
            dragging = false
            scrolling = false
            suppressPointer = false
            maxPointers = 0
            return
        }
        val quick = SystemClock.uptimeMillis() - downTime < longPressTimeout

        when {
            longPress && !moved && !scrolling -> click(WdBridge.Input.BTN_RIGHT)
            dragging -> releaseHeldButton()
            scrolling -> Unit
            quick && maxPointers >= 3 -> click(WdBridge.Input.BTN_MIDDLE)
            quick && maxPointers == 2 -> click(WdBridge.Input.BTN_RIGHT)
            quick && !moved -> {
                tapLeft()
                onTextInputTap?.invoke()
            }
        }
        moved = false
        longPress = false
        dragging = false
        scrolling = false
        suppressPointer = false
        maxPointers = 0
    }

    private fun tapLeft() {
        val now = SystemClock.uptimeMillis()
        val cur = runtime.cursor()
        if (cur != null) {
            val sameSpot = abs(cur.first - lastTapX) < tapSlopPx && abs(cur.second - lastTapY) < tapSlopPx
            if (now - lastTapTime < ViewConfiguration.getDoubleTapTimeout() && sameSpot) {
                // 第二下回到第一下的位置，X 侧才认成双击
                runtime.moveCursorTo(lastTapX, lastTapY)
                lastTapTime = 0L
                click(WdBridge.Input.BTN_LEFT)
                return
            }
            lastTapX = cur.first
            lastTapY = cur.second
        }
        lastTapTime = now
        click(WdBridge.Input.BTN_LEFT)
    }

    private fun onCancel() {
        view.removeCallbacks(longPressRunnable)
        releaseHeldButton()
        gestureIgnored = false
        moved = false
        longPress = false
        scrolling = false
        suppressPointer = false
        maxPointers = 0
    }

    /* ── 直接触摸（设置里的 touchMode = 3）──────────────────────────────────
     *
     * 1:1 对齐 Termux:X11（Lorie）的直接触摸路径：
     *   InputStrategyInterface.NullInputStrategy 不把触摸翻译成鼠标事件，只把
     *   MotionEvent 原样送给合成器；合成器/客户端负责点击、拖动和窗口移动。
     *   除双指捏合呼出小键盘外不再翻译任何手势；单指点击、拖动、
     *   滚动、选择全部由 Mutter 与桌面应用原生处理。
     *
     * 和 InputEventSender.sendTouchEvent() 对齐的事件顺序：
     *   - MOVE：只发当前 MotionEvent 里的每个 pointer 的 Update，不遍历 historical samples；
     *   - 非 MOVE：只处理 actionIndex；DOWN/POINTER_DOWN → Begin；
     *     其余（UP/POINTER_UP/CANCEL）→ 先 Update(最终坐标) 再 End(最终坐标)；
     *   - 一个 MotionEvent 的点放进同一批，末尾只发一次 TOUCH_FRAME，Update 和 End 不拆帧。
     * 坐标映射也与 X11 一致：先线性映射，再 (int) 截断并 clamp。
     */

    /** id → 最后已知的桌面坐标；只用于 X11 同款“Android 偶尔不发 UP”的收尾。 */
    private val rawLastPos = HashMap<Int, FloatArray>()

    private var rawFrameDirty = false
    /** 双指捏合：只在直接触摸流里本地判断，触发后截断整个触控序列。 */
    private var rawPinchStartSpan = 0f
    private var rawPinchStartX0 = 0f
    private var rawPinchStartY0 = 0f
    private var rawPinchStartX1 = 0f
    private var rawPinchStartY1 = 0f
    private var rawPinchFired = false
    private var rawSuppressAfterPinch = false

    /** 直接触摸的轻点识别：单指、无位移、短按，且期间没有捏合。 */
    private var rawTapDownTime = 0L
    private var rawTapDownX = 0f
    private var rawTapDownY = 0f
    private var rawTapMoved = false
    private var rawTapMultiTouch = false

    /** 直接触摸：按下点落在黑边上 → 整个手势作废；黑边里落下的额外手指也单独忽略。 */
    private var rawGestureIgnored = false
    private val rawIgnoredIds = HashSet<Int>()

    /**
     * 直接触摸的坐标换算：先减视口偏移、再按视口尺寸缩放到桌面，最后 clamp。
     * 拖到黑边里 = 钳在桌面边缘（上游 InputEventSender 同样是 `mapScreenPoint` 后 clamp）。
     */
    private fun rawMapX(x: Float): Float {
        val max = desktopW.toInt().coerceAtLeast(0)
        if (vpW <= 0f || max <= 0) return 0f
        return ((x - vpLeft) * desktopW / vpW).toInt().coerceIn(0, max).toFloat()
    }

    private fun rawMapY(y: Float): Float {
        val max = desktopH.toInt().coerceAtLeast(0)
        if (vpH <= 0f || max <= 0) return 0f
        return ((y - vpTop) * desktopH / vpH).toInt().coerceIn(0, max).toFloat()
    }

    private fun rawFlushFrame() {
        if (rawFrameDirty) {
            runtime.touchFrame()
            rawFrameDirty = false
        }
    }

    private fun resetRawPinchState() {
        rawPinchStartSpan = 0f
        rawPinchStartX0 = 0f
        rawPinchStartY0 = 0f
        rawPinchStartX1 = 0f
        rawPinchStartY1 = 0f
        rawPinchFired = false
        rawSuppressAfterPinch = false
    }

    /** 关闭当前所有直接触摸点；捏合截断时用最新事件坐标，避免后端留下未结束的 touch slot。 */
    private fun endRawTouches(current: HashMap<Int, FloatArray>? = null) {
        for (id in activeIds.toList()) {
            val pos = current?.get(id) ?: rawLastPos[id] ?: continue
            runtime.touchMove(pos[0], pos[1], id)
            runtime.touchUp(pos[0], pos[1], id)
            rawFrameDirty = true
            activeIds.remove(id)
            rawLastPos.remove(id)
        }
    }

    private fun rawPinchDetected(e: MotionEvent): Boolean {
        if (rawPinchFired || e.pointerCount != 2 || rawPinchStartSpan <= 0f) return false
        val span = spanBetween(e)
        if (span <= 0f) return false
        val ratio = span / rawPinchStartSpan
        if (ratio >= PINCH_IN_RATIO && ratio <= PINCH_OUT_RATIO) return false

        // 同向双指是滚动/滑动手势；只有两指位移明显相反才是捏合，
        // 否则双指上滑时手指间距的小漂移会被误判成捏合。
        val dx0 = e.getX(0) - rawPinchStartX0
        val dy0 = e.getY(0) - rawPinchStartY0
        val dx1 = e.getX(1) - rawPinchStartX1
        val dy1 = e.getY(1) - rawPinchStartY1
        val moved0 = dx0 * dx0 + dy0 * dy0 > touchSlop * touchSlop
        val moved1 = dx1 * dx1 + dy1 * dy1 > touchSlop * touchSlop
        if (moved0 && moved1 && dx0 * dx1 + dy0 * dy1 >= 0f) return false
        return true
    }

    private fun rawTouch(e: MotionEvent): Boolean {
        val action = e.actionMasked

        if (action == MotionEvent.ACTION_DOWN) {
            refreshGeometry()
            resetRawPinchState()
            rawTapDownTime = e.eventTime
            rawTapDownX = e.getX(0)
            rawTapDownY = e.getY(0)
            rawTapMoved = false
            rawTapMultiTouch = false
            rawIgnoredIds.clear()
            // 黑边不吃直接触摸：按在黑边上 = 整个手势丢弃，不发 DOWN。
            // （和上游一致：视口外的点 `getInputTransform` 映射后落在桌面外 → 丢弃）
            rawGestureIgnored = !insideViewport(e.getX(0), e.getY(0))
            // 上一次手势如果因 Android 丢 UP 而残留，先按最后坐标收掉，避免复用的 slot 卡死。
            if (activeIds.isNotEmpty()) {
                endRawTouches()
            }
            if (rawGestureIgnored) return true
        }

        if (rawGestureIgnored) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                rawGestureIgnored = false
                rawIgnoredIds.clear()
            }
            return true
        }

        // 捏合已经呼出/收起小键盘：本次手势剩余 MOVE/UP 全部截断，
        // 但不能在 POINTER_UP 就提前解除，否则残留的那一根手指会继续送给桌面。
        if (rawSuppressAfterPinch) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                resetRawPinchState()
            }
            rawFlushFrame()
            return true
        }

        if (action == MotionEvent.ACTION_MOVE) {
            if (e.pointerCount > 1) rawTapMultiTouch = true
            if (!rawTapMoved) {
                val dx = e.getX(0) - rawTapDownX
                val dy = e.getY(0) - rawTapDownY
                if (dx * dx + dy * dy > touchSlop * touchSlop) rawTapMoved = true
            }
            if (rawIgnoredIds.isEmpty() && rawPinchDetected(e)) {
                val current = HashMap<Int, FloatArray>(e.pointerCount)
                for (i in 0 until e.pointerCount) {
                    current[e.getPointerId(i)] = floatArrayOf(
                        rawMapX(e.getX(i)),
                        rawMapY(e.getY(i)),
                    )
                }
                endRawTouches(current)
                rawPinchFired = true
                rawSuppressAfterPinch = true
                rawFlushFrame()
                Log.i(TAG, "rawTouch pinch -> toggle key bar")
                onPinch?.invoke()
                return true
            }

            val present = HashSet<Int>(e.pointerCount)
            for (i in 0 until e.pointerCount) {
                val id = e.getPointerId(i)
                if (rawIgnoredIds.contains(id)) continue
                present.add(id)
                val viewX = e.getX(i)
                val viewY = e.getY(i)
                val x = rawMapX(viewX)
                val y = rawMapY(viewY)
                rawLastPos[id] = floatArrayOf(x, y)
                runtime.touchMove(x, y, id)
                rawFrameDirty = true
            }

            // X11 的“Android 偶尔不发 UP”兜底：只清掉当前 MotionEvent 里不存在的手指。
            for (id in activeIds.filterNot { present.contains(it) }) {
                val pos = rawLastPos[id] ?: continue
                runtime.touchUp(pos[0], pos[1], id)
                rawFrameDirty = true
                activeIds.remove(id)
                rawLastPos.remove(id)
            }
        } else {
            val index = e.actionIndex
            val id = e.getPointerId(index)
            val x = rawMapX(e.getX(index))
            val y = rawMapY(e.getY(index))
            when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (action == MotionEvent.ACTION_POINTER_DOWN) {
                        rawTapMultiTouch = true
                        if (e.pointerCount == 2) {
                            rawPinchStartSpan = spanBetween(e)
                            rawPinchStartX0 = e.getX(0)
                            rawPinchStartY0 = e.getY(0)
                            rawPinchStartX1 = e.getX(1)
                            rawPinchStartY1 = e.getY(1)
                        } else {
                            rawPinchStartSpan = 0f
                        }
                        rawPinchFired = false
                    }
                    if (action == MotionEvent.ACTION_POINTER_DOWN &&
                        !insideViewport(e.getX(index), e.getY(index))
                    ) {
                        // 落在黑边上的额外手指不送进桌面（也不进 activeIds，
                        // 否则它的 UP 会把一个不存在的 slot 收掉）。
                        rawIgnoredIds.add(id)
                        rawFlushFrame()
                        return true
                    }
                    activeIds.add(id)
                    rawLastPos[id] = floatArrayOf(x, y)
                    runtime.touchDown(x, y, id)
                    rawFrameDirty = true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                    if (rawIgnoredIds.remove(id)) {
                        // 被忽略的手指不发任何事件；但 CANCEL 仍要把其余按下中的手指收掉。
                        if (action == MotionEvent.ACTION_CANCEL) {
                            endRawTouches()
                            resetRawPinchState()
                            rawIgnoredIds.clear()
                            rawGestureIgnored = false
                            rawFrameDirty = true
                        }
                        rawFlushFrame()
                        return true
                    }
                    activeIds.remove(id)
                    rawLastPos.remove(id)
                    // InputEventSender.sendTouchEvent(): End 之前先发同坐标 Update，
                    // 两条事件留在同一批里，由下面唯一的 TOUCH_FRAME 收尾。
                    runtime.touchMove(x, y, id)
                    runtime.touchUp(x, y, id)
                    rawFrameDirty = true

                    if (action == MotionEvent.ACTION_UP) {
                        resetRawPinchState()
                    } else if (action == MotionEvent.ACTION_POINTER_UP) {
                        rawPinchStartSpan = 0f
                    } else if (action == MotionEvent.ACTION_CANCEL) {
                        // Android 的 CANCEL 只带 actionIndex；把其余已按下 pointer 一并结束，
                        // 防止 Anland 的 touch slot 泄漏。
                        endRawTouches()
                        resetRawPinchState()
                        rawIgnoredIds.clear()
                        rawGestureIgnored = false
                    }
                }
            }
        }

        rawFlushFrame()
        if (action == MotionEvent.ACTION_UP &&
            !rawTapMoved && !rawTapMultiTouch && !rawPinchFired &&
            e.eventTime - rawTapDownTime in 0..450L
        ) {
            onTextInputTap?.invoke()
        }
        return true
    }
}
