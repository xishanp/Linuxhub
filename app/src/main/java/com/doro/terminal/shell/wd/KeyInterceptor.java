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

    public static void recheck() {
        Host a = INSTANCE;
        boolean shouldBeEnabled = (a != null && self != null) && a.isAccessibilityInterceptEnabled();
        Log.i("KeyInterceptor", "recheck self=" + (self != null) +
                " should=" + shouldBeEnabled + " enabled=" + (self != null && self.enabled) +
                " visible=" + WdKeyRouter.INSTANCE.getDesktopVisible() +
                " focused=" + WdKeyRouter.INSTANCE.getWindowFocused());
        if (self != null && shouldBeEnabled != self.enabled) {
            if (shouldBeEnabled) {
                handler.removeCallbacks(disableImmediatelyCallback);
                android.util.Log.d("KeyInterceptor", "enabling interception service");
                AccessibilityServiceInfo info = self.getServiceInfo();
                if (info == null) {
                    Log.w("KeyInterceptor", "service info unavailable while enabling");
                    return;
                }
                info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                self.setServiceInfo(info);
                self.enabled = true;
            } else {
                handler.postDelayed(disableImmediatelyCallback, 120000);
            }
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
        boolean intercept = instance.isAccessibilityInterceptEnabled();

        boolean ret = false;
        if (intercept || releaseTrackedKey)
            ret = instance.handleAccessibilityKey(event);

        if (intercept && ret && event.getAction() == KeyEvent.ACTION_DOWN)
            pressedKeys.add(keyCode);
        else if (event.getAction() == KeyEvent.ACTION_UP)
            pressedKeys.remove(keyCode);

        recheck();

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
