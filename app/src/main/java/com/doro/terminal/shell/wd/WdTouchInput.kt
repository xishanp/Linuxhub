package com.doro.terminal.shell.wd

import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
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
/** 实体触控板手势分类的上游路由：普通鼠标、双指滚动、转触摸。 */
internal enum class TouchpadGestureKind { MOUSE, SCROLL, TOUCH }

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

        // MotionEvent 里部分 classification 常量是 @hide；照 Anland 上游用字面值。
        private const val CLASSIFICATION_TWO_FINGER_SWIPE = 3
        private const val CLASSIFICATION_MULTI_FINGER_SWIPE = 4
        private const val CLASSIFICATION_PINCH = 5

        /**
         * 真实鼠标滚轮 → anland/Clutter 连续轴值（单位：一格 = 10）。
         * 基准照 Anland 上游 onGenericMotionEvent：
         *   vertical   = -vScroll * 10  （AXIS_VSCROLL +1 = 向上，Clutter 正 = 向下）
         *   horizontal =  hScroll * 10  （AXIS_HSCROLL +1 = 向右，Clutter 正 = 向右）
         * [natural] = 设置页「自然滚动」：开 = 双轴取反（内容跟手）；关 = 上游传统方向。
         */
        internal fun mouseWheelValues(
            vScroll: Float,
            hScroll: Float,
            natural: Boolean,
        ): Pair<Float, Float> {
            val dir = if (natural) -1f else 1f
            return (-vScroll * UNITS_PER_NOTCH * dir) to (hScroll * UNITS_PER_NOTCH * dir)
        }

        /**
         * 物理触控板双指滑动（AXIS_GESTURE_SCROLL_*_DISTANCE）→ 连续轴值。
         * 上游 `handleTouchpadScroll` 基准：Y 直接发、X 取反；
         * 自然滚动开 = 双轴取反，关 = 上游传统方向。
         */
        internal fun touchpadGestureScrollValues(
            scrollX: Float,
            scrollY: Float,
            natural: Boolean,
        ): Pair<Float, Float> {
            val vy = if (natural) -scrollY else scrollY
            val hx = if (natural) scrollX else -scrollX
            return vy to hx
        }

        /** 上游 MainActivity.onTouchEvent 对实体触控板 classification 的分流。 */
        internal fun touchpadGestureKind(classification: Int): TouchpadGestureKind = when (classification) {
            CLASSIFICATION_TWO_FINGER_SWIPE -> TouchpadGestureKind.SCROLL
            CLASSIFICATION_MULTI_FINGER_SWIPE, CLASSIFICATION_PINCH -> TouchpadGestureKind.TOUCH
            else -> TouchpadGestureKind.MOUSE
        }
    }

    init {
        // 真实键盘（USB / 蓝牙 / 外接）：走 anland 的 KEY 通道（ANLAND_DEVICE_IN_KEY）。
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        // 挂点和上游一致：MainActivity.java:205 `lorieView.setOnKeyListener(mLorieKeyListener)`
        view.setOnKeyListener { _, _, event -> WdKeyInput.send(runtime, event) }
        // 不依赖 SurfaceView 生命周期：一建好就把键盘通道挂上（Activity 级通路用）。
        WdKeyRouter.sink = { event -> WdKeyInput.send(runtime, event) }
        WdKeyRouter.releaseSink = {
            WdKeyInput.releaseAllForwardedKeys(runtime)
            releaseAllMouseButtons()
            releasePhysicalTouchpadTouches()
            physicalTouchpadGestureActive = false
        }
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

    /* ── 真实鼠标：照 Anland 上游（SuperTurtleDev/anland v5）的普通指针路径 ──
     *
     * 上游源码（consumers/anland_v5/android_consumer/.../MainActivity.java）：
     *   isMouseEvent()         只认 SOURCE_MOUSE（外接鼠标、以及 Android 14+ 物理触控板
     *                          合成的 toolType=FINGER 事件），排除触控笔与触摸屏；
     *   handleMouseEvent()     ACTION_DOWN/MOVE/UP → sendMouseMotion(x, y, dx, dy)
     *                          + updateMouseButtonStateFromEvent()；
     *   onGenericMotionEvent() ACTION_HOVER_MOVE → 绝对移动；ACTION_SCROLL → 滚轮；
     *                          ACTION_BUTTON_PRESS/RELEASE → effectiveButtonState() 修正；
     *   BUTTON_MAP             PRIMARY/SECONDARY/TERTIARY/BACK/FORWARD →
     *                          BTN_LEFT/RIGHT/MIDDLE/SIDE/EXTRA（五键，含侧键）；
     *   releaseAllMouseButtons() 在 CANCEL / 失焦时把还按着的鼠标键全部抬起。
     *
     * 以前这里是照 Termux:X11 的 HardwareMouseListener 抄的：只看 getButtonState()、
     * 不处理 ACTION_BUTTON_PRESS/RELEASE 的 actionButton 修正、不认侧键，还叠了一层
     * 自己写的 trackMouseTap()。结果右键在部分驱动上会被补成一次左键，甚至落进触摸
     * 路径触发 onTextInputTap 把软键盘弹出来。现在整块换成上游写法，不再自己加逻辑；
     * 唯一新增的是把设置页「自然滚动」真正映射到滚轮方向（上游没有这个开关）。
     */
    private var savedBS = 0

    /** 上一次鼠标位置（桌面缓冲像素）；用于补 native 需要的相对位移。 */
    private var lastMouseX = Float.NaN
    private var lastMouseY = Float.NaN

    // 实体触控板多指/捏合转触摸的独立账本。和手机触摸的 activeIds / raw* 完全分开，
    // 不会触发手机触摸板、捏合呼出键条或软键盘逻辑。
    private val physicalTouchpadHeld = LinkedHashMap<Int, FloatArray>()
    private var physicalTouchpadPendingFrame = false
    private var physicalTouchpadGestureActive = false

    private val buttons = arrayOf(
        intArrayOf(MotionEvent.BUTTON_PRIMARY, WdBridge.Input.BTN_LEFT),
        intArrayOf(MotionEvent.BUTTON_SECONDARY, WdBridge.Input.BTN_RIGHT),
        intArrayOf(MotionEvent.BUTTON_TERTIARY, WdBridge.Input.BTN_MIDDLE),
        intArrayOf(MotionEvent.BUTTON_BACK, WdBridge.Input.BTN_SIDE),
        intArrayOf(MotionEvent.BUTTON_FORWARD, WdBridge.Input.BTN_EXTRA),
    )

    /**
     * 上游 `MainActivity.isMouseEvent` 原样：
     *   - 排除触控笔 / 橡皮（走平板协议）；
     *   - 排除 SOURCE_TOUCHSCREEN（屏幕触摸）；
     *   - 必须含 SOURCE_MOUSE（SOURCE_MOUSE_RELATIVE 只在指针捕获时出现，我们不捕获）；
     *   - toolType 为 MOUSE（鼠标）或 FINGER（物理触控板合成的指针事件）。
     */
    private fun isMouseEvent(e: MotionEvent): Boolean {
        val source = e.source
        if (e.pointerCount == 0) return false
        val toolType = e.getToolType(min(e.actionIndex, e.pointerCount - 1))
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS ||
            toolType == MotionEvent.TOOL_TYPE_ERASER
        ) return false
        if ((source and InputDevice.SOURCE_TOUCHSCREEN) ==
            InputDevice.SOURCE_TOUCHSCREEN
        ) return false
        if ((source and InputDevice.SOURCE_MOUSE) !=
            InputDevice.SOURCE_MOUSE
        ) return false
        return toolType == MotionEvent.TOOL_TYPE_MOUSE ||
            toolType == MotionEvent.TOOL_TYPE_FINGER
    }

    /**
     * 上游 `effectiveButtonState`：部分触控板驱动的 ACTION_BUTTON_RELEASE 会带过期的
     * buttonState，用事件自带的 actionButton 修正一次。
     */
    private fun effectiveButtonState(e: MotionEvent): Int {
        var bs = e.buttonState
        when (e.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS -> bs = bs or e.actionButton
            MotionEvent.ACTION_BUTTON_RELEASE -> bs = bs and e.actionButton.inv()
        }
        return bs
    }

    /** 上游 `updateMouseButtonState`：按位差补发按下 / 抬起。 */
    private fun updateMouseButtonState(currentBS: Int) {
        for (btn in buttons) {
            val wasDown = (savedBS and btn[0]) != 0
            val isDown = (currentBS and btn[0]) != 0
            if (wasDown != isDown) runtime.button(btn[1], isDown)
        }
        savedBS = currentBS
    }

    private fun updateMouseButtonStateFromEvent(e: MotionEvent) {
        updateMouseButtonState(effectiveButtonState(e))
    }

    /** 上游 `releaseAllMouseButtons`：只补抬确实按着的键，并清掉相对位移基准。 */
    private fun releaseAllMouseButtons() {
        if (savedBS != 0) {
            for (btn in buttons) {
                if ((savedBS and btn[0]) != 0) runtime.button(btn[1], false)
            }
            savedBS = 0
        }
        lastMouseX = Float.NaN
        lastMouseY = Float.NaN
    }

    /** 上游 `sendMouseMotion`：绝对位置 + 相对位移；dx/dy 为 0 时用上一次位置补。 */
    private fun sendMouseMotion(mx: Float, my: Float, dx0: Float, dy0: Float) {
        var dx = dx0
        var dy = dy0
        if (dx == 0f && dy == 0f && !lastMouseX.isNaN() && !lastMouseY.isNaN()) {
            dx = mx - lastMouseX
            dy = my - lastMouseY
        }
        lastMouseX = mx
        lastMouseY = my
        runtime.moveCursorTo(mx, my, dx, dy)
    }

    /**
     * 滚轮。上游 `onGenericMotionEvent` 的基准方向：
     *   vertical   = -vScroll * 10   （AXIS_VSCROLL +1 = 向上，Clutter 正 = 向下）
     *   horizontal =  hScroll * 10   （AXIS_HSCROLL +1 = 向右，Clutter 正 = 向右）
     * 再叠加设置页「自然滚动」：开 = 内容跟手（双轴取反），关 = 上游传统方向。
     */
    private fun sendMouseWheelEvent(vScroll: Float, hScroll: Float) {
        val (vy, hx) = mouseWheelValues(vScroll, hScroll, WdSettings.naturalScroll(prefs))
        if (vy != 0f) {
            runtime.scrollUnits(vy, (vy / UNITS_PER_NOTCH).toInt(), WdBridge.Input.AXIS_VERTICAL)
        }
        if (hx != 0f) {
            runtime.scrollUnits(hx, (hx / UNITS_PER_NOTCH).toInt(), WdBridge.Input.AXIS_HORIZONTAL)
        }
    }

    /**
     * 物理触控板双指滑动（Android 14+，SOURCE_MOUSE + classification=TWO_FINGER_SWIPE）。
     * 上游 `handleTouchpadScroll` 原样：Y 直接发、X 取反；这里同样把「自然滚动」映射到
     * 两个轴（开 = 自然方向；关 = 传统方向）。
     */
    private fun handleTouchpadGestureScroll(e: MotionEvent) {
        if (e.actionMasked != MotionEvent.ACTION_MOVE) return
        val (vy, hx) = touchpadGestureScrollValues(
            e.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE),
            e.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE),
            WdSettings.naturalScroll(prefs),
        )
        if (vy != 0f) runtime.scrollUnits(vy, 0, WdBridge.Input.AXIS_VERTICAL)
        if (hx != 0f) runtime.scrollUnits(hx, 0, WdBridge.Input.AXIS_HORIZONTAL)
    }

    /**
     * 实体触控板多指滑动 / 捏合：照上游 `MainActivity.handleTouchEvent`，把触点原样转给
     * guest 触摸通道。只用于实体触控板（SOURCE_MOUSE + TOOL_TYPE_FINGER 且带
     * classification），不碰手机屏幕触摸的 rawTouch / 键条逻辑。
     */
    private fun forwardPhysicalTouchpadTouch(e: MotionEvent): Boolean {
        if (desktopW <= 0f || viewW <= 0f) refreshGeometry()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                releasePhysicalTouchpadTouches()
                physicalTouchpadGestureActive = true
                val idx = e.actionIndex.coerceIn(0, e.pointerCount - 1)
                physicalTouchpadSend(
                    WdBridge.Input.ACTION_DOWN,
                    e.getPointerId(idx),
                    clampX(toDesktopX(e.getX(idx))),
                    clampY(toDesktopY(e.getY(idx))),
                )
                physicalTouchpadFrame()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                physicalTouchpadGestureActive = true
                val idx = e.actionIndex.coerceIn(0, e.pointerCount - 1)
                physicalTouchpadSend(
                    WdBridge.Input.ACTION_DOWN,
                    e.getPointerId(idx),
                    clampX(toDesktopX(e.getX(idx))),
                    clampY(toDesktopY(e.getY(idx))),
                )
                physicalTouchpadFrame()
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    physicalTouchpadSend(
                        WdBridge.Input.ACTION_MOVE,
                        e.getPointerId(i),
                        clampX(toDesktopX(e.getX(i))),
                        clampY(toDesktopY(e.getY(i))),
                    )
                }
                physicalTouchpadFrame()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = e.actionIndex.coerceIn(0, e.pointerCount - 1)
                physicalTouchpadSend(
                    WdBridge.Input.ACTION_UP,
                    e.getPointerId(idx),
                    clampX(toDesktopX(e.getX(idx))),
                    clampY(toDesktopY(e.getY(idx))),
                )
                physicalTouchpadFrame()
            }
            MotionEvent.ACTION_UP -> {
                val idx = e.actionIndex.coerceIn(0, e.pointerCount - 1)
                physicalTouchpadSend(
                    WdBridge.Input.ACTION_UP,
                    e.getPointerId(idx),
                    clampX(toDesktopX(e.getX(idx))),
                    clampY(toDesktopY(e.getY(idx))),
                )
                releasePhysicalTouchpadTouches(flush = false)
                physicalTouchpadFrame()
                physicalTouchpadGestureActive = false
            }
            MotionEvent.ACTION_CANCEL -> {
                releasePhysicalTouchpadTouches()
                physicalTouchpadGestureActive = false
            }
        }
        return true
    }

    /** 对应上游 TouchLedger.send：只跟踪真正发过 DOWN 的触点，迟到的 MOVE/UP 不凭空建触点。 */
    private fun physicalTouchpadSend(action: Int, id: Int, x: Float, y: Float) {
        val previous = physicalTouchpadHeld[id]
        if (action == WdBridge.Input.ACTION_DOWN) {
            if (previous != null) {
                runtime.touchUp(previous[0], previous[1], id)
                runtime.touchFrame()
            }
            physicalTouchpadHeld[id] = floatArrayOf(x, y)
        } else {
            if (previous == null) return
            if (action == WdBridge.Input.ACTION_UP) {
                physicalTouchpadHeld.remove(id)
            } else {
                previous[0] = x
                previous[1] = y
            }
        }
        when (action) {
            WdBridge.Input.ACTION_DOWN -> runtime.touchDown(x, y, id)
            WdBridge.Input.ACTION_MOVE -> runtime.touchMove(x, y, id)
            WdBridge.Input.ACTION_UP -> runtime.touchUp(x, y, id)
        }
        physicalTouchpadPendingFrame = true
    }

    private fun physicalTouchpadFrame() {
        if (physicalTouchpadPendingFrame) {
            runtime.touchFrame()
            physicalTouchpadPendingFrame = false
        }
    }

    private fun releasePhysicalTouchpadTouches(flush: Boolean = true) {
        for ((id, pos) in physicalTouchpadHeld) {
            runtime.touchUp(pos[0], pos[1], id)
            physicalTouchpadPendingFrame = true
        }
        physicalTouchpadHeld.clear()
        if (flush) physicalTouchpadFrame()
    }

    private fun handleMouse(e: MotionEvent): Boolean {
        // 保留之前为“Android 系统光标不重新冒出”加的兜底：每个鼠标事件压一次
        // TYPE_NULL。上游只设一次；这里不改，避免真机上双光标回归。
        hideSystemPointerIcon()
        when (e.actionMasked) {
            MotionEvent.ACTION_SCROLL -> {
                sendMouseWheelEvent(
                    e.getAxisValue(MotionEvent.AXIS_VSCROLL),
                    e.getAxisValue(MotionEvent.AXIS_HSCROLL),
                )
                return true
            }
            MotionEvent.ACTION_BUTTON_PRESS,
            MotionEvent.ACTION_BUTTON_RELEASE -> {
                updateMouseButtonStateFromEvent(e)
                return true
            }
            MotionEvent.ACTION_HOVER_ENTER,
            MotionEvent.ACTION_HOVER_EXIT -> {
                lastMouseX = Float.NaN
                lastMouseY = Float.NaN
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                releaseAllMouseButtons()
                releasePhysicalTouchpadTouches()
                physicalTouchpadGestureActive = false
                return true
            }
        }

        // 实体触控板多指手势：一旦开始转触摸，后续 UP/CANCEL 也继续走同一账本，
        // 避免 classification 中途变化留下卡住的触点。
        if (physicalTouchpadGestureActive) return forwardPhysicalTouchpadTouch(e)

        // Android 14+ 实体触控板：TWO_FINGER_SWIPE = 滚轮，MULTI_FINGER_SWIPE / PINCH
        // = 转触摸。上游 onTouchEvent 的分流顺序；HOVER_MOVE 仍按普通鼠标处理。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            e.actionMasked != MotionEvent.ACTION_HOVER_MOVE
        ) {
            when (touchpadGestureKind(e.classification)) {
                TouchpadGestureKind.SCROLL -> {
                    handleTouchpadGestureScroll(e)
                    return true
                }
                TouchpadGestureKind.TOUCH -> return forwardPhysicalTouchpadTouch(e)
                TouchpadGestureKind.MOUSE -> Unit
            }
        }

        if (desktopW <= 0f || viewW <= 0f) refreshGeometry()
        val mx = clampX(toDesktopX(e.x))
        val my = clampY(toDesktopY(e.y))

        if (e.actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
            // 上游 HOVER_MOVE：绝对位置 + AXIS_RELATIVE_X/Y（驱动不给就由 sendMouseMotion 补）。
            sendMouseMotion(
                mx, my,
                e.getAxisValue(MotionEvent.AXIS_RELATIVE_X),
                e.getAxisValue(MotionEvent.AXIS_RELATIVE_Y),
            )
            return true
        }

        // 上游 handleMouseEvent：ACTION_DOWN / MOVE / UP。
        var dx = 0f
        var dy = 0f
        if (e.historySize > 0) {
            val last = e.historySize - 1
            dx = (e.x - e.getHistoricalX(0, last)) * desktopW / vpW
            dy = (e.y - e.getHistoricalY(0, last)) * desktopH / vpH
        }
        sendMouseMotion(mx, my, dx, dy)
        updateMouseButtonStateFromEvent(e)
        return true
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
        // 鼠标事件不能走 releaseStuckModifiers：部分鼠标/触控板的 MotionEvent
        // metaState 是 0，会把还按着的 Shift/Ctrl 误抬掉（上游 Anland v5 也没有在
        // 鼠标路径调用它）。只在真正的触摸路径里保留旧的清理。
        if (e.deviceId >= 0) WdKeyInput.releaseStuckModifiers(runtime, e.metaState)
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
        // 触摸 / 悬停 / 通用运动（含鼠标移动、滚轮）全部走这一个口；鼠标在 onTouch
        // 里先分流到 handleMouse，不会走到触摸路径的修饰键清理。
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
