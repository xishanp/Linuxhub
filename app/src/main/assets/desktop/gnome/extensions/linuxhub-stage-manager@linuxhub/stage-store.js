// Persistent LinuxHub Stage Manager state document.
//
// The GNOME extension uses this as its single source of truth for on/off state
// and Stage Manager preferences, plus the persisted per-workspace session
// snapshot. It is GI-free for direct unit testing.

import {
    AppWindowGroupingBehavior,
    DEFAULT_PREFERENCES,
    PREFERENCE_SCHEMA_VERSION,
    STAGE_LOCK_STATE_VERSION,
    StageManagerMinimizationBehavior,
    createStageManagerLockState,
} from './stage-core.js';

export const STAGE_MANAGER_CONFIG_VERSION = PREFERENCE_SCHEMA_VERSION;

function isPlainObject(value) {
    return value !== null &&
        typeof value === 'object' &&
        !Array.isArray(value);
}

function normalizePreferences(raw) {
    const out = {...DEFAULT_PREFERENCES};
    if (!isPlainObject(raw))
        return out;

    for (const [key, fallback] of Object.entries(DEFAULT_PREFERENCES)) {
        const value = raw[key];
        if (typeof fallback === 'number') {
            if (typeof value === 'number' && Number.isFinite(value))
                out[key] = value;
        } else if (typeof fallback === 'boolean') {
            if (typeof value === 'boolean')
                out[key] = value;
        }
    }

    const grouping = out.appWindowGroupingBehavior;
    if (!Object.values(AppWindowGroupingBehavior).includes(grouping))
        out.appWindowGroupingBehavior = AppWindowGroupingBehavior.ALL_WINDOWS;

    const minimization = out.stageManagerMinimizationBehavior;
    if (!Object.values(StageManagerMinimizationBehavior).includes(minimization))
        out.stageManagerMinimizationBehavior = StageManagerMinimizationBehavior.STRIP;

    return out;
}

function normalizeSessionState(raw) {
    if (!isPlainObject(raw) || raw.version !== STAGE_LOCK_STATE_VERSION)
        return null;
    return createStageManagerLockState(raw.workspaces);
}

export function normalizeStageManagerConfig(raw) {
    const source = isPlainObject(raw) ? raw : {};
    const version = Number.isInteger(source.version) && source.version > 0
        ? source.version
        : STAGE_MANAGER_CONFIG_VERSION;
    return {
        version,
        enabled: typeof source.enabled === 'boolean' ? source.enabled : false,
        preferences: normalizePreferences(source.preferences),
        session: normalizeSessionState(source.session),
    };
}

export function defaultStageManagerConfig() {
    return normalizeStageManagerConfig({});
}

export function tryParseStageManagerConfig(text) {
    if (typeof text !== 'string' || text.trim().length === 0)
        return null;
    try {
        const parsed = JSON.parse(text);
        if (!isPlainObject(parsed))
            return null;
        return normalizeStageManagerConfig(parsed);
    } catch (e) {
        return null;
    }
}

export function parseStageManagerConfig(text) {
    return tryParseStageManagerConfig(text) ?? defaultStageManagerConfig();
}

export function serializeStageManagerConfig(config) {
    return `${JSON.stringify(normalizeStageManagerConfig(config), null, 2)}\n`;
}

export function stageManagerConfigsEqual(a, b) {
    return serializeStageManagerConfig(a) === serializeStageManagerConfig(b);
}
