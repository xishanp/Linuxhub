// GNOME 46 控制中心“音量 / 亮度”滑条。
//
// 外观直接复用 GNOME 自带的 QuickSlider，不带任何自定义样式；位置插入在
// GNOME 原本放 OutputStreamSlider / BrightnessItem 的两个槽位里。
// 值通过 /run/linuxhub-system-control/ 与 Android 宿主桥双向同步。

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';

import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import {QuickSlider} from 'resource:///org/gnome/shell/ui/quickSettings.js';
import * as IBusManager from 'resource:///org/gnome/shell/misc/ibusManager.js';

const CONTROL_DIR = '/run/linuxhub-system-control';
const VOLUME_STATE = `${CONTROL_DIR}/volume.state`;
const VOLUME_REQUEST = `${CONTROL_DIR}/volume.request`;
const BRIGHTNESS_STATE = `${CONTROL_DIR}/brightness.state`;
const BRIGHTNESS_REQUEST = `${CONTROL_DIR}/brightness.request`;
const TEXT_INPUT_STATE = `${CONTROL_DIR}/text-input.state`;
const POLL_MS = 120;
const INSERT_RETRY_MS = 50;
const INSERT_RETRY_LIMIT = 100;

const VOLUME_ICONS = [
    'audio-volume-muted-symbolic',
    'audio-volume-low-symbolic',
    'audio-volume-medium-symbolic',
    'audio-volume-high-symbolic',
];

function ensureControlDir() {
    try {
        GLib.mkdir_with_parents(CONTROL_DIR, 0o777);
    } catch (e) {
        console.error(`LinuxHub system control: mkdir failed: ${e}`);
    }
}

function readPercent(path) {
    try {
        const [ok, bytes] = Gio.File.new_for_path(path).load_contents(null);
        if (!ok || !bytes || bytes.length === 0)
            return null;
        const text = new TextDecoder().decode(bytes).trim();
        if (!text)
            return null;
        const token = text.split(/\s+/)[0];
        const value = Number(token);
        if (!Number.isFinite(value))
            return null;
        return Math.clamp(Math.round(value), 0, 100);
    } catch (e) {
        return null;
    }
}

function writeStateFile(path, value) {
    try {
        ensureControlDir();
        Gio.File.new_for_path(path).replace_contents(
            new TextEncoder().encode(`${value}\n`),
            null,
            false,
            Gio.FileCreateFlags.REPLACE_DESTINATION,
            null,
        );
    } catch (e) {
        console.error(`LinuxHub system control: state write failed: ${e}`);
    }
}

function requestPercent(path, percent) {
    try {
        ensureControlDir();
        const value = Math.clamp(Math.round(percent), 0, 100);
        // 时间戳让“先调到 A、再调回 A”也能被宿主识别成一次新请求。
        const payload = `${Date.now()} ${value}\n`;
        Gio.File.new_for_path(path).replace_contents(
            new TextEncoder().encode(payload),
            null,
            false,
            Gio.FileCreateFlags.REPLACE_DESTINATION,
            null,
        );
    } catch (e) {
        console.error(`LinuxHub system control: request write failed: ${e}`);
    }
}

const VolumeSlider = GObject.registerClass(
class VolumeSlider extends QuickSlider {
    _init() {
        super._init({icon_reactive: true});
        this.slider.accessible_name = '音量';
        this._syncing = false;
        this._dragging = false;
        this._lastNonZero = 0.5;
        this._sliderChangedId = this.slider.connect('notify::value',
            () => this._sliderChanged());
        this.slider.connect('drag-begin', () => {
            this._dragging = true;
        });
        this.slider.connect('drag-end', () => {
            this._dragging = false;
            this._sliderChanged();
        });
        this.connect('icon-clicked', () => this._toggleMute());
        this._setSliderValue(0.5);
        this._updateIcon(50);
    }

    _setSliderValue(value) {
        this._syncing = true;
        this.slider.block_signal_handler(this._sliderChangedId);
        this.slider.value = value;
        this.slider.unblock_signal_handler(this._sliderChangedId);
        this._syncing = false;
    }

    _sliderChanged() {
        if (this._syncing)
            return;
        const percent = Math.clamp(Math.round(this.slider.value * 100), 0, 100);
        if (percent > 0)
            this._lastNonZero = this.slider.value;
        this._updateIcon(percent);
        requestPercent(VOLUME_REQUEST, percent);
    }

    _toggleMute() {
        const current = Math.clamp(Math.round(this.slider.value * 100), 0, 100);
        let target;
        if (current > 0) {
            this._lastNonZero = this.slider.value;
            target = 0;
        } else {
            target = Math.round(Math.max(0.01, this._lastNonZero || 0.25) * 100);
        }
        this._setSliderValue(target / 100);
        this._updateIcon(target);
        requestPercent(VOLUME_REQUEST, target);
    }

    syncFromHost(percent) {
        if (this._dragging)
            return;
        const current = Math.clamp(Math.round(this.slider.value * 100), 0, 100);
        if (current === percent)
            return;
        if (percent > 0)
            this._lastNonZero = percent / 100;
        this._setSliderValue(percent / 100);
        this._updateIcon(percent);
    }

    _updateIcon(percent) {
        let level = 0;
        if (percent > 0)
            level = Math.clamp(Math.ceil(3 * percent / 100), 1, 3);
        this.iconName = VOLUME_ICONS[level];
        this.iconLabel = percent <= 0 ? '取消静音' : '静音';
    }
});

const BrightnessSlider = GObject.registerClass(
class BrightnessSlider extends QuickSlider {
    _init() {
        super._init({iconName: 'display-brightness-symbolic'});
        this.slider.accessible_name = '亮度';
        this._syncing = false;
        this._dragging = false;
        this._sliderChangedId = this.slider.connect('notify::value',
            () => this._sliderChanged());
        this.slider.connect('drag-begin', () => {
            this._dragging = true;
        });
        this.slider.connect('drag-end', () => {
            this._dragging = false;
            this._sliderChanged();
        });
        this._setSliderValue(0.5);
    }

    _setSliderValue(value) {
        this._syncing = true;
        this.slider.block_signal_handler(this._sliderChangedId);
        this.slider.value = value;
        this.slider.unblock_signal_handler(this._sliderChangedId);
        this._syncing = false;
    }

    _sliderChanged() {
        if (this._syncing)
            return;
        const percent = Math.clamp(Math.round(this.slider.value * 100), 0, 100);
        requestPercent(BRIGHTNESS_REQUEST, percent);
    }

    syncFromHost(percent) {
        if (this._dragging)
            return;
        const current = Math.clamp(Math.round(this.slider.value * 100), 0, 100);
        if (current === percent)
            return;
        this._setSliderValue(percent / 100);
    }
});

export class SystemControlItems {
    constructor() {
        this._volume = null;
        this._brightness = null;
        this._pollId = 0;
        this._retryId = 0;
        this._retryCount = 0;
        this._ibusManager = null;
        this._ibusFocusInId = 0;
        this._ibusFocusOutId = 0;
        this._ibusFocused = false;
        this._lastTextInputFocused = null;
    }

    start() {
        ensureControlDir();
        this._volume = new VolumeSlider();
        this._brightness = new BrightnessSlider();
        try {
            this._ibusManager = IBusManager.getIBusManager();
            this._ibusFocusInId = this._ibusManager.connect('focus-in', () => {
                this._ibusFocused = true;
                this._syncTextInputState();
            });
            this._ibusFocusOutId = this._ibusManager.connect('focus-out', () => {
                this._ibusFocused = false;
                this._syncTextInputState();
            });
        } catch (e) {
            console.error(`LinuxHub system control: IBus focus watch failed: ${e}`);
        }
        this._syncTextInputState();
        this._sync();
        this._pollId = GLib.timeout_add(GLib.PRIORITY_DEFAULT, POLL_MS, () => {
            if (!this._volume || !this._brightness)
                return GLib.SOURCE_REMOVE;
            this._sync();
            return GLib.SOURCE_CONTINUE;
        });
        this._retryInsert();
    }

    stop() {
        if (this._ibusManager && this._ibusFocusInId) {
            try {
                this._ibusManager.disconnect(this._ibusFocusInId);
            } catch (e) {
                // Shell may already be tearing down its signal manager.
            }
        }
        if (this._ibusManager && this._ibusFocusOutId) {
            try {
                this._ibusManager.disconnect(this._ibusFocusOutId);
            } catch (e) {
                // Shell may already be tearing down its signal manager.
            }
        }
        this._ibusManager = null;
        this._ibusFocusInId = 0;
        this._ibusFocusOutId = 0;
        this._ibusFocused = false;
        if (this._lastTextInputFocused !== false)
            writeStateFile(TEXT_INPUT_STATE, 0);
        this._lastTextInputFocused = false;
        if (this._pollId) {
            GLib.source_remove(this._pollId);
            this._pollId = 0;
        }
        if (this._retryId) {
            GLib.source_remove(this._retryId);
            this._retryId = 0;
        }
        for (const item of [this._volume, this._brightness]) {
            if (!item)
                continue;
            const parent = item.get_parent();
            if (parent)
                parent.remove_child(item);
            item.destroy();
        }
        this._volume = null;
        this._brightness = null;
    }

    _sync() {
        const volume = readPercent(VOLUME_STATE);
        if (volume !== null && this._volume)
            this._volume.syncFromHost(volume);
        const brightness = readPercent(BRIGHTNESS_STATE);
        if (brightness !== null && this._brightness)
            this._brightness.syncFromHost(brightness);
        this._syncTextInputState();
        this._ensureInserted();
    }

    _syncTextInputState() {
        const focused = Boolean(this._ibusFocused || Main.inputMethod?.currentFocus);
        if (focused === this._lastTextInputFocused)
            return;
        this._lastTextInputFocused = focused;
        writeStateFile(TEXT_INPUT_STATE, focused ? 1 : 0);
    }

    _retryInsert() {
        if (this._retryId || !this._volume)
            return;
        this._retryId = GLib.timeout_add(GLib.PRIORITY_DEFAULT, INSERT_RETRY_MS, () => {
            this._retryId = 0;
            if (!this._volume || !this._brightness)
                return GLib.SOURCE_REMOVE;
            this._retryCount++;
            if (this._ensureInserted())
                return GLib.SOURCE_REMOVE;
            if (this._retryCount >= INSERT_RETRY_LIMIT) {
                this._fallbackInsert();
                return GLib.SOURCE_REMOVE;
            }
            this._retryInsert();
            return GLib.SOURCE_REMOVE;
        });
    }

    _ensureInserted() {
        if (!this._volume || !this._brightness)
            return false;
        const quickSettings = Main.panel?.statusArea?.quickSettings ?? null;
        const menu = quickSettings?.menu ?? null;
        if (!quickSettings || !menu)
            return false;

        // GNOME 原生的音量/亮度滑条依赖 Gvc / gsd-power：容器里的 Gvc 连着
        // PulseAudio，仍会显示一个只改 PulseAudio 音量、改不到 Android 媒体音量
        // 的原生滑条。我们用自己的滑条替换它，插好之后把原生的那条隐藏，避免
        // 控制中心里出现两个音量滑条。
        const hideAnchor = anchor => {
            if (anchor && anchor.visible)
                anchor.visible = false;
        };

        if (!this._volume.get_parent()) {
            const anchor = this._anchorItem(quickSettings._volumeOutput?.quickSettingsItems?.[0]);
            if (anchor) {
                try {
                    menu.insertItemBefore(this._volume, anchor, 2);
                    hideAnchor(anchor);
                } catch (e) {
                    console.error(`LinuxHub system control: volume insert failed: ${e}`);
                }
            }
        } else {
            hideAnchor(this._anchorItem(quickSettings._volumeOutput?.quickSettingsItems?.[0]));
        }

        if (!this._brightness.get_parent()) {
            const anchor = this._anchorItem(quickSettings._brightness?.quickSettingsItems?.[0]);
            if (anchor) {
                try {
                    menu.insertItemBefore(this._brightness, anchor, 2);
                    hideAnchor(anchor);
                } catch (e) {
                    console.error(`LinuxHub system control: brightness insert failed: ${e}`);
                }
            }
        } else {
            hideAnchor(this._anchorItem(quickSettings._brightness?.quickSettingsItems?.[0]));
        }

        return Boolean(this._volume.get_parent() && this._brightness.get_parent());
    }

    _anchorItem(item) {
        if (!item)
            return null;
        return item.get_parent?.() ? item : null;
    }

    _fallbackInsert() {
        const quickSettings = Main.panel?.statusArea?.quickSettings ?? null;
        const menu = quickSettings?.menu ?? null;
        if (!menu)
            return;
        try {
            if (this._volume && !this._volume.get_parent())
                menu.addItem(this._volume, 2);
            if (this._brightness && !this._brightness.get_parent())
                menu.addItem(this._brightness, 2);
        } catch (e) {
            console.error(`LinuxHub system control: fallback insert failed: ${e}`);
        }
    }
}
