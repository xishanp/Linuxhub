#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Guest-side GTK window for one Android app running on a virtual display.

The host app owns the virtual display, encoder and Shizuku input injection.
This process connects over a Linux abstract Unix socket, receives framed
H.264/JSON from the host, renders it with GStreamer inside a normal GTK window,
and sends pointer/keyboard/resize commands back. GNOME/Mutter owns the window
frame, title bar controls, move and edge-resize behaviour.
"""

import base64
import json
import os
import socket
import struct
import sys
import threading

import gi

gi.require_version("Gdk", "3.0")
gi.require_version("Gtk", "3.0")
gi.require_version("Gst", "1.0")
from gi.repository import Gdk, GLib, Gst, Gtk


SOCKET_NAME = "\0com.linuxhub.myth.husk-android-window"
FRAME_VIDEO = 1
FRAME_EVENT = 2
MAX_FRAME_BYTES = 16 * 1024 * 1024


def _detect_lang():
    locale = (
        os.environ.get("LC_ALL")
        or os.environ.get("LC_MESSAGES")
        or os.environ.get("LANG")
        or ""
    ).lower()
    if locale.startswith("ru"):
        return "ru"
    if locale.startswith("zh"):
        return "zh"
    if locale:
        return "en"
    return "zh"


UI_LANG = _detect_lang()
UI_STRINGS = {
    "zh": {
        "app_title": "Android 应用",
        "connecting_window": "正在连接 Android 窗口…",
        "starting_app": "正在启动 Android 应用…",
        "start_failed": "Android 窗口启动失败",
        "window_closed": "Android 窗口已关闭",
        "video_pipeline_error": "视频管线错误",
        "decode_failed": "画面解码失败：%s",
        "open_failed": "无法打开 Android 窗口：%s",
        "connect_timeout": "连接超时",
        "frame_too_large": "收到的帧过大：%d",
        "pipeline_start_failed": "GStreamer 管线启动失败",
        "missing_elements": "GStreamer 缺少 gtksink 或 H.264 元件",
        "link_failed": "%s 无法连接 %s",
        "gtk_widget_failed": "gtksink 没有创建 GTK widget",
    },
    "en": {
        "app_title": "Android App",
        "connecting_window": "Connecting to Android window…",
        "starting_app": "Starting Android app…",
        "start_failed": "Failed to start Android window",
        "window_closed": "Android window closed",
        "video_pipeline_error": "Video pipeline error",
        "decode_failed": "Video decoding failed: %s",
        "open_failed": "Unable to open Android window: %s",
        "connect_timeout": "Connection timed out",
        "frame_too_large": "Received frame too large: %d",
        "pipeline_start_failed": "Failed to start GStreamer pipeline",
        "missing_elements": "GStreamer is missing gtksink or H.264 elements",
        "link_failed": "%s could not link to %s",
        "gtk_widget_failed": "gtksink did not create a GTK widget",
    },
    "ru": {
        "app_title": "Приложение Android",
        "connecting_window": "Подключение к окну Android…",
        "starting_app": "Запуск приложения Android…",
        "start_failed": "Не удалось запустить окно Android",
        "window_closed": "Окно Android закрыто",
        "video_pipeline_error": "Ошибка видеоконвейера",
        "decode_failed": "Ошибка декодирования видео: %s",
        "open_failed": "Не удалось открыть окно Android: %s",
        "connect_timeout": "Время ожидания подключения истекло",
        "frame_too_large": "Получен слишком большой кадр: %d",
        "pipeline_start_failed": "Не удалось запустить конвейер GStreamer",
        "missing_elements": "В GStreamer отсутствуют элементы gtksink или H.264",
        "link_failed": "Не удалось соединить %s с %s",
        "gtk_widget_failed": "gtksink не создал виджет GTK",
    },
}


def tr(key, *args):
    table = UI_STRINGS.get(UI_LANG) or UI_STRINGS["en"]
    template = table.get(key, UI_STRINGS["en"][key])
    return template % args if args else template


KEYCODES = {
    Gdk.KEY_BackSpace: 67,
    Gdk.KEY_Delete: 112,
    Gdk.KEY_Return: 66,
    Gdk.KEY_KP_Enter: 66,
    Gdk.KEY_Tab: 61,
    Gdk.KEY_Escape: 4,
    Gdk.KEY_Home: 122,
    Gdk.KEY_End: 123,
    Gdk.KEY_Page_Up: 92,
    Gdk.KEY_Page_Down: 93,
    Gdk.KEY_Up: 19,
    Gdk.KEY_Down: 20,
    Gdk.KEY_Left: 21,
    Gdk.KEY_Right: 22,
    Gdk.KEY_Insert: 124,
}


def read_exact(sock, size):
    data = bytearray(size)
    view = memoryview(data)
    offset = 0
    while offset < size:
        count = sock.recv_into(view[offset:], size - offset)
        if count <= 0:
            raise EOFError("socket closed")
        offset += count
    return bytes(data)


def monitor_size():
    display = Gdk.Display.get_default()
    if display is None:
        return 360, 800
    monitor = display.get_primary_monitor() or display.get_monitor(0)
    if monitor is None:
        return 360, 800
    workarea = monitor.get_workarea()
    geometry = monitor.get_geometry()
    available_height = workarea.height if workarea.height > 0 else geometry.height
    # 默认内容区按 9:20 手机竖屏比例；窗口本身仍保持 resizable，可手动放宽。
    height = max(520, min(900, int(available_height * 0.76)))
    width = max(240, min(480, int(round(height * 9.0 / 20.0))))
    return width, height


class AndroidWindow:
    def __init__(self, component, wm_class="husk-android-window"):
        self.component = component
        self.wm_class = wm_class or "husk-android-window"
        self.initial_width, self.initial_height = monitor_size()
        self.sock = None
        self.send_lock = threading.Lock()
        self.closed = False
        self.closing = False
        self.connected = False
        self.first_frame = False
        self.had_error = False
        self.resize_source = 0
        self.last_allocation = (0, 0)
        self.last_resize_sent = (0, 0)
        # 编码器的尺寸对齐可能让视频宽高比和窗口内容区差几个像素。
        # GtkSink 保持视频比例，所以输入坐标必须映射到实际显示的视频矩形，
        # 不能继续拿整个 event_box 做归一化，否则鼠标会偏。
        self.video_width = self.initial_width
        self.video_height = self.initial_height
        self.saw_keyframe = False
        self.pressed = False
        self.pressed_keys = set()
        self.pipeline = None
        self.appsrc = None
        self.video_widget = None
        self.status_label = None

        self.window = Gtk.Window(title=tr("app_title"))
        self.window.set_resizable(True)
        self.window.set_decorated(True)
        self.window.set_wmclass(self.wm_class, self.wm_class)
        self.window.connect("key-press-event", self.on_key_press)
        self.window.connect("key-release-event", self.on_key_release)
        self.window.connect("delete-event", self.on_delete)
        self.window.connect("destroy", self.on_destroy)
        self.window.connect("realize", self.on_window_realize)

        self.header = Gtk.HeaderBar()
        self.header.set_show_close_button(True)
        self.header.set_decoration_layout(":minimize,maximize,close")
        self.header.set_title(tr("app_title"))
        self.header.set_subtitle(self.component)
        self.window.set_titlebar(self.header)

        # monitor_size() 返回的是画面内容区尺寸；GNOME 的标题栏也占客户端高度。
        # 把标题栏高度补进默认窗口高度，首次打开时内容区才是正常的 9:20。
        _, header_height = self.header.get_preferred_height()
        header_height = max(46, int(header_height or 0))
        self.window.set_default_size(
            self.initial_width, self.initial_height + header_height
        )

        self.reader_started = False
        self.build_pipeline()
        self.build_content()
        self.window.show_all()
        # pipeline 在 realize 后由 on_window_realize 启动；
        # 不能等第一帧到达才切 PLAYING，否则第二个窗口的 SPS/PPS/IDR
        # 可能在 appsrc 仍处于切换态时被丢掉，静态画面会一直黑到手动拉伸。

    def on_window_realize(self, widget):
        result = self.pipeline.set_state(Gst.State.PLAYING)
        if result == Gst.StateChangeReturn.FAILURE:
            self.show_error(tr("pipeline_start_failed"))
            return False
        # 不能等 pipeline 自己先爬到 PLAYING：appsrc 是 live source，但没有
        # 第一帧时不会完成 preroll，get_state 会一直停在 PAUSED，窗口就永远
        # 卡在“等待”。appsrc 会缓存 push-buffer 数据；只要按顺序推帧，
        # 状态切到 PLAYING 后会正常解码。
        # 等 GTK 给出第一份真实内容区 allocation 后再握手，虚拟屏首次创建就
        # 直接使用真实内容区尺寸，不能再拿包含标题栏的默认窗口高度启动。
        GLib.idle_add(self.start_reader_when_sized)
        return False

    def start_reader_when_sized(self):
        width, height = self.allocation_size()
        if width >= 64 and height >= 64:
            self.start_reader()
        return False

    def start_reader(self):
        if self.closing or self.reader_started:
            return
        self.reader_started = True
        threading.Thread(target=self.connect_and_read, daemon=True).start()

    def build_pipeline(self):
        self.pipeline = Gst.Pipeline.new("husk-android-window")
        self.appsrc = Gst.ElementFactory.make("appsrc", "source")
        parser = Gst.ElementFactory.make("h264parse", "parser")
        decoder = Gst.ElementFactory.make("avdec_h264", "decoder")
        convert = Gst.ElementFactory.make("videoconvert", "convert")
        sink = Gst.ElementFactory.make("gtksink", "sink")
        if not all((self.appsrc, parser, decoder, convert, sink)):
            raise RuntimeError(tr("missing_elements"))

        self.appsrc.set_property("is-live", True)
        self.appsrc.set_property("format", Gst.Format.TIME)
        self.appsrc.set_property("do-timestamp", True)
        self.appsrc.set_property("block", False)
        self.appsrc.set_property("max-bytes", 4 * 1024 * 1024)
        caps = Gst.Caps.from_string(
            "video/x-h264,stream-format=byte-stream,alignment=nal"
        )
        self.appsrc.set_property("caps", caps)
        parser.set_property("config-interval", 1)
        sink.set_property("sync", False)
        # 编解码尺寸需要按 codec alignment 对齐，和窗口内容区可能存在极小差异。
        # 保持视频比例，避免把画面硬拉扁；窗口尺寸仍由 resize 命令同步给虚拟屏。
        sink.set_property("force-aspect-ratio", True)

        self.pipeline.add(self.appsrc)
        self.pipeline.add(parser)
        self.pipeline.add(decoder)
        self.pipeline.add(convert)
        self.pipeline.add(sink)
        if not self.appsrc.link(parser):
            raise RuntimeError(tr("link_failed", "appsrc", "h264parse"))
        if not parser.link(decoder):
            raise RuntimeError(tr("link_failed", "h264parse", "avdec_h264"))
        if not decoder.link(convert):
            raise RuntimeError(tr("link_failed", "avdec_h264", "videoconvert"))
        if not convert.link(sink):
            raise RuntimeError(tr("link_failed", "videoconvert", "gtksink"))

        # 必须在 widget 已经挂进本窗口之后才能让 sink 离开 NULL。
        # 若在这里先切 READY，GstGtkBaseSink 发现 widget 还不属于任何
        # GtkWindow，会自行创建一个名为 “Gtk+ Cairo renderer” 的顶层窗口，
        # 最终变成一黑一画两个窗口，且拖动真正装画面的窗口不会触发 resize。
        self.video_widget = sink.get_property("widget")
        if self.video_widget is None:
            self.pipeline.set_state(Gst.State.NULL)
            raise RuntimeError(tr("gtk_widget_failed"))
        self.video_widget.set_hexpand(True)
        self.video_widget.set_vexpand(True)
        self.video_widget.set_halign(Gtk.Align.FILL)
        self.video_widget.set_valign(Gtk.Align.FILL)
        self.video_widget.set_size_request(1, 1)

        bus = self.pipeline.get_bus()
        bus.add_signal_watch()
        bus.connect("message::error", self.on_gst_error)

    def build_content(self):
        self.event_box = Gtk.EventBox()
        self.event_box.set_visible_window(True)
        self.event_box.set_can_focus(True)
        self.event_box.add_events(
            Gdk.EventMask.BUTTON_PRESS_MASK
            | Gdk.EventMask.BUTTON_RELEASE_MASK
            | Gdk.EventMask.POINTER_MOTION_MASK
            | Gdk.EventMask.SCROLL_MASK
            | Gdk.EventMask.SMOOTH_SCROLL_MASK
            | Gdk.EventMask.ENTER_NOTIFY_MASK
            | Gdk.EventMask.LEAVE_NOTIFY_MASK
            | Gdk.EventMask.KEY_PRESS_MASK
            | Gdk.EventMask.KEY_RELEASE_MASK
        )
        self.event_box.override_background_color(
            Gtk.StateFlags.NORMAL, Gdk.RGBA(0.0, 0.0, 0.0, 1.0)
        )
        self.event_box.connect("button-press-event", self.on_button_press)
        self.event_box.connect("button-release-event", self.on_button_release)
        self.event_box.connect("motion-notify-event", self.on_motion)
        self.event_box.connect("scroll-event", self.on_scroll)
        self.event_box.connect("size-allocate", self.on_size_allocate)

        overlay = Gtk.Overlay()
        overlay.add(self.video_widget)
        self.status_label = Gtk.Label(label=tr("connecting_window"))
        self.status_label.set_halign(Gtk.Align.CENTER)
        self.status_label.set_valign(Gtk.Align.CENTER)
        self.status_label.set_line_wrap(True)
        self.status_label.set_max_width_chars(42)
        self.status_label.set_margin_start(24)
        self.status_label.set_margin_end(24)
        self.status_label.set_margin_top(24)
        self.status_label.set_margin_bottom(24)
        self.status_label.override_color(
            Gtk.StateFlags.NORMAL, Gdk.RGBA(1.0, 1.0, 1.0, 1.0)
        )
        overlay.add_overlay(self.status_label)
        overlay.set_overlay_pass_through(self.status_label, True)
        self.event_box.add(overlay)
        self.window.add(self.event_box)

    def set_status(self, text):
        if not text:
            self.status_label.set_visible(False)
            return
        self.status_label.set_text(text)
        self.status_label.set_visible(True)

    def show_error(self, text):
        self.had_error = True
        self.set_status(text)
        return False

    def connect_socket(self):
        deadline = GLib.get_monotonic_time() + 12 * 1000 * 1000
        last_error = None
        while not self.closing and GLib.get_monotonic_time() < deadline:
            sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            try:
                sock.connect(SOCKET_NAME)
                return sock
            except OSError as failure:
                last_error = failure
                sock.close()
                threading.Event().wait(0.25)
        raise RuntimeError(str(last_error) if last_error else tr("connect_timeout"))

    def send_line(self, line):
        payload = (line + "\n").encode("utf-8")
        with self.send_lock:
            sock = self.sock
            if sock is None or self.closing:
                return False
            try:
                sock.sendall(payload)
                return True
            except OSError:
                return False

    def send_json(self, value):
        return self.send_line(json.dumps(value, ensure_ascii=False, separators=(",", ":")))

    def connect_and_read(self):
        try:
            sock = self.connect_socket()
            self.sock = sock
            self.connected = True
            # 读流线程不能访问 GTK widget；last_allocation 由主线程在
            # size-allocate 中写入，优先用它作为首次虚拟屏尺寸。
            send_width, send_height = self.last_allocation
            if send_width < 64 or send_height < 64:
                send_width, send_height = self.initial_width, self.initial_height
            self.video_width = send_width
            self.video_height = send_height
            self.last_resize_sent = (send_width, send_height)
            self.send_json(
                {
                    "component": self.component,
                    "width": send_width,
                    "height": send_height,
                    # 普通手机在 160 dpi 下约 360dp 宽；固定 240 会让窄窗
                    # 只有约 240dp，界面显得又挤又被放大。后续 resize 时
                    # 宿主会按窗口最大边等比调整 dpi，保持手机级逻辑尺寸。
                    "dpi": 160,
                }
            )
            # socket 建立前收到的 size-allocate 无法写出去；连上后补发一次，
            # 让虚拟屏尺寸与 GTK 内容区一致，也确保宿主至少产生一个真正的 IDR。
            self.flush_resize()
            while not self.closing:
                header = read_exact(sock, 8)
                length, frame_type = struct.unpack(">II", header)
                if length > MAX_FRAME_BYTES:
                    raise RuntimeError(tr("frame_too_large", length))
                payload = read_exact(sock, length) if length else b""
                if frame_type == FRAME_VIDEO:
                    # 必须按到达顺序逐帧送进 appsrc。以前这里只保留“最后一帧”，
                    # 第二窗口热启动时会把 SPS/PPS/IDR 覆盖成后面的 P 帧，
                    # 结果就是黑屏或花屏，直到下一次切页/拉伸产生新 IDR 才恢复。
                    self.push_video_frame(payload)
                elif frame_type == FRAME_EVENT:
                    self.handle_event(payload)
        except Exception as failure:
            if not self.closing:
                GLib.idle_add(self.show_error, tr("open_failed", failure))
        finally:
            if not self.closing:
                GLib.idle_add(self.on_backend_closed)

    def push_video_frame(self, payload):
        if payload is None or self.closing:
            return
        if not self.first_frame:
            self.first_frame = True
            GLib.idle_add(self.set_status, None)
        try:
            # GstAppSrc 的 push-buffer 本身就是线程安全的；直接在当前读流线程
            # 顺序推送，不能再经 GLib.idle_add 合并成一个“最新帧”。
            buffer = Gst.Buffer.new_wrapped(payload)
            flow = self.appsrc.emit("push-buffer", buffer)
            if flow != Gst.FlowReturn.OK:
                print("[husk-android-window] push frame rejected: %s" % flow, file=sys.stderr)
        except Exception as failure:
            print("[husk-android-window] push frame failed: %s" % failure, file=sys.stderr)

    def handle_event(self, payload):
        try:
            event = json.loads(payload.decode("utf-8"))
        except Exception as failure:
            print("[husk-android-window] bad event: %s" % failure, file=sys.stderr)
            return
        name = event.get("event")
        if name == "hello":
            title = event.get("title") or event.get("component") or tr("app_title")
            GLib.idle_add(self.update_title, title)
        elif name == "ready":
            self.update_video_size(event)
            GLib.idle_add(self.set_status, None if self.first_frame else tr("starting_app"))
        elif name == "resized":
            self.update_video_size(event)
        elif name == "error":
            message = event.get("message") or tr("start_failed")
            GLib.idle_add(self.show_error, message)

    def update_video_size(self, event):
        try:
            width = int(event.get("width") or 0)
            height = int(event.get("height") or 0)
        except (TypeError, ValueError):
            return
        if width > 0 and height > 0:
            self.video_width = width
            self.video_height = height

    def update_title(self, title):
        self.header.set_title(title)
        self.header.set_subtitle(self.component)
        self.window.set_title(title)
        return False

    def on_backend_closed(self):
        if not self.closing and not self.had_error:
            self.set_status(tr("window_closed"))
        return False

    def on_gst_error(self, bus, message):
        error, debug = message.parse_error()
        text = error.message or tr("video_pipeline_error")
        if debug:
            print("[husk-android-window] gst: %s (%s)" % (text, debug), file=sys.stderr)
        else:
            print("[husk-android-window] gst: %s" % text, file=sys.stderr)
        GLib.idle_add(self.show_error, tr("decode_failed", text))

    def allocation_size(self):
        width = self.event_box.get_allocated_width()
        height = self.event_box.get_allocated_height()
        if width > 0 and height > 0:
            return width, height
        return self.initial_width, self.initial_height

    def normalized(self, event):
        box_width, box_height = self.allocation_size()
        video_width = max(1, int(self.video_width))
        video_height = max(1, int(self.video_height))
        # GtkSink 按 force-aspect-ratio 居中显示视频。先把窗口坐标换算到
        # 实际视频矩形，再归一化到虚拟屏坐标系，避免有细边时鼠标偏移。
        scale = min(
            float(box_width) / float(video_width),
            float(box_height) / float(video_height),
        )
        shown_width = max(1.0, video_width * scale)
        shown_height = max(1.0, video_height * scale)
        offset_x = (float(box_width) - shown_width) * 0.5
        offset_y = (float(box_height) - shown_height) * 0.5
        x = max(0.0, min(1.0, (event.x - offset_x) / shown_width))
        y = max(0.0, min(1.0, (event.y - offset_y) / shown_height))
        return x, y

    def on_button_press(self, widget, event):
        self.event_box.grab_focus()
        if event.button != 1 or event.type != Gdk.EventType.BUTTON_PRESS:
            return False
        x, y = self.normalized(event)
        self.pressed = True
        self.send_line("down %.6f %.6f" % (x, y))
        return True

    def on_button_release(self, widget, event):
        if event.button != 1:
            return False
        x, y = self.normalized(event)
        if self.pressed:
            self.send_line("up %.6f %.6f" % (x, y))
            self.pressed = False
        return True

    def on_motion(self, widget, event):
        if self.pressed:
            x, y = self.normalized(event)
            self.send_line("move %.6f %.6f" % (x, y))
            return True
        return False

    def on_scroll(self, widget, event):
        x, y = self.normalized(event)
        dx = 0.0
        dy = 0.0
        has_smooth, smooth_dx, smooth_dy = event.get_scroll_deltas()
        if has_smooth and (abs(smooth_dx) > 0.0001 or abs(smooth_dy) > 0.0001):
            dx = -smooth_dx
            dy = -smooth_dy
        else:
            direction = event.direction
            if direction == Gdk.ScrollDirection.UP:
                dy = 1.0
            elif direction == Gdk.ScrollDirection.DOWN:
                dy = -1.0
            elif direction == Gdk.ScrollDirection.LEFT:
                dx = 1.0
            elif direction == Gdk.ScrollDirection.RIGHT:
                dx = -1.0
        if dx != 0.0 or dy != 0.0:
            self.send_line("scroll %.6f %.6f %.4f %.4f" % (x, y, dx, dy))
            return True
        return False

    def on_key_press(self, widget, event):
        state = event.state & Gtk.accelerator_get_default_mod_mask()
        ctrl_alt = state & (Gdk.ModifierType.CONTROL_MASK | Gdk.ModifierType.MOD1_MASK)
        if not ctrl_alt and event.string:
            encoded = base64.b64encode(event.string.encode("utf-8")).decode("ascii")
            self.send_line("text %s" % encoded)
            return True
        code = KEYCODES.get(event.keyval)
        if code is not None:
            self.pressed_keys.add(event.keyval)
            self.send_line("keydown %d" % code)
            return True
        return False

    def on_key_release(self, widget, event):
        code = KEYCODES.get(event.keyval)
        if code is not None and event.keyval in self.pressed_keys:
            self.pressed_keys.discard(event.keyval)
            self.send_line("keyup %d" % code)
            return True
        return False

    def on_size_allocate(self, widget, allocation):
        width, height = allocation.width, allocation.height
        if width < 64 or height < 64:
            return
        if (width, height) == self.last_allocation:
            return
        self.last_allocation = (width, height)
        if not self.reader_started:
            self.start_reader()
        if self.resize_source:
            GLib.source_remove(self.resize_source)
        self.resize_source = GLib.timeout_add(90, self.send_debounced_resize)

    def send_debounced_resize(self):
        self.resize_source = 0
        self.flush_resize()
        return False

    def flush_resize(self):
        width, height = self.last_allocation
        if width < 64 or height < 64 or (width, height) == self.last_resize_sent:
            return
        if self.send_line("resize %d %d" % (width, height)):
            self.last_resize_sent = (width, height)

    def on_delete(self, widget, event):
        self.close_cleanly()
        return False

    def on_destroy(self, widget):
        self.close_cleanly()

    def close_cleanly(self):
        if self.closing:
            return
        self.closing = True
        if self.resize_source:
            GLib.source_remove(self.resize_source)
            self.resize_source = 0
        self.send_line("close")
        with self.send_lock:
            sock = self.sock
            self.sock = None
        if sock is not None:
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                sock.close()
            except OSError:
                pass
        if self.pipeline is not None:
            try:
                self.pipeline.set_state(Gst.State.NULL)
            except Exception:
                pass
        Gtk.main_quit()


def main():
    if len(sys.argv) < 2:
        print("usage: husk-android-window <pkg/activity> [wm-class]", file=sys.stderr)
        return 2
    wm_class = sys.argv[2] if len(sys.argv) > 2 else "husk-android-window"
    # GNOME 46 走 Wayland：Wayland app_id 取 g_get_prgname()，不是 X11 的
    # gtk_window_set_wmclass()。不设这里，所有安卓窗都变成同一个 app_id，
    # Ubuntu Dock 找不到对应的 .desktop，只能显示齿轮。
    GLib.set_prgname(wm_class)
    Gdk.set_program_class(wm_class)
    ok, _ = Gtk.init_check(sys.argv)
    if not ok:
        print("[husk-android-window] GTK 无法连接当前桌面显示", file=sys.stderr)
        return 3
    Gst.init(None)
    print("[husk-android-window] app_id=%s component=%s" % (wm_class, sys.argv[1]), file=sys.stderr)
    AndroidWindow(sys.argv[1], wm_class)
    Gtk.main()
    return 0


if __name__ == "__main__":
    sys.exit(main())
