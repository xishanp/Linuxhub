package com.doro.terminal.shell.wd;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.LinkedHashSet;

public class KeyInterceptor extends AccessibilityService {
    private static final String PREFS_NAME = "anland_settings";
    private static final String KEY_ACCESSIBILITY_ENABLED = "accessibility_key_intercept";
    private static final String SERVICE_CLASS = "com.doro.terminal.shell.wd.KeyInterceptor";

    LinkedHashSet<Integer> pressedKeys = new LinkedHashSet<>();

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
        AccessibilityServiceInfo info = self.getServiceInfo();
        if (info == null) {
            Log.w("KeyInterceptor", "service info unavailable while disabling");
            return;
        }
        info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        self.setServiceInfo(info);
        self.enabled = false;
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

        Log.i("KeyInterceptor", "onKeyEvent code=" + event.getKeyCode() +
                " action=" + event.getAction() + " visible=" +
                WdKeyRouter.INSTANCE.getDesktopVisible() + " focused=" +
                WdKeyRouter.INSTANCE.getWindowFocused());
        // Only intercept keys when the activity is in foreground and has focus
        if (!instance.hasWindowFocus())
            return false;

        int keyCode = event.getKeyCode();
        boolean releaseTrackedKey = event.getAction() == KeyEvent.ACTION_UP
                && pressedKeys.contains(keyCode);
        boolean intercept = instance.isAccessibilityInterceptEnabled()
                && WdKeyRouter.INSTANCE.shouldIntercept(event);

        boolean ret = false;
        if (intercept || releaseTrackedKey)
            ret = instance.handleAccessibilityKey(event);

        if (intercept && ret && event.getAction() == KeyEvent.ACTION_DOWN)
            pressedKeys.add(keyCode);
        else if (event.getAction() == KeyEvent.ACTION_UP)
            pressedKeys.remove(keyCode);

        return ret;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {}

    @Override
    public void onInterrupt() {}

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
