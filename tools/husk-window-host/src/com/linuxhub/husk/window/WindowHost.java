package com.linuxhub.husk.window;

import android.content.Context;
import android.content.ContextWrapper;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.input.InputManager;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Host-side helper for one Android app window rendered inside the GNOME desktop.
 *
 * This class runs as the Android shell user (uid 2000) via Shizuku's
 * app_process. It creates a trusted public virtual display, launches the
 * original app on that display, encodes the display with MediaCodec and
 * exposes the H.264 elementary stream plus an input/resize command channel on
 * its own stdin/stdout. The app process relays those bytes to the guest GTK
 * window over loopback; no shell/app network namespace sharing is required.
 */
public final class WindowHost {
    private static final String TAG = "[husk-window]";
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;

    private static final int FRAME_VIDEO = 1;
    private static final int FRAME_EVENT = 2;

    private static final int FLAG_PUBLIC = 1;
    private static final int FLAG_PRESENTATION = 1 << 1;
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_OWN_CONTENT_ONLY = 1 << 3;
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAG_TRUSTED = 1 << 10;
    private static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11;
    private static final int FLAG_ALWAYS_UNLOCKED = 1 << 12;
    private static final int FLAG_TOUCH_FEEDBACK_DISABLED = 1 << 13;

    private static final int MIN_SIDE = 240;
    private static final int MAX_SIDE = 1920;
    private static final int DEFAULT_DPI = 160;
    private static final int MIN_DPI = 100;
    private static final int MAX_DPI = 640;

    private final int initialWidth;
    private final int initialHeight;
    private final int baseDpi;
    private final String component;
    private final int frameRate;
    private final int bitRate;

    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicReference<Pipeline> active = new AtomicReference<>();
    private final Object outputLock = new Object();
    private final Object resizeLock = new Object();
    private final java.util.concurrent.ConcurrentLinkedQueue<Pipeline> retiredPipelines =
            new java.util.concurrent.ConcurrentLinkedQueue<>();

    private DataOutputStream out;
    private VirtualDisplay virtualDisplay;
    private InputManager inputManager;
    private int displayId = -1;
    private int width;
    private int height;
    private int densityDpi;
    private int initialMaxSide = 1;
    private int align = 2;
    private long touchDownTime = 0L;
    private boolean touching = false;

    private WindowHost(int width, int height, int dpi, String component, int frameRate, int bitRate) {
        this.initialWidth = width;
        this.initialHeight = height;
        this.baseDpi = dpi > 0 ? dpi : DEFAULT_DPI;
        this.densityDpi = this.baseDpi;
        this.component = component;
        this.frameRate = Math.max(15, Math.min(60, frameRate));
        this.bitRate = Math.max(2_000_000, bitRate);
    }

    public static void main(String[] args) {
        if (args.length < 4) {
            System.err.println(TAG + " usage: <width> <height> <dpi> <pkg/activity> [fps] [bitrate]");
            System.exit(2);
            return;
        }
        int width = parseInt(args[0], 720);
        int height = parseInt(args[1], 960);
        int dpi = parseInt(args[2], DEFAULT_DPI);
        String component = args[3];
        int fps = args.length > 4 ? parseInt(args[4], 30) : 30;
        int bitrate = args.length > 5 ? parseInt(args[5], 6_000_000) : 6_000_000;
        try {
            Looper.prepare();
            setMainLooper();
            Workarounds.apply();
            new WindowHost(width, height, dpi, component, fps, bitrate).run();
            Looper.loop();
        } catch (Throwable failure) {
            System.err.println(TAG + " fatal: " + failure);
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private void run() throws Exception {
        out = new DataOutputStream(new BufferedOutputStream(System.out, 128 * 1024));
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdownResources, "husk-window-shutdown"));

        MediaCodec probe = MediaCodec.createEncoderByType(MIME);
        try {
            MediaCodecInfo.VideoCapabilities caps = probe.getCodecInfo()
                    .getCapabilitiesForType(MIME).getVideoCapabilities();
            align = Math.max(2, Math.max(caps.getWidthAlignment(), caps.getHeightAlignment()));
        } finally {
            try { probe.release(); } catch (Throwable ignored) {}
        }

        int w = alignSize(initialWidth, align);
        int h = alignSize(initialHeight, align);
        initialMaxSide = Math.max(1, Math.max(w, h));
        Pipeline first = startEncoder(w, h);
        active.set(first);

        // 故意不设置 FLAG_ROTATES_WITH_CONTENT：窗口拉宽/缩窄时虚拟屏尺寸
        // 仍跟着窗口走，但 Android 不再把整幅画面自动旋转。只支持竖屏的
        // App 可以自己 letterbox，不能用拉伸去假铺满。
        int flags = FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_SUPPORTS_TOUCH
                | FLAG_OWN_CONTENT_ONLY
                | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_TRUSTED
                | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED
                | FLAG_TOUCH_FEEDBACK_DISABLED;
        DisplayManager dm = createDisplayManager();
        virtualDisplay = dm.createVirtualDisplay("HuskAndroidWindow", w, h, densityDpi,
                first.surface, flags);
        if (virtualDisplay == null || virtualDisplay.getDisplay() == null) {
            throw new IllegalStateException("createVirtualDisplay returned null");
        }
        displayId = virtualDisplay.getDisplay().getDisplayId();
        width = w;
        height = h;
        inputManager = (InputManager) FakeContext.get().getSystemService(Context.INPUT_SERVICE);

        emitEvent("ready", "{\"event\":\"ready\",\"displayId\":" + displayId
                + ",\"width\":" + width + ",\"height\":" + height
                + ",\"dpi\":" + densityDpi + ",\"component\":\"" + jsonEscape(component) + "\"}");
        System.err.println(TAG + " display=" + displayId + " size=" + width + "x" + height
                + " dpi=" + densityDpi + " align=" + align + " component=" + component);

        String launch = launchActivity(component, displayId);
        System.err.println(TAG + " launch: " + launch.replace('\n', ' '));
        if (launch.startsWith("ERR")) {
            emitEvent("launch_failed", "{\"event\":\"error\",\"message\":\""
                    + jsonEscape(launch) + "\"}");
        } else {
            emitEvent("launched", "{\"event\":\"launched\",\"detail\":\""
                    + jsonEscape(launch.replace('\n', ' ')) + "\"}");
        }

        Thread video = new Thread(this::videoLoop, "husk-window-video");
        video.setDaemon(true);
        video.start();
        Thread control = new Thread(this::controlLoop, "husk-window-control");
        control.setDaemon(true);
        control.start();
    }

    private void controlLoop() {
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String line;
            while (running.get() && (line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                try {
                    handleCommand(line);
                } catch (Throwable failure) {
                    System.err.println(TAG + " command failed: " + line + " -> " + failure);
                    emitEvent("error", "{\"event\":\"error\",\"message\":\"" + jsonEscape(failure.toString()) + "\"}");
                }
            }
            System.err.println(TAG + " stdin EOF");
        } catch (Throwable failure) {
            System.err.println(TAG + " control loop ended: " + failure);
        } finally {
            shutdown();
        }
    }

    private void handleCommand(String line) throws Exception {
        String[] p = line.split("\\s+");
        if (p.length == 0) return;
        String cmd = p[0];
        switch (cmd) {
            case "tap":
                if (p.length >= 3) {
                    float nx = Float.parseFloat(p[1]);
                    float ny = Float.parseFloat(p[2]);
                    tap(nx, ny);
                }
                break;
            case "down":
                if (p.length >= 3) {
                    float nx = Float.parseFloat(p[1]);
                    float ny = Float.parseFloat(p[2]);
                    touchDown(nx, ny);
                }
                break;
            case "move":
                if (p.length >= 3) {
                    float nx = Float.parseFloat(p[1]);
                    float ny = Float.parseFloat(p[2]);
                    touchMove(nx, ny);
                }
                break;
            case "up":
                if (p.length >= 3) {
                    float nx = Float.parseFloat(p[1]);
                    float ny = Float.parseFloat(p[2]);
                    touchUp(nx, ny);
                } else {
                    touchUp(0.5f, 0.5f);
                }
                break;
            case "scroll":
                if (p.length >= 5) {
                    float nx = Float.parseFloat(p[1]);
                    float ny = Float.parseFloat(p[2]);
                    float dx = Float.parseFloat(p[3]);
                    float dy = Float.parseFloat(p[4]);
                    scroll(nx, ny, dx, dy);
                }
                break;
            case "key":
                if (p.length >= 2) {
                    keyTap(Integer.parseInt(p[1]));
                }
                break;
            case "keydown":
                if (p.length >= 2) keyEvent(KeyEvent.ACTION_DOWN, Integer.parseInt(p[1]));
                break;
            case "keyup":
                if (p.length >= 2) keyEvent(KeyEvent.ACTION_UP, Integer.parseInt(p[1]));
                break;
            case "text":
                if (p.length >= 2) {
                    String raw = p[1];
                    try {
                        byte[] decoded = android.util.Base64.decode(raw, android.util.Base64.DEFAULT);
                        injectText(new String(decoded, StandardCharsets.UTF_8));
                    } catch (Throwable failure) {
                        System.err.println(TAG + " text decode failed: " + failure);
                    }
                }
                break;
            case "resize":
                if (p.length >= 3) resize(Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                break;
            case "ping":
                emitEvent("pong", "{\"event\":\"pong\"}");
                break;
            case "close":
                shutdown();
                break;
            default:
                System.err.println(TAG + " unknown command: " + line);
        }
    }

    private void videoLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        Pipeline current = null;
        try {
            while (running.get()) {
                Pipeline live = active.get();
                if (live != current) {
                    if (current != null) releasePipeline(current);
                    current = live;
                }
                if (current == null) {
                    SystemClock.sleep(20);
                    continue;
                }
                int index;
                try {
                    index = current.codec.dequeueOutputBuffer(info, 50_000L);
                } catch (IllegalStateException state) {
                    if (active.get() != current) {
                        current = null;
                        continue;
                    }
                    throw state;
                }
                releaseRetired(current);
                if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    continue;
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat format = current.codec.getOutputFormat();
                    System.err.println(TAG + " output " + format.getInteger(MediaFormat.KEY_WIDTH)
                            + "x" + format.getInteger(MediaFormat.KEY_HEIGHT));
                    continue;
                } else if (index >= 0) {
                    ByteBuffer buffer = current.codec.getOutputBuffer(index);
                    if (buffer != null && info.size > 0) {
                        byte[] data = new byte[info.size];
                        buffer.position(info.offset);
                        buffer.get(data, 0, info.size);
                        writeFrame(FRAME_VIDEO, data);
                    }
                    current.codec.releaseOutputBuffer(index, false);
                }
            }
        } catch (Throwable failure) {
            System.err.println(TAG + " video loop failed: " + failure);
            failure.printStackTrace(System.err);
            emitEventQuiet("error", "{\"event\":\"error\",\"message\":\""
                    + jsonEscape(failure.toString()) + "\"}");
            shutdown();
        } finally {
            if (current != null) releasePipeline(current);
        }
    }

    private Pipeline startEncoder(int w, int h) throws IOException {
        MediaCodec codec = MediaCodec.createEncoderByType(MIME);
        MediaFormat format = MediaFormat.createVideoFormat(MIME, w, h);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, frameRate);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L);
        try { format.setInteger(MediaFormat.KEY_PRIORITY, 0); } catch (Throwable ignored) {}
        try { format.setInteger(MediaFormat.KEY_LATENCY, 1); } catch (Throwable ignored) {}
        try {
            format.setInteger(MediaFormat.KEY_BITRATE_MODE,
                    MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        } catch (Throwable ignored) {}
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        Surface surface = codec.createInputSurface();
        codec.start();
        return new Pipeline(codec, surface, w, h);
    }

    private void resize(int requestedW, int requestedH) throws Exception {
        int w = alignSize(requestedW, align);
        int h = alignSize(requestedH, align);
        int nextDpi = scaledDpi(w, h);
        synchronized (resizeLock) {
            if (!running.get() || virtualDisplay == null) return;
            if (w == width && h == height && nextDpi == densityDpi) {
                emitEvent("resized", "{\"event\":\"resized\",\"width\":" + width
                        + ",\"height\":" + height + ",\"dpi\":" + densityDpi + "}");
                return;
            }
            Pipeline next = startEncoder(w, h);
            Pipeline old = active.getAndSet(next);
            virtualDisplay.setSurface(next.surface);
            virtualDisplay.resize(w, h, nextDpi);
            if (old != null) retiredPipelines.offer(old);
            width = w;
            height = h;
            densityDpi = nextDpi;
            emitEvent("resized", "{\"event\":\"resized\",\"width\":" + w
                    + ",\"height\":" + h + ",\"dpi\":" + densityDpi + "}");
            System.err.println(TAG + " resized -> " + w + "x" + h + " dpi=" + densityDpi);
        }
    }

    private int scaledDpi(int w, int h) {
        long scaled = Math.round((double) baseDpi * Math.max(w, h) / Math.max(1, initialMaxSide));
        return (int) Math.max(MIN_DPI, Math.min(MAX_DPI, scaled));
    }

    private int alignSize(int value, int alignment) {
        int v = Math.max(MIN_SIDE, Math.min(MAX_SIDE, value));
        int rounded = ((v + alignment - 1) / alignment) * alignment;
        if (rounded > MAX_SIDE) rounded = (MAX_SIDE / alignment) * alignment;
        return Math.max(alignment, rounded);
    }

    private void tap(float nx, float ny) {
        float[] point = point(nx, ny);
        long now = SystemClock.uptimeMillis();
        touchDownTime = now;
        touchEvent(MotionEvent.ACTION_DOWN, point[0], point[1]);
        SystemClock.sleep(35);
        touchEvent(MotionEvent.ACTION_UP, point[0], point[1]);
        touching = false;
    }

    private void touchDown(float nx, float ny) {
        float[] point = point(nx, ny);
        touchDownTime = SystemClock.uptimeMillis();
        touching = true;
        touchEvent(MotionEvent.ACTION_DOWN, point[0], point[1]);
    }

    private void touchMove(float nx, float ny) {
        if (!touching) return;
        float[] point = point(nx, ny);
        touchEvent(MotionEvent.ACTION_MOVE, point[0], point[1]);
    }

    private void touchUp(float nx, float ny) {
        if (!touching) return;
        float[] point = point(nx, ny);
        touchEvent(MotionEvent.ACTION_UP, point[0], point[1]);
        touching = false;
    }

    private float[] point(float nx, float ny) {
        float x = Math.max(0f, Math.min(1f, nx)) * Math.max(1, width);
        float y = Math.max(0f, Math.min(1f, ny)) * Math.max(1, height);
        return new float[]{x, y};
    }

    private void touchEvent(int action, float x, float y) {
        if (inputManager == null || displayId < 0) return;
        long now = SystemClock.uptimeMillis();
        if (touchDownTime == 0L) touchDownTime = now;
        MotionEvent event = MotionEvent.obtain(touchDownTime, now, action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        setDisplayId(event, displayId);
        boolean ok = injectInputEvent(event, 0);
        if (!ok) System.err.println(TAG + " touch inject rejected action=" + action);
        event.recycle();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) touchDownTime = 0L;
    }

    private void scroll(float nx, float ny, float dx, float dy) {
        if (inputManager == null || displayId < 0) return;
        float[] point = point(nx, ny);
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = point[0];
        coords[0].y = point[1];
        coords[0].setAxisValue(MotionEvent.AXIS_HSCROLL, dx);
        coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, dy);
        MotionEvent event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
                props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        setDisplayId(event, displayId);
        injectInputEvent(event, 0);
        event.recycle();
    }

    private void keyTap(int keyCode) {
        keyEvent(KeyEvent.ACTION_DOWN, keyCode);
        SystemClock.sleep(20);
        keyEvent(KeyEvent.ACTION_UP, keyCode);
    }

    private void keyEvent(int action, int keyCode) {
        if (inputManager == null || displayId < 0) return;
        long now = SystemClock.uptimeMillis();
        KeyEvent event = new KeyEvent(now, now, action, keyCode, 0);
        setDisplayId(event, displayId);
        injectInputEvent(event, 0);
    }

    private void injectText(String text) {
        if (inputManager == null || displayId < 0 || text == null || text.isEmpty()) return;
        KeyCharacterMap map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        KeyEvent[] events = map.getEvents(text.toCharArray());
        if (events == null) {
            System.err.println(TAG + " text not representable by virtual keyboard: " + text.length() + " chars");
            emitEvent("error", "{\"event\":\"error\",\"message\":\"text_unsupported\"}");
            return;
        }
        for (KeyEvent event : events) {
            setDisplayId(event, displayId);
            injectInputEvent(event, 0);
        }
    }

    private boolean injectInputEvent(InputEvent event, int mode) {
        try {
            Method inject = InputManager.class.getMethod("injectInputEvent", InputEvent.class, int.class);
            return (Boolean) inject.invoke(inputManager, event, mode);
        } catch (Throwable failure) {
            System.err.println(TAG + " inject failed: " + failure);
            return false;
        }
    }

    private static void setDisplayId(InputEvent event, int displayId) {
        try {
            Method method = InputEvent.class.getMethod("setDisplayId", int.class);
            method.invoke(event, displayId);
        } catch (Throwable ignored) {}
    }

    private static String launchActivity(String component, int displayId) {
        try {
            String pkg = component;
            String cls = component;
            int slash = component.indexOf('/');
            if (slash > 0) {
                pkg = component.substring(0, slash);
                cls = component.substring(slash + 1);
                if (!cls.contains(".")) cls = pkg + "." + cls;
            }
            Process process = new ProcessBuilder(
                    "/system/bin/am", "start-activity",
                    "--display", String.valueOf(displayId),
                    "--user", "0",
                    "-n", pkg + "/" + cls
            ).redirectErrorStream(true).start();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int n;
            while ((n = process.getInputStream().read(buf)) >= 0) bytes.write(buf, 0, n);
            int rc = process.waitFor();
            String text = new String(bytes.toByteArray(), StandardCharsets.UTF_8).trim();
            return (rc == 0 ? "OK rc=" : "ERR rc=") + rc + " " + text;
        } catch (Throwable failure) {
            return "ERR " + failure;
        }
    }

    private void writeFrame(int type, byte[] payload) {
        if (payload == null) return;
        synchronized (outputLock) {
            try {
                out.writeInt(payload.length);
                out.writeInt(type);
                out.write(payload);
                out.flush();
            } catch (Throwable failure) {
                System.err.println(TAG + " output closed: " + failure);
                shutdown();
            }
        }
    }

    private void emitEvent(String name, String json) {
        writeFrame(FRAME_EVENT, json.getBytes(StandardCharsets.UTF_8));
    }

    private void emitEventQuiet(String name, String json) {
        try { emitEvent(name, json); } catch (Throwable ignored) {}
    }

    private void shutdown() {
        if (!running.compareAndSet(true, false)) return;
        System.err.println(TAG + " shutdown");
        System.err.flush();
        shutdownResources();
        Looper main = Looper.getMainLooper();
        if (main != null) main.quitSafely();
    }

    private void shutdownResources() {
        running.set(false);
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Throwable ignored) {}
        virtualDisplay = null;
        Pipeline p = active.getAndSet(null);
        if (p != null) releasePipeline(p);
        Pipeline r;
        while ((r = retiredPipelines.poll()) != null) releasePipeline(r);
        try { synchronized (outputLock) { out.flush(); } } catch (Throwable ignored) {}
        System.err.println(TAG + " released display=" + displayId);
    }

    private void releaseRetired(Pipeline keep) {
        Pipeline p;
        while ((p = retiredPipelines.poll()) != null) {
            if (p != keep) releasePipeline(p);
        }
    }

    private void releasePipeline(Pipeline p) {
        if (p == null) return;
        try { p.codec.stop(); } catch (Throwable ignored) {}
        try { p.codec.release(); } catch (Throwable ignored) {}
        try { p.surface.release(); } catch (Throwable ignored) {}
    }

    private static final class Pipeline {
        final MediaCodec codec;
        final Surface surface;
        @SuppressWarnings("unused") final int width;
        @SuppressWarnings("unused") final int height;
        Pipeline(MediaCodec codec, Surface surface, int width, int height) {
            this.codec = codec;
            this.surface = surface;
            this.width = width;
            this.height = height;
        }
    }

    private static void setMainLooper() {
        try {
            Field field = Looper.class.getDeclaredField("sMainLooper");
            field.setAccessible(true);
            field.set(null, Looper.myLooper());
        } catch (Throwable ignored) {}
    }

    private static DisplayManager createDisplayManager() throws Exception {
        Constructor<DisplayManager> ctor = DisplayManager.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        return ctor.newInstance(FakeContext.get());
    }

    private static int parseInt(String value, int fallback) {
        try { return Integer.parseInt(value); } catch (Throwable ignored) { return fallback; }
    }

    private static String jsonEscape(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Minimal ActivityThread/FakeContext shim, copied from the scrcpy approach. */
    static final class Workarounds {
        private static final Class<?> AT;
        private static final Object THREAD;

        static {
            try {
                AT = Class.forName("android.app.ActivityThread");
                Constructor<?> ctor = AT.getDeclaredConstructor();
                ctor.setAccessible(true);
                THREAD = ctor.newInstance();
                Field current = AT.getDeclaredField("sCurrentActivityThread");
                current.setAccessible(true);
                current.set(null, THREAD);
                Field system = AT.getDeclaredField("mSystemThread");
                system.setAccessible(true);
                system.setBoolean(THREAD, true);
            } catch (Throwable failure) {
                throw new RuntimeException(failure);
            }
        }

        static void apply() {
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    Class<?> cc = Class.forName("android.app.ConfigurationController");
                    Class<?> ati = Class.forName("android.app.ActivityThreadInternal");
                    Constructor<?> ctor = cc.getDeclaredConstructor(ati);
                    ctor.setAccessible(true);
                    Object obj = ctor.newInstance(THREAD);
                    Field field = AT.getDeclaredField("mConfigurationController");
                    field.setAccessible(true);
                    field.set(THREAD, obj);
                } catch (Throwable failure) {
                    System.err.println(TAG + " configuration controller skipped: " + failure);
                }
            }
            try {
                Class<?> bindClass = Class.forName("android.app.ActivityThread$AppBindData");
                Constructor<?> ctor = bindClass.getDeclaredConstructor();
                ctor.setAccessible(true);
                Object bind = ctor.newInstance();
                Class<?> aiClass = Class.forName("android.content.pm.ApplicationInfo");
                Object ai = aiClass.getDeclaredConstructor().newInstance();
                Field pkg = aiClass.getField("packageName");
                pkg.set(ai, "com.android.shell");
                Field af = bindClass.getDeclaredField("appInfo");
                af.setAccessible(true);
                af.set(bind, ai);
                Field bf = AT.getDeclaredField("mBoundApplication");
                bf.setAccessible(true);
                bf.set(THREAD, bind);
            } catch (Throwable failure) {
                System.err.println(TAG + " app bind skipped: " + failure);
            }
            try {
                Context sys = (Context) AT.getDeclaredMethod("getSystemContext").invoke(THREAD);
                Field ctx = FakeContext.class.getDeclaredField("systemContext");
                ctx.setAccessible(true);
                ctx.set(null, sys);
            } catch (Throwable failure) {
                System.err.println(TAG + " system context skipped: " + failure);
            }
        }
    }

    static final class FakeContext extends ContextWrapper {
        static Context systemContext;
        private static FakeContext instance;
        static FakeContext get() {
            if (instance == null) instance = new FakeContext();
            return instance;
        }
        private FakeContext() { super(systemContext); }
        @Override public String getPackageName() { return "com.android.shell"; }
        @Override public String getOpPackageName() { return "com.android.shell"; }
        @Override public Context getApplicationContext() { return this; }
        @Override public Context createPackageContext(String name, int flags) { return this; }
        @Override public Object getSystemService(String name) {
            Object service = super.getSystemService(name);
            if (service == null) return null;
            if (Context.CLIPBOARD_SERVICE.equals(name) || Context.ACTIVITY_SERVICE.equals(name)) {
                try {
                    Field field = service.getClass().getDeclaredField("mContext");
                    field.setAccessible(true);
                    field.set(service, this);
                } catch (Throwable ignored) {}
            }
            return service;
        }
    }
}
