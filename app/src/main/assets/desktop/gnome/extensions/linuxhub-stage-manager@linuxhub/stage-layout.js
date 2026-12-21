// Pure geometry and animation mathematics verified in
// the project Stage Manager behavior specification.
//
// This module is deliberately GI-free so it can be run by Node unit tests and
// imported by the GNOME Shell 46 extension unchanged.

export const DRAG_ENTER_STRIP = Object.freeze({
    threshold: 180.0,
    denominator: -140.0,
    edgeHotZone: 300.0,
    availableFrameOffset: 120.0,
});

// Dragging a minimized ARC card out of the strip grows the real window
// preview continuously from the thumbnail rectangle to a normal window.
// These values are the LinuxHub adapter; the reverse document specifies the
// behaviour (continuous grow + return to strip) but not this exact travel.
export const MINIMIZED_DRAG_GEOMETRY = Object.freeze({
    growDistance: 280.0,
    exitDistance: 220.0,
    commitProgress: 0.28,
    maxWidthRatio: 0.72,
    maxHeightRatio: 0.78,
    edgeMargin: 8.0,
});

export const PERSPECTIVE_TABLE = Object.freeze([
    Object.freeze({width: 1440, height: 900, distance: -1475.0}),
    Object.freeze({width: 1592, height: 982, distance: -1550.0}),
    Object.freeze({width: 1728, height: 1117, distance: -1750.0}),
    Object.freeze({width: 2560, height: 1440, distance: -3000.0}),
]);

export const TRANSITION_BASE_DURATION = 0.2;
// Recovered perspective values stay in the pure descriptor. The ARC layout
// (stacked-paper carousel, ported from the second reference mode) provides the
// visual slope with arc positions and 2D paper-fan rotations. A global Y-axis
// card rotation is intentionally disabled: it flattened app icons and made
// the strip look like a different design.
export const GNOME_STRIP_CARD_TILT_DEGREES = 0.0;
// ARC strip geometry. These values are the layout mechanism from
// gnome-stage-manager's Arc mode (ARC_BASE_GRID_* / ARC_* constants), adapted
// as the visual baseline for LinuxHub's Apple-like left strip.
export const ARC_STRIP_GEOMETRY = Object.freeze({
    // The second reference mode (ARC Mode) is defined at 1x. Keeping the
    // original logical values here makes the card, icon and fan geometry
    // identical at every display scale instead of maintaining separate
    // approximations in the actor layer.
    baseGridWidth: 158.0,
    baseGridHeight: 89.0,
    baseIconSize: 42.0,
    iconOverlap: 20.0,
    horizontalPadding: 12.0,
    angleStepDegrees: 16.0,
    maximumAngleDegrees: 84.0,
    fadeStartDegrees: 60.0,
    // Kept as a compatibility field only: resting cards are uniform.
    scaleFalloff: 1.0,
    radiusRatio: 0.48,
    minimumRadius: 200.0,
    gridAspect: 89.0 / 158.0,
    fanStepRatio: 0.88,
    // ARC hover timing. The reverse Apple document proves the 0.2s linear
    // card transition but leaves pile fan timing unspecified, so the ARC
    // reference is the compatibility baseline for these interactions.
    hoverDurationMs: 200,
    stackDurationMs: 240,
    fanDurationMs: 300,
    stackStaggerMs: 30,
    fanStaggerMs: 35,
    hoverFanDelayMs: 350,
    fanHoldMs: 800,
    paperOffsets: Object.freeze([
        Object.freeze({dx: 0, dy: 0, rotation: 0.0}),
        Object.freeze({dx: 10, dy: 7, rotation: 3.8}),
        Object.freeze({dx: 19, dy: 13, rotation: -2.6}),
        Object.freeze({dx: 27, dy: 18, rotation: 2.0}),
    ]),
});
// Apple exposes the overlap/edge settings, but the reverse document does not
// contain a complete auto-hide decision formula. This floor keeps the reveal
// edge usable on small displays and is a LinuxHub adaptive rule, not an Apple
// constant.
export const AUTO_HIDE_EDGE_MIN_PX = 16.0;
// The reverse document does not recover Apple's exact wheel-momentum damping
// formula. These parameters are a LinuxHub sidebar adapter, using the second
// reference's 16 ms physics tick and 0.82 per-frame friction as a compatibility
// baseline. Velocity is expressed in CSS pixels per 16 ms frame.
export const SCROLL_MOMENTUM_FRAME_MS = 16;
export const SCROLL_MOMENTUM_FRICTION = 0.82;
export const SCROLL_MOMENTUM_MIN_VELOCITY = 0.005;
export const SCROLL_MOMENTUM_MAX_VELOCITY = 96.0;
export const SCROLL_MOMENTUM_IMPULSE_RATIO = 0.42;
export const SCROLL_MOMENTUM_INPUT_BLEND = 0.55;
// ARC scroll impulse per wheel notch/unit. The reference maps wheel speed 10
// to 0.0763 cards per 16 ms physics frame; one notch therefore adds this
// velocity and the 0.82 friction produces the natural decaying glide.
export const ARC_SCROLL_STEP = 0.0763;

export function clamp(value, min, max) {
    if (!Number.isFinite(value))
        return min;
    return Math.min(max, Math.max(min, value));
}

// Resolve one frame of the minimized-card drag-out gesture. The preview
// starts exactly over the card thumbnail and grows as the pointer moves; the
// ghost follows the original grab point and stays inside the work area.
export function resolveMinimizedDragPreview({
    startRect = null,
    pointerX = 0,
    pointerY = 0,
    pressX = 0,
    pressY = 0,
    stripRight = null,
    workArea = null,
    aspect = 16.0 / 10.0,
    scale = 1.0,
} = {}) {
    const startWidth = Math.max(1.0, Number(startRect?.width) || 1.0);
    const startHeight = Math.max(1.0, Number(startRect?.height) || 1.0);
    const startX = Number(startRect?.x) || 0.0;
    const startY = Number(startRect?.y) || 0.0;
    const px = Number(pointerX) || 0.0;
    const py = Number(pointerY) || 0.0;
    const sx = Number(pressX) || 0.0;
    const sy = Number(pressY) || 0.0;
    const s = clamp(Number(scale) || 1.0, 0.25, 4.0);
    const distance = Math.hypot(px - sx, py - sy);
    const threshold = 8.0 * s;
    const travelProgress = clamp(
        (distance - threshold) / (MINIMIZED_DRAG_GEOMETRY.growDistance * s),
        0.0,
        1.0,
    );
    const parsedStripRight = Number(stripRight);
    const exitProgress = Number.isFinite(parsedStripRight)
        ? clamp(
            (px - parsedStripRight) /
                (MINIMIZED_DRAG_GEOMETRY.exitDistance * s),
            0.0,
            1.0,
        )
        : 0.0;
    const progress = clamp(Math.max(travelProgress, exitProgress), 0.0, 1.0);
    const eased = 1.0 - (1.0 - progress) * (1.0 - progress);

    const areaWidth = Math.max(1.0, Number(workArea?.width) || 1920.0);
    const areaHeight = Math.max(1.0, Number(workArea?.height) || 1080.0);
    const parsedAspect = Number(aspect);
    const targetAspect = Number.isFinite(parsedAspect) && parsedAspect > 0.0
        ? parsedAspect
        : startWidth / startHeight;
    const maxWidth = Math.max(1.0, Math.min(
        areaWidth * MINIMIZED_DRAG_GEOMETRY.maxWidthRatio,
        areaHeight * MINIMIZED_DRAG_GEOMETRY.maxHeightRatio * targetAspect,
    ));
    const maxHeight = Math.max(1.0, maxWidth / targetAspect);
    const width = Math.max(1.0, startWidth + (maxWidth - startWidth) * eased);
    const height = Math.max(1.0, startHeight + (maxHeight - startHeight) * eased);

    // Keep the grabbed point of the preview under the pointer. The preview
    // must never be shoved flush against the top or left work-area edge:
    // wherever the user releases is where the restored window belongs.
    const grabX = clamp((sx - startX) / startWidth, 0.1, 0.9);
    const grabY = clamp((sy - startY) / startHeight, 0.1, 0.9);
    const margin = MINIMIZED_DRAG_GEOMETRY.edgeMargin * s;
    const x = px - grabX * width;
    const y = py - grabY * height;
    const committed = progress >= MINIMIZED_DRAG_GEOMETRY.commitProgress &&
        Number.isFinite(parsedStripRight) &&
        px > parsedStripRight + margin;
    return {
        progress,
        committed,
        rect: {
            x: Math.round(x),
            y: Math.round(y),
            width: Math.round(width),
            height: Math.round(height),
        },
    };
}

export function roundTo9(value) {
    return Math.round(value * 1e9) / 1e9;
}

// Advances one deterministic momentum frame. Boundary hits stop the glide
// immediately so the stage strip cannot overscroll past its first or last card.
export function resolveScrollMomentum(
    currentValue,
    maxValue,
    velocity,
    dtMs = SCROLL_MOMENTUM_FRAME_MS,
) {
    const max = Math.max(0, Number.isFinite(Number(maxValue))
        ? Number(maxValue)
        : 0);
    const value = clamp(Number(currentValue) || 0, 0, max);
    const v = Number.isFinite(Number(velocity)) ? Number(velocity) : 0;
    const rawDt = Number(dtMs);
    const dt = Number.isFinite(rawDt) && rawDt > 0
        ? rawDt
        : SCROLL_MOMENTUM_FRAME_MS;
    const frameScale = dt / SCROLL_MOMENTUM_FRAME_MS;
    const nextValue = clamp(value + v * frameScale, 0, max);
    const hitBoundary = (v < 0 && nextValue <= 0) ||
        (v > 0 && nextValue >= max);
    let nextVelocity = hitBoundary
        ? 0
        : v * Math.pow(SCROLL_MOMENTUM_FRICTION, frameScale);
    if (Math.abs(nextVelocity) < SCROLL_MOMENTUM_MIN_VELOCITY)
        nextVelocity = 0;
    return {
        value: nextValue,
        velocity: nextVelocity,
        active: nextVelocity !== 0,
        hitBoundary,
    };
}

// §AQ: progress = clamp(distance / -140 + 1, 0, 1).
export function dragToStripProgress(distance) {
    return clamp(distance / DRAG_ENTER_STRIP.denominator + 1.0, 0.0, 1.0);
}

// §AR: edge hot-zone boundary is MinX + 300 on one side and MaxX - 300 on the
// other. direction & 1 === 0 selects MinX + 300.
export function edgeHotZoneX(rect, direction) {
    return (direction & 1) === 0
        ? rect.x + DRAG_ENTER_STRIP.edgeHotZone
        : rect.x + rect.width - DRAG_ENTER_STRIP.edgeHotZone;
}

// §AQ: the 180pt crossing threshold is relative to the strip edge.
export function crossedStripDragThreshold(mouseX, stripRect, fromStageSide) {
    if (fromStageSide)
        return mouseX <= stripRect.x + DRAG_ENTER_STRIP.threshold;
    return stripRect.x + stripRect.width - DRAG_ENTER_STRIP.threshold <= mouseX;
}

// §DO.1: lookup-table interpolation over display area. Boundaries beyond the
// last verified table entry are not specified by the reverse document; keeping
// the final entry is a conservative LinuxHub boundary rule, not a claimed
// Apple value.
export function perspectiveDistanceForFrame(width, height, options = {}) {
    if (options.useOverride && Number.isFinite(options.perspectiveDistance))
        return options.perspectiveDistance;

    const area = Number(width) * Number(height);
    if (!Number.isFinite(area) || area <= 0)
        return PERSPECTIVE_TABLE[0].distance;

    const firstArea = PERSPECTIVE_TABLE[0].width * PERSPECTIVE_TABLE[0].height;
    if (area <= firstArea)
        return PERSPECTIVE_TABLE[0].distance;

    for (let i = 1; i < PERSPECTIVE_TABLE.length; i++) {
        const lo = PERSPECTIVE_TABLE[i - 1];
        const hi = PERSPECTIVE_TABLE[i];
        const loArea = lo.width * lo.height;
        const hiArea = hi.width * hi.height;
        if (area <= hiArea) {
            const t = (area - loArea) / (hiArea - loArea);
            return lo.distance + (hi.distance - lo.distance) * t;
        }
    }
    return PERSPECTIVE_TABLE[PERSPECTIVE_TABLE.length - 1].distance;
}

// §CM: m34 = 1 / perspectiveDistance (0 when distance is 0).
export function perspectiveM34(perspectiveDistance) {
    return perspectiveDistance === 0 ? 0.0 : 1.0 / perspectiveDistance;
}

// §BS / §BX: pileRotation is an angle in degrees and is converted to radians.
export function pileRotationRadians(degrees = 75.0) {
    return degrees * Math.PI / 180.0;
}

// Glue between the recovered perspective values and Clutter actors. The
// distance/m34/radian fields are verified formulas from §DO.1, §CM, §BS and
// §BV; actorTiltDegrees is the separately labelled GNOME display adapter.
export function resolveStripPerspective(width, height, preferences = {}) {
    const distance = perspectiveDistanceForFrame(width, height, {
        useOverride: Boolean(preferences.pilePerspectiveDistanceOverride),
        perspectiveDistance: preferences.pilePerspectiveDistance,
    });
    const rawRotation = Number(preferences.pileRotation);
    const rotationDegrees = Number.isFinite(rawRotation) ? rawRotation : 75.0;
    const enabled = preferences.enableStrip3DTransform !== false;
    return {
        distance,
        m34: perspectiveM34(distance),
        pileRotationRadians: pileRotationRadians(rotationDegrees),
        actorTiltDegrees: enabled ? GNOME_STRIP_CARD_TILT_DEGREES : 0.0,
        enabled,
    };
}

// §BB: hovered app icon scale = (hoverDistance + iconSize) / iconSize.
export function appIconHoverScale({
    hovered = false,
    hoverDistance = 5.0,
    iconSize = 40.0,
} = {}) {
    if (!hovered)
        return 1.0;
    return (hoverDistance + iconSize) / iconSize;
}

// §AV: linear alpha with a hard upper bound of 1.0.
export function stripAlpha(baseAlpha, stepValue, index) {
    return Math.min(1.0, baseAlpha + stepValue * index);
}

// §CP corrected by §DT: progress = clamp(elapsed * (duration / 0.2), 0, duration).
export function transitionProgress(elapsedSeconds, duration = 1.0) {
    return clamp(
        elapsedSeconds * (duration / TRANSITION_BASE_DURATION),
        0.0,
        duration,
    );
}

// §CQ corrected by §DT: linear interpolation between current and target.
export function interpolateValue(currentValue, targetValue, progress) {
    return currentValue + (targetValue - currentValue) * progress;
}

// §DO.2 corrected by §DT.3: out.x = rectA.x; out.y = centerY(A) - halfHeight(B),
// rounded to 9 decimal places.
export function dragDropPosition(rectA, rectB) {
    return {
        x: rectA.x,
        y: roundTo9(
            rectA.y + rectA.height * 0.5 - rectB.height * 0.5,
        ),
    };
}

// §BL: stage frame horizontal inset. The minimum branch returns the verified
// minimum inset; the normal branch is leftStripEdge + ceil(0.66 * width) +
// horizontalInsetFromStrip, matching the recovered ceiling formula.
export function stageFrameHorizontalInset(width, {
    minimumFrame = false,
    leftStripEdgeHorizontalInset = 30.0,
    horizontalInsetFromStrip = 4.0,
    stageFrameMinimumHorizontalInset = 4.0,
} = {}) {
    if (minimumFrame)
        return stageFrameMinimumHorizontalInset;
    return leftStripEdgeHorizontalInset +
        Math.ceil(width * 0.66) +
        horizontalInsetFromStrip;
}

// §BL: vertical inset removes the same amount from top and bottom.
export function insetStageFrameVertically(rect, verticalInset = 4.0) {
    return {
        x: rect.x,
        y: rect.y + verticalInset,
        width: rect.width,
        height: rect.height - verticalInset * 2,
    };
}

// §CK: Swift spring -> CASpringAnimation parameters.
export function springParameters(dampingRatio, response) {
    const omega = (2 * Math.PI) / response;
    return {
        mass: 1.0,
        stiffness: omega * omega,
        damping: 2 * omega * dampingRatio,
        response,
        dampingRatio,
    };
}


// The reverse document provides preference defaults in macOS points for the
// 1728x1117 reference frame, but does not contain an explicit small-display
// scale formula. This adaptive scale is therefore a LinuxHub layout rule, not
// a claimed Apple constant; all item metrics below still come from the
// recovered preference values.
export const REFERENCE_STAGE_FRAME = Object.freeze({
    width: 1728,
    height: 1117,
});

export function stripLayoutScale(width, height) {
    const safeWidth = Number.isFinite(width) && width > 0 ? width : REFERENCE_STAGE_FRAME.width;
    const safeHeight = Number.isFinite(height) && height > 0 ? height : REFERENCE_STAGE_FRAME.height;
    return clamp(Math.min(
        safeWidth / REFERENCE_STAGE_FRAME.width,
        safeHeight / REFERENCE_STAGE_FRAME.height,
    ), 0.65, 1.25);
}

// §4.2 / §4.3: row bounds, item size and spacing come from the recovered
// defaults. Exact upstream selection of row count is marked NOT VERIFIED in
// the reverse document, so this function chooses the largest fitting count
// between leftStripMinimumRowCount and leftStripMaximumRowCount.
export function resolveStripLayout(bounds, preferences) {
    const width = Math.max(1, Number(bounds?.width) || 1);
    const height = Math.max(1, Number(bounds?.height) || 1);
    const scale = stripLayoutScale(width, height);

    const minimumRows = Math.max(1, Math.trunc(preferences.leftStripMinimumRowCount));
    const maximumRows = Math.max(minimumRows, Math.trunc(preferences.leftStripMaximumRowCount));
    const edgeInset = preferences.leftStripEdgeHorizontalInset * scale;
    const spacing = preferences.leftStripPileVerticalSpacing * scale;
    const preferredMinimumHeight = preferences.preferredMinimumItemHeight * scale;
    const maximumHeight = preferences.maximumItemHeight * scale;
    const usableHeight = Math.max(0, height - edgeInset * 2);
    const minimumRowsHeight = (
        usableHeight - spacing * (minimumRows - 1)
    ) / minimumRows;
    const itemHeight = clamp(
        minimumRowsHeight,
        preferredMinimumHeight,
        maximumHeight,
    );
    const rowCapacity = Math.trunc(clamp(
        Math.floor((usableHeight + spacing) / (itemHeight + spacing)),
        minimumRows,
        maximumRows,
    ));
    const itemWidth = Math.min(
        preferences.itemWidth * scale,
        Math.max(preferredMinimumHeight, width - edgeInset * 2),
    );
    const contentHeight = rowCapacity * itemHeight +
        (rowCapacity - 1) * spacing;

    return {
        x: Number(bounds?.x) || 0,
        y: Number(bounds?.y) || 0,
        width,
        height,
        scale,
        edgeInset,
        paddingX: edgeInset,
        paddingY: edgeInset,
        itemWidth,
        itemHeight,
        spacing,
        minimumRows,
        maximumRows,
        rowCapacity,
        panelWidth: Math.min(width, itemWidth + edgeInset * 2),
        contentHeight,
    };
}

// LinuxHub adaptive auto-hide edge width. The base inset is a verified
// preference (30pt), while the max(16px, inset) floor is our small-display
// adaptation because the reverse document marks the edge detector's complete
// formula as NOT VERIFIED.
export function autoHideEdgeWidth(preferences, layoutScale = 1.0) {
    const rawInset = Number(preferences?.leftStripEdgeHorizontalInset);
    const inset = Math.max(
        0.0,
        Number.isFinite(rawInset) ? rawInset : 30.0,
    );
    const scale = Number.isFinite(layoutScale) && layoutScale > 0
        ? layoutScale
        : 1.0;
    return Math.max(AUTO_HIDE_EDGE_MIN_PX, inset) * scale;
}

// The reverse document confirms autoHide=false, autoHideWhenOccluded=true,
// autoHideDelay=0.15s and autoHideOverlapThreshold=30pt, but not the full
// component predicate. This pure decision keeps the verified defaults and
// separates interactive reasons from the delayed occlusion/leave hide.
export function resolveAutoHideDecision({
    preferences = {},
    pointerX = 0,
    pointerY = 0,
    workAreaBounds = null,
    stripBounds = null,
    hovered = false,
    dragging = false,
    stripVisible = true,
    fullscreen = false,
    locked = false,
    occludedOverlap = 0,
} = {}) {
    if (fullscreen) {
        return {
            visible: false,
            reason: 'fullscreen',
            delayMs: 0,
            edgeReveal: false,
        };
    }
    if (locked) {
        return {
            visible: false,
            reason: 'locked',
            delayMs: 0,
            edgeReveal: false,
        };
    }
    if (!preferences.autoHide) {
        return {
            visible: true,
            reason: 'disabled',
            delayMs: 0,
            edgeReveal: false,
        };
    }
    if (hovered || dragging) {
        return {
            visible: true,
            reason: dragging ? 'dragging' : 'hovered',
            delayMs: 0,
            edgeReveal: false,
        };
    }

    const strip = normalizeRect(stripBounds);
    const workArea = normalizeRect(workAreaBounds);
    const insideStrip = stripVisible && strip.width > 0 && strip.height > 0 &&
        pointerX >= strip.x &&
        pointerX <= strip.x + strip.width &&
        pointerY >= strip.y &&
        pointerY <= strip.y + strip.height;
    if (insideStrip) {
        return {
            visible: true,
            reason: 'pointer-strip',
            delayMs: 0,
            edgeReveal: false,
        };
    }

    const edgeWidth = autoHideEdgeWidth(preferences, strip.scale || 1.0);
    const edgeReveal = workArea.width > 0 && workArea.height > 0 &&
        pointerX >= workArea.x &&
        pointerX <= workArea.x + edgeWidth &&
        pointerY >= workArea.y &&
        pointerY <= workArea.y + workArea.height;
    if (edgeReveal) {
        return {
            visible: true,
            reason: 'edge-reveal',
            delayMs: 0,
            edgeReveal: true,
        };
    }

    const threshold = Math.max(
        0.0,
        Number(preferences.autoHideOverlapThreshold) || 0.0,
    );
    if (preferences.autoHideWhenOccluded &&
        Number(occludedOverlap) >= threshold) {
        return {
            visible: false,
            reason: 'occluded',
            delayMs: autoHideDelayMs(preferences),
            edgeReveal: false,
        };
    }

    return {
        visible: false,
        reason: 'pointer-away',
        delayMs: autoHideDelayMs(preferences),
        edgeReveal: false,
    };
}

function normalizeRect(rect) {
    return {
        x: Number(rect?.x) || 0,
        y: Number(rect?.y) || 0,
        width: Math.max(0, Number(rect?.width) || 0),
        height: Math.max(0, Number(rect?.height) || 0),
        scale: Number(rect?.scale) || 1.0,
    };
}

export function autoHideDelayMs(preferences) {
    const seconds = Number(preferences?.autoHideDelay);
    if (!Number.isFinite(seconds) || seconds < 0)
        return 0;
    return Math.round(seconds * 1000);
}

// Verified transition formula (§CP/§DT) is linear over 0.2s. animationSpeed
// is a verified preference whose exact application point is not stated, so
// LinuxHub applies it as a duration divisor, clamped to a usable range.
export function stripTransitionDurationMs(preferences) {
    const speed = clamp(
        Number(preferences?.animationSpeed) || 1.0,
        0.1,
        4.0,
    );
    return Math.max(
        0,
        Math.round((TRANSITION_BASE_DURATION * 1000.0) / speed),
    );
}

export function stripVisibilityProgress(elapsedSeconds, preferences) {
    const speed = clamp(
        Number(preferences?.animationSpeed) || 1.0,
        0.1,
        4.0,
    );
    const elapsed = Math.max(0.0, Number(elapsedSeconds) || 0.0);
    return clamp((elapsed * speed) / TRANSITION_BASE_DURATION, 0.0, 1.0);
}

// Verified hiddenStripPeekWidth default is 0. When hidden, the strip rests
// just outside the work-area edge and reveals only the configured peek width.
export function stripVisibilityPosition({
    visibleBounds,
    workAreaBounds,
    visible = true,
    hiddenPeekWidth = 0.0,
}) {
    const bounds = normalizeRect(visibleBounds);
    const workArea = normalizeRect(workAreaBounds);
    const peek = Math.max(0.0, Number(hiddenPeekWidth) || 0.0);
    return {
        x: visible
            ? bounds.x
            : workArea.x - bounds.width + peek,
        y: bounds.y,
    };
}

// LinuxHub adaptive overlap metric for autoHideWhenOccluded. The reverse
// document does not expose the exact occluded predicate, so we use the
// strongest horizontal/vertical penetration and compare it with the verified
// 30pt autoHideOverlapThreshold.
export function stripOverlapDistance(stripBounds, windowBounds) {
    const a = normalizeRect(stripBounds);
    const b = normalizeRect(windowBounds);
    const overlapWidth = Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x);
    const overlapHeight = Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y);
    if (overlapWidth <= 0 || overlapHeight <= 0)
        return 0.0;
    return Math.max(overlapWidth, overlapHeight);
}

// Vertical drop target for reordering stages in the left strip. The pointer is
// in stage coordinates; scrollOffset is the ScrollView's current adjustment.
export function nearestStageIndex(pointerY, layout, stageCount, scrollOffset = 0) {
    const count = Math.max(0, Math.trunc(stageCount));
    if (count === 0)
        return -1;
    const slot = layout.itemHeight + layout.spacing;
    const relative = pointerY - layout.y - layout.paddingY + scrollOffset;
    const raw = Math.floor((relative + layout.spacing * 0.5) / slot);
    return clamp(raw, 0, count - 1);
}

// The reverse document proves stripHoverScaleDistance=16 and
// stripClickDownScaleDistance=16, but the surrounding scale normalization is
// not fully recovered. LinuxHub normalizes those distances by itemWidth so
// the effect stays visually proportional on every display.
export function stripHoverScale(preferences, baseScale = 1.0) {
    const ratio = clamp(
        preferences.stripHoverScaleDistance / Math.max(1.0, preferences.itemWidth),
        0.0,
        0.25,
    );
    return baseScale * (1.0 + ratio);
}

// Apple's strip hover scales only the card under the pointer; neighbours stay
// at rest (the previous GNOME bell-curve falloff made an un-hovered card move
// too). Resting thumbnails keep the strip's perspective slant and a hovered
// thumbnail straightens; the app icon lives on a separate, non-rotated layer.
export function resolveCardHoverMotion(
    index,
    hoveredIndex,
    preferences,
    baseScale = 1.0,
    actorTiltDegrees = null,
) {
    const hovered = Number.isInteger(hoveredIndex) && hoveredIndex >= 0 &&
        Math.trunc(index) === Math.trunc(hoveredIndex);
    const targetScale = stripHoverScale(preferences, baseScale);
    const enabled = preferences?.enableStrip3DTransform !== false;
    const requestedTilt = Number(actorTiltDegrees);
    const tilt = !enabled
        ? 0.0
        : Number.isFinite(requestedTilt)
            ? requestedTilt
            : GNOME_STRIP_CARD_TILT_DEGREES;
    return {
        scale: hovered ? targetScale : baseScale,
        opacity: 255,
        tiltDegrees: hovered ? 0.0 : tilt,
        flattenFactor: hovered ? 1 : 0,
    };
}

export function stripClickScale(preferences, hoverScale, baseScale = 1.0) {
    const ratio = clamp(
        preferences.stripClickDownScaleDistance / Math.max(1.0, preferences.itemWidth),
        0.0,
        0.25,
    );
    return clamp(hoverScale - baseScale * ratio, baseScale * 0.75, hoverScale);
}

// LinuxHub actor composition helper. The source/thumbnail aspect ratio is
// preserved and upscaling is capped at maxScale; the result is centered in the
// supplied bounds so Clutter.Clone never distorts a window preview.
export function fitSizeWithin(
    bounds,
    sourceWidth,
    sourceHeight,
    maxScale = 1.0,
) {
    const boundWidth = Math.max(0, Number(bounds?.width) || 0);
    const boundHeight = Math.max(0, Number(bounds?.height) || 0);
    const width = Number(sourceWidth) || 0;
    const height = Number(sourceHeight) || 0;
    if (boundWidth <= 0 || boundHeight <= 0 || width <= 0 || height <= 0) {
        return {x: 0, y: 0, width: 0, height: 0, scale: 0};
    }
    const safeMaxScale = Number.isFinite(maxScale) && maxScale > 0
        ? maxScale
        : 1.0;
    const scale = Math.min(
        boundWidth / width,
        boundHeight / height,
        safeMaxScale,
    );
    const fittedWidth = Math.max(1, Math.round(width * scale));
    const fittedHeight = Math.max(1, Math.round(height * scale));
    return {
        x: Math.max(0, Math.round((boundWidth - fittedWidth) / 2)),
        y: Math.max(0, Math.round((boundHeight - fittedHeight) / 2)),
        width: fittedWidth,
        height: fittedHeight,
        scale,
    };
}

// LinuxHub actor composition helper for window previews. macOS Stage Manager
// thumbnails are the window itself, not a letterboxed frame: fill the tile
// completely (cover) so no dark border is ever visible around the preview.
export function coverSizeWithin(bounds, sourceWidth, sourceHeight) {
    const boundWidth = Math.max(0, Number(bounds?.width) || 0);
    const boundHeight = Math.max(0, Number(bounds?.height) || 0);
    const width = Number(sourceWidth) || 0;
    const height = Number(sourceHeight) || 0;
    if (boundWidth <= 0 || boundHeight <= 0 || width <= 0 || height <= 0) {
        return {x: 0, y: 0, width: 0, height: 0, scale: 0};
    }
    const scale = Math.max(boundWidth / width, boundHeight / height);
    const coveredWidth = Math.max(1, Math.round(width * scale));
    const coveredHeight = Math.max(1, Math.round(height * scale));
    return {
        x: Math.round((boundWidth - coveredWidth) / 2),
        y: Math.round((boundHeight - coveredHeight) / 2),
        width: coveredWidth,
        height: coveredHeight,
        scale,
    };
}

// ARC Mode card metrics. This mirrors the reference actor geometry:
//   grid       = 158 x 89 at 1x (the complete window fits inside it)
//   container  = grid + 12px horizontal padding on both sides
//   app icon   = 42px base * 0.92, square, overlapping the lower-left corner
//   full height = grid + icon base - ARC_ICON_OVL
// The previous implementation reused the vertical Stack metrics and therefore
// made the icon a moving badge under a differently-sized container. That was
// the source of both the inconsistent positions and the squashed badges.
export function resolveStageCardMetrics(
    _itemWidth,
    _itemHeight,
    displayScale,
    preferences,
) {
    const scale = clamp(Number(displayScale) || 1, 0.65, 4.0);
    const gridWidth = Math.max(1, Math.round(
        ARC_STRIP_GEOMETRY.baseGridWidth * scale));
    const gridHeight = Math.max(1, Math.round(
        ARC_STRIP_GEOMETRY.baseGridHeight * scale));
    const paddingX = Math.max(4, Math.round(
        ARC_STRIP_GEOMETRY.horizontalPadding * scale));
    const width = Math.max(1, gridWidth + paddingX * 2);

    const iconBaseSize = Math.max(16, Math.round(
        ARC_STRIP_GEOMETRY.baseIconSize * scale));
    const iconSize = Math.max(12, Math.round(iconBaseSize * 0.92));
    const iconOverlap = Math.max(4, Math.round(iconSize * 0.28));
    const iconGapX = Math.max(2, Math.round(iconSize * 0.72));
    const iconGapY = Math.max(1, Math.round(iconSize * 0.14));
    const fullOverlap = Math.max(4, Math.round(
        ARC_STRIP_GEOMETRY.iconOverlap * scale));
    const height = Math.max(1, gridHeight + iconBaseSize - fullOverlap);

    return {
        width,
        height,
        padding: paddingX,
        paddingX,
        paddingY: 0,
        gridWidth,
        gridHeight,
        thumbWidth: gridWidth,
        thumbHeight: gridHeight,
        thumbX: paddingX,
        thumbY: 0,
        iconSize,
        iconBaseSize,
        iconOverlap,
        iconHang: iconOverlap,
        iconGapX,
        iconGapY,
        iconColumnX: paddingX - iconOverlap,
        iconRowY: gridHeight - iconSize + iconOverlap,
        // Kept for callers that still read the old integration names.
        gap: Math.max(4, Math.round(
            Number(preferences?.interItemHorizontalSpacing) || 4)),
    };
}

// LinuxHub compact card for windows explicitly minimized into the Stage
// Manager strip. §R.3 defines the destinations but not the minimized-tile
// geometry, so this is deliberately an integration layout rule.
export function resolveMinimizedCardMetrics(
    itemWidth,
    itemHeight,
    displayScale,
) {
    const width = Math.max(1, Math.round(Number(itemWidth) || 0));
    const fullHeight = Math.max(1, Math.round(Number(itemHeight) || 0));
    const scale = Math.max(0.01, Number(displayScale) || 1);
    const padding = Math.max(4, Math.round(6 * scale));
    const labelHeight = Math.max(14, Math.round(16 * scale));
    const height = Math.max(58, Math.round(fullHeight * 0.58));
    const thumbWidth = Math.max(1, width - padding * 2);
    const thumbHeight = Math.max(1, height - padding * 2 - labelHeight);
    return {
        width,
        height,
        padding,
        labelHeight,
        thumbWidth,
        thumbHeight,
        labelY: height - padding - labelHeight,
    };
}

// ARC Mode paper geometry. `expanded=false` is the collapsed stack that every
// resting pile uses: window 0 stays at (0,0), newer layers fan down-right with
// a small Z rotation. `expanded=true` is the hover fan: layers keep their full
// size and line up vertically by 88% of the grid height, rotation 0. The actor
// layer adds window 0 last so it stays on top of the stack and first in the fan.
export function resolvePileStackLayout(
    bounds,
    windowCount,
    preferences,
    expanded = false,
) {
    const width = Math.max(1, Number(bounds?.width) || 1);
    const height = Math.max(1, Number(bounds?.height) || 1);
    const maximum = Math.max(
        1,
        Math.trunc(preferences?.leftStripPileMaximumWindowCount || 3),
    );
    const count = clamp(Math.trunc(Number(windowCount) || 0), 0, maximum);
    if (count === 0)
        return [];

    if (expanded) {
        const step = Math.max(1, Math.round(
            height * ARC_STRIP_GEOMETRY.fanStepRatio));
        const expandedLayers = [];
        for (let index = 0; index < count; index++) {
            expandedLayers.push({
                windowIndex: index,
                depth: index,
                expanded: true,
                scale: 1.0,
                rotationZ: 0.0,
                x: 0,
                y: index * step,
                width,
                height,
            });
        }
        return expandedLayers;
    }

    const sx = width / ARC_STRIP_GEOMETRY.baseGridWidth;
    const sy = height / ARC_STRIP_GEOMETRY.baseGridHeight;
    const offsets = ARC_STRIP_GEOMETRY.paperOffsets;
    const layers = [];
    for (let index = 0; index < count; index++) {
        const off = offsets[Math.min(index, offsets.length - 1)];
        layers.push({
            windowIndex: index,
            depth: index,
            expanded: false,
            scale: 1.0,
            rotationZ: off.rotation,
            x: Math.round(off.dx * sx),
            y: Math.round(off.dy * sy),
            width,
            height,
        });
    }
    return layers;
}

// LinuxHub strip geometry for the left edge. macOS Stage Manager keeps the
// resting thumbnails at one uniform size and centers the whole vertical set
// on the work area; it does not use ARC Mode's per-distance 0.78 shrink curve.
// Hover/click enlargement is applied later by resolveCardHoverMotion().
export function resolveArcStripGeometry(bounds, cardWidth, cardHeight, displayScale = 1.0) {
    const width = Math.max(1, Number(bounds?.width) || 1);
    const height = Math.max(1, Number(bounds?.height) || 1);
    const scale = Number.isFinite(displayScale) && displayScale > 0
        ? displayScale
        : 1.0;
    const w = Math.max(1, Number(cardWidth) || 1);
    const h = Math.max(1, Number(cardHeight) || 1);
    const frontCenterX = w * 0.5;
    const frontCenterY = height * 0.5;
    const spacing = Math.max(6, Math.round(16 * scale));
    return {
        width,
        height,
        frontCenterX,
        frontCenterY,
        arcCenterX: frontCenterX,
        arcCenterY: frontCenterY,
        cardWidth: w,
        cardHeight: h,
        spacing,
        scaleFalloff: 1.0,
    };
}

// Resolve one card in the uniform vertical strip. Index 0 is the top card of
// the already-ordered array; count is the total number of visible cards. The
// full stack height is centered on the panel center on every call, so 2/3/4/5/6
// cards always settle as one centered group. `offset` is kept only so older
// callers can continue passing it; resting geometry never depends on it.
export function resolveArcCardLayout(index, offset, geometry) {
    const geo = geometry ?? {};
    const i = Number(index);
    const count = Math.max(1, Number(geo.count ?? geo.cardCount ?? 0) || 0);
    if (!Number.isFinite(i) || i < 0 || i >= count) {
        return {
            visible: false,
            relIndex: i - Number(offset),
            angleDegrees: 0,
            x: 0,
            y: 0,
            centerX: 0,
            centerY: 0,
            scale: 0,
            opacity: 0,
        };
    }
    const cardWidth = Math.max(1, Number(geo.cardWidth) || 1);
    const cardHeight = Math.max(1, Number(geo.cardHeight) || 1);
    const frontCenterX = Number.isFinite(Number(geo.frontCenterX))
        ? Number(geo.frontCenterX)
        : cardWidth * 0.5;
    const panelHeight = Math.max(cardHeight, Number(geo.height) || cardHeight);
    const frontCenterY = Number.isFinite(Number(geo.frontCenterY))
        ? Number(geo.frontCenterY)
        : panelHeight * 0.5;
    const spacing = Math.max(0, Number(geo.spacing) || 0);
    const totalHeight = count * cardHeight + Math.max(0, count - 1) * spacing;
    const topY = frontCenterY - totalHeight * 0.5;
    const cardCenterY = topY + i * (cardHeight + spacing) + cardHeight * 0.5;
    const leftBaseline = frontCenterX - cardWidth * 0.5;
    return {
        visible: true,
        relIndex: i - Number(offset),
        angleDegrees: 0,
        x: Math.round(leftBaseline),
        y: Math.round(cardTopY(cardCenterY, cardHeight)),
        centerX: frontCenterX,
        centerY: cardCenterY,
        scale: 1.0,
        opacity: 255,
    };
}

function cardTopY(centerY, cardHeight) {
    return centerY - cardHeight * 0.5;
}

export function resolveStripPanelHeight(layout, stageCount, {
    minimizedTopCount = 0,
    minimizedBottomCount = 0,
} = {}) {
    const count = Math.max(0, Math.trunc(Number(stageCount) || 0));
    if (count === 0)
        return 0;
    const rows = Math.min(count, Math.max(1, layout.rowCapacity));
    const stageContentHeight = rows * layout.itemHeight +
        Math.max(0, rows - 1) * layout.spacing;
    const topCount = Math.max(0, Math.trunc(Number(minimizedTopCount) || 0));
    const bottomCount = Math.max(
        0, Math.trunc(Number(minimizedBottomCount) || 0));
    const minimized = resolveMinimizedCardMetrics(
        layout.itemWidth, layout.itemHeight, layout.scale);
    const minimizedBlockHeight = countValue => countValue > 0
        ? countValue * minimized.height +
            Math.max(0, countValue - 1) * layout.spacing
        : 0;
    const topHeight = minimizedBlockHeight(topCount);
    const bottomHeight = minimizedBlockHeight(bottomCount);
    // The stage section is always present. Each non-empty minimized shelf adds
    // one inter-section gap in the parent vertical box.
    const sectionGaps = (topCount > 0 ? layout.spacing : 0) +
        (bottomCount > 0 ? layout.spacing : 0);
    const contentHeight = stageContentHeight + topHeight + bottomHeight +
        sectionGaps;
    return Math.min(
        layout.height,
        contentHeight + layout.paddingY * 2,
    );
}

export const STAGE_SNAPSHOT_TRANSITION = Object.freeze({
    INITIAL: 'initial',
    NOOP: 'noop',
    SWITCH: 'switch',
    REORDER: 'reorder',
    MERGE: 'merge',
    CLOSE: 'close',
    OPEN: 'open',
    CONTENT: 'content',
});

function stageSnapshotEntries(snapshot) {
    const stages = Array.isArray(snapshot?.stages) ? snapshot.stages : [];
    return stages
        .filter(stage => stage && stage.id !== undefined && stage.id !== null)
        .map((stage, index) => ({
            id: String(stage.id),
            index,
            windowIDs: Array.isArray(stage.windowIDs)
                ? stage.windowIDs.map(id => String(id))
                : [],
            keepEmpty: Boolean(stage.keepEmpty),
            isCurrent: Boolean(stage.isCurrent),
        }));
}

function sameStringList(left, right) {
    if (left.length !== right.length)
        return false;
    return left.every((value, index) => value === right[index]);
}

function sameStringSet(left, right) {
    if (left.length !== right.length)
        return false;
    const rightSet = new Set(right);
    return left.every(value => rightSet.has(value));
}

// Classifies a runtime snapshot change without relying on GNOME Shell actor
// state. The recovered reverse document verifies the 0.2 s linear transition
// and interpolation formula, but does not provide per-event curves; these
// labels are therefore a LinuxHub actor-layer integration adapter.
export function classifyStageSnapshotTransition(previousSnapshot, nextSnapshot) {
    const previous = stageSnapshotEntries(previousSnapshot);
    const next = stageSnapshotEntries(nextSnapshot);
    if (previous.length === 0)
        return next.length === 0
            ? STAGE_SNAPSHOT_TRANSITION.NOOP
            : STAGE_SNAPSHOT_TRANSITION.INITIAL;
    if (next.length === 0)
        return STAGE_SNAPSHOT_TRANSITION.CLOSE;

    const previousIDs = previous.map(stage => stage.id);
    const nextIDs = next.map(stage => stage.id);
    if (sameStringList(previousIDs, nextIDs)) {
        if (Boolean(previousSnapshot?.currentStageID) !==
            Boolean(nextSnapshot?.currentStageID) ||
            String(previousSnapshot?.currentStageID ?? '') !==
                String(nextSnapshot?.currentStageID ?? '')) {
            return STAGE_SNAPSHOT_TRANSITION.SWITCH;
        }
        const nextByID = new Map(next.map(stage => [stage.id, stage]));
        const contentChanged = previous.some(stage =>
            !sameStringList(
                stage.windowIDs,
                nextByID.get(stage.id)?.windowIDs ?? [],
            ));
        return contentChanged
            ? STAGE_SNAPSHOT_TRANSITION.CONTENT
            : STAGE_SNAPSHOT_TRANSITION.NOOP;
    }

    if (sameStringSet(previousIDs, nextIDs))
        return STAGE_SNAPSHOT_TRANSITION.REORDER;

    const previousSet = new Set(previousIDs);
    const nextSet = new Set(nextIDs);
    const removed = previous.filter(stage => !nextSet.has(stage.id));
    const added = next.filter(stage => !previousSet.has(stage.id));
    if (removed.length > 0) {
        const removedWindowIDs = new Set(
            removed.flatMap(stage => stage.windowIDs),
        );
        const hasMergeTarget = next.some(stage =>
            stage.windowIDs.some(windowID => removedWindowIDs.has(windowID)));
        if (hasMergeTarget)
            return STAGE_SNAPSHOT_TRANSITION.MERGE;
    }
    if (removed.length > 0 && added.length === 0)
        return STAGE_SNAPSHOT_TRANSITION.CLOSE;
    if (added.length > 0 && removed.length === 0)
        return STAGE_SNAPSHOT_TRANSITION.OPEN;
    return removed.length > 0
        ? STAGE_SNAPSHOT_TRANSITION.CLOSE
        : STAGE_SNAPSHOT_TRANSITION.OPEN;
}

// Builds per-card actor start values for a Stage Manager snapshot change.
// Existing cards start from their previous vertical slot and slide into the
// new layout; entered cards fade/slide in; a merge target contracts toward its
// absorbed card; a newly selected Stage gets a short selection emphasis. The
// 0.2 s duration and linear interpolation remain verified; the mapping from
// those events to these actor values is a LinuxHub integration rule.
export function resolveStageCardTransitions(
    previousSnapshot,
    nextSnapshot,
    {
        layout = null,
        preferences = null,
        panelRebuilt = false,
    } = {},
) {
    const previous = stageSnapshotEntries(previousSnapshot);
    const next = stageSnapshotEntries(nextSnapshot);
    const previousByID = new Map(previous.map(stage => [stage.id, stage]));
    const previousIDs = previous.map(stage => stage.id);
    const nextIDs = next.map(stage => stage.id);
    const previousSet = new Set(previousIDs);
    const nextSet = new Set(nextIDs);
    const removedStageIDs = previous
        .filter(stage => !nextSet.has(stage.id))
        .map(stage => stage.id);
    const kind = classifyStageSnapshotTransition(
        previousSnapshot, nextSnapshot);

    let mergeTargetStageID = null;
    if (kind === STAGE_SNAPSHOT_TRANSITION.MERGE) {
        const removedWindowIDs = new Set(previous
            .filter(stage => !nextSet.has(stage.id))
            .flatMap(stage => stage.windowIDs));
        const target = next.find(stage =>
            stage.windowIDs.some(windowID => removedWindowIDs.has(windowID)));
        mergeTargetStageID = target?.id ?? null;
    }

    const scale = clamp(Number(layout?.scale) || 1.0, 0.01, 4.0);
    const slot = Math.max(
        0,
        Math.round(Number(layout?.itemHeight) || 0),
    ) + Math.max(
        0,
        Math.round(Number(layout?.spacing) || 0),
    );
    const entranceOffsetY = 18.0 * scale;
    const durationMs = stripTransitionDurationMs(preferences);
    const cards = next.map((stage, index) => {
        const previousStage = previousByID.get(stage.id) ?? null;
        const windowSetChanged = !previousStage ||
            !sameStringList(previousStage.windowIDs, stage.windowIDs);
        if (!previousStage || panelRebuilt) {
            return {
                stageID: stage.id,
                index,
                previousIndex: previousStage?.index ?? -1,
                entered: true,
                moved: false,
                currentChanged: Boolean(stage.isCurrent) &&
                    !Boolean(previousStage?.isCurrent),
                windowSetChanged,
                fromScale: 0.94,
                fromOpacity: 0,
                fromTranslationY: entranceOffsetY,
                shouldAnimate: true,
            };
        }

        const currentChanged = previousStage.isCurrent !== stage.isCurrent;
        let fromScale = 1.0;
        let fromOpacity = 235;
        if (kind === STAGE_SNAPSHOT_TRANSITION.MERGE &&
            stage.id === mergeTargetStageID) {
            fromScale = 0.94;
            fromOpacity = 184;
        } else if (currentChanged && stage.isCurrent) {
            fromScale = 0.96;
            fromOpacity = 176;
        } else if (kind === STAGE_SNAPSHOT_TRANSITION.CONTENT &&
            windowSetChanged) {
            fromScale = 0.97;
            fromOpacity = 196;
        }
        const fromTranslationY = (previousStage.index - index) * slot;
        const shouldAnimate = currentChanged ||
            windowSetChanged ||
            fromTranslationY !== 0 ||
            fromScale !== 1.0 ||
            fromOpacity !== 235;
        return {
            stageID: stage.id,
            index,
            previousIndex: previousStage.index,
            entered: false,
            moved: previousStage.index !== index,
            currentChanged,
            windowSetChanged,
            fromScale,
            fromOpacity,
            fromTranslationY,
            shouldAnimate,
        };
    });

    return {
        kind,
        durationMs,
        cards,
        removedStageIDs,
        mergeTargetStageID,
    };
}
