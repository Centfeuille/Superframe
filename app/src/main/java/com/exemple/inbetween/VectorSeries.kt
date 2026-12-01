package com.example.inbetween

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NavigateBefore
import androidx.compose.material.icons.filled.NavigateNext
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interpolation (the one timeline button, which also turns the drag preview on): several in-betweens between two edge frames at once. This file holds the session ([VecSeries], `Editor.series`),
 * the edge-frame rule ([vecSeriesEdges]), Apply ([VecSeries.createFrames]) and the bar ([VectorSeriesBar]).
 *
 * How the previews work: a tapped notch "engages" the existing interpolation-preview machinery (`vecMode == 3`: Interpolation drag, Selection tool, Reshape,
 * Fixed, Smooth). That machinery reads ONE set of session values (`Editor.vecDragT`, `vecPlace*`, `vecSmooth*`, `vecFixed*`); this class swaps those values
 * in and out per notch ([SeriesSnap]) so every notch keeps its own preview, and `vecDragRefs` answers with the edge frames while a notch is engaged.
 */
class SeriesSnap(
    val fixed: Boolean, val all: Aff, val lines: Map<String, Aff>, val steps: List<PreviewWarp>, val smoothAll: Float, val smoothCorner: Float,
    val smoothLines: Map<String, Float>, val tLines: Map<String, Float>, val fixedAll: FixedAt, val fixedLines: FixedAt
) {
    /** Nothing was done to this preview: the plain interpolation. */
    val isDefault: Boolean get() = !fixed && all.isIdentity && lines.isEmpty() && steps.isEmpty() && smoothAll <= 0.001f && smoothLines.isEmpty() && tLines.isEmpty()

    /** The placement of this notch's preview, the same values [Editor.inbetweenPlace] makes of the live session (fresh [FixedAt] copies, so applying never changes the snapshot). */
    fun toPlace(lockWeight: Boolean): InbetweenPlace? =
        if (isDefault) null else InbetweenPlace(fixed, all, lines, lockWeight, smoothAll, smoothLines, tLines, steps, fixedAll.copyOf(), fixedLines.copyOf(), smoothCorner)
}

private fun FixedAt.copyOf(): FixedAt = FixedAt().also { it.x = x; it.y = y; it.set = set; it.ids = ids }
private fun FixedAt.copyInto(o: FixedAt) { o.x = x; o.y = y; o.set = set; o.ids = ids }

/** The two edge frames [a] (earlier) and [b] (later) of the series, their indices on the layer, and the empty frames between them (indices). */
class SeriesEdges(val a: Cel, val b: Cel, val ia: Int, val ib: Int, val empties: List<Int>)

/**
 * The edge frames of the series at [time]. With one or two frames picked in the timeline (other than the current one) they are the references, exactly as for the
 * Interpolation drag ([vecDragRefsPicked]). Otherwise: on a frame that has lines, that frame is the later edge and the nearest earlier frame that has lines is the
 * earlier edge; on an empty frame the nearest frames with lines before and after it are the edges. Null when there are no two such frames.
 */
fun vecSeriesEdges(layer: Layer, ed: Editor, time: Int): SeriesEdges? {
    val cels = layer.cels
    var a: Cel? = null; var b: Cel? = null
    if (vecRefSelected(layer, ed, time).isNotEmpty()) {
        val r = vecDragRefsPicked(layer, ed, time) ?: return null
        a = r.a; b = r.b
    } else {
        val ci = layer.indexAt(time)
        if (ci !in cels.indices) return null
        val cur = cels[ci]
        fun before() = (ci - 1 downTo 0).map { cels[it] }.firstOrNull { it.strokes.isNotEmpty() }
        if (cur.strokes.isEmpty()) { a = before(); b = (ci + 1 until cels.size).map { cels[it] }.firstOrNull { it.strokes.isNotEmpty() } }
        else { b = cur; a = before() }
    }
    if (a == null || b == null || a.strokes.isEmpty() || b.strokes.isEmpty()) return null
    val ia = cels.indexOfFirst { it === a }; val ib = cels.indexOfFirst { it === b }
    if (ia < 0 || ib <= ia) return null
    return SeriesEdges(a, b, ia, ib, (ia + 1 until ib).filter { cels[it].strokes.isEmpty() })
}

/** The Interpolation drag / preview machinery takes its two end frames from the series while a notch is engaged (see [vecDragRefs]). */
fun vecUsesRefs(layer: Layer, ed: Editor, time: Int): Boolean = ed.series.engagedFor(layer.id) || vecRefSelected(layer, ed, time).isNotEmpty()

class VecSeries {
    var open by mutableStateOf(false)                  // the bar is shown
    var expanded by mutableStateOf(false)              // the full bar (count, spacing, notches); false = the thin one-row bar, which is how it opens
    var count by mutableIntStateOf(3)                  // frames to create (New frames mode)
    var frameLen by mutableIntStateOf(1)               // length of each created frame, in timeline frames
    var overExisting by mutableStateOf(false)          // false = create new frames, true = draw over the empty frames between the edge frames
    var curve by mutableIntStateOf(0)                  // spacing of the notches: 0 Linear, 1 Ease in, 2 Ease out, 3 Ease in and out
    var pos by mutableStateOf<List<Float>>(emptyList()) // where each notch sits between the edge frames (0 = earlier edge, 1 = later edge), ascending
    var active by mutableIntStateOf(-1)                // the notch whose preview is engaged, -1 = none
    var rev by mutableIntStateOf(0)                    // bumped when a preview's transformation is reset (the previews that follow it, and the bar, redraw)
    private var layerId = -1
    private var sig: List<Any?>? = null               // the inputs the notches were last laid out for (see [sync])
    private val lastSources = HashMap<Int, List<Pair<InbetweenPlace, Float>>>() // per notch: what the other previews' transformations did to it the last time it was NOT transformed itself (a transformed preview keeps this)
    private val ghosts = HashMap<Int, Ghost>()         // per notch: its interpolated drawing, kept while its inputs stay the same (onion skin of the unselected previews)
    private val snaps = HashMap<Int, SeriesSnap>()     // per notch: the preview's own session values (Fixed, Smooth, transforms, warps, positions of single lines)

    fun engagedFor(layer: Int): Boolean = open && active >= 0 && layerId == layer
    /** Frame flipping (keys, three-finger scrub) steps between the previews instead of the timeline frames. */
    fun flipping(ed: Editor, cut: Cut): Boolean = engagedFor(cut.layerId) && ed.vecMode == 3

    private fun easeOf(c: Int, u: Float): Float = when (c) { 1 -> easeFn(3, u, 0.33f); 2 -> easeFn(4, u, 0.33f); 3 -> easeFn(2, u, 0.33f); else -> u }
    /** The notch positions the curve gives for [n] frames: even steps run through the curve, so Ease in bunches them near the earlier edge. */
    fun spaced(n: Int, c: Int = curve): List<Float> = List(n) { easeOf(c, (it + 1f) / (n + 1f)).coerceIn(MIN_T, 1f - MIN_T) }
    fun defaultPos(): Float = pos.getOrNull(active)?.let { spaced(pos.size).getOrNull(active) } ?: 0.5f
    fun label(): String = "Frame ${active + 1} of ${pos.size} · ${((pos.getOrNull(active) ?: 0f) * 100).roundToInt()}%"

    /** New count / curve / edges: the notches go back to the curve's spacing and every preview is dropped. */
    fun reset(ed: Editor, n: Int) { disengage(ed, leaveMode = false); snaps.clear(); ghosts.clear(); lastSources.clear(); pos = spaced(n) } // the interpolation mode stays on: leaving it would close this bar (see the vecMode effect in VectorUi)

    /**
     * Starts the series again ([reset]) only when its inputs changed: layer, edge frames, mode, count or spacing. It is called from an effect of the bar, and the bar leaves and
     * re-enters the screen (it is hidden while a Transform / Warp session runs on a preview), which makes the effect run again with the SAME inputs; resetting then dropped every
     * preview, including the transformation that had just been applied.
     */
    fun sync(ed: Editor, layer: Int, a: Cel?, b: Cel?, over: Boolean, n: Int, curve: Int) {
        val key = listOf(layer, a, b, over, n, curve)
        if (key == sig && pos.size == n) return
        sig = key
        reset(ed, n)
    }

    /** Moves notch [i] along the line, keeping the order; an engaged notch moves its preview along. */
    fun setPos(ed: Editor, i: Int, v: Float) {
        val p = pos; if (i !in p.indices) return
        val lo = (p.getOrNull(i - 1) ?: 0f) + GAP; val hi = (p.getOrNull(i + 1) ?: 1f) - GAP
        val nv = if (lo <= hi) v.coerceIn(lo, hi) else p[i]
        if (abs(nv - p[i]) > 1e-5f) pos = p.toMutableList().also { it[i] = nv }
        if (i == active && abs(ed.vecDragT - nv) > 1e-5f) ed.vecDragT = nv
    }

    /** The Interpolation drag moved the engaged preview: the notch follows (kept between its neighbours). */
    fun followDrag(ed: Editor, v: Float) {
        if (active < 0 || active !in pos.indices || abs(pos[active] - v) < 1e-4f) return
        setPos(ed, active, v)
    }

    private fun saveActive(ed: Editor) {
        if (active < 0) return
        snaps[active] = SeriesSnap(ed.vecDragFixed, ed.vecPlaceAll, ed.vecPlaceLines, ed.vecPlaceSteps, ed.vecSmoothAll, ed.vecSmoothCorner, ed.vecSmoothLines, ed.vecDragTLines, ed.vecFixedAll.copyOf(), ed.vecFixedLines.copyOf())
    }

    private fun loadSnap(ed: Editor, sn: SeriesSnap?) {
        ed.resetPlace()
        if (sn == null) { ed.vecDragFixed = false; return }
        ed.vecDragFixed = sn.fixed; ed.vecPlaceAll = sn.all; ed.vecPlaceLines = sn.lines; ed.vecPlaceSteps = sn.steps
        ed.vecSmoothAll = sn.smoothAll; ed.vecSmoothCorner = sn.smoothCorner; ed.vecSmoothLines = sn.smoothLines; ed.vecDragTLines = sn.tLines
        sn.fixedAll.copyInto(ed.vecFixedAll); sn.fixedLines.copyInto(ed.vecFixedLines)
    }

    /** Shows the preview of notch [i] (the one engaged before keeps its values). The tool stays when a preview is already up (Selection / Reshape on it). */
    fun select(ed: Editor, i: Int, layer: Int) {
        if (i !in pos.indices || i == active) return
        if (ed.vecXf != null) ed.vecXfCancel() // a running Transform / Warp session belongs to the preview it was started on
        saveActive(ed)
        loadSnap(ed, snaps[i])
        ed.vecDragT = pos[i]; ed.vecPreSel = emptySet(); ed.vecGuideSelected = -1
        layerId = layer
        active = i
        if (ed.vecMode != 3) { if (ed.tool != 0) ed.tool = 0; ed.vecMode = 3 }
    }

    /** A tap on a notch: its preview, or (the engaged one tapped again) back to the plain canvas. */
    fun engage(ed: Editor, i: Int, layer: Int) { if (i == active) disengage(ed) else select(ed, i, layer) }

    /** Leaves the preview (its values stay with the notch). [leaveMode] false when the interpolation mode was already left by something else. */
    fun disengage(ed: Editor, leaveMode: Boolean = true) {
        if (active < 0) return
        if (ed.vecXf != null) ed.vecXfCancel()
        saveActive(ed)
        active = -1
        ed.resetPlace(); ed.vecDragFixed = false; ed.vecDragT = 0.5f; ed.vecPreSel = emptySet()
        if (leaveMode && ed.vecMode == 3) { if (ed.tool != 0) ed.tool = 0; ed.vecMode = 0 }
    }

    fun close(ed: Editor) { disengage(ed); snaps.clear(); ghosts.clear(); lastSources.clear(); sig = null; open = false; expanded = false }

    /**
     * Ends the interpolation altogether (the one timeline button, the bar's close and Apply): previews dropped, the bar closed and the interpolation mode (the
     * drag preview, which the button turns on together with the bar) left.
     */
    fun end(ed: Editor) {
        ed.vecXfCancel()
        close(ed)
        if (ed.vecMode == 3) { ed.tool = 0; ed.vecMode = 0 }
        ed.vecGuideSelected = -1
    }

    /** Frame flip while a preview is engaged: the previous / next notch. True when it was handled (the playhead does not move). */
    fun flip(ed: Editor, dir: Int): Boolean {
        if (active < 0) return false
        val j = (active + dir).coerceIn(0, pos.size - 1)
        select(ed, j, layerId)
        return true
    }

    /**
     * Creates the frames from the previews as ONE undo step. New frames mode: [count] frames of [frameLen] timeline frames go in just before the later edge; their
     * time comes from the earlier edge's hold (it keeps at least one frame), then, with the timeline's retime toggle on, from the later edge's hold; what is
     * still missing pushes the later frames on (the rule of the single in-between, for several frames). Over empty frames mode: each empty frame between the edges
     * receives its in-between and keeps its own length. Returns an error message, or null when done.
     */
    fun createFrames(cut: Cut, ed: Editor, layer: Layer): String? {
        val e = vecSeriesEdges(layer, ed, cut.time) ?: return "Needs two edge frames that have lines (stand on a frame with an earlier keyframe, or pick two frames)"
        val n = if (overExisting) e.empties.size else count
        if (n <= 0) return if (overExisting) "There are no empty frames between the edge frames" else "Nothing to create"
        if (pos.size != n) return "The previews are out of date, try again"
        if (ed.vecXf != null) ed.vecXfApply() // a Transform / Warp still open on the engaged preview is part of it
        saveActive(ed)
        val chosen = vecSelectedLinesIn(ed, e.b)
        val base = e.a.vecCfg ?: InterpolationConfig()
        val cfg = base.copy(mode = if (base.mode == InterpolationMode.NONE) InterpolationMode.SAME_STROKE else base.mode)
        val sa = e.a.vectorStrokes(); val sb = e.b.vectorStrokes()
        val made = List(n) { i -> VectorInterpolation.interpolateConfigured(sa, sb, cfg, pos[i].coerceIn(0f, 1f), chosen, true, placeOf(ed, i, adaptSources(ed, i))) }
        var firstNew = -1
        if (overExisting) {
            val swapped = ArrayList<Pair<Cel, Cel>>()
            cut.record {
                for ((k, idx) in e.empties.withIndex()) {
                    val m = layer.cels[idx]
                    val f = Cel(m.dur)
                    made[k].forEach { f.strokes.add(it.toInk()) }
                    TileCache.get(f.strokes)
                    f.persistent = m.persistent; f.key = m.key; f.vecCfg = m.vecCfg
                    layer.cels[idx] = f
                    swapped.add(m to f)
                }
            }
            for ((m, f) in swapped) {
                val k = ed.selCels.indexOfFirst { it === m }
                if (k >= 0) ed.selCels[k] = f
                if (ed.vecSelCels.any { it === m }) { ed.vecSel = emptySet(); ed.vecSelCels = ed.vecSelCels.map { if (it === m) f else it } }
            }
        } else {
            val len = frameLen.coerceAtLeast(1)
            cut.record {
                val need = n * len
                val fromA = min(max(e.a.dur - 1, 0), need)
                e.a.dur -= fromA
                val rest = need - fromA
                if (ed.rippleRetime && rest > 0) e.b.dur -= min(max(e.b.dur - 1, 0), rest)
                val fresh = made.map { strokes -> Cel(len).also { c -> strokes.forEach { c.strokes.add(it.toInk()) } } }
                val at = layer.cels.indexOfFirst { it === e.b }
                layer.cels.addAll(at, fresh)
                firstNew = at
            }
            if (firstNew >= 0) cut.time = layer.startOf(firstNew) // the playhead goes to the first new frame
        }
        end(ed)
        return null
    }

    /** Where a preview frame would sit on the timeline: [start] / [dur] in timeline frames. */
    class GhostSlot(val i: Int, val start: Int, val dur: Int)

    /** Over empty frames: the previews sit on those frames (semi-transparent overlays on the timeline). */
    fun slots(ed: Editor, layer: Layer, time: Int): List<GhostSlot> {
        if (!open || pos.isEmpty() || !overExisting) return emptyList()
        val e = vecSeriesEdges(layer, ed, time) ?: return emptyList()
        return pos.indices.take(e.empties.size).map { i -> val idx = e.empties[i]; GhostSlot(i, layer.startOf(idx), layer.cels[idx].dur) }
    }

    /**
     * New frames: how the timeline would look after Apply, so the preview frames can push the regular frames aside. The earlier edge [ia] gives up [fromA] frames, the later
     * edge [ib] [bShrink] (retime toggle), the [n] preview frames of [len] go in before [ib]; [push] = how far everything from the later edge on moves right (as in [createFrames]).
     */
    class PushPlan(val ia: Int, val ib: Int, val fromA: Int, val bShrink: Int, val n: Int, val len: Int) { val push get() = n * len - fromA - bShrink }
    fun pushPlan(ed: Editor, layer: Layer, time: Int): PushPlan? {
        if (!open || pos.isEmpty() || overExisting) return null
        val e = vecSeriesEdges(layer, ed, time) ?: return null
        val len = frameLen.coerceAtLeast(1); val need = pos.size * len
        val fromA = min(max(e.a.dur - 1, 0), need)
        val rest = need - fromA
        val bShrink = if (ed.rippleRetime && rest > 0) min(max(e.b.dur - 1, 0), rest) else 0
        return PushPlan(e.ia, e.ib, fromA, bShrink, pos.size, len)
    }

    /**
     * Splits the hold of the earlier edge frame: it keeps one frame and the rest become empty frames between the edges (ready for "Over empty frames"). One undo step.
     * Returns an error message, or null when done.
     */
    fun splitEdges(cut: Cut, ed: Editor, layer: Layer): String? {
        val e = vecSeriesEdges(layer, ed, cut.time) ?: return "Needs two edge frames that have lines"
        if (e.a.dur <= 1) return "The earlier edge frame lasts one frame, there is nothing to split"
        val extra = e.a.dur - 1
        cut.record {
            e.a.dur = 1
            val at = layer.cels.indexOfFirst { it === e.a }
            layer.cels.addAll(at + 1, List(extra) { Cel(1) })
        }
        overExisting = true
        return null
    }

    private class Ghost(val a: Cel, val b: Cel, val t: Float, val snap: SeriesSnap?, val cfg: InterpolationConfig, val chosen: Any?, val lock: Any?, val adapt: List<Pair<InbetweenPlace, Float>>, val cel: Cel)

    // ----- a transformation made on one preview carries over to the others -----

    /** What was done to the shape of notch [k]'s preview (Transform / Warp steps, handle moves): the live session for the engaged notch, else its saved values. Null = nothing. */
    private fun sourceOf(ed: Editor, k: Int): InbetweenPlace? =
        if (k == active) {
            if (ed.vecPlaceAll.isIdentity && ed.vecPlaceLines.isEmpty() && ed.vecPlaceSteps.isEmpty()) null
            else InbetweenPlace(false, ed.vecPlaceAll, ed.vecPlaceLines, ed.vecLockWeight, steps = ed.vecPlaceSteps)
        } else snaps[k]?.takeIf { !it.all.isIdentity || it.lines.isNotEmpty() || it.steps.isNotEmpty() }?.let { InbetweenPlace(false, it.all, it.lines, ed.vecLockWeight, steps = it.steps) }

    /**
     * True when preview [k] was transformed by hand (Transform, Warp, Puppet Warp, Reshape or handle moves). Such a preview is highlighted on the notch line, is never changed
     * by what is done to the other previews, and its own transformation is what the previews before and after it follow. Reset gives it back to the plain interpolation.
     */
    fun isTransformed(ed: Editor, k: Int): Boolean = k in pos.indices && sourceOf(ed, k) != null

    /** Resets the transformation of the engaged preview (Transform / Warp / Puppet / Reshape steps and handle moves; Fixed, smoothness and per-line positions stay): it behaves like any untransformed preview again and follows the others. */
    fun resetTransform(ed: Editor) {
        if (active < 0) return
        if (ed.vecXf != null) ed.vecXfCancel()
        ed.vecPlaceAll = Aff.ID; ed.vecPlaceLines = emptyMap(); ed.vecPlaceSteps = emptyList()
        saveActive(ed)
        lastSources.remove(active)
        rev++
    }

    /**
     * What the transformed previews do to notch [j]. A transformed preview is locked: it keeps what it showed when it was transformed (its last follow-up), so nothing done to the
     * other previews can change it. An untransformed one follows the nearest transformed preview on each side, blended by position (the edge frames count as "no change"): next to a
     * transformed preview it shows its full transformation, and it fades out in a straight line towards the next transformed preview or the edge frame.
     */
    private fun adaptSources(ed: Editor, j: Int): List<Pair<InbetweenPlace, Float>> {
        if (!open || j !in pos.indices) return emptyList()
        if (sourceOf(ed, j) != null) return lastSources[j] ?: emptyList()
        var kl = -1; var kr = -1
        for (k in j - 1 downTo 0) if (sourceOf(ed, k) != null) { kl = k; break }
        for (k in j + 1 until pos.size) if (sourceOf(ed, k) != null) { kr = k; break }
        val pl = if (kl >= 0) pos[kl] else 0f; val pr = if (kr >= 0) pos[kr] else 1f
        val span = (pr - pl).coerceAtLeast(0.01f)
        val out = ArrayList<Pair<InbetweenPlace, Float>>(2)
        if (kl >= 0) { val w = ((pr - pos[j]) / span).coerceIn(0f, 1f); if (w > 0.001f) sourceOf(ed, kl)?.let { out.add(it to w) } }
        if (kr >= 0) { val w = ((pos[j] - pl) / span).coerceIn(0f, 1f); if (w > 0.001f) sourceOf(ed, kr)?.let { out.add(it to w) } }
        lastSources[j] = out
        return out
    }

    /** The follow-up of notch [j]'s preview to the transformations applied on the other previews (null = none): set as [InbetweenPlace.adapt]. */
    fun adaptFor(ed: Editor, j: Int): PreviewWarp? = adaptSources(ed, j).let { if (it.isEmpty()) null else AdaptWarp(it) }

    /** The full placement of notch [j]'s saved preview: its own values plus the follow-up of the other previews. */
    private fun placeOf(ed: Editor, j: Int, sources: List<Pair<InbetweenPlace, Float>>): InbetweenPlace? {
        val own = snaps[j]?.toPlace(ed.vecLockWeight)
        return if (sources.isEmpty()) own else (own ?: InbetweenPlace(false, lockWeight = ed.vecLockWeight)).copy(adapt = AdaptWarp(sources))
    }

    /** The drawings of the previews that are NOT engaged, with their position between the edges, for the onion skin (cached until their inputs change). */
    fun ghostCels(ed: Editor, layer: Layer, time: Int): List<Pair<Cel, Float>> {
        if (!open || pos.isEmpty()) return emptyList()
        val e = vecSeriesEdges(layer, ed, time) ?: return emptyList()
        val n = if (overExisting) e.empties.size else count
        if (pos.size != n) return emptyList()
        val chosen = vecSelectedLinesIn(ed, e.b)
        val base = e.a.vecCfg ?: InterpolationConfig()
        val cfg = base.copy(mode = if (base.mode == InterpolationMode.NONE) InterpolationMode.SAME_STROKE else base.mode)
        val out = ArrayList<Pair<Cel, Float>>()
        for (i in pos.indices) {
            if (i == active) continue
            val t = pos[i].coerceIn(0f, 1f); val sn = snaps[i]
            val adapt = adaptSources(ed, i)
            var g = ghosts[i]
            if (g == null || g.a !== e.a || g.b !== e.b || g.t != t || g.snap !== sn || g.cfg != cfg || g.chosen != chosen || g.lock != ed.vecLockWeight || g.adapt != adapt) {
                val made = VectorInterpolation.interpolateConfigured(e.a.vectorStrokes(), e.b.vectorStrokes(), cfg, t, chosen, true, placeOf(ed, i, adapt))
                val cel = Cel(1); made.forEach { cel.strokes.add(it.toInk()) }
                g = Ghost(e.a, e.b, t, sn, cfg, chosen, ed.vecLockWeight, adapt, cel); ghosts[i] = g
            }
            out.add(g.cel to t)
        }
        return out
    }

    /**
     * The scrub slider: [v] (0 = earlier edge, 1 = later edge) shows the in-between at that point with the Interpolation drag preview. It never moves or engages a notch while the
     * finger is down (that made the thumb and the preview jump): an engaged notch is left first, its edits kept. [settle] runs when the finger lifts.
     */
    fun scrub(ed: Editor, v: Float) {
        val t = v.coerceIn(MIN_T, 1f - MIN_T)
        if (active >= 0) disengage(ed, leaveMode = false)
        if (abs(ed.vecDragT - t) > 1e-5f) ed.vecDragT = t
    }

    /** The finger lifted on [v]: close to a notch, that notch's preview (with its own edits) is engaged. */
    fun settle(ed: Editor, v: Float, layer: Int) {
        val t = v.coerceIn(MIN_T, 1f - MIN_T)
        val near = pos.indices.minByOrNull { abs(pos[it] - t) }?.takeIf { abs(pos[it] - t) <= 0.02f } ?: return
        select(ed, near, layer)
    }

    companion object { const val MIN_T = 0.01f; const val GAP = 0.005f }
}

// ----- the bar -----

@Composable
private fun SeriesChip(label: String, on: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.padding(horizontal = 2.dp).clip(RoundedCornerShape(10.dp))
            .background(if (on) Color(0xFFD0BCFF) else Color(0x33FFFFFF))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) { Text(label, fontSize = 12.sp, color = if (on) Color(0xFF21005D) else Color.White.copy(alpha = if (enabled) 1f else 0.4f)) }
}

/** A whole number you can flip through with the arrows or press to type (keypad). */
@Composable
private fun SeriesStepper(label: String, value: Int, min: Int, max: Int, enabled: Boolean = true, onChange: (Int) -> Unit) {
    var pad by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = Color.White.copy(alpha = if (enabled) 1f else 0.4f), modifier = Modifier.padding(horizontal = 4.dp))
        IconBtn(Icons.Filled.NavigateBefore, size = 30.dp, tip = "$label: one less") { if (enabled) onChange((value - 1).coerceIn(min, max)) }
        Box(Modifier.widthIn(min = 34.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x33FFFFFF)).clickable(enabled = enabled) { pad = true }.padding(horizontal = 8.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
            Text("$value", fontSize = 14.sp, color = Color.White.copy(alpha = if (enabled) 1f else 0.5f))
        }
        IconBtn(Icons.Filled.NavigateNext, size = 30.dp, tip = "$label: one more") { if (enabled) onChange((value + 1).coerceIn(min, max)) }
    }
    if (pad) NumberPadDialog(title = label, initial = value.toString(), decimals = false, min = min.toDouble(), max = max.toDouble(),
        onResult = { onChange(it.roundToInt().coerceIn(min, max)) }, onDismiss = { pad = false })
}

/** The horizontal line: the two edge frames at its ends and one notch per new frame. Tap a notch to preview it, drag it to move it. */
@Composable
private fun SeriesLine(ed: Editor, layer: Layer, n: Int) {
    val s = ed.series
    val edge = Color(0xFFB8B8C4)
    Box(
        Modifier.fillMaxWidth().height(42.dp)
            .pointerInput(n, layer.id) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pad = 20.dp.toPx(); val span = (size.width - 2 * pad).coerceAtLeast(1f)
                    fun xOf(v: Float) = pad + v * span
                    val hit = s.pos.indices.minByOrNull { abs(xOf(s.pos[it]) - down.position.x) }?.takeIf { abs(xOf(s.pos[it]) - down.position.x) <= 30.dp.toPx() }
                        ?: return@awaitEachGesture
                    down.consume()
                    val grab = xOf(s.pos[hit]) - down.position.x // the notch does not jump under the finger
                    val slop = viewConfiguration.touchSlop
                    var moved = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) { ch.consume(); break }
                        if (!moved && abs(ch.position.x - down.position.x) > slop) moved = true
                        if (moved) { s.setPos(ed, hit, (ch.position.x + grab - pad) / span); ch.consume() }
                    }
                    if (!moved) s.engage(ed, hit, layer.id)
                }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val pad = 20.dp.toPx(); val span = (size.width - 2 * pad).coerceAtLeast(1f); val y = 13.dp.toPx()
            fun xOf(v: Float) = pad + v * span
            @Suppress("UNUSED_VARIABLE") val redraw = s.rev // a reset of a transformation redraws the line
            drawLine(edge, Offset(pad, y), Offset(pad + span, y), strokeWidth = 2.dp.toPx())
            val paint = android.graphics.Paint().apply { isAntiAlias = true; textAlign = android.graphics.Paint.Align.CENTER; textSize = 11.sp.toPx() }
            // the edge frames: the earlier one red, the later one green, like the onion skins of the preview
            drawCircle(Color(0xFFE57373), 6.dp.toPx(), Offset(pad, y)); drawCircle(Color(0xFF81C784), 6.dp.toPx(), Offset(pad + span, y))
            paint.color = android.graphics.Color.rgb(184, 184, 196)
            drawContext.canvas.nativeCanvas.drawText("A", pad, y + 26.dp.toPx(), paint); drawContext.canvas.nativeCanvas.drawText("B", pad + span, y + 26.dp.toPx(), paint)
            for (i in s.pos.indices) {
                val x = xOf(s.pos[i]); val on = i == s.active
                val tr = s.isTransformed(ed, i) // transformed previews are amber (and locked); the engaged one keeps its purple ring
                val tone = if (tr) Color(0xFFFFB74D) else if (on) Color(0xFFD0BCFF) else Color.White
                drawLine(tone, Offset(x, y - 11.dp.toPx()), Offset(x, y + 11.dp.toPx()), strokeWidth = (if (on || tr) 4.dp else 2.5.dp).toPx())
                if (tr) drawCircle(Color(0xFFFFB74D), 6.dp.toPx(), Offset(x, y))
                if (on) { if (tr) drawCircle(Color(0xFFD0BCFF), 9.dp.toPx(), Offset(x, y), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx())) else drawCircle(Color(0xFFD0BCFF), 6.dp.toPx(), Offset(x, y)) }
                paint.color = if (tr) android.graphics.Color.rgb(255, 183, 77) else if (on) android.graphics.Color.rgb(208, 188, 255) else android.graphics.Color.WHITE
                drawContext.canvas.nativeCanvas.drawText("${i + 1}", x, y + 26.dp.toPx(), paint)
            }
        }
    }
}

/**
 * The bar of the timeline Interpolation button. It opens thin (one row: what it will make, Apply, close) and expands to the number and length of the frames, new
 * frames or over the empty frames between the edges, the spacing curve and the line with a notch per frame. Shown above the vector widget bar (which carries
 * the preview controls: the drag bar with Fixed / Smooth, or the Selection tool's bar while a preview is edited). [width]: the width of the drag bar it sits on
 * (the bar is then exactly as wide as that one); null = its own width.
 */
@Composable
fun VectorSeriesBar(cut: Cut, ed: Editor, layer: Layer, width: androidx.compose.ui.unit.Dp? = null) {
    val s = ed.series
    val ctx = LocalContext.current
    val edges = vecSeriesEdges(layer, ed, cut.time)
    val n = if (s.overExisting) (edges?.empties?.size ?: 0) else s.count
    LaunchedEffect(layer.id, edges?.a, edges?.b, s.overExisting, n, s.curve) { s.sync(ed, layer.id, edges?.a, edges?.b, s.overExisting, n, s.curve) } // a new count, curve or pair of edges starts the series again; the bar re-entering the screen (after a Transform session) does not
    LaunchedEffect(s.active) {
        if (s.active >= 0) snapshotFlow { ed.vecDragT }.collect { s.followDrag(ed, it) } // dragging the preview (Interpolation drag) moves its notch
    }
    LaunchedEffect(s.active) {
        if (s.active >= 0) snapshotFlow { ed.vecMode }.collect { if (it != 3) s.disengage(ed, leaveMode = false) } // the interpolation mode was left by another button
    }
    @Suppress("UNUSED_VARIABLE") val trRev = s.rev // a reset recomposes the bar
    val trActive = s.active >= 0 && s.isTransformed(ed, s.active) // the engaged preview was transformed: highlighted, locked, and it can be reset
    val curveName = when (s.curve) { 1 -> "Ease in"; 2 -> "Ease out"; 3 -> "In and out"; else -> "Linear" }
    val doApply = { s.createFrames(cut, ed, layer)?.let { toastMessage(ctx, it) }; Unit }
    Column((if (width != null) Modifier.width(width) else Modifier.widthIn(min = if (s.expanded) 380.dp else 300.dp, max = 560.dp)).clip(RoundedCornerShape(14.dp)).background(Color(0xEE34343C)).padding(horizontal = 6.dp, vertical = 2.dp)) {
        if (!s.expanded) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconBtn(Icons.Filled.ExpandLess, size = 32.dp, tip = "Show the interpolation options: how many frames, how long, new frames or over empty frames, the spacing and the notches (tap a notch to preview and edit that in-between)") { s.expanded = true }
                Text(
                    when {
                        s.active >= 0 -> s.label() + (if (trActive) " · transformed" else "")
                        edges == null -> "Interpolation · needs two keyframes that have lines"
                        n == 0 -> "Interpolation · no empty frames between the edge frames"
                        else -> "Interpolation · $n ${if (s.overExisting) "empty" else "new"} frame${if (n == 1) "" else "s"} · $curveName"
                    },
                    fontSize = 12.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
                )
                if (trActive) IconBtn(Icons.Filled.Refresh, size = 32.dp, on = true, tip = "Reset the transformation of this preview: it becomes a plain interpolation again and follows the other transformed previews") { s.resetTransform(ed) }
                if (s.active >= 0) {
                    IconBtn(Icons.Filled.NavigateBefore, size = 32.dp, tip = "Previous preview") { s.flip(ed, -1) }
                    IconBtn(Icons.Filled.NavigateNext, size = 32.dp, tip = "Next preview") { s.flip(ed, 1) }
                }
                IconBtn(Icons.Filled.Check, size = 32.dp, on = edges != null && n > 0, tip = "Apply: create the $n frame${if (n == 1) "" else "s"} from the previews (one undo step)") { doApply() }
                IconBtn(Icons.Filled.Close, size = 32.dp, tip = "Close the interpolation (the previews are dropped)") { s.end(ed) }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconBtn(Icons.Filled.ExpandMore, size = 32.dp, tip = "Collapse the bar to one row") { s.expanded = false }
                SeriesStepper("Frames", n, 1, 48, enabled = !s.overExisting) { s.count = it }
                SeriesStepper("Length", if (s.overExisting) 1 else s.frameLen, 1, 48, enabled = !s.overExisting) { s.frameLen = it }
                Box(Modifier.weight(1f))
                if (trActive) IconBtn(Icons.Filled.Refresh, size = 32.dp, on = true, tip = "Reset the transformation of this preview: it becomes a plain interpolation again and follows the other transformed previews") { s.resetTransform(ed) }
                IconBtn(Icons.Filled.Tune, size = 32.dp, tip = "Interpolation settings of the keyframes: lines, curve, bake, and Off") { ed.vecInterpOpen = true }
                IconBtn(Icons.Filled.Close, size = 32.dp, tip = "Close the interpolation (the previews are dropped)") { s.end(ed) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                IconBtn(Icons.Filled.AddBox, size = 32.dp, on = !s.overExisting, tip = "New frames: the previews become new frames just before the later edge frame (they push the following frames)") { s.overExisting = false }
                IconBtn(Icons.Filled.CheckBoxOutlineBlank, size = 32.dp, on = s.overExisting, tip = "Over empty frames: the previews are drawn onto the empty frames between the edge frames") { s.overExisting = true }
                IconBtn(Icons.Filled.CallSplit, size = 32.dp, tip = "Split the earlier edge frame: it keeps one frame and the rest of its hold becomes empty frames, then use Over empty frames") {
                    val msg = s.splitEdges(cut, ed, layer); if (msg != null) android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                }
                Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(20.dp).background(Color(0x33FFFFFF)))
                IconBtn(SpacingLinearIcon, size = 32.dp, on = s.curve == 0, tip = "Spacing: linear (even steps)") { s.curve = 0 }
                IconBtn(SpacingEaseInIcon, size = 32.dp, on = s.curve == 1, tip = "Spacing: ease in (the previews bunch up near the earlier edge)") { s.curve = 1 }
                IconBtn(SpacingEaseOutIcon, size = 32.dp, on = s.curve == 2, tip = "Spacing: ease out (the previews bunch up near the later edge)") { s.curve = 2 }
                IconBtn(SpacingInOutIcon, size = 32.dp, on = s.curve == 3, tip = "Spacing: ease in and out (bunched near both edges)") { s.curve = 3 }
            }
            if (n > 0 && edges != null) SeriesLine(ed, layer, n)
            if (edges != null) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("A", fontSize = 12.sp, color = Color(0xFFE57373))
                var raw by remember { mutableStateOf<Float?>(null) } // the finger's own value while dragging, so the thumb never jumps to a notch or to the preview
                Slider(raw ?: ed.vecDragT.coerceIn(0f, 1f), { raw = it; s.scrub(ed, it) }, onValueChangeFinished = { raw?.let { r -> s.settle(ed, r, layer.id) }; raw = null }, modifier = Modifier.weight(1f).height(28.dp).padding(horizontal = 6.dp))
                Text("B", fontSize = 12.sp, color = Color(0xFF81C784))
                Text("${(ed.vecDragT * 100).roundToInt()}%", fontSize = 12.sp, color = Color.White, modifier = Modifier.width(40.dp).padding(start = 6.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        edges == null -> "Needs two edge frames that have lines: stand on a frame that has an earlier keyframe, or pick two frames"
                        n == 0 -> "No empty frames between the edge frames"
                        s.active >= 0 && trActive -> s.label() + " · transformed (locked): the other previews no longer change it · Reset gives it back"
                        s.active >= 0 -> s.label() + " · flip frames to flip previews, tap the notch again to leave"
                        s.overExisting -> "$n empty frame${if (n == 1) "" else "s"} between the edges · tap a notch to preview it, drag it to move it"
                        else -> "$n new frame${if (n == 1) "" else "s"} of ${s.frameLen} · tap a notch to preview it, drag it to move it"
                    },
                    fontSize = 11.sp, color = Color(0xFFB8B8C4), modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                )
                IconBtn(Icons.Filled.Check, size = 32.dp, on = edges != null && n > 0, tip = "Apply: create the frames from the previews (one undo step)") { doApply() }
            }
        }
    }
}
