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
     * 双指捏合回调：呼出/收起桌面功能键条。
     *
     * 为什么挂在触摸管线里而不是在 Compose 上加一层手势：画布是 SurfaceView，
     * 它自己吃掉所有触摸事件，Compose 那一层在上面再挂 pointerInput 只能拿到
     * "被消费之后"的事件。捏合又必须和「双指滑动 = 滚轮」区分开，所以只能在这条
     * 已经分清单指/双指的地方判断。
     */
    private val onPinch: (() -> Unit)? = null,
) : View.OnTouchListener {

    companion object {
        private const val TAG = "LinuxHubWD"

        /** 上游 calib：120px 手指位移 ≈ 一格滚轮（X11 侧 value/120）。 */
        private const val PX_PER_NOTCH = 120f

        /** 一格滚轮 = 10 个 wl_pointer 连续单位（clutter continuous scroll）。 */
        private const val UNITS_PER_NOTCH = 10f

        private const val TAP_SLOP_DP = 12f

        /** 两指间距相对起始值变化到这个倍数才算捏合（避免手指微抖误触）。 */
        private const val PINCH_IN_RATIO = 0.72f
        private const val PINCH_OUT_RATIO = 1.38f
    }

    init {
        // 真实键盘（USB / 蓝牙 / 外接）：走 anland 的 KEY 通道（ANLAND_DEVICE_IN_KEY）。
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        // 挂点和上游一致：MainActivity.java:205 `lorieView.setOnKeyListener(mLorieKeyListener)`
        view.setOnKeyListener { _, _, event -> WdKeyInput.send(runtime, event) }
        // 不依赖 SurfaceView 生命周期：一建好就把键盘通道挂上（Activity 级通路用）。
        WdKeyRouter.sink = { event -> WdKeyInput.send(runtime, event) }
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


    private fun mode(): String = WdSettings.touchMode(prefs)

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
        // HUSK_DIAG: 指针映射诊断——一次把 view / 桌面 / 设置全打出来，
        // 用来判定“指针只能到屏幕中间”是哪个数少了一半。
        Log.i(TAG, "geom view=${viewW.toInt()}x${viewH.toInt()} " +
            "status=${st.width}x${st.height} " +
            "desktop=${desktopW.toInt()}x${desktopH.toInt()} " +
            "mode=${mode()} scaleTouchpad=${WdSettings.scaleTouchpad(prefs)} " +
            "speed=${speedFactor()} resMode=${WdSettings.displayResolutionMode(prefs)} " +
            "displayScale=${WdSettings.displayScale(prefs)} " +
            "exact=${WdSettings.displayResolutionExact(prefs)}")
    }

    private fun toDesktopX(x: Float): Float = x * desktopW / viewW
    private fun toDesktopY(y: Float): Float = y * desktopH / viewH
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
        view.postDelayed(longPressRunnable, longPressTimeout)
        if (mode() != "1") runtime.moveCursorTo(toDesktopX(e.x), toDesktopY(e.y))
    }

    private fun onPointerDown(e: MotionEvent) {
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
    }

    private fun onMove(e: MotionEvent) {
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
            // 手指向上/左 → 内容往下/右 走，对应正的 axis 值
            val dxPx = lastCX - cx
            val dyPx = lastCY - cy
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
            val scale = if (WdSettings.scaleTouchpad(prefs)) desktopW / viewW to desktopH / viewH else 1f to 1f
            runtime.moveCursorBy(
                dx * speed * scale.first,
                dy * speed * scale.second,
                desktopW,
                desktopH,
            )
        } else {
            runtime.moveCursorTo(toDesktopX(e.x), toDesktopY(e.y))
        }
    }

    /**
     * 双指捏合 = 呼出/收起功能键条。
     *
     * 只认「两指间距」的变化：同向平移仍然是滚轮（质心在动、间距不变），
     * 捏合要求两指互相靠近/分开。一旦认定，这次手势剩下的 MOVE/UP 都不再
     * 发滚轮 —— 否则"捏一下顺带滚一屏"，比没有手势更难用。
     */
    private fun pinchDetected(e: MotionEvent): Boolean {
        if (pinchFired) return true
        if (pinchStartSpan <= 0f || e.pointerCount < 2) return false
        val span = spanBetween(e)
        if (span <= 0f) return false
        val ratio = span / pinchStartSpan
        if (ratio < PINCH_IN_RATIO || ratio > PINCH_OUT_RATIO) {
            pinchFired = true
            scrolling = true
            suppressPointer = true
            onPinch?.invoke()
            return true
        }
        return false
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
        val quick = SystemClock.uptimeMillis() - downTime < longPressTimeout

        when {
            longPress && !moved && !scrolling -> click(WdBridge.Input.BTN_RIGHT)
            dragging -> releaseHeldButton()
            scrolling -> Unit
            quick && maxPointers >= 3 -> click(WdBridge.Input.BTN_MIDDLE)
            quick && maxPointers == 2 -> click(WdBridge.Input.BTN_RIGHT)
            quick && !moved -> tapLeft()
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
        moved = false
        longPress = false
        scrolling = false
        suppressPointer = false
        maxPointers = 0
    }

    /* ── 直接触摸（设置里的 touchMode = 3）──────────────────────────────────
     *
     * 原则只有一条：**忠实镜像 MotionEvent，不猜手势**。
     * 拖动窗口 / 边缘拉伸 / 拖放落点全部由 mutter 在收到 wl_touch 之后自己判定，
     * 应用层只负责三件事：哪根手指按下了、它现在在哪、它什么时候抬起。
     *
     * 三条硬规则（都是踩过坑换来的）：
     *   1. **几何锁存**：手势开始时把 desktopW/H、viewW/H 快照下来，手势期间不再重算。
     *      以前 UP 那一帧用「当前」几何重算坐标，一旦横竖判定翻转，x 会算成 ≈0，
     *      mutter 就认为拖到了左边缘 —— 这就是「拖动窗口松手直接飞到最左边」的成因之一。
     *   2. **收尾必须带坐标**：任何 TouchEnd 之前都先补一次 TouchUpdate，并且
     *      **绝不再用 0,0**（0,0 就是左上角，另一种「飞最左 / 图标弹回」的成因）。
     *      mutter 的 notify_touch_up_in_impl 用的是 seat 里记的「最后一次 MOVE 坐标」。
     *   3. **一批一帧**：一个 MotionEvent = 一批点，批尾必须 TOUCH_FRAME
     *      （anland 的批语义，否则整批丢弃，日志是
     *      "Anland input dropped an incomplete touch frame"，随后 139）。
     *      UP 时先把落点单独提交一帧，再发抬手 —— 保证 mutter 先拿到最终坐标。
     *
     * 长按（A 语义）：单指按住不动到 longPressTimeout → 触觉反馈；**抬手时**在落点补一次
     * BTN_RIGHT（右键菜单），此后本手势不再转发任何事件。
     * 为什么不是「到点就发右键」：anland 协议只有 DOWN/MOVE/UP，没有 touch cancel，
     * 到点发右键之后那一次 UP 会变成左键落在刚弹出的菜单上，直接把菜单点掉。
     * 「抬手瞬间：左键点击（触摸正常结束）→ 右键」才是稳定顺序。
     */

    /** 手势级几何锁存，只在 [beginRawGesture] 里赋值。 */
    private var latchW = 0f
    private var latchH = 0f
    private var latchVW = 1f
    private var latchVH = 1f
    private var geomLatched = false

    /** id → 最后已知的桌面坐标，给「Android 没发 UP 就消失的手指」收尾用。 */
    private val lastPos = HashMap<Int, FloatArray>()

    /** 批内有没有未提交的点，避免发出空帧。 */
    private var frameDirty = false

    private var rawLongPressArmed = false
    private var rawLongPressFired = false
    private var rawDownViewX = 0f
    private var rawDownViewY = 0f
    private var rawDownX = 0f
    private var rawDownY = 0f
    private var rawMoves = 0

    /** 长按容差：平板手指几乎不可能完全不动，2 倍 slop 之内都算「按住」。 */
    private val rawLongPressSlop: Float get() = touchSlop * 2f

    private val rawLongPressRunnable = Runnable {
        if (rawLongPressArmed && !rawLongPressFired && activeIds.size == 1) {
            rawLongPressFired = true
            rawLongPressArmed = false
            fireLongPressHaptic()
            Log.i(TAG, "rawTouch longPress armed @ ${rawDownX.toInt()},${rawDownY.toInt()}")
        }
    }

    private fun cancelRawLongPress() {
        rawLongPressArmed = false
        view.removeCallbacks(rawLongPressRunnable)
    }

    private fun mapX(x: Float): Float =
        if (latchW > 0f) (x * latchW / latchVW).coerceIn(0f, latchW) else x

    private fun mapY(y: Float): Float =
        if (latchH > 0f) (y * latchH / latchVH).coerceIn(0f, latchH) else y

    /** 批尾提交。没有新点就不发帧（空帧会被 anland 当成残缺批次）。 */
    private fun flushFrame() {
        if (frameDirty) {
            runtime.touchFrame()
            frameDirty = false
        }
    }

    /**
     * 手势开始：刷新一次几何并锁存；顺手把上一次没收干净的手指按最后坐标关掉，
     * 否则那些 slot 会一直挂在 mutter 里，下个手势就会被当成第二根手指。
     */
    private fun beginRawGesture() {
        if (activeIds.isNotEmpty()) {
            val leaked = activeIds.size
            for (id in activeIds) {
                val p = lastPos[id] ?: continue
                runtime.touchMove(p[0], p[1], id)
                runtime.touchUp(p[0], p[1], id)
                frameDirty = true
            }
            flushFrame()
            activeIds.clear()
            lastPos.clear()
            Log.i(TAG, "rawTouch: 上次手势残留 $leaked 个指针，已按最后坐标关闭")
        }
        refreshGeometry()
        latchW = desktopW
        latchH = desktopH
        latchVW = viewW
        latchVH = viewH
        geomLatched = true
        rawLongPressArmed = true
        rawLongPressFired = false
        longPressHapticFired = false
        rawMoves = 0
    }

    private fun rawTouchBegin(e: MotionEvent, index: Int) {
        val id = e.getPointerId(index)
        val vx = e.getX(index)
        val vy = e.getY(index)
        if (!activeIds.add(id)) return
        val x = mapX(vx)
        val y = mapY(vy)
        lastPos[id] = floatArrayOf(x, y)
        runtime.touchDown(x, y, id)
        frameDirty = true
        Log.i(TAG, "rawTouch down id=$id view=${vx.toInt()},${vy.toInt()} " +
            "desk=${x.toInt()},${y.toInt()} latch=${latchW.toInt()}x${latchH.toInt()} " +
            "view=${latchVW.toInt()}x${latchVH.toInt()}")
    }

    /** 抬手：先补最终坐标并**单独提交一帧**，再发 TouchEnd。 */
    private fun rawTouchEnd(e: MotionEvent, index: Int): FloatArray? {
        val id = e.getPointerId(index)
        if (!activeIds.remove(id)) return null
        // 长按成立后坐标冻结在按下点，手指后面怎么飘都不影响菜单位置。
        val x = if (rawLongPressFired) rawDownX else mapX(e.getX(index))
        val y = if (rawLongPressFired) rawDownY else mapY(e.getY(index))
        runtime.touchMove(x, y, id)
        frameDirty = true
        flushFrame()
        runtime.touchUp(x, y, id)
        frameDirty = true
        lastPos.remove(id)
        Log.i(TAG, "rawTouch up id=$id desk=${x.toInt()},${y.toInt()} longPress=$rawLongPressFired")
        return floatArrayOf(x, y)
    }

    private fun rawTouch(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN || !geomLatched) beginRawGesture()

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                rawDownViewX = e.getX(e.actionIndex)
                rawDownViewY = e.getY(e.actionIndex)
                rawDownX = mapX(rawDownViewX)
                rawDownY = mapY(rawDownViewY)
                rawTouchBegin(e, e.actionIndex)
                if (activeIds.size == 1)
                    view.postDelayed(rawLongPressRunnable, longPressTimeout)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelRawLongPress()   // 多指 = 滚轮/捏合，不可能是长按
                rawTouchBegin(e, e.actionIndex)
            }

            MotionEvent.ACTION_MOVE -> {
                // 长按已成立：本手势剩下的部分一律不转发，抬手时只补一次右键。
                if (!rawLongPressFired) {
                    // 历史采样先发：高速滑动时 Android 会把多个采样合并进一个 MotionEvent。
                    for (h in 0 until e.historySize) {
                        for (i in 0 until e.pointerCount) {
                            val id = e.getPointerId(i)
                            if (!activeIds.contains(id)) continue
                            val x = mapX(e.getHistoricalX(i, h))
                            val y = mapY(e.getHistoricalY(i, h))
                            lastPos[id] = floatArrayOf(x, y)
                            runtime.touchMove(x, y, id)
                            frameDirty = true
                        }
                    }

                    val present = HashSet<Int>(e.pointerCount)
                    for (i in 0 until e.pointerCount) {
                        val id = e.getPointerId(i)
                        present.add(id)
                        if (!activeIds.contains(id)) continue
                        val vx = e.getX(i)
                        val vy = e.getY(i)
                        val x = mapX(vx)
                        val y = mapY(vy)
                        lastPos[id] = floatArrayOf(x, y)
                        runtime.touchMove(x, y, id)
                        frameDirty = true
                        if (activeIds.size == 1 &&
                            (abs(vx - rawDownViewX) > rawLongPressSlop ||
                                abs(vy - rawDownViewY) > rawLongPressSlop)
                        ) cancelRawLongPress()
                    }

                    // Android 有时不发 POINTER_UP/UP：按 X11 的做法在 MOVE 里清理，
                    // 但**必须用最后已知坐标**收尾 —— 以前这里是 0,0，等于把手指瞬移到左上角。
                    for (id in activeIds.filterNot { present.contains(it) }) {
                        val p = lastPos[id] ?: continue
                        Log.i(TAG, "rawTouch stale id=$id @ ${p[0].toInt()},${p[1].toInt()}")
                        runtime.touchMove(p[0], p[1], id)
                        runtime.touchUp(p[0], p[1], id)
                        frameDirty = true
                        activeIds.remove(id)
                        lastPos.remove(id)
                    }

                    if (rawMoves++ % 12 == 0 || e.historySize > 2) {
                        Log.i(TAG, "rawTouch move #${rawMoves} ptr=${e.pointerCount} " +
                            "hist=${e.historySize} " +
                            "view=${e.x.toInt()},${e.y.toInt()} " +
                            "desk=${mapX(e.x).toInt()},${mapY(e.y).toInt()}")
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                cancelRawLongPress()
                val wantRightClick = rawLongPressFired && action == MotionEvent.ACTION_UP
                rawTouchEnd(e, e.actionIndex)
                if (wantRightClick) {
                    emitRightClick(rawDownX, rawDownY)
                    rawLongPressFired = false
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelRawLongPress()
                for (i in 0 until e.pointerCount) {
                    val id = e.getPointerId(i)
                    if (!activeIds.remove(id)) continue
                    val p = lastPos[id] ?: continue
                    runtime.touchMove(p[0], p[1], id)
                    runtime.touchUp(p[0], p[1], id)
                    frameDirty = true
                }
                activeIds.clear()
                lastPos.clear()
                rawLongPressFired = false
                Log.i(TAG, "rawTouch cancel")
            }
        }

        if (activeIds.isEmpty()) geomLatched = false
        flushFrame()
        return true
    }

    /** 长按的右键：指针先落到菜单位置，再按下/抬起右键（顺序反了菜单会开在旧位置）。 */
    private fun emitRightClick(x: Float, y: Float) {
        runtime.moveCursorTo(x, y)
        runtime.button(WdBridge.Input.BTN_RIGHT, true)
        runtime.button(WdBridge.Input.BTN_RIGHT, false)
        Log.i(TAG, "rawTouch right click @ ${x.toInt()},${y.toInt()}")
    }
}
