package com.example.inbetween

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.io.File

/** Space the tool panel takes on its side (right normally, left when left-handed). */
fun Modifier.toolSidePadding(w: Dp): Modifier = padding(start = if (AppSettings.leftHanded) w else 0.dp, end = if (AppSettings.leftHanded) 0.dp else w)

/**
 * App-wide user options (Settings screen). Every property is Compose state, so UI reading it updates at once; `save()` writes `settings.json`
 * in the app files directory (same pattern as keybinds.json). A missing file or key = the app default, which equals the behaviour the app had
 * before the option existed. Defaults must never be changed silently: they ARE the previous behaviour.
 *
 * Gesture / timing / cue options are read where the behaviour happens (`Canvas.kt`, `Panels.kt`), by plain property access, so they are cheap
 * to check. Keep the JSON keys stable: they are part of the settings file.
 */
object AppSettings {
    private const val FILE = "settings.json"
    private var dir: File? = null

    // ----- Layout -----
    /** Mirrors the side panels and every hand-placed overlay (tool panel, tool options, radial puck, Cut / camera panels, vector bars). */
    var leftHanded by mutableStateOf(false)
    /** Open the editor with the panels hidden (fullscreen). */
    var startFullscreen by mutableStateOf(false)
    /** Height (dp) the timeline has when the editor opens. */
    var timelineHeightDp by mutableFloatStateOf(DEFAULT_TIMELINE_DP)

    // ----- Gestures (finger) -----
    /** What a two-finger tap does: 0 nothing, 1 undo (default), 2 redo. */
    var twoFingerTap by mutableIntStateOf(1)
    var threeFingerScrub by mutableStateOf(true)
    var pinchReset by mutableStateOf(true)
    var onePan by mutableStateOf(true)

    // ----- Timings -----
    /** Hold time (ms) before a timeline frame / key / layer drag starts. */
    var celHoldMs by mutableIntStateOf(CEL_HOLD_MS.toInt())
    /** A second touch must land within this time (ms) of the first one lifting to start a timeline marquee selection. */
    var doubleTouchMs by mutableIntStateOf(350)
    /** Tap tolerance (screen px) of pen taps on reference layers: more movement than this and the touch is a drag. */
    var tapSlopPx by mutableFloatStateOf(TAP_SLOP_PX)

    // ----- Visual cues -----
    var cueTouchRings by mutableStateOf(true)
    var cueEdgeGlow by mutableStateOf(true)
    var cueNewFramePull by mutableStateOf(true)
    var cueHoverCursor by mutableStateOf(true)

    // ----- Appearance -----
    /** The workspace colour around the page (ARGB). */
    var workspaceColor by mutableIntStateOf(DEFAULT_WORKSPACE)
    val workspace: Color get() = Color(workspaceColor)

    // ----- Startup -----
    /** Open the Cut that was open last instead of the Cut list. */
    var openLastCut by mutableStateOf(false)
    var showWhatsNew by mutableStateOf(true)
    /** Id of the Cut that was open last (written by the app, not shown in the Settings screen). */
    var lastCutId by mutableStateOf(0L)

    // ----- Pen input (added 2026-11-29) -----
    /** S Pen side button held at pen-down: 0 nothing (default), 1 eraser, 2 eyedropper, 3 undo, 4 redo. */
    var penButton by mutableIntStateOf(0)
    /** Ignore fingers while the pen is hovering or touching (palm rejection). Off = previous behaviour. */
    var palmReject by mutableStateOf(false)

    // ----- Feedback -----
    /** Short vibration on frame steps, magnet snaps and pen-button actions. Off by default. */
    var haptics by mutableStateOf(false)
    /** Hover descriptions of the buttons (S Pen / mouse). On = previous behaviour. */
    var tooltips by mutableStateOf(true)

    // ----- Autosave / recovery -----
    var recoveryOn by mutableStateOf(true)
    /** Seconds of idle time after which a recovery snapshot is written (default 2.5 s -> stored as tenths). */
    var recoveryIdleTenths by mutableIntStateOf(25)
    /** Seconds of continuous editing after which a snapshot is forced. */
    var recoveryForceSec by mutableIntStateOf(60)

    // ----- Appearance (added) -----
    /** UI scale in percent (100 = previous layout); applied by overriding the density at the app root. */
    var uiScalePct by mutableIntStateOf(100)

    // ----- Timeline / vector defaults (applied when the editor loads) -----
    var defTimelineSelect by mutableStateOf(false)
    var defRipple by mutableStateOf(false)
    var defMergeRadius by mutableFloatStateOf(14f)
    var defTipSens by mutableFloatStateOf(0.5f)
    var defSeriesCount by mutableIntStateOf(1) // Interpolation bar: how many in-between previews it opens with (the Frames stepper still changes it for the session)

    // ----- Layout (added) -----
    /** Bit t set = the tool with id t (1..6) is hidden from the tool panel. The Brush and the selected tool are always shown; 0 = all shown (previous behaviour). */
    var hiddenTools by mutableIntStateOf(0)
    fun toolShown(t: Int, current: Int): Boolean = t == 0 || t == current || (hiddenTools shr t) and 1 == 0

    // ----- Performance -----
    /** Tile memory floor in MB while editing; 0 = automatic (device RAM / 12, 128..320 MB). */
    var tileBudgetMb by mutableIntStateOf(0)

    // ----- Safety -----
    /** Ask before actions that cannot be undone: deleting a Cut, and a Cut resize / Stretch that clears Undo. */
    var confirmDestructive by mutableStateOf(false)

    const val DEFAULT_TIMELINE_DP = 190f
    const val DEFAULT_WORKSPACE = 0xFF1E1E22.toInt()

    fun load(d: File) {
        dir = d
        runCatching {
            val f = File(d, FILE)
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            leftHanded = o.optBoolean("leftHanded", leftHanded)
            startFullscreen = o.optBoolean("startFullscreen", startFullscreen)
            timelineHeightDp = o.optDouble("timelineHeightDp", timelineHeightDp.toDouble()).toFloat().coerceIn(96f, 520f)
            twoFingerTap = o.optInt("twoFingerTap", twoFingerTap).coerceIn(0, 2)
            threeFingerScrub = o.optBoolean("threeFingerScrub", threeFingerScrub)
            pinchReset = o.optBoolean("pinchReset", pinchReset)
            onePan = o.optBoolean("onePan", onePan)
            celHoldMs = o.optInt("celHoldMs", celHoldMs).coerceIn(80, 800)
            doubleTouchMs = o.optInt("doubleTouchMs", doubleTouchMs).coerceIn(150, 800)
            tapSlopPx = o.optDouble("tapSlopPx", tapSlopPx.toDouble()).toFloat().coerceIn(8f, 120f)
            cueTouchRings = o.optBoolean("cueTouchRings", cueTouchRings)
            cueEdgeGlow = o.optBoolean("cueEdgeGlow", cueEdgeGlow)
            cueNewFramePull = o.optBoolean("cueNewFramePull", cueNewFramePull)
            cueHoverCursor = o.optBoolean("cueHoverCursor", cueHoverCursor)
            workspaceColor = o.optInt("workspaceColor", workspaceColor)
            openLastCut = o.optBoolean("openLastCut", openLastCut)
            showWhatsNew = o.optBoolean("showWhatsNew", showWhatsNew)
            lastCutId = o.optLong("lastCutId", lastCutId)
            confirmDestructive = o.optBoolean("confirmDestructive", confirmDestructive)
            readExtra(o)
            PenCalibration.load(o)
        }
    }

    private fun readExtra(o: JSONObject) {
        penButton = o.optInt("penButton", penButton).coerceIn(0, 4)
        palmReject = o.optBoolean("palmReject", palmReject)
        haptics = o.optBoolean("haptics", haptics)
        tooltips = o.optBoolean("tooltips", tooltips)
        recoveryOn = o.optBoolean("recoveryOn", recoveryOn)
        recoveryIdleTenths = o.optInt("recoveryIdleTenths", recoveryIdleTenths).coerceIn(5, 600)
        recoveryForceSec = o.optInt("recoveryForceSec", recoveryForceSec).coerceIn(10, 900)
        uiScalePct = o.optInt("uiScalePct", uiScalePct).coerceIn(80, 140)
        defTimelineSelect = o.optBoolean("defTimelineSelect", defTimelineSelect)
        defRipple = o.optBoolean("defRipple", defRipple)
        defMergeRadius = o.optDouble("defMergeRadius", defMergeRadius.toDouble()).toFloat().coerceIn(4f, 80f)
        defTipSens = o.optDouble("defTipSens", defTipSens.toDouble()).toFloat().coerceIn(0f, 1f)
        defSeriesCount = o.optInt("defSeriesCount", defSeriesCount).coerceIn(1, 48)
        tileBudgetMb = o.optInt("tileBudgetMb", tileBudgetMb).coerceIn(0, 1024)
        hiddenTools = o.optInt("hiddenTools", hiddenTools) and 0x7E
    }

    private fun writeExtra(o: JSONObject) {
        o.put("penButton", penButton).put("palmReject", palmReject).put("haptics", haptics).put("tooltips", tooltips)
            .put("recoveryOn", recoveryOn).put("recoveryIdleTenths", recoveryIdleTenths).put("recoveryForceSec", recoveryForceSec)
            .put("uiScalePct", uiScalePct)
            .put("defTimelineSelect", defTimelineSelect).put("defRipple", defRipple)
            .put("defMergeRadius", defMergeRadius.toDouble()).put("defTipSens", defTipSens.toDouble()).put("defSeriesCount", defSeriesCount)
            .put("tileBudgetMb", tileBudgetMb).put("hiddenTools", hiddenTools)
    }

    /** The settings as JSON text (for Settings > Backup). Calibration included; the lastCutId bookkeeping value is not. */
    fun exportJson(): String {
        val o = JSONObject().put("format", "inbetween-settings").put("v", 1)
        o.put("leftHanded", leftHanded).put("startFullscreen", startFullscreen).put("timelineHeightDp", timelineHeightDp.toDouble())
            .put("twoFingerTap", twoFingerTap).put("threeFingerScrub", threeFingerScrub).put("pinchReset", pinchReset).put("onePan", onePan)
            .put("celHoldMs", celHoldMs).put("doubleTouchMs", doubleTouchMs).put("tapSlopPx", tapSlopPx.toDouble())
            .put("cueTouchRings", cueTouchRings).put("cueEdgeGlow", cueEdgeGlow).put("cueNewFramePull", cueNewFramePull).put("cueHoverCursor", cueHoverCursor)
            .put("workspaceColor", workspaceColor).put("openLastCut", openLastCut).put("showWhatsNew", showWhatsNew)
            .put("confirmDestructive", confirmDestructive)
        writeExtra(o)
        PenCalibration.write(o)
        dir?.let { d -> File(d, "keybinds.json").takeIf { it.exists() }?.let { o.put("keybinds", runCatching { JSONObject(it.readText()) }.getOrNull()) } }
        return o.toString(2)
    }

    /** Applies settings text written by [exportJson]. Returns false when it is not a settings file. */
    fun importJson(text: String): Boolean {
        val d = dir ?: return false
        return runCatching {
            val o = JSONObject(text)
            if (o.optString("format") != "inbetween-settings") return false
            o.remove("lastCutId")
            val kb = o.optJSONObject("keybinds")
            if (kb != null) File(d, "keybinds.json").writeText(kb.toString())
            val tmp = File(d, "$FILE.import")
            tmp.writeText(o.toString())
            tmp.renameTo(File(d, FILE)).also { if (!it) { File(d, FILE).writeText(o.toString()); tmp.delete() } }
            val keepId = lastCutId
            load(d)
            lastCutId = keepId
            KeyBindings.reload(d)
            save()
            true
        }.getOrDefault(false)
    }

    fun save() {
        val d = dir ?: return
        runCatching {
            val o = JSONObject()
                .put("v", 1)
                .put("leftHanded", leftHanded).put("startFullscreen", startFullscreen).put("timelineHeightDp", timelineHeightDp.toDouble())
                .put("twoFingerTap", twoFingerTap).put("threeFingerScrub", threeFingerScrub).put("pinchReset", pinchReset).put("onePan", onePan)
                .put("celHoldMs", celHoldMs).put("doubleTouchMs", doubleTouchMs).put("tapSlopPx", tapSlopPx.toDouble())
                .put("cueTouchRings", cueTouchRings).put("cueEdgeGlow", cueEdgeGlow).put("cueNewFramePull", cueNewFramePull).put("cueHoverCursor", cueHoverCursor)
                .put("workspaceColor", workspaceColor)
                .put("openLastCut", openLastCut).put("showWhatsNew", showWhatsNew).put("lastCutId", lastCutId)
                .put("confirmDestructive", confirmDestructive)
            writeExtra(o)
            PenCalibration.write(o)
            val tmp = File(d, "$FILE.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(File(d, FILE))) { File(d, FILE).writeText(o.toString()); tmp.delete() }
        }
    }

    /** Restores every option to the app default (the lastCutId bookkeeping value is kept). */
    fun resetAll() {
        leftHanded = false; startFullscreen = false; timelineHeightDp = DEFAULT_TIMELINE_DP
        twoFingerTap = 1; threeFingerScrub = true; pinchReset = true; onePan = true
        celHoldMs = CEL_HOLD_MS.toInt(); doubleTouchMs = 350; tapSlopPx = TAP_SLOP_PX
        cueTouchRings = true; cueEdgeGlow = true; cueNewFramePull = true; cueHoverCursor = true
        workspaceColor = DEFAULT_WORKSPACE
        openLastCut = false; showWhatsNew = true
        confirmDestructive = false
        penButton = 0; palmReject = false; haptics = false; tooltips = true
        recoveryOn = true; recoveryIdleTenths = 25; recoveryForceSec = 60
        uiScalePct = 100
        defTimelineSelect = false; defRipple = false; defMergeRadius = 14f; defTipSens = 0.5f; defSeriesCount = 1
        tileBudgetMb = 0; hiddenTools = 0
        PenCalibration.reset()
        save()
    }
}
