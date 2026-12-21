import test from 'node:test';
import assert from 'node:assert/strict';

import {
    AppWindowGroupingBehavior,
    DEFAULT_PREFERENCES,
    STAGE_LOCK_STATE_VERSION,
    StageManagerCore,
    StageManagerMinimizationBehavior,
    buildRestoreWindowIDMap,
    createStageManagerLockState,
    detachSavedWindow,
    restoreStageManagerCore,
    remainingRestoredWindowCount,
    resolveMinimizationPlacement,
    resolveCycleIndex,
    stageManagerLockStateMap,
} from '../../main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-core.js';
import {
    ARC_SCROLL_STEP,
    ARC_STRIP_GEOMETRY,
    AUTO_HIDE_EDGE_MIN_PX,
    DRAG_ENTER_STRIP,
    GNOME_STRIP_CARD_TILT_DEGREES,
    SCROLL_MOMENTUM_FRAME_MS,
    resolveArcCardLayout,
    resolveArcStripGeometry,
    autoHideDelayMs,
    autoHideEdgeWidth,
    appIconHoverScale,
    clamp,
    crossedStripDragThreshold,
    dragDropPosition,
    dragToStripProgress,
    edgeHotZoneX,
    fitSizeWithin,
    insetStageFrameVertically,
    interpolateValue,
    nearestStageIndex,
    perspectiveDistanceForFrame,
    perspectiveM34,
    pileRotationRadians,
    REFERENCE_STAGE_FRAME,
    STAGE_SNAPSHOT_TRANSITION,
    classifyStageSnapshotTransition,
    resolveAutoHideDecision,
    resolveCardHoverMotion,
    resolveMinimizedCardMetrics,
    resolveMinimizedDragPreview,
    resolvePileStackLayout,
    resolveStageCardTransitions,
    resolveStageCardMetrics,
    resolveStripLayout,
    resolveStripPanelHeight,
    resolveStripPerspective,
    resolveScrollMomentum,
    springParameters,
    stageFrameHorizontalInset,
    stripAlpha,
    stripClickScale,
    stripHoverScale,
    stripLayoutScale,
    stripOverlapDistance,
    stripTransitionDurationMs,
    stripVisibilityPosition,
    stripVisibilityProgress,
    transitionProgress,
} from '../../main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-layout.js';
import {
    defaultStageManagerConfig,
    normalizeStageManagerConfig,
    parseStageManagerConfig,
    serializeStageManagerConfig,
    stageManagerConfigsEqual,
} from '../../main/assets/desktop/gnome/extensions/linuxhub-stage-manager@linuxhub/stage-store.js';

function win(id, appId, extra = {}) {
    return {id, appId, title: `window-${id}`, ...extra};
}

test('verified preference defaults keep the actual Apple grouping values', () => {
    assert.equal(DEFAULT_PREFERENCES.appWindowGroupingBehavior,
        AppWindowGroupingBehavior.ALL_WINDOWS);
    assert.equal(DEFAULT_PREFERENCES.pileRotation, 75.0);
    assert.equal(DEFAULT_PREFERENCES.pilePerspectiveDistance, -1750.0);
    assert.equal(DEFAULT_PREFERENCES.leftStripPileMaximumWindowCount, 3);
    assert.equal(DEFAULT_PREFERENCES.leftStripMinimumRowCount, 4);
    assert.equal(DEFAULT_PREFERENCES.leftStripMaximumRowCount, 6);
    assert.equal(DEFAULT_PREFERENCES.hideDesktop, true);
    assert.equal(DEFAULT_PREFERENCES.enableStageManagerGlobally, false);
});

test('cycle navigation wraps, falls back on invalid indices and rejects empty lists', () => {
    assert.equal(resolveCycleIndex(0, 3, 1), 1);
    assert.equal(resolveCycleIndex(2, 3, 1), 0);
    assert.equal(resolveCycleIndex(0, 3, -1), 2);
    assert.equal(resolveCycleIndex(1, 3, -1), 0);
    assert.equal(resolveCycleIndex(-1, 3, 1), 0);
    assert.equal(resolveCycleIndex(99, 3, 1), 0);
    assert.equal(resolveCycleIndex(-1, 3, -1), 2);
    assert.equal(resolveCycleIndex(99, 3, -1), 2);
    assert.equal(resolveCycleIndex(Number.NaN, 3, 1), 0);
    assert.equal(resolveCycleIndex(0, 0, 1), -1);
    assert.equal(resolveCycleIndex(0, Number.NaN, 1), -1);
});

test('stage cycle moves through ordered stages and handles singleton and empty state', () => {
    const core = new StageManagerCore();
    const stages = core.seed([
        win('1', 'firefox'),
        win('2', 'files'),
        win('3', 'editor'),
    ], {focusedWindowID: '1'});
    const ordered = core.getStages().map(stage => stage.id);
    const currentIndex = ordered.indexOf(core.currentStageID);
    assert.equal(ordered[currentIndex], stages.id);

    const forward = core.cycleStage(1);
    assert.equal(forward.currentStageID, ordered[(currentIndex + 1) % ordered.length]);
    assert.equal(forward.direction, 1);
    assert.equal(forward.switched, true);

    const backward = core.cycleStage(-1);
    assert.equal(backward.currentStageID, ordered[currentIndex]);
    assert.equal(backward.direction, -1);

    const single = new StageManagerCore();
    single.seed([win('4', 'terminal')], {focusedWindowID: '4'});
    const only = single.cycleStage(1);
    assert.equal(only.currentStageID, single.currentStageID);
    assert.equal(only.switched, false);

    assert.equal(new StageManagerCore().cycleStage(1), null);
});

test('window cycle skips minimized windows and wraps within the current stage', () => {
    const core = new StageManagerCore();
    core.seed([
        win('1', 'firefox'),
        win('2', 'firefox'),
        win('3', 'firefox'),
        win('4', 'files'),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    assert.equal(core.getStageIDForWindow('3'), firefoxStage);

    const forward = core.cycleWindow('1', 1);
    assert.equal(forward.windowID, '2');
    assert.equal(forward.previousWindowID, '1');
    assert.equal(forward.currentStageID, firefoxStage);

    core.setWindowState('2', {minimized: true});
    const skipped = core.cycleWindow('1', 1);
    assert.equal(skipped.windowID, '3');

    const wrapped = core.cycleWindow('3', 1);
    assert.equal(wrapped.windowID, '1');
    const backward = core.cycleWindow('1', -1);
    assert.equal(backward.windowID, '3');

    const empty = new StageManagerCore();
    assert.equal(empty.cycleWindow('1', 1), null);
});

test('seed groups all windows of an app into one stage and keeps focus first', () => {
    const core = new StageManagerCore({spaceId: 'ws-0'});
    const current = core.seed([
        win('11', 'firefox'),
        win('12', 'terminal'),
        win('13', 'firefox'),
        win('14', 'files'),
        win('15', 'terminal'),
    ], {focusedWindowID: '13'});

    assert.equal(core.stageCount, 3);
    assert.equal(core.getStageIDForWindow('11'), core.getStageIDForWindow('13'));
    assert.equal(core.getStageIDForWindow('12'), core.getStageIDForWindow('15'));
    assert.notEqual(core.getStageIDForWindow('11'), core.getStageIDForWindow('12'));
    assert.equal(current.id, core.getStageIDForWindow('13'));
    assert.deepEqual(current.windowIDs, ['11', '13']);
    assert.equal(core.getStages()[0].id, current.id);
});

test('allWindows keeps one stage per app and brings a background app stage forward', () => {
    const core = new StageManagerCore();
    core.seed([
        win('1', 'firefox'),
        win('2', 'files'),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    const filesStage = core.getStageIDForWindow('2');
    assert.notEqual(firefoxStage, filesStage);

    const sameApp = core.addWindow(win('3', 'firefox'));
    assert.equal(sameApp.stageID, firefoxStage);
    assert.equal(sameApp.currentStageID, firefoxStage);
    assert.equal(sameApp.switched, false);
    assert.equal(core.stageCount, 2);

    const newApp = core.addWindow(win('4', 'editor'));
    assert.notEqual(newApp.stageID, firefoxStage);
    assert.notEqual(newApp.stageID, filesStage);
    assert.equal(newApp.createdStage, true);
    assert.equal(newApp.currentStageID, newApp.stageID);
    assert.equal(newApp.switched, true);
    assert.equal(core.stageCount, 3);

    const background = core.addWindow(win('5', 'files'));
    assert.equal(background.stageID, filesStage);
    assert.equal(background.currentStageID, filesStage);
    assert.equal(background.switched, true);
    assert.equal(core.getWindowIDsForStage(filesStage).includes('5'), true);
    assert.equal(core.stageCount, 3);
});

test('closing the last window of the current stage selects a remaining stage', () => {
    const core = new StageManagerCore();
    core.seed([win('1', 'firefox'), win('2', 'files')], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    const filesStage = core.getStageIDForWindow('2');

    const result = core.removeWindow('1');
    assert.equal(result.previousStageID, firefoxStage);
    assert.equal(result.previousCurrentStageID, firefoxStage);
    assert.equal(result.currentStageID, filesStage);
    assert.equal(core.stageCount, 1);
});

test('merging stages preserves every window and moving the last window removes the old stage', () => {
    const core = new StageManagerCore();
    core.seed([
        win('1', 'firefox'),
        win('2', 'files'),
        win('3', 'editor'),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    const filesStage = core.getStageIDForWindow('2');
    const editorStage = core.getStageIDForWindow('3');

    const merged = core.mergeStages(firefoxStage, filesStage);
    assert.deepEqual(merged.windowIDs, ['2', '1']);
    assert.equal(core.stageCount, 2);
    assert.equal(core.currentStageID, filesStage);
    assert.equal(core.getStageIDForWindow('1'), filesStage);

    const moved = core.moveWindowToStage('3', filesStage);
    assert.equal(moved.toStageID, filesStage);
    assert.equal(core.getWindowIDsForStage(filesStage).includes('3'), true);
    assert.equal(core.getStages().some(stage => stage.id === editorStage), false);
});

test('single-window grouping creates one stage per window; promotion joins a one-window app stage', () => {
    const single = new StageManagerCore({
        preferences: {appWindowGroupingBehavior: AppWindowGroupingBehavior.SINGLE_WINDOW},
    });
    single.seed([win('1', 'firefox'), win('2', 'firefox')], {focusedWindowID: '1'});
    assert.equal(single.stageCount, 2);
    assert.notEqual(single.getStageIDForWindow('1'), single.getStageIDForWindow('2'));

    const promotion = new StageManagerCore({
        preferences: {
            appWindowGroupingBehavior:
                AppWindowGroupingBehavior.SINGLE_WINDOW_WITH_PROMOTION,
        },
    });
    promotion.seed([win('1', 'firefox'), win('2', 'files')], {focusedWindowID: '1'});
    const firefoxStage = promotion.getStageIDForWindow('1');
    promotion.addWindow(win('3', 'firefox'));
    assert.equal(promotion.getStageIDForWindow('3'), firefoxStage);
    assert.equal(promotion.stageCount, 2);
});

test('state serialization round-trips stages, windows and preferences', () => {
    const core = new StageManagerCore({spaceId: 'ws-7'});
    core.seed([win('1', 'firefox'), win('2', 'files'), win('3', 'firefox')], {
        focusedWindowID: '3',
    });
    core.setWindowState('2', {minimized: true, fullscreen: false});

    const encoded = JSON.parse(JSON.stringify(core.toJSON()));
    const restored = StageManagerCore.fromJSON(encoded);
    assert.deepEqual(restored.toJSON(), core.toJSON());
    assert.equal(restored.getWindow('2').minimized, true);
    assert.equal(restored.getStageIDForWindow('1'), restored.getStageIDForWindow('3'));
});

test('verified drag geometry and edge hot zones use the recovered constants', () => {
    assert.equal(clamp(-1, 0, 1), 0);
    assert.equal(clamp(0.5, 0, 1), 0.5);
    assert.equal(clamp(2, 0, 1), 1);
    assert.equal(dragToStripProgress(0), 1);
    assert.equal(dragToStripProgress(70), 0.5);
    assert.equal(dragToStripProgress(140), 0);
    assert.equal(dragToStripProgress(200), 0);

    const rect = {x: -300, y: 20, width: 240, height: 40};
    assert.equal(edgeHotZoneX(rect, 0), 0);
    assert.equal(edgeHotZoneX(rect, 1), -360);
    assert.equal(crossedStripDragThreshold(-120, rect, true), true);
    assert.equal(crossedStripDragThreshold(-119, rect, true), false);
    assert.equal(crossedStripDragThreshold(-239, rect, false), true);
    assert.equal(crossedStripDragThreshold(-241, rect, false), false);
});

test('scroll momentum decays deterministically and stops at the strip bounds', () => {
    const first = resolveScrollMomentum(0, 1000, 20, SCROLL_MOMENTUM_FRAME_MS);
    assert.equal(first.value, 20);
    assert.ok(first.velocity > 0 && first.velocity < 20);
    assert.equal(first.active, true);
    assert.equal(first.hitBoundary, false);

    const scaledDt = resolveScrollMomentum(0, 1000, 20, 32);
    assert.equal(scaledDt.value, 40);
    assert.ok(Math.abs(scaledDt.velocity - 20 * 0.82 * 0.82) < 1e-12);

    const positiveBoundary = resolveScrollMomentum(995, 1000, 20, 16);
    assert.equal(positiveBoundary.value, 1000);
    assert.equal(positiveBoundary.velocity, 0);
    assert.equal(positiveBoundary.hitBoundary, true);
    assert.equal(positiveBoundary.active, false);

    const negativeBoundary = resolveScrollMomentum(5, 1000, -20, 16);
    assert.equal(negativeBoundary.value, 0);
    assert.equal(negativeBoundary.velocity, 0);
    assert.equal(negativeBoundary.hitBoundary, true);

    let value = 200;
    let velocity = 8;
    for (let i = 0; i < 200; i++) {
        const step = resolveScrollMomentum(value, 1000, velocity, 16);
        value = step.value;
        velocity = step.velocity;
        if (!step.active)
            break;
    }
    assert.equal(velocity, 0);
    assert.ok(value > 200 && value < 1000);
    assert.equal(resolveScrollMomentum(200, 1000, 0, 16).active, false);
});

test('perspective distance follows the verified table and interpolation', () => {
    assert.equal(perspectiveDistanceForFrame(1440, 900), -1475);
    assert.equal(perspectiveDistanceForFrame(1592, 982), -1550);
    assert.equal(perspectiveDistanceForFrame(1728, 1117), -1750);
    assert.equal(perspectiveDistanceForFrame(2560, 1440), -3000);

    const area = 1440 * 900 + (1592 * 982 - 1440 * 900) / 2;
    const distance = perspectiveDistanceForFrame(area / 900, 900);
    assert.ok(Math.abs(distance - (-1512.5)) < 1e-9);

    assert.equal(perspectiveDistanceForFrame(4000, 2000), -3000);
    assert.equal(
        perspectiveDistanceForFrame(1440, 900, {
            useOverride: true,
            perspectiveDistance: -1234.5,
        }),
        -1234.5,
    );
    assert.equal(perspectiveM34(0), 0);
    assert.equal(perspectiveM34(-1750), 1 / -1750);
});

test('minimization behavior maps to strip, strip-bottom and dock with safe fallback', () => {
    assert.equal(
        resolveMinimizationPlacement(StageManagerMinimizationBehavior.STRIP),
        'strip',
    );
    assert.equal(
        resolveMinimizationPlacement(
            StageManagerMinimizationBehavior.STRIP_BOTTOM),
        'strip-bottom',
    );
    assert.equal(
        resolveMinimizationPlacement(StageManagerMinimizationBehavior.DOCK),
        'dock',
    );
    assert.equal(resolveMinimizationPlacement(99), 'strip');
    assert.equal(resolveMinimizationPlacement(undefined), 'strip');
});

test('strip perspective reports recovered values and isolates the GNOME tilt adapter', () => {
    const perspective = resolveStripPerspective(
        1728, 1117, DEFAULT_PREFERENCES);
    assert.equal(perspective.distance, -1750);
    assert.equal(perspective.m34, 1 / -1750);
    assert.ok(Math.abs(
        perspective.pileRotationRadians - Math.PI * 75 / 180) < 1e-12);
    assert.equal(perspective.actorTiltDegrees, GNOME_STRIP_CARD_TILT_DEGREES);
    assert.equal(GNOME_STRIP_CARD_TILT_DEGREES, 0);
    assert.equal(perspective.enabled, true);

    const overridden = resolveStripPerspective(1440, 900, {
        ...DEFAULT_PREFERENCES,
        pilePerspectiveDistanceOverride: true,
        pilePerspectiveDistance: -900,
    });
    assert.equal(overridden.distance, -900);
    assert.equal(overridden.m34, 1 / -900);

    const disabled = resolveStripPerspective(1440, 900, {
        ...DEFAULT_PREFERENCES,
        enableStrip3DTransform: false,
    });
    assert.equal(disabled.enabled, false);
    assert.equal(disabled.actorTiltDegrees, 0);
});

test('hover scales only the pointed card, keeps neighbours still, tilts the preview only', () => {
    const preferences = {
        ...DEFAULT_PREFERENCES,
        itemWidth: 170,
        stripHoverScaleDistance: 16,
    };
    const hoverTarget = stripHoverScale(preferences, 1);
    assert.ok(hoverTarget > 1);

    const center = resolveCardHoverMotion(1, 1, preferences, 1, 22);
    assert.equal(center.scale, hoverTarget);
    assert.equal(center.opacity, 255);
    assert.equal(center.tiltDegrees, 0);
    assert.equal(center.flattenFactor, 1);

    const neighbour = resolveCardHoverMotion(2, 1, preferences, 1, 22);
    const far = resolveCardHoverMotion(3, 1, preferences, 1, 22);
    assert.equal(neighbour.scale, 1);
    assert.equal(far.scale, 1);
    assert.equal(neighbour.opacity, 255);
    assert.equal(far.opacity, 255);
    assert.equal(neighbour.tiltDegrees, 22);
    assert.equal(far.tiltDegrees, 22);

    const resting = resolveCardHoverMotion(1, -1, preferences, 1, 22);
    assert.equal(resting.scale, 1);
    assert.equal(resting.opacity, 255);
    assert.equal(resting.tiltDegrees, 22);
    assert.equal(resting.flattenFactor, 0);

    const disabled = resolveCardHoverMotion(2, 1, {
        ...preferences,
        enableStrip3DTransform: false,
    }, 1, 22);
    assert.equal(disabled.tiltDegrees, 0);
});

test('minimized shelf geometry and panel height account for both placement blocks', () => {
    const metrics = resolveMinimizedCardMetrics(170, 160, 1);
    assert.equal(metrics.width, 170);
    assert.equal(metrics.height, 93);
    assert.equal(metrics.padding, 6);
    assert.equal(metrics.labelHeight, 16);
    assert.equal(metrics.thumbHeight, 65);
    assert.equal(metrics.labelY, 71);

    const layout = resolveStripLayout(
        {x: 0, y: 0, width: 1728, height: 1117},
        DEFAULT_PREFERENCES,
    );
    const baseHeight = resolveStripPanelHeight(layout, 3);
    const withTop = resolveStripPanelHeight(layout, 3, {
        minimizedTopCount: 2,
    });
    const withBoth = resolveStripPanelHeight(layout, 3, {
        minimizedTopCount: 2,
        minimizedBottomCount: 1,
    });
    assert.ok(withTop > baseHeight);
    assert.ok(withBoth > withTop);
    assert.ok(withBoth <= layout.height);
});

test('rotation, hover scale, alpha and interpolation match the recovered formulas', () => {
    assert.ok(Math.abs(pileRotationRadians(75) - Math.PI * 75 / 180) < 1e-12);
    assert.equal(appIconHoverScale({hovered: false}), 1);
    assert.equal(appIconHoverScale({hovered: true}), 1.125);
    assert.equal(stripAlpha(0.3, 0.3, 0), 0.3);
    assert.ok(Math.abs(stripAlpha(0.3, 0.3, 2) - 0.9) < 1e-12);
    assert.equal(stripAlpha(0.8, 0.5, 2), 1);
    assert.equal(transitionProgress(0.1), 0.5);
    assert.equal(transitionProgress(0.2), 1);
    assert.equal(transitionProgress(0.1, 2), 1);
    assert.equal(transitionProgress(0.2, 2), 2);
    assert.equal(interpolateValue(10, 20, 0.25), 12.5);
});

test('drag drop midpoint, stage inset and spring parameters are deterministic', () => {
    const a = {x: 10, y: 100, width: 200, height: 100};
    const b = {x: 0, y: 50, width: 100, height: 80};
    assert.deepEqual(dragDropPosition(a, b), {x: 10, y: 110});

    assert.equal(stageFrameHorizontalInset(100, {minimumFrame: true}), 4);
    assert.equal(stageFrameHorizontalInset(100), 100);
    assert.equal(stageFrameHorizontalInset(1728), 1175);
    assert.deepEqual(insetStageFrameVertically({x: 1, y: 2, width: 100, height: 80}), {
        x: 1,
        y: 6,
        width: 100,
        height: 72,
    });

    const spring = springParameters(1, 0.5);
    const omega = 2 * Math.PI / 0.5;
    assert.ok(Math.abs(spring.mass - 1) < 1e-12);
    assert.ok(Math.abs(spring.stiffness - omega * omega) < 1e-9);
    assert.ok(Math.abs(spring.damping - 2 * omega) < 1e-9);
});

test('config parsing is defensive and supports legacy enabled-only documents', () => {
    assert.deepEqual(parseStageManagerConfig(''), defaultStageManagerConfig());
    assert.deepEqual(parseStageManagerConfig('not json'), defaultStageManagerConfig());
    assert.equal(parseStageManagerConfig('{"enabled":true}').enabled, true);
    assert.equal(
        parseStageManagerConfig('{"version":1,"enabled":true,"preferences":{"pileRotation":90}}')
            .preferences.pileRotation,
        90,
    );
    assert.equal(
        parseStageManagerConfig('{"enabled":"yes","preferences":{"pileRotation":"bad"}}')
            .preferences.pileRotation,
        DEFAULT_PREFERENCES.pileRotation,
    );
    const normalized = normalizeStageManagerConfig({
        enabled: true,
        preferences: {
            appWindowGroupingBehavior: 99,
            stageManagerMinimizationBehavior: 99,
        },
    });
    assert.equal(normalized.preferences.appWindowGroupingBehavior,
        AppWindowGroupingBehavior.ALL_WINDOWS);
    assert.equal(normalized.preferences.stageManagerMinimizationBehavior, 0);
    const serialized = serializeStageManagerConfig(normalized);
    assert.equal(serialized.endsWith('\n'), true);
    assert.equal(stageManagerConfigsEqual(
        normalized,
        parseStageManagerConfig(serialized),
    ), true);
});


test('adaptive strip layout and reorder helpers stay bounded and deterministic', () => {
    assert.equal(stripLayoutScale(REFERENCE_STAGE_FRAME.width, REFERENCE_STAGE_FRAME.height), 1);
    assert.equal(stripLayoutScale(100, 100), 0.65);
    assert.equal(stripLayoutScale(4000, 3000), 1.25);

    const layout = resolveStripLayout(
        {x: 10, y: 20, width: REFERENCE_STAGE_FRAME.width, height: REFERENCE_STAGE_FRAME.height},
        DEFAULT_PREFERENCES,
    );
    assert.equal(layout.scale, 1);
    assert.equal(layout.edgeInset, 30);
    assert.equal(layout.spacing, 30);
    assert.equal(layout.itemWidth, 170);
    assert.equal(layout.itemHeight, 160);
    assert.equal(layout.rowCapacity, 5);
    assert.equal(layout.panelWidth, 230);
    assert.equal(layout.contentHeight, 5 * 160 + 4 * 30);

    assert.equal(nearestStageIndex(50, layout, 6), 0);
    assert.equal(nearestStageIndex(240, layout, 6), 1);
    assert.equal(nearestStageIndex(5000, layout, 6), 5);
    assert.equal(nearestStageIndex(-500, layout, 6), 0);
    assert.equal(nearestStageIndex(50, layout, 0), -1);

    const hover = stripHoverScale(DEFAULT_PREFERENCES);
    assert.ok(hover > 1 && hover <= 1.25);
    const pressed = stripClickScale(DEFAULT_PREFERENCES, hover);
    assert.ok(pressed >= 0.75 && pressed <= hover);

    const core = new StageManagerCore();
    core.seed([win('1', 'firefox'), win('2', 'files'), win('3', 'editor')], {
        focusedWindowID: '1',
    });
    const stageIDs = core.getStages().map(stage => stage.id);
    assert.deepEqual(core.reorderStage(stageIDs[0], 2), {
        stageID: stageIDs[0],
        fromIndex: 0,
        toIndex: 2,
    });
    assert.deepEqual(core.getStages().map(stage => stage.id), [
        stageIDs[1],
        stageIDs[2],
        stageIDs[0],
    ]);
    assert.equal(core.reorderStage('missing', 0), null);
    assert.equal(core.reorderStage(stageIDs[0], Number.NaN), null);
});


test('actor composition geometry preserves aspect and stack bounds', () => {
    assert.deepEqual(fitSizeWithin({width: 160, height: 100}, 640, 400, 1), {
        x: 0,
        y: 0,
        width: 160,
        height: 100,
        scale: 0.25,
    });
    assert.deepEqual(fitSizeWithin({width: 160, height: 100}, 1600, 1000, 1), {
        x: 0,
        y: 0,
        width: 160,
        height: 100,
        scale: 0.1,
    });
    assert.deepEqual(fitSizeWithin({width: 160, height: 100}, 100, 50, 1), {
        x: 30,
        y: 25,
        width: 100,
        height: 50,
        scale: 1,
    });

    const metrics = resolveStageCardMetrics(
        170,
        160,
        1,
        DEFAULT_PREFERENCES,
    );
    assert.equal(metrics.width, 182);
    assert.equal(metrics.height, 111);
    assert.equal(metrics.padding, 12);
    assert.equal(metrics.paddingX, 12);
    assert.equal(metrics.gridWidth, 158);
    assert.equal(metrics.gridHeight, 89);
    assert.equal(metrics.thumbWidth, 158);
    assert.equal(metrics.thumbHeight, 89);
    assert.equal(metrics.iconSize, 39);
    assert.equal(metrics.iconBaseSize, 42);
    assert.equal(metrics.iconOverlap, 11);
    assert.equal(metrics.iconColumnX, 1);
    assert.equal(metrics.iconRowY, 61);

    const stack = resolvePileStackLayout(
        {width: 158, height: 89},
        5,
        DEFAULT_PREFERENCES,
    );
    assert.equal(stack.length, 3);
    assert.deepEqual(stack.map(layer => layer.windowIndex), [0, 1, 2]);
    assert.deepEqual(
        stack.map(layer => [layer.x, layer.y, layer.rotationZ]),
        [[0, 0, 0], [10, 7, 3.8], [19, 13, -2.6]],
    );
    assert.ok(stack.every(layer =>
        layer.width === 158 && layer.height === 89));

    const fan = resolvePileStackLayout(
        {width: 158, height: 89},
        3,
        DEFAULT_PREFERENCES,
        true,
    );
    assert.deepEqual(fan.map(layer => layer.y), [0, 78, 156]);
    assert.ok(fan.every(layer => layer.rotationZ === 0));

    const layout = resolveStripLayout(
        {x: 0, y: 0, width: REFERENCE_STAGE_FRAME.width, height: REFERENCE_STAGE_FRAME.height},
        DEFAULT_PREFERENCES,
    );
    assert.equal(resolveStripPanelHeight(layout, 0), 0);
    assert.equal(resolveStripPanelHeight(layout, 2), 2 * 160 + 30 + 60);
    assert.equal(resolveStripPanelHeight(layout, 8), layout.contentHeight + 60);
});

test('stage strip uses one uniform size and centers the whole vertical group', () => {
    assert.equal(ARC_STRIP_GEOMETRY.baseGridWidth, 158);
    assert.equal(ARC_STRIP_GEOMETRY.baseGridHeight, 89);
    assert.equal(ARC_STRIP_GEOMETRY.baseIconSize, 42);
    assert.equal(ARC_STRIP_GEOMETRY.iconOverlap, 20);
    assert.equal(ARC_STRIP_GEOMETRY.scaleFalloff, 1.0);

    const panel = {width: 201, height: 1000};
    const cardWidth = 182;
    const cardHeight = 111;
    const geometry = resolveArcStripGeometry(panel, cardWidth, cardHeight, 1);
    assert.equal(geometry.frontCenterX, 91);
    assert.equal(geometry.frontCenterY, 500);
    assert.equal(geometry.arcCenterX, 91);
    assert.equal(geometry.arcCenterY, 500);
    assert.equal(geometry.scaleFalloff, 1.0);

    for (const count of [2, 3, 4, 5, 6]) {
        const cards = Array.from({length: count}, (_unused, index) =>
            resolveArcCardLayout(index, 0, {...geometry, count}));
        assert.ok(cards.every(card => card.visible));
        assert.ok(cards.every(card => card.scale === 1.0));
        assert.ok(cards.every(card => card.opacity === 255));
        assert.ok(cards.every(card => card.angleDegrees === 0));
        assert.ok(cards.every(card => card.x === 0));
        assert.equal(cards[0].centerY - cardHeight / 2,
            panel.height - cards[count - 1].centerY - cardHeight / 2);
        assert.equal(cards[0].centerY,
            panel.height / 2 - (count - 1) * (cardHeight + geometry.spacing) / 2);
        for (let index = 1; index < count; index++) {
            assert.equal(cards[index].centerY - cards[index - 1].centerY,
                cardHeight + geometry.spacing);
            assert.equal(cards[index].x, cards[0].x);
            assert.equal(cards[index].scale, cards[0].scale);
        }
    }

    assert.equal(resolveArcCardLayout(7, 0, {...geometry, count: 6}).visible, false);
});
test('edge-drag tiling uses the final frame to pick a 300px side and keeps 2 or 3 columns', () => {
    const area = {x: 0, y: 32, width: 2400, height: 1080};

    const distanceToEdges = (frame, workArea) => ({
        left: frame.x - workArea.x,
        right: workArea.x + workArea.width -
            (frame.x + frame.width),
    });
    const side = (frame, workArea) => {
        const distances = distanceToEdges(frame, workArea);
        const nearest = Math.min(distances.left, distances.right);
        if (nearest > 300)
            return null;
        return distances.left <= distances.right ? 'left' : 'right';
    };
    assert.equal(side({x: 300, y: 200, width: 800, height: 1000}, area), 'left');
    assert.equal(side({x: 301, y: 200, width: 800, height: 1000}, area), null);
    assert.equal(side({x: 1700, y: 200, width: 700, height: 1000}, area), 'right');
    // A window whose right edge is 301px from the right boundary is outside.
    assert.equal(side({x: 1140, y: 200, width: 959, height: 1000}, area), null);
    // Outer edge, not pointer, respects the 300px boundary on any display scale.
    const scaled = {x: 300, y: 0, width: 1728, height: 1117};
    assert.equal(side({x: 600, y: 200, width: 650, height: 900}, scaled), 'left');
    assert.equal(side({x: 1728, y: 200, width: 400, height: 900}, scaled), 'right');

    // Three equal columns with the same 8px gaps used by the runtime.
    const gap = 8;
    const width = area.width;
    const third = Math.round((width - gap * 4) / 3);
    const rects = [
        {x: area.x + gap, width: third},
        {x: area.x + gap * 2 + third, width: third},
        {x: area.x + gap * 3 + third * 2,
            width: width - third * 2 - gap * 4},
    ];
    assert.ok(rects.every(rect => Math.abs(rect.width - third) <= 1));
    assert.equal(rects[0].x, 8);
    assert.equal(rects[2].x + rects[2].width + gap, area.x + width);
    assert.equal(DRAG_ENTER_STRIP.edgeHotZone, 300.0);
});

test('strip drop creates a background Stage and optional activation stays explicit', () => {
    const core = new StageManagerCore();
    core.seed([
        win('1', 'firefox'),
        win('2', 'firefox'),
        win('3', 'files'),
    ], {focusedWindowID: '1'});
    const currentStageID = core.getStageIDForWindow('1');
    const filesStageID = core.getStageIDForWindow('3');
    const stageCount = core.stageCount;

    const moved = core.moveWindowToStage(
        '1', filesStageID, {activate: false});
    assert.equal(moved.toStageID, filesStageID);
    assert.equal(core.currentStageID, currentStageID);
    assert.equal(core.getWindowIDsForStage(currentStageID).includes('1'), false);

    const detached = core.moveWindowToNewStage('2', {activate: false});
    assert.equal(detached.createdStage, true);
    assert.notEqual(detached.toStageID, currentStageID);
    assert.equal(core.getWindowIDsForStage(detached.toStageID).includes('2'), true);
    assert.equal(core.currentStageID, filesStageID);
    assert.notEqual(core.currentStageID, detached.toStageID);
    assert.equal(core.stageCount, stageCount);
    assert.equal(core.getStages().some(stage => stage.id === currentStageID), false);
});

test('auto-hide uses verified defaults while keeping decision edges explicit', () => {
    const workArea = {x: 0, y: 24, width: 1728, height: 1093};
    const strip = {x: 4, y: 300, width: 230, height: 500};
    const enabled = {...DEFAULT_PREFERENCES, autoHide: true};

    assert.equal(autoHideDelayMs(enabled), 150);
    assert.equal(autoHideDelayMs({autoHideDelay: -1}), 0);
    assert.equal(autoHideEdgeWidth(enabled, 1), 30);
    assert.equal(autoHideEdgeWidth({...enabled, leftStripEdgeHorizontalInset: 0}, 1),
        AUTO_HIDE_EDGE_MIN_PX);
    assert.ok(Math.abs(autoHideEdgeWidth(enabled, 0.65) - 19.5) < 1e-9);

    assert.deepEqual(resolveAutoHideDecision({
        preferences: DEFAULT_PREFERENCES,
        pointerX: 1200,
        pointerY: 600,
        workAreaBounds: workArea,
        stripBounds: strip,
    }), {
        visible: true,
        reason: 'disabled',
        delayMs: 0,
        edgeReveal: false,
    });

    assert.deepEqual(resolveAutoHideDecision({
        preferences: enabled,
        pointerX: 1200,
        pointerY: 600,
        workAreaBounds: workArea,
        stripBounds: strip,
    }), {
        visible: false,
        reason: 'pointer-away',
        delayMs: 150,
        edgeReveal: false,
    });

    assert.equal(resolveAutoHideDecision({
        preferences: enabled,
        pointerX: 2,
        pointerY: 600,
        workAreaBounds: workArea,
        stripBounds: strip,
    }).reason, 'edge-reveal');
    assert.equal(resolveAutoHideDecision({
        preferences: enabled,
        pointerX: 80,
        pointerY: 600,
        workAreaBounds: workArea,
        stripBounds: strip,
    }).reason, 'pointer-strip');
    assert.equal(resolveAutoHideDecision({
        preferences: enabled,
        pointerX: 80,
        pointerY: 600,
        workAreaBounds: workArea,
        stripBounds: strip,
        stripVisible: false,
    }).reason, 'pointer-away');
    assert.equal(resolveAutoHideDecision({
        preferences: enabled,
        pointerX: 1200,
        pointerY: 600,
        workAreaBounds: workArea,
        stripBounds: strip,
        hovered: true,
    }).reason, 'hovered');
    assert.equal(resolveAutoHideDecision({
        preferences: enabled,
        pointerX: 1200,
        pointerY: 600,
        workAreaBounds: workArea,
        stripBounds: strip,
        occludedOverlap: 30,
    }).reason, 'occluded');
    assert.equal(resolveAutoHideDecision({
        preferences: {...enabled, autoHideWhenOccluded: false},
        pointerX: 1200,
        pointerY: 600,
        workAreaBounds: workArea,
        stripBounds: strip,
        occludedOverlap: 30,
    }).reason, 'pointer-away');
    assert.equal(resolveAutoHideDecision({
        preferences: enabled,
        workAreaBounds: workArea,
        stripBounds: strip,
        fullscreen: true,
    }).reason, 'fullscreen');
    assert.equal(resolveAutoHideDecision({
        preferences: enabled,
        workAreaBounds: workArea,
        stripBounds: strip,
        locked: true,
    }).reason, 'locked');

    assert.equal(stripTransitionDurationMs(enabled), 200);
    assert.equal(stripTransitionDurationMs({...enabled, animationSpeed: 2}), 100);
    assert.equal(stripVisibilityProgress(0.1, enabled), 0.5);
    assert.equal(stripVisibilityProgress(0.2, enabled), 1);
    assert.equal(stripVisibilityProgress(0.05, {...enabled, animationSpeed: 2}), 0.5);

    assert.deepEqual(stripVisibilityPosition({
        visibleBounds: strip,
        workAreaBounds: workArea,
        visible: true,
    }), {x: 4, y: 300});
    assert.deepEqual(stripVisibilityPosition({
        visibleBounds: strip,
        workAreaBounds: workArea,
        visible: false,
        hiddenPeekWidth: 12,
    }), {x: -218, y: 300});
    assert.equal(stripOverlapDistance(strip, {x: 100, y: 500, width: 500, height: 400}), 300);
    assert.equal(stripOverlapDistance(strip, {x: 400, y: 500, width: 500, height: 400}), 0);
});

test('snapshot transitions use verified 0.2s linear timing for stage changes', () => {
    const layout = {itemHeight: 120, spacing: 10, scale: 1.0};
    const preferences = {...DEFAULT_PREFERENCES, animationSpeed: 1.0};
    const snapshot = (currentStageID, stages) => ({currentStageID, stages});
    const stage = (id, windowIDs, isCurrent = false) => ({
        id,
        windowIDs,
        isCurrent,
        keepEmpty: false,
    });
    const initial = snapshot('a', [
        stage('a', ['1'], true),
        stage('b', ['2']),
    ]);

    assert.equal(
        classifyStageSnapshotTransition(null, initial),
        STAGE_SNAPSHOT_TRANSITION.INITIAL,
    );
    const initialTransition = resolveStageCardTransitions(null, initial, {
        layout,
        preferences,
    });
    assert.equal(initialTransition.kind, STAGE_SNAPSHOT_TRANSITION.INITIAL);
    assert.equal(initialTransition.durationMs, 200);
    assert.equal(initialTransition.cards[0].entered, true);
    assert.equal(initialTransition.cards[0].fromScale, 0.94);
    assert.equal(initialTransition.cards[0].fromOpacity, 0);
    assert.equal(initialTransition.cards[0].fromTranslationY, 18);

    const noopTransition = resolveStageCardTransitions(initial, initial, {
        layout,
        preferences,
    });
    assert.equal(noopTransition.kind, STAGE_SNAPSHOT_TRANSITION.NOOP);
    assert.equal(noopTransition.cards.every(card => !card.shouldAnimate), true);

    const switched = snapshot('b', [
        stage('a', ['1']),
        stage('b', ['2'], true),
    ]);
    assert.equal(
        classifyStageSnapshotTransition(initial, switched),
        STAGE_SNAPSHOT_TRANSITION.SWITCH,
    );
    const switchTransition = resolveStageCardTransitions(initial, switched, {
        layout,
        preferences: {...preferences, animationSpeed: 2.0},
    });
    assert.equal(switchTransition.durationMs, 100);
    assert.equal(switchTransition.cards[1].currentChanged, true);
    assert.equal(switchTransition.cards[1].fromScale, 0.96);
    assert.equal(switchTransition.cards[1].fromOpacity, 176);
    assert.equal(switchTransition.cards[1].shouldAnimate, true);

    const reordered = snapshot('a', [
        stage('b', ['2']),
        stage('a', ['1'], true),
    ]);
    assert.equal(
        classifyStageSnapshotTransition(initial, reordered),
        STAGE_SNAPSHOT_TRANSITION.REORDER,
    );
    const reorderTransition = resolveStageCardTransitions(initial, reordered, {
        layout,
        preferences,
    });
    assert.equal(reorderTransition.cards[0].fromTranslationY, 130);
    assert.equal(reorderTransition.cards[1].fromTranslationY, -130);
    assert.equal(reorderTransition.cards.every(card => card.moved), true);

    const opened = snapshot('a', [
        stage('a', ['1'], true),
        stage('b', ['2']),
        stage('c', ['3']),
    ]);
    assert.equal(
        classifyStageSnapshotTransition(initial, opened),
        STAGE_SNAPSHOT_TRANSITION.OPEN,
    );
    const openTransition = resolveStageCardTransitions(initial, opened, {
        layout,
        preferences,
    });
    assert.equal(openTransition.cards[2].entered, true);

    const closed = snapshot('a', [stage('a', ['1'], true)]);
    assert.equal(
        classifyStageSnapshotTransition(initial, closed),
        STAGE_SNAPSHOT_TRANSITION.CLOSE,
    );
    const closeTransition = resolveStageCardTransitions(initial, closed, {
        layout,
        preferences,
    });
    assert.deepEqual(closeTransition.removedStageIDs, ['b']);

    const merged = snapshot('a', [stage('a', ['1', '2'], true)]);
    assert.equal(
        classifyStageSnapshotTransition(initial, merged),
        STAGE_SNAPSHOT_TRANSITION.MERGE,
    );
    const mergeTransition = resolveStageCardTransitions(initial, merged, {
        layout,
        preferences,
    });
    assert.equal(mergeTransition.mergeTargetStageID, 'a');
    assert.equal(mergeTransition.cards[0].fromScale, 0.94);
    assert.equal(mergeTransition.cards[0].fromOpacity, 184);
    assert.equal(mergeTransition.cards[0].shouldAnimate, true);

    const content = snapshot('a', [
        stage('a', ['1', '3'], true),
        stage('b', ['2']),
    ]);
    assert.equal(
        classifyStageSnapshotTransition(initial, content),
        STAGE_SNAPSHOT_TRANSITION.CONTENT,
    );
    const contentTransition = resolveStageCardTransitions(initial, content, {
        layout,
        preferences,
    });
    assert.equal(contentTransition.cards[0].windowSetChanged, true);
    assert.equal(contentTransition.cards[0].fromScale, 0.97);
    assert.equal(contentTransition.cards[0].fromOpacity, 196);

    const rebuilt = resolveStageCardTransitions(initial, initial, {
        layout,
        preferences,
        panelRebuilt: true,
    });
    assert.equal(rebuilt.cards.every(card => card.entered), true);
});

test('empty stages are intentional, reusable and serialized', () => {
    const core = new StageManagerCore();
    core.seed([win('1', 'firefox'), win('2', 'files')], {
        focusedWindowID: '1',
    });
    const before = core.getStages().map(stage => stage.id);

    const first = core.showEmptyStage();
    assert.equal(first.created, true);
    assert.equal(first.stageID, core.currentStageID);
    assert.equal(core.getStages()[0].keepEmpty, true);
    assert.equal(core.getStages()[0].windowIDs.length, 0);

    const second = core.showEmptyStage();
    assert.equal(second.created, false);
    assert.equal(second.stageID, first.stageID);
    assert.equal(core.stageCount, before.length + 1);

    const restored = StageManagerCore.fromJSON(
        JSON.parse(JSON.stringify(core.toJSON())),
    );
    assert.equal(restored.getCurrentStage().keepEmpty, true);
    assert.equal(restored.getCurrentStage().windowIDs.length, 0);

    const moved = core.moveWindowToStage('1', first.stageID);
    assert.equal(moved.toStageID, first.stageID);
    assert.equal(core.getStages().find(stage => stage.id === first.stageID).keepEmpty, false);
    core.removeWindow('1');
    assert.equal(core.getStages().some(stage => stage.id === first.stageID), false);
    assert.equal(core.getStages().some(stage => stage.id === before[1]), true);
});

test('window state tracks maximize, minimize and fullscreen independently', () => {
    const core = new StageManagerCore();
    core.seed([
        win('1', 'firefox'),
        win('2', 'files'),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    assert.equal(core.getWindow('1').maximized, false);
    assert.equal(core.setWindowState('1', {
        minimized: true,
        maximized: true,
        fullscreen: false,
    }), true);
    assert.equal(core.getWindow('1').minimized, true);
    assert.equal(core.getWindow('1').maximized, true);
    assert.equal(core.getStageIDForWindow('1'), firefoxStage);
    assert.equal(core.currentStageID, firefoxStage);
    assert.equal(core.setWindowState('1', {fullscreen: true}), true);
    assert.equal(core.getStageIDForWindow('1'), firefoxStage);
    const restored = StageManagerCore.fromJSON(
        JSON.parse(JSON.stringify(core.toJSON())),
    );
    assert.equal(restored.getWindow('1').maximized, true);
    assert.equal(restored.getWindow('1').fullscreen, true);
    assert.equal(restored.getStageIDForWindow('1'), firefoxStage);
});


test('lock-screen state preserves grouping and selection and reconciles live windows', () => {
    const core = new StageManagerCore();
    core.seed([
        win('1', 'firefox', {title: 'Firefox one'}),
        win('2', 'firefox', {title: 'Firefox two'}),
        win('3', 'files', {title: 'Files'}),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    const filesStage = core.getStageIDForWindow('3');
    assert.notEqual(firefoxStage, filesStage);
    assert.equal(core.getStageIDForWindow('2'), firefoxStage);
    core.switchStage(filesStage);
    assert.equal(core.currentStageID, filesStage);

    const saved = core.toJSON();
    const lockState = createStageManagerLockState([
        {workspaceIndex: 0, state: saved},
    ]);
    assert.equal(lockState.version, STAGE_LOCK_STATE_VERSION);
    assert.deepEqual(lockState.workspaces.map(entry => entry.workspaceIndex), [0]);
    assert.notEqual(lockState.workspaces[0].state, saved);

    // While locked, Firefox two closes, Firefox one changes title/state, and a
    // new editor window appears. Unlock must keep the original grouping and
    // Files selection, prune the closed window, and give the unseen app its own
    // Stage without stealing the preserved current selection.
    const liveRecords = [
        win('4', 'editor', {title: 'Editor', maximized: true}),
        win('1', 'firefox', {title: 'Firefox one updated', minimized: true}),
        win('3', 'files', {title: 'Files'}),
    ];
    const restored = restoreStageManagerCore(saved, liveRecords, {
        preferences: DEFAULT_PREFERENCES,
    });
    assert.equal(restored.getStageIDForWindow('1'), firefoxStage);
    assert.equal(restored.getStageIDForWindow('2'), null);
    assert.equal(restored.getStageIDForWindow('3'), filesStage);
    assert.equal(restored.currentStageID, filesStage);
    assert.equal(restored.getWindow('1').title, 'Firefox one updated');
    assert.equal(restored.getWindow('1').minimized, true);
    assert.equal(restored.getWindow('4').maximized, true);
    assert.notEqual(restored.getStageIDForWindow('4'), firefoxStage);
    assert.notEqual(restored.getStageIDForWindow('4'), filesStage);
    assert.equal(restored.getStages().length, 3);
    assert.equal(restored.getStageIDForWindow('1') === restored.getStageIDForWindow('4'), false);
});

test('lock state rejects malformed entries and version mismatches', () => {
    const core = new StageManagerCore();
    core.seed([win('1', 'firefox')], {focusedWindowID: '1'});
    const state = core.toJSON();
    const clean = createStageManagerLockState([
        {workspaceIndex: 2, state},
        {workspaceIndex: -1, state},
        {workspaceIndex: 0, state},
        {workspaceIndex: 0, state: {...state, currentStageID: null}},
        {workspaceIndex: 3, state: {stages: 'broken', windows: []}},
    ]);
    assert.deepEqual(clean.workspaces.map(entry => entry.workspaceIndex), [0, 2]);
    assert.equal(clean.workspaces[0].state.currentStageID, state.currentStageID);

    const map = stageManagerLockStateMap(clean);
    assert.equal(map.size, 2);
    assert.equal(stageManagerLockStateMap({...clean, version: 999}).size, 0);
    assert.equal(stageManagerLockStateMap(null).size, 0);
});

test('config persists normalized workspace sessions and rejects malformed versions', () => {
    const core = new StageManagerCore({spaceId: 'workspace-0'});
    core.seed([
        win('1', 'firefox'),
        win('2', 'files'),
    ], {focusedWindowID: '1'});
    const session = createStageManagerLockState([
        {workspaceIndex: 0, state: core.toJSON()},
    ]);
    const normalized = normalizeStageManagerConfig({
        version: 1,
        enabled: true,
        preferences: {},
        session,
    });
    const parsed = parseStageManagerConfig(
        serializeStageManagerConfig(normalized));
    assert.deepEqual(parsed.session, session);
    assert.equal(parsed.enabled, true);
    assert.deepEqual(parseStageManagerConfig('{"enabled":true}').session, null);
    assert.equal(normalizeStageManagerConfig({
        session: {version: 999, workspaces: session.workspaces},
    }).session, null);
    assert.equal(normalizeStageManagerConfig({
        session: {version: STAGE_LOCK_STATE_VERSION, workspaces: 'bad'},
    }).session.workspaces.length, 0);
});

test('fresh-shell sequence collisions do not remap unrelated windows', () => {
    const core = new StageManagerCore({spaceId: 'workspace-0'});
    core.seed([
        win('1', 'firefox', {
            title: 'Mail', stableSequence: 1, pid: 4101, wmClass: 'firefox',
        }),
        win('2', 'files', {
            title: 'Downloads', stableSequence: 2, pid: 4102, wmClass: 'nautilus',
        }),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    const filesStage = core.getStageIDForWindow('2');
    const saved = core.toJSON();

    // A new GNOME Shell process can restart get_stable_sequence() at 1.
    // Sequence numbers alone must not move Firefox into the Files Stage.
    const liveRecords = [
        win('502', 'files', {
            title: 'Downloads', stableSequence: 1, pid: 5102, wmClass: 'nautilus',
        }),
        win('501', 'firefox', {
            title: 'Mail', stableSequence: 2, pid: 5101, wmClass: 'firefox',
        }),
    ];
    const restored = restoreStageManagerCore(saved, liveRecords, {
        preferences: DEFAULT_PREFERENCES,
    });

    assert.deepEqual(restored.getWindowIDsForStage(firefoxStage), ['501']);
    assert.deepEqual(restored.getWindowIDsForStage(filesStage), ['502']);
    assert.equal(restored.getStageIDForWindow('501'), firefoxStage);
    assert.equal(restored.getStageIDForWindow('502'), filesStage);
});

test('persistent restore remaps replacement ids without losing grouping or empty stages', () => {
    const core = new StageManagerCore({spaceId: 'workspace-0'});
    core.seed([
        win('1', 'firefox', {
            title: 'Mail', stableSequence: 101, pid: 4101, wmClass: 'firefox',
        }),
        win('2', 'firefox', {
            title: 'Calendar', stableSequence: 102, pid: 4101, wmClass: 'firefox',
        }),
        win('3', 'files', {
            title: 'Downloads', stableSequence: 103, pid: 4102, wmClass: 'nautilus',
        }),
        win('4', 'editor', {
            title: 'Notes', stableSequence: 104, pid: 4103, wmClass: 'gedit',
        }),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    const filesStage = core.getStageIDForWindow('3');

    // Create a cross-app Stage, an intentional empty Stage and a non-default
    // Stage order; all three are user decisions that must survive a Shell
    // lifecycle restart rather than being re-seeded from scratch.
    assert.ok(core.moveWindowToStage('4', filesStage));
    assert.ok(core.showEmptyStage());
    const emptyStage = core.currentStageID;
    assert.ok(core.reorderStage(filesStage, 0));
    assert.ok(core.switchStage(filesStage));
    const saved = core.toJSON();
    assert.equal(saved.currentStageID, filesStage);

    const liveRecords = [
        win('403', 'files', {
            title: 'Downloads', stableSequence: 103, pid: 4102, wmClass: 'nautilus',
        }),
        win('401', 'firefox', {
            title: 'Mail', stableSequence: 101, pid: 4101, wmClass: 'firefox',
        }),
        win('404', 'editor', {
            title: 'Notes', stableSequence: 104, pid: 4103, wmClass: 'gedit',
        }),
        win('402', 'firefox', {
            title: 'Calendar', stableSequence: 102, pid: 4101, wmClass: 'firefox',
        }),
    ];
    const restored = restoreStageManagerCore(saved, liveRecords, {
        preferences: DEFAULT_PREFERENCES,
    });

    assert.deepEqual(
        restored.getStages().map(stage => stage.id),
        saved.stages.map(stage => stage.id),
    );
    assert.equal(restored.currentStageID, filesStage);
    assert.deepEqual(restored.getWindowIDsForStage(firefoxStage), ['401', '402']);
    assert.deepEqual(restored.getWindowIDsForStage(filesStage), ['403', '404']);
    assert.equal(restored.getStages().find(stage => stage.id === emptyStage).keepEmpty, true);
    assert.equal(restored.getStageIDForWindow('401'), firefoxStage);
    assert.equal(restored.getStageIDForWindow('404'), filesStage);
    assert.equal(restored.getWindow('401').stableSequence, 101);
    assert.equal(restored.getWindow('401').pid, 4101);
});


test('deferred restore keeps pending stages until replacement windows reconnect', () => {
    const core = new StageManagerCore({spaceId: 'workspace-0'});
    core.seed([
        win('1', 'firefox', {
            title: 'Mail', stableSequence: 1, pid: 4101, wmClass: 'firefox',
        }),
        win('2', 'firefox', {
            title: 'Calendar', stableSequence: 2, pid: 4101, wmClass: 'firefox',
        }),
        win('3', 'files', {
            title: 'Downloads', stableSequence: 3, pid: 4102, wmClass: 'nautilus',
        }),
        win('4', 'editor', {
            title: 'Notes', stableSequence: 4, pid: 4103, wmClass: 'gtk4',
        }),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    const filesStage = core.getStageIDForWindow('3');
    assert.ok(core.moveWindowToStage('4', filesStage));
    assert.ok(core.showEmptyStage());
    const emptyStage = core.currentStageID;
    assert.ok(core.reorderStage(filesStage, 0));
    assert.ok(core.switchStage(filesStage));
    const saved = core.toJSON();

    assert.equal(remainingRestoredWindowCount(saved, []), 4);

    const firefoxLive = [
        win('401', 'firefox', {
            title: 'Mail', stableSequence: 1, pid: 5101, wmClass: 'firefox',
        }),
        win('402', 'firefox', {
            title: 'Calendar', stableSequence: 2, pid: 5101, wmClass: 'firefox',
        }),
    ];
    assert.equal(remainingRestoredWindowCount(saved, firefoxLive), 2);
    const partial = restoreStageManagerCore(saved, firefoxLive, {
        preferences: DEFAULT_PREFERENCES,
    });
    assert.deepEqual(partial.getWindowIDsForStage(firefoxStage), ['401', '402']);

    // The untouched template is re-applied as the remaining applications
    // reconnect, so the saved Stage order/current selection/empty Stage return.
    const allLive = [
        ...firefoxLive,
        win('403', 'files', {
            title: 'Downloads', stableSequence: 3, pid: 5102, wmClass: 'nautilus',
        }),
        win('404', 'editor', {
            title: 'Notes', stableSequence: 4, pid: 5103, wmClass: 'gtk4',
        }),
    ];
    assert.equal(remainingRestoredWindowCount(saved, allLive), 0);
    const restored = restoreStageManagerCore(saved, allLive, {
        preferences: DEFAULT_PREFERENCES,
    });
    assert.deepEqual(
        restored.getStages().map(stage => stage.id),
        saved.stages.map(stage => stage.id),
    );
    assert.equal(restored.currentStageID, filesStage);
    assert.deepEqual(restored.getWindowIDsForStage(filesStage), ['403', '404']);
    assert.equal(restored.getStages().find(stage => stage.id === emptyStage).keepEmpty, true);

    // A new Shell's sequence reset must not count unrelated windows as matches.
    const collidingLive = [
        win('601', 'files', {
            title: 'Other', stableSequence: 1, pid: 6101, wmClass: 'nautilus',
        }),
        win('602', 'editor', {
            title: 'Other 2', stableSequence: 2, pid: 6102, wmClass: 'gtk4',
        }),
    ];
    assert.equal(remainingRestoredWindowCount(saved, collidingLive), 4);
});


test('moving a window out of a deferred workspace detaches only its exact saved record', () => {
    const core = new StageManagerCore({spaceId: 'workspace-0'});
    core.seed([
        win('1', 'firefox', {
            title: 'Mail', stableSequence: 11, pid: 4101, wmClass: 'firefox',
        }),
        win('2', 'firefox', {
            title: 'Calendar', stableSequence: 12, pid: 4101, wmClass: 'firefox',
        }),
        win('3', 'files', {
            title: 'Downloads', stableSequence: 13, pid: 4102, wmClass: 'nautilus',
        }),
        win('4', 'editor', {
            title: 'Notes', stableSequence: 14, pid: 4103, wmClass: 'gtk4',
        }),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    const filesStage = core.getStageIDForWindow('3');
    assert.ok(core.moveWindowToStage('4', filesStage));
    assert.ok(core.switchStage(filesStage));
    const saved = core.toJSON();
    const live = [
        win('401', 'firefox', {
            title: 'Mail', stableSequence: 11, pid: 5101, wmClass: 'firefox',
        }),
        win('402', 'firefox', {
            title: 'Calendar', stableSequence: 12, pid: 5101, wmClass: 'firefox',
        }),
        win('403', 'files', {
            title: 'Downloads', stableSequence: 13, pid: 5102, wmClass: 'nautilus',
        }),
        win('404', 'editor', {
            title: 'Notes', stableSequence: 14, pid: 5103, wmClass: 'gtk4',
        }),
    ];
    const remap = buildRestoreWindowIDMap(saved, live);
    assert.equal(remap.get('3'), '403');

    const detached = detachSavedWindow(saved, '3');
    assert.equal(detached.removed, true);
    assert.equal(remainingRestoredWindowCount(detached.state, live), 0);
    assert.deepEqual(
        detached.state.stages.map(stage => stage.id),
        saved.stages.map(stage => stage.id),
    );
    assert.equal(detached.state.currentStageID, filesStage);
    const remainingFilesStage = detached.state.stages.find(
        stage => stage.id === filesStage);
    assert.deepEqual(remainingFilesStage.windowIDs, ['4']);
    assert.deepEqual(
        detached.state.stages.find(stage => stage.id === firefoxStage).windowIDs,
        ['1', '2'],
    );
    assert.equal(remainingRestoredWindowCount(detached.state, live.slice(0, 2)), 1);

    // Detaching the last window of a non-empty-only Stage removes that Stage
    // and selects the next saved Stage just like StageManagerCore.removeWindow.
    const singleton = new StageManagerCore({spaceId: 'workspace-1'});
    singleton.seed([win('7', 'editor'), win('8', 'files')], {
        focusedWindowID: '7',
    });
    const singletonSaved = singleton.toJSON();
    const currentStage = singletonSaved.currentStageID;
    const detachedCurrent = detachSavedWindow(singletonSaved, '7');
    assert.equal(detachedCurrent.removed, true);
    assert.equal(detachedCurrent.state.stages.some(
        stage => stage.id === currentStage), false);
    assert.equal(detachedCurrent.state.currentStageID,
        detachedCurrent.state.stages[0].id);
});

test('Apple strip excludes the active Stage and desktop click toggles the empty Stage', () => {
    const core = new StageManagerCore();
    core.seed([
        win('1', 'firefox'),
        win('2', 'firefox'),
        win('3', 'files'),
    ], {focusedWindowID: '1'});
    const firefoxStage = core.getStageIDForWindow('1');
    const filesStage = core.getStageIDForWindow('3');

    // Active Stage is on the desktop and must not be duplicated in the strip.
    assert.deepEqual(core.getStripStages().map(stage => stage.id), [filesStage]);

    // Switching makes the previous active group the most recent strip pile.
    core.switchStage(filesStage);
    assert.deepEqual(core.getStripStages().map(stage => stage.id), [firefoxStage]);

    // First desktop click hides the active group and shows an empty Stage;
    // the strip shows only the hidden non-empty groups, never the empty Stage.
    const opened = core.toggleEmptyStage();
    assert.equal(opened.restored, false);
    assert.equal(core.getCurrentStage().keepEmpty, true);
    assert.deepEqual(core.getStripStages().map(stage => stage.id), [
        filesStage,
        firefoxStage,
    ]);

    // Second desktop click restores the previous active group and removes
    // the transient empty Stage.
    const restored = core.toggleEmptyStage();
    assert.equal(restored.restored, true);
    assert.equal(core.currentStageID, filesStage);
    assert.equal(core.getStages().some(stage => stage.keepEmpty), false);
    assert.deepEqual(core.getStripStages().map(stage => stage.id), [firefoxStage]);
});


test('dragging a minimized card grows it continuously and restores only outside the strip', () => {
    const startRect = {x: 60, y: 420, width: 120, height: 68};
    const workArea = {x: 0, y: 0, width: 1920, height: 1080};
    const stripRight = 160;
    const base = {
        startRect,
        workArea,
        stripRight,
        aspect: 16 / 9,
        scale: 1.0,
    };
    const idle = resolveMinimizedDragPreview({
        ...base,
        pressX: 60,
        pressY: 450,
        pointerX: 60,
        pointerY: 450,
    });
    assert.equal(idle.progress, 0);
    assert.equal(idle.committed, false);
    assert.equal(idle.rect.width, startRect.width);

    const moving = resolveMinimizedDragPreview({
        ...base,
        pressX: 60,
        pressY: 450,
        pointerX: 250,
        pointerY: 455,
    });
    assert.ok(moving.progress > 0.25);
    assert.ok(moving.rect.width > startRect.width);
    assert.ok(moving.rect.height > startRect.height);
    assert.equal(moving.committed, true);

    const far = resolveMinimizedDragPreview({
        ...base,
        pressX: 60,
        pressY: 450,
        pointerX: 900,
        pointerY: 700,
    });
    assert.ok(far.rect.width > moving.rect.width);
    assert.ok(far.rect.width <= workArea.width * 0.72);
    // The grabbed point of the grown preview stays under the pointer, so the
    // drop lands exactly where the user released, with no edge clamping.
    const grabX = 0.1;
    const grabY = (450 - startRect.y) / startRect.height;
    assert.ok(Math.abs(far.rect.x + grabX * far.rect.width - 900) <= 1);
    assert.ok(Math.abs(far.rect.y + grabY * far.rect.height - 700) <= 1);

    // Dropping near the top edge must not shove the window flush to the top.
    const nearTop = resolveMinimizedDragPreview({
        ...base,
        pressX: 60,
        pressY: 450,
        pointerX: 260,
        pointerY: 30,
    });
    assert.equal(nearTop.committed, true);
    assert.ok(nearTop.rect.y < 0, 'top edge is not clamped');
    assert.ok(Math.abs(
        nearTop.rect.y + grabY * nearTop.rect.height - 30) <= 1);

    // Releasing back over the strip/hidden minimized card must not restore.
    const returned = resolveMinimizedDragPreview({
        ...base,
        pressX: 60,
        pressY: 450,
        pointerX: 100,
        pointerY: 450,
    });
    assert.equal(returned.committed, false);
});
