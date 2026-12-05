package com.example.inbetween

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Settings window (opened from the editor's top bar): a large window (80 % of the screen) with the categories in a column on the left and the options
 * of the picked category on the right. Every control writes straight into [AppSettings] and saves it, so the editor behind the window shows the effect
 * at once (e.g. mirroring the panels). Add a new option: a property in AppSettings (+ JSON key, + resetAll), a row in the matching page
 * function below (or a new page in [SETTINGS_PAGES]), and the check where the behaviour happens.
 */
private class SettingsCategory(val title: String, val icon: ImageVector)

private val SETTINGS_PAGES = listOf(
    SettingsCategory("Layout", Icons.Filled.Dashboard),
    SettingsCategory("Pen input", Icons.Filled.Edit),
    SettingsCategory("Finger gestures", Icons.Filled.TouchApp),
    SettingsCategory("Timings", Icons.Filled.Timer),
    SettingsCategory("Visual cues", Icons.Filled.Visibility),
    SettingsCategory("Appearance", Icons.Filled.Palette),
    SettingsCategory("Keyboard", Icons.Filled.Keyboard),
    SettingsCategory("Startup", Icons.Filled.PowerSettingsNew),
    SettingsCategory("Defaults", Icons.Filled.Tune),
    SettingsCategory("Performance", Icons.Filled.Speed),
    SettingsCategory("Backup", Icons.Filled.Backup),
    SettingsCategory("Safety", Icons.Filled.Security)
)

@Composable
fun SettingsDialog(onCalibratePen: () -> Unit, onClose: () -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        HideSystemBarsInWindow() // emits no layout: it only runs inside the dialog's window
        // the dialog window fills the screen; the scrim closes the window, the panel (80 % of the width and height) swallows its own taps
        Box(
            Modifier.fillMaxSize().background(Color(0x99000000)).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClose() },
            contentAlignment = Alignment.Center
        ) {
            Surface(
                Modifier.fillMaxWidth(0.8f).fillMaxHeight(0.8f).pointerInput(Unit) { detectTapGestures { } },
                shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface, tonalElevation = 6.dp
            ) {
                Row(Modifier.fillMaxSize()) {
                    // categories
                    Column(Modifier.width(220.dp).fillMaxHeight().padding(vertical = 16.dp, horizontal = 10.dp)) {
                        Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 12.dp, bottom = 12.dp))
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            SETTINGS_PAGES.forEachIndexed { i, c ->
                                val on = i == page
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                        .background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                        .clickable { page = i }.padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(c.icon, null, Modifier.size(22.dp), tint = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(Modifier.width(12.dp))
                                    Text(c.title, fontSize = 15.sp, color = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        }
                        TextButton({ AppSettings.resetAll() }) { Text("Reset all to defaults", fontSize = 13.sp) }
                    }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                    // options of the picked category
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(SETTINGS_PAGES[page].title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            TextButton(onClose) { Text("Close") }
                        }
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp)) {
                            when (page) {
                                0 -> LayoutPage()
                                1 -> PenPage(onCalibratePen)
                                2 -> GesturesPage()
                                3 -> TimingsPage()
                                4 -> CuesPage()
                                5 -> AppearancePage()
                                6 -> KeyboardShortcutsPanel(LocalContext.current.filesDir)
                                7 -> StartupPage()
                                8 -> DefaultsPage()
                                9 -> PerformancePage()
                                10 -> BackupPage()
                                else -> SafetyPage()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LayoutPage() {
    SwitchRow("Left-handed layout", "Tool panel, tool options, the fullscreen tool puck, the Cut and camera panels and the vector bars move to the other side. The timeline is not mirrored.", AppSettings.leftHanded) { AppSettings.leftHanded = it; AppSettings.save() }
    SwitchRow("Open Cuts in fullscreen", "Panels start hidden; the fullscreen button brings them back.", AppSettings.startFullscreen) { AppSettings.startFullscreen = it; AppSettings.save() }
    Text("Tools in the tool panel", fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
    Text("Hidden tools stay reachable with their keyboard shortcut. The Brush and the tool in use are always shown.", fontSize = 12.sp, color = Color.Gray)
    listOf(1 to "Eraser", 2 to "Selection", 3 to "Fill", 4 to "Line / shapes", 5 to "Eyedropper", 6 to "Reshape").forEach { (t, name) ->
        val shown = (AppSettings.hiddenTools shr t) and 1 == 0
        SwitchRow(name, null, shown) { AppSettings.hiddenTools = if (it) AppSettings.hiddenTools and (1 shl t).inv() else AppSettings.hiddenTools or (1 shl t); AppSettings.save() }
    }
    SliderRow("Timeline height", "${AppSettings.timelineHeightDp.roundToInt()} dp", AppSettings.timelineHeightDp, 96f..520f, 0, "Applies the next time the app starts; dragging the timeline's handle still resizes it for the session.") { AppSettings.timelineHeightDp = it.roundToInt().toFloat() }
}

@Composable
private fun PenPage(onCalibratePen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text("Pen calibration", fontSize = 14.sp)
            Text(if (PenCalibration.hasData) "5 × 5 correction mesh ${if (PenCalibration.enabled) "· enabled" else "· disabled"}" else "Correct pen offset, rotation, skew and position-dependent screen distortion.", fontSize = 12.sp, color = Color.Gray)
        }
        TextButton(onClick = onCalibratePen) { Text(if (PenCalibration.hasData) "Recalibrate" else "Calibrate") }
    }
    if (PenCalibration.hasData) SwitchRow("Enable pen calibration", "Apply the saved screen-space correction to stylus and eraser input.", PenCalibration.enabled) { PenCalibration.enabled = it; AppSettings.save() }
    if (PenCalibration.hasData) TextButton(onClick = { PenCalibration.reset(); AppSettings.save() }) { Text("Reset pen calibration") }
    ChoiceRow("S Pen side button (hold while touching down)", listOf("Nothing", "Eraser", "Eyedropper", "Undo", "Redo"), AppSettings.penButton) { AppSettings.penButton = it; AppSettings.save() }
    SwitchRow("Palm rejection", "Fingers are ignored while the pen is hovering above the screen or touching it. Off: fingers always pan, zoom and scrub.", AppSettings.palmReject) { AppSettings.palmReject = it; AppSettings.save() }
}

@Composable
private fun GesturesPage() {
    ChoiceRow("Two-finger tap", listOf("Nothing", "Undo", "Redo"), AppSettings.twoFingerTap) { AppSettings.twoFingerTap = it; AppSettings.save() }
    SwitchRow("Three-finger scrub", "Drag three fingers to step through drawings (or keys on a Camera / Transformation layer).", AppSettings.threeFingerScrub) { AppSettings.threeFingerScrub = it; AppSettings.save() }
    SwitchRow("Pinch together to reset the view", "Bring two fingers close together and lift to reset zoom, rotation and position.", AppSettings.pinchReset) { AppSettings.pinchReset = it; AppSettings.save() }
    SwitchRow("One-finger pan", "Off: one finger no longer moves the canvas (use two fingers to pan and zoom).", AppSettings.onePan) { AppSettings.onePan = it; AppSettings.save() }
}

@Composable
private fun TimingsPage() {
    SliderRow("Frame drag hold", "${AppSettings.celHoldMs} ms", AppSettings.celHoldMs.toFloat(), 80f..800f, 0, "How long to hold a frame, key or layer before dragging it.") { AppSettings.celHoldMs = (it / 10f).roundToInt() * 10 }
    SliderRow("Double-touch window", "${AppSettings.doubleTouchMs} ms", AppSettings.doubleTouchMs.toFloat(), 150f..800f, 0, "Time allowed between the tap and the second touch that starts a timeline selection rectangle.") { AppSettings.doubleTouchMs = (it / 10f).roundToInt() * 10 }
    SliderRow("Tap tolerance", "${AppSettings.tapSlopPx.roundToInt()} px", AppSettings.tapSlopPx, 8f..120f, 0, "How far a pen tap on a reference layer may move and still count as a tap.") { AppSettings.tapSlopPx = it.roundToInt().toFloat() }
}

@Composable
private fun CuesPage() {
    SwitchRow("Touch rings", "A ring under every finger on the canvas.", AppSettings.cueTouchRings) { AppSettings.cueTouchRings = it; AppSettings.save() }
    SwitchRow("Scrub edge gradient", "The purple-to-white glow at the canvas edge while scrubbing.", AppSettings.cueEdgeGlow) { AppSettings.cueEdgeGlow = it; AppSettings.save() }
    SwitchRow("New-frame pull cue", "The growing purple pull past the last frame. Off: it still arms; the cue is only hidden.", AppSettings.cueNewFramePull) { AppSettings.cueNewFramePull = it; AppSettings.save() }
    SwitchRow("Pen hover cursor", "The brush-size circle that follows the pen above the screen.", AppSettings.cueHoverCursor) { AppSettings.cueHoverCursor = it; AppSettings.save() }
}

@Composable
private fun AppearancePage() {
    Text("Workspace colour around the page", fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
    Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(0xFF1E1E22, 0xFF000000, 0xFF3A3A42, 0xFF2A3A4A, 0xFF8A8A92, 0xFFD0D0D6).forEach { argb ->
            val c = argb.toInt()
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(Color(c))
                    .border(if (AppSettings.workspaceColor == c) 3.dp else 1.dp, if (AppSettings.workspaceColor == c) MaterialTheme.colorScheme.primary else Color(0x88FFFFFF), CircleShape)
                    .clickable { AppSettings.workspaceColor = c; AppSettings.save() }
            )
        }
    }
    var scalePending by remember { mutableIntStateOf(AppSettings.uiScalePct) } // applied on release, so the window does not resize under the finger
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Interface scale", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text("$scalePending %", fontSize = 13.sp, color = Color.Gray)
        }
        Slider(value = scalePending.toFloat(), onValueChange = { scalePending = (it / 5f).roundToInt() * 5 }, valueRange = 80f..140f, onValueChangeFinished = { AppSettings.uiScalePct = scalePending; AppSettings.save() })
        Text("Enlarges or shrinks panels, buttons and text; applied when you let go. 100 % is the normal size.", fontSize = 12.sp, color = Color.Gray)
    }
    SwitchRow("Button descriptions", "Show the hover description of a button when the pen or mouse rests on it.", AppSettings.tooltips) { AppSettings.tooltips = it; AppSettings.save() }
    SwitchRow("Haptic feedback", "A short vibration when a scrub step passes a drawing and when the pen button runs undo / redo.", AppSettings.haptics) { AppSettings.haptics = it; AppSettings.save() }
}

@Composable
private fun DefaultsPage() {
    Text("Applied every time the app starts. Changing them in the editor still works for the session.", fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(bottom = 6.dp))
    SwitchRow("Timeline selection mode on", "Tap or drag frames and diamond keys to select them without the double-touch.", AppSettings.defTimelineSelect) { AppSettings.defTimelineSelect = it; AppSettings.save() }
    SwitchRow("Ripple retiming on", "Retiming a frame keeps the layer length (neighbouring frames give way).", AppSettings.defRipple) { AppSettings.defRipple = it; AppSettings.save() }
    SliderRow("Vector Merge reach", "${AppSettings.defMergeRadius.roundToInt()} px", AppSettings.defMergeRadius, 4f..80f, 0, "How close the end of a line must come to another line to join it.") { AppSettings.defMergeRadius = it.roundToInt().toFloat() }
    SliderRow("Anchor tip sensitivity", "${(AppSettings.defTipSens * 100).roundToInt()} %", AppSettings.defTipSens, 0f..1f, 19, "How gentle a bend may be to get an automatic tip anchor on closed lines.") { AppSettings.defTipSens = (it * 20f).roundToInt() / 20f }
    SliderRow("Interpolation previews", "${AppSettings.defSeriesCount}", AppSettings.defSeriesCount.toFloat(), 1f..12f, 10, "How many in-between previews the Interpolation bar opens with.") { AppSettings.defSeriesCount = it.roundToInt().coerceIn(1, 48) }
}

@Composable
private fun PerformancePage() {
    val auto = AppSettings.tileBudgetMb == 0
    SwitchRow("Automatic tile memory", "The drawing cache follows the device RAM (128 to 320 MB). Off: set the amount yourself.", auto) { AppSettings.tileBudgetMb = if (it) 0 else 256; AppSettings.save() }
    if (!auto) SliderRow("Tile memory", "${AppSettings.tileBudgetMb} MB", AppSettings.tileBudgetMb.toFloat(), 64f..1024f, 0, "More memory keeps dense multi-layer frames cached; too much can make Android close the app. Applies the next time the app starts.") { AppSettings.tileBudgetMb = (it / 32f).roundToInt() * 32 }
}

@Composable
private fun BackupPage() {
    val ctx = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    val exportPick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) message = if (runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(AppSettings.exportJson().toByteArray(Charsets.UTF_8)) } }.isSuccess) "Settings exported." else "Export failed."
    }
    val importPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            message = if (text != null && AppSettings.importJson(text)) "Settings imported." else "That file is not an Inbetween settings file."
        }
    }
    Text("Settings, pen calibration and keyboard shortcuts in one file. Brushes and palettes are exported from their own panels.", fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(bottom = 6.dp))
    TextButton(onClick = { exportPick.launch("inbetween-settings.json") }) { Text("Export settings") }
    TextButton(onClick = { importPick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text("Import settings") }
    message?.let { Text(it, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
}

@Composable
private fun StartupPage() {
    SwitchRow("Open the last Cut", "Skip the Cut list and go straight back into the Cut you were editing.", AppSettings.openLastCut) { AppSettings.openLastCut = it; AppSettings.save() }
    SwitchRow("Show What's new after an update", null, AppSettings.showWhatsNew) { AppSettings.showWhatsNew = it; AppSettings.save() }
}

@Composable
private fun SafetyPage() {
    SwitchRow("Confirm destructive actions", "Ask before deleting a Cut and before a Cut resize / Stretch that clears Undo.", AppSettings.confirmDestructive) { AppSettings.confirmDestructive = it; AppSettings.save() }
    SwitchRow("Automatic recovery snapshots", "Keeps a crash-recovery copy of the open Cut while you edit. Off: only normal saves protect your work.", AppSettings.recoveryOn) { AppSettings.recoveryOn = it; AppSettings.save() }
    if (AppSettings.recoveryOn) {
        SliderRow("Snapshot after idle", "${AppSettings.recoveryIdleTenths / 10f} s", AppSettings.recoveryIdleTenths.toFloat(), 5f..300f, 0, "How long you must pause before a snapshot is written.") { AppSettings.recoveryIdleTenths = (it / 5f).roundToInt() * 5 }
        SliderRow("Snapshot while editing", "${AppSettings.recoveryForceSec} s", AppSettings.recoveryForceSec.toFloat(), 10f..300f, 0, "A snapshot is forced this long after the first unsaved edit, even without a pause.") { AppSettings.recoveryForceSec = (it / 5f).roundToInt() * 5 }
    }
}

@Composable
private fun SwitchRow(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onChange(!checked) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 14.sp)
            if (sub != null) Text(sub, fontSize = 12.sp, color = Color.Gray)
        }
        Switch(checked, onChange)
    }
}

@Composable
private fun SliderRow(title: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, sub: String?, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(valueText, fontSize = 13.sp, color = Color.Gray)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range, steps = steps, onValueChangeFinished = { AppSettings.save() })
        if (sub != null) Text(sub, fontSize = 12.sp, color = Color.Gray)
    }
}

@Composable
private fun ChoiceRow(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(title, fontSize = 14.sp)
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { i, label -> FilterChip(selected == i, { onSelect(i) }, { Text(label) }) }
        }
    }
}
