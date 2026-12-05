@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.example.inbetween

import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.MotionEvent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

// Vector anchors, shapes, selection finishing, Warp / Puppet sessions and the perspective tool

/** Screen px per document px of the vector canvas (declared before its first use: local functions must precede their callers). */
internal fun CanvasCtx.vecZoom(): Float { val z = (fit * ed.vScale).coerceAtLeast(0.0001f); ed.vecDocZoom = z; return z }

/** Fresh automatic anchors for a stroke that is not traced over a ghost line. */
internal fun CanvasCtx.vecFreshAnchors(l: Layer, stroke: VectorStroke): VectorStroke {
    if (!ed.vecAutoAnchor || stroke.fill != 0) return stroke
    val idx = l.indexAt(cut.time)
    val cel = l.cels.getOrNull(idx)
    val blocked = AutoAnchors.usedNumbers(cel?.vectorStrokes() ?: emptyList())
    return AutoAnchors.assignFresh(stroke, blocked + (if (cel != null) AutoAnchors.neighbourNumbers(l, idx, ed) else emptySet()), ed.vecTipSens)
}

/** After [VectorMerge.attach]: the part of the new stroke that stayed a line of its own (crossing / T junction) gets its anchors now; a stroke that joined a line gets none, so the line keeps its own numbers. */
internal fun CanvasCtx.vecFreshAfterMerge(l: Layer, merged: List<VectorStroke>, newId: String, wasClosed: Boolean = true): List<VectorStroke> {
    if (!ed.vecAutoAnchor) return merged
    val idx = l.indexAt(cut.time)
    val used = AutoAnchors.usedNumbers(merged) + AutoAnchors.neighbourNumbers(l, idx, ed)
    return merged.map { s ->
        if (!anchorGhostTrace[0] && s.id == newId && s.fill == 0 && s.points.none { it.anchor > 0 }) {
            // [wasClosed] false and now closed: the new line closed onto its own start (self-merge). It keeps both end points where they were drawn, so it is numbered and traced as the
            // open line it was (ends first, then tips) and closed again; a ring that was a closed shape from the start still goes through the ring rules.
            val selfClosed = s.isClosed && !wasClosed
            val base = if (selfClosed) s.copy(isClosed = false) else s
            // A trace that Merge closed into a ring follows a closed ghost line like any other trace
            val gh = anchorGhostRef[0]
            val ringTrace = if (base.isClosed && gh != null) { // a closed ghost, or an open one that the trace closes
                val blocked = AutoAnchors.usedNumbers(merged.filter { it.id != newId })
                val gp = gh.first
                val ghostNums = if (gp.isClosed && !AutoAnchors.seamEnds(gp)) gp.points.map { it.anchor }.filter { it > 0 } else listOf(gp.points.first().anchor, gp.points.last().anchor).filter { it > 0 }
                if (ghostNums.isNotEmpty() && ghostNums.none { it in blocked }) AutoAnchors.inherit(base, gp, blocked, ed.vecTipSens) else null
            } else null
            val numbered = if (ringTrace != null) { anchorGhostTrace[0] = true; ed.vecGhostPin = gh!!.first.id; ed.vecGhostPinKey = gh.second; ringTrace }
                else AutoAnchors.assignFresh(base, used, ed.vecTipSens)
            if (selfClosed) numbered.copy(isClosed = true) else numbered
        } else s
    }
}

/** [deferFresh]: the caller will try to merge the stroke into other lines; it then gets no anchors of its own here (see [anchorDeferred]) so a line drawn in several strokes keeps its first numbers. */
internal fun CanvasCtx.vecAnchorNew(l: Layer, stroke: VectorStroke, deferFresh: Boolean = false): VectorStroke {
    anchorDeferred[0] = false
    anchorGhostTrace[0] = false
    anchorGhostRef[0] = null
    if (!ed.vecAutoAnchor || stroke.fill != 0) return stroke
    val idx = l.indexAt(cut.time)
    val cel = l.cels.getOrNull(idx)
    val current = cel?.vectorStrokes() ?: emptyList()
    val blocked = AutoAnchors.usedNumbers(current)
    if (ed.vecGhost && cel != null) {
        val refCel = LineGhost.reference(l, idx, ed.vecGhostNext, ed)
        if (refCel != null) {
            val px = 1f / vecZoom()
            val allGhost = LineGhost.lines(refCel)
            val open = LineGhost.unclaimed(allGhost, current, px)
            val gKey = LineGhost.key(l, idx)
            var ghost = LineGhost.shown(allGhost, open, ed, gKey) // the shimmering line IS the one being traced, wherever the new line is drawn; it stays shown afterwards
            if (ghost != null) {
                // the ghost line is made ready to be followed: ends and apex tips (a ghost with only automatic ends from an older version gets its tips)
                val refStrokes = refCel.vectorStrokes()
                val ri = l.cels.indexOfFirst { it === refCel }
                val gTaken = AutoAnchors.usedNumbers(refStrokes) + blocked + (if (ri >= 0) AutoAnchors.neighbourNumbers(l, ri) else emptySet())
                val anchored = AutoAnchors.completeGhost(ghost, gTaken, ed.vecTipSens)
                if (anchored !== ghost && ri >= 0) { val gid = ghost.id; replaceVectorCel(cut, l, ri, refStrokes.map { if (it.id == gid) anchored else it }); ghost = anchored }
                anchorGhostRef[0] = ghost to gKey
                val gPts = ghost.points; val gClosed = ghost.isClosed && !AutoAnchors.seamEnds(ghost) // a closed line that kept its two ends counts by its ends, like an open one
                val ghostNums = gPts.withIndex().filter { it.value.anchor > 0 && (gClosed || it.index == 0 || it.index == gPts.lastIndex) }.map { it.value.anchor } // the ghost's end numbers (a closed ghost: all its numbers)
                if (ghostNums.isNotEmpty() && ghostNums.any { it in blocked }) {
                    anchorGhostTrace[0] = true
                    ed.vecGhostPin = ghost.id; ed.vecGhostPinKey = gKey
                    return stroke // this ghost line's correspondence anchors already belong to an earlier traced piece; do not invent 3/4-style replacements
                }
                val traced = AutoAnchors.inherit(stroke, ghost, blocked, ed.vecTipSens)
                if (traced != null) {
                    anchorGhostTrace[0] = true
                    ed.vecGhostPin = ghost.id; ed.vecGhostPinKey = gKey
                    // Ghost correspondence points are hard fit boundaries: reuse the ordinary
                    // vector-brush curve fitter between them, never simplify through an anchor.
                    val eps = (0.8f / vecZoom()).coerceIn(0.25f, 3f)
                    return VectorSimplify.fitAnchored(traced, eps, traced.baseWidth)
                }
            }
        }
    }
    if (deferFresh) { anchorDeferred[0] = true; return stroke }
    return vecFreshAnchors(l, stroke)
}

/** After a line was merged into others: its automatic anchors follow the new shape. */
internal fun CanvasCtx.vecRefreshAnchors(l: Layer, idx: Int, strokes0: List<VectorStroke>): List<VectorStroke> {
    val (strokes, joinedIds) = VectorMerge.joinLinkedEnds(strokes0) // branches whose in-between part was erased become one line again
    if (!ed.vecAutoAnchor) return strokes
    // Only lines that really changed (a new line, or an old line whose end moved because another line was joined to it) are renumbered. Lines that merely cross or touch
    // another one only got a shared vertex: their numbers are not touched. Every open line keeps an anchor on each of its two end points.
    val before = l.cels.getOrNull(idx)?.vectorStrokes() ?: emptyList()
    val old = before.associateBy { it.id }
    val ids = strokes.filter { s ->
        val o = old[s.id]
        o == null || o.isClosed != s.isClosed || o.points.size < 2 || s.points.size < 2 ||
            o.points.first().x != s.points.first().x || o.points.first().y != s.points.first().y ||
            o.points.last().x != s.points.last().x || o.points.last().y != s.points.last().y
    }.map { it.id }.toSet() + joinedIds
    val avoid = AutoAnchors.neighbourNumbers(l, idx, ed)
    val refs = AutoAnchors.referenceLines(l, idx, ed.vecGhostNext, ed)
    // a ghost line that an erased / deleted line was following is free again: the line that took its place follows it now
    return AutoAnchors.reclaimFreed(before, VectorJunctions.normalize(AutoAnchors.ensureEnds(AutoAnchors.refresh(strokes, avoid, ed.vecTipSens, ids, refs), avoid, ids)), refs, ed.vecTipSens)
}

/** A stroke that is not merged keeps the anchors it has and gets the missing ones on its two end points. */
internal fun CanvasCtx.vecWithEnds(l: Layer, stroke: VectorStroke): VectorStroke {
    if (!ed.vecAutoAnchor) return stroke
    val idx = l.indexAt(cut.time)
    val cel = l.cels.getOrNull(idx)
    return AutoAnchors.withEnds(stroke, AutoAnchors.usedNumbers(cel?.vectorStrokes() ?: emptyList()) + (if (cel != null) AutoAnchors.neighbourNumbers(l, idx, ed) else emptySet()))
}

/** Line / circle / ellipse: pressure goes through the selected brush's size and opacity curves. */
/**
 * A circle / ellipse gets an anchor on each of its four apexes (the points where the curve is farthest along its two axes), numbered with the next free numbers; the plain
 * automatic numbering of a ring would give it only two. [at] = indices of the apexes in [stroke]'s points.
 */
internal fun CanvasCtx.vecApexAnchors(l: Layer, stroke: VectorStroke, at: List<Int>): VectorStroke {
    if (at.size != 4 || at.any { it !in stroke.points.indices }) return stroke
    val idx = l.indexAt(cut.time)
    val cel = l.cels.getOrNull(idx)
    val blocked = AutoAnchors.usedNumbers(cel?.vectorStrokes() ?: emptyList()) + (if (cel != null) AutoAnchors.neighbourNumbers(l, idx, ed) else emptySet())
    val nums = (1..ANCHOR_MAX).filter { it !in blocked }.take(4)
    if (nums.size < 4) return stroke
    val pts = stroke.points.mapIndexed { i, p ->
        val k = at.indexOf(i)
        if (k >= 0) p.copy(anchor = nums[k], auto = true, endpoint = false, endpointAliases = emptyList())
        else p.copy(anchor = 0, auto = false, endpoint = false, endpointAliases = emptyList())
    }
    return stroke.copy(points = pts)
}

/**
 * A circle / ellipse drawn while a ghost line is shown takes the ghost's anchor numbers (so it counts as claimed, like any traced line). [apexAt] = indices of the four apexes in
 * [stroke]'s points, in ring order starting at the drag start. The ghost's anchored points are matched to the apexes after centring both (the ring may be drawn elsewhere on
 * the canvas): with four numbers the rotation / direction of least total distance, otherwise greedily by distance. Apexes left without a number get the next free ones.
 * Null when the ghost has no numbers or one of them is already used in this keyframe (an earlier line claimed it).
 */
internal fun CanvasCtx.vecApexFromGhost(l: Layer, stroke: VectorStroke, apexAt: List<Int>, ghost: VectorStroke): VectorStroke? {
    if (apexAt.size != 4 || apexAt.any { it !in stroke.points.indices }) return null
    val idx = l.indexAt(cut.time)
    val cel = l.cels.getOrNull(idx)
    val used = AutoAnchors.usedNumbers(cel?.vectorStrokes() ?: emptyList())
    val gp = ghost.points.filter { it.anchor > 0 }
    if (gp.isEmpty() || gp.any { it.anchor in used }) return null
    val a = apexAt.map { stroke.points[it] }
    val ax = a.map { it.x }.average().toFloat(); val ay = a.map { it.y }.average().toFloat()
    val gx = gp.map { it.x }.average().toFloat(); val gy = gp.map { it.y }.average().toFloat()
    fun dist(i: Int, j: Int): Float = hypot((a[i].x - ax) - (gp[j].x - gx), (a[i].y - ay) - (gp[j].y - gy))
    val nums = IntArray(4)
    if (gp.size == 4) {
        var best = Float.MAX_VALUE; var bs = 0; var bd = 1
        for (dir in intArrayOf(1, -1)) for (s in 0 until 4) {
            var sum = 0f
            for (k in 0 until 4) sum += dist(k, ((s + dir * k) % 4 + 4) % 4)
            if (sum < best) { best = sum; bs = s; bd = dir }
        }
        for (k in 0 until 4) nums[k] = gp[((bs + bd * k) % 4 + 4) % 4].anchor
    } else {
        val takenG = BooleanArray(gp.size)
        val pairs = ArrayList<Triple<Float, Int, Int>>()
        for (i in 0 until 4) for (j in gp.indices) pairs.add(Triple(dist(i, j), i, j))
        for ((_, i, j) in pairs.sortedBy { it.first }) if (nums[i] == 0 && !takenG[j]) { nums[i] = gp[j].anchor; takenG[j] = true }
    }
    val blocked = used + (if (cel != null) AutoAnchors.neighbourNumbers(l, idx, ed) else emptySet())
    val fresh = (1..ANCHOR_MAX).filter { it !in blocked && it !in nums }.iterator()
    for (k in 0 until 4) if (nums[k] == 0) { if (!fresh.hasNext()) return null; nums[k] = fresh.next() }
    val pts = stroke.points.mapIndexed { i, p ->
        val k = apexAt.indexOf(i)
        if (k >= 0) p.copy(anchor = nums[k], auto = true, endpoint = false, endpointAliases = emptyList())
        else p.copy(anchor = 0, auto = false, endpoint = false, endpointAliases = emptyList())
    }
    return stroke.copy(points = pts)
}

internal fun CanvasCtx.commitShape(pts: List<Offset>, pAvg: Float, apexes: Boolean = false) {
    val l = cut.drawLayer?.takeIf { !it.locked && it.visible } ?: return
    val br = ed.brushes[ed.brushIdx]
    val w = curveEval(br.sizeCurve, pAvg).coerceAtLeast(0.03f); val a = curveEval(br.opacityCurve, pAvg).coerceIn(0f, 1f)
    if (l.vector) { // vector layer: the shape becomes an editable vector stroke (closed when it ends where it began)
        if (pts.size < 2) return
        var vp = pts.map { VectorPoint(it.x, it.y, w.coerceIn(0.1f, 1f)) }
        val closed = vp.size > 3 && hypot(vp.first().x - vp.last().x, vp.first().y - vp.last().y) < 1e-3f
        if (closed) vp = vp.dropLast(1)
        val src = if (closed) vp + vp.first() else vp
        val quarter = if (apexes && closed && vp.size >= 8 && vp.size % 4 == 0) vp.size / 4 else 0 // circle / ellipse: the samples on the four apexes must survive the fit
        var simple = if (quarter > 0) VectorSimplify.fitIndices(src, 0.35f, 0f, setOf(0, quarter, 2 * quarter, 3 * quarter, src.size - 1)).map { src[it] } else VectorSimplify.fit(src, 0.35f)
        if (closed) simple = simple.dropLast(1)
        var shape = vecAnchorNew(l, VectorStroke(newStrokeId(), simple, ed.color.toArgb() or (0xFF shl 24), br.size, br.id.toString(), closed, a.coerceIn(0.05f, 1f), br.aa).withBrush(br), deferFresh = ed.vecMerge && !closed)
        val shapeDeferred = anchorDeferred[0]
        if (quarter > 0 && ed.vecAutoAnchor && !anchorGhostTrace[0] && shape.points.size == simple.size) {
            val apexAt = listOf(0, quarter, 2 * quarter, 3 * quarter).map { k -> simple.indexOfFirst { it === src[k] } }
            val gh = anchorGhostRef[0] // the ghost line that was shown when the ring was drawn (set by vecAnchorNew even when nothing could be inherited)
            val fromGhost = if (gh != null) vecApexFromGhost(l, shape, apexAt, gh.first) else null
            if (fromGhost != null) { shape = fromGhost; anchorGhostTrace[0] = true; ed.vecGhostPin = gh!!.first.id; ed.vecGhostPinKey = gh.second } // claimed: the ghost line turns yellow-orange like any traced line
            else shape = vecApexAnchors(l, shape, apexAt)
        }
        if (ed.vecMerge && !closed) { // Line / shapes tool with Merge on: an end that touches another line joins it (same rules and sharp joins as the Brush tool)
            val idx = l.indexAt(cut.time)
            val cel = l.cels.getOrNull(idx)
            if (cel != null) {
                val merged = VectorMerge.attach(cel.vectorStrokes(), shape, max(ed.vecMergeRadius / vecZoom(), br.size * 0.5f), ed.vecMergeSharp)
                if (merged != null) { replaceVectorCel(cut, l, idx, vecRefreshAnchors(l, idx, vecFreshAfterMerge(l, merged, shape.id, shape.isClosed))); return }
            }
        }
        shape = when { anchorGhostTrace[0] -> shape; shapeDeferred -> vecFreshAnchors(l, shape); else -> vecWithEnds(l, shape) } // a ghost trace keeps its reference correspondence even when it remains a separate stroke
        commitOp(l, shape.toInk())
        return
    }
    val p = FloatArray(pts.size * 4)
    pts.forEachIndexed { i, o -> p[i * 4] = o.x; p[i * 4 + 1] = o.y; p[i * 4 + 2] = w; p[i * 4 + 3] = a }
    commitOp(l, Ink(p, ed.color.toArgb(), br, 0, paintClip(), null, null, newInkSeed(br)))
}

internal fun CanvasCtx.minorFrom(e: Ell, d: Offset): Ell { val rel = d - e.c; return e.copy(ry = max(2f, abs(-sin(e.a) * rel.x + cos(e.a) * rel.y))) }

internal fun CanvasCtx.selOpOf(ev: MotionEvent): Int {
    val m = ev.metaState
    return when {
        m and android.view.KeyEvent.META_SHIFT_ON != 0 -> 1
        m and (android.view.KeyEvent.META_ALT_ON or android.view.KeyEvent.META_CTRL_ON) != 0 -> 2
        else -> ed.selOp
    }
}

/** A rectangle / lasso / point-based / wand selection is finished: replace, add or erase, then (rectangle, lasso, point) follow the strokes and auto fill. */
internal fun CanvasCtx.finishSelection(raw: Sel, op: Int, refine: Boolean) {
    val old = ed.sel
    val quick = combineSel(old, raw, op, cut)
    ed.sel = quick
    if (quick == null) return
    val strokes = if (refine && ed.selSmart) cut.drawLayer?.celAt(cut.time)?.strokes?.takeIf { it.isNotEmpty() } else null
    val set = strokes?.let { TileCache.getForDraw(it) }
    if (set != null) {
        Thread({
            val refined = runCatching { strokeAwareSel(raw, set) }.getOrDefault(raw)
            val fin = if (refined === raw) quick else combineSel(old, refined, op, cut)
            mainHandler.post {
                if (ed.sel === quick && ed.xform == null) { ed.sel = fin; if (fin != null && ed.selAutoFill) fillSelectionNow(ed, cut) }
            }
        }, "selection-refine").also { it.isDaemon = true; it.priority = Thread.MIN_PRIORITY }.start()
    } else if (ed.selAutoFill) fillSelectionNow(ed, cut)
}

// ----- Warp / Puppet Warp of the selection transform -----
internal fun CanvasCtx.toPre(x: Xform, d: Offset): Offset { val inv = Matrix(); return if (x.mat.invert(inv)) inv.mapOf(d) else d }

internal fun CanvasCtx.preToScr(x: Xform, p: Offset): Offset = toScr(x.mat.mapOf(p))

internal fun CanvasCtx.wpDown(x: Xform, ev: MotionEvent, d: Offset) {
    st.kind = 13; st.wpNode = -1; st.wpPin = null; st.wpNew = false; st.wpStart = null
    val sp = Offset(ev.x, ev.y); val pre = toPre(x, d)
    val m = x.mesh ?: return
    if (x.mode == 1) {
        var best = -1; var bd = 36f
        for (j in 0..m.rows) for (i in 0..m.cols) {
            val o = m.idx(i, j)
            val dd = (preToScr(x, Offset(m.verts[o], m.verts[o + 1])) - sp).getDistance()
            if (dd < bd) { bd = dd; best = j * (m.cols + 1) + i }
        }
        if (best >= 0) { st.wpNode = best; st.wpStart = m.copy(); st.wpD0 = pre }
    } else {
        var hit: Pin? = null; var bd = 36f
        for (p in x.pins) { val dd = (preToScr(x, Offset(p.qx, p.qy)) - sp).getDistance(); if (dd < bd) { bd = dd; hit = p } }
        if (hit == null) {
            // a new pin sits on the nearest mesh point: its rest position is that point of the untouched mesh
            val base = x.puppetBase ?: return
            var bi = 0; var bdist = Float.MAX_VALUE
            for (k in 0 until (m.verts.size / 2)) {
                val dx = m.verts[k * 2] - pre.x; val dy = m.verts[k * 2 + 1] - pre.y
                val dd = dx * dx + dy * dy
                if (dd < bdist) { bdist = dd; bi = k }
            }
            hit = Pin(base.verts[bi * 2], base.verts[bi * 2 + 1], m.verts[bi * 2], m.verts[bi * 2 + 1], x.pinRadius)
            x.pins.add(hit); st.wpNew = true; x.applyPins()
        }
        x.pinSel = x.pins.indexOf(hit) // the touched pin is the selected one: the Radius control works on it
        st.wpPin = hit; st.wpD0 = pre; st.wpQ0 = Offset(hit.qx, hit.qy)
    }
}

internal fun CanvasCtx.wpMove(d: Offset) {
    val x = ed.xform ?: return
    val pre = toPre(x, d)
    if (x.mode == 1) {
        val ni = st.wpNode; val s0 = st.wpStart ?: return
        if (ni < 0) return
        val c1 = s0.cols + 1; val delta = pre - st.wpD0
        x.mesh = nudgedMesh(s0, ni % c1, ni / c1, delta.x, delta.y, x.strength); x.rev++
    } else st.wpPin?.let { p -> val q = st.wpQ0 + (pre - st.wpD0); p.qx = q.x; p.qy = q.y; x.applyPins() }
}

internal fun CanvasCtx.wpUp() {
    val x = ed.xform ?: return
    if (x.mode == 2 && !st.wpNew && !st.moved) st.wpPin?.let { x.pins.remove(it); x.pinSel = -1; x.applyPins() } // tapping an existing pin removes it
    st.wpPin = null; st.wpStart = null
}

internal fun CanvasCtx.recompute() {
    val lv = st.lvl ?: return; val mask = st.mask ?: return; val ws = st.work ?: return
    val w = st.ww; val h = st.wh; val n = w * h
    val userGap = st.gapNow.coerceIn(0, MAX_GAP_FILL)
    val auto = st.tl == 3 && ed.fillAuto && !st.gapEdited
    val level = tolToLevel(WAND_FILL_TOL) // fixed colour tolerance; the horizontal drag only sets the gap fill
    // This exact mask is previewed and committed. Fill looks for the gap that keeps the fill inside the outline by itself (once per tap).
    val used = if (auto && st.autoGap < 0) smartFlood(lv, w, h, st.sx, st.sy, level, userGap, true, mask, ws).also { st.autoGap = it }
    else smartFlood(lv, w, h, st.sx, st.sy, level, if (auto) st.autoGap else userGap, false, mask, ws)
    if (st.grow != 0) {
        morph(mask, ws.region, w, h, st.grow)
        System.arraycopy(ws.region, 0, mask, 0, n)
    }
    val buf = ws.queue
    val bmp = st.bmp ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { st.bmp = it }
    for (i in 0 until n) buf[i] = if (mask[i]) 0x553B82F6 else 0
    bmp.setPixels(buf, 0, w, 0, 0, w, h)
    liveOn = true; thr = used
}

/** Scrubbed past the last frame: the next stroke creates a new frame with the previous frame's timing. */
internal fun CanvasCtx.materialize(l: Layer) {
    if (!ed.newFrameArmed || l.kind != 0) return
    ed.newFrameArmed = false
    cut.record { val last = l.cels.lastOrNull(); l.cels.add(Cel(last?.dur ?: 1)); cut.time = l.startOf(l.cels.size - 1) }
}

internal fun CanvasCtx.pDown(ev: MotionEvent, d: Offset, p: Persp) {
    val z = fit * ed.vScale
    st.kind = 10; st.drag = 0; st.vi = -1; st.snap = cut.snap()
    if (ed.vpSel in p.vps.indices) {
        val tp = toScr(p.pos(p.vps[ed.vpSel])) + Offset(40f, -40f)
        if ((Offset(ev.x, ev.y) - tp).getDistance() < 28f) { cut.record { p.vps.removeAt(ed.vpSel) }; ed.vpSel = -1; st.kind = 0; return }
    }
    val vi = p.vps.indexOfFirst { (p.pos(it) - d).getDistance() * z < 26f }
    if (vi >= 0) { st.vi = vi; activePerspectiveGuide = p.vps[vi].kind; return }
    val hDistance = p.distanceToGuide(0, d); val vDistance = p.distanceToGuide(1, d)
    val kind = if (hDistance <= vDistance && hDistance * z < 24f) 0 else if (vDistance * z < 24f) 1 else -1
    if (kind >= 0) {
        activePerspectiveGuide = kind
        st.drag = kind + 1; st.guideOrigin0 = p.origin; st.guideDown0 = d
        st.guideRotation0 = p.guide(kind).rotation; st.guidePivot0 = p.pivot(kind, ed.vpSel)
        st.guideVpPositions0 = p.vps.indices.filter { p.vps[it].kind == kind }.map { it to p.pos(p.vps[it]) }
        val q = d - st.guidePivot0; st.guideDownAngle = atan2(q.y, q.x) * 180f / PI.toFloat()
    }
}

internal fun CanvasCtx.screenDeltaToDoc(dx: Float, dy: Float): Offset {
    val q = rot(Offset(dx, dy), -ed.vRot)
    return Offset(q.x * sgx, q.y * sgy) / (fit * ed.vScale).coerceAtLeast(0.0001f)
}
