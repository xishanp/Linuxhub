package com.doro.terminal.shell.wd;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.LinkedHashSet;

/**
 * 无障碍按键拦截（硬键盘路线）。
 *
 * 照 SuperTurtleDev/anland v5 的 KeyInterceptor：按键身份按 deviceId + keyCode + scanCode 记账。
 * 210 起叠加 Termux:X11 的「输入法优先、不收回落」：
 *   - 系统键（BACK/HOME/APP_SWITCH/音量/媒体）放行；
 *   - 输入法会话活着且不是 Ctrl/Alt/Meta 命令组合时，`WdKeyRouter.shouldIntercept`
 *     返回 false 让路给 Android 系统输入法（事件经 ImeInputStage，上屏文字走 WdIme
 *     → WdBridge.textInput）；
 *   - 其余键被它吃掉，由 WdKeyRouter.sink（WdKeyInput.send）按 evdev 送进 guest；
 *   - 让路键的 UP 交给 `onKeyYieldedToIme` 挂 50ms 补抬（Termux:X11 imeBuggyKeys）。
 */
public class KeyInterceptor extends AccessibilityService {
    private static final String PREFS_NAME = "anland_settings";
    private static final String KEY_ACCESSIBILITY_ENABLED = "accessibility_key_intercept";
    private static final String SERVICE_CLASS = "com.doro.terminal.shell.wd.KeyInterceptor";

    /**
     * 这个服务吃掉的键，按「设备 + 键码 + 扫描码」记账。只按 keyCode 记的话，
     * 一把键盘抬起的同名键会把另一把还按着的键抬掉，也会把别的设备的重复按当成连击。
     */
    LinkedHashSet<KeyIdentity> pressedKeys = new LinkedHashSet<>();

    private static final class KeyIdentity {
        final int deviceId, keyCode, scanCode;

        KeyIdentity(int deviceId, int keyCode, int scanCode) {
            this.deviceId = deviceId;
            this.keyCode = keyCode;
            this.scanCode = scanCode;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof KeyIdentity)) return false;
            KeyIdentity key = (KeyIdentity) other;
            return deviceId == key.deviceId && keyCode == key.keyCode && scanCode == key.scanCode;
        }

        @Override
        public int hashCode() {
            return (deviceId * 31 + keyCode) * 31 + scanCode;
        }
    }

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static KeyInterceptor self;
    private static boolean launchedAutomatically = false;
    private boolean enabled = false;

    private static final Host INSTANCE = new Host();

    public KeyInterceptor() {
        self = this;
    }

    public static void launch(Context ctx) {
        try {
            // 必须用当前装的包名：正式包是 com.linuxhub.myth，debug 才有 .husk 后缀。
            // 以前写死 .husk，正式包上写进系统的组件根本不存在，键盘拦截永远起不来。
            String service = ctx.getPackageName() + "/" + SERVICE_CLASS;
            String enabled = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);

            // 先剔掉同一个类但包名不对的历史条目（老版本写死过 .husk 后缀，
            // 那条指向不存在的组件，会一直留在系统设置里）。
            StringBuilder kept = new StringBuilder();
            if (enabled != null) {
                for (String part : enabled.split(":")) {
                    if (part.isEmpty()) continue;
                    if (part.endsWith("/" + SERVICE_CLASS) && !part.equals(service)) continue;
                    if (kept.length() > 0) kept.append(':');
                    kept.append(part);
                }
            }
            enabled = kept.toString();
            if (enabled.isEmpty())
                enabled = service;
            else if (!enabled.contains(service))
                enabled += ":" + service;

            Settings.Secure.putString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, enabled);
            Settings.Secure.putString(ctx.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED, "1");
            launchedAutomatically = true;
        } catch (SecurityException e) {
            android.util.Log.w("KeyInterceptor", "No WRITE_SECURE_SETTINGS permission", e);
            // User must enable via system Settings > Accessibility manually
        }
    }

    public static void shutdown(boolean onlyIfEnabledAutomatically) {
        if (onlyIfEnabledAutomatically && !launchedAutomatically)
            return;

        // 丢掉账本之前，先把还按在桌面上的键抬起来。
        releaseHeldKeys();
        if (self != null) {
            self.disableSelf();
            self.pressedKeys.clear();
            self = null;
        }
    }

    public static boolean isLaunched() {
        AccessibilityServiceInfo info = self == null ? null : self.getServiceInfo();
        return info != null && info.getId() != null;
    }

    private static final Runnable disableImmediatelyCallback = KeyInterceptor::disableImmediately;
    private static void disableImmediately() {
        if (self == null) return;
        android.util.Log.d("KeyInterceptor", "disabling interception service");
        // 关掉过滤位之后不会再收到按键的 UP，现在就得把还按着的键放开。
        releaseHeldKeys();
        AccessibilityServiceInfo info = self.getServiceInfo();
        if (info == null) {
            Log.w("KeyInterceptor", "service info unavailable while disabling");
            return;
        }
        info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        self.setServiceInfo(info);
        self.enabled = false;
    }

    /** 让窗口把本窗口经硬键盘通道按下的键全部抬起。 */
    private static void releaseHeldKeys() {
        try {
            WdKeyRouter.INSTANCE.releaseForwardedKeys();
        } catch (Throwable t) {
            Log.w("KeyInterceptor", "releaseForwardedKeys failed", t);
        }
    }

    public static void releaseCapture() {
        handler.removeCallbacks(disableImmediatelyCallback);
        disableImmediately();
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        self = this;
        Log.i("KeyInterceptor", "service connected; desktopVisible=" +
                WdKeyRouter.INSTANCE.getDesktopVisible());
        recheck();
    }

    private static boolean watchdogPosted = false;
    private static final int WATCHDOG_MS = 5000;
    private static final Runnable watchdogCallback = () -> {
        watchdogPosted = false;
        recheck();
    };

    /**
     * 把按键过滤位对齐到「桌面是否可见」。
     *
     * 以前这里信的是自己的 `enabled` 字段，系统那边被别人（或自己重启）改掉就永久
     * 对不上——表现就是"用一会儿就不灵了，得重新去设置里开"。现在每次都读
     * `getServiceInfo().flags`（系统里的真实值）再决定要不要写。
     *
     * 另外去掉了原来那个"离开桌面 120 秒后才清过滤位"的延迟：它会让状态悬着，
     * 回来若没触发 recheck 就一直不灵。现在离开就立刻清、回来就立刻置。
     *
     * 另加 5 秒看门狗：桌面前台期间定期对账一次，被系统回收（ColorOS 会这么干）
     * 就立刻补回去——前提是有 WRITE_SECURE_SETTINGS 授权。
     */
    public static void recheck() {
        Host a = INSTANCE;
        if (self == null) return;
        boolean shouldBeEnabled = a != null && a.isAccessibilityInterceptEnabled();

        AccessibilityServiceInfo info = self.getServiceInfo();
        if (info == null) {
            Log.w("KeyInterceptor", "service info unavailable while rechecking");
            return;
        }
        boolean hasFlag =
                (info.flags & AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) != 0;
        self.enabled = hasFlag;

        if (shouldBeEnabled && !hasFlag) {
            info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            self.setServiceInfo(info);
            self.enabled = true;
            Log.i("KeyInterceptor", "键过滤已开启");
        } else if (!shouldBeEnabled && hasFlag) {
            releaseHeldKeys();
            info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            self.setServiceInfo(info);
            self.enabled = false;
            Log.i("KeyInterceptor", "键过滤已关闭");
        }

        if (shouldBeEnabled && !watchdogPosted) {
            watchdogPosted = true;
            handler.postDelayed(watchdogCallback, WATCHDOG_MS);
        }
    }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        Host instance = INSTANCE;

        if (instance == null)
            return false;

        KeyIdentity identity = identityOf(event);
        boolean releaseTrackedKey = event.getAction() == KeyEvent.ACTION_UP
                && pressedKeys.contains(identity);

        // 只在窗口处于前台且有焦点时拦。已经被吃掉的键的 UP 是例外：DOWN 都发给
        // guest 了，UP 被丢掉会让 guest 以为这个键一直按着。
        if (!releaseTrackedKey && !instance.hasWindowFocus())
            return false;

        boolean intercept = instance.isAccessibilityInterceptEnabled()
                && WdKeyRouter.INSTANCE.shouldIntercept(event);

        boolean ret = false;
        // DOWN 被吃掉的键，即使中途关了拦截，UP 也必须继续路由过去。
        if (intercept || releaseTrackedKey)
            ret = instance.handleAccessibilityKey(event);
        else if (event.getAction() == KeyEvent.ACTION_UP)
            // 放行（让路给 Android 输入法）的 UP：输入法有时只吃 DOWN 不吃 UP，
            // 照 Termux:X11 imeBuggyKeys 的 50ms 补发挂一个延迟补抬。
            WdKeyRouter.INSTANCE.onKeyYieldedToIme(event);

        if (intercept && ret && event.getAction() == KeyEvent.ACTION_DOWN)
            pressedKeys.add(identity);
        else if (event.getAction() == KeyEvent.ACTION_UP)
            pressedKeys.remove(identity);

        return ret;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {}

    @Override
    public void onInterrupt() {}

    private static KeyIdentity identityOf(KeyEvent event) {
        return new KeyIdentity(event.getDeviceId(), event.getKeyCode(), event.getScanCode());
    }

    private static final class Host {
        static boolean hasWindowFocus() {
            return WdKeyRouter.INSTANCE.hasWindowFocus();
        }
        static boolean isAccessibilityInterceptEnabled() {
            return WdKeyRouter.INSTANCE.interceptEnabled();
        }
        static boolean handleAccessibilityKey(KeyEvent event) {
            return WdKeyRouter.INSTANCE.handleAccessibilityKey(event);
        }
    }
}
