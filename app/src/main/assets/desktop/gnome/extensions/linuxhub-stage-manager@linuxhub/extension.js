// LinuxHub Stage Manager — GNOME Shell 46 extension entry point.
//
// The only user entry is Quick Settings -> the card next to "Dark Style".
// No panel.js is overlaid and no GNOME system JS is rewritten.

import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Meta from 'gi://Meta';
import Shell from 'gi://Shell';

import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import {QuickToggle} from 'resource:///org/gnome/shell/ui/quickSettings.js';
import {Extension} from 'resource:///org/gnome/shell/extensions/extension.js';

import {StageManagerController} from './stage-runtime.js';
import {StageSidebar} from './stage-sidebar.js';
import {SystemControlItems} from './system-control.js';

const CARD_TITLE_BY_LANG = {
    zh: '台前调度',
    en: 'Stage Manager',
    ru: 'Stage Manager',
};
function detectCardLang() {
    const locale = (GLib.getenv('LC_ALL') ||
        GLib.getenv('LC_MESSAGES') ||
        GLib.getenv('LANG') || '').toLowerCase();
    if (locale.startsWith('ru'))
        return 'ru';
    if (locale.startsWith('zh'))
        return 'zh';
    if (locale)
        return 'en';
    return 'zh';
}
const CARD_TITLE = CARD_TITLE_BY_LANG[detectCardLang()];
const CARD_ICON = 'view-grid-symbolic';
const INSERT_RETRY_MS = 50;
const INSERT_RETRY_LIMIT = 60;
// The recovered action names are verified; Apple's actual keycaps are not.
// These defaults are provisional LinuxHub accelerators chosen to avoid GNOME
// 46's Super+Alt Left/Right workspace bindings.
const KEYBINDINGS = Object.freeze([
    {key: 'toggle-stage-manager', action: 'toggle'},
    {key: 'cycle-stage-forward', action: 'stage-forward'},
    {key: 'cycle-stage-backward', action: 'stage-backward'},
    {key: 'cycle-window-forward', action: 'window-forward'},
    {key: 'cycle-window-backward', action: 'window-backward'},
]);

const StageManagerToggle = GObject.registerClass(
class StageManagerToggle extends QuickToggle {
    _init(controller) {
        super._init({
            title: CARD_TITLE,
            iconName: CARD_ICON,
            checked: controller.enabled,
        });
        this._controller = controller;
        this._disconnectController = controller.connect(
            () => this._syncFromController());
        this.connect('clicked', () => {
            this._controller.setEnabled(
                !this._controller.enabled, 'ui');
        });
        this.connect('destroy', () => {
            if (this._disconnectController) {
                this._disconnectController();
                this._disconnectController = null;
            }
            this._controller = null;
        });
        this._syncFromController();
    }

    _syncFromController() {
        if (!this._controller)
            return;
        const enabled = this._controller.enabled;
        // Match the system Dark Style tile: title + icon only, no subtitle.
        this.set({checked: enabled});
        if (this.subtitle)
            this.subtitle = '';
    }
});

export default class LinuxHubStageManagerExtension extends Extension {
    enable() {
        // GNOME Shell 46 disables user extensions while `unlock-dialog` is
        // active, then calls enable() on this same instance after unlock.
        // Keep only plain state here so the controller can rebuild the Stage
        // grouping without retaining any GObject across the lock screen.
        const restoredState = this._lockState ?? null;
        this._lockState = null;
        this._controller = new StageManagerController();
        this._controller.start(restoredState);
        this._sidebar = new StageSidebar(this._controller);
        this._sidebar.start();
        this._systemControls = new SystemControlItems();
        this._systemControls.start();

        this._toggle = new StageManagerToggle(this._controller);
        this._settings = null;
        this._boundKeybindings = [];
        try {
            this._settings = this.getSettings();
        } catch (e) {
            console.error(
                `LinuxHub Stage Manager: settings schema unavailable: ${e}`);
        }
        this._addKeybindings();
        this._insertRetryId = 0;
        this._insertRetries = 0;
        this._sessionModeSignal = Main.sessionMode.connect(
            'updated', () => this._scheduleInsert());
        this._tryInsertCard();
    }

    disable() {
        this._lockState = Main.sessionMode?.isLocked
            ? this._controller?.exportState?.() ?? null
            : null;
        this._removeKeybindings();
        this._settings = null;
        if (this._insertRetryId) {
            GLib.source_remove(this._insertRetryId);
            this._insertRetryId = 0;
        }
        if (this._sessionModeSignal) {
            Main.sessionMode.disconnect(this._sessionModeSignal);
            this._sessionModeSignal = 0;
        }
        if (this._systemControls) {
            this._systemControls.stop();
            this._systemControls = null;
        }
        if (this._toggle) {
            const parent = this._toggle.get_parent();
            if (parent)
                parent.remove_child(this._toggle);
            this._toggle.destroy();
            this._toggle = null;
        }
        if (this._sidebar) {
            this._sidebar.stop();
            this._sidebar = null;
        }
        if (this._controller) {
            this._controller.stop();
            this._controller = null;
        }
    }

    _addKeybindings() {
        if (!this._settings)
            return;
        for (const {key, action} of KEYBINDINGS) {
            let accelerators = [];
            try {
                accelerators = this._settings.get_strv(key) ?? [];
            } catch (e) {
                console.error(
                    `LinuxHub Stage Manager: keybinding read failed (${key}): ${e}`);
                continue;
            }
            if (!accelerators.length)
                continue;
            try {
                Main.wm.addKeybinding(
                    key,
                    this._settings,
                    Meta.KeyBindingFlags.NONE,
                    Shell.ActionMode.NORMAL | Shell.ActionMode.OVERVIEW,
                    () => this._runKeybindingAction(action),
                );
                this._boundKeybindings.push(key);
            } catch (e) {
                console.error(
                    `LinuxHub Stage Manager: keybinding add failed (${key}): ${e}`);
            }
        }
    }

    _removeKeybindings() {
        for (const key of this._boundKeybindings ?? []) {
            try {
                Main.wm.removeKeybinding(key);
            } catch (e) {
                // Main.wm may already be tearing down during Shell shutdown.
            }
        }
        this._boundKeybindings = [];
    }

    _runKeybindingAction(action) {
        if (!this._controller)
            return;
        switch (action) {
        case 'toggle':
            this._controller.setEnabled(
                !this._controller.enabled, 'hotkey');
            break;
        case 'stage-forward':
            this._controller.cycleStage(1);
            break;
        case 'stage-backward':
            this._controller.cycleStage(-1);
            break;
        case 'window-forward':
            this._controller.cycleWindow(1);
            break;
        case 'window-backward':
            this._controller.cycleWindow(-1);
            break;
        }
    }

    _scheduleInsert() {
        this._tryInsertCard();
    }

    _tryInsertCard() {
        if (!this._toggle)
            return;

        const quickSettings = Main.panel?.statusArea?.quickSettings ?? null;
        const menu = quickSettings?.menu ?? null;
        if (!quickSettings || !menu) {
            this._retryInsert();
            return;
        }

        if (this._toggle.get_parent()) {
            this._cancelInsertRetry();
            return;
        }

        const darkModeItem =
            quickSettings._darkMode?.quickSettingsItems?.[0] ?? null;
        const darkModeParent = darkModeItem?.get_parent?.() ?? null;

        if (!darkModeItem || !darkModeParent) {
            if (this._insertRetries >= INSERT_RETRY_LIMIT) {
                this._cancelInsertRetry();
                try {
                    menu.addItem(this._toggle, 1);
                } catch (e) {
                    console.error(
                        `LinuxHub Stage Manager: fallback card insert failed: ${e}`);
                }
                return;
            }
            this._retryInsert();
            return;
        }

        this._cancelInsertRetry();
        try {
            const children = darkModeParent.get_children();
            const index = children.indexOf(darkModeItem);
            const successor = index >= 0 && index + 1 < children.length
                ? children[index + 1]
                : null;
            if (successor)
                menu.insertItemBefore(this._toggle, successor, 1);
            else
                menu.addItem(this._toggle, 1);
        } catch (e) {
            console.error(`LinuxHub Stage Manager: card insert failed: ${e}`);
        }
    }

    _retryInsert() {
        if (this._insertRetryId || !this._toggle)
            return;
        this._insertRetries++;
        this._insertRetryId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            INSERT_RETRY_MS,
            () => {
                this._insertRetryId = 0;
                this._tryInsertCard();
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _cancelInsertRetry() {
        if (this._insertRetryId) {
            GLib.source_remove(this._insertRetryId);
            this._insertRetryId = 0;
        }
        this._insertRetries = 0;
    }
}
