// Pure Stage Manager state model for LinuxHub.
//
// The authoritative behavior source is
// the project Stage Manager behavior specification.
// Values copied here are restricted to sections where the reverse document
// marks them as verified. Where the reverse document is explicit about a
// missing semantic detail, the corresponding branch is labelled PROVISIONAL
// instead of being presented as Apple behavior.

export const AppWindowGroupingBehavior = Object.freeze({
    SINGLE_WINDOW: 0,
    ALL_WINDOWS: 1,
    SINGLE_WINDOW_WITH_PROMOTION: 2,
});

export const StageManagerMinimizationBehavior = Object.freeze({
    STRIP: 0,
    STRIP_BOTTOM: 1,
    DOCK: 2,
});

// §R.3 only fixes the semantic destination of each value. The actor placement
// below is the LinuxHub implementation mapping: left/top strip, strip bottom,
// or Dock-only. Invalid values fall back to the verified default `.strip`.
export function resolveMinimizationPlacement(behavior) {
    switch (behavior) {
    case StageManagerMinimizationBehavior.STRIP_BOTTOM:
        return 'strip-bottom';
    case StageManagerMinimizationBehavior.DOCK:
        return 'dock';
    case StageManagerMinimizationBehavior.STRIP:
    default:
        return 'strip';
    }
}

// Generic cyclic navigation used by Stage Manager's global stage cycle and
// frontmost-window cycle adapters. The reverse document confirms the four
// cycling command names but not their key accelerators or exact wrap details,
// so wrapping and the invalid-index fallback are documented LinuxHub rules.
export function resolveCycleIndex(currentIndex, itemCount, direction = 1) {
    const rawCount = Number(itemCount);
    const count = Number.isFinite(rawCount)
        ? Math.max(0, Math.trunc(rawCount))
        : 0;
    if (count === 0)
        return -1;
    const step = Number(direction) < 0 ? -1 : 1;
    const current = Math.trunc(Number(currentIndex));
    if (!Number.isFinite(current) || current < 0 || current >= count)
        return step < 0 ? count - 1 : 0;
    return (current + step + count) % count;
}

// stage-manager-full.md §4.2 (54 verified Double defaults), §4.3 (verified Int
// defaults), and §4.4 (unambiguous Bool defaults). Preferences whose Apple
// meaning is still marked NOT VERIFIED are intentionally not invented here.
export const DEFAULT_PREFERENCES = Object.freeze({
    absoluteMinimumItemHeight: 160.0,
    preferredMinimumItemHeight: 96.0,
    maximumItemHeight: 160.0,
    itemWidth: 170.0,
    itemHeight: 170.0,
    interItemHorizontalSpacing: 4.0,
    interItemVerticalSpacing: 4.0,
    horizontalInsetFromStrip: 4.0,
    stageFrameHorizontalInset: 4.0,
    stageFrameVerticalInset: 4.0,
    stageFrameMinimumHorizontalInset: 4.0,
    leftStripEdgeHorizontalInset: 30.0,
    leftStripPileInterItemHorizontalSpacing: 30.0,
    leftStripPileVerticalSpacing: 30.0,
    leftStripStackDepthStepValue: 0.1,
    leftStripAppIconBottomOffset: 10.0,
    leftStripAppIconLeftOffset: -10.0,
    leftStripAppIconTwoIconHorizontalSpacing: -4.0,
    leftStripAppIconThreeIconHorizontalSpacing: -22.0,
    leftStripTiltLeftBaseAlpha: 0.1,
    leftStripTiltLeftStepValue: 0.1,
    leftStripTiltRightBaseAlpha: 0.1,
    leftStripTiltRightStepValue: 16.0,
    leftChameleonLeftBaseAlpha: 0.3,
    leftChameleonLeftStepValue: 0.3,
    leftChameleonRightBaseAlpha: 0.3,
    leftChameleonRightStepValue: 0.1,
    appIconSize: 40.0,
    appIconVariantSize: 128.0,
    appIconHoverScaleDistance: 5.0,
    appIconShadowBlurRadius: 12.0,
    missionControlAppIconSize: 9.0,
    missionControlAppIconShadowBlurRadius: 9.0,
    animationSpeed: 1.0,
    autoHideDelay: 0.15,
    autoHideOverlapThreshold: 30.0,
    pileRotation: 75.0,
    pilePerspectiveDistance: -1750.0,
    stripCornerRadius: 16.0,
    stripHoverScaleDistance: 16.0,
    stripClickDownScaleDistance: 16.0,
    stripClickSessionTimeout: 1.25,
    stripWindowShadowDensityMultiplier: 1.0,
    tiledWindowSpacing: 8.0,
    tilingSoftHotzoneDelay: 0.2,
    tilingSoftHotzoneSize: 20.0,
    inlineAppExposeIconSize: 24.0,
    inlineAppExposeMaximumItemHeight: 107.0,
    inlineAppExposeStageMinimumHorizontalDistance: 80.0,
    inlineAppExposeStripEdgeHorizontalInset: 32.0,
    inlineAppExposeStripPileHorizontalSpacing: 48.0,
    inlineAppExposeStripPileVerticalSpacing: 32.0,
    tilingHotzoneDelay: 0.0,
    hiddenStripPeekWidth: 0.0,

    leftStripPileMaximumWindowCount: 3,
    caContextPoolLimit: 5,
    leftStripMinimumRowCount: 4,
    leftStripMaximumRowCount: 6,
    inlineAppExposeMaximumColumnCount: 3,

    appWindowGroupingBehavior: AppWindowGroupingBehavior.ALL_WINDOWS,
    stageManagerMinimizationBehavior: StageManagerMinimizationBehavior.STRIP,

    enableStageManagerClickToEmptyStage: true,
    enableTiledWindowMargins: true,
    enableShiftClickToAddToSet: true,
    enableStripShadows: true,
    pileShouldIgnoreHDR: true,
    autoHideWhenOccluded: true,
    enableInlineAppExpose: true,
    enableStrip3DTransform: true,
    enableTilingByEdgeDrag: true,
    enableStripCornerRadius: true,
    orderTilingUIAboveTarget: true,
    enableTopTilingByEdgeDrag: true,
    enableStripMostlyOccludedFlag: true,
    enableStripSourceAtopBlending: true,
    enableTilingOptionAccelerator: true,
    shouldPersistLeftStripOrdering: true,
    enableStandardClickToShowDesktop: true,
    enableStripShadowsInnerRimRadiusScaling: true,

    enableStageManagerHotKey: false,
    enableStageManagerGlobally: false,
    enableStageManagerExposeWindowCycling: false,
    adjustTilingHotzonesToAvoidDockHotzones: false,
    stageManagerEverEnabled: false,
    stageManagerHideWidgets: false,
    showTiledWindowBorder: false,
    standardHideWidgets: false,
    enableAutohideHotKey: false,
    enableAppStickyHotKey: false,
    enableSystemStickyHotKey: false,
    disableTilingAnimations: false,
    standardHideDesktopIcons: false,
    enableMissionControlHotKey: false,
    orderAllWindowsLimitFrontSpace: false,
    enableStripShadowsRadiusScaling: false,
    pilePerspectiveDistanceOverride: false,
    hasDisplayedShowDesktopEducation: false,
    autoHide: false,
    enableStripShadowsOuterRimRadiusScaling: false,

    // §4.4 special case: helper 0x7ffd08f3c7b2 returns true even though an
    // earlier summary grouped the name with false defaults.
    hideDesktop: true,
});

export const PREFERENCE_SCHEMA_VERSION = 1;

function toWindowID(value) {
    if (value === null || value === undefined)
        throw new TypeError('Stage Manager window id is required');
    const id = String(value);
    if (id.length === 0)
        throw new TypeError('Stage Manager window id cannot be empty');
    return id;
}

function sanitizePreferences(input = {}) {
    const out = {};
    for (const [key, fallback] of Object.entries(DEFAULT_PREFERENCES)) {
        const value = input[key];
        if (typeof fallback === 'number') {
            if (typeof value === 'number' && Number.isFinite(value))
                out[key] = value;
        } else if (typeof fallback === 'boolean') {
            if (typeof value === 'boolean')
                out[key] = value;
        }
    }
    return out;
}

function normalizeStableSequence(value) {
    const number = Number(value);
    return Number.isInteger(number) && number >= 0 ? number : null;
}

function normalizePid(value) {
    const number = Number(value);
    return Number.isInteger(number) && number > 0 ? number : null;
}

function normalizeWmClass(value) {
    return value === null || value === undefined ? '' : String(value);
}

function cloneWindowRecord(record) {
    const out = {
        id: toWindowID(record.id),
        appId: record.appId === null || record.appId === undefined
            ? `window:${toWindowID(record.id)}`
            : String(record.appId),
        title: record.title === undefined ? '' : String(record.title),
        workspaceId: record.workspaceId === null || record.workspaceId === undefined
            ? null
            : String(record.workspaceId),
        minimized: Boolean(record.minimized),
        maximized: Boolean(record.maximized),
        fullscreen: Boolean(record.fullscreen),
    };
    const stableSequence = normalizeStableSequence(record.stableSequence);
    if (stableSequence !== null)
        out.stableSequence = stableSequence;
    const pid = normalizePid(record.pid);
    if (pid !== null)
        out.pid = pid;
    const wmClass = normalizeWmClass(record.wmClass);
    if (wmClass)
        out.wmClass = wmClass;
    return out;
}

/**
 * Per-workspace Stage Manager container state.
 *
 * Verified shape anchor (stage-manager-full.md §Y):
 *   Space -> Strip -> Pile -> WindowIDs
 * and the user-window-set registry (§Q.4). A pile/stage in this class is a
 * user-visible window container; `windowIDs` is kept in stable z-order.
 *
 * Multi-app merging is represented by allowing a stage to contain windows from
 * several app ids. The separate Apple GroupWindowSet / UserWindowSet dual
 * registry is not copied until its exact promotion rules are verified.
 */
export class StageManagerCore {
    constructor({spaceId = 'workspace-0', preferences = {}} = {}) {
        this.spaceId = String(spaceId);
        this.preferences = {...DEFAULT_PREFERENCES, ...sanitizePreferences(preferences)};
        this._stages = [];
        this._windows = new Map();
        this._windowStages = new Map();
        this._currentStageID = null;
        this._nextStageID = 1;
        // Apple's strip is an MRU list of background piles; the current Stage
        // is never shown as a thumbnail. Activity is runtime-only and is
        // reconstructed from Stage order when a saved workspace is restored.
        this._stageActivity = new Map();
        this._activitySeq = 0;
        this._emptyReturnStageID = null;
    }

    get currentStageID() {
        return this._currentStageID;
    }

    get windowCount() {
        return this._windows.size;
    }

    get stageCount() {
        return this._stages.length;
    }

    getStages() {
        return this._stages.map(stage => ({
            id: stage.id,
            windowIDs: [...stage.windowIDs],
            keepEmpty: Boolean(stage.keepEmpty),
        }));
    }

    _touchStage(stage) {
        if (!stage)
            return;
        this._stageActivity.set(stage.id, ++this._activitySeq);
    }

    _discardIntentionalEmptyStage(stageID) {
        if (!stageID)
            return false;
        const stage = this._findStage(stageID);
        if (!stage || !stage.keepEmpty || !stage.desktopPeek ||
            stage.windowIDs.length > 0)
            return false;
        if (this._emptyReturnStageID === stageID)
            this._emptyReturnStageID = null;
        this._removeStage(stageID);
        return true;
    }

    /**
     * Apple Stage Manager shows the *other* recent window groups in the left
     * strip; the active Stage lives on the desktop and must not be duplicated
     * as a thumbnail. Intentional empty desktop stages are not recent groups.
     */
    getStripStages() {
        const current = this._currentStageID;
        return this._stages
            .filter(stage => stage.id !== current && stage.windowIDs.length > 0)
            .slice()
            .sort((a, b) =>
                (this._stageActivity.get(b.id) ?? 0) -
                (this._stageActivity.get(a.id) ?? 0))
            .map(stage => ({
                id: stage.id,
                windowIDs: [...stage.windowIDs],
                keepEmpty: false,
            }));
    }

    getCurrentStage() {
        if (this._currentStageID === null)
            return null;
        const stage = this._findStage(this._currentStageID);
        return stage
            ? {
                id: stage.id,
                windowIDs: [...stage.windowIDs],
                keepEmpty: Boolean(stage.keepEmpty),
            }
            : null;
    }

    getWindow(windowID) {
        const record = this._windows.get(toWindowID(windowID));
        return record ? {...record} : null;
    }

    getStageIDForWindow(windowID) {
        return this._windowStages.get(toWindowID(windowID)) ?? null;
    }

    getWindowIDsForStage(stageID) {
        const stage = this._findStage(stageID);
        return stage ? [...stage.windowIDs] : [];
    }

    _findStage(stageID) {
        return this._stages.find(stage => stage.id === stageID) ?? null;
    }

    _newStage({isCurrent = false, keepEmpty = false, desktopPeek = false} = {}) {
        const stage = {
            id: `stage-${this._nextStageID++}`,
            windowIDs: [],
            keepEmpty: Boolean(keepEmpty),
            desktopPeek: Boolean(desktopPeek),
        };
        this._stages.unshift(stage);
        this._touchStage(stage);
        if (isCurrent || this._currentStageID === null)
            this._currentStageID = stage.id;
        return stage;
    }

    _stageContainingApp(appId) {
        return this._stages.find(stage =>
            stage.windowIDs.some(windowID =>
                this._windows.get(windowID)?.appId === appId)) ?? null;
    }

    _removeStage(stageID) {
        const index = this._stages.findIndex(stage => stage.id === stageID);
        if (index === -1)
            return null;
        const [stage] = this._stages.splice(index, 1);
        if (this._currentStageID === stageID) {
            this._currentStageID = this._stages.length > 0
                ? this._stages[0].id
                : null;
        }
        return stage;
    }

    _detachWindow(windowID) {
        const previousStageID = this._windowStages.get(windowID) ?? null;
        if (previousStageID === null)
            return null;

        const stage = this._findStage(previousStageID);
        if (stage) {
            const index = stage.windowIDs.indexOf(windowID);
            if (index !== -1)
                stage.windowIDs.splice(index, 1);
            if (stage.windowIDs.length === 0 && !stage.keepEmpty)
                this._removeStage(stage.id);
        }
        this._windowStages.delete(windowID);
        return previousStageID;
    }

    _chooseStageForWindow(record, {activate = true, createStage = true} = {}) {
        const grouping = this.preferences.appWindowGroupingBehavior;
        const currentStage = this._currentStageID === null
            ? null
            : this._findStage(this._currentStageID);

        if (this._stages.length === 0)
            return {stage: this._newStage({isCurrent: true}), createdStage: true};

        if (grouping === AppWindowGroupingBehavior.ALL_WINDOWS) {
            // The reverse specification confirms that all windows of one app
            // share a stage, but does not spell out the first-window transition.
            // Keep runtime adoption consistent with seed(): reuse the current
            // or existing stage for this app, and give a previously unseen app
            // its own stage. Merging every new app into the current stage would
            // collapse all apps into one stage and diverge from seed().
            if (currentStage && currentStage.windowIDs.some(windowID =>
                this._windows.get(windowID)?.appId === record.appId))
                return {stage: currentStage, createdStage: false};

            const existing = this._stageContainingApp(record.appId);
            if (existing)
                return {stage: existing, createdStage: false};
            return {
                stage: this._newStage({isCurrent: createStage && activate}),
                createdStage: true,
            };
        }

        if (grouping === AppWindowGroupingBehavior.SINGLE_WINDOW) {
            const stage = createStage
                ? this._newStage({isCurrent: activate})
                : this._newStage();
            return {stage, createdStage: true};
        }

        // PROVISIONAL: Apple's exact singleWindowWithPromotion trigger is not
        // reconstructed in stage-manager-full.md. The current LinuxHub rule
        // keeps the first window alone, then promotes a second window into
        // that same one-window stage for the app.
        const singleWindowStage = this._stages.find(stage =>
            stage.windowIDs.length === 1 &&
            this._windows.get(stage.windowIDs[0])?.appId === record.appId);
        if (singleWindowStage)
            return {stage: singleWindowStage, createdStage: false};

        const stage = createStage
            ? this._newStage({isCurrent: activate})
            : this._newStage();
        return {stage, createdStage: true};
    }

    /**
     * Replace the state with an initial snapshot. All windows of the same app
     * are represented by one stage under the verified ALL_WINDOWS default.
     * The focused app's stage becomes current; remaining stages are ordered by
     * the input order (normally most-recently-used first).
     */
    seed(windows, {focusedWindowID = null} = {}) {
        this._stages = [];
        this._windows.clear();
        this._windowStages.clear();
        this._currentStageID = null;
        this._nextStageID = 1;
        this._stageActivity.clear();
        this._activitySeq = 0;
        this._emptyReturnStageID = null;

        const records = windows.map(cloneWindowRecord);
        const focusedID = focusedWindowID === null ? null : toWindowID(focusedWindowID);
        const groups = [];
        const byApp = new Map();

        for (const record of records) {
            if (this._windows.has(record.id))
                continue;
            this._windows.set(record.id, record);

            if (this.preferences.appWindowGroupingBehavior ===
                AppWindowGroupingBehavior.SINGLE_WINDOW) {
                groups.push({records: [record], focused: record.id === focusedID});
                continue;
            }

            if (!byApp.has(record.appId)) {
                const group = {records: [], focused: false};
                byApp.set(record.appId, group);
                groups.push(group);
            }
            const group = byApp.get(record.appId);
            group.records.push(record);
            if (record.id === focusedID)
                group.focused = true;
        }

        groups.sort((a, b) => Number(b.focused) - Number(a.focused));
        let focusedStageID = null;
        for (const group of groups.reverse()) {
            const stage = this._newStage();
            for (const record of group.records) {
                stage.windowIDs.push(record.id);
                this._windowStages.set(record.id, stage.id);
                if (record.id === focusedID)
                    focusedStageID = stage.id;
            }
        }
        this._currentStageID = focusedStageID ??
            (this._stages.length > 0 ? this._stages[0].id : null);
        // Preserve input recency order: the first Stage is the most recent.
        this._stageActivity.clear();
        this._activitySeq = 0;
        for (let i = this._stages.length - 1; i >= 0; i--)
            this._touchStage(this._stages[i]);
        return this.getCurrentStage();
    }

    addWindow(record, {activate = true} = {}) {
        const clean = cloneWindowRecord(record);
        const existing = this._windows.get(clean.id);
        if (existing) {
            Object.assign(existing, clean);
            const stageID = this._windowStages.get(clean.id) ?? null;
            if (stageID)
                this._touchStage(this._findStage(stageID));
            return {
                windowID: clean.id,
                stageID,
                previousStageID: this._currentStageID,
                currentStageID: this._currentStageID,
                createdStage: false,
                switched: false,
            };
        }

        const previousStageID = this._currentStageID;
        this._windows.set(clean.id, clean);
        const {stage, createdStage} = this._chooseStageForWindow(clean, {activate});
        if (stage.keepEmpty)
            stage.keepEmpty = false;
        stage.windowIDs.push(clean.id);
        this._windowStages.set(clean.id, stage.id);
        this._touchStage(stage);

        if (activate && (createdStage || stage.id !== previousStageID))
            this._currentStageID = stage.id;
        if (activate && previousStageID && previousStageID !== stage.id)
            this._discardIntentionalEmptyStage(previousStageID);

        return {
            windowID: clean.id,
            stageID: stage.id,
            previousStageID,
            currentStageID: this._currentStageID,
            createdStage,
            switched: previousStageID !== this._currentStageID,
        };
    }

    removeWindow(windowID) {
        const id = toWindowID(windowID);
        if (!this._windows.has(id))
            return null;
        const previousCurrentStageID = this._currentStageID;
        const previousStageID = this._detachWindow(id);
        this._windows.delete(id);
        return {
            windowID: id,
            previousStageID,
            previousCurrentStageID,
            currentStageID: this._currentStageID,
        };
    }

    closeWindow(windowID) {
        return this.removeWindow(windowID);
    }

    activateWindow(windowID) {
        const id = toWindowID(windowID);
        const targetStageID = this._windowStages.get(id);
        if (!targetStageID)
            return null;
        const previousStageID = this._currentStageID;
        this._currentStageID = targetStageID;
        this._touchStage(this._findStage(targetStageID));
        if (previousStageID && previousStageID !== targetStageID)
            this._discardIntentionalEmptyStage(previousStageID);
        return {
            windowID: id,
            previousStageID,
            currentStageID: targetStageID,
            switched: previousStageID !== targetStageID,
        };
    }

    switchStage(stageID) {
        const target = this._findStage(stageID);
        if (!target)
            return null;
        const previousStageID = this._currentStageID;
        const previousWindowIDs = previousStageID === null
            ? []
            : this.getWindowIDsForStage(previousStageID);
        this._currentStageID = target.id;
        this._touchStage(target);
        if (previousStageID && previousStageID !== target.id)
            this._discardIntentionalEmptyStage(previousStageID);
        return {
            previousStageID,
            currentStageID: target.id,
            previousWindowIDs,
            currentWindowIDs: [...target.windowIDs],
            switched: previousStageID !== target.id,
        };
    }

    cycleStage(direction = 1) {
        const count = this._stages.length;
        if (count === 0)
            return null;
        const currentIndex = this._stages.findIndex(
            stage => stage.id === this._currentStageID,
        );
        const nextIndex = resolveCycleIndex(currentIndex, count, direction);
        if (nextIndex < 0)
            return null;
        const result = this.switchStage(this._stages[nextIndex].id);
        if (!result)
            return null;
        return {
            ...result,
            direction: Number(direction) < 0 ? -1 : 1,
            fromIndex: currentIndex,
            toIndex: nextIndex,
        };
    }

    // Frontmost-app window cycling adapter. The recovered SkyLight action
    // names distinguish frontmost-app cycling from global stage cycling, but
    // the exact per-window eligibility rules are not recovered. This LinuxHub
    // adapter cycles the visible (non-minimized) windows of the current stage.
    cycleWindow(currentWindowID = null, direction = 1) {
        const stage = this.getCurrentStage();
        if (!stage)
            return null;
        const candidates = stage.windowIDs.filter(windowID => {
            const record = this._windows.get(windowID);
            return record && !record.minimized;
        });
        if (candidates.length === 0)
            return null;

        const requested = currentWindowID === null || currentWindowID === undefined
            ? null
            : String(currentWindowID);
        const currentIndex = requested === null
            ? -1
            : candidates.indexOf(requested);
        const nextIndex = resolveCycleIndex(
            currentIndex, candidates.length, direction);
        if (nextIndex < 0)
            return null;

        const nextID = candidates[nextIndex];
        this._currentStageID = stage.id;
        return {
            windowID: nextID,
            previousWindowID: requested,
            previousStageID: stage.id,
            currentStageID: stage.id,
            direction: Number(direction) < 0 ? -1 : 1,
            fromIndex: currentIndex,
            toIndex: nextIndex,
            switched: nextID !== requested,
        };
    }

    /**
     * Activate an existing intentional empty stage, or create one. Apple's
     * enableStageManagerClickToEmptyStage default is true, but the reverse
     * document does not contain the exact desktop-click policy. This API is
     * therefore the LinuxHub mechanism; callers remain responsible for
     * invoking it only from the intended desktop gesture.
     */
    showEmptyStage({activate = true, desktopPeek = false} = {}) {
        const existing = this._stages.find(stage =>
            stage.keepEmpty && stage.windowIDs.length === 0);
        if (existing && desktopPeek)
            existing.desktopPeek = true;
        const previousStageID = this._currentStageID;
        if (existing) {
            if (previousStageID && previousStageID !== existing.id)
                this._emptyReturnStageID = previousStageID;
            if (activate) {
                this._currentStageID = existing.id;
                this._touchStage(existing);
            }
            return {
                stageID: existing.id,
                previousStageID,
                currentStageID: activate ? existing.id : previousStageID,
                created: false,
                switched: activate && previousStageID !== existing.id,
            };
        }

        if (previousStageID)
            this._emptyReturnStageID = previousStageID;
        const stage = this._newStage({
            isCurrent: activate,
            keepEmpty: true,
            desktopPeek,
        });
        return {
            stageID: stage.id,
            previousStageID,
            currentStageID: activate ? stage.id : previousStageID,
            created: true,
            switched: activate && previousStageID !== stage.id,
        };
    }

    /**
     * Apple's desktop click is a toggle: the first click hides the current
     * group into the strip and shows an empty Stage; the next click restores
     * that previous group. `showEmptyStage` remains the explicit non-toggle
     * API used by older callers.
     */
    toggleEmptyStage() {
        const current = this._currentStageID === null
            ? null
            : this._findStage(this._currentStageID);
        if (current && current.keepEmpty && current.windowIDs.length === 0) {
            let target = this._emptyReturnStageID
                ? this._findStage(this._emptyReturnStageID)
                : null;
            if (!target || target.id === current.id || target.windowIDs.length === 0) {
                target = this._stages
                    .filter(stage =>
                        stage.id !== current.id && stage.windowIDs.length > 0)
                    .slice()
                    .sort((a, b) =>
                        (this._stageActivity.get(b.id) ?? 0) -
                        (this._stageActivity.get(a.id) ?? 0))[0] ?? null;
            }
            if (!target)
                return null;
            const previousStageID = current.id;
            this._currentStageID = target.id;
            this._touchStage(target);
            this._emptyReturnStageID = null;
            this._removeStage(previousStageID);
            return {
                stageID: target.id,
                previousStageID,
                currentStageID: target.id,
                created: false,
                restored: true,
                switched: true,
            };
        }

        const previousStageID = this._currentStageID;
        const result = this.showEmptyStage({desktopPeek: true});
        if (!result)
            return null;
        if (previousStageID && previousStageID !== result.stageID)
            this._emptyReturnStageID = previousStageID;
        return {...result, restored: false};
    }

    reorderStage(stageID, targetIndex) {
        const fromIndex = this._stages.findIndex(stage => stage.id === stageID);
        if (fromIndex === -1)
            return null;
        const requested = Number(targetIndex);
        if (!Number.isFinite(requested))
            return null;
        const toIndex = Math.max(0, Math.min(this._stages.length - 1, Math.trunc(requested)));
        if (toIndex === fromIndex)
            return {stageID, fromIndex, toIndex};
        const [stage] = this._stages.splice(fromIndex, 1);
        this._stages.splice(toIndex, 0, stage);
        return {stageID, fromIndex, toIndex};
    }

    mergeStages(sourceStageID, targetStageID) {
        if (sourceStageID === targetStageID)
            return null;
        const source = this._findStage(sourceStageID);
        const target = this._findStage(targetStageID);
        if (!source || !target)
            return null;

        const sourceWasCurrent = this._currentStageID === source.id;
        for (const windowID of source.windowIDs) {
            if (!target.windowIDs.includes(windowID))
                target.windowIDs.push(windowID);
            this._windowStages.set(windowID, target.id);
        }
        if (target.windowIDs.length > 0)
            target.keepEmpty = false;
        source.windowIDs = [];
        this._removeStage(source.id);
        if (sourceWasCurrent)
            this._currentStageID = target.id;
        return {targetStageID: target.id, windowIDs: [...target.windowIDs]};
    }

    moveWindowToStage(windowID, targetStageID, {activate = true} = {}) {
        const id = toWindowID(windowID);
        const target = this._findStage(targetStageID);
        if (!target || !this._windows.has(id))
            return null;

        const oldStageID = this._windowStages.get(id) ?? null;
        if (oldStageID === target.id)
            return {windowID: id, fromStageID: oldStageID, toStageID: target.id};

        const oldStageWasCurrent = this._currentStageID === oldStageID;
        this._detachWindow(id);
        if (target.keepEmpty)
            target.keepEmpty = false;
        target.windowIDs.push(id);
        this._windowStages.set(id, target.id);
        this._touchStage(target);
        if (activate && (this._currentStageID === null || oldStageWasCurrent))
            this._currentStageID = target.id;

        return {windowID: id, fromStageID: oldStageID, toStageID: target.id};
    }

    /**
     * Detach one window from its Stage and create a new Stage for it. Used by
     * the strip drop zone: dropping a window on blank strip space makes a new
     * background Stage without artificially switching the central Stage.
     */
    moveWindowToNewStage(windowID, {activate = false} = {}) {
        const id = toWindowID(windowID);
        if (!this._windows.has(id))
            return null;
        const oldStageID = this._windowStages.get(id) ?? null;
        this._detachWindow(id);
        const stage = this._newStage({isCurrent: Boolean(activate)});
        if (stage.keepEmpty)
            stage.keepEmpty = false;
        stage.windowIDs.push(id);
        this._windowStages.set(id, stage.id);
        this._touchStage(stage);
        return {
            windowID: id,
            fromStageID: oldStageID,
            toStageID: stage.id,
            targetStageID: stage.id,
            currentStageID: this._currentStageID,
            createdStage: true,
        };
    }

    setWindowState(windowID, patch = {}) {
        const record = this._windows.get(toWindowID(windowID));
        if (!record)
            return false;
        if (typeof patch.minimized === 'boolean')
            record.minimized = patch.minimized;
        if (typeof patch.maximized === 'boolean')
            record.maximized = patch.maximized;
        if (typeof patch.fullscreen === 'boolean')
            record.fullscreen = patch.fullscreen;
        if (patch.title !== undefined)
            record.title = String(patch.title);
        if (patch.appId !== undefined)
            record.appId = String(patch.appId);
        if (patch.stableSequence !== undefined) {
            const stableSequence = normalizeStableSequence(patch.stableSequence);
            if (stableSequence === null)
                delete record.stableSequence;
            else
                record.stableSequence = stableSequence;
        }
        if (patch.pid !== undefined) {
            const pid = normalizePid(patch.pid);
            if (pid === null)
                delete record.pid;
            else
                record.pid = pid;
        }
        if (patch.wmClass !== undefined) {
            const wmClass = normalizeWmClass(patch.wmClass);
            if (wmClass)
                record.wmClass = wmClass;
            else
                delete record.wmClass;
        }
        return true;
    }

    pruneMissingWindows(liveIDs) {
        const live = new Set([...liveIDs].map(toWindowID));
        const removed = [];
        for (const id of [...this._windows.keys()]) {
            if (!live.has(id)) {
                this.removeWindow(id);
                removed.push(id);
            }
        }
        return removed;
    }

    setPreferences(patch = {}) {
        const sanitized = sanitizePreferences(patch);
        Object.assign(this.preferences, sanitized);
        return {...this.preferences};
    }

    toJSON() {
        return {
            version: PREFERENCE_SCHEMA_VERSION,
            spaceId: this.spaceId,
            preferences: {...this.preferences},
            nextStageID: this._nextStageID,
            currentStageID: this._currentStageID,
            stages: this.getStages(),
            windows: [...this._windows.values()].map(record => ({...record})),
        };
    }

    static fromJSON(data) {
        const core = new StageManagerCore({
            spaceId: data?.spaceId ?? 'workspace-0',
            preferences: data?.preferences ?? {},
        });
        const stageIDs = new Map();
        const stages = Array.isArray(data?.stages) ? data.stages : [];
        for (const rawStage of stages) {
            const stage = {
                id: String(rawStage.id),
                windowIDs: [],
                keepEmpty: Boolean(rawStage.keepEmpty),
                desktopPeek: Boolean(rawStage.desktopPeek),
            };
            core._stages.push(stage);
            stageIDs.set(stage.id, stage);
        }
        const windows = Array.isArray(data?.windows) ? data.windows : [];
        for (const rawRecord of windows) {
            const record = cloneWindowRecord(rawRecord);
            core._windows.set(record.id, record);
        }
        for (const rawStage of stages) {
            const stage = stageIDs.get(String(rawStage.id));
            for (const rawID of rawStage.windowIDs ?? []) {
                const id = toWindowID(rawID);
                if (!core._windows.has(id) || stage.windowIDs.includes(id))
                    continue;
                stage.windowIDs.push(id);
                core._windowStages.set(id, stage.id);
            }
        }
        core._currentStageID = stageIDs.has(String(data?.currentStageID))
            ? String(data.currentStageID)
            : (core._stages.length > 0 ? core._stages[0].id : null);
        const next = Number(data?.nextStageID);
        core._nextStageID = Number.isInteger(next) && next > 0
            ? next
            : core._stages.length + 1;
        core._stageActivity.clear();
        core._activitySeq = 0;
        for (let i = core._stages.length - 1; i >= 0; i--)
            core._touchStage(core._stages[i]);
        return core;
    }
}

export const STAGE_LOCK_STATE_VERSION = 1;

/**
 * Build the plain, GObject-free state kept across a GNOME Shell lock-screen
 * disable/enable cycle. GNOME Shell 46 disables user extensions while the
 * unlock-dialog session mode is active, so the extension instance has to
 * preserve grouping and selection before runtime.disable() restores windows.
 */
export function createStageManagerLockState(workspaces = []) {
    const byWorkspace = new Map();
    for (const entry of Array.isArray(workspaces) ? workspaces : []) {
        const workspaceIndex = Number(entry?.workspaceIndex);
        if (!Number.isInteger(workspaceIndex) || workspaceIndex < 0)
            continue;
        const state = entry?.state;
        if (!state || !Array.isArray(state.stages) ||
            !Array.isArray(state.windows) || byWorkspace.has(workspaceIndex)) {
            continue;
        }
        // JSON round-trip removes accidental GObject references and gives the
        // lock state the same plain-data shape as StageManagerCore.toJSON().
        byWorkspace.set(workspaceIndex, JSON.parse(JSON.stringify(state)));
    }
    return {
        version: STAGE_LOCK_STATE_VERSION,
        workspaces: [...byWorkspace.entries()]
            .sort(([a], [b]) => a - b)
            .map(([workspaceIndex, state]) => ({workspaceIndex, state})),
    };
}

export function stageManagerLockStateMap(input) {
    const map = new Map();
    if (!input || input.version !== STAGE_LOCK_STATE_VERSION)
        return map;
    const clean = createStageManagerLockState(input.workspaces);
    for (const entry of clean.workspaces)
        map.set(entry.workspaceIndex, entry.state);
    return map;
}

function findUniqueUnusedWindow(records, usedIDs, predicate) {
    let match = null;
    for (const record of records) {
        if (usedIDs.has(record.id) || !predicate(record))
            continue;
        if (match)
            return null;
        match = record;
    }
    return match;
}

function collectLiveWindowRecords(liveRecords) {
    const records = [];
    for (const rawRecord of Array.isArray(liveRecords) ? liveRecords : []) {
        if (!rawRecord || rawRecord.id === null ||
            rawRecord.id === undefined || String(rawRecord.id).length === 0) {
            continue;
        }
        records.push(cloneWindowRecord(rawRecord));
    }
    return records;
}

/**
 * Number of saved windows that cannot yet be matched to a live GNOME window.
 * Runtime startup uses this to keep the persisted Stage map alive while apps
 * reconnect in a fresh GNOME Shell process, instead of pruning every Stage
 * before the first replacement window appears.
 */
export function remainingRestoredWindowCount(serialized, liveRecords) {
    if (!serialized || typeof serialized !== 'object' ||
        !Array.isArray(serialized.windows))
        return 0;
    const records = collectLiveWindowRecords(liveRecords);
    const remap = buildWindowIDRemap(serialized.windows, records);
    let remaining = 0;
    for (const raw of serialized.windows) {
        if (!raw || raw.id === null || raw.id === undefined ||
            String(raw.id).length === 0)
            continue;
        if (!remap.has(String(raw.id)))
            remaining++;
    }
    return remaining;
}

function buildWindowIDRemap(serializedWindows, liveRecords) {
    const remap = new Map();
    const usedLiveIDs = new Set();
    const liveByID = new Map(liveRecords.map(record => [record.id, record]));

    for (const raw of Array.isArray(serializedWindows) ? serializedWindows : []) {
        if (!raw || raw.id === null || raw.id === undefined)
            continue;
        const oldID = String(raw.id);
        const exact = liveByID.get(oldID);
        if (!exact)
            continue;
        const oldSequence = normalizeStableSequence(raw.stableSequence);
        const liveSequence = normalizeStableSequence(exact.stableSequence);
        // An X11 id can be reused by a different window. When both sides
        // expose Mutter's stable sequence, require it to agree before trusting
        // the numeric id alone.
        if (oldSequence !== null && liveSequence !== null &&
            oldSequence !== liveSequence)
            continue;
        remap.set(oldID, exact.id);
        usedLiveIDs.add(exact.id);
    }

    for (const raw of Array.isArray(serializedWindows) ? serializedWindows : []) {
        if (!raw || raw.id === null || raw.id === undefined)
            continue;
        const oldID = String(raw.id);
        if (remap.has(oldID))
            continue;

        let candidate = null;
        const sequence = normalizeStableSequence(raw.stableSequence);
        const sequencePid = normalizePid(raw.pid);
        const sequenceAppId = String(raw.appId ?? '');
        // Meta.Window.get_stable_sequence() is stable for a window object, but
        // its sequence range can restart in a fresh GNOME Shell process. Pair
        // it with the process/application identity so unrelated replacement
        // windows cannot steal a saved Stage when sequence numbers collide.
        if (sequence !== null && sequencePid !== null && sequenceAppId) {
            candidate = findUniqueUnusedWindow(
                liveRecords,
                usedLiveIDs,
                record => normalizeStableSequence(record.stableSequence) === sequence &&
                    normalizePid(record.pid) === sequencePid &&
                    String(record.appId ?? '') === sequenceAppId,
            );
        }

        if (!candidate) {
            const pid = normalizePid(raw.pid);
            const appId = String(raw.appId ?? '');
            const title = String(raw.title ?? '');
            const wmClass = normalizeWmClass(raw.wmClass);
            if (pid !== null && appId) {
                candidate = findUniqueUnusedWindow(
                    liveRecords,
                    usedLiveIDs,
                    record => normalizePid(record.pid) === pid &&
                        String(record.appId ?? '') === appId &&
                        (!wmClass || normalizeWmClass(record.wmClass) === wmClass) &&
                        String(record.title ?? '') === title,
                );
            }
        }

        if (!candidate) {
            const appId = String(raw.appId ?? '');
            const title = String(raw.title ?? '');
            if (appId && title) {
                candidate = findUniqueUnusedWindow(
                    liveRecords,
                    usedLiveIDs,
                    record => String(record.appId ?? '') === appId &&
                        String(record.title ?? '') === title,
                );
            }
        }

        if (!candidate)
            continue;
        remap.set(oldID, candidate.id);
        usedLiveIDs.add(candidate.id);
    }

    return remap;
}

/**
 * Build the authoritative old-window-id -> live-window-id map used by a
 * deferred restore. Runtime keeps the map so a window moved to another
 * workspace can be removed from the exact saved record even while other
 * windows are still reconnecting.
 */
export function buildRestoreWindowIDMap(serialized, liveRecords) {
    const windows = Array.isArray(serialized?.windows)
        ? serialized.windows
        : [];
    return buildWindowIDRemap(windows, collectLiveWindowRecords(liveRecords));
}

/**
 * Remove one exact saved window from a serialized workspace state, including
 * the stage membership and empty-stage cleanup rules of StageManagerCore.
 */
export function detachSavedWindow(serialized, windowID) {
    if (!serialized || typeof serialized !== 'object' ||
        !Array.isArray(serialized.windows) ||
        !Array.isArray(serialized.stages)) {
        return {state: serialized ?? null, removed: false, windowID: null};
    }
    const id = toWindowID(windowID);
    if (!id)
        return {state: serialized, removed: false, windowID: null};
    const next = JSON.parse(JSON.stringify(serialized));
    const index = next.windows.findIndex(raw =>
        raw && raw.id !== null && raw.id !== undefined &&
        String(raw.id) === id);
    if (index === -1)
        return {state: serialized, removed: false, windowID: id};

    next.windows.splice(index, 1);
    const currentStageID = next.currentStageID === null ||
        next.currentStageID === undefined
        ? null
        : String(next.currentStageID);
    const stages = [];
    let removedCurrentStage = false;
    for (const rawStage of next.stages) {
        if (!rawStage || typeof rawStage !== 'object')
            continue;
        const stage = {
            ...rawStage,
            id: String(rawStage.id),
            windowIDs: (Array.isArray(rawStage.windowIDs)
                ? rawStage.windowIDs
                : [])
                .map(rawID => String(rawID))
                .filter(rawID => rawID !== id),
        };
        if (stage.windowIDs.length === 0 && !stage.keepEmpty) {
            if (stage.id === currentStageID)
                removedCurrentStage = true;
            continue;
        }
        stages.push(stage);
    }
    next.stages = stages;
    if (removedCurrentStage) {
        next.currentStageID = stages.length > 0
            ? String(stages[0].id)
            : null;
    }
    return {state: next, removed: true, windowID: id};
}

function remapWindowIDsInState(source, idMap) {
    if (!source || idMap.size === 0)
        return source;
    const copy = JSON.parse(JSON.stringify(source));
    if (Array.isArray(copy.windows)) {
        copy.windows = copy.windows.map(raw => {
            if (!raw || raw.id === null || raw.id === undefined)
                return raw;
            const oldID = String(raw.id);
            return idMap.has(oldID) ? {...raw, id: idMap.get(oldID)} : raw;
        });
    }
    if (Array.isArray(copy.stages)) {
        copy.stages = copy.stages.map(stage => {
            const seen = new Set();
            const windowIDs = [];
            for (const rawID of Array.isArray(stage?.windowIDs) ? stage.windowIDs : []) {
                const oldID = String(rawID);
                const id = idMap.get(oldID) ?? oldID;
                if (seen.has(id))
                    continue;
                seen.add(id);
                windowIDs.push(id);
            }
            return {...stage, windowIDs};
        });
    }
    return copy;
}

/**
 * Reconcile a restored workspace core with the windows that still exist after
 * unlock or a Shell/extension lifecycle restart. Stage grouping and current
 * selection come from the saved state; closed windows are pruned, surviving
 * windows may be remapped to replacement ids when their stable identity is
 * unambiguous, live metadata is refreshed, and new windows use the normal
 * grouping rules without stealing the preserved current stage.
 */
export function restoreStageManagerCore(
    serialized,
    liveRecords,
    {spaceId = serialized?.spaceId ?? 'workspace-0', preferences = null} = {},
) {
    let source = null;
    if (serialized && typeof serialized === 'object' &&
        Array.isArray(serialized.stages) && Array.isArray(serialized.windows)) {
        source = {...serialized, spaceId: serialized.spaceId ?? spaceId};
    }

    const records = collectLiveWindowRecords(liveRecords);

    if (source) {
        const remap = buildWindowIDRemap(source.windows, records);
        source = remapWindowIDsInState(source, remap);
    }

    const core = source
        ? StageManagerCore.fromJSON(source)
        : new StageManagerCore({spaceId, preferences: preferences ?? {}});
    if (preferences)
        core.setPreferences(preferences);

    const liveIDs = new Set(records.map(record => record.id));
    core.pruneMissingWindows(liveIDs);
    for (const record of records) {
        if (core.getStageIDForWindow(record.id)) {
            core.setWindowState(record.id, {
                appId: record.appId,
                title: record.title,
                minimized: record.minimized,
                maximized: record.maximized,
                fullscreen: record.fullscreen,
                stableSequence: record.stableSequence,
                pid: record.pid,
                wmClass: record.wmClass,
            });
        } else {
            core.addWindow(record, {activate: false});
        }
    }
    return core;
}
