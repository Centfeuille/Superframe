package com.example.inbetween

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Line hierarchy (Selection tool, vector layers): which selected line is drawn above or under the others in the current keyframe. The order of a keyframe is simply the
 * order of its lines (the last line is drawn on top), so nothing new is stored in the file. Changing it is one undo step and touches only the keyframe (drawing) being edited:
 * frames that already exist keep their own order. Interpolated in-betweens made afterwards are stacked like the later keyframe of the pair ([VectorInterpolation.interpolate]).
 */
object VectorOrder {
    /** [sel] = indices (into [strokes], the lines of the keyframe at [idx]) of the selected lines. */
    class Ctx(val layer: Layer, val idx: Int, val sc: VecScope, val c: Int, val strokes: List<VectorStroke>, val sel: Set<Int>)

    fun context(cut: Cut, ed: Editor): Ctx? {
        val layer = cut.drawLayer?.takeIf { it.vector && it.visible && !it.locked } ?: return null
        val sc = vecScope(cut, ed.refAll) ?: return null
        if (!sc.sameCels(ed.vecSelCels) || ed.vecSel.isEmpty()) return null
        val c = sc.layers.indexOf(layer)
        if (c < 0) return null
        val strokes = sc.perCel[c]
        val sel = sc.localKeys(ed.vecSel, c).map { vecKeyStroke(it) }.filter { it in strokes.indices }.toSet()
        if (sel.isEmpty()) return null
        val idx = layer.indexAt(cut.time)
        if (layer.cels.getOrNull(idx) == null) return null
        return Ctx(layer, idx, sc, c, strokes, sel)
    }

    /** "(first end point number - last end point number)"; a line end without a number shows a dot, a fill is just "Fill". */
    fun numbersOf(s: VectorStroke): String {
        if (s.fill != 0) return "Fill"
        fun a(p: VectorPoint?) = if (p != null && p.anchor > 0) p.anchor.toString() else "·"
        return "(${a(s.points.firstOrNull())} - ${a(s.points.lastOrNull())})"
    }
    /** The name the line was given, else its end point numbers. */
    fun nameOf(s: VectorStroke): String = s.name.ifBlank { numbersOf(s) }

    /** Gives the line at [strokeIdx] of the keyframe a name (blank = back to the end point numbers): one undo step. */
    fun rename(cut: Cut, ed: Editor, ctx: Ctx, strokeIdx: Int, name: String) {
        val s = ctx.strokes.getOrNull(strokeIdx) ?: return
        val clean = name.replace('|', ' ').replace('\n', ' ').trim().take(40)
        if (clean == s.name) return
        replaceVectorCel(cut, ctx.layer, ctx.idx, ctx.strokes.mapIndexed { i, t -> if (i == strokeIdx) t.copy(name = clean) else t })
        ed.vecSelCels = vecScope(cut, ed.refAll)?.cels ?: emptyList()
    }

    // Permutations are lists of old line indices from the back (drawn first) to the front (drawn last).
    fun identity(n: Int): List<Int> = (0 until n).toList()
    fun toFront(n: Int, sel: Set<Int>): List<Int> = identity(n).filter { it !in sel } + identity(n).filter { it in sel }
    fun toBack(n: Int, sel: Set<Int>): List<Int> = identity(n).filter { it in sel } + identity(n).filter { it !in sel }
    fun stepUp(n: Int, sel: Set<Int>): List<Int> {
        val a = identity(n).toMutableList()
        for (i in n - 2 downTo 0) if (a[i] in sel && a[i + 1] !in sel) { val t = a[i]; a[i] = a[i + 1]; a[i + 1] = t }
        return a
    }
    fun stepDown(n: Int, sel: Set<Int>): List<Int> {
        val a = identity(n).toMutableList()
        for (i in 1 until n) if (a[i] in sel && a[i - 1] !in sel) { val t = a[i]; a[i] = a[i - 1]; a[i - 1] = t }
        return a
    }

    /** Commits [perm] (old indices, back to front) to the keyframe: one undo step; the selection follows the lines. */
    fun apply(cut: Cut, ed: Editor, ctx: Ctx, perm: List<Int>) {
        val n = ctx.strokes.size
        if (perm.size != n || perm == identity(n)) return
        val inv = IntArray(n); perm.forEachIndexed { ni, oi -> inv[oi] = ni }
        val off = ctx.sc.offsets[ctx.c]; val end = ctx.sc.offsets[ctx.c + 1]
        val newSel = ed.vecSel.map { k -> val si = vecKeyStroke(k); if (si >= off && si < end) vecKey(inv[si - off] + off, vecKeyPoint(k)) else k }.toSet()
        ed.vecShapeCel = null
        replaceVectorCel(cut, ctx.layer, ctx.idx, perm.map { ctx.strokes[it] })
        ed.vecSel = newSel
        ed.vecSelCels = vecScope(cut, ed.refAll)?.cels ?: emptyList()
    }
}

/**
 * The hierarchy bar, top right of the canvas under the shape flip bar: four buttons (most foreground, one step up, one step down, most background) and the name of the
 * selected line. Holding the name drops the list of all lines of the keyframe (front at the top); drag the selected line in it, or tap a line to put the selected one there.
 */
@Composable
fun VectorOrderBar(cut: Cut, ed: Editor, modifier: Modifier = Modifier) {
    var listOpen by remember { mutableStateOf(false) }
    if (ed.tool != 2 || ed.vecMode == 3 || ed.vecXf != null) return
    val ctx = VectorOrder.context(cut, ed)
    LaunchedEffect(ctx == null) { if (ctx == null) listOpen = false }
    if (ctx == null) return
    val n = ctx.strokes.size
    if (n < 2) return
    val sel = ctx.sel
    val single = sel.size == 1
    val density = LocalDensity.current
    val rowH = 34.dp
    val rowPx = with(density) { rowH.toPx() }
    // front -> back (the list shows the most foreground line first)
    val base = (n - 1 downTo 0).toList()
    var dragOrder by remember { mutableStateOf<List<Int>?>(null) }
    val shown = dragOrder ?: base
    // The held name keeps tracking the finger after the list opened: moving into the list shows the line at that place, lifting the finger drops it there.
    val scroll = rememberScrollState()
    var barW by remember { mutableIntStateOf(0) }            // width of the regular bar: the list is exactly as wide
    var listTop by remember { mutableFloatStateOf(0f) }      // top of the list on the screen (px)
    var listH by remember { mutableIntStateOf(0) }           // visible height of the list (px), 0 = not laid out yet
    var nameCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val latestCtx by rememberUpdatedState(ctx)
    val latestSingle by rememberUpdatedState(single)
    val latestBase by rememberUpdatedState(base)
    val latestSel by rememberUpdatedState(sel.firstOrNull() ?: -1)
    LaunchedEffect(listOpen) { if (!listOpen) { listH = 0; dragOrder = null } }
    LaunchedEffect(listOpen, sel) { if (listOpen) { val first = base.indexOfFirst { it in sel }; if (first > 0) scroll.scrollTo(((first - 1) * rowPx).toInt().coerceAtLeast(0)) } } // the selected lines are brought into view
    var renaming by remember { mutableStateOf<Int?>(null) } // stroke index of the line being renamed
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xEE34343C)).padding(4.dp), horizontalAlignment = Alignment.End) {
        Row(Modifier.onSizeChanged { barW = it.width }, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.widthIn(min = 96.dp, max = 150.dp).padding(horizontal = 8.dp).onGloballyPositioned { nameCoords = it }.pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val lp = awaitLongPressOrCancellation(down.id)
                        if (lp == null) { listOpen = false; return@awaitEachGesture } // a tap closes the list
                        listOpen = true
                        var entered = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                            val root = nameCoords?.localToRoot(ch.position)
                            val inside = root != null && listH > 0 && root.y >= listTop && root.y <= listTop + listH
                            if (latestSingle && latestSel in latestBase) {
                                if (inside && root != null) {
                                    entered = true
                                    val target = ((root.y - listTop + scroll.value) / rowPx).toInt().coerceIn(0, latestBase.size - 1)
                                    val rest = latestBase.filter { it != latestSel }.toMutableList(); rest.add(target, latestSel)
                                    dragOrder = rest
                                } else dragOrder = null
                            }
                            if (!ch.pressed) {
                                val d = dragOrder; dragOrder = null
                                if (latestSingle && entered && inside && d != null) VectorOrder.apply(cut, ed, latestCtx, d.reversed())
                                ch.consume(); break
                            }
                            ch.consume()
                        }
                    }
                }
            ) {
                Text("Order · hold for list", fontSize = 10.sp, color = Color(0xFFB8B8C4), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (single) VectorOrder.nameOf(ctx.strokes[sel.first()]) else "${sel.size} lines", fontSize = 13.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            VIconBtn(Icons.Filled.VerticalAlignTop, enabled = VectorOrder.toFront(n, sel) != VectorOrder.identity(n), tip = "Bring the selected line to the very front (above all other lines of this keyframe)") { VectorOrder.apply(cut, ed, ctx, VectorOrder.toFront(n, sel)) }
            VIconBtn(Icons.Filled.KeyboardArrowUp, enabled = VectorOrder.stepUp(n, sel) != VectorOrder.identity(n), tip = "One step above: in front of the line that is now just above it") { VectorOrder.apply(cut, ed, ctx, VectorOrder.stepUp(n, sel)) }
            VIconBtn(Icons.Filled.KeyboardArrowDown, enabled = VectorOrder.stepDown(n, sel) != VectorOrder.identity(n), tip = "One step under: behind the line that is now just under it") { VectorOrder.apply(cut, ed, ctx, VectorOrder.stepDown(n, sel)) }
            VIconBtn(Icons.Filled.VerticalAlignBottom, enabled = VectorOrder.toBack(n, sel) != VectorOrder.identity(n), tip = "Send the selected line to the very back (under all other lines of this keyframe)") { VectorOrder.apply(cut, ed, ctx, VectorOrder.toBack(n, sel)) }
        }
        if (listOpen) {
            Box(Modifier.width(with(density) { barW.toDp() }).height(1.dp).background(Color(0x33FFFFFF))) // the same width as the bar (fillMaxWidth would stretch the whole card)
            Column(Modifier.width(with(density) { barW.toDp() }).heightIn(max = 260.dp).onGloballyPositioned { listTop = it.positionInRoot().y; listH = it.size.height }.verticalScroll(scroll)) {
                for ((pos, si) in shown.withIndex()) key(si) {
                    val isSel = si in sel
                    val dragThis by rememberUpdatedState(single && isSel)
                    val startPos by rememberUpdatedState(base.indexOf(si))
                    var dy by remember { mutableStateOf(0f) }
                    Row(
                        Modifier.fillMaxWidth().height(rowH).clip(RoundedCornerShape(8.dp))
                            .background(if (isSel) Color(0xAA3F8CFF) else Color.Transparent)
                            .clickable { renaming = si }
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragStart = { dy = 0f },
                                    onDrag = { change, amount ->
                                        if (dragThis) {
                                            change.consume(); dy += amount.y
                                            val target = (startPos + (dy / rowPx).roundToInt()).coerceIn(0, base.size - 1)
                                            val rest = base.filter { it != si }.toMutableList(); rest.add(target, si)
                                            dragOrder = rest
                                        }
                                    },
                                    onDragEnd = { val d = dragOrder; dragOrder = null; if (dragThis && d != null) VectorOrder.apply(cut, ed, ctx, d.reversed()) },
                                    onDragCancel = { dragOrder = null }
                                )
                            }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val st = ctx.strokes[si]
                        if (isSel) Box(Modifier.padding(end = 6.dp).width(3.dp).height(18.dp).clip(RoundedCornerShape(2.dp)).background(Color.White)) // a bright mark on every selected line
                        Text(VectorOrder.nameOf(st), fontSize = 13.sp, fontWeight = if (isSel) androidx.compose.ui.text.font.FontWeight.Bold else null, color = if (isSel) Color.White else Color(0xFFB0B0BC), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (st.name.isNotBlank() && st.fill == 0) Text(" " + VectorOrder.numbersOf(st), fontSize = 10.sp, color = Color(0xFF9A9AA8), maxLines = 1)
                        Box(Modifier.weight(1f))
                        if (pos == 0) Text("front", fontSize = 10.sp, color = Color(0xFF9A9AA8)) else if (pos == n - 1) Text("back", fontSize = 10.sp, color = Color(0xFF9A9AA8))
                    }
                }
                Text(
                    (if (single) "Keep holding the name and drop it between lines, or drag the highlighted line. " else "Select one line to place it in the list. ") + "Tap a line to rename it",
                    fontSize = 10.sp, color = Color(0xFF9A9AA8), modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
    renaming?.let { si ->
        val st = ctx.strokes.getOrNull(si)
        if (st == null) renaming = null else {
            var text by remember(si) { mutableStateOf(st.name) }
            AlertDialog(
                onDismissRequest = { renaming = null },
                title = { Text("Rename line " + VectorOrder.numbersOf(st)) },
                text = { OutlinedTextField(text, { text = it.take(40) }, singleLine = true, label = { Text("Name (empty = the end point numbers)") }) },
                confirmButton = { TextButton({ VectorOrder.rename(cut, ed, ctx, si, text); renaming = null }) { Text("OK") } },
                dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } }
            )
        }
    }
}
