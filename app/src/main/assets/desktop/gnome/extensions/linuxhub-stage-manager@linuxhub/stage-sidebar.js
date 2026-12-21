// GNOME Shell 46 actor layer for LinuxHub Stage Manager.
//
// This file owns only St/Clutter actors and input. Stage grouping and state
// transitions stay in StageManagerCore, and window orchestration stays in
// StageManagerRuntime.

import Clutter from 'gi://Clutter';
import Cogl from 'gi://Cogl';
import Gio from 'gi://Gio';
import GdkPixbuf from 'gi://GdkPixbuf';
import GLib from 'gi://GLib';
import Meta from 'gi://Meta';
import St from 'gi://St';
import Shell from 'gi://Shell';

import * as Main from 'resource:///org/gnome/shell/ui/main.js';

// Stage Shelf's proven GNOME 46 capture path: read the real compositor
// texture, rasterize it off the main loop, and reject fully transparent
// frames before they can become a minimized-window preview.
Gio._promisify(Shell.Screenshot, 'composite_to_stream');

import {
    ARC_STRIP_GEOMETRY,
    appIconHoverScale,
    autoHideEdgeWidth,
    clamp,
    coverSizeWithin,
    fitSizeWithin,
    resolveArcCardLayout,
    resolveArcStripGeometry,
    resolveCardHoverMotion,
    resolveAutoHideDecision,
    resolveMinimizedCardMetrics,
    resolveMinimizedDragPreview,
    resolvePileStackLayout,
    resolveStageCardTransitions,
    resolveStageCardMetrics,
    resolveStripPerspective,
    resolveStripLayout,
    resolveStripPanelHeight,
    stripClickScale,
    stripHoverScale,
    stripOverlapDistance,
    stripTransitionDurationMs,
    stripVisibilityPosition,
} from './stage-layout.js';

const MONITOR_FALLBACK = Object.freeze({
    x: 0,
    y: 0,
    width: 1920,
    height: 1080,
    index: 0,
});
const PANEL_INSET = 4;
const DRAG_THRESHOLD = 8;
const HOVER_DURATION_MS = 200;
const PRESS_DURATION_MS = 90;
const RELEASE_DURATION_MS = 160;
const MAX_ICON_COUNT = 3;
const DING_ICON_SIZE = Object.freeze({
    tiny: [70, 80],
    small: [90, 90],
    standard: [120, 106],
    large: [130, 138],
});
const DING_ICON_CELL_GAP = 8;

function disposeCloneTree(actor) {
    if (!actor)
        return;
    if (actor instanceof Clutter.Clone) {
        try {
            actor.set_source(null);
        } catch (e) {
            // The source may already be gone during Shell shutdown.
        }
    }
    for (const child of actor.get_children?.() ?? [])
        disposeCloneTree(child);
}

export class StageSidebar {
    constructor(controller) {
        this._controller = controller;
        this._started = false;
        this._enabled = false;
        this._overviewVisible = Boolean(Main.overview?.visible);
        this._panel = null;
        this._panelKey = null;
        this._panelVisibleBounds = null;
        this._panelVisibleX = 0;
        this._panelHiddenX = 0;
        this._panelWorkArea = null;
        this._monitorCache = null;
        this._scroll = null;
        this._arcLayer = null;
        this._arcGeometry = null;
        this._arcOffset = 0;
        this._box = null;
        this._stageBox = null;
        this._minimizedTop = null;
        this._minimizedBottom = null;
        this._edge = null;
        this._cards = [];
        this._minimizedCards = [];
        this._layout = null;
        this._snapshot = null;
        this._stripPerspective = null;
        this._stageSignature = null;
        this._hoveredStageIndex = -1;
        this._panelBounds = null;
        this._snapshots = new Map();
        this._snapshotCaptures = new Map();
        this._snapshotRefreshTimers = new Map();
        this._snapshotActorSignals = new Map();
        this._snapshotBlockedUntil = new Map();
        this._signals = [];
        this._disconnectController = null;
        this._disconnectRuntime = null;
        this._motionSignalId = 0;
        this._rebuildId = 0;
        this._hideTimerId = 0;
        this._fanTimerId = 0;
        this._fanCollapseTimerId = 0;
        this._fannedCard = null;
        this._rebuildDeferred = false;
        this._drag = null;
        this._dragGhost = null;
        this._dragTargetCard = null;
        this._dragPollTimerId = 0;
        this._dragKeySignalId = 0;
        this._dragSettle = null;
        this._dragSettleToken = 0;
        this._dragSettleTimerId = 0;
        this._autoHideVisible = true;
        this._lastAutoHide = false;
        this._panelHovered = false;
        this._desktopPollId = 0;
        this._desktopPointerWasDown = false;
        this._desktopPress = null;
        this._desktopIconCountCache = null;
        this._desktopWindowSignals = new Map();
        this._anchorSyncId = 0;
        this._controller.setStripAnchorProvider?.(
            (stageID, kind) => this.getStripAnchorRect(stageID, kind));
        this._controller.setWindowDropTargetProvider?.(
            (x, y) => this.getWindowDropTarget(x, y));
        this._controller.setWindowSnapshotProvider?.(
            (win, replace = false) => this._captureSnapshot(win, replace));
    }

    start() {
        if (this._started)
            return;
        this._started = true;

        this._disconnectController = this._controller.connect(
            () => this._syncEnabled());
        this._disconnectRuntime = this._controller.connectRuntime(
            () => this._requestRebuild());

        this._connect(Main.layoutManager, 'monitors-changed',
            () => this._requestRebuild());
        this._connect(global.display, 'in-fullscreen-changed',
            () => this._requestRebuild());
        this._connect(Main.sessionMode, 'updated',
            () => this._requestRebuild());
        // GNOME Shell 46 routes both Activities overview and Show Applications
        // through the same Overview lifecycle (showApps() calls show(APP_GRID)).
        // The Stage strip is desktop chrome: hide it for the whole overview and
        // restore it only after the overview has fully hidden.
        this._connect(Main.overview, 'showing',
            () => this._onOverviewVisibilityChanged(true));
        this._connect(Main.overview, 'hidden',
            () => this._onOverviewVisibilityChanged(false));
        this._connect(global.window_manager, 'minimize', (_wm, actor) => {
            // This ShellWM signal runs after Mutter has already started the
            // minimize ease, so paint_to_content() can return an empty frame.
            // The valid still is captured earlier from Meta.Window's
            // notify::minimized (before the ease starts) or by
            // _minimizeByEngine(). Do not overwrite it here.
            void actor;
        });
        this._connect(global.window_manager, 'map', (_wm, actor) => {
            const win = actor?.meta_window;
            if (win)
                this._scheduleSnapshotRefresh(win, 120);
        });
        this._connect(global.window_manager, 'unminimize', (_wm, actor) => {
            const win = actor?.meta_window;
            if (win) {
                // Restored window is live again. Keep the last validated
                // still as a fallback: if the user minimizes again before
                // the native unminimize ease settles, deleting it would leave
                // the card with only an app icon. Only invalidate an in-flight
                // capture and wait for a fresh stable frame before replacing it.
                const id = String(win.get_id());
                this._snapshotCaptures.delete(id);
                this._snapshotBlockedUntil.set(
                    id, GLib.get_monotonic_time() + 550000);
                this._scheduleSnapshotRefresh(win, 600);
            }
        });
        this._connect(global.window_manager, 'destroy', (_wm, actor) => {
            const win = actor?.meta_window;
            if (win)
                this._forgetSnapshotWindow(win);
        });

        try {
            const themeContext = St.ThemeContext.get_for_stage(global.stage);
            if (themeContext) {
                this._connect(themeContext, 'notify::scale-factor',
                    () => this._requestRebuild());
            }
        } catch (e) {
            // ThemeContext is optional during Shell teardown.
        }

        this._connect(global.display, 'window-created',
            (_display, win) => this._watchDesktopWindow(win));
        this._scanDesktopWindows();

        this._syncEnabled();
    }

    stop() {
        if (!this._started)
            return;
        this._started = false;
        this._enabled = false;
        this._stopDesktopInputMonitor();
        this._stopAnchorSync();
        this._clearDesktopWindows();
        this._cancelRebuild();
        
        
        
        this._cancelAutoHideTimer();
        this._cancelPileTimers();
        this._cancelDrag();
        this._controller.setWindowDropTargetProvider?.(null);
        this._controller.setWindowSnapshotProvider?.(null);

        if (this._disconnectController) {
            this._disconnectController();
            this._disconnectController = null;
        }
        if (this._disconnectRuntime) {
            this._disconnectRuntime();
            this._disconnectRuntime = null;
        }
        this._disconnectSignals();
        this._destroyPanel();
        this._snapshot = null;
        this._layout = null;
        this._panelBounds = null;
        this._panelVisibleBounds = null;
        this._panelWorkArea = null;
        this._monitorCache = null;
        this._cancelSnapshotRefresh();
        this._disconnectSnapshotActorSignals();
        this._snapshots.clear();
        this._snapshotCaptures.clear();
        this._snapshotBlockedUntil.clear();
        this._drag = null;
        this._autoHideVisible = true;
        this._lastAutoHide = false;
        this._panelHovered = false;
        this._stageBox = null;
        this._minimizedTop = null;
        this._minimizedBottom = null;
        this._minimizedCards.length = 0;
        this._stripPerspective = null;
        this._stageSignature = null;
        this._hoveredStageIndex = -1;
        this._dragGhost = null;
        this._dragTargetCard = null;
        this._rebuildDeferred = false;
    }

    _connect(target, signal, callback) {
        if (!target)
            return;
        try {
            const id = target.connect(signal, callback);
            this._signals.push({target, id});
        } catch (e) {
            console.error(`LinuxHub Stage Manager: connect ${signal} failed: ${e}`);
        }
    }

    _disconnectSignals() {
        for (const {target, id} of this._signals) {
            if (!target || !id)
                continue;
            try {
                target.disconnect(id);
            } catch (e) {
                // The actor or global may already be disposed.
            }
        }
        this._signals.length = 0;
    }

    _syncEnabled() {
        const enabled = Boolean(this._controller.enabled);
        if (!enabled) {
            this._enabled = false;
            this._stopDesktopInputMonitor();
            this._stopAnchorSync();
            this._cancelRebuild();
            
            
            this._cancelAutoHideTimer();
            this._cancelDrag();
            this._destroyPanel();
                this._snapshot = null;
            return;
        }

        this._enabled = true;
        this._startDesktopInputMonitor();
        this._startAnchorSync();
        this._requestRebuild();
    }

    _requestRebuild() {
        if (!this._started || !this._enabled)
            return;
        if (this._drag || this._dragSettle) {
            this._rebuildDeferred = true;
            return;
        }
        if (this._rebuildId)
            return;
        this._rebuildId = GLib.idle_add(
            GLib.PRIORITY_DEFAULT_IDLE,
            () => {
                this._rebuildId = 0;
                if (this._started && this._enabled)
                    this._rebuild();
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _cancelRebuild() {
        if (!this._rebuildId)
            return;
        GLib.source_remove(this._rebuildId);
        this._rebuildId = 0;
    }




    _cancelPileTimers() {
        if (this._fanTimerId) {
            GLib.source_remove(this._fanTimerId);
            this._fanTimerId = 0;
        }
        if (this._fanCollapseTimerId) {
            GLib.source_remove(this._fanCollapseTimerId);
            this._fanCollapseTimerId = 0;
        }
    }

    _animationsEnabled() {
        try {
            return St.Settings.get().enable_animations !== false;
        } catch (e) {
            return true;
        }
    }

    _cancelAutoHideTimer() {
        if (!this._hideTimerId)
            return;
        GLib.source_remove(this._hideTimerId);
        this._hideTimerId = 0;
    }

    _monitor() {
        const display = global.display;
        let index = display.get_primary_monitor?.() ?? -1;
        if (index < 0)
            index = 0;

        if ((display.get_n_monitors?.() ?? 0) > index) {
            const rect = display.get_monitor_geometry(index);
            if (rect && rect.width > 0 && rect.height > 0) {
                return {
                    x: Number(rect.x) || 0,
                    y: Number(rect.y) || 0,
                    width: Number(rect.width) || 0,
                    height: Number(rect.height) || 0,
                    index,
                };
            }
        }

        const primary = Main.layoutManager.primaryMonitor;
        if (primary && primary.width > 0 && primary.height > 0) {
            return {
                x: Number(primary.x) || 0,
                y: Number(primary.y) || 0,
                width: Number(primary.width) || 0,
                height: Number(primary.height) || 0,
                index,
            };
        }
        return {...MONITOR_FALLBACK};
    }

    _workArea(monitor) {
        const monitors = Main.layoutManager.monitors ?? [];
        let index = Number(monitor?.index);
        if (!(index >= 0) || index >= monitors.length)
            index = monitors.indexOf(monitor);

        if (index >= 0 &&
            typeof Main.layoutManager.getWorkAreaForMonitor === 'function') {
            try {
                const area = Main.layoutManager.getWorkAreaForMonitor(index);
                if (area && area.width > 0 && area.height > 0) {
                    return {
                        x: Number(area.x) || 0,
                        y: Number(area.y) || 0,
                        width: Number(area.width) || 0,
                        height: Number(area.height) || 0,
                    };
                }
            } catch (e) {
                // Fall back to the raw monitor geometry below.
            }
        }
        return {
            x: monitor.x,
            y: monitor.y,
            width: monitor.width,
            height: monitor.height,
        };
    }


    getStripAnchorRect(stageID, kind = 'incoming') {
        // Pre-armed minimize target for a visible current-Stage window: the
        // next card will be inserted at the front slot of the ARC strip.
        if (kind === 'minimize')
            return this._nextStripSlotRect();
        if (!stageID)
            return kind === 'outgoing' ? this._nextStripSlotRect() : null;
        // Match the real card by stage id. Minimized cards use the synthetic
        // `minimized:<windowID>` stage id and are not present in stripStages,
        // so search all cards directly instead of gating on the stage index.
        const card = this._cards.find(candidate =>
            String(candidate?._stageID ?? '') === String(stageID));
        if (card) {
            try {
                const [x, y] = card.get_transformed_position();
                const [width, height] = card.get_transformed_size();
                return {
                    x: Math.round(x),
                    y: Math.round(y),
                    width: Math.max(1, Math.round(width)),
                    height: Math.max(1, Math.round(height)),
                };
            } catch (e) {
                // Fall through to the virtual next-slot geometry.
            }
        }
        if (kind === 'outgoing' || kind === 'incoming' || kind === 'minimized')
            return this._nextStripSlotRect();
        return null;
    }

    _nextStripSlotRect() {
        let layout = this._layout;
        if (!layout) {
            const monitor = this._monitorCache ?? this._monitor();
            layout = resolveStripLayout(
                this._workArea(monitor),
                this._controller.getPreferences(),
            );
        }
        if (!layout)
            return null;
        const preferences = this._controller.getPreferences();
        const metrics = resolveStageCardMetrics(
            layout.itemWidth,
            layout.itemHeight,
            layout.scale,
            preferences,
        );
        // When no strip card exists yet (the first window on a Stage), the
        // panel actor is not built, but _layout is still valid. Derive the
        // same visible bounds _buildPanel() uses so the first minimize still
        // targets the ARC strip's front slot instead of the Dock.
        const inset = Math.max(
            0, Math.round(PANEL_INSET * (Number(layout.scale) || 1)));
        const bounds = this._panelVisibleBounds ?? {
            x: Math.round((Number(layout.x) || 0) + inset),
            y: Math.round(Number(layout.y) || 0),
            width: Math.max(1, Math.round(Number(layout.panelWidth) || 1)),
            height: Math.max(1, Math.round(Number(layout.height) || 1)),
        };
        const geometry = resolveArcStripGeometry(
            {
                width: Math.max(1, Number(bounds.width) || 1),
                height: Math.max(1, Number(bounds.height) || 1),
            },
            metrics.width,
            metrics.height,
            layout.scale,
        );
        const front = resolveArcCardLayout(0, 0, {...geometry, count: 1});
        const scaledWidth = Math.max(
            1, Math.round(metrics.width * front.scale));
        const scaledHeight = Math.max(
            1, Math.round(metrics.height * front.scale));
        return {
            x: Math.round(
                bounds.x + front.centerX - scaledWidth * 0.5),
            y: Math.round(
                bounds.y + front.centerY - scaledHeight * 0.5),
            width: scaledWidth,
            height: scaledHeight,
        };
    }

    _isFullscreen(monitor) {
        try {
            return Boolean(
                global.display.get_monitor_in_fullscreen?.(monitor.index),
            );
        } catch (e) {
            return false;
        }
    }

    _isLocked() {
        try {
            if (Main.sessionMode?.isLocked)
                return true;
            const mode = Main.sessionMode?.currentMode ?? '';
            return mode === 'lock-screen' || mode === 'unlock-dialog' ||
                mode === 'gdm';
        } catch (e) {
            return false;
        }
    }

    _stripOverlap(visibleBounds) {
        if (!visibleBounds)
            return 0;
        const workspace = global.workspace_manager.get_active_workspace?.();
        let strongest = 0;
        const runtime = this._controller?.runtime ?? null;
        for (const win of workspace?.list_windows?.() ?? []) {
            if (!win || win.minimized || win.skip_taskbar ||
                runtime?._minimizedByEngine?.has?.(win) ||
                runtime?._userMinimizedByEngine?.has?.(win))
                continue;
            try {
                const rect = win.get_frame_rect?.();
                if (!rect)
                    continue;
                strongest = Math.max(
                    strongest,
                    stripOverlapDistance(visibleBounds, rect),
                );
            } catch (e) {
                // A window may disappear while the strip is being evaluated.
            }
        }
        return strongest;
    }

    _autoHideDecision(preferences) {
        const [pointerX, pointerY] = global.get_pointer();
        const monitor = this._monitorCache ?? this._monitor();
        return resolveAutoHideDecision({
            preferences,
            pointerX,
            pointerY,
            workAreaBounds: this._panelWorkArea,
            stripBounds: this._panelVisibleBounds
                ? {
                    ...this._panelVisibleBounds,
                    scale: this._layout?.scale ?? 1.0,
                }
                : null,
            hovered: this._panelHovered,
            dragging: Boolean(this._drag),
            stripVisible: this._autoHideVisible,
            fullscreen: this._isFullscreen(monitor),
            locked: this._isLocked(),
            occludedOverlap: this._stripOverlap(this._panelVisibleBounds),
        });
    }

    _hideStageChromeForOverview() {
        this._cancelAutoHideTimer();
        this._cancelPileTimers();
        this._autoHideVisible = false;
        if (this._panel) {
            try {
                this._panel.remove_all_transitions();
            } catch (e) {
                // Actor may be rebuilding while the overview opens.
            }
            this._panel.hide();
            this._panel.set_opacity(0);
        }
        this._edge?.hide();
    }

    _onOverviewVisibilityChanged(visible) {
        const next = Boolean(visible);
        if (this._overviewVisible === next) {
            if (next)
                this._hideStageChromeForOverview();
            return;
        }
        this._overviewVisible = next;
        if (next) {
            this._cancelDrag();
            
            if (this._fannedCard)
                this._collapsePile(this._fannedCard, false);
            this._hideStageChromeForOverview();
            return;
        }
        // Overview finished hiding: restore only according to the normal
        // auto-hide/fullscreen/lock rules, never blindly show the strip.
        if (this._panel)
            this._syncAutoHideVisibility(true);
        else
            this._requestRebuild();
        this._scheduleAutoHideCheck();
    }

    _syncAutoHideVisibility(immediate = false) {
        if (this._overviewVisible) {
            this._cancelAutoHideTimer();
            this._edge?.hide();
            this._autoHideVisible = false;
            this._panel?.hide();
            return;
        }
        if (!this._panel || !this._panelVisibleBounds ||
            !this._panelWorkArea)
            return;
        const preferences = this._controller.getPreferences();
        if (!preferences.autoHide) {
            this._cancelAutoHideTimer();
            this._edge?.hide();
            this._lastAutoHide = false;
            this._showAutoHidePanel(true);
            return;
        }

        const decision = this._autoHideDecision(preferences);
        if (decision.visible) {
            this._cancelAutoHideTimer();
            this._showAutoHidePanel(immediate);
        } else if (decision.delayMs > 0 && this._autoHideVisible) {
            this._scheduleAutoHideCheck();
        } else {
            this._hideAutoHidePanel(immediate);
        }
        this._lastAutoHide = true;
    }

    _scheduleAutoHideCheck() {
        if (this._hideTimerId)
            return;
        const preferences = this._controller.getPreferences();
        if (!preferences.autoHide)
            return;
        const decision = this._autoHideDecision(preferences);
        if (decision.visible) {
            if (!this._autoHideVisible)
                this._showAutoHidePanel();
            return;
        }
        if (decision.delayMs <= 0) {
            this._hideAutoHidePanel();
            return;
        }
        this._hideTimerId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            decision.delayMs,
            () => {
                this._hideTimerId = 0;
                if (!this._panel)
                    return GLib.SOURCE_REMOVE;
                const latest = this._autoHideDecision(preferences);
                if (!latest.visible)
                    this._hideAutoHidePanel();
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _showAutoHidePanel(immediate = false) {
        if (this._overviewVisible || !this._panel ||
            !this._panelVisibleBounds || !this._panelWorkArea)
            return;
        this._cancelAutoHideTimer();
        this._autoHideVisible = true;
        this._edge?.hide();
        if (!this._panel.visible)
            this._panel.show();
        const preferences = this._controller.getPreferences();
        const position = stripVisibilityPosition({
            visibleBounds: this._panelVisibleBounds,
            workAreaBounds: this._panelWorkArea,
            visible: true,
        });
        const duration = immediate
            ? 0
            : stripTransitionDurationMs(preferences);
        if (this._autoHideVisible && this._panel.visible &&
            Math.abs(this._panel.x - position.x) < 0.5 &&
            Math.abs(this._panel.opacity - 255) < 0.5)
            return;
        try {
            this._panel.remove_all_transitions();
        } catch (e) {
            // Transition removal is best-effort on an actor being rebuilt.
        }
        if (duration <= 0) {
            this._panel.set_position(position.x, position.y);
            this._panel.set_opacity(255);
        } else {
            this._panel.ease({
                x: position.x,
                y: position.y,
                opacity: 255,
                duration,
                mode: Clutter.AnimationMode.LINEAR,
            });
        }
    }

    _hideAutoHidePanel(immediate = false) {
        if (!this._panel || !this._panelVisibleBounds ||
            !this._panelWorkArea || this._drag || this._panelHovered)
            return;
        
        this._cancelAutoHideTimer();
        this._autoHideVisible = false;
        const preferences = this._controller.getPreferences();
        if (preferences.autoHide && !this._isFullscreen(this._monitorCache) &&
            !this._isLocked() && !this._overviewVisible) {
            this._edge?.show();
        }
        const position = stripVisibilityPosition({
            visibleBounds: this._panelVisibleBounds,
            workAreaBounds: this._panelWorkArea,
            visible: false,
            hiddenPeekWidth: preferences.hiddenStripPeekWidth,
        });
        const duration = immediate
            ? 0
            : stripTransitionDurationMs(preferences);
        try {
            this._panel.remove_all_transitions();
        } catch (e) {
            // Transition removal is best-effort on an actor being rebuilt.
        }
        if (duration <= 0) {
            this._panel.set_position(position.x, position.y);
            this._panel.set_opacity(0);
            this._panel.hide();
        } else {
            this._panel.ease({
                x: position.x,
                opacity: 0,
                duration,
                mode: Clutter.AnimationMode.LINEAR,
                onComplete: () => {
                    if (this._panel && !this._autoHideVisible)
                        this._panel.hide();
                },
            });
        }
    }

    _onAutoHideEdgeEnter() {
        if (!this._panel || this._isLocked() || this._overviewVisible)
            return Clutter.EVENT_PROPAGATE;
        const monitor = this._monitorCache ?? this._monitor();
        if (this._isFullscreen(monitor))
            return Clutter.EVENT_PROPAGATE;
        this._showAutoHidePanel();
        return Clutter.EVENT_PROPAGATE;
    }

    _onAutoHideEdgeLeave() {
        this._scheduleAutoHideCheck();
        return Clutter.EVENT_PROPAGATE;
    }

    _onPanelEnter() {
        this._panelHovered = true;
        this._cancelAutoHideTimer();
        return Clutter.EVENT_PROPAGATE;
    }

    _onPanelLeave() {
        this._panelHovered = false;
        this._scheduleAutoHideCheck();
        this._schedulePileCollapse(this._fannedCard);
        return Clutter.EVENT_PROPAGATE;
    }

    _eventCoords(event) {
        try {
            return event.get_coords();
        } catch (e) {
            const [x, y] = global.get_pointer();
            return [x, y];
        }
    }



















    // Passive desktop observation only. Do not install a global capture handler and do
    // not place a transparent actor over DING: right-click, long-press, icons
    // and menus must remain owned by GNOME's native desktop path. A single
    // short left click that starts and ends on blank work area is the only
    // desktop gesture Stage Manager consumes.
    _startAnchorSync() {
        if (!this._started || this._anchorSyncId)
            return;
        this._anchorSyncId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            150,
            () => {
                if (this._started && this._enabled &&
                    !this._drag && !this._dragSettle &&
                    !this._isLocked() && !this._overviewVisible) {
                    this._scanDesktopWindows();
                    this._controller.syncWindowAnchors?.();
                }
                return GLib.SOURCE_CONTINUE;
            },
        );
    }

    _stopAnchorSync() {
        if (!this._anchorSyncId)
            return;
        GLib.source_remove(this._anchorSyncId);
        this._anchorSyncId = 0;
    }

    _scanDesktopWindows() {
        let actors = [];
        try {
            actors = global.get_window_actors?.() ?? [];
        } catch (e) {
            return;
        }
        for (const actor of actors) {
            const win = actor?.meta_window ?? actor?.get_meta_window?.() ?? null;
            if (win)
                this._watchDesktopWindow(win);
        }
    }

    _watchDesktopWindow(win) {
        if (!win || !this._isDesktopWindow(win))
            return;
        if (this._desktopWindowSignals.has(win))
            return;
        try {
            const userTimeId = win.connect(
                'notify::user-time',
                () => this._onDesktopWindowUserTime(win),
            );
            const unmanagedId = win.connect('unmanaged', () => {
                this._unwatchDesktopWindow(win);
            });
            this._desktopWindowSignals.set(win, {userTimeId, unmanagedId});
        } catch (e) {
            // DING's desktop window may disappear during session shutdown.
        }
    }

    _unwatchDesktopWindow(win) {
        const entry = this._desktopWindowSignals.get(win);
        if (!entry)
            return;
        this._desktopWindowSignals.delete(win);
        try {
            win.disconnect(entry.userTimeId);
        } catch (e) {
            // Window is already gone.
        }
        try {
            win.disconnect(entry.unmanagedId);
        } catch (e) {
            // Window is already gone.
        }
    }

    _clearDesktopWindows() {
        for (const win of [...this._desktopWindowSignals.keys()])
            this._unwatchDesktopWindow(win);
        this._desktopWindowSignals.clear();
    }

    // Passive observation of the real DING desktop window. Mutter updates
    // Meta.Window:user-time synchronously for every button press/touch begin
    // on that window, while the actual ClutterEvent is still the current
    // event. This sees fast touch taps that a BUTTON1_MASK poll misses,
    // without installing an overlay or consuming/stopping the event.
    _onDesktopWindowUserTime(win) {
        if (!this._started || !this._enabled || this._isLocked() ||
            this._overviewVisible || this._drag || this._dragSettle)
            return;
        if (this._desktopPress || this._desktopPointerWasDown)
            return;
        let event = null;
        try {
            event = Clutter.get_current_event?.() ?? null;
        } catch (e) {
            event = null;
        }
        if (!event)
            return;
        const type = event.type?.();
        if (type !== Clutter.EventType.BUTTON_PRESS)
            return;
        if ((event.get_button?.() ?? 0) !== 1)
            return;
        const [x, y] = this._eventCoords(event);
        if (!Number.isFinite(x) || !Number.isFinite(y))
            return;
        const blank = this._isDesktopBlankAt(x, y);
        console.error(`LH_STAGE_DESKTOP_PRESS win=${win.get_id?.()} x=${Math.round(x)} y=${Math.round(y)} blank=${blank ? 1 : 0}`);
        if (!blank)
            return;
        const now = GLib.get_monotonic_time();
        this._desktopPress = {x, y, startedAt: now, fromDesktopWindow: true};
        this._desktopPointerWasDown = true;
    }

    _startDesktopInputMonitor() {
        if (!this._started || this._desktopPollId)
            return;
        this._desktopPointerWasDown = false;
        this._desktopPress = null;
        this._desktopPollId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            16,
            () => {
                this._pollDesktopPointer();
                return GLib.SOURCE_CONTINUE;
            },
        );
    }

    _stopDesktopInputMonitor() {
        if (this._desktopPollId) {
            GLib.source_remove(this._desktopPollId);
            this._desktopPollId = 0;
        }
        this._desktopPointerWasDown = false;
        this._desktopPress = null;
    }

    _pollDesktopPointer() {
        // If the DING desktop window was created/replaced after Shell start,
        // the one-shot window scan can miss it; re-scan cheaply so a real
        // blank click never becomes invisible to Stage Manager.
        if (this._started && this._enabled)
            this._scanDesktopWindows();
        if (!this._started || !this._enabled || this._isLocked() ||
            this._overviewVisible || this._drag || this._dragSettle) {
            this._desktopPointerWasDown = false;
            this._desktopPress = null;
            return;
        }
        let x = 0;
        let y = 0;
        let mask = 0;
        try {
            [x, y, mask] = global.get_pointer();
        } catch (e) {
            return;
        }
        const down = (Number(mask) & Clutter.ModifierType.BUTTON1_MASK) !== 0;
        const now = GLib.get_monotonic_time();
        if (down && !this._desktopPointerWasDown) {
            this._desktopPointerWasDown = true;
            this._desktopPress = this._isDesktopBlankAt(x, y)
                ? {x, y, startedAt: now}
                : null;
            return;
        }
        if (this._desktopPointerWasDown && down) {
            const press = this._desktopPress;
            if (press && (now - press.startedAt > 480000 ||
                Math.hypot(x - press.x, y - press.y) >
                    18 * (this._layout?.scale ?? 1)))
                this._desktopPress = null;
            return;
        }
        if (!down && this._desktopPointerWasDown) {
            this._desktopPointerWasDown = false;
            const press = this._desktopPress;
            this._desktopPress = null;
            if (press && now - press.startedAt <= 550000 &&
                Math.hypot(x - press.x, y - press.y) <=
                    18 * (this._layout?.scale ?? 1))
                this._controller.toggleEmptyStage();
        }
    }

    _isShellChromeActor(actor) {
        if (!actor)
            return false;
        try {
            // The wallpaper/background actor is part of window_group, but it
            // is the desktop surface itself, not shell chrome. It must remain
            // eligible for the blank-desktop gesture.
            const background = Main.layoutManager?._backgroundGroup ?? null;
            if (background &&
                (actor === background || background.contains?.(actor)))
                return false;

            // Top bar, Dock, popup menus, overview, our strip and every other
            // Shell chrome actor live in uiGroup. Explicitly catch the top
            // bar and overview dash before the window_group guard below.
            const panelBox = Main.layoutManager?.panelBox ?? null;
            if (panelBox &&
                (actor === panelBox || panelBox.contains?.(actor)))
                return true;
            const dash = Main.overview?.dash ?? Main.overview?._dash ?? null;
            if (dash && (actor === dash || dash.contains?.(actor)))
                return true;

            // Popup menus and other top chrome are Shell UI even though they
            // are not application windows.
            const topWindowGroup = global.top_window_group ?? null;
            if (topWindowGroup &&
                (actor === topWindowGroup || topWindowGroup.contains?.(actor)))
                return true;

            // Application windows and the DING desktop actor are in
            // window_group; let the Meta.Window / desktop-window checks in
            // _isDesktopBlankAt decide whether they are blank.
            const windowGroup = global.window_group ?? null;
            if (windowGroup &&
                (actor === windowGroup || windowGroup.contains?.(actor)))
                return false;

            const uiGroup = Main.layoutManager?.uiGroup ??
                Main.uiGroup ?? null;
            if (!uiGroup)
                return false;
            return actor === uiGroup || Boolean(uiGroup.contains?.(actor));
        } catch (e) {
            return false;
        }
    }

    _actorMetaWindow(actor) {
        let cursor = actor;
        for (let depth = 0; cursor && depth < 8; depth++) {
            let win = null;
            try {
                win = typeof cursor.get_meta_window === 'function'
                    ? cursor.get_meta_window()
                    : (cursor.meta_window ?? null);
            } catch (e) {
                win = null;
            }
            if (win)
                return win;
            cursor = cursor.get_parent?.() ?? null;
        }
        return null;
    }

    _isDesktopWindow(win) {
        if (!win)
            return false;
        try {
            if (typeof win.get_window_type === 'function' &&
                win.get_window_type() === Meta.WindowType.DESKTOP)
                return true;
        } catch (e) {
            // Fall through to DING's titles.
        }
        try {
            const title = String(win.get_title?.() ?? '');
            return title.startsWith('Desktop Icons ') ||
                (title.startsWith('@!') && title.includes('B') &&
                    title.includes('D') && title.includes('H') &&
                    title.includes('F'));
        } catch (e) {
            return false;
        }
    }

    _windowAt(x, y) {
        try {
            const active = global.workspace_manager?.get_active_workspace?.() ?? null;
            const windows = active?.list_windows?.() ?? [];
            const ordered = global.display.sort_windows_by_stacking?.(windows);
            const sorted = [...(Array.isArray(ordered) ? ordered : windows)]
                .reverse();
            const runtime = this._controller?.runtime ?? null;
            for (const win of sorted) {
                if (!win || win.minimized || this._isDesktopWindow(win) ||
                    runtime?._minimizedByEngine?.has?.(win) ||
                    runtime?._userMinimizedByEngine?.has?.(win))
                    continue;
                try {
                    if (typeof win.showing_on_its_workspace === 'function' &&
                        !win.showing_on_its_workspace())
                        continue;
                } catch (e) {
                    // Assume showing.
                }
                const rect = win.get_frame_rect?.() ?? null;
                if (rect && x >= rect.x && x < rect.x + rect.width &&
                    y >= rect.y && y < rect.y + rect.height)
                    return win;
            }
        } catch (e) {
            // No window lookup available.
        }
        return null;
    }

    _desktopIconCount() {
        const now = GLib.get_monotonic_time();
        if (this._desktopIconCountCache &&
            now - this._desktopIconCountCache.at < 1500000)
            return this._desktopIconCountCache.count;
        let count = 2; // DING home + trash defaults.
        try {
            const dir = GLib.get_user_special_dir(
                GLib.UserDirectory.DIRECTORY_DESKTOP) ??
                GLib.build_filenamev([GLib.get_home_dir(), 'Desktop']);
            const enumerator = Gio.File.new_for_path(dir).enumerate_children(
                'standard::name', Gio.FileQueryInfoFlags.NONE, null);
            while (enumerator.next_file(null) !== null)
                count++;
            enumerator.close(null);
        } catch (e) {
            // Use the two built-in icons when no desktop folder exists.
        }
        this._desktopIconCountCache = {at: now, count};
        return count;
    }

    _dingGrid(monitor) {
        try {
            const area = this._workArea(monitor);
            if (!area || area.width <= 0 || area.height <= 0)
                return null;
            let size = 'standard';
            try {
                const settings = new Gio.Settings({
                    schema_id: 'org.gnome.shell.extensions.ding',
                });
                size = settings.get_string('icon-size') || 'standard';
            } catch (e) {
                // DING's schema is optional; the standard size is its default.
            }
            const [desiredWidth, desiredHeight] =
                DING_ICON_SIZE[size] ?? DING_ICON_SIZE.standard;
            const maxColumns = Math.max(1,
                Math.floor(area.width /
                    (desiredWidth + DING_ICON_CELL_GAP)));
            const maxRows = Math.max(1,
                Math.floor(area.height /
                    (desiredHeight + DING_ICON_CELL_GAP)));
            return {
                area,
                maxColumns,
                maxRows,
                elementWidth: Math.max(1, Math.floor(area.width / maxColumns)),
                elementHeight: Math.max(1, Math.floor(area.height / maxRows)),
            };
        } catch (e) {
            return null;
        }
    }

    _dingIconAreaContains(x, y, monitor) {
        const grid = this._dingGrid(monitor);
        if (!grid)
            return false;
        const {area, maxColumns, maxRows, elementWidth, elementHeight} = grid;
        const localX = x - area.x;
        const localY = y - area.y;
        if (localX < 0 || localY < 0 ||
            localX >= maxColumns * elementWidth ||
            localY >= maxRows * elementHeight)
            return false;
        const column = Math.floor(localX / elementWidth);
        const row = Math.floor(localY / elementHeight);
        // DING fills columns top-to-bottom from the configured start corner.
        return column * maxRows + row < this._desktopIconCount();
    }

    _isDesktopBlankAt(x, y) {
        try {
            const monitor = this._monitorCache ?? this._monitor();
            const area = this._workArea(monitor);
            if (!area || x < area.x || x >= area.x + area.width ||
                y < area.y || y >= area.y + area.height)
                return false;
            // Use the real window hit-test. The fixed DING grid rejected
            // clicks on blank space near the edges and was not a true hit test.
            // A real managed window under the pointer always wins. DING's
            // full-work-area desktop window is not a managed window.
            if (this._windowAt(x, y))
                return false;
            const actor = global.stage.get_actor_at_pos(
                Clutter.PickMode.ALL, x, y);
            const metaWindow = this._actorMetaWindow(actor);
            // Top bar, Dock, menus, our strip and the overview are shell
            // chrome. They must never be treated as desktop blank area.
            if (!metaWindow && this._isShellChromeActor(actor))
                return false;
            if (metaWindow && !this._isDesktopWindow(metaWindow))
                return false;
            // If the pick landed on a DING icon child, it is not blank. Walk
            // only the picked actor's ancestor chain; the DING desktop actor
            // itself is the transparent work-area surface.
            if (actor && metaWindow && this._isDesktopWindow(metaWindow)) {
                const desktopActor = metaWindow.get_compositor_private?.() ?? null;
                let cursor = actor;
                while (cursor && cursor !== desktopActor) {
                    if (cursor.reactive)
                        return false;
                    cursor = cursor.get_parent?.() ?? null;
                }
            }
            // No managed window and no shell chrome: accept blank work area.
            return true;
        } catch (e) {
            return false;
        }
    }

    _setOrientation(box, vertical) {
        // GNOME 46 exposes the older vertical property; newer shells use
        // ClutterOrientation on St.BoxLayout.
        if ('orientation' in St.BoxLayout.prototype)
            box.orientation = vertical
                ? Clutter.Orientation.VERTICAL
                : Clutter.Orientation.HORIZONTAL;
        else
            box.vertical = vertical;
    }

    _buildPanel(layout, workArea, panelHeight, preferences) {
        this._destroyPanel();
        const scale = layout.scale;
        const panelWidth = Math.max(1, Math.round(layout.panelWidth));
        // ARC mode uses the full work area height; cards are positioned on a
        // curved strip and scrolled by changing _arcOffset, not by a ScrollView.
        const height = Math.max(1, Math.round(workArea.height));
        const inset = Math.max(0, Math.round(PANEL_INSET * scale));
        const panelX = Math.round(workArea.x + inset);
        const panelY = Math.round(workArea.y);
        const cornerRadius = Math.max(
            14,
            Math.round((Number(preferences.stripCornerRadius) || 16) * 1.35 * scale),
        );
        const visibleBounds = {
            x: panelX,
            y: panelY,
            width: panelWidth,
            height,
        };
        const workAreaBounds = {
            x: Number(workArea.x) || 0,
            y: Number(workArea.y) || 0,
            width: Number(workArea.width) || 0,
            height: Number(workArea.height) || 0,
        };
        const autoHide = Boolean(preferences.autoHide);
        const initiallyVisible = !this._overviewVisible &&
            (!autoHide || this._autoHideVisible);
        const visiblePosition = stripVisibilityPosition({
            visibleBounds,
            workAreaBounds,
            visible: true,
        });
        const hiddenPosition = stripVisibilityPosition({
            visibleBounds,
            workAreaBounds,
            visible: false,
            hiddenPeekWidth: preferences.hiddenStripPeekWidth,
        });
        this._panelVisibleBounds = visibleBounds;
        this._panelWorkArea = workAreaBounds;
        this._panelVisibleX = visiblePosition.x;
        this._panelHiddenX = hiddenPosition.x;
        this._panelBounds = {...visibleBounds};

        this._panel = new St.Widget({
            reactive: autoHide,
            track_hover: autoHide,
            style_class: 'linuxhub-stage-strip',
            clip_to_allocation: false,
            style: `border-radius: ${cornerRadius}px;`,
        });
        this._panel.set_size(panelWidth, height);
        this._panel.set_position(
            initiallyVisible ? visiblePosition.x : hiddenPosition.x,
            visiblePosition.y,
        );
        this._panel.set_opacity(initiallyVisible ? 255 : 0);
        if (!initiallyVisible)
            this._panel.hide();
        Main.layoutManager.addChrome(this._panel, {
            trackFullscreen: false,
            affectsStruts: false,
        });

        // All cards are absolute-positioned children of this overlay. The
        // previous vertical BoxLayout forced a single list column and was the
        // main reason the strip did not match the ARC reference.
        this._arcLayer = new St.Widget({
            reactive: true,
            clip_to_allocation: false,
        });
        this._arcLayer.set_size(panelWidth, height);
        this._arcLayer.set_position(0, 0);
        this._panel.add_child(this._arcLayer);
        this._stageBox = this._arcLayer;
        this._box = this._arcLayer;
        this._scroll = null;

        this._panel.connect('enter-event', () => this._onPanelEnter());
        this._panel.connect('leave-event', () => this._onPanelLeave());
        this._arcLayer.connect('enter-event', () => this._onPanelEnter());
        this._arcLayer.connect('leave-event', () => this._onPanelLeave());
        this._panel.connect('scroll-event', (_actor, event) => {
            return this._onScrollEvent(event);
        });
        this._arcLayer.connect('scroll-event', (_actor, event) => {
            return this._onScrollEvent(event);
        });

        if (autoHide)
            this._buildAutoHideEdge(workAreaBounds, layout, preferences);
    }

    _buildAutoHideEdge(workArea, layout, preferences) {
        const edgeWidth = Math.max(
            1,
            Math.round(autoHideEdgeWidth(preferences, layout.scale)),
        );
        this._edge = new St.Widget({
            reactive: true,
            style: 'background-color: transparent;',
        });
        this._edge.set_size(edgeWidth, Math.max(1, Math.round(workArea.height)));
        this._edge.set_position(workArea.x, workArea.y);
        if (this._autoHideVisible)
            this._edge.hide();
        Main.layoutManager.addChrome(this._edge, {
            trackFullscreen: false,
            affectsStruts: false,
        });
        this._edge.connect('enter-event', () => this._onAutoHideEdgeEnter());
        this._edge.connect('leave-event', () => this._onAutoHideEdgeLeave());
    }

    _destroyPanel() {
        
        
        
        this._cancelAutoHideTimer();
        this._clearCards();
        if (this._edge) {
            const edge = this._edge;
            try {
                Main.layoutManager.removeChrome(edge);
            } catch (e) {
                // The chrome may already be detached during Shell shutdown.
            }
            edge.destroy();
            this._edge = null;
        }
        if (this._panel) {
            const panel = this._panel;
            disposeCloneTree(panel);
            try {
                Main.layoutManager.removeChrome(panel);
            } catch (e) {
                // The chrome may already be detached during Shell shutdown.
            }
            panel.destroy();
        }
        this._panel = null;
        this._panelKey = null;
        this._panelBounds = null;
        this._panelVisibleBounds = null;
        this._panelWorkArea = null;
        this._scroll = null;
        this._arcLayer = null;
        this._arcGeometry = null;
        this._box = null;
        this._stageBox = null;
        this._minimizedTop = null;
        this._minimizedBottom = null;
        this._panelHovered = false;
        this._hoveredStageIndex = -1;
        this._minimizedCards.length = 0;
    }

    _clearCards() {
        this._cancelDrag();
        
        
        this._cancelPileTimers();
        this._fannedCard = null;
        const allCards = [...new Set([...this._cards, ...this._minimizedCards])];
        this._cards.length = 0;
        this._minimizedCards.length = 0;
        this._hoveredStageIndex = -1;
        // Detach tracking before destroying actors: removing a hovered child
        // emits notify::hover while its siblings are already disposed.
        for (const card of allCards)
            disposeCloneTree(card);
        for (const card of allCards) {
            try {
                if (card?.get_parent?.())
                    card.get_parent().remove_child(card);
                card.destroy();
            } catch (e) {
                // Already disposed during a previous teardown.
            }
        }
    }

    _rebuild() {
        if (!this._started || !this._enabled)
            return;
        if (this._dragSettle) {
            this._rebuildDeferred = true;
            return;
        }

        
        
        this._cancelDrag();
        const previousSnapshot = this._snapshot;
        const snapshot = this._controller.getSnapshot();
        const preferences = this._controller.getPreferences();
        const monitor = this._monitor();
        const workArea = this._workArea(monitor);
        const layout = resolveStripLayout(workArea, preferences);
        this._monitorCache = monitor;
        this._stripPerspective = resolveStripPerspective(
            monitor.width, monitor.height, preferences);

        this._snapshot = snapshot;
        this._layout = layout;
        // Cache a full-opacity still for the visible Stage while it is still
        // on screen. Opening another app can minimize this window from inside
        // a focus signal before the minimize-time paint is available; this
        // prewarmed still keeps the strip preview as real window content
        // instead of falling back to a second app icon.
        this._prewarmCurrentStageSnapshots(snapshot);
        // The uniform Apple-style strip is not a scroll carousel; its whole
        // output is one centered vertical group. Keep the legacy field at 0
        // for callers but never let wheel/momentum shift it off center.
        this._arcOffset = 0;

        // Apple's strip contains only the *other* recent window groups. The
        // current Stage is the desktop itself and must not be duplicated as a
        // card; an intentional empty Stage is not a recent group either.
        const stripStages = Array.isArray(snapshot.stripStages)
            ? snapshot.stripStages
            : (snapshot.stages ?? []).filter(stage =>
                !stage.isCurrent && !stage.empty);
        const minimized = snapshot.minimizedWindows ?? [];
        if (!snapshot.enabled ||
            (stripStages.length === 0 && minimized.length === 0) ||
            this._isFullscreen(monitor) ||
            this._isLocked()) {
            this._destroyPanel();
            this._controller.syncWindowAnchors?.();
            return;
        }

        const minimizedTop = minimized.filter(record =>
            record.placement === 'strip');
        const minimizedBottom = minimized.filter(record =>
            record.placement === 'strip-bottom');
        const totalCards = stripStages.length + minimizedTop.length +
            minimizedBottom.length;
        // ARC occupies the whole work-area height; no ScrollView clipping.
        const panelHeight = workArea.height;
        const panelKey = [
            monitor.index,
            workArea.x,
            workArea.y,
            workArea.width,
            workArea.height,
            Math.round(layout.panelWidth),
            Math.round(panelHeight),
            minimizedTop.length,
            minimizedBottom.length,
            preferences.autoHide ? 'auto' : 'fixed',
        ].join(':');
        const wasPanelBuilt = !this._panel || this._panelKey !== panelKey;
        const stageSignature = [
            snapshot.currentStageID ?? '',
            snapshot.minimizationPlacement ?? 'strip',
            ...stripStages.map(stage => [
                stage.id,
                stage.windowIDs.join(','),
                stage.keepEmpty ? '1' : '0',
                stage.isCurrent ? '1' : '0',
            ].join(':')),
            ...(snapshot.minimizedWindows ?? []).map(record =>
                `${record.id}:${record.placement}:${record.stageID}`),
        ].join('|');
        const minimizedSignature = (snapshot.minimizedWindows ?? [])
            .map(record => `${record.id}:${record.placement}:${record.stageID}`)
            .join('|');
        const previousMinimizedSignature = (previousSnapshot?.minimizedWindows ?? [])
            .map(record => `${record.id}:${record.placement}:${record.stageID}`)
            .join('|');
        const animateMinimized = wasPanelBuilt ||
            previousMinimizedSignature !== minimizedSignature;
        const stripSnapshot = {...snapshot, stages: stripStages};
        const previousStripSnapshot = previousSnapshot
            ? {
                ...previousSnapshot,
                stages: Array.isArray(previousSnapshot.stripStages)
                    ? previousSnapshot.stripStages
                    : (previousSnapshot.stages ?? []).filter(stage =>
                        !stage.isCurrent && !stage.empty),
            }
            : null;
        const cardTransition = resolveStageCardTransitions(
            previousStripSnapshot,
            stripSnapshot,
            {
                layout,
                preferences,
                panelRebuilt: wasPanelBuilt,
            },
        );

        if (wasPanelBuilt)
            this._buildPanel(layout, workArea, panelHeight, preferences);
        this._panelKey = panelKey;

        this._clearCards();
        // Same order as ARC mode: minimized-top shelf, recent stages, then
        // minimized-bottom shelf. Every card lives in one arc list so hover,
        // scroll and positioning use a single index space.
        for (const record of minimizedTop) {
            const cardIndex = this._cards.length;
            const card = this._buildMinimizedCard(
                record, layout, preferences, cardIndex);
            if (!card)
                continue;
            this._arcLayer.add_child(card);
            this._cards.push(card);
            this._minimizedCards.push(card);
        }

        stripStages.forEach((stage, index) => {
            const cardIndex = this._cards.length;
            const card = this._buildCard(
                stage, cardIndex, layout, preferences);
            if (!card)
                return;
            this._arcLayer.add_child(card);
            this._cards.push(card);
            void index;
        });

        for (const record of minimizedBottom) {
            const cardIndex = this._cards.length;
            const card = this._buildMinimizedCard(
                record, layout, preferences, cardIndex);
            if (!card)
                continue;
            this._arcLayer.add_child(card);
            this._cards.push(card);
            this._minimizedCards.push(card);
        }

        this._stageSignature = stageSignature;
        this._applyArcLayout();
        this._animateBuiltCards(cardTransition, animateMinimized);

        if (this._panel)
            this._syncAutoHideVisibility(!preferences.autoHide);
        this._controller.syncWindowAnchors?.();
    }

    _applyArcLayout() {
        if (!this._arcLayer || !this._layout || !this._panelVisibleBounds)
            return;
        if (this._cards.length === 0)
            return;
        const preferences = this._controller.getPreferences();
        const first = this._cards[0];
        const metrics = first?._stageMetrics ?? resolveStageCardMetrics(
            this._layout.itemWidth,
            this._layout.itemHeight,
            this._layout.scale,
            preferences,
        );
        const geometry = resolveArcStripGeometry(
            {
                width: this._panelVisibleBounds.width,
                height: this._panelVisibleBounds.height,
            },
            metrics.width,
            metrics.height,
            this._layout.scale,
        );
        this._arcGeometry = geometry;
        this._cards.forEach((card, index) => {
            if (!card)
                return;
            const cardMetrics = card._stageMetrics ?? metrics;
            const cardGeometry = {...geometry,
                cardWidth: cardMetrics.width,
                cardHeight: cardMetrics.height};
            const layout = resolveArcCardLayout(
                index, 0, {...cardGeometry, count: this._cards.length});
            if (!layout.visible) {
                card.hide();
                card._arcScale = 0;
                card._arcOpacity = 0;
                return;
            }
            card.show();
            card._arcScale = layout.scale;
            card._arcOpacity = layout.opacity;
            card._arcLayout = layout;
            card.set_position(layout.x, layout.y);
            // This is a per-frame layout pass. It must not start a new ease
            // for every physics tick; hover easing is owned by _onCardHover.
            this._applyCardMotion(card, index, false);
        });
        if (this._fannedCard?.get_parent?.())
            this._arcLayer.set_child_above_sibling?.(this._fannedCard, null);
    }

    _buildCard(stage, index, layout, preferences, options = {}) {
        const metrics = resolveStageCardMetrics(
            layout.itemWidth,
            layout.itemHeight,
            layout.scale,
            preferences,
        );
        const styleClasses = ['linuxhub-stage-card'];
        if (stage.isCurrent)
            styleClasses.push('linuxhub-stage-card-current');
        if (stage.empty)
            styleClasses.push('linuxhub-stage-card-empty');
        if (options.minimized)
            styleClasses.push('linuxhub-stage-card-minimized');

        const card = new St.Widget({
            reactive: true,
            track_hover: true,
            style_class: styleClasses.join(' '),
        });
        card.set_size(metrics.width, metrics.height);
        card.set_pivot_point(0.5, 0.5);
        card._stageMetrics = metrics;
        card._stageID = stage.id;
        card._stageIndex = index;
        card._pileExpanded = false;

        const preview = new St.Widget({
            reactive: false,
            clip_to_allocation: false,
            style_class: 'linuxhub-stage-preview-pile',
        });
        preview.set_size(metrics.gridWidth, metrics.gridHeight);
        preview.set_position(metrics.thumbX, metrics.thumbY);
        preview.set_pivot_point(0.5, 0.5);
        card.add_child(preview);
        card._stagePreview = preview;

        const maximum = Math.max(
            1,
            Math.trunc(preferences.leftStripPileMaximumWindowCount || 3),
        );
        const windows = (stage.windows ?? []).slice(0, maximum);
        const layers = resolvePileStackLayout(
            {width: metrics.gridWidth, height: metrics.gridHeight},
            windows.length,
            preferences,
            false,
        );
        const entries = [];
        if (layers.length === 0) {
            const empty = new St.Widget({
                reactive: false,
                style_class: 'linuxhub-stage-thumb-empty',
            });
            empty.set_size(metrics.gridWidth, metrics.gridHeight);
            preview.add_child(empty);
        } else {
            windows.forEach((record, windowIndex) => {
                const layer = layers[windowIndex];
                const fitted = this._windowFittedSize(record, metrics);
                const tile = this._buildPreviewLayer(
                    record, fitted.width, fitted.height);
                tile.set_pivot_point(0.5, 0.5);
                tile.set_position(layer.x, layer.y);
                tile.rotation_angle_z = Number(layer.rotationZ) || 0;
                entries.push({
                    index: windowIndex,
                    record,
                    tile,
                    width: fitted.width,
                    height: fitted.height,
                    stackX: layer.x,
                    stackY: layer.y,
                    stackRotation: Number(layer.rotationZ) || 0,
                    fanX: 0,
                    fanY: 0,
                    fanRotation: 0,
                });
            });
            // window 0 is the front paper: add it last so it paints on top.
            for (let i = entries.length - 1; i >= 0; i--)
                preview.add_child(entries[i].tile);
        }
        // In the hover fan each exposed paper is its own selectable window.
        // Returning STOP on a fanned press prevents the parent card from
        // starting a drag, while a collapsed press propagates as before.
        for (const entry of entries) {
            const tile = entry.tile;
            if (!tile)
                continue;
            tile.reactive = entries.length > 1;
            tile.track_hover = false;
            if (entries.length < 2)
                continue;
            tile.connect('button-press-event', (_actor, event) => {
                if (event.get_button?.() !== 1 || !card._pileExpanded ||
                    this._drag || this._dragSettle) {
                    return Clutter.EVENT_PROPAGATE;
                }
                const windowID = entry.record?.id ??
                    entry.record?.windowID ?? null;
                if (windowID === null)
                    return Clutter.EVENT_PROPAGATE;
                this._cancelPileTimers();
                        // switchToStage expects a Meta.Window, not a string id.
                const focusWindow = this._controller.getWindow(windowID) ?? null;
                this._controller.switchToStage(stage.id, focusWindow);
                return Clutter.EVENT_STOP;
            });
        }
        card._stageTiles = entries;
        card._stageIcons = this._buildStageIcons(
            card, entries, metrics, stage, options);

        this._wireCardEvents(card, stage, index, options);
        return card;
    }

    _buildMinimizedCard(record, layout, preferences, index = 0) {
        if (!record?.id)
            return null;
        const placement = record.placement === 'strip-bottom'
            ? 'strip-bottom'
            : 'strip';
        // Apple's minimized-to-strip window is just another strip item, so it
        // uses the exact same card, pile preview and app icon as a Stage.
        const stage = {
            id: `minimized:${record.id}`,
            windowIDs: [record.id],
            windows: [record],
            empty: false,
            isCurrent: false,
            minimizedWindowID: record.id,
        };
        const card = this._buildCard(stage, index, layout, preferences, {
            minimized: true,
            minimizedWindowID: record.id,
        });
        if (!card)
            return null;
        card._windowID = record.id;
        card._minimizedPlacement = placement;
        return card;
    }

    _scaledDuration(baseMs) {
        if (!this._animationsEnabled())
            return 0;
        const preferences = this._controller.getPreferences();
        const speed = clamp(
            Number(preferences.animationSpeed) || 1.0,
            0.1,
            4.0,
        );
        return Math.max(1, Math.round(baseMs / speed));
    }

    _applyCardMotion(card, index, animate = true) {
        if (!card || !card.get_parent?.())
            return;
        const preferences = this._controller.getPreferences();
        const baseScale = Number.isFinite(card._arcScale)
            ? card._arcScale
            : 1.0;
        const baseOpacity = Number.isFinite(card._arcOpacity)
            ? card._arcOpacity
            : 255;
        // ARC Mode uses a uniform scale only. The old Y-axis tilt flattened
        // the app icon and made resting cards look compressed; arc position and
        // the internal paper fan carry the depth instead.
        const motion = resolveCardHoverMotion(
            index,
            this._hoveredStageIndex,
            preferences,
            baseScale,
            0.0,
        );
        const opacity = Math.max(
            0,
            Math.min(255, Math.round(baseOpacity * motion.opacity / 255)),
        );
        card.set_pivot_point(0.5, 0.5);
        const duration = this._scaledDuration(HOVER_DURATION_MS);
        if (!animate || duration <= 0) {
            card.set_scale(motion.scale, motion.scale);
            card.set_opacity(opacity);
            return;
        }
        card.ease({
            scale_x: motion.scale,
            scale_y: motion.scale,
            opacity,
            duration,
            mode: Clutter.AnimationMode.EASE_OUT_CUBIC,
        });
    }

    _applyPileLayout(card, expanded, animate = true) {
        if (!card || !Array.isArray(card._stageTiles) ||
            card._stageTiles.length === 0) {
            return;
        }
        const entries = card._stageTiles;
        const metrics = card._stageMetrics;
        const preferences = this._controller.getPreferences();
        const layers = resolvePileStackLayout(
            {width: metrics.gridWidth, height: metrics.gridHeight},
            entries.length,
            preferences,
            Boolean(expanded),
        );
        if (layers.length === 0)
            return;

        const duration = this._scaledDuration(
            expanded
                ? ARC_STRIP_GEOMETRY.fanDurationMs
                : ARC_STRIP_GEOMETRY.stackDurationMs,
        );
        const stagger = this._scaledDuration(
            expanded
                ? ARC_STRIP_GEOMETRY.fanStaggerMs
                : ARC_STRIP_GEOMETRY.stackStaggerMs,
        );
        const icons = card._stageIcons ?? [];

        entries.forEach((entry, index) => {
            const layer = layers[Math.min(index, layers.length - 1)];
            const targetX = expanded ? layer.x : entry.stackX;
            const targetY = expanded ? layer.y : entry.stackY;
            const targetRotation = expanded ? 0.0 : entry.stackRotation;
            const icon = icons.find(candidate => candidate.entry === entry) ?? null;
            const iconX = expanded ? icon?.fanX : icon?.stackX;
            const iconY = expanded ? icon?.fanY : icon?.stackY;
            const delay = index * stagger;

            if (animate && duration > 0) {
                try {
                    entry.tile.ease({
                        x: targetX,
                        y: targetY,
                        rotation_angle_z: targetRotation,
                        duration,
                        delay,
                        mode: Clutter.AnimationMode.EASE_OUT_CUBIC,
                    });
                    if (icon) {
                        icon.actor.ease({
                            x: iconX,
                            y: iconY,
                            duration,
                            delay,
                            mode: Clutter.AnimationMode.EASE_OUT_CUBIC,
                        });
                    }
                    return;
                } catch (e) {
                    // Actor was rebuilt while the fan transition was pending.
                }
            }
            entry.tile.set_position(targetX, targetY);
            entry.tile.rotation_angle_z = targetRotation;
            if (icon)
                icon.actor.set_position(iconX, iconY);
        });

        card._pileExpanded = Boolean(expanded);
        if (expanded) {
            this._fannedCard = card;
        } else if (this._fannedCard === card) {
            this._fannedCard = null;
        }
    }

    _pointerInsideFannedCard(card) {
        if (!card?.get_parent?.() || !card._pileExpanded ||
            !Array.isArray(card._stageTiles) || card._stageTiles.length < 2) {
            return false;
        }
        let x = 0;
        let y = 0;
        let width = 0;
        let height = 0;
        try {
            [x, y] = card.get_transformed_position();
            [width, height] = card.get_transformed_size();
        } catch (e) {
            return false;
        }
        const metrics = card._stageMetrics;
        const scale = Number.isFinite(card._arcScale) ? card._arcScale : 1.0;
        const step = Math.max(1, Math.round(
            metrics.gridHeight * ARC_STRIP_GEOMETRY.fanStepRatio));
        const extra = (card._stageTiles.length - 1) * step * scale;
        const [pointerX, pointerY] = global.get_pointer();
        return pointerX >= x - 16 && pointerX <= x + width + 16 &&
            pointerY >= y - 16 && pointerY <= y + height + extra + 16;
    }

    _schedulePileFan(card, index) {
        this._cancelPileTimers();
        if (!card || !card.get_parent?.() ||
            (card._stageTiles?.length ?? 0) < 2 || card._pileExpanded) {
            return;
        }
        this._fanTimerId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            ARC_STRIP_GEOMETRY.hoverFanDelayMs,
            () => {
                this._fanTimerId = 0;
                if (card.get_parent?.() && card.hover && !this._drag &&
                    !this._dragSettle && this._hoveredStageIndex === index) {
                    this._applyPileLayout(card, true, true);
                }
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _schedulePileCollapse(card) {
        if (this._fanCollapseTimerId) {
            GLib.source_remove(this._fanCollapseTimerId);
            this._fanCollapseTimerId = 0;
        }
        if (!card || !card._pileExpanded)
            return;
        this._fanCollapseTimerId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            ARC_STRIP_GEOMETRY.fanHoldMs,
            () => {
                this._fanCollapseTimerId = 0;
                if (!card.get_parent?.() || !card._pileExpanded)
                    return GLib.SOURCE_REMOVE;
                if (this._drag || this._dragSettle || card.hover ||
                    this._pointerInsideFannedCard(card)) {
                    if (!this._drag && !this._dragSettle)
                        this._schedulePileCollapse(card);
                    return GLib.SOURCE_REMOVE;
                }
                this._applyPileLayout(card, false, true);
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _collapsePile(card, animate = true) {
        if (!card)
            return;
        this._cancelPileTimers();
        if (card._pileExpanded)
            this._applyPileLayout(card, false, animate);
    }

    _animateBuiltCards(transition, animateMinimized = false) {
        const preferences = this._controller.getPreferences();
        const transitionDuration = this._scaledDuration(
            Math.max(
                1,
                Number(transition?.durationMs) ||
                    stripTransitionDurationMs(preferences),
            ),
        );
        this._cards.forEach((card, index) => {
            if (!card)
                return;
            const plan = transition?.cards?.[index] ?? null;
            const baseScale = Number.isFinite(card._arcScale)
                ? card._arcScale
                : 1.0;
            const baseOpacity = Number.isFinite(card._arcOpacity)
                ? card._arcOpacity
                : 255;
            const motion = resolveCardHoverMotion(
                index,
                this._hoveredStageIndex,
                preferences,
                baseScale,
                0.0,
            );
            const targetScale = motion.scale;
            const targetOpacity = baseOpacity;
            card.set_pivot_point(0.5, 0.5);
            if (!plan?.shouldAnimate || transitionDuration <= 0) {
                card.translation_y = 0;
                this._applyCardMotion(card, index, false);
                return;
            }
            // Apple's reverse document proves the 0.2s linear transition.
            // Keep the ARC destination (position and scale) and only animate
            // the delta from the previous snapshot, never reset to scale 1.
            card.set_opacity(0);
            card.set_scale(targetScale * 0.94, targetScale * 0.94);
            card.translation_y = Number(plan.fromTranslationY) || 0;
            card.ease({
                opacity: targetOpacity,
                scale_x: targetScale,
                scale_y: targetScale,
                translation_y: 0,
                duration: transitionDuration,
                mode: Clutter.AnimationMode.LINEAR,
            });
        });
        if (animateMinimized) {
            for (const card of this._minimizedCards) {
                if (!card || !card._arcOpacity)
                    continue;
                card.opacity = card._arcOpacity;
            }
        }
    }

    _windowSourceInfo(record) {
        const windowID = record?.id ?? record?.windowID ?? null;
        const win = windowID !== null
            ? this._controller.getWindow(windowID)
            : null;
        let actor = null;
        let sourceWidth = 0;
        let sourceHeight = 0;
        if (win) {
            try {
                const rect = win.get_frame_rect?.();
                if (rect) {
                    sourceWidth = Number(rect.width) || 0;
                    sourceHeight = Number(rect.height) || 0;
                }
            } catch (e) {
                sourceWidth = 0;
                sourceHeight = 0;
            }
            actor = win.get_compositor_private?.() ?? null;
            if ((sourceWidth <= 0 || sourceHeight <= 0) && actor) {
                try {
                    [sourceWidth, sourceHeight] = actor.get_size();
                } catch (e) {
                    sourceWidth = 0;
                    sourceHeight = 0;
                }
            }
        }
        const snapshot = windowID !== null
            ? this._snapshots.get(String(windowID))
            : null;
        if ((sourceWidth <= 0 || sourceHeight <= 0) && snapshot) {
            sourceWidth = Number(snapshot.width) || 0;
            sourceHeight = Number(snapshot.height) || 0;
        }
        return {windowID, win, actor, snapshot, sourceWidth, sourceHeight};
    }

    _windowFittedSize(record, metrics) {
        const info = this._windowSourceInfo(record);
        if (info.sourceWidth <= 0 || info.sourceHeight <= 0) {
            return {
                ...info,
                width: metrics.gridWidth,
                height: metrics.gridHeight,
            };
        }
        // ARC uses the whole window, not a cropped cover tile. Fit its real
        // frame into the 158x89 grid and let the tile shrink to that exact
        // aspect ratio; this removes the letterbox/black edge the old clone
        // layer left around every thumbnail.
        const scale = Math.min(
            metrics.gridWidth / info.sourceWidth,
            metrics.gridHeight / info.sourceHeight,
        );
        return {
            ...info,
            width: Math.max(1, Math.round(info.sourceWidth * scale)),
            height: Math.max(1, Math.round(info.sourceHeight * scale)),
        };
    }

    _buildPreviewLayer(record, width, height) {
        const tile = new St.Widget({
            reactive: false,
            clip_to_allocation: true,
            style_class: 'linuxhub-stage-thumb',
            style: `border-radius: ${Math.max(8, Math.round(width * 0.06))}px;`,
        });
        tile.set_size(width, height);

        const info = this._windowSourceInfo(record);
        // Stage Manager keeps every window mapped for live previews. A mapped
        // actor is always cloned directly, including fake-minimized windows;
        // only a genuinely unmapped actor falls back to the validated still.
        const canClone = info.actor &&
            info.win &&
            info.actor.mapped === true &&
            info.sourceWidth > 0 && info.sourceHeight > 0;
        if (canClone) {
            const clone = new Clutter.Clone({
                source: info.actor,
                reactive: false,
            });
            clone.set_size(width, height);
            clone.set_position(0, 0);
            tile.add_child(clone);
            return tile;
        }
        if (info.snapshot?.content) {
            const still = new Clutter.Actor({
                reactive: false,
                content: info.snapshot.content,
            });
            still.set_size(width, height);
            still.set_position(0, 0);
            tile.add_child(still);
            return tile;
        }

        this._addIconFallback(
            tile, info.win, record, width, height);
        return tile;
    }

    _prewarmCurrentStageSnapshots(snapshot) {
        const stages = Array.isArray(snapshot?.stages) ? snapshot.stages : [];
        for (const stage of stages) {
            for (const record of stage.windows ?? []) {
                if (!record)
                    continue;
                const id = record.id !== undefined && record.id !== null
                    ? String(record.id)
                    : '';
                if (!id || this._snapshots.has(id) ||
                    this._snapshotCaptures.has(id))
                    continue;
                const win = this._controller.getWindow(id);
                if (!win)
                    continue;
                const actor = win.get_compositor_private?.() ?? null;
                if (actor?.mapped !== true)
                    continue;
                this._captureSnapshot(win, false);
            }
        }
    }

    _isWindowStableVisible(win, actor) {
        if (!win || !actor || actor.mapped !== true)
            return false;
        const id = String(win.get_id?.() ?? '');
        if (!id)
            return false;
        const blockedUntil = this._snapshotBlockedUntil.get(id) ?? 0;
        if (blockedUntil) {
            if (GLib.get_monotonic_time() < blockedUntil)
                return false;
            this._snapshotBlockedUntil.delete(id);
        }
        return true;
    }

    _watchSnapshotActor(win, actor) {
        const existing = this._snapshotActorSignals.get(win);
        if (existing?.actor === actor)
            return;
        if (existing)
            this._disconnectSnapshotActorSignal(win);
        if (!actor?.connect)
            return;
        try {
            const id = actor.connect('damaged', () => {
                if (this._started && this._enabled &&
                    this._isWindowStableVisible(win, actor))
                    this._scheduleSnapshotRefresh(win, 180);
            });
            this._snapshotActorSignals.set(win, {actor, id});
        } catch (e) {
            // A destroyed actor cannot be watched; keep the existing still.
        }
    }

    _disconnectSnapshotActorSignal(win) {
        const entry = this._snapshotActorSignals.get(win);
        if (!entry)
            return;
        this._snapshotActorSignals.delete(win);
        try {
            entry.actor.disconnect(entry.id);
        } catch (e) {
            // Actor is already disposed.
        }
    }

    _disconnectSnapshotActorSignals() {
        for (const win of [...this._snapshotActorSignals.keys()])
            this._disconnectSnapshotActorSignal(win);
    }

    _cancelSnapshotRefreshFor(win) {
        const timerId = this._snapshotRefreshTimers.get(win) ?? 0;
        if (timerId) {
            GLib.source_remove(timerId);
            this._snapshotRefreshTimers.delete(win);
        }
    }

    _forgetSnapshotWindow(win) {
        const id = String(win?.get_id?.() ?? '');
        if (id) {
            this._snapshotCaptures.delete(id);
            this._snapshots.delete(id);
            this._snapshotBlockedUntil.delete(id);
        }
        this._cancelSnapshotRefreshFor(win);
        this._disconnectSnapshotActorSignal(win);
    }

    _scheduleSnapshotRefresh(win, delay = 80) {
        if (!this._started || !this._enabled || !win)
            return;
        this._cancelSnapshotRefreshFor(win);
        const ms = Math.max(1, Math.round(delay));
        this._snapshotRefreshTimers.set(win, GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            ms,
            () => {
                this._snapshotRefreshTimers.delete(win);
                if (!this._started || !this._enabled)
                    return GLib.SOURCE_REMOVE;
                const actor = win?.get_compositor_private?.() ?? null;
                if (this._isWindowStableVisible(win, actor))
                    this._captureSnapshot(win, true);
                else if (win && actor?.mapped === true)
                    this._scheduleSnapshotRefresh(win, 120);
                return GLib.SOURCE_REMOVE;
            },
        ));
    }

    _cancelSnapshotRefresh() {
        for (const timerId of this._snapshotRefreshTimers.values())
            GLib.source_remove(timerId);
        this._snapshotRefreshTimers.clear();
    }

    _captureSnapshot(win, replace = false) {
        const actor = win?.get_compositor_private?.() ?? null;
        if (!this._isWindowStableVisible(win, actor))
            return false;
        const id = String(win.get_id());
        this._watchSnapshotActor(win, actor);
        if (this._snapshotCaptures.has(id))
            return true;
        if (!replace && this._snapshots.has(id))
            return true;
        const ticket = {};
        this._snapshotCaptures.set(id, ticket);
        void this._captureWindowStill(win, actor, id, ticket);
        return true;
    }

    async _captureWindowStill(win, actor, id, ticket) {
        try {
            // Read the real compositor texture only while the window is
            // stably visible. Never take a frame at the minimize moment.
            if (!this._isWindowStableVisible(win, actor))
                return;
            const buffer = actor.get_texture()?.get_texture?.() ?? null;
            if (!buffer)
                return;
            const texture = !Meta.is_wayland_compositor() &&
                (buffer.is_simple?.() ?? false)
                ? buffer.get_plane(0)
                : actor.paint_to_content(null)?.get_texture?.();
            if (!texture)
                return;
            const textureWidth = Number(texture.get_width?.()) || 0;
            const textureHeight = Number(texture.get_height?.()) || 0;
            if (!(textureWidth > 0) || !(textureHeight > 0))
                return;

            const stream = Gio.MemoryOutputStream.new_resizable();
            let raw = null;
            try {
                raw = await Shell.Screenshot.composite_to_stream(
                    texture,
                    0, 0, textureWidth, textureHeight,
                    1, null, 0, 0, 1, stream,
                );
            } finally {
                stream.close(null);
            }
            if (!raw || this._snapshotCaptures.get(id) !== ticket)
                return;
            const liveActor = win?.get_compositor_private?.() ?? null;
            if (liveActor !== actor || !this._isWindowStableVisible(win, actor) ||
                this._controller.getWindow(id) !== win)
                return;

            const scale = Math.min(1, 480 / Math.max(raw.width, raw.height));
            const width = Math.max(1, Math.round(raw.width * scale));
            const height = Math.max(1, Math.round(raw.height * scale));
            const pixels = raw.scale_simple(
                width, height, GdkPixbuf.InterpType.BILINEAR);
            const bytes = pixels.read_pixel_bytes();
            // A successful readback may still be fully transparent while
            // Mutter is unmapping the window. Reject that frame so it cannot
            // replace the last good still.
            const data = bytes.get_data();
            let visible = !pixels.has_alpha;
            for (let y = 0; y < height && !visible; y++) {
                for (let x = 0; x < width; x++) {
                    if (data[y * pixels.rowstride + x * 4 + 3] > 16) {
                        visible = true;
                        break;
                    }
                }
            }
            if (!visible)
                return;
            if (this._snapshotCaptures.get(id) !== ticket)
                return;
            if (!this._isWindowStableVisible(win, actor) ||
                this._controller.getWindow(id) !== win)
                return;

            const content = new Clutter.Image();
            content.set_bytes(
                bytes,
                pixels.has_alpha
                    ? Cogl.PixelFormat.RGBA_8888
                    : Cogl.PixelFormat.RGB_888,
                width,
                height,
                pixels.rowstride,
            );
            this._snapshots.set(id, {width, height, content});
            if (this._started && this._enabled)
                this._requestRebuild();
        } catch (e) {
            // Keep the previous still. A transient compositor/readback error
            // must never replace a valid preview with an icon fallback.
            console.debug(`LinuxHub Stage Manager: snapshot failed: ${e}`);
        } finally {
            if (this._snapshotCaptures.get(id) === ticket)
                this._snapshotCaptures.delete(id);
        }
    }

    _addIconFallback(tile, win, record, width, height) {
        let app = null;
        if (win) {
            try {
                app = Shell.WindowTracker.get_default().get_window_app(win);
            } catch (e) {
                app = null;
            }
        }
        if (app && typeof app.create_icon_texture === 'function') {
            const iconSize = Math.max(18, Math.round(Math.min(width, height) * 0.48));
            const icon = app.create_icon_texture(iconSize);
            if (icon) {
                icon.reactive = false;
                icon.set_position(
                    Math.round((width - iconSize) / 2),
                    Math.round((height - iconSize) / 2),
                );
                tile.add_child(icon);
                return;
            }
        }

        const title = record?.title || 'Window';
        const label = new St.Label({
            text: title.slice(0, 28),
            reactive: false,
            style_class: 'linuxhub-stage-fallback-label',
        });
        label.set_position(
            Math.round(width * 0.08),
            Math.round((height - 18) / 2),
        );
        tile.add_child(label);
    }

    _buildAppIcons(card, windows, metrics) {
        if (!Array.isArray(windows) || windows.length === 0)
            return;

        const tracker = Shell.WindowTracker.get_default();
        const apps = [];
        const seen = new Set();
        for (const record of windows) {
            if (apps.length >= MAX_ICON_COUNT)
                break;
            const windowID = record?.id ?? record?.windowID ?? null;
            if (windowID === null)
                continue;
            const win = this._controller.getWindow(windowID);
            if (!win)
                continue;
            let app = null;
            try {
                app = tracker.get_window_app(win);
            } catch (e) {
                app = null;
            }
            if (!app || typeof app.create_icon_texture !== 'function')
                continue;
            const appID = app.get_id?.() ?? `${apps.length}`;
            if (seen.has(appID))
                continue;
            seen.add(appID);
            apps.push(app);
        }
        if (apps.length === 0)
            return;

        const iconSize = Math.max(1, Math.round(metrics.iconSize));
        const iconGap = apps.length >= 3 ? -10 : (apps.length === 2 ? -4 : 0);
        // Plain container with explicitly sized icons. A horizontal BoxLayout
        // handed its children the full card height and squashed every app
        // icon into a flat rectangle; set_size keeps them square.
        const rowWidth = Math.max(
            1,
            iconSize * apps.length + iconGap * Math.max(0, apps.length - 1),
        );
        const iconRow = new St.Widget({reactive: false});
        iconRow.set_size(rowWidth, iconSize);
        apps.forEach((app, index) => {
            const icon = app.create_icon_texture(iconSize);
            if (!icon)
                return;
            icon.reactive = true;
            icon.track_hover = true;
            // Do NOT call icon.set_size() here: forcing Clutter's fixed size
            // on a St.Icon makes StIcon stretch its texture into that box
            // without preserving the square aspect (the 48px Nautilus icon
            // came out 48x31). StIcon already reports iconSize x iconSize as
            // its preferred size, so leave its allocation alone.
            icon.set_pivot_point(0.5, 0.5);
            icon.set_position(
                Math.round(index * (iconSize + iconGap)), 0);
            icon.connect('notify::hover', () => {
                if (!icon.get_parent?.())
                    return;
                const target = appIconHoverScale({
                    hovered: Boolean(icon.hover),
                    hoverDistance: 5.0,
                    iconSize,
                });
                this._easeScale(
                    icon,
                    target,
                    this._scaledDuration(HOVER_DURATION_MS),
                    Clutter.AnimationMode.LINEAR,
                );
            });
            iconRow.add_child(icon);
        });
        if ((iconRow.get_n_children?.() ?? 0) === 0) {
            iconRow.destroy();
            return;
        }
        // Recovered preferences: leftStripAppIconLeftOffset=-10 and
        // leftStripAppIconBottomOffset=10. Apple places the app icon at the
        // lower-left, overlapping the thumbnail, rather than centered below it.
        const iconY = Math.max(0, Math.round(metrics.iconRowY));
        const iconX = Math.max(0, Math.round(
            Number.isFinite(metrics.iconColumnX)
                ? metrics.iconColumnX
                : metrics.padding - 6,
        ));
        iconRow.set_position(iconX, iconY);
        // Keep the badge above the fanned thumbnail and outside its rotation.
        card.add_child(iconRow);
        GLib.timeout_add(GLib.PRIORITY_DEFAULT, 700, () => {
            try {
                const first = iconRow.get_child_at_index?.(0) ?? null;
                const [iw, ih] = first ? first.get_size() : [0, 0];
                const [pw, ph] = first ? first.get_preferred_size().slice(2) : [0, 0];
                console.error(`LH_STAGE_ICON count=${apps.length} iconSize=${iconSize} row=${rowWidth} iw=${iw} ih=${ih} pw=${pw} ph=${ph} app=${apps[0]?.get_id?.() ?? ''}`);
            } catch (e) {
                console.error(`LH_STAGE_ICON err ${e}`);
            }
            return GLib.SOURCE_REMOVE;
        });
    }

    _buildStageIcons(card, entries, metrics, stage, options = {}) {
        if (!Array.isArray(entries) || entries.length === 0)
            return [];
        const tracker = Shell.WindowTracker.get_default();
        const preferences = this._controller.getPreferences();
        const icons = [];
        const step = Math.max(1, Math.round(
            metrics.gridHeight * ARC_STRIP_GEOMETRY.fanStepRatio));

        entries.forEach(entry => {
            const info = this._windowSourceInfo(entry.record);
            let app = null;
            if (info.win) {
                try {
                    app = tracker.get_window_app(info.win);
                } catch (e) {
                    app = null;
                }
            }
            if (!app || typeof app.create_icon_texture !== 'function')
                return;

            // A fixed-size wrapper keeps the icon square. Do not call
            // St.Icon.set_size(): that stretches the texture without
            // preserving aspect and was the source of the "squashed" badges.
            const iconSize = Math.max(1, Math.round(metrics.iconSize));
            const wrapper = new St.Widget({
                reactive: true,
                track_hover: true,
            });
            wrapper.set_size(iconSize, iconSize);
            wrapper.set_pivot_point(0.5, 0.5);
            const texture = app.create_icon_texture(iconSize);
            if (!texture)
                return;
            texture.reactive = false;
            texture.track_hover = false;
            wrapper.add_child(texture);

            const stackX = metrics.thumbX - metrics.iconOverlap +
                entry.index * metrics.iconGapX;
            const stackY = entry.height - iconSize + metrics.iconOverlap -
                entry.index * metrics.iconGapY;
            const fanX = metrics.thumbX - metrics.iconOverlap;
            const fanY = entry.index * step + entry.height - iconSize +
                metrics.iconOverlap;
            wrapper.set_position(stackX, stackY);

            wrapper.connect('notify::hover', () => {
                if (!wrapper.get_parent?.())
                    return;
                const target = appIconHoverScale({
                    hovered: Boolean(wrapper.hover),
                    hoverDistance: Number(
                        preferences.appIconHoverScaleDistance) || 5,
                    iconSize,
                });
                this._easeScale(
                    wrapper,
                    target,
                    this._scaledDuration(HOVER_DURATION_MS),
                    Clutter.AnimationMode.EASE_OUT_CUBIC,
                );
            });
            wrapper.connect('button-press-event', (_actor, event) => {
                if (event.get_button?.() !== 1 || !card._pileExpanded ||
                    this._drag || this._dragSettle || info.windowID === null) {
                    return Clutter.EVENT_PROPAGATE;
                }
                this._cancelPileTimers();
                        const focusWindow = this._controller.getWindow(info.windowID) ?? null;
                this._controller.switchToStage(stage.id, focusWindow);
                return Clutter.EVENT_STOP;
            });
            card.add_child(wrapper);
            icons.push({
                actor: wrapper,
                entry,
                stackX,
                stackY,
                fanX,
                fanY,
                windowID: info.windowID,
                stageID: stage?.id ?? null,
                minimizedWindowID: options.minimizedWindowID ?? null,
            });
        });
        return icons;
    }

    _wireCardEvents(card, stage, index, options = {}) {
        card.connect('notify::hover', () => {
            if (!card.get_parent?.())
                return;
            this._onCardHover(index, Boolean(card.hover));
        });
        card.connect('button-press-event', (_actor, event) => {
            return this._onCardPress(card, stage, index, event);
        });
        card.connect('button-release-event', (_actor, event) => {
            return this._onCardRelease(card, event);
        });
        card.connect('scroll-event', (_actor, event) => {
            return this._onScrollEvent(event);
        });
    }

    _easeScale(actor, scale, duration, mode) {
        if (!actor || !actor.get_parent?.())
            return;
        if (duration <= 0) {
            actor.set_scale(scale, scale);
            return;
        }
        try {
            actor.ease({
                scale_x: scale,
                scale_y: scale,
                duration,
                mode,
            });
        } catch (e) {
            // The actor can be destroyed while an animation is pending.
        }
    }

    _onCardHover(index, hovered) {
        if (this._drag || this._dragSettle)
            return;
        const card = this._cards[index] ?? null;
        if (hovered) {
            const previousIndex = this._hoveredStageIndex;
            if (previousIndex >= 0 && previousIndex !== index) {
                const previousCard = this._cards[previousIndex] ?? null;
                if (previousCard?._pileExpanded)
                    this._collapsePile(previousCard, true);
            }
            this._hoveredStageIndex = index;
            if (this._arcLayer && card)
                this._arcLayer.set_child_above_sibling?.(card, null);
            if (previousIndex >= 0 && previousIndex !== index)
                this._applyCardMotion(
                    this._cards[previousIndex], previousIndex, true);
            this._applyCardMotion(card, index, true);
            this._schedulePileFan(card, index);
            return;
        }
        if (this._hoveredStageIndex === index)
            this._hoveredStageIndex = -1;
        this._applyCardMotion(card, index, true);
        if (card?._pileExpanded)
            this._schedulePileCollapse(card);
    }

    _onCardPress(card, stage, index, event) {
        if (event.get_button?.() !== 1)
            return Clutter.EVENT_PROPAGATE;
        if (this._dragSettle)
            return Clutter.EVENT_STOP;

        const [startX, startY] = this._eventCoords(event);
        const eventState = Number(event.get_state?.() ?? 0);
        return this._beginCardPress(
            card, stage, index, startX, startY,
            {source: 'mouse', state: eventState});
    }

    _beginCardPress(card, stage, index, startX, startY,
        {source = 'mouse', state = 0} = {}) {
        if (this._dragSettle)
            return Clutter.EVENT_STOP;

        
        
        this._cancelPileTimers();
        this._endDrag(false);

        const preferences = this._controller.getPreferences();
        const shiftMask = Clutter.ModifierType?.SHIFT_MASK ?? 1;
        const shiftHeld = source === 'mouse' &&
            (Number(state) & shiftMask) !== 0;
        if (shiftHeld && preferences.enableShiftClickToAddToSet) {
            this._handleShiftClickStage(stage);
            return Clutter.EVENT_STOP;
        }

        const baseScale = Number.isFinite(card._arcScale)
            ? card._arcScale
            : 1.0;
        const hover = stripHoverScale(preferences, baseScale);
        const pressed = stripClickScale(preferences, hover, baseScale);
        this._easeScale(
            card,
            pressed,
            this._scaledDuration(PRESS_DURATION_MS),
            Clutter.AnimationMode.LINEAR,
        );

        let cardX = 0;
        let cardY = 0;
        let cardWidth = 1;
        let cardHeight = 1;
        try {
            [cardX, cardY] = card.get_transformed_position();
            [cardWidth, cardHeight] = card.get_size();
        } catch (e) {
            // The press event still works with a default pointer offset.
        }

        const frontWindow = Array.isArray(stage.windows) && stage.windows.length
            ? stage.windows[0]
            : null;
        const rawWindowDragID = stage.minimizedWindowID ??
            frontWindow?.id ?? frontWindow?.windowID ??
            stage.windowIDs?.[0] ?? null;
        const windowDragID = rawWindowDragID !== null &&
            rawWindowDragID !== undefined
            ? String(rawWindowDragID)
            : null;
        const windowDragKind = stage.minimizedWindowID !== null &&
            stage.minimizedWindowID !== undefined
            ? 'minimized'
            : (windowDragID ? 'stage' : null);
        this._drag = {
            card,
            stageID: stage.id,
            minimizedWindowID: stage.minimizedWindowID ?? null,
            windowDragID,
            windowDragKind,
            index,
            source,
            startX,
            startY,
            moved: false,
            width: Math.max(1, cardWidth),
            height: Math.max(1, cardHeight),
            pointerOffsetX: clamp(startX - cardX, 0, Math.max(0, cardWidth)),
            pointerOffsetY: clamp(startY - cardY, 0, Math.max(0, cardHeight)),
            ghostStart: null,
            ghostRect: null,
            ghostAspect: 16.0 / 10.0,
            growProgress: 0,
            growCommitted: false,
        };
        if (source !== 'touch') {
            this._attachDragMotion();
            this._armDragPoll();
        }
        return source === 'touch'
            ? Clutter.EVENT_STOP
            : Clutter.EVENT_PROPAGATE;
    }

    // A strip pile is a recent-window-group selector, not a merge target.
    // Apple's shift-click grouping operates on windows in the Stage, so a
    // shift-click on a pile must not fold that whole Stage into the current
    // one (that was a GNOME-extension rule, not Apple Stage Manager).
    _handleShiftClickStage(stage) {
        if (stage?.minimizedWindowID) {
                this._controller.restoreMinimizedWindow(stage.minimizedWindowID);
            return;
        }
        this._controller.switchToStage(stage.id);
        this._scheduleAutoHideCheck();
    }

    _attachDragMotion() {
        if (this._motionSignalId)
            return;
        this._motionSignalId = global.stage.connect(
            'motion-event',
            (_actor, event) => this._onDragMotion(event),
        );
        if (!this._dragKeySignalId) {
            this._dragKeySignalId = global.stage.connect(
                'key-press-event',
                (_actor, event) => this._onDragKeyPress(event),
            );
        }
    }

    _detachDragMotion() {
        this._cancelDragPoll();
        if (this._motionSignalId) {
            try {
                global.stage.disconnect(this._motionSignalId);
            } catch (e) {
                // Global stage may already be torn down.
            }
            this._motionSignalId = 0;
        }
        if (this._dragKeySignalId) {
            try {
                global.stage.disconnect(this._dragKeySignalId);
            } catch (e) {
                // Global stage may already be torn down.
            }
            this._dragKeySignalId = 0;
        }
    }

    _armDragPoll() {
        this._cancelDragPoll();
        this._dragPollTimerId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            16,
            () => {
                if (!this._drag) {
                    this._dragPollTimerId = 0;
                    return GLib.SOURCE_REMOVE;
                }
                const [pointerX, pointerY, mask] = global.get_pointer();
                if (mask & Clutter.ModifierType.BUTTON1_MASK) {
                    this._updateDragVisuals(pointerX, pointerY);
                    return GLib.SOURCE_CONTINUE;
                }
                this._dragPollTimerId = 0;
                this._settleDrag(pointerX, pointerY);
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _cancelDragPoll() {
        if (!this._dragPollTimerId)
            return;
        GLib.source_remove(this._dragPollTimerId);
        this._dragPollTimerId = 0;
    }

    _onDragKeyPress(event) {
        if (!this._drag)
            return Clutter.EVENT_PROPAGATE;
        if (event.get_key_symbol?.() === Clutter.KEY_Escape) {
            if (this._drag.moved && this._dragGhost)
                this._cancelDragAnimated();
            else
                this._endDrag(true);
            this._scheduleAutoHideCheck();
            return Clutter.EVENT_STOP;
        }
        return Clutter.EVENT_PROPAGATE;
    }

    _onDragMotion(event) {
        if (!this._drag)
            return Clutter.EVENT_PROPAGATE;
        let [pointerX, pointerY] = [0, 0];
        try {
            [pointerX, pointerY] = event.get_coords();
        } catch (e) {
            [pointerX, pointerY] = global.get_pointer();
        }
        this._updateDragVisuals(pointerX, pointerY);
        return Clutter.EVENT_PROPAGATE;
    }

    _updateDragVisuals(pointerX, pointerY) {
        const drag = this._drag;
        if (!drag)
            return;
        const distance = Math.hypot(
            pointerX - drag.startX,
            pointerY - drag.startY,
        );
        const threshold = DRAG_THRESHOLD * (this._layout?.scale ?? 1);
        if (drag.windowDragKind) {
            if (!drag.moved && distance > threshold) {
                drag.moved = true;
                this._collapsePile(drag.card, false);
                this._startWindowDrag(drag);
                try {
                    drag.card.remove_all_transitions();
                } catch (e) {
                    // A card can disappear while a runtime update is pending.
                }
                try {
                    drag.card.ease({
                        scale_x: 0.98,
                        scale_y: 0.98,
                        opacity: 110,
                        duration: this._scaledDuration(PRESS_DURATION_MS),
                        mode: Clutter.AnimationMode.LINEAR,
                    });
                } catch (e) {
                    drag.card.set_scale(0.98, 0.98);
                    drag.card.set_opacity(110);
                }
            }
            if (!drag.moved)
                return;
            this._updateWindowDragPreview(drag, pointerX, pointerY);
            return;
        }
        if (!drag.moved && distance > threshold) {
            drag.moved = true;
            this._collapsePile(drag.card, false);
            // Capture the drag ghost before dimming the source card. The
            // static paint is preferred so the ghost does not inherit the
            // source card's 120-opacity while it is being dragged.
            this._createDragGhost(drag, pointerX, pointerY);
            try {
                drag.card.remove_all_transitions();
            } catch (e) {
                // A card can disappear while a runtime update is pending.
            }
            try {
                drag.card.ease({
                    scale_x: 0.98,
                    scale_y: 0.98,
                    opacity: 120,
                    duration: this._scaledDuration(PRESS_DURATION_MS),
                    mode: Clutter.AnimationMode.LINEAR,
                });
            } catch (e) {
                drag.card.set_scale(0.98, 0.98);
                drag.card.set_opacity(120);
            }
        }
        if (!drag.moved)
            return;

        this._positionDragGhost(pointerX, pointerY, drag);
        const targetIndex = this._stageIndexAtPointer(pointerX, pointerY);
        const targetCard = targetIndex >= 0 && targetIndex !== drag.index
            ? this._cards[targetIndex] ?? null
            : null;
        this._setDragTargetCard(targetCard);
    }

    _createDragGhost(drag, pointerX, pointerY) {
        this._destroyDragGhost();
        if (!drag?.card)
            return;

        const ghost = new St.Widget({
            reactive: false,
            track_hover: false,
            style_class: 'linuxhub-stage-drag-ghost',
        });
        ghost.set_size(drag.width, drag.height);
        ghost.set_pivot_point(0.5, 0.5);

        let paintedContent = null;
        try {
            paintedContent = drag.card.paint_to_content(null);
        } catch (e) {
            paintedContent = null;
        }
        if (paintedContent) {
            const still = new St.Widget({
                reactive: false,
                content: paintedContent,
            });
            still.set_size(drag.width, drag.height);
            ghost.add_child(still);
        } else {
            const clone = new Clutter.Clone({
                source: drag.card,
                reactive: false,
            });
            clone.set_size(drag.width, drag.height);
            ghost.add_child(clone);
        }

        const parent = Main.uiGroup ?? Main.layoutManager.uiGroup ?? global.stage;
        try {
            parent.add_child(ghost);
            parent.set_child_above_sibling?.(ghost, null);
        } catch (e) {
            ghost.destroy();
            return;
        }
        try {
            Shell.util_set_hidden_from_pick(ghost, true);
        } catch (e) {
            // Picking is already suppressed by reactive=false.
        }
        this._dragGhost = ghost;
        this._positionDragGhost(pointerX, pointerY, drag);
    }

    _cardPreviewScreenRect(card) {
        const tile = card?._stageTiles?.[0]?.tile ??
            card?._stagePreview ?? null;
        try {
            if (tile && typeof tile.get_transformed_position === 'function') {
                const [x, y] = tile.get_transformed_position();
                const [width, height] = tile.get_transformed_size();
                if (width > 1 && height > 1)
                    return {x, y, width, height};
            }
        } catch (e) {
            // Fall through to the card rectangle.
        }
        try {
            const [x, y] = card.get_transformed_position();
            const [width, height] = card.get_size();
            const scale = Number.isFinite(card._arcScale)
                ? card._arcScale
                : 1.0;
            return {
                x,
                y,
                width: Math.max(1, width * scale),
                height: Math.max(1, height * scale),
            };
        } catch (e) {
            return null;
        }
    }

    _windowDragAspect(windowID) {
        try {
            const win = this._controller.getWindow(windowID);
            const rect = win?.get_frame_rect?.() ?? null;
            if (rect && rect.width > 0 && rect.height > 0)
                return rect.width / rect.height;
        } catch (e) {
            // Use the thumbnail aspect below.
        }
        const start = this._drag?.ghostStart;
        if (start?.width > 0 && start?.height > 0)
            return start.width / start.height;
        return 16.0 / 10.0;
    }

    _startWindowDrag(drag) {
        if (!drag?.card)
            return;
        drag.ghostStart = this._cardPreviewScreenRect(drag.card);
        if (!drag.ghostStart)
            return;
        drag.ghostAspect = this._windowDragAspect(drag.windowDragID);
        drag.ghostRect = {...drag.ghostStart};
        this._createWindowDragGhost(drag);
    }

    _createWindowDragGhost(drag) {
        this._destroyDragGhost();
        const start = drag?.ghostStart;
        if (!start)
            return;
        const tile = drag.card?._stageTiles?.[0]?.tile ??
            drag.card?._stagePreview ?? null;
        // The card tile is a 158x89 thumbnail; rasterising it and scaling the
        // bitmap up to a full window is blurry and blocks the compositor on
        // drag start. The prewarmed snapshot is the real window resolution,
        // so scaling its content stays crisp and costs nothing per frame.
        const snapshot = drag.windowDragID !== null &&
            drag.windowDragID !== undefined
            ? this._snapshots.get(String(drag.windowDragID)) ?? null
            : null;
        let painted = snapshot?.content ?? null;
        if (!painted) {
            try {
                painted = tile?.paint_to_content?.(null) ?? null;
            } catch (e) {
                painted = null;
            }
        }
        const ghost = new St.Widget({
            reactive: false,
            clip_to_allocation: true,
            style_class: 'linuxhub-stage-thumb',
        });
        ghost.set_pivot_point(0.5, 0.5);
        ghost.set_size(start.width, start.height);
        ghost.set_position(start.x, start.y);
        if (painted) {
            const still = new St.Widget({
                reactive: false,
                content: painted,
            });
            still.set_size(start.width, start.height);
            ghost.add_child(still);
        } else if (tile) {
            try {
                const clone = new Clutter.Clone({
                    source: tile,
                    reactive: false,
                });
                clone.set_size(start.width, start.height);
                ghost.add_child(clone);
            } catch (e) {
                // Even without pixels the geometry still drives restore.
            }
        }
        const parent = Main.uiGroup ?? Main.layoutManager.uiGroup ?? global.stage;
        try {
            parent.add_child(ghost);
            parent.set_child_above_sibling?.(ghost, null);
        } catch (e) {
            ghost.destroy();
            return;
        }
        try {
            Shell.util_set_hidden_from_pick(ghost, true);
        } catch (e) {
            // Picking is already suppressed by reactive=false.
        }
        this._dragGhost = ghost;
    }

    _resizeWindowDragGhost(ghost, width, height) {
        if (!ghost)
            return;
        try {
            ghost.set_size(width, height);
            for (const child of ghost.get_children?.() ?? [])
                child.set_size(width, height);
        } catch (e) {
            // The ghost may be destroyed by a concurrent rebuild.
        }
    }

    _updateWindowDragPreview(drag, pointerX, pointerY) {
        if (!drag?.ghostStart)
            return;
        const area = this._panelWorkArea ??
            this._workArea(this._monitorCache ?? this._monitor());
        if (!area)
            return;
        const strip = this._panelVisibleBounds;
        const stripRight = strip
            ? strip.x + strip.width
            : drag.ghostStart.x + drag.ghostStart.width;
        const preview = resolveMinimizedDragPreview({
            startRect: drag.ghostStart,
            pointerX,
            pointerY,
            pressX: drag.startX,
            pressY: drag.startY,
            stripRight,
            workArea: area,
            aspect: drag.ghostAspect,
            scale: this._layout?.scale ?? 1.0,
        });
        drag.growProgress = preview.progress;
        drag.growCommitted = preview.committed;
        drag.ghostRect = preview.rect;
        const ghost = this._dragGhost;
        if (!ghost)
            return;
        this._resizeWindowDragGhost(
            ghost, preview.rect.width, preview.rect.height);
        ghost.set_position(preview.rect.x, preview.rect.y);
    }

    _positionDragGhost(pointerX, pointerY, drag = this._drag) {
        if (!this._dragGhost || !drag)
            return;
        this._dragGhost.set_position(
            Math.round(pointerX - drag.pointerOffsetX),
            Math.round(pointerY - drag.pointerOffsetY),
        );
    }

    _destroyDragGhost() {
        const ghost = this._dragGhost;
        this._dragGhost = null;
        if (!ghost)
            return;
        disposeCloneTree(ghost);
        try {
            const parent = ghost.get_parent?.();
            if (parent)
                parent.remove_child(ghost);
        } catch (e) {
            // The ghost may already be detached during Shell teardown.
        }
        try {
            ghost.destroy();
        } catch (e) {
            // Actor destruction is best-effort during teardown.
        }
    }

    _landingForCard(card, drag, {scale = 1.0, opacity = 0} = {}) {
        if (!card || !drag)
            return null;
        let x = 0;
        let y = 0;
        let width = drag.width;
        let height = drag.height;
        try {
            [x, y] = card.get_transformed_position();
            [width, height] = card.get_size();
        } catch (e) {
            return null;
        }
        return {
            x: Math.round(x + (width - drag.width) / 2),
            y: Math.round(y + (height - drag.height) / 2),
            scale: clamp(Number(scale) || 1.0, 0.1, 2.0),
            opacity: clamp(Math.round(Number(opacity) || 0), 0, 255),
        };
    }

    _landingForRect(drag, rect, {opacity = 0} = {}) {
        if (!drag || !rect)
            return null;
        const currentWidth = Math.max(
            1, Number(drag.ghostRect?.width) || 1);
        const currentHeight = Math.max(
            1, Number(drag.ghostRect?.height) || 1);
        const scaleX = clamp(rect.width / currentWidth, 0.05, 4.0);
        const scaleY = clamp(rect.height / currentHeight, 0.05, 4.0);
        const centerX = rect.x + rect.width * 0.5;
        const centerY = rect.y + rect.height * 0.5;
        return {
            x: Math.round(centerX - currentWidth * 0.5),
            y: Math.round(centerY - currentHeight * 0.5),
            scaleX,
            scaleY,
            opacity: clamp(Math.round(Number(opacity) || 0), 0, 255),
        };
    }

    _cancelDragSettleTimer() {
        if (!this._dragSettleTimerId)
            return;
        GLib.source_remove(this._dragSettleTimerId);
        this._dragSettleTimerId = 0;
    }

    _startDragSettle(landing, {rebuild = false} = {}) {
        const token = ++this._dragSettleToken;
        this._dragSettle = {token, rebuild: Boolean(rebuild)};
        const ghost = this._dragGhost;
        if (!ghost || !landing) {
            this._finishDragSettle(token);
            return;
        }

        const duration = Math.max(
            1,
            stripTransitionDurationMs(this._controller.getPreferences()),
        );
        const finish = () => this._finishDragSettle(token);
        const fallbackScale = Number.isFinite(landing.scale)
            ? landing.scale
            : 1.0;
        const scaleX = Number.isFinite(landing.scaleX)
            ? landing.scaleX
            : fallbackScale;
        const scaleY = Number.isFinite(landing.scaleY)
            ? landing.scaleY
            : fallbackScale;
        try {
            ghost.ease({
                x: landing.x,
                y: landing.y,
                scale_x: scaleX,
                scale_y: scaleY,
                opacity: landing.opacity,
                duration,
                mode: Clutter.AnimationMode.LINEAR,
                onComplete: finish,
            });
        } catch (e) {
            finish();
            return;
        }
        this._cancelDragSettleTimer();
        this._dragSettleTimerId = GLib.timeout_add(
            GLib.PRIORITY_DEFAULT,
            duration + 60,
            () => {
                this._dragSettleTimerId = 0;
                finish();
                return GLib.SOURCE_REMOVE;
            },
        );
    }

    _finishDragSettle(token) {
        if (!this._dragSettle || this._dragSettle.token !== token)
            return;
        const settle = this._dragSettle;
        this._dragSettle = null;
        this._cancelDragSettleTimer();
        this._destroyDragGhost();
        if (settle.rebuild || this._rebuildDeferred) {
            this._rebuildDeferred = false;
            this._requestRebuild();
        }
    }

    _cancelDragSettle() {
        const needsRebuild = Boolean(
            this._dragSettle?.rebuild || this._rebuildDeferred);
        this._cancelDragSettleTimer();
        this._dragSettle = null;
        if (!this._drag && this._dragGhost)
            this._destroyDragGhost();
        if (needsRebuild) {
            this._rebuildDeferred = false;
            this._requestRebuild();
        }
    }

    _cancelDragAnimated() {
        const drag = this._drag;
        if (!drag)
            return;
        if (!drag.moved || !this._dragGhost) {
            this._endDrag(true);
            return;
        }
        const landing = drag.windowDragKind && drag.ghostStart
            ? this._landingForRect(drag, drag.ghostStart, {opacity: 0})
            : this._landingForCard(drag.card, drag, {
                scale: 1.0,
                opacity: 0,
            });
        this._endDrag(true, true);
        this._startDragSettle(landing, {rebuild: false});
    }

    _setDragTargetCard(card) {
        if (this._dragTargetCard === card)
            return;
        if (this._dragTargetCard) {
            try {
                this._dragTargetCard.remove_style_class_name?.(
                    'linuxhub-stage-card-drop-target');
            } catch (e) {
                // Target cards can be rebuilt only after a drag completes.
            }
        }
        this._dragTargetCard = card ?? null;
        if (!card)
            return;
        try {
            card.add_style_class_name?.('linuxhub-stage-card-drop-target');
        } catch (e) {
            this._dragTargetCard = null;
        }
    }

    _onCardRelease(card, event) {
        if (event.get_button?.() !== 1)
            return Clutter.EVENT_PROPAGATE;
        if (!this._drag)
            return Clutter.EVENT_PROPAGATE;

        let [pointerX, pointerY] = [0, 0];
        try {
            [pointerX, pointerY] = event.get_coords();
        } catch (e) {
            [pointerX, pointerY] = global.get_pointer();
        }
        this._settleDrag(pointerX, pointerY);
        return Clutter.EVENT_STOP;
    }

    _settleDrag(pointerX, pointerY) {
        const drag = this._drag;
        if (!drag)
            return;

        if (drag.windowDragKind) {
            if (!drag.moved) {
                this._endDrag(true);
                if (drag.windowDragKind === 'minimized') {
                    this._controller.restoreMinimizedWindow(
                        drag.minimizedWindowID);
                } else {
                    this._controller.switchToStage(drag.stageID);
                }
                this._scheduleAutoHideCheck();
                return;
            }
            const ghost = this._dragGhost;
            // The release event carries the final pointer position. Recompute
            // the grown preview there first so a fast flick can never restore
            // the window to a stale frame from the last motion/poll update.
            this._updateWindowDragPreview(drag, pointerX, pointerY);
            const strip = this._panelVisibleBounds;
            const outsideStrip = !strip ||
                pointerX > strip.x + strip.width + 4 ||
                pointerY < strip.y ||
                pointerY > strip.y + strip.height;
            const growCommitted = typeof drag.growCommitted === 'boolean'
                ? drag.growCommitted
                : drag.growProgress >= 0.28 && outsideStrip;
            const shouldRestore = Boolean(ghost && drag.ghostRect &&
                growCommitted && outsideStrip);
            const restoreRect = drag.ghostRect ?? drag.ghostStart;
            if (shouldRestore && restoreRect) {
                this._endDrag(true, Boolean(ghost));
                if (drag.windowDragKind === 'minimized') {
                    this._controller.restoreMinimizedWindow(
                        drag.minimizedWindowID, restoreRect);
                } else {
                    this._controller.restoreStageAt(
                        drag.stageID, drag.windowDragID, restoreRect);
                }
                if (ghost) {
                    this._startDragSettle(
                        this._landingForRect(drag, restoreRect, {opacity: 0}),
                        {rebuild: true});
                } else {
                    this._requestRebuild();
                }
                this._scheduleAutoHideCheck();
                return;
            }

            // Still inside the strip: a background Stage card keeps its
            // existing reorder gesture; a minimized card simply returns.
            let reordered = false;
            if (drag.windowDragKind === 'stage') {
                const targetIndex = this._stageIndexAtPointer(
                    pointerX, pointerY);
                const targetCard = targetIndex >= 0 &&
                    targetIndex !== drag.index
                    ? this._cards[targetIndex] ?? null
                    : null;
                if (targetCard && targetCard !== drag.card &&
                    targetCard._stageID &&
                    !String(targetCard._stageID).startsWith('minimized:')) {
                    const snapshot = this._controller.getSnapshot?.();
                    const allStages = snapshot?.stages ?? [];
                    const targetOrder = allStages.findIndex(
                        stage => stage.id === targetCard._stageID);
                    if (targetOrder >= 0) {
                        this._controller.reorderStage(
                            drag.stageID, targetOrder);
                        reordered = true;
                    }
                }
            }
            this._endDrag(true, Boolean(ghost));
            if (ghost && drag.ghostStart) {
                this._startDragSettle(
                    this._landingForRect(
                        drag, drag.ghostStart, {opacity: 0}),
                    {rebuild: reordered});
            } else {
                this._requestRebuild();
            }
            this._scheduleAutoHideCheck();
            return;
        }

        const targetIndex = drag.moved
            ? this._stageIndexAtPointer(pointerX, pointerY)
            : -1;
        if (!drag.moved) {
            this._endDrag(true);
                if (drag.minimizedWindowID) {
                this._controller.restoreMinimizedWindow(
                    drag.minimizedWindowID);
            } else {
                this._controller.switchToStage(drag.stageID);
            }
            this._scheduleAutoHideCheck();
            return;
        }

        // Dragging a stage card reorders the recent-stage MRU list, matching
        // ARC mode's drag-to-reorder. Dragging a minimized window card simply
        // snaps back; it is restored by click.
        const targetCard = targetIndex >= 0
            ? this._cards[targetIndex] ?? null
            : null;
        if (targetCard && targetCard !== drag.card &&
            !drag.minimizedWindowID && targetCard._stageID &&
            !String(targetCard._stageID).startsWith('minimized:')) {
            const snapshot = this._controller.getSnapshot?.();
            const allStages = snapshot?.stages ?? [];
            const targetOrder = allStages.findIndex(
                stage => stage.id === targetCard._stageID,
            );
            if (targetOrder >= 0) {
                        this._controller.reorderStage(drag.stageID, targetOrder);
            }
        }
        this._endDrag(true);
        this._requestRebuild();
        this._scheduleAutoHideCheck();
    }

    _stageIndexAtPointer(pointerX, pointerY) {
        if (!this._layout || !this._arcLayer || this._cards.length === 0)
            return -1;

        const scale = this._layout.scale ?? 1.0;
        const hitMargin = Math.max(6, Math.round(10 * scale));
        let bestIndex = -1;
        let bestDistance = Number.POSITIVE_INFINITY;
        for (let index = 0; index < this._cards.length; index++) {
            const card = this._cards[index];
            if (!card || !card.visible)
                continue;
            let cardX = 0;
            let cardY = 0;
            let cardWidth = 0;
            let cardHeight = 0;
            try {
                [cardX, cardY] = card.get_transformed_position();
                [cardWidth, cardHeight] = card.get_transformed_size();
            } catch (e) {
                continue;
            }
            if (pointerX < cardX - hitMargin ||
                pointerX > cardX + cardWidth + hitMargin ||
                pointerY < cardY - hitMargin ||
                pointerY > cardY + cardHeight + hitMargin) {
                continue;
            }
            const centerX = cardX + cardWidth / 2;
            const centerY = cardY + cardHeight / 2;
            const distance = Math.hypot(pointerX - centerX, pointerY - centerY);
            if (distance < bestDistance) {
                bestDistance = distance;
                bestIndex = index;
            }
        }
        if (bestIndex >= 0)
            return bestIndex;

        // Between arc cards, snap the drop to the nearest visible card so
        // dragging a stage through the gaps still reorders predictably.
        if (!this._panelVisibleBounds ||
            pointerX < this._panelVisibleBounds.x - 40 ||
            pointerX > this._panelVisibleBounds.x +
                this._panelVisibleBounds.width + 60 ||
            pointerY < this._panelVisibleBounds.y ||
            pointerY > this._panelVisibleBounds.y +
                this._panelVisibleBounds.height) {
            return -1;
        }
        for (let index = 0; index < this._cards.length; index++) {
            const card = this._cards[index];
            if (!card || !card.visible)
                continue;
            let cardX = 0;
            let cardY = 0;
            let cardWidth = 0;
            let cardHeight = 0;
            try {
                [cardX, cardY] = card.get_transformed_position();
                [cardWidth, cardHeight] = card.get_transformed_size();
            } catch (e) {
                continue;
            }
            const distance = Math.hypot(
                pointerX - (cardX + cardWidth / 2),
                pointerY - (cardY + cardHeight / 2),
            );
            if (distance < bestDistance) {
                bestDistance = distance;
                bestIndex = index;
            }
        }
        return bestIndex;
    }

    // Runtime window-drag integration: return the stage card currently under
    // the pointer (or a strip drop zone for creating a detached stage).
    getWindowDropTarget(pointerX, pointerY) {
        if (this._overviewVisible || !this._panel?.visible ||
            !this._panelVisibleBounds || !this._arcLayer) {
            return null;
        }
        const b = this._panelVisibleBounds;
        if (pointerX < b.x - 40 || pointerX > b.x + b.width + 60 ||
            pointerY < b.y || pointerY > b.y + b.height) {
            return null;
        }
        const index = this._stageIndexAtPointer(pointerX, pointerY);
        if (index >= 0) {
            const card = this._cards[index];
            if (card?._stageID && !String(card._stageID).startsWith('minimized:') &&
                card._arcLayout?.visible) {
                return {kind: 'stage', stageID: card._stageID, card};
            }
        }
        return {kind: 'strip', stageID: null};
    }

    _endDrag(restoreCard, preserveGhost = false) {
        this._detachDragMotion();
        const drag = this._drag;
        this._drag = null;
        this._setDragTargetCard(null);
        if (!preserveGhost)
            this._destroyDragGhost();
        this._hoveredStageIndex = -1;
        if (!drag?.card || !restoreCard)
            return;
        try {
            drag.card.remove_all_transitions();
            this._applyCardMotion(drag.card, drag.index, true);
        } catch (e) {
            // The card may have been destroyed by a concurrent rebuild.
        }
    }

    _cancelDrag() {
        this._endDrag(false);
        this._cancelDragSettle();
    }

    _onScrollEvent(event) {
        // macOS Stage Manager keeps the strip as one centered group; there is
        // no ARC-style circular scroll offset. Consume wheel so the old
        // carousel cannot move cards away from center.
        return this._arcLayer ? Clutter.EVENT_STOP : Clutter.EVENT_PROPAGATE;
    }

    _scheduleScrollToCurrent(_snapshot) {
        // Recompute the centered group after any card-count/state change.
        this._arcOffset = 0;
        this._applyArcLayout();
    }

}
