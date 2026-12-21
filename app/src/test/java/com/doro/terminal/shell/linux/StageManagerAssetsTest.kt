package com.doro.terminal.shell.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StageManagerAssetsTest {
    private val extensionUuid = "linuxhub-stage-manager@linuxhub"
    private val extensionDir = File("src/main/assets/desktop/gnome/extensions/$extensionUuid")

    @Test
    fun sessionModeEnablesTheStageManagerExtension() {
        val sessionMode = File("src/main/assets/desktop/gnome/linuxhub-ubuntu-min.json")
            .readText()
        assertTrue(sessionMode.contains("\"$extensionUuid\""))
        assertTrue(sessionMode.contains("\"tiling-assistant@ubuntu.com\""))
    }

    @Test
    fun desktopDefaultsEnableTheStageManagerExtension() {
        val script = File("src/main/assets/desktop/gnome/apply-ubuntu-defaults.sh")
        val text = script.readText()
        assertTrue(text.contains("'$extensionUuid'"))
        assertTrue(text.contains("gsettings set org.gnome.shell enabled-extensions"))

        val validation = ProcessBuilder("/bin/sh", "-n", script.path)
            .redirectErrorStream(true)
            .start()
        val diagnostics = validation.inputStream.bufferedReader().use { it.readText() }
        assertEquals(diagnostics, 0, validation.waitFor())
    }

    @Test
    fun extensionMetadataTargetsGnome46() {
        val metadata = File(extensionDir, "metadata.json").readText()
        assertTrue(metadata.contains("\"uuid\": \"$extensionUuid\""))
        assertTrue(metadata.contains("\"shell-version\": [\"46\"]"))
        assertTrue(metadata.contains(
            "\"settings-schema\": \"org.gnome.shell.extensions.linuxhub-stage-manager\""))
    }

    @Test
    fun extensionBundleShipsEntryAndAllLocalModules() {
        val required = listOf(
            "extension.js",
            "metadata.json",
            "stage-core.js",
            "stage-layout.js",
            "stage-runtime.js",
            "stage-sidebar.js",
            "stage-store.js",
            "stylesheet.css",
            "schemas/org.gnome.shell.extensions.linuxhub-stage-manager.gschema.xml",
            "schemas/gschemas.compiled",
        )
        required.forEach { name ->
            val file = File(extensionDir, name)
            assertTrue("missing $name", file.isFile)
            assertTrue("empty $name", file.length() > 0)
        }

        val localImport = Regex("""from ['"]\./([^'"]+)['"]""")
        extensionDir.listFiles { file -> file.extension == "js" }
            .orEmpty()
            .forEach { file ->
                localImport.findAll(file.readText()).forEach { match ->
                    assertTrue(
                        "missing imported module ${match.groupValues[1]} from ${file.name}",
                        File(extensionDir, match.groupValues[1]).isFile,
                    )
                }
            }
    }

    @Test
    fun sidebarUsesLiveClonesAndNativeInputEvents() {
        val sidebar = File(extensionDir, "stage-sidebar.js").readText()
        assertTrue(sidebar.contains("new Clutter.Clone("))
        assertTrue(sidebar.contains("source: info.actor"))
        assertTrue(sidebar.contains("button-press-event"))
        assertTrue(sidebar.contains("button-release-event"))
        assertTrue(sidebar.contains("scroll-event"))
        assertTrue(sidebar.contains("switchToStage"))
        assertTrue(sidebar.contains("resolvePileStackLayout"))
        assertTrue(sidebar.contains("stripStages"))
        assertTrue(sidebar.contains("reorderStage(drag.stageID, targetOrder)"))
        assertTrue(sidebar.contains("stripHoverScale"))
        assertTrue(sidebar.contains("stripClickScale"))
        assertTrue(sidebar.contains("paint_to_content"))
        assertTrue(sidebar.contains("_captureSnapshot"))
        assertFalse(sidebar.contains("mergeStages(stage.id, currentStageID)"))
        assertTrue(sidebar.contains("resolveAutoHideDecision"))
        assertTrue(sidebar.contains("_buildAutoHideEdge"))
        assertTrue(sidebar.contains("stripVisibilityPosition"))
        assertTrue(sidebar.contains("stripTransitionDurationMs"))
        assertTrue(sidebar.contains("Main.sessionMode"))
        assertTrue(sidebar.contains("BUTTON1_MASK"))
        assertTrue(sidebar.contains("KEY_Escape"))
        assertTrue(sidebar.contains("_armDragPoll"))
        // Desktop belongs to DING/Shell: no captured-event or fullscreen
        // catcher. Blank-desktop recognition is read-only polling and the
        // actual gesture remains native.
        assertFalse(sidebar.contains("captured-event"))
        assertFalse(sidebar.contains("St.Widget({\n                reactive: true,\n                can_focus: false,"))
        assertTrue(sidebar.contains("window_group"))
        assertTrue(sidebar.contains("_backgroundGroup"))
        assertTrue(sidebar.contains("_isDesktopBlankAt"))
        assertTrue(sidebar.contains("_dingGrid"))
        // DING is a single reactive full-desktop surface; blank clicks must be
        // classified by its icon grid, not by actor reactivity.
        assertTrue(sidebar.contains("return !this._dingIconAreaContains(x, y, monitor);"))
        assertFalse(sidebar.contains("if (cursor.reactive)"))
        assertTrue(sidebar.contains("get_actor_at_pos"))
        assertTrue(sidebar.contains("toggleEmptyStage"))
        assertTrue(sidebar.contains("_desktopWindowSignals"))
        assertTrue(sidebar.contains("notify::user-time"))
        assertTrue(sidebar.contains("Clutter.get_current_event"))
        assertTrue(sidebar.contains("_onDesktopWindowUserTime"))
        assertTrue(sidebar.contains("_startAnchorSync"))
        assertTrue(sidebar.contains("syncWindowAnchors"))
        assertFalse(sidebar.contains("_desktopPressPoint"))
        assertFalse(sidebar.contains("onBackground"))
        for (part in listOf("_buildPanel", "_buildCard", "_buildMinimizedCard",
            "_buildPreviewLayer", "_buildAppIcons", "_wireCardEvents",
            "_onCardHover", "_onCardPress", "_onCardRelease", "_animateBuiltCards",
            "_attachDragMotion", "new Clutter.Clone", "restoreMinimizedWindow",
            "button-press-event", "button-release-event", "Main.overview"))
            assertTrue(part, sidebar.contains(part))

        val extension = File(extensionDir, "extension.js").readText()
        assertTrue(extension.contains("new StageSidebar(this._controller)"))
        assertTrue(extension.contains("this._sidebar.start()"))
        assertTrue(extension.contains("this._sidebar.stop()"))
    }

    @Test
    fun runtimeExposesUiStateAndStageOperations() {
        val runtime = File(extensionDir, "stage-runtime.js").readText()
        assertTrue(runtime.contains("getActiveSnapshot()"))
        assertTrue(runtime.contains("switchToStage(stageID"))
        assertTrue(runtime.contains("reorderStage(stageID, targetIndex)"))
        assertTrue(runtime.contains("mergeStages(sourceStageID, targetStageID)"))
        assertTrue(runtime.contains("moveWindowToStage(windowID, targetStageID, options = {})"))
        assertTrue(runtime.contains("connectRuntime(listener)"))
        assertTrue(runtime.contains("ShowEmptyStage"))
        assertTrue(runtime.contains("showEmptyStage()"))
        assertTrue(runtime.contains("toggleEmptyStage()"))
        assertTrue(runtime.contains("stripStages"))
        assertTrue(runtime.contains("size-change"))
        assertTrue(runtime.contains("in-fullscreen-changed"))
        assertTrue(runtime.contains("isWindowMaximized"))
        assertTrue(runtime.contains("maximized"))
        assertTrue(runtime.contains("_onWindowSizeChange"))
        assertTrue(runtime.contains("_onDisplayFullscreenChanged"))
        assertTrue(runtime.contains("active-workspace-changed"))
        assertTrue(runtime.contains("workspace-added"))
        assertTrue(runtime.contains("workspace-removed"))
        assertTrue(runtime.contains("_onActiveWorkspaceChanged"))
        assertTrue(sidebarContains("_isFullscreen"))
        assertTrue(sidebarContains("_isLocked"))
        assertTrue(sidebarContains("Main.sessionMode"))
    }

    private fun sidebarContains(token: String): Boolean =
        File(extensionDir, "stage-sidebar.js").readText().contains(token)

    @Test
    fun cycleKeysShiftClickAndMomentumAreWired() {
        val extension = File(extensionDir, "extension.js").readText()
        assertTrue(extension.contains("Main.wm.addKeybinding"))
        assertTrue(extension.contains("Main.wm.removeKeybinding"))
        assertTrue(extension.contains("Meta.KeyBindingFlags.NONE"))
        assertTrue(extension.contains("Shell.ActionMode.NORMAL | Shell.ActionMode.OVERVIEW"))
        assertTrue(extension.contains("this.getSettings()"))
        assertTrue(extension.contains("cycleStage(1)"))
        assertTrue(extension.contains("cycleStage(-1)"))
        assertTrue(extension.contains("cycleWindow(1)"))
        assertTrue(extension.contains("cycleWindow(-1)"))

        val schema = File(
            extensionDir,
            "schemas/org.gnome.shell.extensions.linuxhub-stage-manager.gschema.xml",
        ).readText()
        listOf(
            "toggle-stage-manager",
            "cycle-stage-forward",
            "cycle-stage-backward",
            "cycle-window-forward",
            "cycle-window-backward",
        ).forEach { key -> assertTrue("missing schema key $key", schema.contains(key)) }

        val core = File(extensionDir, "stage-core.js").readText()
        assertTrue(core.contains("resolveCycleIndex"))
        assertTrue(core.contains("cycleStage(direction"))
        assertTrue(core.contains("cycleWindow(currentWindowID"))

        val runtime = File(extensionDir, "stage-runtime.js").readText()
        assertTrue(runtime.contains("cycleStage(direction = 1)"))
        assertTrue(runtime.contains("cycleWindow(direction = 1)"))
        assertTrue(runtime.contains("target.activate(global.get_current_time())"))

        val layout = File(extensionDir, "stage-layout.js").readText()
        assertTrue(layout.contains("SCROLL_MOMENTUM_FRAME_MS"))
        assertTrue(layout.contains("resolveScrollMomentum"))

        val sidebar = File(extensionDir, "stage-sidebar.js").readText()
        assertTrue(sidebar.contains("SHIFT_MASK"))
        assertTrue(sidebar.contains("enableShiftClickToAddToSet"))
        assertTrue(sidebar.contains("_handleShiftClickStage"))
        assertFalse(sidebar.contains("mergeStages(stage.id, currentStageID)"))
        // The uniform centered strip is not a scroll carousel.
        assertFalse(sidebar.contains("_scrollMomentumId"))
        assertFalse(sidebar.contains("resolveScrollMomentum"))
    }

    @Test
    fun minimizationAndDragFeedbackContractsAreWired() {
        val core = File(extensionDir, "stage-core.js").readText()
        assertTrue(core.contains("resolveMinimizationPlacement"))
        assertTrue(core.contains("StageManagerMinimizationBehavior"))

        val layout = File(extensionDir, "stage-layout.js").readText()
        assertTrue(layout.contains("resolveCardHoverMotion"))
        assertTrue(layout.contains("STAGE_SNAPSHOT_TRANSITION"))
        assertTrue(layout.contains("classifyStageSnapshotTransition"))
        assertTrue(layout.contains("resolveStageCardTransitions"))
        assertTrue(layout.contains("resolveStripPerspective"))
        assertTrue(layout.contains("resolveMinimizedCardMetrics"))
        assertTrue(layout.contains("minimizedTopCount"))
        assertTrue(layout.contains("minimizedBottomCount"))
        assertTrue(layout.contains("resolveMinimizedDragPreview"))
        assertTrue(layout.contains("MINIMIZED_DRAG_GEOMETRY"))
        // R040: the grown preview follows the pointer without edge snapping.
        assertFalse(layout.contains("areaX + margin"))

        val runtime = File(extensionDir, "stage-runtime.js").readText()
        assertTrue(runtime.contains("RestoreMinimizedWindow"))
        assertTrue(runtime.contains("restoreMinimizedWindow"))
        assertTrue(runtime.contains("minimizedWindows"))
        assertTrue(runtime.contains("minimizationPlacement"))
        assertTrue(runtime.contains("_engineBusy"))
        assertTrue(runtime.contains("_startEngineTransition"))
        assertTrue(runtime.contains("get_icon_geometry"))
        assertTrue(runtime.contains("_syncWorkspaceVisibility(entry)"))
        assertTrue(runtime.contains("_activateStageForFocusedWindow"))
        assertTrue(runtime.contains("_activateStageForFocusedWindow(entry)"))
        assertTrue(runtime.contains("busy?.direction === 'visible'"))
        assertTrue(runtime.contains("_windowMinimizeSignals"))
        assertTrue(runtime.contains("notify::minimized"))
        assertTrue(runtime.contains("_onWindowMinimizedChanged"))
        assertTrue(runtime.contains("_setPersistentWindowAnchor"))
        assertTrue(runtime.contains("_restoreAllFallbackAnchors"))
        assertTrue(runtime.contains("syncWindowAnchors"))
        assertTrue(runtime.contains("_captureWindowSnapshot"))
        assertTrue(runtime.contains("setWindowSnapshotProvider"))
        assertTrue(runtime.contains("_pendingRestoreAnchors"))
        assertTrue(runtime.contains("_focusAfterEngineRestore"))
        assertTrue(runtime.contains("restoreMinimizedWindow(windowID, rect = null)"))
        assertTrue(runtime.contains("restoreStageAt(stageID, windowID = null, rect = null)"))
        // R040: drag-out joins the current Stage (never minimizes the other
        // window) and waits for the real frame rect before unminimizing.
        assertTrue(runtime.contains("_pendingVisibleRestores"))
        assertTrue(runtime.contains("_restoreGeometryReady"))
        assertTrue(runtime.contains("_waitForRestoreGeometry"))
        assertTrue(runtime.contains("_windowFrameRect"))
        assertTrue(runtime.contains("_rectsMatch"))
        // Drag-out restore must land at the release rect, not the stale
        // pre-minimize parked geometry.
        assertTrue(runtime.contains("const restoreRect = this._pendingRestoreAnchors.get(win) ?? null;"))
        assertTrue(runtime.contains("const target = restoreRect ?? this._anchorRect(anchor);"))
        assertTrue(runtime.contains("const geometry = restoreRect ? {"))
        assertTrue(runtime.contains("moveWindowToStage("))

        val sidebar = File(extensionDir, "stage-sidebar.js").readText()
        assertTrue(sidebar.contains("_stageBox"))
        assertTrue(sidebar.contains("_minimizedTop"))
        assertTrue(sidebar.contains("_minimizedBottom"))
        assertTrue(sidebar.contains("_minimizedCards"))
        assertTrue(sidebar.contains("resolveCardHoverMotion"))
        assertTrue(sidebar.contains("resolveStripPerspective"))
        assertTrue(sidebar.contains("resolveMinimizedCardMetrics"))
        assertFalse(sidebar.contains("rotation_angle_y"))
        assertTrue(sidebar.contains("rotation_angle_z"))
        assertTrue(sidebar.contains("_animateBuiltCards"))
        assertTrue(sidebar.contains("_dragGhost"))
        assertTrue(sidebar.contains("_dragTargetCard"))
        assertTrue(sidebar.contains("_dragSettle"))
        assertTrue(sidebar.contains("_startDragSettle"))
        assertTrue(sidebar.contains("_finishDragSettle"))
        assertTrue(sidebar.contains("_landingForCard"))
        assertTrue(sidebar.contains("onComplete"))
        assertTrue(sidebar.contains("_animateBuiltCards(cardTransition"))
        assertTrue(sidebar.contains("_prewarmCurrentStageSnapshots"))
        assertTrue(sidebar.contains("setWindowSnapshotProvider"))
        assertTrue(sidebar.contains("get_transformed_size"))
        assertTrue(sidebar.contains("linuxhub-stage-card-drop-target"))
        assertTrue(sidebar.contains("resolveMinimizedDragPreview"))
        assertTrue(sidebar.contains("_startWindowDrag"))
        assertTrue(sidebar.contains("_createWindowDragGhost"))
        assertTrue(sidebar.contains("_updateWindowDragPreview"))
        assertTrue(sidebar.contains("_landingForRect"))
        assertTrue(sidebar.contains("growCommitted"))
        assertTrue(sidebar.contains("windowDragKind"))
        assertTrue(sidebar.contains("restoreStageAt("))

        val stylesheet = File(extensionDir, "stylesheet.css").readText()
        assertTrue(stylesheet.contains(".linuxhub-stage-minimized-card"))
        assertTrue(stylesheet.contains(".linuxhub-stage-minimized-card-strip"))
        assertTrue(stylesheet.contains(".linuxhub-stage-minimized-card-strip-bottom"))
        assertTrue(stylesheet.contains(".linuxhub-stage-minimized-preview"))
        assertTrue(stylesheet.contains(".linuxhub-stage-minimized-label"))
        assertTrue(stylesheet.contains(".linuxhub-stage-drag-ghost"))
        assertTrue(stylesheet.contains(".linuxhub-stage-card-drop-target"))
    }

    @Test
    fun lockScreenStateAndStickyWindowContractsAreWired() {
        val core = File(extensionDir, "stage-core.js").readText()
        assertTrue(core.contains("STAGE_LOCK_STATE_VERSION"))
        assertTrue(core.contains("createStageManagerLockState"))
        assertTrue(core.contains("stageManagerLockStateMap"))
        assertTrue(core.contains("restoreStageManagerCore"))
        assertTrue(core.contains("getStageIDForWindow(record.id)"))
        assertTrue(core.contains("stableSequence"))
        assertTrue(core.contains("sequencePid"))
        assertTrue(core.contains("sequenceAppId"))
        assertTrue(core.contains("remainingRestoredWindowCount"))
        assertTrue(core.contains("buildWindowIDRemap"))
        assertTrue(core.contains("buildRestoreWindowIDMap"))
        assertTrue(core.contains("detachSavedWindow"))
        assertTrue(core.contains("remapWindowIDsInState"))

        val runtime = File(extensionDir, "stage-runtime.js").readText()
        assertTrue(runtime.contains("is_on_all_workspaces"))
        assertTrue(runtime.contains("is_always_on_all_workspaces"))
        assertTrue(runtime.contains("exportState()"))
        assertTrue(runtime.contains("_pendingRestore"))
        assertTrue(runtime.contains("_deferredRestore"))
        assertTrue(runtime.contains("_rebuildDeferredWorkspace"))
        assertTrue(runtime.contains("_clearDeferredRestore"))
        assertTrue(runtime.contains("workspace-changed"))
        assertTrue(runtime.contains("_windowWorkspaceSignals"))
        assertTrue(runtime.contains("_onWindowWorkspaceChanged"))
        assertTrue(runtime.contains("_migrateWindowWorkspace"))
        assertTrue(runtime.contains("_detachDeferredWindow"))
        assertTrue(runtime.contains("_deferredSavedID"))
        assertTrue(runtime.contains("_removeDeferredDestroyedWindow"))
        assertTrue(runtime.contains("excludedWindowID"))
        assertTrue(runtime.contains("_windowRecordForWorkspace"))
        assertTrue(runtime.contains("_pendingWorkspaceMoves"))
        assertTrue(runtime.contains("remainingRestoredWindowCount("))
        assertTrue(runtime.contains("stageManagerLockStateMap(restoredState)"))
        assertTrue(runtime.contains("restoreStageManagerCore("))
        assertTrue(runtime.contains("_workspaceIndex(workspace)"))
        assertTrue(runtime.contains("trackerId.startsWith('window:')"))
        assertTrue(runtime.contains("get_gtk_application_id"))
        assertTrue(runtime.contains("get_stable_sequence"))
        assertTrue(runtime.contains("_scheduleSessionPersist"))
        assertTrue(runtime.contains("_persistRuntimeSession"))
        assertTrue(runtime.contains("this._config.session"))
        assertTrue(runtime.contains("this._runtime.exportState()"))

        val extension = File(extensionDir, "extension.js").readText()
        assertTrue(extension.contains("this._lockState"))
        assertTrue(extension.contains("Main.sessionMode?.isLocked"))
        assertTrue(extension.contains("this._controller?.exportState?.()"))
        assertTrue(extension.contains("this._controller.start(restoredState)"))

        val store = File(extensionDir, "stage-store.js").readText()
        assertTrue(store.contains("normalizeSessionState"))
        assertTrue(store.contains("session: normalizeSessionState"))
        assertTrue(store.contains("createStageManagerLockState"))

        val metadata = File(extensionDir, "metadata.json").readText()
        assertTrue(!metadata.contains("unlock-dialog"))
    }

    @Test
    fun liquidGlassStylesheetShipsWithSidebarClasses() {
        val stylesheet = File(extensionDir, "stylesheet.css").readText()
        assertTrue(stylesheet.contains(".linuxhub-stage-strip"))
        assertTrue(stylesheet.contains(".linuxhub-stage-card-current"))
        assertTrue(stylesheet.contains(".linuxhub-stage-thumb"))
        assertTrue(stylesheet.contains(".linuxhub-stage-card-empty"))
        assertTrue(stylesheet.contains("box-shadow"))
        assertTrue(stylesheet.contains("background-color: transparent"))
    }

    @Test
    fun extensionOwnershipDrivesStageVisibilityAndEdgeTiling() {
        val runtime = File(extensionDir, "stage-runtime.js").readText()
        assertTrue(runtime.contains("_syncWorkspaceVisibility"))
        assertTrue(runtime.contains("_switchToStage"))
        assertTrue(runtime.contains("_minimizedByEngine"))
        assertTrue(runtime.contains("_unminimizeByEngine"))
        assertTrue(runtime.contains("_engineBusy"))
        assertTrue(runtime.contains("LH_STAGE_TILE_APPLY"))
        assertTrue(runtime.contains("_handleTilingRequest"))

        val sidebar = File(extensionDir, "stage-sidebar.js").readText()
        assertFalse(sidebar.contains("_beginWindowDragGesture"))
        assertFalse(sidebar.contains("WINDOW_DRAG"))
        assertFalse(sidebar.contains("_windowDragGesture"))

        val layout = File(extensionDir, "stage-layout.js").readText()
        assertTrue(layout.contains("scaleFalloff: 1.0"))
        assertFalse(layout.contains("Math.sin(angleRadians)"))

        val jsTest = File("src/test/js/stage-manager-core.test.mjs").readText()
        assertTrue(jsTest.contains("for (const count of [2, 3, 4, 5, 6])"))
    }

    @Test
    fun overviewLifecycleAndArcDropContractsAreWired() {
        val sidebar = File(extensionDir, "stage-sidebar.js").readText()
        assertTrue(sidebar.contains("Main.overview"))
        assertTrue(sidebar.contains("_onOverviewVisibilityChanged"))
        assertTrue(sidebar.contains("_hideStageChromeForOverview"))
        assertTrue(sidebar.contains("_overviewVisible"))
        assertFalse(sidebar.contains("_snapArcToNearest"))
        assertFalse(sidebar.contains("_arcSnapId"))
        assertTrue(sidebar.contains("getWindowDropTarget"))
        assertTrue(sidebar.contains("setWindowDropTargetProvider"))
        assertTrue(sidebar.contains("_stageTiles"))

        val core = File(extensionDir, "stage-core.js").readText()
        assertTrue(core.contains("moveWindowToNewStage"))

        val runtime = File(extensionDir, "stage-runtime.js").readText()
        assertTrue(runtime.contains("_windowDropTargetAt"))
        assertTrue(runtime.contains("setWindowDropTargetProvider"))
        assertTrue(runtime.contains("moveWindowToNewStage"))
        assertTrue(runtime.contains("_applyTiling"))
        assertTrue(runtime.contains("_clearStageTilingWindow"))
        assertTrue(runtime.contains("_minimizedByEngine"))
        assertTrue(runtime.contains("_minimizeByEngine"))
        assertTrue(runtime.contains("meta_window"))

    }

    @Test
    fun longPressDragKeepsSingleHapticFeedback() {
        val input = File("src/main/java/com/doro/terminal/shell/wd/WdTouchInput.kt")
            .readText()
        assertTrue(input.contains("fireLongPressHaptic"))
        assertTrue(input.contains("longPressHapticFired"))
        assertTrue(input.contains("HapticFeedbackConstants.LONG_PRESS"))
        assertTrue(input.contains("view.isHapticFeedbackEnabled = true"))
        assertTrue(input.contains("dragging = true\n            fireLongPressHaptic()"))
    }

    @Test
    fun desktopStartupCopiesTheExtensionDirectory() {
        val manager = File(
            "src/main/java/com/doro/terminal/shell/linux/LinuxContainerManager.kt",
        ).readText()
        assertTrue(
            manager.contains("copyAssetTree(\n" +
                "            \"desktop/gnome/extensions/$extensionUuid\""),
        )
        assertTrue(
            manager.contains("usr/share/gnome-shell/extensions/$extensionUuid"),
        )
        assertTrue(manager.contains("targetDir.setReadable(true, false)"))
        assertTrue(manager.contains("targetDir.setExecutable(true, false)"))
    }
}
