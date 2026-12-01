@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.example.inbetween

import android.graphics.Matrix
import android.graphics.RectF
import android.view.MotionEvent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.sp
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

// Vector layers: selection, Transform / Warp, guide joints and the interpolation preview

/** Document-space box of the selected vector points (all layers of the scope), or null. */
internal fun CanvasCtx.vecSelBox(): List<Offset>? {
    val sc = vecScope(cut, ed.refAll) ?: return null
    if (!sc.sameCels(ed.vecSelCels) || ed.vecSel.isEmpty()) return null
    val b = VectorEdit.selectionBounds(sc.strokes, ed.vecSel) ?: return null
    return rectBox(RectF(b[0] - 4f, b[1] - 4f, b[2] + 4f, b[3] + 4f))
}

// Local function of DrawingCanvas: it must be declared BEFORE vecSelect, which calls it (Kotlin local functions cannot be used above their declaration).
/** [sel] plus the whole lines linked (by junctions, through the whole tree) to its wholly selected lines, per cel of the scope. */
internal fun CanvasCtx.vecExpandLinked(sc: VecScope, sel: Set<Long>): Set<Long> {
    var out = sel
    for (c in sc.cels.indices) {
        val lk = sc.localKeys(sel, c)
        if (lk.isEmpty()) continue
        val ex = VectorJunctions.expandSelection(sc.perCel[c], lk)
        if (ex.size != lk.size) out = out + ex.map { vecKey(vecKeyStroke(it) + sc.offsets[c], vecKeyPoint(it)) }
    }
    return out
}

internal fun CanvasCtx.vecSelect(picked: Set<Long>, op: Int) {
    var s = when (op) { 1 -> ed.vecSel + picked; 2 -> ed.vecSel - picked; else -> picked }
    if (op != 2) vecEnsureScope()?.let { sc -> s = vecExpandLinked(sc, s) } // a selected line brings the lines linked to it by junctions
    ed.vecSel = s
}

/** Selection tool on vector layers: handle drag of the selection box, else start a selection (rectangle / lasso / polygon / wand = whole stroke). */
internal fun CanvasCtx.vecSelectDown(l: Layer, ev: MotionEvent, d: Offset) {
    val sc = vecEnsureScope() ?: return
    val op = selOpOf(ev)
    val box = vecSelBox()
    if (box != null && op == 0) {
        val h = hitHandle(box.map { toScr(it) }, Offset(ev.x, ev.y), 26f, 86f)
        if (h != H_NONE) {
            st.kind = 18; vecXfHandle = h; vecXfBox = box; vecXfD0 = d
            vecOrig = sc.strokes; vecSc = sc; vecLives = null; vecBefore = null
            return
        }
    }
    st.selOp = op
    if (ed.selWand) { st.kind = 19; return }
    when (ed.selMode) {
        0, 1 -> { st.kind = 20; preSel = listOf(d) }
        else -> st.kind = 21
    }
}

internal fun CanvasCtx.vecXfMove(d: Offset) {
    val orig = vecOrig ?: return
    val sc = vecSc ?: return
    if (!st.farScr) return
    if (vecLives == null && !vecBeginLive(sc)) return
    val op = gizmoOp(vecXfHandle, vecXfBox, vecXfD0, d, ed.xfLock)
    val xm = op.m
    if (vecXfHandle == H_ROT && ed.rotationSnap) { // rotation magnet: absolute 30-degree steps, like the other transforms
        val values = FloatArray(9); xm.getValues(values)
        val angle = Math.toDegrees(atan2(values[Matrix.MSKEW_Y], values[Matrix.MSCALE_X]).toDouble()).toFloat()
        val center = (vecXfBox[0] + vecXfBox[2]) / 2f
        xm.postRotate((angle / 30f).roundToInt() * 30f - angle, center.x, center.y)
    }
    val sel = ed.vecSel; val lock = ed.vecLockWeight
    vecThrottled { vecApplyAll(sc, VectorEdit.transform(orig, sel, xm, lock)) }
}

internal fun CanvasCtx.vecXfUp() {
    vecFinishLive()
    val before = vecBefore
    if (vecLives != null && before != null) cut.pushStruct(before)
    vecXfHandle = H_NONE; vecOrig = null; vecLives = null; vecBefore = null; vecSc = null
}

internal fun CanvasCtx.vecSelectUp(l: Layer, ev: MotionEvent, d: Offset) {
    val sc = vecEnsureScope() ?: return
    val strokes = sc.strokes
    val op = st.selOp
    when (st.kind) {
        19 -> { // wand: the stroke under the pen; a tap on nothing clears
            val hit = VectorEdit.strokeAt(strokes, d.x, d.y, 18f / vecZoom())
            if (hit.isEmpty() && op == 0) ed.vecSel = emptySet() else vecSelect(hit, op)
        }
        20 -> {
            if (st.moved && preSel.size >= 3) vecSelect(VectorEdit.strokesTouching(strokes, preSel), op)
            else if (op == 0) ed.vecSel = emptySet()
            preSel = emptyList()
        }
        21 -> {
            val first = poly.firstOrNull()
            if (first != null && poly.size >= 3 && (d - first).getDistance() * vecZoom() < 28f) {
                vecSelect(VectorEdit.strokesTouching(strokes, poly.toList()), op); poly.clear()
            } else poly.add(d)
        }
    }
}

/** The point of [strokes] nearest to [d] within [reach], as a joint spot. [arcs] (one array per stroke, see [Warped]) gives the arc position each point has on the line it was warped from; without it the position along the drawn line is used. */
internal fun CanvasCtx.nearestGuideJointPoint(strokes: List<VectorStroke>, d: Offset, reach: Float, arcs: List<FloatArray?>? = null): VectorGuideJoint? {
    var best: VectorGuideJoint? = null
    var bestD = reach
    for ((si, stroke) in strokes.withIndex()) {
        if (stroke.points.size < 2) continue
        val arc = arcs?.getOrNull(si)?.takeIf { it.size == stroke.points.size }
        val lengths = FloatArray(stroke.points.size)
        for (i in 1 until stroke.points.size) lengths[i] = lengths[i - 1] + hypot(stroke.points[i].x - stroke.points[i - 1].x, stroke.points[i].y - stroke.points[i - 1].y)
        val count = if (stroke.isClosed && stroke.points.size > 2) stroke.points.size else stroke.points.size - 1
        val closing = if (count == stroke.points.size) hypot(stroke.points.last().x - stroke.points.first().x, stroke.points.last().y - stroke.points.first().y) else 0f
        val total = (lengths.last() + closing).coerceAtLeast(1e-5f)
        for (i in 0 until count) {
            val a = stroke.points[i]; val b = stroke.points[(i + 1) % stroke.points.size]
            val vx = b.x - a.x; val vy = b.y - a.y
            val den = (vx * vx + vy * vy).coerceAtLeast(1e-6f)
            val f = (((d.x - a.x) * vx + (d.y - a.y) * vy) / den).coerceIn(0f, 1f)
            val x = a.x + vx * f; val y = a.y + vy * f
            val dist = hypot(d.x - x, d.y - y)
            if (dist < bestD) {
                bestD = dist
                val along = lengths[i] + hypot(vx, vy) * f
                val u = if (arc != null) arc[i] + ((if (i + 1 < arc.size) arc[i + 1] else 1f) - arc[i]) * f else along / total
                best = VectorGuideJoint(stroke.id, u.coerceIn(0f, 1f), x, y)
            }
        }
    }
    return best
}

/** Selection tool, Displace on: tap a selected line to put a joint on it (or take hold of an existing joint), then drag it; the selection warps like an interpolation with guide joints. */
internal fun CanvasCtx.vecDisplaceDown(l: Layer, d: Offset) {
    val sc = vecScope(cut, ed.refAll) ?: return
    if (ed.vecSel.isEmpty() || !sc.sameCels(ed.vecSelCels)) { android.widget.Toast.makeText(vecCtx, "Displace: select lines or points first, then tap a selected line", android.widget.Toast.LENGTH_SHORT).show(); return }
    val reach = 24f / vecZoom()
    val joints = ed.vecDisplaceJoints
    val near = joints.indices.minByOrNull { hypot(joints[it].x - d.x, joints[it].y - d.y) }
    if (near != null && hypot(joints[near].x - d.x, joints[near].y - d.y) <= reach) { vecDispTapDel = if (near == ed.vecDisplaceSelected) near else -1; vecJointDragged = false; ed.vecDisplaceSelected = near; st.kind = 28; return }
    // Once joints warp the selection, the new joint goes on the PREVIEW (the orange line), not on the line it comes from; the preview's arc positions say where on the original line it belongs
    val shown = vecDisplaceRef[0]
    val picked = ed.vecSel.map { vecKeyStroke(it) }.toSet().sorted().mapNotNull { sc.strokes.getOrNull(it) }
    val hit = (if (joints.isNotEmpty() && !shown.isNullOrEmpty()) nearestGuideJointPoint(shown.map { it.stroke }, d, reach, shown.map { it.arcs }) else nearestGuideJointPoint(picked, d, reach)) ?: return
    ed.vecDisplaceJoints = joints + hit
    ed.vecDisplaceSelected = ed.vecDisplaceJoints.lastIndex
    vecDispTapDel = -1; vecJointDragged = false
    st.kind = 28
}

/** The interpolation as it is before any guide joint moves it (Fixed offset, smoothness and per-line positions applied, no manual transform): what a relative joint is measured from. */
internal fun CanvasCtx.vecJointBaseStrokes(source: Cel, target: Cel, cfg: InterpolationConfig, mode: InterpolationMode, chosen: Set<Int>?): List<VectorStroke> {
    val p = ed.inbetweenPlace()
    val basePlace = p?.let { InbetweenPlace(it.fixed, Aff.ID, emptyMap(), it.lockWeight, it.smoothAll, it.smoothLines, it.tLines, fixedAt = it.fixedAt, fixedAtLines = it.fixedAtLines, cornerRad = it.cornerRad, adapt = it.adapt) }
    return VectorInterpolation.interpolateConfigured(source.vectorStrokes(), target.vectorStrokes(), cfg.copy(mode = mode, guideJoints = emptyList()), ed.vecDragT, chosen, false, basePlace)
}

/** Where the unmoved line [base] is at the arc position of joint [g]. */
internal fun CanvasCtx.vecJointBaseAt(base: List<VectorStroke>?, g: VectorGuideJoint): Offset? {
    val s = base?.firstOrNull { it.id == g.strokeId } ?: return null
    return polylinePointAt(s.points, s.isClosed, g.u)
}

/** The spot of joint [g] in the preview's own space (before its manual transform). */
internal fun CanvasCtx.vecJointSpot(base: List<VectorStroke>?, g: VectorGuideJoint): Offset =
    if (g.rel) vecJointBaseAt(base, g)?.let { Offset(it.x + g.x, it.y + g.y) } ?: Offset(g.x, g.y) else Offset(g.x, g.y)

/** Select on: a tap picks the preview line under the pen, a dragged rectangle picks every line it touches; Add / Erase (Shift / Alt keys) work as in the selection tool. A tap on nothing clears. */
internal fun CanvasCtx.vecPreSelectUp(ev: MotionEvent, d: Offset) {
    val prev = vecPreviewRef[0] ?: emptyList()
    val ids: Set<String> = if (st.moved && preSel.size >= 3) VectorEdit.strokesTouching(prev, preSel).mapNotNull { prev.getOrNull(vecKeyStroke(it))?.id }.toSet()
        else nearestGuideJointPoint(prev, d, 24f / vecZoom())?.strokeId?.let { setOf(it) } ?: emptySet()
    ed.vecPreSel = when (selOpOf(ev)) { 1 -> ed.vecPreSel + ids; 2 -> ed.vecPreSel - ids; else -> ids }
    preSel = emptyList()
}

internal fun CanvasCtx.guideSourceFor(layer: Layer): Pair<Cel, Cel>? {
    if (vecUsesRefs(layer, ed, cut.time)) return vecDragRefs(layer, ed, cut.time)?.let { it.a to it.b } // reference frames picked: they are the ends (the current frame needs no selection)
    val i = layer.indexAt(cut.time)
    if (i < 1 || i >= layer.cels.size) return null
    return layer.cels[i - 1] to layer.cels[i]
}

// ----- Transform / Warp / Puppet Warp of vector lines (Selection tool): the vector counterpart of the raster transform -----
internal fun CanvasCtx.vToPre(x: VecXform, d: Offset): Offset { val inv = Matrix(); return if (x.mat.invert(inv)) inv.mapOf(d) else d }

internal fun CanvasCtx.vPreToScr(x: VecXform, p: Offset): Offset = toScr(x.mat.mapOf(p))

internal fun CanvasCtx.vecXfBeginNow() {
    if (ed.vecXf != null) return
    if (ed.vecMode == 3) { // the interpolation preview (the picked lines, else all of it)
        val prev = vecPreviewRef[0] ?: return
        val picked = ed.vecPreSel.filter { id -> prev.any { it.id == id } }.toSet()
        val keys = HashSet<Long>()
        for ((si, s0) in prev.withIndex()) if (picked.isEmpty() || s0.id in picked) for (pi in s0.points.indices) keys.add(vecKey(si, pi))
        val b = VectorEdit.selectionBounds(prev, keys) ?: return
        vecXfPrev = prev; vecXfOrig = null; vecXfSc = null
        ed.vecXf = VecXform(RectF(b[0] - 4f, b[1] - 4f, b[2] + 4f, b[3] + 4f), keys, picked)
    } else { // the selected lines / points of the layer(s)
        val sc = vecEnsureScope() ?: return
        val sel = ed.vecSel
        if (sel.isEmpty() || !sc.sameCels(ed.vecSelCels)) return
        val b = VectorEdit.selectionBounds(sc.strokes, sel) ?: return
        vecXfSc = sc; vecXfOrig = sc.strokes; vecXfPrev = null
        ed.vecXf = VecXform(RectF(b[0] - 4f, b[1] - 4f, b[2] + 4f, b[3] + 4f), sel, null)
    }
    vecXfCtx[0] = cut.time; vecXfCtx[1] = cut.layerId
}

/** Real lines: shows the session's result in the layer while it runs (the first change swaps in live cels, as a handle drag does). The preview is drawn from the session instead. */
internal fun CanvasCtx.vecXfRefresh() {
    val vx = ed.vecXf ?: return
    if (vx.onPreview) return
    val sc = vecXfSc ?: return; val orig = vecXfOrig ?: return
    if (vecLives == null) { if (vx.isIdentity) return; if (!vecBeginLive(sc)) return }
    vecApplyAll(sc, vecDeform(orig, vx.sel, vx.frozen(), ed.vecLockWeight, true)) // thinned as it is applied: what is seen while pinning / warping is what Apply keeps
}

internal fun CanvasCtx.vecXfEnd() { ed.vecXf = null; vecXfOrig = null; vecXfSc = null; vecXfPrev = null; vecLives = null; vecBefore = null }

internal fun CanvasCtx.vecXfCancelNow() {
    val vx = ed.vecXf ?: return
    val sc = vecXfSc; val orig = vecXfOrig
    if (!vx.onPreview && vecLives != null && sc != null && orig != null) { vecApplyAll(sc, orig); vecFinishLive() }
    vecXfEnd()
}

internal fun CanvasCtx.vecXfApplyNow() {
    val vx = ed.vecXf ?: return
    val d = vx.frozen()
    if (d.isIdentity) { vecXfCancelNow(); return }
    if (vx.onPreview) {
        // the step joins the preview's placement; the in-between is made with it (and it is undone with Reset on the bar)
        val ids = vx.ids?.takeIf { it.isNotEmpty() }
        val prev = vecXfPrev
        val gridMesh = vx.mesh
        if (gridMesh != null && prev != null) {
            // a warp stays on its lines: record how far each line's points were pushed (along the line), then the box handles' matrix as a separate step
            val meshOnly = VecDeform(vx.rect, gridMesh.copy(), Aff.ID)
            val offs = HashMap<String, LineOffsets>()
            if (!meshOnly.isIdentity) for ((si, s0) in prev.withIndex()) if (s0.points.indices.any { vecKey(si, it) in vx.sel }) offs[s0.id] = lineOffsets(s0, meshOnly)
            var steps = ed.vecPlaceSteps
            if (offs.isNotEmpty()) steps = steps + PreviewWarp(offs.keys.toSet(), null, ed.vecLockWeight, offs)
            if (!vx.mat.isIdentity) steps = steps + PreviewWarp(ids, VecDeform(vx.rect, null, Aff.of(vx.mat)), ed.vecLockWeight)
            ed.vecPlaceSteps = steps
        } else ed.vecPlaceSteps = ed.vecPlaceSteps + PreviewWarp(ids, d, ed.vecLockWeight)
        vecXfEnd(); return
    }
    val sc = vecXfSc; val orig = vecXfOrig
    if (sc == null || orig == null || (vecLives == null && !vecBeginLive(sc))) { vecXfCancelNow(); return }
    val edited = vecDeform(orig, vx.sel, d, ed.vecLockWeight, true) // thinned with the curve-aware fitter
    vecApplyAll(sc, edited)
    vecFinishLive()
    vecBefore?.let { cut.pushStruct(it) }
    val keep = HashSet<Long>() // a line that got another number of points stays selected as a whole
    for (si in vx.sel.map { vecKeyStroke(it) }.toSet()) {
        if (orig.getOrNull(si)?.points?.size == edited.getOrNull(si)?.points?.size) vx.sel.filterTo(keep) { vecKeyStroke(it) == si }
        else edited.getOrNull(si)?.points?.indices?.forEach { keep.add(vecKey(si, it)) }
    }
    ed.vecSel = keep
    vecXfEnd()
}

internal fun CanvasCtx.vwpDown(x: VecXform, ev: MotionEvent, d: Offset) {
    // kind 34: Warp / Puppet on vector lines (30 is Reshape on the preview; sharing it sent every warp drag to the Reshape brush)
    st.kind = 34; st.wpNode = -1; st.wpPin = null; st.wpNew = false; st.wpStart = null
    val sp = Offset(ev.x, ev.y); val pre = vToPre(x, d)
    val m = x.mesh ?: return
    if (x.mode == 1) {
        var best = -1; var bd = 36f
        for (j in 0..m.rows) for (i in 0..m.cols) {
            val o = m.idx(i, j)
            val dd = (vPreToScr(x, Offset(m.verts[o], m.verts[o + 1])) - sp).getDistance()
            if (dd < bd) { bd = dd; best = j * (m.cols + 1) + i }
        }
        if (best >= 0) { st.wpNode = best; st.wpStart = m.copy(); st.wpD0 = pre }
    } else {
        var hit: Pin? = null; var bd = 36f
        for (p in x.pins) { val dd = (vPreToScr(x, Offset(p.qx, p.qy)) - sp).getDistance(); if (dd < bd) { bd = dd; hit = p } }
        if (hit == null) { // a new pin sits on the nearest mesh point: its rest position is that point of the untouched mesh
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
        x.pinSel = x.pins.indexOf(hit)
        st.wpPin = hit; st.wpD0 = pre; st.wpQ0 = Offset(hit.qx, hit.qy)
    }
}

internal fun CanvasCtx.vwpMove(d: Offset) {
    val x = ed.vecXf ?: return
    val pre = vToPre(x, d)
    if (x.mode == 1) {
        val ni = st.wpNode; val s0 = st.wpStart ?: return
        if (ni < 0) return
        val c1 = s0.cols + 1; val delta = pre - st.wpD0
        x.mesh = nudgedMesh(s0, ni % c1, ni / c1, delta.x, delta.y, x.strength); x.rev++
    } else st.wpPin?.let { p -> val q = st.wpQ0 + (pre - st.wpD0); p.qx = q.x; p.qy = q.y; x.applyPins() }
}

internal fun CanvasCtx.vwpUp() {
    val x = ed.vecXf ?: return
    if (x.mode == 2 && !st.wpNew && !st.moved) st.wpPin?.let { x.pins.remove(it); x.pinSel = -1; x.applyPins() } // tapping an existing pin removes it
    st.wpPin = null; st.wpStart = null
}

/** Guide joints on the interpolation preview (Selection tool > Displace): tap a preview line to add a joint, tap a joint to select it, drag it to bend the line. */
internal fun CanvasCtx.vecJointDown(l: Layer, d: Offset) {
    val pair = guideSourceFor(l) ?: return
    val (source, target) = pair
    val cfg = source.vecCfg ?: InterpolationConfig()
    val mode = if (cfg.mode == InterpolationMode.NONE) InterpolationMode.SAME_STROKE else cfg.mode
    val chosen = if (vecUsesRefs(l, ed, cut.time)) vecSelectedLinesIn(ed, target)
        else vecSelectedLineIndices(cut, ed, target).takeIf { it.isNotEmpty() }
    val place = ed.inbetweenPlace()
    val preview = VectorInterpolation.interpolateConfigured(source.vectorStrokes(), target.vectorStrokes(), cfg.copy(mode = mode), ed.vecDragT, chosen, false, place)
    // Joints are stored in the preview's own space (before its manual transform), so they stay attached to their line when the preview is moved, scaled or rotated
    val base = vecJointBaseStrokes(source, target, cfg, mode, chosen)
    fun shownAt(g: VectorGuideJoint): Offset = vecJointSpot(base, g).let { (place?.total(g.strokeId) ?: Aff.ID).map(it.x, it.y) }
    val existing = cfg.guideJoints.indices.minByOrNull { i -> (shownAt(cfg.guideJoints[i]) - d).getDistance() }
    val hitIndex = existing?.takeIf { (shownAt(cfg.guideJoints[it]) - d).getDistance() <= 24f / vecZoom() }
    val hitShown = if (hitIndex != null) cfg.guideJoints[hitIndex] else nearestGuideJointPoint(preview, d, 24f / vecZoom())
    if (hitShown != null) {
        val toJoint = (place?.total(hitShown.strokeId) ?: Aff.ID).inverse() ?: Aff.ID
        vecJointInv = toJoint
        vecJointBaseRef[0] = base
        // a new joint is stored as an offset from the unmoved line at its arc position, so it follows the line when the interpolation or the preview moves
        val hit = if (hitIndex != null) hitShown else toJoint.map(hitShown.x, hitShown.y).let { back ->
            val b = vecJointBaseAt(base, hitShown)
            if (b != null) hitShown.copy(x = back.x - b.x, y = back.y - b.y, rel = true) else hitShown.copy(x = back.x, y = back.y)
        }
        vecBefore = cut.snap()
        vecGuideChanged = false
        vecJointDragged = false
        vecJointTapDel = if (hitIndex != null && hitIndex == ed.vecGuideSelected) hitIndex else -1 // second tap on the selected joint deletes it (when the pen lifts without dragging)
        if (hitIndex != null) ed.vecGuideSelected = hitIndex else {
            val next = cfg.copy(mode = mode, guideJoints = cfg.guideJoints + hit)
            source.vecCfg = next
            ed.vecGuideSelected = next.guideJoints.lastIndex
            vecGuideChanged = true
        }
        st.kind = 26
    }
}

/** The interpolation preview of [pl] at the dragged position. [joints] = false leaves the guide joints out and [place] = what to place it with (the unmoved line a relative joint is measured from). */
internal fun CanvasCtx.previewStrokes(pl: Layer, joints: Boolean, place: InbetweenPlace?): List<VectorStroke> {
    fun cfgOf(c: InterpolationConfig?, pm: InterpolationMode): InterpolationConfig = (c ?: InterpolationConfig()).copy(mode = pm).let { if (joints) it else it.copy(guideJoints = emptyList()) }
    return if (vecUsesRefs(pl, ed, cut.time)) { // reference frames picked (or a notch of the interpolation bar is engaged: its edge frames) (one or two, the current frame needs no selection): they are the ends, the result lands on the current frame
        val r = vecDragRefs(pl, ed, cut.time)
        if (r == null) emptyList<VectorStroke>() else {
            val pm = (r.a.vecCfg ?: InterpolationConfig()).mode.let { if (it == InterpolationMode.NONE) InterpolationMode.SAME_STROKE else it }
            val chosen = vecSelectedLinesIn(ed, r.b)
            val route = ed.series.previewRoute(ed, pl, cut.time, chosen) // transformed previews of the interpolation bar: interpolate through them
            if (route == null) VectorInterpolation.interpolateConfigured(r.a.vectorStrokes(), r.b.vectorStrokes(), cfgOf(r.a.vecCfg, pm), ed.vecDragT, chosen, false, place)
            else VectorInterpolation.interpolateConfigured(route.a, route.b, cfgOf(r.a.vecCfg, pm), route.uAt(ed.vecDragT), null, false, place?.let { ed.series.localPlace(it, route) })
        }
    } else {
        val pi = pl.indexAt(cut.time)
        if (pi < 1) emptyList<VectorStroke>() else {
            val pc = pl.cels[pi - 1]; val cc = pl.cels[pi]
            val pm = (pc.vecCfg ?: InterpolationConfig()).mode.let { if (it == InterpolationMode.NONE) InterpolationMode.SAME_STROKE else it }
            val chosen = vecSelectedLineIndices(cut, ed, cc).takeIf { it.isNotEmpty() } // only the selected lines when there is a selection
            val route = ed.series.previewRoute(ed, pl, cut.time, chosen) // scrubbing the interpolation bar: A -> transformed previews -> B
            if (route == null) VectorInterpolation.interpolateConfigured(pc.vectorStrokes(), cc.vectorStrokes(), cfgOf(pc.vecCfg, pm), ed.vecDragT, chosen, false, place)
            else VectorInterpolation.interpolateConfigured(route.a, route.b, cfgOf(pc.vecCfg, pm), route.uAt(ed.vecDragT), null, false, place?.let { ed.series.localPlace(it, route) })
        }
    }
}
