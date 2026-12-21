// LinuxHub Stage Manager runtime for GNOME Shell 46.
//
// This file owns the GI-facing side: persistent control-center state, the
// session-bus bridge, and the first native window orchestration pass. Pure
// state and geometry stay in stage-core.js / stage-layout.js / stage-store.js.

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Meta from 'gi://Meta';
import Mtk from 'gi://Mtk';
import Shell from 'gi://Shell';

import * as Main from 'resource:///org/gnome/shell/ui/main.js';

import {
    StageManagerCore,
    buildRestoreWindowIDMap,
    createStageManagerLockState,
    detachSavedWindow,
    restoreStageManagerCore,
    remainingRestoredWindowCount,
    resolveMinimizationPlacement,
    stageManagerLockStateMap,
} from './stage-core.js';
import {
    defaultStageManagerConfig,
    normalizeStageManagerConfig,
    serializeStageManagerConfig,
    stageManagerConfigsEqual,
    tryParseStageManagerConfig,
} from './stage-store.js';
import {
    DRAG_ENTER_STRIP,
} from './stage-layout.js';

const CONFIG_DIR_NAME = 'linuxhub';
const CONFIG_FILE_NAME = 'stage-manager.json';
const SESSION_PERSIST_DELAY_MS = 120;
// GNOME Shell 46 windowManager.js uses these exact values for its native
// minimize/unminimize ease. Fake minimize must reuse the same timing/mode;
// otherwise the actor jumps straight offscreen and the animation is skipped.
const FAKE_MINIMIZE_DURATION_MS = 400;
const FAKE_MINIMIZE_ANIMATION_MODE = 4; // Clutter.AnimationMode.EASE_OUT_EXPO (GNOME 46 value)
const FAKE_MINIMIZE_OFFSCREEN_X = -100000;

export const STAGE_MANAGER_DBUS_NAME = 'org.linuxhub.StageManager';
export const STAGE_MANAGER_DBUS_PATH = '/org/linuxhub/StageManager';

const STAGE_MANAGER_INTERFACE = `
<node>
  <interface name="org.linuxhub.StageManager">
    <method name="GetEnabled">
      <arg type="b" direction="out"/>
    </method>
    <method name="SetEnabled">
      <arg type="b" direction="in"/>
    </method>
    <method name="Toggle"/>
    <method name="ShowEmptyStage">
      <arg type="b" direction="out"/>
    </method>
    <method name="RestoreMinimizedWindow">
      <arg type="s" direction="in"/>
      <arg type="b" direction="out"/>
    </method>
    <property name="Enabled" type="b" access="readwrite"/>
    <signal name="StateChanged">
      <arg type="b"/>
    </signal>
  </interface>
</node>`;

function isManagedWindow(win) {
    if (!win)
        return false;
    if (win.get_window_type() !== Meta.WindowType.NORMAL)
        return false;
    if (win.skip_taskbar)
        return false;
    if (typeof win.is_attached_dialog === 'function' && win.is_attached_dialog())
        return false;
    // GNOME Shell 46 distinguishes user-stuck windows (`is_on_all_workspaces`)
    // from windows that can never be un-stuck (`is_always_on_all_workspaces`).
    // Both live on every workspace at once, so neither belongs to one Stage.
    if (typeof win.is_on_all_workspaces === 'function' &&
        win.is_on_all_workspaces())
        return false;
    if (typeof win.is_always_on_all_workspaces === 'function' &&
        win.is_always_on_all_workspaces())
        return false;
    return true;
}

function windowAppId(win) {
    const tracker = Shell.WindowTracker.get_default();
    const app = tracker.get_window_app(win);
    const trackerId = app && typeof app.get_id === 'function'
        ? app.get_id()
        : null;

    // GNOME Shell creates a window-backed Shell.App with an id such as
    // "window:1" for applications that have no matching .desktop file. That
    // id is process-local and hides the real Wayland/GTK app identity, so use
    // it only after explicit application metadata has been tried.
    if (trackerId && !trackerId.startsWith('window:'))
        return trackerId;
    if (typeof win.get_gtk_application_id === 'function') {
        const gtkId = win.get_gtk_application_id();
        if (gtkId)
            return gtkId;
    }
    if (typeof win.get_wm_class === 'function') {
        const wmClass = win.get_wm_class();
        if (wmClass)
            return wmClass;
    }
    if (trackerId)
        return trackerId;
    return `window:${win.get_id()}`;
}

function isWindowFullscreen(win) {
    if (typeof win.is_fullscreen === 'function')
        return Boolean(win.is_fullscreen());
    return Boolean(win.fullscreen);
}

function isWindowMaximized(win) {
    if (!win)
        return false;
    if (typeof win.get_maximized === 'function') {
        const flags = win.get_maximized();
        return typeof flags === 'number' ? flags !== 0 : Boolean(flags);
    }
    return Boolean(win.maximized);
}

function windowTitle(win) {
    return typeof win.get_title === 'function' ? win.get_title() : '';
}

function windowRecord(win) {
    return {
        id: win.get_id(),
        appId: windowAppId(win),
        title: windowTitle(win),
        minimized: Boolean(win.minimized),
        maximized: isWindowMaximized(win),
        fullscreen: isWindowFullscreen(win),
        stableSequence: typeof win.get_stable_sequence === 'function'
            ? win.get_stable_sequence()
            : null,
        pid: typeof win.get_pid === 'function' ? win.get_pid() : null,
        wmClass: typeof win.get_wm_class === 'function'
            ? win.get_wm_class()
            : null,
    };
}

function sameSessionState(left, right) {
    return JSON.stringify(left ?? null) === JSON.stringify(right ?? null);
}

const TILED_WINDOW_GAP = 8;

// Edge-drag tiling layout. 300px hot-zone boundaries and half/thirds geometry
// follow the recovered Stage Manager drag constants (reverse doc §AQ/§AR).
function tiledRectsForCount(area, count, direction = 'left') {
    const gap = TILED_WINDOW_GAP;
    const x = Number(area?.x) || 0;
    const y = Number(area?.y) || 0;
    const width = Math.max(1, Number(area?.width) || 1);
    const height = Math.max(1, Number(area?.height) || 1);
    const innerHeight = Math.max(1, height - gap * 2);
    const rects = [];
    if (count <= 1) {
        const half = Math.max(1, Math.round((width - gap * 3) / 2));
        rects.push({
            x: direction === 'right' ? x + width - gap - half : x + gap,
            y: y + gap,
            width: half,
            height: innerHeight,
        });
        return rects;
    }
    if (count === 2) {
        const half = Math.max(1, Math.round((width - gap * 3) / 2));
        rects.push({x: x + gap, y: y + gap, width: half, height: innerHeight});
        rects.push({
            x: x + gap * 2 + half,
            y: y + gap,
            width: Math.max(1, width - half - gap * 3),
            height: innerHeight,
        });
        return rects;
    }
    const third = Math.max(1, Math.round((width - gap * 4) / 3));
    rects.push({x: x + gap, y: y + gap, width: third, height: innerHeight});
    rects.push({
        x: x + gap * 2 + third,
        y: y + gap,
        width: third,
        height: innerHeight,
    });
    rects.push({
        x: x + gap * 3 + third * 2,
        y: y + gap,
        width: Math.max(1, width - third * 2 - gap * 4),
        height: innerHeight,
    });
    return rects;
}

function disconnectSignal(target, id) {
    if (!target || !id)
        return;
    try {
        target.disconnect(id);
    } catch (e) {
        // The actor may already have been disposed during Shell shutdown.
    }
}

class StageManagerDBusService {
    constructor(controller) {
        this._controller = controller;
        this._destroyed = false;
        this._impl = Gio.DBusExportedObject.wrapJSObject(
            STAGE_MANAGER_INTERFACE, this);
        this._impl.export(Gio.DBus.session, STAGE_MANAGER_DBUS_PATH);
        this._nameId = Gio.bus_own_name_on_connection(
            Gio.DBus.session,
            STAGE_MANAGER_DBUS_NAME,
            Gio.BusNameOwnerFlags.NONE,
            null,
            null,
        );
    }

    GetEnabled() {
        return this._controller.enabled;
    }

    SetEnabled(enabled) {
        if (typeof enabled !== 'boolean')
            return;
        this._controller.setEnabled(enabled, 'dbus');
    }

    Toggle() {
        this._controller.setEnabled(!this._controller.enabled, 'dbus');
    }

    ShowEmptyStage() {
        return this._controller.showEmptyStage();
    }

    RestoreMinimizedWindow(windowID) {
        return this._controller.restoreMinimizedWindow(windowID);
    }

    get Enabled() {
        return this._controller.enabled;
    }

    set Enabled(enabled) {
        if (typeof enabled === 'boolean')
            this._controller.setEnabled(enabled, 'dbus');
    }

    notifyChanged(enabled) {
        if (this._destroyed || !this._impl)
            return;
        this._impl.emit_property_changed(
            'Enabled', new GLib.Variant('b', enabled));
        this._impl.emit_signal(
            'StateChanged', new GLib.Variant('(b)', [enabled]));
    }

    destroy() {
        if (this._destroyed)
            return;
        this._destroyed = true;
        try {
            this._impl.unexport();
        } catch (e) {
            console.error(`LinuxHub Stage Manager: D-Bus unexport failed: ${e}`);
        }
        this._impl = null;
        if (this._nameId) {
            Gio.bus_unown_name(this._nameId);
            this._nameId = 0;
        }
    }
}

/**
 * Minimal native window orchestration pass.
 *
 * This establishes the verified Stage grouping and current-stage behavior,
 * using Mutter's own minimize/unminimize lifecycle. The custom sidebar, clone
 * geometry and spring transitions are intentionally layered on top later; they
 * must not be faked by changing these state transitions.
 */
export class StageManagerRuntime {
    constructor({
        preferences = () => ({}),
        stripAnchors = null,
        windowDropTarget = null,
        windowSnapshot = null,
    } = {}) {
        this._preferences = preferences;
        this._stripAnchors = typeof stripAnchors === 'function'
            ? stripAnchors
            : null;
        this._windowDropTarget = typeof windowDropTarget === 'function'
            ? windowDropTarget
            : null;
        this._windowSnapshot = typeof windowSnapshot === 'function'
            ? windowSnapshot
            : null;
        this._enabled = false;
        this._workspaces = new Map();
        this._pendingRestore = new Map();
        this._deferredRestore = new Map();
        this._windowWorkspaceSignals = new Map();
        this._windowMinimizeSignals = new Map();
        this._pendingWorkspaceMoves = new Set();
        this._pendingWorkspaceFlushId = 0;
        this._windowsByID = new Map();
        this._minimizedByEngine = new Set();
        // User-minimized windows are also kept mapped and parked offscreen:
        // Stage Manager owns their minimized cards, never Mutter's native
        // minimize lifecycle. This set mirrors the core `minimized` flag for
        // live windows so a re-adopt cannot lose the user's intent.
        this._userMinimizedByEngine = new Set();
        this._parkedWindowActors = new Map();
        this._convertingUserMinimize = new Set();
        this._displaySignals = [];
        this._windowManagerSignals = [];
        this._workspaceSignals = [];
        this._switchTimerId = 0;
        this._switching = false;
        this._nextSpaceNumber = 1;
        this._listeners = new Set();
        this._engineBusy = new Map();
        // Last ARC anchor written by this extension per window. Kept
        // separately from GNOME's icon-geometry slot so we can tell when
        // Ubuntu Dock has replaced it with its own Dock-icon rect.
        this._appliedAnchors = new Map();
        this._nonStageIconGeometry = new Map();
        // Drag-out restore owns one explicit target rectangle for the native
        // unminimize ease. Keeping it here lets _syncWorkspaceVisibility use
        // the dragged window's grown rect instead of snapping back to the
        // minimized card's strip anchor.
        this._pendingRestoreAnchors = new Map();
        this._focusAfterEngineRestore = new Set();
        // Wayland clients only adopt a new frame rect when they acknowledge
        // the configure. Unminimizing before that ack makes GNOME animate the
        // window to its OLD rect and jump again afterwards, so a drag-out
        // restore waits here until the requested geometry is really in place.
        this._pendingVisibleRestores = new Map();
    }

    get enabled() {
        return this._enabled;
    }

    _windowActor(win) {
        try {
            return win?.get_compositor_private?.() ?? null;
        } catch (e) {
            return null;
        }
    }

    // Keep the real Meta.WindowActor mapped and painting for Clutter.Clone,
    // but animate its visual transform exactly like GNOME Shell's native
    // minimize/unminimize ease before parking it outside every monitor.
    _actorVisibleGeometry(actor) {
        try {
            const x = Number(actor.x) || 0;
            const y = Number(actor.y) || 0;
            const width = Number(actor.width) || 0;
            const height = Number(actor.height) || 0;
            if (width <= 0 || height <= 0)
                return null;
            let scaleX = 1;
            let scaleY = 1;
            if (typeof actor.get_scale === 'function') {
                const scale = actor.get_scale();
                if (Array.isArray(scale)) {
                    scaleX = Number(scale[0]) || 1;
                    scaleY = Number(scale[1]) || 1;
                }
            } else {
                scaleX = Number(actor.scale_x) || 1;
                scaleY = Number(actor.scale_y) || 1;
            }
            let pivotX = 0;
            let pivotY = 0;
            if (typeof actor.get_pivot_point === 'function') {
                const pivot = actor.get_pivot_point();
                if (Array.isArray(pivot)) {
                    pivotX = Number(pivot[0]) || 0;
                    pivotY = Number(pivot[1]) || 0;
                }
            } else {
                pivotX = Number(actor.pivot_point_x) || 0;
                pivotY = Number(actor.pivot_point_y) || 0;
            }
            return {
                x,
                y,
                width,
                height,
                scaleX,
                scaleY,
                pivotX,
                pivotY,
                opacity: Number.isFinite(Number(actor.opacity))
                    ? Number(actor.opacity)
                    : 255,
                translationX: Number(actor.translation_x) || 0,
                translationY: Number(actor.translation_y) || 0,
            };
        } catch (e) {
            return null;
        }
    }

    _anchorRect(anchor) {
        const rect = this._normalizeRect(anchor);
        if (!rect)
            return null;
        return rect;
    }

    _removeActorTransitions(actor) {
        if (!actor)
            return;
        try {
            if (typeof actor.remove_all_transitions === 'function')
                actor.remove_all_transitions();
            else if (typeof actor.remove_transition === 'function')
                actor.remove_transition('linuxhub-fake-minimize');
        } catch (e) {
            // Disposed actor or older Clutter build.
        }
    }

    _animateActorToParked(win, anchor = null, {duration = FAKE_MINIMIZE_DURATION_MS} = {}) {
        const actor = this._windowActor(win);
        if (!actor)
            return false;
        const current = this._parkedWindowActors.get(win) ?? null;
        if (current?.transition === 'parked')
            return true;
        const geometry = current?.geometry ?? this._actorVisibleGeometry(actor);
        if (!geometry)
            return false;
        this._parkedWindowActors.set(win, {
            ...current,
            geometry,
            transition: 'parking',
        });
        const target = this._anchorRect(anchor);
        let xDest = FAKE_MINIMIZE_OFFSCREEN_X;
        let yDest = geometry.y;
        let xScale = 0;
        let yScale = 0;
        if (target) {
            xDest = target.x;
            yDest = target.y;
            xScale = target.width / Math.max(1, geometry.width);
            yScale = target.height / Math.max(1, geometry.height);
        }
        try {
            this._removeActorTransitions(actor);
            actor.set_pivot_point(0, 0);
            const finish = () => {
                const state = this._parkedWindowActors.get(win);
                if (!state)
                    return;
                try {
                    actor.translation_x = FAKE_MINIMIZE_OFFSCREEN_X;
                    actor.translation_y = 0;
                    actor.set_position(geometry.x, geometry.y);
                    actor.set_scale(geometry.scaleX, geometry.scaleY);
                    actor.set_opacity(geometry.opacity);
                    actor.set_pivot_point(geometry.pivotX, geometry.pivotY);
                } catch (e) {
                    // Actor may be disposed while the ease runs.
                }
                this._parkedWindowActors.set(win, {
                    ...state,
                    transition: 'parked',
                });
            };
            if (duration <= 0) {
                actor.set_position(xDest, yDest);
                actor.set_scale(xScale, yScale);
                actor.set_opacity(0);
                finish();
                return true;
            }
            actor.ease({
                x: xDest,
                y: yDest,
                scale_x: xScale,
                scale_y: yScale,
                opacity: 0,
                duration,
                mode: FAKE_MINIMIZE_ANIMATION_MODE,
                onStopped: finish,
            });
            return true;
        } catch (e) {
            this._parkedWindowActors.delete(win);
            return false;
        }
    }

    _animateActorToVisible(win, anchor = null, {duration = FAKE_MINIMIZE_DURATION_MS} = {}) {
        const actor = this._windowActor(win);
        const original = this._parkedWindowActors.get(win) ?? null;
        if (!actor)
            return false;
        const parkedGeometry = original?.geometry ??
            this._actorVisibleGeometry(actor);
        if (!parkedGeometry)
            return false;
        // Drag-out restore already chose a final screen rect. The parked
        // geometry is only the old pre-minimize frame, so using it as the ease
        // destination makes the window flash at the drop point and fly back
        // to where it was before being collected. Keep the old geometry for
        // normal card/stage restores, but overwrite it with the release rect
        // whenever the drag path owns the target.
        const restoreRect = this._pendingRestoreAnchors.get(win) ?? null;
        const geometry = restoreRect ? {
            ...parkedGeometry,
            x: restoreRect.x,
            y: restoreRect.y,
            width: restoreRect.width,
            height: restoreRect.height,
            translationX: 0,
            translationY: 0,
        } : parkedGeometry;
        this._parkedWindowActors.set(win, {
            ...original,
            geometry,
            transition: 'restoring',
        });
        const target = restoreRect ?? this._anchorRect(anchor);
        let xDest = geometry.x;
        let yDest = geometry.y;
        let xScale = geometry.scaleX;
        let yScale = geometry.scaleY;
        try {
            this._removeActorTransitions(actor);
            actor.set_pivot_point(0, 0);
            actor.set_position(geometry.x, geometry.y);
            actor.set_scale(geometry.scaleX, geometry.scaleY);
            actor.set_opacity(geometry.opacity);
            actor.translation_x = geometry.translationX;
            actor.translation_y = geometry.translationY;
            if (target) {
                const startX = target.x;
                const startY = target.y;
                const startScaleX = target.width / Math.max(1, geometry.width);
                const startScaleY = target.height / Math.max(1, geometry.height);
                actor.set_position(startX, startY);
                actor.set_scale(startScaleX, startScaleY);
                actor.set_opacity(0);
            } else {
                // No card anchor (for example a programmatic restore): start
                // from the parked offscreen transform instead of snapping in.
                actor.translation_x = 0;
                actor.translation_y = 0;
                actor.set_position(FAKE_MINIMIZE_OFFSCREEN_X, geometry.y);
                actor.set_scale(0, 0);
                actor.set_opacity(0);
            }
            const finish = () => {
                const state = this._parkedWindowActors.get(win);
                if (!state)
                    return;
                try {
                    actor.set_position(geometry.x, geometry.y);
                    actor.set_scale(geometry.scaleX, geometry.scaleY);
                    actor.set_opacity(geometry.opacity);
                    actor.set_pivot_point(geometry.pivotX, geometry.pivotY);
                    actor.translation_x = geometry.translationX;
                    actor.translation_y = geometry.translationY;
                } catch (e) {
                    // Actor may be disposed while the ease runs.
                }
                this._parkedWindowActors.delete(win);
            };
            if (duration <= 0) {
                finish();
                return true;
            }
            actor.ease({
                x: xDest,
                y: yDest,
                scale_x: xScale,
                scale_y: yScale,
                opacity: geometry.opacity,
                duration,
                mode: FAKE_MINIMIZE_ANIMATION_MODE,
                onStopped: finish,
            });
            return true;
        } catch (e) {
            return false;
        }
    }

    _parkWindowActor(win, anchor = null, options = {}) {
        const actor = this._windowActor(win);
        if (!actor)
            return false;
        if (this._parkedWindowActors.has(win))
            return true;
        return this._animateActorToParked(win, anchor, options);
    }

    _restoreWindowActor(win, anchor = null, options = {}) {
        const actor = this._windowActor(win);
        if (!actor)
            return false;
        if (!this._parkedWindowActors.has(win)) {
            try {
                actor.translation_x = 0;
                actor.translation_y = 0;
            } catch (e) {
                // Actor may be disposed.
            }
            return true;
        }
        return this._animateActorToVisible(win, anchor, options);
    }

    _finishFakeMinimizeWithoutAnimation(win) {
        const actor = this._windowActor(win);
        const state = this._parkedWindowActors.get(win) ?? null;
        if (!actor || !state)
            return;
        this._removeActorTransitions(actor);
        try {
            const geometry = state.geometry ?? this._actorVisibleGeometry(actor);
            if (geometry) {
                actor.set_position(geometry.x, geometry.y);
                actor.set_scale(geometry.scaleX, geometry.scaleY);
                actor.set_opacity(geometry.opacity);
                actor.set_pivot_point(geometry.pivotX, geometry.pivotY);
            }
            actor.translation_x = FAKE_MINIMIZE_OFFSCREEN_X;
            actor.translation_y = 0;
        } catch (e) {
            // Actor may be disposed.
        }
        this._parkedWindowActors.set(win, {...state, transition: 'parked'});
    }

    _convertUserMinimizeToFake(win) {
        if (!win)
            return;
        this._userMinimizedByEngine.add(win);
        const actor = this._windowActor(win);
        if (actor && !this._parkedWindowActors.has(win)) {
            const geometry = this._actorVisibleGeometry(actor);
            if (geometry) {
                this._parkedWindowActors.set(win, {
                    geometry,
                    transition: 'native-minimizing',
                });
            }
        }
        const anchor = this._stripAnchor(
            `minimized:${String(win.get_id())}`, 'minimized') ??
            this._stripAnchor(
                this._workspaceEntryForWindow(win)?.core?.getStageIDForWindow(
                    String(win.get_id())), 'minimize');
        // Mutter has already started its native 400ms minimize ease when the
        // ShellWM minimize signal fires. Let that exact ease finish, then
        // unminimize into fake mode so the real actor stays mapped for clones.
        if (!win.minimized || this._convertingUserMinimize.has(win))
            return;
        this._convertingUserMinimize.add(win);
        const finish = () => {
            if (!this._enabled || !this._userMinimizedByEngine.has(win))
                return;
            this._finishFakeMinimizeWithoutAnimation(win);
            if (win.minimized) {
                try {
                    win.unminimize();
                } catch (e) {
                    this._convertingUserMinimize.delete(win);
                }
            }
        };
        GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            FAKE_MINIMIZE_DURATION_MS + 40,
            () => {
                finish();
                return GLib.SOURCE_REMOVE;
            },
        );
        GLib.timeout_add(GLib.PRIORITY_DEFAULT, 500, () => {
            this._convertingUserMinimize.delete(win);
            return GLib.SOURCE_REMOVE;
        });
    }

    _clearUserFakeMinimize(win) {
        if (!win)
            return;
        this._userMinimizedByEngine.delete(win);
        this._convertingUserMinimize.delete(win);
        this._restoreWindowActor(win, null, {duration: 0});
    }

    _captureWindowSnapshot(win, replace = false) {
        if (!this._windowSnapshot || !win)
            return false;
        try {
            return Boolean(this._windowSnapshot(win, replace));
        } catch (e) {
            return false;
        }
    }

    _windowDropTargetAt(pointerX, pointerY) {
        if (!this._windowDropTarget)
            return null;
        try {
            return this._windowDropTarget(pointerX, pointerY) ?? null;
        } catch (e) {
            return null;
        }
    }

    enable(restoredState = null) {
        if (this._enabled)
            return;
        this._enabled = true;
        this._quiesceConflictingTiling();
        this._pendingRestore = stageManagerLockStateMap(restoredState);
        this._deferredRestore.clear();
        this._pendingWorkspaceMoves.clear();
        this._cancelPendingWorkspaceFlush();

        this._connect(this._windowManagerSignals, global.window_manager, 'map',
            (_wm, actor) => this._queueAdopt(actor?.meta_window));
        this._connect(this._windowManagerSignals, global.window_manager, 'destroy',
            (_wm, actor) => this._onWindowDestroy(actor?.meta_window));
        this._connect(this._windowManagerSignals, global.window_manager, 'minimize',
            (_wm, actor) => this._onWindowMinimize(actor?.meta_window));
        this._connect(this._windowManagerSignals, global.window_manager, 'unminimize',
            (_wm, actor) => this._onWindowUnminimize(actor?.meta_window));
        this._connect(this._windowManagerSignals, global.window_manager, 'size-change',
            (_wm, actor) => this._onWindowSizeChange(actor?.meta_window));

        this._connect(this._displaySignals, global.display, 'notify::focus-window',
            () => this._onFocusChanged());
        this._connect(this._displaySignals, global.display, 'in-fullscreen-changed',
            () => this._onDisplayFullscreenChanged());
        this._connect(this._workspaceSignals, global.workspace_manager,
            'active-workspace-changed', () => this._onActiveWorkspaceChanged());
        this._connect(this._workspaceSignals, global.workspace_manager,
            'workspace-added', () => this._onActiveWorkspaceChanged());
        this._connect(this._workspaceSignals, global.workspace_manager,
            'workspace-removed', () => this._pruneDeadWorkspaces());

        const ws = global.workspace_manager.get_active_workspace();
        if (ws) {
            const entry = this._ensureWorkspace(ws);
            this._syncWorkspaceVisibility(entry);
        }
        this._notify();
    }

    exportState() {
        if (!this._enabled)
            return null;
        const workspaces = [];
        const exportedIndexes = new Set();
        // While replacement applications are still reconnecting, the saved
        // template is the user's intended Stage map. Do not let the partially
        // reconstructed live core overwrite it during Shell startup.
        for (const [workspaceIndex, state] of this._deferredRestore) {
            if (workspaceIndex < 0 || exportedIndexes.has(workspaceIndex))
                continue;
            exportedIndexes.add(workspaceIndex);
            workspaces.push({workspaceIndex, state});
        }
        for (const [workspace, entry] of this._workspaces) {
            const workspaceIndex = this._workspaceIndex(workspace);
            if (workspaceIndex < 0 || exportedIndexes.has(workspaceIndex))
                continue;
            exportedIndexes.add(workspaceIndex);
            workspaces.push({
                workspaceIndex,
                state: entry.core.toJSON(),
            });
        }
        for (const [workspaceIndex, state] of this._pendingRestore) {
            if (exportedIndexes.has(workspaceIndex))
                continue;
            exportedIndexes.add(workspaceIndex);
            workspaces.push({workspaceIndex, state});
        }
        return createStageManagerLockState(workspaces);
    }

    disable() {
        if (!this._enabled)
            return;
        this._enabled = false;
        const interruptedHidden = new Set(
            [...this._engineBusy.entries()]
                .filter(([, busy]) => busy.direction === 'hidden')
                .map(([win]) => win));
        this._cancelSwitchTimer();
        this._cancelEngineTimers();
        this._cancelPendingWorkspaceFlush();

        for (const [target, ids] of [
            [global.window_manager, this._windowManagerSignals],
            [global.display, this._displaySignals],
            [global.workspace_manager, this._workspaceSignals],
        ]) {
            for (const id of ids)
                disconnectSignal(target, id);
            ids.length = 0;
        }
        for (const [win, id] of [...this._windowWorkspaceSignals.entries()])
            disconnectSignal(win, id);
        this._windowWorkspaceSignals.clear();
        for (const [win, id] of [...this._windowMinimizeSignals.entries()])
            disconnectSignal(win, id);
        this._windowMinimizeSignals.clear();
        this._pendingWorkspaceMoves.clear();

        for (const win of new Set([
            ...this._minimizedByEngine,
            ...this._userMinimizedByEngine,
        ])) {
            if (!win)
                continue;
            if (win.minimized) {
                try {
                    win.unminimize();
                } catch (e) {
                    // The window may have disappeared while hidden.
                }
            }
        }
        for (const win of [...this._parkedWindowActors.keys()])
            this._restoreWindowActor(win, null, {duration: 0});
        this._minimizedByEngine.clear();
        this._userMinimizedByEngine.clear();
        this._convertingUserMinimize.clear();
        this._parkedWindowActors.clear();
        this._pendingRestoreAnchors.clear();
        this._focusAfterEngineRestore.clear();
        this._cancelPendingVisibleRestores();
        this._restoreAllFallbackAnchors();
        this._windowsByID.clear();
        this._workspaces.clear();
        this._pendingRestore.clear();
        this._deferredRestore.clear();
        this._switching = false;
        this._restoreConflictingTiling();
        this._notify();
    }

    _isWindowParked(win) {
        return Boolean(win) &&
            (this._minimizedByEngine.has(win) ||
             this._userMinimizedByEngine.has(win));
    }

    _afterEngineTransition(win) {
        if (!this._enabled || !win)
            return;
        const workspace = win.get_workspace?.() ?? null;
        if (!workspace || workspace !== this._activeWorkspace())
            return;
        const restoreRect = this._pendingRestoreAnchors.get(win) ?? null;
        const entry = this._workspaces.get(workspace);
        if (entry)
            this._syncWorkspaceVisibility(entry);
        if (restoreRect && isManagedWindow(win) &&
            !this._isWindowParked(win) &&
            !this._rectsMatch(this._windowFrameRect(win), restoreRect)) {
            // Safety net: if the client never acknowledged the configure
            // issued before unminimize, place it at the release rect once the
            // native ease has finished instead of leaving it at the old spot.
            this._tileWindow(win, restoreRect);
        }
        this._pendingRestoreAnchors.delete(win);
        if (isManagedWindow(win) && !this._isWindowParked(win))
            this._captureWindowSnapshot(win, false);
        if (this._focusAfterEngineRestore.delete(win) &&
            win && !this._isWindowParked(win) && isManagedWindow(win)) {
            try {
                win.activate(global.get_current_time());
            } catch (e) {
                console.error(
                    `LinuxHub Stage Manager: restore focus failed: ${e}`);
            }
        }
    }

    _iconGeometryOf(win) {
        try {
            const geometry = win?.get_icon_geometry?.() ?? null;
            if (!geometry)
                return null;
            if (Array.isArray(geometry)) {
                const rect = geometry[1] ?? null;
                if (!rect)
                    return null;
                const width = Number(rect.width) || 0;
                const height = Number(rect.height) || 0;
                if (width <= 0 || height <= 0)
                    return null;
                return {
                    x: Number(rect.x) || 0,
                    y: Number(rect.y) || 0,
                    width,
                    height,
                };
            }
            const width = Number(geometry.width) || 0;
            const height = Number(geometry.height) || 0;
            if (width <= 0 || height <= 0)
                return null;
            return {
                x: Number(geometry.x) || 0,
                y: Number(geometry.y) || 0,
                width,
                height,
            };
        } catch (e) {
            return null;
        }
    }

    _restoreIconGeometry(win, geometry) {
        if (!win || typeof win.set_icon_geometry !== 'function')
            return;
        try {
            if (!geometry) {
                win.set_icon_geometry(null);
                return;
            }
            win.set_icon_geometry(new Mtk.Rectangle({
                x: Math.round(geometry.x),
                y: Math.round(geometry.y),
                width: Math.max(1, Math.round(geometry.width)),
                height: Math.max(1, Math.round(geometry.height)),
            }));
        } catch (e) {
            // Nullable geometry is not accepted by every Mutter build. The
            // next transition overwrites the anchor, so a failed clear is safe.
        }
    }

    _startEngineTransition(win, direction, anchor, action) {
        // One native ease per actor. A fast opposite click while an ease is
        // running must be queued as the latest desired state; dropping it left
        // the window at the tiny minimized rect.
        const pending = this._engineBusy.get(win);
        if (pending) {
            if (pending.direction !== direction) {
                pending.pendingDirection = direction;
                pending.pendingAnchor = anchor ?? pending.pendingAnchor ?? null;
                pending.pendingAction = action;
            }
            return true;
        }
        const busy = {
            direction,
            timerId: 0,
            previousIconGeometry: this._iconGeometryOf(win),
            pendingDirection: null,
            pendingAnchor: null,
            pendingAction: null,
        };
        this._engineBusy.set(win, busy);
        if (anchor)
            this._applyWindowAnchor(win, anchor);
        if (direction === 'visible') {
            this._minimizedByEngine.delete(win);
            this._userMinimizedByEngine.delete(win);
        }
        let ok = false;
        try {
            action();
            ok = true;
        } catch (e) {
            console.error(`LinuxHub Stage Manager: native ${direction} transition failed: ${e}`);
        }
        if (!ok) {
            this._engineBusy.delete(win);
            this._restoreIconGeometry(win, busy.previousIconGeometry);
            return false;
        }
        if (direction === 'visible') {
            const restoreRect = this._pendingRestoreAnchors.get(win) ?? null;
            if (restoreRect &&
                !this._rectsMatch(this._windowFrameRect(win), restoreRect)) {
                this._tileWindow(win, restoreRect);
            }
        }
        busy.timerId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            460,
            () => {
                if (this._engineBusy.get(win) === busy) {
                    this._engineBusy.delete(win);
                    this._afterEngineTransition(win);
                    if (busy.pendingDirection && busy.pendingAction) {
                        this._startEngineTransition(
                            win,
                            busy.pendingDirection,
                            busy.pendingAnchor,
                            busy.pendingAction,
                        );
                    } else {
                        // Do not put the old Dock rect back: GNOME reads
                        // get_icon_geometry() synchronously when a later user
                        // minimize/unminimize begins. Re-arm every visible
                        // window with the current ARC slot instead.
                        this.syncWindowAnchors();
                    }
                }
                return GLib.SOURCE_REMOVE;
            },
        );
        return true;
    }

    _cancelEngineTimers() {
        for (const [win, busy] of this._engineBusy) {
            if (busy.timerId)
                GLib.source_remove(busy.timerId);
            if (busy.direction === 'hidden')
                this._finishFakeMinimizeWithoutAnimation(win);
            else
                this._restoreWindowActor(win, null, {duration: 0});
            this._restoreIconGeometry(win, busy.previousIconGeometry);
        }
        this._engineBusy.clear();
        this._cancelPendingVisibleRestores();
    }

    _windowFrameRect(win) {
        try {
            const rect = win?.get_frame_rect?.() ?? null;
            if (!rect)
                return null;
            return {
                x: Math.round(Number(rect.x) || 0),
                y: Math.round(Number(rect.y) || 0),
                width: Math.round(Number(rect.width) || 0),
                height: Math.round(Number(rect.height) || 0),
            };
        } catch (e) {
            return null;
        }
    }

    _rectsMatch(a, b, tolerance = 2) {
        if (!a || !b)
            return false;
        return Math.abs(a.x - b.x) <= tolerance &&
            Math.abs(a.y - b.y) <= tolerance &&
            Math.abs(a.width - b.width) <= tolerance &&
            Math.abs(a.height - b.height) <= tolerance;
    }

    _cancelPendingVisibleRestore(win) {
        const state = this._pendingVisibleRestores.get(win);
        if (!state)
            return;
        this._pendingVisibleRestores.delete(win);
        if (state.timerId)
            GLib.source_remove(state.timerId);
        state.timerId = 0;
    }

    _cancelPendingVisibleRestores() {
        for (const win of [...this._pendingVisibleRestores.keys()])
            this._cancelPendingVisibleRestore(win);
    }

    _restoreGeometryReady(win, targetRect) {
        if (this._pendingVisibleRestores.has(win))
            return false;
        let frame = this._windowFrameRect(win);
        let maximized = false;
        try {
            maximized = Number(win.get_maximized?.() ?? 0) !== 0;
        } catch (e) {
            maximized = false;
        }
        if (maximized) {
            // Unmaximizing sends its own configure (saved rect). Let that one
            // be acknowledged before sending the drop rect, otherwise the two
            // round trips interleave and the window can unminimize on the
            // intermediate rect.
            const before = frame;
            try {
                win.unmaximize(Meta.MaximizeFlags?.BOTH ?? 3);
            } catch (e) {
                // Not maximized on this build.
            }
            frame = this._windowFrameRect(win);
            const applied = Boolean(frame) && Boolean(before) &&
                !this._rectsMatch(frame, before);
            if (!applied) {
                this._waitForRestoreGeometry(
                    win, targetRect, 'unmaximize', frame);
                return false;
            }
        }
        if (this._rectsMatch(frame, targetRect))
            return true;
        this._tileWindow(win, targetRect);
        const after = this._windowFrameRect(win);
        // Wait for the configure carrying the requested rect. An intermediate
        // acknowledge (for example the pre-unmaximize or pre-park frame) must
        // not start the visible ease, or the window flashes at the drop point
        // and then jumps when the real configure arrives.
        if (this._rectsMatch(after, targetRect))
            return true;
        this._waitForRestoreGeometry(win, targetRect, 'tile', after);
        return false;
    }

    _waitForRestoreGeometry(win, targetRect, phase, baseline) {
        const state = {
            targetRect,
            phase,
            baseline,
            timerId: 0,
            deadline: GLib.get_monotonic_time() + 220000,
        };
        this._pendingVisibleRestores.set(win, state);
        const finish = () => {
            this._pendingVisibleRestores.delete(win);
            state.timerId = 0;
            if (this._isWindowParked(win) && !this._engineBusy.has(win)) {
                const anchor = this._pendingRestoreAnchors.get(win) ??
                    state.targetRect;
                this._startEngineTransition(win, 'visible', anchor,
                    () => this._restoreWindowActor(win, anchor));
            }
            return GLib.SOURCE_REMOVE;
        };
        const tick = () => {
            if (this._pendingVisibleRestores.get(win) !== state) {
                state.timerId = 0;
                return GLib.SOURCE_REMOVE;
            }
            if (!this._enabled || !this._isWindowParked(win) ||
                this._engineBusy.has(win)) {
                this._pendingVisibleRestores.delete(win);
                state.timerId = 0;
                return GLib.SOURCE_REMOVE;
            }
            const frame = this._windowFrameRect(win);
            const timedOut = GLib.get_monotonic_time() >= state.deadline;
            if (state.phase === 'unmaximize') {
                const acked = Boolean(frame && state.baseline) &&
                    !this._rectsMatch(frame, state.baseline);
                if (!acked && !timedOut)
                    return GLib.SOURCE_CONTINUE;
                state.phase = 'tile';
                this._tileWindow(win, state.targetRect);
                const after = this._windowFrameRect(win);
                if (this._rectsMatch(after, state.targetRect))
                    return finish();
                state.baseline = after;
                return GLib.SOURCE_CONTINUE;
            }
            if (!this._rectsMatch(frame, state.targetRect) && !timedOut)
                return GLib.SOURCE_CONTINUE;
            return finish();
        };
        state.timerId = GLib.timeout_add(GLib.PRIORITY_DEFAULT, 16, tick);
    }

    _minimizeByEngine(win, anchor = null) {
        if (!this._enabled || !win || !isManagedWindow(win))
            return false;
        if (this._pendingVisibleRestores.has(win)) {
            // The Stage changed while the drag-out restore was still waiting
            // for the client to acknowledge its new geometry: abandon it.
            this._cancelPendingVisibleRestore(win);
            this._pendingRestoreAnchors.delete(win);
            this._focusAfterEngineRestore.delete(win);
        }
        const id = String(win.get_id());
        const record = this._workspaceEntryForWindow(win)?.core?.getWindow(id) ?? null;
        if (record?.minimized)
            return false;
        const busy = this._engineBusy.get(win);
        if (busy) {
            if (busy.direction === 'hidden')
                return true;
            busy.pendingDirection = 'hidden';
            busy.pendingAnchor = anchor ?? busy.pendingAnchor ?? null;
            this._minimizedByEngine.add(win);
            busy.pendingAction = () => this._parkWindowActor(win, busy.pendingAnchor);
            return true;
        }
        if (this._minimizedByEngine.has(win) &&
            this._parkedWindowActors.has(win))
            return true;
        if (win.minimized)
            return false;
        this._minimizedByEngine.add(win);
        // Fake minimize: keep the actor mapped and live for Clutter.Clone,
        // only translate it outside the compositor output. Never call Mutter.
        const started = this._startEngineTransition(win, 'hidden', anchor,
            () => this._parkWindowActor(win, anchor));
        if (!started)
            this._minimizedByEngine.delete(win);
        return started;
    }

    _unminimizeByEngine(win, anchor = null) {
        if (!this._enabled || !win || !isManagedWindow(win))
            return false;
        const busy = this._engineBusy.get(win);
        if (busy) {
            if (busy.direction === 'visible')
                return true;
            busy.pendingDirection = 'visible';
            busy.pendingAnchor = anchor ?? busy.pendingAnchor ?? null;
            busy.pendingAction = () => this._restoreWindowActor(win, busy.pendingAnchor);
            return true;
        }
        if (this._pendingVisibleRestores.has(win))
            return false;
        if (!this._minimizedByEngine.has(win) &&
            !this._userMinimizedByEngine.has(win))
            return false;
        const targetRect = this._pendingRestoreAnchors.get(win) ?? null;
        if (targetRect && !this._restoreGeometryReady(win, targetRect))
            return false;
        this._userMinimizedByEngine.delete(win);
        return this._startEngineTransition(win, 'visible', anchor,
            () => this._restoreWindowActor(win, anchor));
    }

    _workspaceEntryForWindow(win) {
        const workspace = win?.get_workspace?.() ?? null;
        if (!workspace)
            return null;
        return this._workspaces.get(workspace) ??
            this._ensureWorkspace(workspace, win);
    }

    _ensureStageFocus(entry) {
        if (!entry || entry.workspace !== this._activeWorkspace())
            return;
        const stageID = entry.core.currentStageID;
        if (!stageID)
            return;
        const isSettledVisible = win => {
            if (!win || win.minimized || this._minimizedByEngine.has(win) ||
                this._userMinimizedByEngine.has(win))
                return false;
            const busy = this._engineBusy.get(win);
            return !busy || busy.direction !== 'hidden';
        };
        const focused = global.display.focus_window;
        if (focused && isSettledVisible(focused) &&
            entry.core.getStageIDForWindow(focused.get_id()) === stageID)
            return;
        const target = this._stageWindows(entry, stageID).find(win => {
            const record = entry.core.getWindow(String(win.get_id()));
            return isSettledVisible(win) && record && !record.minimized;
        }) ?? null;
        if (!target || global.display.focus_window === target)
            return;
        try {
            target.activate(global.get_current_time());
        } catch (e) {
            console.error(`LinuxHub Stage Manager: stage focus failed: ${e}`);
        }
    }

    _quiesceConflictingTiling() {
        // Ubuntu Tiling Assistant and mutter's own edge tiling both fight the
        // Stage Manager edge-drag tiling (different previews, different
        // rects). Turn them off while Stage Manager owns the gesture.
        this._restoreTilingState = null;
        try {
            const em = Main.extensionManager ?? null;
            const uuid = 'tiling-assistant@ubuntu.com';
            const ext = em?.lookup?.(uuid) ?? null;
            if (em && ext && ext.state === 1) {
                em.disableExtension(uuid);
            }
        } catch (e) {
            // Extension manager is optional in some session modes.
        }
        try {
            const settings = new Gio.Settings({schema_id: 'org.gnome.mutter'});
            const edgeTiling = settings.get_boolean('edge-tiling');
            if (edgeTiling) {
                settings.set_boolean('edge-tiling', false);
                this._restoreTilingState = {edgeTiling: true};
            }
        } catch (e) {
            // Schema missing: keep the native default.
        }
    }

    _restoreConflictingTiling() {
        const state = this._restoreTilingState ?? null;
        this._restoreTilingState = null;
        if (state?.edgeTiling) {
            try {
                const settings = new Gio.Settings({schema_id: 'org.gnome.mutter'});
                settings.set_boolean('edge-tiling', true);
            } catch (e) {
                // Schema missing.
            }
        }
    }

    connect(listener) {
        if (typeof listener !== 'function')
            return () => {};
        this._listeners.add(listener);
        return () => this._listeners.delete(listener);
    }

    clearListeners() {
        this._listeners.clear();
    }

    getPreferences() {
        return {...this._preferences()};
    }

    getWindow(windowID) {
        return this._windowsByID.get(String(windowID)) ?? null;
    }

    getActiveSnapshot() {
        const workspace = this._activeWorkspace();
        const workspaceIndex = workspace
            ? global.workspace_manager.get_active_workspace_index?.() ?? -1
            : -1;
        const entry = workspace ? this._workspaces.get(workspace) ?? null : null;
        if (!this._enabled || !entry) {
            return {
                enabled: this._enabled,
                workspaceIndex,
                currentStageID: null,
                stages: [],
                stripStages: [],
                minimizedWindows: [],
                minimizationPlacement: 'strip',
            };
        }

        const currentStageID = entry.core.currentStageID;
        const minimizationPlacement = resolveMinimizationPlacement(
            entry.core.preferences.stageManagerMinimizationBehavior);
        const minimizedWindows = [];
        const stages = entry.core.getStages().map(stage => {
            const allWindows = stage.windowIDs
                .map(windowID => {
                    const record = entry.core.getWindow(windowID);
                    if (!record)
                        return null;
                    return {
                        ...record,
                        live: this._windowsByID.has(String(windowID)),
                    };
                })
                .filter(Boolean);
            // A user-minimized window leaves the stage preview. In the verified
            // `.strip` / `.stripBottom` branches it is exposed to the sidebar
            // shelf; in `.dock` it stays out of the Stage Manager shelf and is
            // left to GNOME's native Dock.
            const windows = allWindows.filter(record => !record.minimized);
            if (minimizationPlacement !== 'dock') {
                for (const record of allWindows) {
                    if (!record.minimized)
                        continue;
                    minimizedWindows.push({
                        ...record,
                        stageID: stage.id,
                        placement: minimizationPlacement,
                    });
                }
            }
            return {
                id: stage.id,
                windowIDs: [...stage.windowIDs],
                keepEmpty: Boolean(stage.keepEmpty),
                empty: stage.windowIDs.length === 0,
                visibleWindowCount: windows.length,
                minimizedWindowCount: allWindows.length - windows.length,
                windows,
                isCurrent: stage.id === currentStageID,
            };
        });

        // Apple's left strip contains the other recent window groups only.
        // The active Stage stays on the desktop and is never duplicated as a
        // thumbnail; empty desktop Stages are not recent groups either.
        const byStageID = new Map(stages.map(stage => [stage.id, stage]));
        const stripStages = entry.core.getStripStages()
            .map(stage => byStageID.get(stage.id))
            .filter(stage => Boolean(stage) && stage.visibleWindowCount > 0)
            .map(stage => ({...stage, isCurrent: false}));

        return {
            enabled: true,
            workspaceIndex,
            currentStageID,
            stages,
            stripStages,
            minimizedWindows,
            minimizationPlacement,
        };
    }

    _notify() {
        if (this._listeners.size === 0)
            return;
        const snapshot = this.getActiveSnapshot();
        for (const listener of [...this._listeners]) {
            try {
                listener(snapshot);
            } catch (e) {
                console.error(`LinuxHub Stage Manager runtime listener failed: ${e}`);
            }
        }
    }

    setPreferences(preferences = {}) {
        for (const entry of this._workspaces.values())
            entry.core.setPreferences(preferences);
        this._notify();
    }

    switchToStage(stageID, focusWindow = null) {
        if (!this._enabled)
            return false;
        this._clearDeferredRestore(this._activeWorkspace());
        const entry = this._activeEntry();
        if (!entry)
            return false;
        const result = entry.core.switchStage(stageID);
        if (!result)
            return false;
        this._switchToStage(
            entry,
            result.previousStageID,
            result.currentStageID,
            focusWindow,
        );
        this._notify();
        return true;
    }

    cycleStage(direction = 1) {
        if (!this._enabled)
            return null;
        this._clearDeferredRestore(this._activeWorkspace());
        const entry = this._activeEntry();
        if (!entry)
            return null;
        const result = entry.core.cycleStage(direction);
        if (!result)
            return null;
        if (result.switched) {
            this._switchToStage(
                entry,
                result.previousStageID,
                result.currentStageID,
                null,
            );
        }
        this._notify();
        return result;
    }

    cycleWindow(direction = 1) {
        if (!this._enabled)
            return null;
        this._clearDeferredRestore(this._activeWorkspace());
        const entry = this._activeEntry();
        if (!entry)
            return null;
        const stage = entry.core.getCurrentStage();
        if (!stage)
            return null;

        // Only visible, live windows are eligible. Engine-minimized windows
        // belong to background stages and must not become cycle targets.
        const candidates = stage.windowIDs.map(String).filter(windowID => {
            const record = entry.core.getWindow(windowID);
            if (!record || record.minimized)
                return false;
            const win = this._windowsByID.get(windowID);
            return win && isManagedWindow(win) && !win.minimized;
        });
        if (candidates.length === 0)
            return null;

        const focused = global.display.focus_window;
        const focusedID = focused &&
            candidates.includes(String(focused.get_id()))
            ? String(focused.get_id())
            : null;
        const result = entry.core.cycleWindow(focusedID, direction);
        if (!result)
            return null;
        const target = this._windowsByID.get(String(result.windowID));
        if (!target || !isManagedWindow(target) || target.minimized)
            return null;

        let focusedTarget = global.display.focus_window === target;
        if (!focusedTarget) {
            try {
                target.activate(global.get_current_time());
                focusedTarget = true;
            } catch (e) {
                console.error(
                    `LinuxHub Stage Manager: cycle-window activate failed: ${e}`);
            }
        }
        this._notify();
        return {...result, focused: focusedTarget};
    }

    showEmptyStage() {
        if (!this._enabled)
            return false;
        this._clearDeferredRestore(this._activeWorkspace());
        const preferences = this._preferences();
        if (!preferences.enableStageManagerClickToEmptyStage)
            return false;
        const entry = this._activeEntry();
        if (!entry)
            return false;
        const result = entry.core.showEmptyStage();
        if (!result)
            return false;
        if (result.switched) {
            this._switchToStage(
                entry,
                result.previousStageID,
                result.currentStageID,
                null,
            );
        } else {
            this._syncWorkspaceVisibility(entry);
        }
        this._notify();
        return true;
    }

    toggleEmptyStage() {
        if (!this._enabled)
            return false;
        this._clearDeferredRestore(this._activeWorkspace());
        const preferences = this._preferences();
        if (!preferences.enableStageManagerClickToEmptyStage)
            return false;
        const entry = this._activeEntry();
        if (!entry)
            return false;
        const result = entry.core.toggleEmptyStage();
        console.error(`LH_STAGE_TOGGLE result=${result ? 1 : 0} switched=${result?.switched} restored=${result?.restored} cur=${result?.currentStageID}`);
        if (!result)
            return false;
        if (result.switched) {
            this._switchToStage(
                entry,
                result.previousStageID,
                result.currentStageID,
                null,
            );
        } else {
            this._syncWorkspaceVisibility(entry);
        }
        this._notify();
        return true;
    }

    restoreMinimizedWindow(windowID, rect = null) {
        if (!this._enabled)
            return false;
        const id = String(windowID);
        const win = this._windowsByID.get(id);
        if (!win || !isManagedWindow(win))
            return false;
        const workspace = win.get_workspace() ?? this._activeWorkspace();
        if (!workspace)
            return false;
        this._clearDeferredRestore(workspace);
        const entry = this._ensureWorkspace(workspace);
        this._reconcileWorkspace(entry);
        const stageID = entry.core.getStageIDForWindow(id);
        if (!stageID)
            return false;

        const restoreRect = this._normalizeRect(rect);
        if (restoreRect && workspace === this._activeWorkspace()) {
            // Drag-out from a minimized card: the window joins the Stage that
            // is already on the desktop instead of replacing it, so the other
            // visible windows are never minimized by the restore.
            const currentStageID = entry.core.currentStageID;
            if (currentStageID && stageID !== currentStageID) {
                entry.core.moveWindowToStage(
                    id, currentStageID, {activate: false});
            }
            const needsTransition = Boolean(win.minimized) ||
                this._minimizedByEngine.has(win) ||
                this._userMinimizedByEngine.has(win);
            this._pendingRestoreAnchors.set(win, restoreRect);
            if (needsTransition) {
                this._focusAfterEngineRestore.add(win);
                this._userMinimizedByEngine.delete(win);
                this._minimizedByEngine.add(win);
            } else {
                this._tileWindow(win, restoreRect);
            }
            entry.core.setWindowState(id, {minimized: false});
            this._syncWorkspaceVisibility(entry);
            if (!needsTransition) {
                this._pendingRestoreAnchors.delete(win);
                try {
                    win.activate(global.get_current_time());
                } catch (e) {
                    // Window was already visible; focus handoff is best effort.
                }
            }
            this._notify();
            return true;
        }
        if (restoreRect) {
            // Restore on a non-active workspace: park the window at the rect
            // so a later activation shows it there.
            this._tileWindow(win, restoreRect);
            this._pendingRestoreAnchors.set(win, restoreRect);
        }

        // Click restore (no rect): the minimized card's own Stage becomes
        // current, keeping the classic Stage switch behaviour.
        entry.core.setWindowState(id, {minimized: false});
        this._userMinimizedByEngine.delete(win);
        this._minimizedByEngine.add(win);
        if (workspace === this._activeWorkspace()) {
            if (restoreRect)
                this._focusAfterEngineRestore.add(win);
            const previousStageID = entry.core.currentStageID;
            if (previousStageID !== stageID)
                entry.core.switchStage(stageID);
            this._switchToStage(entry, previousStageID, stageID, win);
        } else if (restoreRect) {
            this._pendingRestoreAnchors.delete(win);
        }
        this._notify();
        return true;
    }

    restoreStageAt(stageID, windowID = null, rect = null) {
        if (!this._enabled)
            return false;
        this._clearDeferredRestore(this._activeWorkspace());
        const entry = this._activeEntry();
        if (!entry)
            return false;
        const restoreRect = this._normalizeRect(rect);
        let focusWindow = windowID !== null && windowID !== undefined
            ? this._windowsByID.get(String(windowID)) ?? null
            : null;
        if (!focusWindow) {
            const stage = entry.core.getStages()
                .find(candidate => candidate.id === stageID) ?? null;
            const firstID = stage?.windowIDs?.[0];
            focusWindow = firstID !== undefined && firstID !== null
                ? this._windowsByID.get(String(firstID)) ?? null
                : null;
        }
        if (!focusWindow)
            return this.switchToStage(stageID, null);

        if (!restoreRect) {
            // Plain click on a Stage card keeps the classic Stage switch.
            const result = entry.core.switchStage(stageID);
            if (!result)
                return false;
            this._switchToStage(
                entry,
                result.previousStageID,
                result.currentStageID,
                focusWindow,
            );
            this._notify();
            return true;
        }

        // Drag-out onto the desktop adds this window to the Stage that is
        // already visible. Switching Stages here would minimize the other
        // open window; dragging a window out must create an additional big
        // window, never replace the one that is on screen.
        const id = String(focusWindow.get_id());
        const currentStageID = entry.core.currentStageID;
        if (currentStageID && stageID !== currentStageID) {
            const moved = entry.core.moveWindowToStage(
                id, currentStageID, {activate: false});
            if (!moved)
                return false;
        }
        const record = entry.core.getWindow(id);
        if (record?.minimized)
            entry.core.setWindowState(id, {minimized: false});
        const needsTransition = Boolean(focusWindow.minimized) ||
            this._minimizedByEngine.has(focusWindow) ||
            this._userMinimizedByEngine.has(focusWindow);
        this._pendingRestoreAnchors.set(focusWindow, restoreRect);
        if (needsTransition) {
            this._focusAfterEngineRestore.add(focusWindow);
            this._userMinimizedByEngine.delete(focusWindow);
            this._minimizedByEngine.add(focusWindow);
        } else {
            this._tileWindow(focusWindow, restoreRect);
        }
        this._syncWorkspaceVisibility(entry);
        if (!needsTransition && !focusWindow.minimized) {
            try {
                focusWindow.activate(global.get_current_time());
            } catch (e) {
                // Window was already visible; focus handoff is best effort.
            }
        }
        this._notify();
        return true;
    }

    reorderStage(stageID, targetIndex) {
        if (!this._enabled)
            return null;
        this._clearDeferredRestore(this._activeWorkspace());
        const entry = this._activeEntry();
        if (!entry)
            return null;
        const result = entry.core.reorderStage(stageID, targetIndex);
        if (!result)
            return null;
        this._notify();
        return result;
    }

    mergeStages(sourceStageID, targetStageID) {
        if (!this._enabled)
            return null;
        this._clearDeferredRestore(this._activeWorkspace());
        const entry = this._activeEntry();
        if (!entry)
            return null;
        const result = entry.core.mergeStages(sourceStageID, targetStageID);
        if (!result)
            return null;
        this._syncWorkspaceVisibility(entry);
        this._notify();
        return result;
    }

    moveWindowToStage(windowID, targetStageID, options = {}) {
        if (!this._enabled)
            return null;
        this._clearDeferredRestore(this._activeWorkspace());
        const entry = this._activeEntry();
        if (!entry)
            return null;
        const result = entry.core.moveWindowToStage(
            windowID, targetStageID, options);
        if (!result)
            return null;
        this._syncWorkspaceVisibility(entry);
        this._notify();
        return result;
    }

    moveWindowToNewStage(windowID, options = {}) {
        if (!this._enabled)
            return null;
        this._clearDeferredRestore(this._activeWorkspace());
        const entry = this._activeEntry();
        if (!entry)
            return null;
        const result = entry.core.moveWindowToNewStage(windowID, options);
        if (!result)
            return null;
        this._syncWorkspaceVisibility(entry);
        this._notify();
        return result;
    }

    finishWindowDrag(win, pointerX = null, pointerY = null) {
        if (!this._enabled || !win || win.minimized)
            return false;
        // Mutter has already finished the window move. Only a window that
        // actually ended at a side of its current work area joins the row.
        // Do not interpret a click/drag on a card or an unfocused app as this.
        const area = this._workAreaForWindow(win);
        const frame = win.get_frame_rect?.() ?? null;
        if (!area || !frame)
            return false;
        const touchesArea = frame.x + frame.width > area.x &&
            frame.x < area.x + area.width &&
            frame.y + frame.height > area.y &&
            frame.y < area.y + area.height;
        const left = Math.abs(frame.x - area.x);
        const right = Math.abs(frame.x + frame.width - (area.x + area.width));
        const side = touchesArea &&
            Math.min(left, right) <= DRAG_ENTER_STRIP.edgeHotZone
            ? (left < right ? 'left' : 'right')
            : null;
        let accepted = false;
        if (side) {
            accepted = this._handleTilingRequest(win, side);
        } else if (pointerX !== null && pointerY !== null) {
            this._handleWindowDragEnd(win, Number(pointerX) || 0,
                Number(pointerY) || 0);
        }
        const record = this._workspaces.get(win.get_workspace?.() ??
            this._activeWorkspace())?.core?.getWindow(win.get_id());
        console.error(`LH_STAGE_WINDOW_DRAG win=${win.get_id?.()} side=${side || 'none'} accepted=${accepted} native_min=${Boolean(win.minimized)} core_min=${Boolean(record?.minimized)} frame=${frame.x},${frame.y},${frame.width},${frame.height}`);
        return accepted || !side;
    }

    _handleTilingRequest(win, direction) {
        const workspace = win.get_workspace?.() ?? this._activeWorkspace();
        if (!workspace || workspace !== this._activeWorkspace())
            return false;
        const entry = this._workspaces.get(workspace) ??
            this._ensureWorkspace(workspace);
        if (!entry)
            return false;
        const id = String(win.get_id());
        const stageID = entry.core.getStageIDForWindow(id);
        if (!stageID || stageID !== entry.core.currentStageID)
            return false;
        const tiling = this._stageTiling(entry, stageID);
        const order = tiling.order.filter(candidate => candidate !== id);
        if (direction === 'left')
            order.unshift(id);
        else
            order.push(id);
        tiling.order = order.slice(0, 3);
        tiling.side = direction;
        this._pairTilingPartner(entry, stageID, id, direction, tiling);
        this._scheduleApplyTiling(entry, stageID, id);
        this._notify();
        return true;
    }

    _handleWindowDragEnd(win, pointerX, pointerY) {
        const workspace = win.get_workspace?.() ?? this._activeWorkspace();
        if (!workspace || workspace !== this._activeWorkspace())
            return;
        const entry = this._workspaces.get(workspace) ??
            this._ensureWorkspace(workspace);
        if (!entry)
            return;
        const id = String(win.get_id());
        const stageID = entry.core.getStageIDForWindow(id);
        if (!stageID)
            return;

        const area = this._workAreaForWindow(win);
        const direction = area
            ? this._edgeTileDirection(pointerX, pointerY, area)
            : null;

        // A real window dragged to the left/right edge is a tiling request.
        // Grab-end computes this from the final frame before calling here;
        // keep the pointer fallback for explicit finishWindowDrag() callers.
        if (direction && stageID === entry.core.currentStageID) {
            console.error(`LH_STAGE_TILE_EDGE x=${Math.round(pointerX)} y=${Math.round(pointerY)} area=${Math.round(area.x)},${Math.round(area.y)},${Math.round(area.width)},${Math.round(area.height)} dir=${direction}`);
            this._handleTilingRequest(win, direction);
            return;
        }

        // Only an explicit drop on a real Stage card merges the window. Blank
        // strip space is intentionally not a "minimize this window" target.
        const dropTarget = this._windowDropTargetAt(pointerX, pointerY);
        if (dropTarget?.kind === 'stage' && dropTarget.stageID) {
            if (String(dropTarget.stageID) === String(stageID))
                return;
            const moved = entry.core.moveWindowToStage(
                id, dropTarget.stageID, {activate: false});
            if (!moved)
                return;
            this._clearStageTilingWindow(entry, stageID, id);
            this._syncWorkspaceVisibility(entry);
            this._notify();
            console.error(`LH_STAGE_WINDOW_MERGE id=${id} from=${stageID} to=${dropTarget.stageID}`);
            return;
        }

        if (stageID !== entry.core.currentStageID) {
            console.error(`LH_STAGE_WINDOW_DETACH id=${id} stage=${stageID} current=${entry.core.currentStageID}`);
            return;
        }
        const tiling = entry?.tiling?.byStage?.get(stageID) ?? null;
        if (tiling?.order?.includes(id))
            this._clearStageTilingWindow(entry, stageID, id);
    }

    _clearStageTilingWindow(entry, stageID, windowID) {
        const tiling = entry?.tiling?.byStage?.get(stageID) ??
            null;
        if (!tiling || !Array.isArray(tiling.order) ||
            !tiling.order.includes(windowID)) {
            return;
        }
        tiling.order = tiling.order.filter(candidate => candidate !== windowID);
        if (tiling.order.length === 0) {
            tiling.side = null;
        } else {
            this._scheduleApplyTiling(entry, stageID, tiling.order[0]);
        }
        this._notify();
    }

    // Edge-drag tiling must produce two (or three) windows side by side, not a
    // lone half-width window with an empty other half. When the current Stage
    // only holds the dragged window, pull the most recent other Stage's front
    // window into this Stage so the dragged window and that app tile together.
    _pairTilingPartner(entry, stageID, draggedID, direction, tiling) {
        if (tiling.order.length >= 2)
            return;
        let partnerID = null;
        // Prefer another live window already in the current Stage; this is the
        // common two-window case and must not pull an unrelated app out of the
        // strip when a second current-Stage window is available.
        for (const windowID of entry.core.getWindowIDsForStage(stageID) ?? []) {
            const id = String(windowID);
            if (id === String(draggedID))
                continue;
            const win = this._windowsByID.get(id);
            const record = entry.core.getWindow(id);
            if (win && isManagedWindow(win) && !win.minimized &&
                !record?.minimized) {
                partnerID = id;
                break;
            }
        }
        if (!partnerID) {
            for (const stage of entry.core.getStripStages()) {
                for (const windowID of stage.windowIDs) {
                    const id = String(windowID);
                    if (id === String(draggedID))
                        continue;
                    const win = this._windowsByID.get(id);
                    if (win && isManagedWindow(win)) {
                        partnerID = id;
                        break;
                    }
                }
                if (partnerID)
                    break;
            }
        }
        if (!partnerID)
            return;
        const partner = this._windowsByID.get(partnerID);
        if (!partner)
            return;
        if (!entry.core.moveWindowToStage(partnerID, stageID, {activate: false}))
            return;
        entry.core.setWindowState(partnerID, {minimized: false});
        this._minimizedByEngine.delete(partner);
        this._userMinimizedByEngine.delete(partner);
        this._restoreWindowActor(partner, null, {duration: 0});
        if (partner.minimized) {
            try {
                partner.unminimize();
            } catch (e) {
                // Window may already be showing.
            }
        }
        if (direction === 'left')
            tiling.order.push(partnerID);
        else
            tiling.order.unshift(partnerID);
        // Repair only the partner, not a Stage/workspace sweep: the dragged window's
        // native move must finish before tiling, and user-minimized peers stay put.
        try {
            if (partner.minimized)
                partner.unminimize();
        } catch (e) {
            console.error(`LinuxHub Stage Manager: tile partner restore failed: ${e}`);
        }
        console.error(`LH_STAGE_TILE_PAIR partner=${partnerID} side=${direction} order=${tiling.order.join(',')}`);
    }

    _edgeTileDirection(pointerX, pointerY, area) {
        if (pointerY < area.y || pointerY >= area.y + area.height)
            return null;
        const nearLeft = pointerX <= area.x + 300;
        const nearRight = pointerX >= area.x + area.width - 300;
        if (nearLeft && nearRight) {
            return (pointerX - area.x) <=
                (area.x + area.width - pointerX) ? 'left' : 'right';
        }
        if (nearLeft)
            return 'left';
        if (nearRight)
            return 'right';
        return null;
    }

    _stageTiling(entry, stageID) {
        if (!entry.tiling)
            entry.tiling = {byStage: new Map()};
        let state = entry.tiling.byStage.get(stageID);
        if (!state) {
            state = {order: [], side: null};
            entry.tiling.byStage.set(stageID, state);
        }
        return state;
    }

    _workAreaForWindow(win) {
        let monitor = 0;
        try {
            monitor = Number(win?.get_monitor?.() ?? 0) || 0;
        } catch (e) {
            monitor = 0;
        }
        try {
            if (Main.layoutManager?.getWorkAreaForMonitor) {
                const area = Main.layoutManager.getWorkAreaForMonitor(monitor);
                if (area && area.width > 0 && area.height > 0) {
                    return {
                        x: Number(area.x) || 0,
                        y: Number(area.y) || 0,
                        width: Number(area.width) || 0,
                        height: Number(area.height) || 0,
                    };
                }
            }
        } catch (e) {
            // Fall through to the raw monitor geometry.
        }
        try {
            const area = global.display.get_monitor_geometry(monitor);
            if (area && area.width > 0 && area.height > 0) {
                return {
                    x: Number(area.x) || 0,
                    y: Number(area.y) || 0,
                    width: Number(area.width) || 0,
                    height: Number(area.height) || 0,
                };
            }
        } catch (e) {
            // No monitor geometry available.
        }
        return null;
    }

    _scheduleApplyTiling(entry, stageID, sourceWindowID = null) {
        const workspace = entry?.workspace ?? null;
        if (!workspace)
            return;
        GLib.idle_add(GLib.PRIORITY_DEFAULT, () => {
            if (!this._enabled)
                return GLib.SOURCE_REMOVE;
            const current = this._workspaces.get(workspace);
            if (current)
                this._applyTiling(current, stageID, sourceWindowID);
            return GLib.SOURCE_REMOVE;
        });
    }

    _applyTiling(entry, stageID, sourceWindowID = null) {
        const tiling = entry?.tiling?.byStage?.get(stageID) ?? null;
        if (!tiling || tiling.order.length === 0)
            return;
        const targets = tiling.order
            .map(id => this._windowsByID.get(String(id)))
            .filter(win => win && isManagedWindow(win) && !win.minimized);
        if (targets.length === 0)
            return;
        let source = sourceWindowID
            ? this._windowsByID.get(String(sourceWindowID))
            : null;
        if (!source || source.minimized)
            source = targets[0];
        const area = this._workAreaForWindow(source);
        if (!area)
            return;
        const rects = tiledRectsForCount(
            area, targets.length, tiling.side ?? 'left');
        console.error(`LH_STAGE_TILE_APPLY count=${targets.length} side=${tiling.side} first=${rects[0] ? `${rects[0].x},${rects[0].y},${rects[0].width},${rects[0].height}` : 'none'}`);
        targets.forEach((win, index) => {
            const rect = rects[index];
            if (rect)
                this._tileWindow(win, rect);
        });
    }

    _tileWindow(win, rect) {
        try {
            try {
                if (typeof win.is_fullscreen === 'function' &&
                    win.is_fullscreen()) {
                    win.unmake_fullscreen?.();
                }
            } catch (e) {
                // Not fullscreen.
            }
            try {
                const maximized = Number(win.get_maximized?.() ?? 0);
                if (maximized && typeof win.unmaximize === 'function') {
                    const flags = Meta.MaximizeFlags?.BOTH ?? 3;
                    win.unmaximize(flags);
                }
            } catch (e) {
                // Not maximized.
            }
            if (typeof win.move_resize_frame === 'function') {
                win.move_resize_frame(
                    true, rect.x, rect.y, rect.width, rect.height);
            } else if (typeof win.move_resize === 'function') {
                win.move_resize(
                    true, rect.x, rect.y, rect.width, rect.height);
            } else if (typeof win.move_frame === 'function') {
                win.move_frame(true, rect.x, rect.y);
            }
        } catch (e) {
            console.error(`LinuxHub Stage Manager: tile window failed: ${e}`);
        }
    }

    _connect(list, target, signal, callback) {
        list.push(target.connect(signal, callback));
    }

    _cancelSwitchTimer() {
        if (!this._switchTimerId)
            return;
        GLib.source_remove(this._switchTimerId);
        this._switchTimerId = 0;
    }

    _deferEndSwitch() {
        this._cancelSwitchTimer();
        this._switching = true;
        this._switchTimerId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            180,
            () => {
                this._switchTimerId = 0;
                this._switching = false;
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _activeWorkspace() {
        return global.workspace_manager.get_active_workspace();
    }

    _workspaceIndex(workspace) {
        if (!workspace)
            return -1;
        if (typeof workspace.index === 'function') {
            const index = Number(workspace.index());
            if (Number.isInteger(index) && index >= 0)
                return index;
        }
        const manager = global.workspace_manager;
        const count = manager?.get_n_workspaces?.() ?? 0;
        for (let i = 0; i < count; i++) {
            if (manager.get_workspace_by_index(i) === workspace)
                return i;
        }
        return -1;
    }

    _workspaceWindows(workspace, extraWindow = null, excludedWindowID = null) {
        const excluded = excludedWindowID === null || excludedWindowID === undefined
            ? null
            : String(excludedWindowID);
        const windows = workspace.list_windows()
            .filter(win => isManagedWindow(win))
            .filter(win => excluded === null ||
                String(win.get_id()) !== excluded)
            .sort((a, b) =>
                (b.get_user_time?.() ?? 0) - (a.get_user_time?.() ?? 0));
        // window-manager::map can arrive just before Mutter exposes the new
        // Meta.Window through workspace.list_windows(). Keep the signaling
        // window in the restore batch so startup cannot drop it.
        if (extraWindow && isManagedWindow(extraWindow) &&
            !windows.includes(extraWindow)) {
            windows.unshift(extraWindow);
        }
        return windows;
    }

    _activeEntry() {
        const workspace = this._activeWorkspace();
        if (!workspace)
            return null;
        return this._workspaces.get(workspace) ?? this._ensureWorkspace(workspace);
    }

    _ensureWorkspace(workspace, extraWindow = null) {
        const existing = this._workspaces.get(workspace);
        if (existing)
            return existing;

        const workspaceIndex = this._workspaceIndex(workspace);
        const restored = workspaceIndex >= 0
            ? this._pendingRestore.get(workspaceIndex) ?? null
            : null;
        const windows = this._workspaceWindows(workspace, extraWindow);
        // A fresh daemon-shell starts before Wayland clients reconnect. Keep
        // the saved template in _pendingRestore until a real manageable window
        // exists; otherwise restoring an empty live set would prune every
        // non-empty Stage before the applications have a chance to return.
        if (restored && windows.length === 0)
            return null;
        if (restored && workspaceIndex >= 0)
            this._pendingRestore.delete(workspaceIndex);

        let core = null;
        let restoreWindowMap = null;
        if (restored) {
            const records = windows.map(win => windowRecord(win));
            restoreWindowMap = buildRestoreWindowIDMap(restored, records);
            core = restoreStageManagerCore(
                restored,
                records,
                {
                    spaceId: `workspace-${workspaceIndex}`,
                    preferences: this._preferences(),
                },
            );
            if (workspaceIndex >= 0 &&
                remainingRestoredWindowCount(restored, records) > 0) {
                this._deferredRestore.set(workspaceIndex, restored);
            }
        } else {
            core = new StageManagerCore({
                spaceId: `workspace-${this._nextSpaceNumber++}`,
                preferences: this._preferences(),
            });
            const focused = global.display.focus_window;
            const focusedID = focused && windows.includes(focused)
                ? focused.get_id()
                : null;
            core.seed(windows.map(win => windowRecord(win)), {
                focusedWindowID: focusedID,
            });
        }

        const entry = {workspace, core, restoreWindowMap, tiling: {byStage: new Map()}};
        this._workspaces.set(workspace, entry);
        for (const win of windows) {
            this._windowsByID.set(String(win.get_id()), win);
            this._watchWindowWorkspace(win);
        }
        return entry;
    }

    _rebuildDeferredWorkspace(entry, workspaceIndex, template, extraWindow = null,
        excludedWindowID = null) {
        if (!entry || !template || workspaceIndex < 0)
            return null;
        const windows = this._workspaceWindows(
            entry.workspace, extraWindow, excludedWindowID);
        const records = windows.map(win => windowRecord(win));
        entry.restoreWindowMap = buildRestoreWindowIDMap(template, records);
        entry.core = restoreStageManagerCore(
            template,
            records,
            {
                spaceId: `workspace-${workspaceIndex}`,
                preferences: this._preferences(),
            },
        );
        for (const win of windows) {
            this._windowsByID.set(String(win.get_id()), win);
            this._watchWindowWorkspace(win);
        }
        if (remainingRestoredWindowCount(template, records) === 0) {
            this._deferredRestore.delete(workspaceIndex);
            entry.restoreWindowMap = null;
            if (this._pendingWorkspaceMoves.size > 0)
                this._schedulePendingWorkspaceFlush();
        }
        return entry;
    }

    _clearDeferredRestore(workspace = null) {
        let changed = false;
        if (!workspace) {
            changed = this._deferredRestore.size > 0;
            this._deferredRestore.clear();
            for (const entry of this._workspaces.values())
                entry.restoreWindowMap = null;
        } else {
            const workspaceIndex = this._workspaceIndex(workspace);
            if (workspaceIndex >= 0 &&
                this._deferredRestore.delete(workspaceIndex)) {
                changed = true;
                const entry = this._workspaces.get(workspace);
                if (entry)
                    entry.restoreWindowMap = null;
            }
        }
        if (changed && this._pendingWorkspaceMoves.size > 0)
            this._schedulePendingWorkspaceFlush();
    }

    _reconcileWorkspace(entry) {
        if (!entry || !this._enabled)
            return;
        const liveWindows = entry.workspace.list_windows()
            .filter(win => isManagedWindow(win));
        const liveIDs = new Set(liveWindows.map(win => String(win.get_id())));

        for (const stage of entry.core.getStages()) {
            for (const windowID of stage.windowIDs) {
                if (liveIDs.has(windowID))
                    continue;
                const win = this._windowsByID.get(windowID);
                if (win)
                    this._unminimizeByEngine(win);
                entry.core.removeWindow(windowID);
            }
        }

        for (const win of liveWindows) {
            const id = String(win.get_id());
            this._windowsByID.set(id, win);
            this._watchWindowWorkspace(win);
            if (!entry.core.getStageIDForWindow(id))
                entry.core.addWindow(this._windowRecordForWorkspace(win), {activate: false});
            else
                this._syncWindowFlagsFor(entry, win);
        }
    }

    _syncWindowFlagsFor(entry, win) {
        if (!entry || !win)
            return;
        const id = String(win.get_id());
        if (!entry.core.getStageIDForWindow(id))
            return;
        entry.core.setWindowState(id, {
            appId: windowAppId(win),
            title: windowTitle(win),
            minimized: this._userMinimizedByEngine.has(win)
                ? true
                : (this._minimizedByEngine.has(win) ||
                    this._engineBusy.get(win)?.direction === 'hidden'
                    ? false
                    : Boolean(win.minimized)),
            maximized: isWindowMaximized(win),
            fullscreen: isWindowFullscreen(win),
        });
    }

    _syncAllWindowFlags() {
        for (const entry of this._workspaces.values()) {
            for (const stage of entry.core.getStages()) {
                for (const windowID of stage.windowIDs) {
                    const win = this._windowsByID.get(String(windowID));
                    if (win)
                        this._syncWindowFlagsFor(entry, win);
                }
            }
        }
    }

    _watchWindowWorkspace(win) {
        if (!win)
            return;
        if (!this._windowWorkspaceSignals.has(win)) {
            try {
                const id = win.connect('workspace-changed', () => {
                    if (!this._enabled)
                        return;
                    this._onWindowWorkspaceChanged(win);
                });
                this._windowWorkspaceSignals.set(win, id);
            } catch (e) {
                console.error(
                    `LinuxHub Stage Manager: workspace signal failed: ${e}`);
            }
        }
        if (!this._windowMinimizeSignals.has(win)) {
            try {
                // Meta.Window::minimized is emitted synchronously by Mutter
                // inside meta_window_minimize()/unminimize(), before ShellWM
                // reads get_icon_geometry() to start its native ease.
                const id = win.connect('notify::minimized', () => {
                    if (this._enabled)
                        this._onWindowMinimizedChanged(win);
                });
                this._windowMinimizeSignals.set(win, id);
            } catch (e) {
                console.error(
                    `LinuxHub Stage Manager: minimized signal failed: ${e}`);
            }
        }
    }

    _unwatchWindowWorkspace(win) {
        const workspaceId = this._windowWorkspaceSignals.get(win);
        if (workspaceId) {
            disconnectSignal(win, workspaceId);
            this._windowWorkspaceSignals.delete(win);
        }
        const minimizedId = this._windowMinimizeSignals.get(win);
        if (minimizedId) {
            disconnectSignal(win, minimizedId);
            this._windowMinimizeSignals.delete(win);
        }
    }

    _windowRecordForWorkspace(win) {
        const record = windowRecord(win);
        // Engine minimization hides background Stages temporarily. It is not a
        // user minimize decision and must not leak into minimized cards.
        if (this._userMinimizedByEngine.has(win))
            record.minimized = true;
        else if (this._minimizedByEngine.has(win) ||
            this._engineBusy.get(win)?.direction === 'hidden')
            record.minimized = false;
        return record;
    }

    _cancelPendingWorkspaceFlush() {
        if (!this._pendingWorkspaceFlushId)
            return;
        GLib.source_remove(this._pendingWorkspaceFlushId);
        this._pendingWorkspaceFlushId = 0;
    }

    _schedulePendingWorkspaceFlush() {
        if (this._pendingWorkspaceFlushId ||
            this._pendingWorkspaceMoves.size === 0)
            return;
        this._pendingWorkspaceFlushId = GLib.idle_add(
            GLib.PRIORITY_DEFAULT_IDLE,
            () => {
                this._pendingWorkspaceFlushId = 0;
                if (!this._enabled)
                    return GLib.SOURCE_REMOVE;
                let changed = false;
                const pending = [...this._pendingWorkspaceMoves];
                this._pendingWorkspaceMoves.clear();
                for (const win of pending) {
                    if (this._migrateWindowWorkspace(win))
                        changed = true;
                }
                if (this._pendingWorkspaceMoves.size > 0)
                    this._schedulePendingWorkspaceFlush();
                if (changed)
                    this._notify();
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _deferredSavedID(entry, template, windowID) {
        if (!entry || !template)
            return null;
        const id = String(windowID);
        const remap = entry.restoreWindowMap;
        if (remap) {
            for (const [oldID, newID] of remap) {
                if (String(newID) === id)
                    return String(oldID);
            }
        }
        if (Array.isArray(template.windows) &&
            template.windows.some(raw =>
                raw && raw.id !== null && raw.id !== undefined &&
                String(raw.id) === id)) {
            return id;
        }
        return null;
    }

    _detachDeferredWindow(entry, workspaceIndex, windowID) {
        if (!entry || workspaceIndex < 0)
            return true;
        const template = this._deferredRestore.get(workspaceIndex);
        if (!template)
            return true;
        const savedID = this._deferredSavedID(entry, template, windowID);
        if (!savedID)
            return true;

        const detached = detachSavedWindow(template, savedID);
        if (!detached.removed)
            return false;
        this._deferredRestore.set(workspaceIndex, detached.state);
        this._rebuildDeferredWorkspace(entry, workspaceIndex, detached.state);
        return true;
    }

    _removeDeferredDestroyedWindow(entry, workspaceIndex, windowID) {
        if (!entry || workspaceIndex < 0)
            return false;
        const template = this._deferredRestore.get(workspaceIndex);
        if (!template)
            return false;
        const id = String(windowID);
        const savedID = this._deferredSavedID(entry, template, id);
        let nextTemplate = template;
        if (savedID) {
            const detached = detachSavedWindow(template, savedID);
            if (detached.removed) {
                nextTemplate = detached.state;
                this._deferredRestore.set(workspaceIndex, nextTemplate);
            }
        }
        // A window that opened and closed during the deferred restore is not
        // part of the saved template. Rebuilding with an explicit exclusion
        // keeps the template intact while removing only the live window.
        this._rebuildDeferredWorkspace(
            entry, workspaceIndex, nextTemplate, null, id);
        return true;
    }

    _migrateWindowWorkspace(win) {
        if (!this._enabled || !win)
            return false;
        const id = String(win.get_id());
        const targetWorkspace = isManagedWindow(win)
            ? (win.get_workspace() ?? null)
            : null;
        const previousEntries = [...this._workspaces.entries()]
            .filter(([, entry]) => entry.core.getStageIDForWindow(id));

        if (targetWorkspace && previousEntries.length === 1 &&
            previousEntries[0][0] === targetWorkspace) {
            this._windowsByID.set(id, win);
            this._watchWindowWorkspace(win);
            return false;
        }

        let targetEntry = null;
        if (targetWorkspace) {
            targetEntry = this._workspaces.get(targetWorkspace) ??
                this._ensureWorkspace(targetWorkspace, win);
            if (!targetEntry) {
                this._pendingWorkspaceMoves.add(win);
                this._schedulePendingWorkspaceFlush();
                return false;
            }
        }

        // A deferred workspace holds an old template plus a partial live core.
        // Remove the exact saved record first so a moved window cannot keep the
        // old workspace restoration waiting forever for a replacement.
        for (const [workspace, entry] of previousEntries) {
            const workspaceIndex = this._workspaceIndex(workspace);
            if (workspaceIndex >= 0 &&
                this._deferredRestore.has(workspaceIndex) &&
                !this._detachDeferredWindow(entry, workspaceIndex, id)) {
                this._pendingWorkspaceMoves.add(win);
                this._schedulePendingWorkspaceFlush();
                return false;
            }
        }

        const activeRemovals = [];
        for (const [workspace, entry] of previousEntries) {
            const previousCurrent = entry.core.currentStageID;
            const result = entry.core.removeWindow(id);
            const workspaceIndex = this._workspaceIndex(workspace);
            const deferred = workspaceIndex >= 0 &&
                this._deferredRestore.has(workspaceIndex);
            if (!deferred && entry.core.stageCount === 0 &&
                workspace !== targetWorkspace) {
                this._workspaces.delete(workspace);
                continue;
            }
            if (!deferred && workspace === this._activeWorkspace()) {
                activeRemovals.push({
                    entry,
                    previousCurrent,
                    currentStageID: result?.currentStageID ?? null,
                });
            }
        }

        if (targetWorkspace && targetEntry) {
            const targetIndex = this._workspaceIndex(targetWorkspace);
            const targetDeferred = targetIndex >= 0
                ? this._deferredRestore.get(targetIndex) ?? null
                : null;
            if (targetDeferred) {
                this._rebuildDeferredWorkspace(
                    targetEntry, targetIndex, targetDeferred, win);
            } else if (!targetEntry.core.getStageIDForWindow(id)) {
                targetEntry.core.addWindow(
                    this._windowRecordForWorkspace(win),
                    {activate: false},
                );
            } else {
                this._syncWindowFlagsFor(targetEntry, win);
            }
            this._windowsByID.set(id, win);
            this._watchWindowWorkspace(win);
            if (targetWorkspace === this._activeWorkspace() &&
                !(targetIndex >= 0 &&
                    this._deferredRestore.has(targetIndex))) {
                this._syncWorkspaceVisibility(targetEntry);
            }
        } else {
            this._windowsByID.delete(id);
            this._unminimizeByEngine(win);
            // Keep watching so un-sticking the window can re-adopt it.
            this._watchWindowWorkspace(win);
        }

        for (const removal of activeRemovals) {
            if (!this._workspaces.has(removal.entry.workspace))
                continue;
            if (!removal.currentStageID) {
                this._syncWorkspaceVisibility(removal.entry);
            } else if (removal.currentStageID !== removal.previousCurrent) {
                this._switchToStage(
                    removal.entry,
                    removal.previousCurrent,
                    removal.currentStageID,
                    null,
                );
            } else {
                this._syncWorkspaceVisibility(removal.entry);
            }
        }
        return true;
    }

    _onWindowWorkspaceChanged(win) {
        if (this._migrateWindowWorkspace(win))
            this._notify();
    }

    _queueAdopt(win) {
        if (!win || !this._enabled)
            return;
        GLib.idle_add(GLib.PRIORITY_DEFAULT_IDLE, () => {
            if (this._enabled)
                this._adoptWindow(win);
            return GLib.SOURCE_REMOVE;
        });
    }

    _adoptWindow(win) {
        if (!isManagedWindow(win))
            return;
        this._watchWindowWorkspace(win);
        const workspace = win.get_workspace() ?? this._activeWorkspace();
        if (!workspace)
            return;
        const workspaceIndex = this._workspaceIndex(workspace);
        const entry = this._ensureWorkspace(workspace, win);
        if (!entry)
            return;
        const id = String(win.get_id());
        this._windowsByID.set(id, win);
        if (!win.minimized && !this._isWindowParked(win))
            this._captureWindowSnapshot(win, false);

        const deferred = workspaceIndex >= 0
            ? this._deferredRestore.get(workspaceIndex) ?? null
            : null;
        if (deferred) {
            this._rebuildDeferredWorkspace(entry, workspaceIndex, deferred, win);
            // A saved template may still be waiting for old clients to
            // reconnect, but that must never freeze live Stage visibility.
            // Newly opened/focused windows are real user state now: promote
            // their Stage and immediately hide the previous Stage windows.
            if (workspace === this._activeWorkspace()) {
                const focused = global.display.focus_window === win;
                if (focused && !win.minimized &&
                    !this._minimizedByEngine.has(win) &&
                    this._engineBusy.get(win)?.direction !== 'hidden') {
                    const activated = entry.core.activateWindow(id);
                    if (activated?.switched) {
                        this._switchToStage(
                            entry, activated.previousStageID,
                            activated.currentStageID, win);
                    } else {
                        this._syncWorkspaceVisibility(entry);
                    }
                } else {
                    this._syncWorkspaceVisibility(entry);
                }
            }
            this._notify();
            return;
        }

        if (entry.core.getStageIDForWindow(id)) {
            // A focus or workspace reconciliation can observe a freshly
            // mapped window before its queued adopt callback runs. That
            // path adds unknown windows with activate=false to avoid
            // switching stages while merely reconstructing an entry. If the
            // window is the focused, visible window, finish adopting it now
            // so a new app cannot remain visible in a background Stage (which
            // showed both its main window and its strip card at once).
            if (workspace === this._activeWorkspace() &&
                global.display.focus_window === win && !this._switching &&
                !win.minimized && !this._minimizedByEngine.has(win)) {
                const activated = entry.core.activateWindow(id);
                if (activated?.switched) {
                    this._switchToStage(
                        entry, activated.previousStageID,
                        activated.currentStageID, win);
                } else {
                    this._syncWorkspaceVisibility(entry);
                }
                this._notify();
            }
            return;
        }
        const result = entry.core.addWindow(this._windowRecordForWorkspace(win), {activate: true});
        if (!result)
            return;
        if (workspace === this._activeWorkspace()) {
            if (result.switched) {
                this._switchToStage(
                    entry, result.previousStageID, result.currentStageID, win);
            } else {
                this._syncWorkspaceVisibility(entry);
            }
        }
        this._notify();
    }

    _activateStageForFocusedWindow(entry) {
        const focused = global.display.focus_window;
        if (!entry || !focused || !isManagedWindow(focused) || focused.minimized)
            return false;
        if (this._minimizedByEngine.has(focused) ||
            this._userMinimizedByEngine.has(focused) ||
            this._engineBusy.get(focused)?.direction === 'hidden')
            return false;
        if ((focused.get_workspace?.() ?? null) !== entry.workspace)
            return false;
        const result = entry.core.activateWindow(focused.get_id());
        if (!result)
            return false;
        if (result.switched) {
            this._switchToStage(
                entry, result.previousStageID, result.currentStageID, focused);
            return true;
        }
        return false;
    }

    _onFocusChanged() {
        if (!this._enabled || this._switching)
            return;
        const win = global.display.focus_window;
        if (!isManagedWindow(win) || win.minimized)
            return;
        if (this._minimizedByEngine.has(win) ||
            this._userMinimizedByEngine.has(win) ||
            this._engineBusy.get(win)?.direction === 'hidden')
            return;
        const workspace = win.get_workspace?.() ?? this._activeWorkspace();
        if (!workspace || workspace !== this._activeWorkspace())
            return;
        const entry = this._ensureWorkspace(workspace, win);
        if (!entry)
            return;
        this._reconcileWorkspace(entry);
        // Focus is the single trigger that promotes the focused window's
        // Stage. Without this, a window first observed by
        // _reconcileWorkspace(activate=false) stayed visible in a background
        // Stage and appeared both on the desktop and in the left strip until
        // the user clicked its card.
        if (!this._activateStageForFocusedWindow(entry))
            this._syncWorkspaceVisibility(entry);
        this._captureWindowSnapshot(win, false);
        this._notify();
    }

    _onActiveWorkspaceChanged() {
        if (!this._enabled)
            return;
        const ws = this._activeWorkspace();
        if (!ws)
            return;
        const entry = this._ensureWorkspace(ws);
        this._reconcileWorkspace(entry);
        if (!this._activateStageForFocusedWindow(entry))
            this._syncWorkspaceVisibility(entry);
        this._notify();
    }

    _onWindowMinimizedChanged(win) {
        if (!this._enabled || !win || !isManagedWindow(win))
            return;
        const minimized = Boolean(win.minimized);
        const busy = this._engineBusy.get(win);
        // Never capture here: notify::minimized fires as Mutter begins the
        // minimize ease, which is exactly when the texture is unreliable.
        // Stable snapshots are refreshed while the window is mapped/visible.
        // Our own engine transitions pre-arm their exact ARC target before
        // calling into Mutter. Only intervene for user-driven changes (or an
        // inverse user request interrupting an in-flight engine ease).
        if ((busy?.direction === 'hidden' && minimized) ||
            (busy?.direction === 'visible' && !minimized))
            return;
        const workspace = win.get_workspace?.() ?? null;
        if (!workspace || workspace !== this._activeWorkspace())
            return;
        const entry = this._workspaces.get(workspace) ?? null;
        if (!entry)
            return;
        const id = String(win.get_id());
        const stageID = entry.core.getStageIDForWindow(id);
        if (!stageID)
            return;
        const isCurrent = stageID === entry.core.currentStageID;
        const record = entry.core.getWindow(id);
        let anchor = null;
        if (minimized) {
            if (record?.minimized || this._userMinimizedByEngine.has(win))
                return;
            this._onWindowMinimize(win);
            return;
            // User clicked minimize. The card does not exist yet; aim at the
            // slot it will occupy in the left ARC strip, never at Ubuntu Dock.
            anchor = this._stripAnchor(stageID, 'minimize');
        } else if (record?.minimized) {
            // Restored from Dock/Alt-Tab while its minimized card still owns
            // the window: the native ease must start at that card.
            anchor = this._stripAnchor(`minimized:${id}`, 'minimized');
        } else {
            // Background Stage window restored explicitly by the user.
            anchor = this._stripAnchor(stageID, 'incoming');
        }
        if (anchor)
            this._setPersistentWindowAnchor(win, anchor);
    }

    _onWindowMinimize(win) {
        if (!this._enabled || !isManagedWindow(win))
            return;
        const busy = this._engineBusy.get(win);
        if (this._minimizedByEngine.has(win) || busy?.direction === 'hidden' ||
            this._userMinimizedByEngine.has(win))
            return;
        if (this._pendingVisibleRestores.has(win)) {
            this._cancelPendingVisibleRestore(win);
            this._pendingRestoreAnchors.delete(win);
            this._focusAfterEngineRestore.delete(win);
        }
        this._minimizedByEngine.delete(win);
        this._convertUserMinimizeToFake(win);
        let changed = false;
        for (const entry of this._workspaces.values()) {
            const record = entry.core.getWindow(win.get_id());
            if (record && !record.minimized) {
                entry.core.setWindowState(win.get_id(), {minimized: true});
                changed = true;
            }
        }
        if (changed)
            this._notify();
    }

    _onWindowUnminimize(win) {
        if (!this._enabled || !isManagedWindow(win))
            return;
        if (this._convertingUserMinimize.delete(win))
            return;
        const busy = this._engineBusy.get(win);
        if (busy?.direction === 'visible') {
            // Our own restore reached Mutter. Keep the marker until the
            // 460 ms completion check so another sync cannot double-issue.
            return;
        }
        if (busy?.direction === 'hidden')
            return;
        // A background-Stage window can be restored externally from the Dock
        // or Alt-Tab. That is explicit user intent: give up engine ownership
        // and activate its Stage below.
        if (this._pendingVisibleRestores.has(win)) {
            this._cancelPendingVisibleRestore(win);
            this._pendingRestoreAnchors.delete(win);
            this._focusAfterEngineRestore.delete(win);
        }
        this._minimizedByEngine.delete(win);
        this._userMinimizedByEngine.delete(win);
        this._restoreWindowActor(win, null, {duration: 0});
        let changed = false;
        for (const entry of this._workspaces.values()) {
            const record = entry.core.getWindow(win.get_id());
            if (record && record.minimized) {
                entry.core.setWindowState(win.get_id(), {minimized: false});
                changed = true;
            }
        }
        const workspace = win.get_workspace?.() ?? null;
        const entry = workspace ? this._workspaces.get(workspace) ?? null : null;
        if (entry && workspace === this._activeWorkspace()) {
            const result = entry.core.activateWindow(win.get_id());
            if (result?.switched) {
                this._switchToStage(
                    entry, result.previousStageID, result.currentStageID, win);
            } else {
                this._syncWorkspaceVisibility(entry);
            }
        }
        this._notify();
    }

    _onWindowSizeChange(win) {
        if (!this._enabled || !isManagedWindow(win))
            return;
        const id = String(win.get_id());
        const maximized = isWindowMaximized(win);
        const fullscreen = isWindowFullscreen(win);
        // Apple Stage Manager does not switch the active Stage merely because
        // a window became maximized or fullscreen. Those are window state
        // changes inside the existing Stage; only the saved flags change.
        for (const entry of this._workspaces.values()) {
            if (entry.core.getStageIDForWindow(id))
                this._syncWindowFlagsFor(entry, win);
        }
        if (!win.minimized && !this._isWindowParked(win))
            this._captureWindowSnapshot(win, false);
        this._notify();
    }

    _onDisplayFullscreenChanged() {
        if (!this._enabled)
            return;
        this._syncAllWindowFlags();
        this._notify();
    }

    _onWindowDestroy(win) {
        if (!win)
            return;
        const id = String(win.get_id());
        this._unwatchWindowWorkspace(win);
        this._pendingWorkspaceMoves.delete(win);
        this._cancelPendingVisibleRestore(win);
        this._pendingRestoreAnchors.delete(win);
        this._focusAfterEngineRestore.delete(win);
        this._minimizedByEngine.delete(win);
        this._userMinimizedByEngine.delete(win);
        this._convertingUserMinimize.delete(win);
        this._restoreWindowActor(win, null, {duration: 0});
        const busy = this._engineBusy.get(win);
        this._appliedAnchors.delete(win);
        this._nonStageIconGeometry.delete(win);
        if (busy) {
            if (busy.timerId)
                GLib.source_remove(busy.timerId);
            this._engineBusy.delete(win);
        }
        this._windowsByID.delete(id);

        for (const [workspace, entry] of [...this._workspaces.entries()]) {
            if (!entry.core.getStageIDForWindow(id))
                continue;
            const workspaceIndex = this._workspaceIndex(workspace);
            if (workspaceIndex >= 0 &&
                this._deferredRestore.has(workspaceIndex)) {
                const previousCurrent = entry.core.currentStageID;
                if (this._removeDeferredDestroyedWindow(
                    entry, workspaceIndex, id)) {
                    if (!this._deferredRestore.has(workspaceIndex) &&
                        workspace === this._activeWorkspace()) {
                        const current = entry.core.currentStageID;
                        if (current && current !== previousCurrent) {
                            this._switchToStage(
                                entry, previousCurrent, current, null);
                        } else {
                            this._syncWorkspaceVisibility(entry);
                        }
                    }
                    if (entry.core.stageCount === 0 &&
                        !this._deferredRestore.has(workspaceIndex)) {
                        this._workspaces.delete(workspace);
                    }
                    continue;
                }
            }
            const previousCurrent = entry.core.currentStageID;
            const result = entry.core.removeWindow(id);
            if (workspace === this._activeWorkspace() &&
                result?.currentStageID &&
                result.currentStageID !== previousCurrent) {
                this._switchToStage(
                    entry, previousCurrent, result.currentStageID, null);
            }
            if (entry.core.stageCount === 0)
                this._workspaces.delete(workspace);
        }
        this._notify();
    }

    _pruneDeadWorkspaces() {
        if (!this._enabled)
            return;
        const wsm = global.workspace_manager;
        const live = new Set();
        for (let i = 0; i < wsm.get_n_workspaces(); i++) {
            const ws = wsm.get_workspace_by_index(i);
            if (ws)
                live.add(ws);
        }
        let changed = false;
        for (const ws of [...this._workspaces.keys()]) {
            if (!live.has(ws)) {
                this._workspaces.delete(ws);
                changed = true;
            }
        }
        if (changed)
            this._notify();
    }

    _stageWindows(entry, stageID) {
        if (!entry || !stageID)
            return [];
        return entry.core.getWindowIDsForStage(stageID)
            .map(id => this._windowsByID.get(id))
            .filter(win => win && isManagedWindow(win));
    }

    _stripAnchor(stageID, kind) {
        if (!this._stripAnchors || !stageID)
            return null;
        try {
            return this._stripAnchors(stageID, kind) ?? null;
        } catch (e) {
            return null;
        }
    }

    _normalizeRect(anchor) {
        if (!anchor)
            return null;
        const width = Math.max(1, Math.round(Number(anchor.width) || 1));
        const height = Math.max(1, Math.round(Number(anchor.height) || 1));
        return {
            x: Math.round(Number(anchor.x) || 0),
            y: Math.round(Number(anchor.y) || 0),
            width,
            height,
        };
    }

    _rectKey(rect) {
        const value = this._normalizeRect(rect);
        if (!value)
            return '';
        return `${value.x}:${value.y}:${value.width}:${value.height}`;
    }

    _rememberForeignIconGeometry(win, nextRect) {
        const current = this._iconGeometryOf(win);
        if (!current)
            return;
        const currentKey = this._rectKey(current);
        const applied = this._appliedAnchors.get(win) ?? null;
        if (applied && currentKey === this._rectKey(applied))
            return;
        if (nextRect && currentKey === this._rectKey(nextRect))
            return;
        // Ubuntu Dock writes its Dock-icon rectangle on window changes. Keep
        // the latest non-Stage rectangle so disabling Stage Manager can put
        // the native target back instead of leaving a stale strip anchor.
        this._nonStageIconGeometry.set(win, current);
    }

    _setPersistentWindowAnchor(win, anchor) {
        if (!win || typeof win.set_icon_geometry !== 'function')
            return false;
        const target = this._normalizeRect(anchor);
        if (!target)
            return false;
        const current = this._iconGeometryOf(win);
        if (current && this._rectKey(current) === this._rectKey(target)) {
            this._appliedAnchors.set(win, target);
            return false;
        }
        this._rememberForeignIconGeometry(win, target);
        this._applyWindowAnchor(win, target);
        this._appliedAnchors.set(win, target);
        return true;
    }

    _restoreAllFallbackAnchors() {
        const windows = new Set([
            ...this._appliedAnchors.keys(),
            ...this._nonStageIconGeometry.keys(),
        ]);
        for (const win of windows) {
            if (!win)
                continue;
            const fallback = this._nonStageIconGeometry.get(win) ?? null;
            this._restoreIconGeometry(win, fallback);
        }
        this._appliedAnchors.clear();
        this._nonStageIconGeometry.clear();
    }

    _applyWindowAnchor(win, anchor, tag = 'LH_STAGE_ANCHOR') {
        if (!win || !anchor || typeof win.set_icon_geometry !== 'function')
            return;
        try {
            const rect = new Mtk.Rectangle({
                x: Math.round(Number(anchor.x) || 0),
                y: Math.round(Number(anchor.y) || 0),
                width: Math.max(1, Math.round(Number(anchor.width) || 1)),
                height: Math.max(1, Math.round(Number(anchor.height) || 1)),
            });
            // GNOME 46's windowManager reads Meta.Window.get_icon_geometry()
            // before every minimize/unminimize ease. Point it at the actual
            // ARC strip card, never at the Ubuntu Dock icon.
            this._rememberForeignIconGeometry(win, rect);
            win.set_icon_geometry(rect);
            this._appliedAnchors.set(win, this._normalizeRect(rect));
            if (tag)
                console.error(`${tag} win=${win.get_id?.()} x=${rect.x} y=${rect.y} w=${rect.width} h=${rect.height}`);
        } catch (e) {
            // Older Mutter builds or a disposed window: keep native animation.
        }
    }

    _desiredWindowAnchor(entry, stage, win, isCurrent) {
        const id = String(win.get_id());
        if (this._pendingRestoreAnchors.has(win))
            return this._pendingRestoreAnchors.get(win);
        const record = entry.core.getWindow(id);
        if (record?.minimized) {
            // A user-minimized window has its own card in the ARC strip.
            // Restoring it (from the card or from the Dock) should start at
            // that card rather than at the Dock.
            return this._stripAnchor(`minimized:${id}`, 'minimized');
        }
        if (isCurrent) {
            if (!win.minimized && !this._minimizedByEngine.has(win))
                return this._stripAnchor(stage.id, 'minimize');
            return null;
        }
        if (this._minimizedByEngine.has(win) || win.minimized)
            return this._stripAnchor(stage.id, 'incoming');
        return null;
    }

    /**
     * Keep every window's native icon-geometry target on our ARC strip.
     * GNOME's ShellWM minimize signal runs after windowManager._minimizeWindow
     * has already called get_icon_geometry(), so setting the target inside the
     * signal handler is too late for the first user minimize. This sync runs
     * after every sidebar rebuild and on a small timer to win over Ubuntu
     * Dock's updateIconGeometry() calls.
     */
    syncWindowAnchors() {
        if (!this._enabled)
            return false;
        const workspace = this._activeWorkspace();
        if (!workspace)
            return false;
        const entry = this._workspaces.get(workspace) ?? null;
        if (!entry)
            return false;
        let changed = false;
        const currentStageID = entry.core.currentStageID;
        for (const stage of entry.core.getStages()) {
            const isCurrent = stage.id === currentStageID;
            for (const win of this._stageWindows(entry, stage.id)) {
                if (this._engineBusy.has(win))
                    continue;
                const anchor = this._desiredWindowAnchor(
                    entry, stage, win, isCurrent);
                if (anchor && this._setPersistentWindowAnchor(win, anchor))
                    changed = true;
            }
        }
        return changed;
    }

    _syncWorkspaceVisibility(entry) {
        if (!this._enabled || !entry)
            return;
        if (entry.workspace !== this._activeWorkspace())
            return;
        this._switching = true;
        const currentStageID = entry.core.currentStageID;
        for (const stage of entry.core.getStages()) {
            const isCurrent = stage.id === currentStageID;
            const stageAnchor = this._stripAnchor(
                stage.id, isCurrent ? 'incoming' : 'outgoing');
            for (const win of this._stageWindows(entry, stage.id)) {
                const record = entry.core.getWindow(String(win.get_id()));
                if (record?.minimized) {
                    // User-minimized cards stay fake-minimized: mapped actor,
                    // offscreen transform, never Mutter's minimized state.
                    this._minimizedByEngine.delete(win);
                    if (win.minimized || this._userMinimizedByEngine.has(win))
                        this._convertUserMinimizeToFake(win);
                    continue;
                }
                let anchor = stageAnchor;
                if (isCurrent && this._minimizedByEngine.has(win)) {
                    // Explicitly restoring a user-minimized card must leave
                    // from that card, not from an unrelated Stage card. A
                    // drag-out restore instead uses the grown preview rect.
                    const pendingAnchor =
                        this._pendingRestoreAnchors.get(win) ?? null;
                    const cardAnchor = this._stripAnchor(
                        `minimized:${String(win.get_id())}`, 'minimized');
                    if (pendingAnchor || cardAnchor)
                        anchor = pendingAnchor ?? cardAnchor;
                }
                if (isCurrent)
                    this._unminimizeByEngine(win, anchor);
                else
                    this._minimizeByEngine(win, anchor);
            }
        }
        this._ensureStageFocus(entry);
        this._deferEndSwitch();
    }

    _switchToStage(entry, previousStageID, currentStageID, focusWindow) {
        if (!this._enabled || !entry)
            return false;
        if (entry.workspace !== this._activeWorkspace())
            return false;
        // The core is the single owner of the current Stage. Reconcile every
        // window against that one snapshot; do not run a separate minimization
        // list for the previous Stage that can race this pass.
        this._syncWorkspaceVisibility(entry);
        let target = focusWindow;
        if (!target || entry.core.getStageIDForWindow(target.get_id()) !== currentStageID) {
            target = this._stageWindows(entry, currentStageID).find(win => {
                const record = entry.core.getWindow(String(win.get_id()));
                return record && !record.minimized &&
                    !this._minimizedByEngine.has(win) &&
                    !this._userMinimizedByEngine.has(win) &&
                    !win.minimized;
            }) ?? null;
        }
        if (target && !target.minimized &&
            !this._minimizedByEngine.has(target) &&
            !this._userMinimizedByEngine.has(target) &&
            this._engineBusy.get(target)?.direction !== 'visible' &&
            global.display.focus_window !== target) {
            try {
                target.activate(global.get_current_time());
            } catch (e) {
                console.error(`LinuxHub Stage Manager: activate failed: ${e}`);
            }
        }
        return true;
    }

}

export class StageManagerController {
    constructor() {
        this._config = defaultStageManagerConfig();
        this._listeners = new Set();
        this._monitor = null;
        this._monitorSignal = 0;
        this._dbus = null;
        this._started = false;
        this._sessionPersistId = 0;
        this._runtimeSubscription = null;
        this._configPath = GLib.build_filenamev([
            GLib.get_user_config_dir(),
            CONFIG_DIR_NAME,
            CONFIG_FILE_NAME,
        ]);
        this._configFile = Gio.File.new_for_path(this._configPath);
        this._stripAnchorProvider = null;
        this._windowDropTargetProvider = null;
        this._windowSnapshotProvider = null;
        this._runtime = new StageManagerRuntime({
            preferences: () => this._config.preferences,
            stripAnchors: (stageID, kind) => this._stripAnchor(stageID, kind),
            windowDropTarget: (x, y) => this._windowDropTargetAt(x, y),
            windowSnapshot: (win, replace = false) => this._captureWindowSnapshot(win, replace),
        });
    }

    setWindowDropTargetProvider(provider) {
        this._windowDropTargetProvider = typeof provider === 'function'
            ? provider
            : null;
    }

    _windowDropTargetAt(pointerX, pointerY) {
        if (!this._windowDropTargetProvider)
            return null;
        try {
            return this._windowDropTargetProvider(pointerX, pointerY) ?? null;
        } catch (e) {
            return null;
        }
    }

    setWindowSnapshotProvider(provider) {
        this._windowSnapshotProvider = typeof provider === 'function'
            ? provider
            : null;
    }

    _captureWindowSnapshot(win, replace = false) {
        if (!this._windowSnapshotProvider || !win)
            return false;
        try {
            this._windowSnapshotProvider(win, replace);
            return true;
        } catch (e) {
            return false;
        }
    }

    setStripAnchorProvider(provider) {
        this._stripAnchorProvider = typeof provider === 'function'
            ? provider
            : null;
    }

    _stripAnchor(stageID, kind) {
        if (!this._stripAnchorProvider)
            return null;
        try {
            return this._stripAnchorProvider(stageID, kind) ?? null;
        } catch (e) {
            return null;
        }
    }

    get enabled() {
        return this._config.enabled;
    }

    get preferences() {
        return {...this._config.preferences};
    }

    get configPath() {
        return this._configPath;
    }

    start(restoredState = null) {
        if (this._started)
            return;
        this._started = true;
        this._loadFromDisk();
        if (restoredState) {
            this._config = normalizeStageManagerConfig({
                ...this._config,
                session: restoredState,
            });
        }
        this._runtimeSubscription = this._runtime.connect(
            () => this._scheduleSessionPersist());

        try {
            this._monitor = this._configFile.monitor_file(
                Gio.FileMonitorFlags.NONE, null);
            this._monitorSignal = this._monitor.connect(
                'changed', () => this._reloadFromDisk());
        } catch (e) {
            console.error(`LinuxHub Stage Manager: file monitor failed: ${e}`);
        }

        try {
            this._dbus = new StageManagerDBusService(this);
        } catch (e) {
            console.error(`LinuxHub Stage Manager: D-Bus service failed: ${e}`);
            this._dbus = null;
        }

        if (this._config.enabled) {
            this._runtime.enable(this._config.session);
            this._scheduleSessionPersist();
        }
    }

    exportState() {
        return this._runtime.exportState();
    }

    get runtime() {
        return this._runtime;
    }

    getSnapshot() {
        return this._runtime.getActiveSnapshot();
    }

    getPreferences() {
        return this._runtime.getPreferences();
    }

    getWindow(windowID) {
        return this._runtime.getWindow(windowID);
    }

    switchToStage(stageID, focusWindow = null) {
        return this._runtime.switchToStage(stageID, focusWindow);
    }

    cycleStage(direction = 1) {
        return this._runtime.cycleStage(direction);
    }

    cycleWindow(direction = 1) {
        return this._runtime.cycleWindow(direction);
    }

    showEmptyStage() {
        return this._runtime.showEmptyStage();
    }

    toggleEmptyStage() {
        return this._runtime.toggleEmptyStage();
    }

    restoreMinimizedWindow(windowID, rect = null) {
        return this._runtime.restoreMinimizedWindow(windowID, rect);
    }

    restoreStageAt(stageID, windowID = null, rect = null) {
        return this._runtime.restoreStageAt(stageID, windowID, rect);
    }

    reorderStage(stageID, targetIndex) {
        return this._runtime.reorderStage(stageID, targetIndex);
    }

    mergeStages(sourceStageID, targetStageID) {
        return this._runtime.mergeStages(sourceStageID, targetStageID);
    }

    moveWindowToStage(windowID, targetStageID, options = {}) {
        return this._runtime.moveWindowToStage(windowID, targetStageID, options);
    }

    finishWindowDrag(window, pointerX, pointerY) {
        return this._runtime.finishWindowDrag(window, pointerX, pointerY);
    }

    syncWindowAnchors() {
        return this._runtime.syncWindowAnchors();
    }

    moveWindowToNewStage(windowID, options = {}) {
        return this._runtime.moveWindowToNewStage(windowID, options);
    }

    connectRuntime(listener) {
        return this._runtime.connect(listener);
    }

    stop() {
        if (!this._started)
            return;
        this._cancelSessionPersist();
        this._persistRuntimeSession();
        this._started = false;
        if (this._runtimeSubscription) {
            this._runtimeSubscription();
            this._runtimeSubscription = null;
        }
        this._runtime.disable();
        this._runtime.clearListeners();
        if (this._monitor) {
            if (this._monitorSignal)
                disconnectSignal(this._monitor, this._monitorSignal);
            try {
                this._monitor.cancel();
            } catch (e) {
                // Already cancelled by Shell shutdown.
            }
            this._monitor = null;
            this._monitorSignal = 0;
        }
        if (this._dbus) {
            this._dbus.destroy();
            this._dbus = null;
        }
        this._listeners.clear();
    }

    connect(listener) {
        this._listeners.add(listener);
        return () => this._listeners.delete(listener);
    }

    setEnabled(enabled, source = 'ui') {
        if (typeof enabled !== 'boolean')
            return false;
        const wasEnabled = this._config.enabled;
        if (enabled === wasEnabled)
            return false;

        const session = enabled
            ? this._config.session
            : (this._runtime.exportState() ?? this._config.session);
        this._config = normalizeStageManagerConfig({
            ...this._config,
            enabled,
            session,
        });
        if (source !== 'file')
            this._persist();
        if (enabled) {
            this._runtime.enable(this._config.session);
            this._scheduleSessionPersist();
        } else {
            this._cancelSessionPersist();
            this._runtime.disable();
        }
        this._notify();
        this._dbus?.notifyChanged(enabled);
        return true;
    }

    _notify() {
        for (const listener of [...this._listeners]) {
            try {
                listener(this._config);
            } catch (e) {
                console.error(`LinuxHub Stage Manager listener failed: ${e}`);
            }
        }
    }

    _loadFromDisk() {
        let text = null;
        try {
            const [ok, bytes] = this._configFile.load_contents(null);
            if (!ok || !bytes)
                return;
            text = new TextDecoder().decode(bytes);
        } catch (e) {
            return;
        }
        const parsed = tryParseStageManagerConfig(text);
        if (parsed)
            this._config = parsed;
    }

    _reloadFromDisk() {
        let text = null;
        try {
            const [ok, bytes] = this._configFile.load_contents(null);
            if (!ok || !bytes)
                return;
            text = new TextDecoder().decode(bytes);
        } catch (e) {
            return;
        }
        const parsed = tryParseStageManagerConfig(text);
        if (!parsed || stageManagerConfigsEqual(parsed, this._config))
            return;

        const wasEnabled = this._config.enabled;
        const liveSession = wasEnabled
            ? this._runtime.exportState()
            : null;
        let nextConfig = parsed;
        if (wasEnabled && !parsed.enabled) {
            // An external toggle-off should keep the grouping that is live at
            // the moment of disable, not a stale snapshot earlier in the file.
            nextConfig = normalizeStageManagerConfig({
                ...parsed,
                session: liveSession ?? parsed.session,
            });
        }

        const sessionChanged = !sameSessionState(
            nextConfig.session,
            this._config.session,
        );
        this._config = nextConfig;
        this._runtime.setPreferences(nextConfig.preferences);

        if (nextConfig.enabled !== wasEnabled) {
            if (nextConfig.enabled) {
                this._runtime.enable(nextConfig.session);
                this._scheduleSessionPersist();
            } else {
                this._cancelSessionPersist();
                this._runtime.disable();
                if (!sameSessionState(nextConfig.session, parsed.session))
                    this._persist();
            }
        } else if (wasEnabled && sessionChanged && nextConfig.enabled) {
            // Session state was replaced externally. Rebuild the native stage
            // grouping so the file remains the source of truth.
            this._runtime.disable();
            this._runtime.enable(nextConfig.session);
            this._scheduleSessionPersist();
        }

        this._notify();
        this._dbus?.notifyChanged(nextConfig.enabled);
    }

    _scheduleSessionPersist() {
        if (!this._started || !this._runtime.enabled || this._sessionPersistId)
            return;
        this._sessionPersistId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            SESSION_PERSIST_DELAY_MS,
            () => {
                this._sessionPersistId = 0;
                this._persistRuntimeSession();
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _cancelSessionPersist() {
        if (!this._sessionPersistId)
            return;
        GLib.source_remove(this._sessionPersistId);
        this._sessionPersistId = 0;
    }

    _persistRuntimeSession() {
        if (!this._runtime.enabled)
            return false;
        const session = this._runtime.exportState();
        const next = normalizeStageManagerConfig({
            ...this._config,
            session,
        });
        if (stageManagerConfigsEqual(next, this._config))
            return false;
        this._config = next;
        this._persist();
        return true;
    }

    _persist() {
        try {
            GLib.mkdir_with_parents(GLib.path_get_dirname(this._configPath), 0o700);
            const bytes = new TextEncoder().encode(
                serializeStageManagerConfig(this._config));
            this._configFile.replace_contents(
                bytes,
                null,
                false,
                Gio.FileCreateFlags.REPLACE_DESTINATION,
                null,
            );
        } catch (e) {
            console.error(`LinuxHub Stage Manager: persist failed: ${e}`);
        }
    }
}
