@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.example.inbetween

import android.view.MotionEvent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import kotlin.math.hypot
import kotlin.math.max

// Vector layers: drawing, live editing, brush, Reshape, anchors, erase and cut

// ---------- vector layers ----------
internal fun CanvasCtx.vecAdd(d: Offset, width: Float, force: Boolean = false) {
    val last = vecPts.lastOrNull()
    if (!force && last != null && hypot(d.x - last.x, d.y - last.y) < 1.5f / vecZoom()) return
    if (last != null) vecMergeLen[0] += hypot(d.x - last.x, d.y - last.y)
    vecPts.add(VectorPoint(d.x, d.y, width.coerceIn(0.03f, 1f)))
    if (ed.vecMerge) {
        val reach = max(ed.vecMergeRadius / vecZoom(), ed.brushes[ed.brushIdx].size * 0.5f)
        val hit = VectorMerge.snapTarget(vecMergeLines[0], d.x, d.y, reach)
        val first = vecPts.size == 1
        var hp = hit?.let { Offset(it[0], it[1]) }
        if (hp == null && !first && vecPts.size >= 4 && vecMergeLen[0] > 4f * reach) { // the end came back to its own start
            val s0 = vecPts.first()
            if (hypot(d.x - s0.x, d.y - s0.y) <= reach) hp = Offset(s0.x, s0.y)
        }
        if (first) vecMergeStart = hp else vecMergeEnd = hp
    }
    vecLive++ // the live stroke is drawn by the draw pass from vecPts (no per-point list copy)
}

/** One raw pen sample: through the selected brush's stabilizer, then pressure -> size curve (and start taper) -> a point. */
internal fun CanvasCtx.vecSample(x: Float, y: Float, pressure: Float, t: Long) {
    val vp = vecPen ?: return
    if (vp.raw == 0) vp.ps = pressure
    vp.raw++; vp.rx = x; vp.ry = y; vp.rp = pressure
    if (vp.stab.push(x, y, t)) vecAdd(Offset(vp.stab.ox, vp.stab.oy), vp.width(vp.stab.ox, vp.stab.oy, pressure))
}

internal fun CanvasCtx.vecFeed(ev: MotionEvent) {
    for (h in 0 until ev.historySize) { val q = toDoc(ev.getHistoricalX(h), ev.getHistoricalY(h)); vecSample(q.x, q.y, ev.getHistoricalPressure(h), ev.getHistoricalEventTime(h)) }
    val q = toDoc(ev.x, ev.y); vecSample(q.x, q.y, ev.pressure, ev.eventTime)
}

/** Finishes a drawn vector stroke: the stabilizer catches up to the pen, end taper, pressure-aware simplification, optional Merge, one undoable commit. */
internal fun CanvasCtx.vecCommitStroke(l: Layer) {
    val vp = vecPen
    if (vp != null && vp.raw > 0) {
        val b = vp.brush
        if (b.stabMethod == 5 && b.stab > 0) { var g = 0; while (g++ < 120 && vp.stab.settleStep(vp.rx, vp.ry)) vecAdd(Offset(vp.stab.ox, vp.stab.oy), vp.width(vp.stab.ox, vp.stab.oy, vp.rp)) } // the spring finishes its swing
        if (b.stabMethod != 0 && b.stab > 0 && hypot(vp.rx - vp.lx, vp.ry - vp.ly) > 0.5f) vecAdd(Offset(vp.rx, vp.ry), vp.width(vp.rx, vp.ry, vp.rp), force = true) // catch up to the pen
    }
    if (vecPts.isEmpty()) return
    val br = vp?.brush ?: ed.brushes[ed.brushIdx]
    val dense = vp?.taperEnd(vecPts.toList()) ?: vecPts.toList()
    val eps = (0.8f / vecZoom()).coerceIn(0.25f, 3f)
    val pts = VectorSimplify.fit(dense, eps, br.size)
    var stroke = vecAnchorNew(l, VectorStroke(newStrokeId(), pts, ed.color.toArgb() or (0xFF shl 24), br.size, br.id.toString(), false, br.opacity.coerceIn(0.05f, 1f), br.aa).withBrush(br), deferFresh = ed.vecMerge)
    val strokeDeferred = anchorDeferred[0]
    if (ed.vecMerge) {
        val idx = l.indexAt(cut.time)
        val cel = l.cels.getOrNull(idx)
        if (cel != null) {
            val merged = VectorMerge.attach(cel.vectorStrokes(), stroke, max(ed.vecMergeRadius / vecZoom(), br.size * 0.5f), ed.vecMergeSharp)
            if (merged != null) { replaceVectorCel(cut, l, idx, vecRefreshAnchors(l, idx, vecFreshAfterMerge(l, merged, stroke.id, stroke.isClosed))); return }
        }
    }
    stroke = when { anchorGhostTrace[0] -> stroke; strokeDeferred -> vecFreshAnchors(l, stroke); else -> vecWithEnds(l, stroke) } // a ghost trace keeps its reference correspondence even when it remains a separate stroke
    commitOp(l, stroke.toInk())
}

/** Puts [strokes] into the cel being edited (in place; the cel was swapped for a fresh one when the drag began) and refreshes its tiles. */
internal fun CanvasCtx.vecApplyLive(cel: Cel, strokes: List<VectorStroke>) {
    cel.strokes.clear(); cel.vecRev++
    strokes.forEach { cel.strokes.add(it.toInk()) }
    TileCache.invalidate(cel.strokes)
    TileCache.get(cel.strokes)
}

/** The current vector scope; drops the selection when the scope (layers / keyframes) is not the one it was made on. */
internal fun CanvasCtx.vecEnsureScope(): VecScope? {
    val sc = vecScope(cut, ed.refAll) ?: return null
    if (!sc.sameCels(ed.vecSelCels)) { ed.vecSel = emptySet(); ed.vecSelCels = sc.cels }
    return sc
}

/** First real movement of a drag: every cel of the scope is swapped for a fresh one (undo keeps the old ones) and edited in place from here on. */
internal fun CanvasCtx.vecBeginLive(sc: VecScope): Boolean {
    vecBefore = cut.snap()
    val lives = ArrayList<Cel>()
    for (i in sc.cels.indices) {
        val l = sc.layers[i]; val idx = l.cels.indexOfFirst { it === sc.cels[i] }
        if (idx < 0) return false
        swapVectorCel(l, sc.cels[i], sc.perCel[i], sameStrokes = true) // the same strokes, edited in place from here on: the tiles are copied
        lives.add(l.cels[idx])
    }
    cut.invalidateStructureCaches()
    vecLives = lives; ed.vecSelCels = lives
    vecLiveCels = lives.mapIndexed { i, c -> VecLiveCel(c, sc.perCel[i]) }
    return true
}

/** Applies an edit now, or (when the last one was applied less than 14 ms ago) keeps only the newest one for later: pen events arrive faster than frames. */
internal fun CanvasCtx.vecThrottled(edit: () -> Unit) {
    val now = android.os.SystemClock.uptimeMillis()
    if (now - vecLastApply < 14L) {
        vecPending = edit
        // the skipped edit is applied a frame later even when the pen stops (it used to wait for the next pen event or the release, so the points and lines stayed behind)
        vecFlushHandler.removeCallbacksAndMessages(null)
        vecFlushHandler.postDelayed({ vecPending?.let { p -> vecPending = null; vecLastApply = android.os.SystemClock.uptimeMillis(); p() } }, 16L)
        return
    }
    vecFlushHandler.removeCallbacksAndMessages(null)
    vecLastApply = now; vecPending = null; edit()
}

/** Release of a drag: the skipped newest edit is applied, then the incremental editors are closed (unpinned, tiles put in order). */
internal fun CanvasCtx.vecFinishLive() {
    vecPending?.let { it() }; vecPending = null
    vecLiveCels?.forEach { it.finish() }; vecLiveCels = null
    SelMasks.release()
}

internal fun CanvasCtx.vecApplyAll(sc: VecScope, edited: List<VectorStroke>) {
    val lives = vecLives ?: return
    val parts = sc.split(edited).mapIndexed { i, p -> VectorJunctions.follow(sc.perCel[i], p) } // a moved junction point drags its partners (branches stay attached)
    val inc = vecLiveCels
    lives.forEachIndexed { i, cel -> if (i < parts.size) { if (inc != null && i < inc.size) inc[i].apply(parts[i]) else vecApplyLive(cel, parts[i]) } }
    tick++ // the point overlay (vecShowStrokes) is rebuilt from the strokes just applied; without this it showed the strokes of the previous event
}

/** The keys of the points linked to the point [key] by a junction (same cel of the scope), so tapping one end of a branch picks the whole junction. */
internal fun CanvasCtx.vecJunctionKeys(sc: VecScope, key: Long): Set<Long> {
    val si = vecKeyStroke(key)
    val c = sc.cels.indices.firstOrNull { si >= sc.offsets[it] && si < sc.offsets[it + 1] } ?: return emptySet()
    val local = sc.perCel[c]
    return VectorJunctions.partners(local, si - sc.offsets[c], vecKeyPoint(key)).map { (ps, pp) -> vecKey(ps + sc.offsets[c], pp) }.toSet()
}

internal fun CanvasCtx.vecEditDown(l: Layer, d: Offset) {
    val sc = vecEnsureScope() ?: return
    val hit = VectorEdit.hitPoint(sc.strokes, d.x, d.y, 24f / vecZoom())
    vecFinishLive()
    st.kind = 16; vecLives = null; vecOrig = null; vecBefore = null; vecSc = sc
    if (hit != null) {
        if (hit !in ed.vecSel) ed.vecSel = setOf(hit) + vecJunctionKeys(sc, hit)
        vecDrag = 1; vecOrig = sc.strokes
    } else { vecDrag = 2; vecLasso = listOf(d) }
}

internal fun CanvasCtx.vecEditMove(ev: MotionEvent, d: Offset) {
    if (vecDrag == 2) { vecLasso = vecLasso + d; return }
    val orig = vecOrig ?: return
    val sc = vecSc ?: return
    if (!st.farScr) return
    if (vecLives == null && !vecBeginLive(sc)) return
    val raise = ed.vecRaise; val dy = (st.downScr.y - ev.y) / vecZoom() * 0.5f; val mx = d.x - st.start.x; val my = d.y - st.start.y
    vecThrottled { vecApplyAll(sc, if (raise) VectorEdit.elevate(orig, ed.vecSel, dy, ed.vecFalloff) else VectorEdit.move(orig, ed.vecSel, mx, my, ed.vecFalloff)) }
}

internal fun CanvasCtx.vecEditUp(l: Layer, d: Offset) {
    if (vecDrag == 2) {
        val sc = vecEnsureScope()
        if (sc != null && st.farScr && vecLasso.size >= 3) ed.vecSel = VectorEdit.pointsInPolygon(sc.strokes, vecLasso)
        else ed.vecSel = emptySet() // a tap on empty space clears the selection
        vecLasso = emptyList()
    } else if (vecDrag == 1) {
        val before = vecBefore
        vecFinishLive()
        if (vecLives != null && before != null) { cut.pushStruct(before) }
        else if (!st.farScr) { // a tap on a point selects just that point
            val sc = vecEnsureScope()
            if (sc != null) VectorEdit.hitPoint(sc.strokes, st.start.x, st.start.y, 24f / vecZoom())?.let { ed.vecSel = setOf(it) }
        }
    }
    vecDrag = 0; vecOrig = null; vecLives = null; vecBefore = null; vecSc = null
}

// ---------- point-edit brushes (Shift / Smoothen / Distort) ----------
internal fun CanvasCtx.vecBrushStep(d: Offset) {
    val sc = vecSc ?: return
    val cur = vecBrushCur ?: return
    val delta = d - vecBrushLast
    vecBrushLast = d
    vecBrushPhase++
    val out = VectorBrush.apply(cur, ed.reshapeMode + 1, d.x, d.y, ed.vecBrushRadius, ed.vecBrushStrength, delta.x, delta.y, vecBrushPhase)
    if (out === cur) return
    if (vecLives == null && !vecBeginLive(sc)) return
    vecBrushCur = out
    vecApplyAll(sc, out)
}

internal fun CanvasCtx.vecBrushDown(d: Offset) {
    val sc = vecEnsureScope() ?: return
    st.kind = 24; vecSc = sc; vecBrushCur = sc.strokes; vecBrushLast = d; vecBrushPhase = 0
    vecLives = null; vecOrig = null; vecBefore = null
    ed.vecSel = emptySet() // point numbers change when the brush adds points
    if (ed.reshapeMode != 0) vecBrushStep(d)
}

internal fun CanvasCtx.vecBrushUp() {
    vecFinishLive()
    val before = vecBefore
    if (vecLives != null && before != null) cut.pushStruct(before)
    vecBrushCur = null; vecOrig = null; vecLives = null; vecBefore = null; vecSc = null
}

// ---------- Reshape on the interpolation preview: the brush works on the preview lines (the picked ones, else all) and is kept as a warp step ----------
internal fun CanvasCtx.vecRsStep(d: Offset) {
    val cur = vecRsCur ?: return
    val delta = d - vecBrushLast
    vecBrushLast = d
    vecBrushPhase++
    val picked = ed.vecPreSel
    val work = if (picked.isEmpty()) cur else cur.filter { it.id in picked }
    val added = ArrayList<Triple<String, Int, VectorPoint>>() // handles the brush put on lines in this step (see VectorBrush.ensureHandle)
    val out = VectorBrush.apply(work, ed.reshapeMode + 1, d.x, d.y, ed.vecBrushRadius, ed.vecBrushStrength, delta.x, delta.y, vecBrushPhase) { id, at, np -> added.add(Triple(id, at, np)) }
    if (out === work) return // nothing was kept, so no handle was kept either
    for ((id, at, np) in added) {
        val pts = vecRsOrig.getOrPut(id) { ArrayList(vecRsPrev?.firstOrNull { it.id == id }?.points ?: emptyList()) }
        if (at in 0..pts.size) pts.add(at, np)
    }
    val byId = out.associateBy { it.id }
    val merged = if (picked.isEmpty()) out else cur.map { byId[it.id] ?: it }
    vecRsCur = merged
    ed.vecReshapeLive = merged
}

internal fun CanvasCtx.vecRsDown(d: Offset) {
    val prev = vecPreviewRef[0] ?: return
    if (prev.isEmpty()) return
    st.kind = 30; vecRsPrev = prev; vecRsCur = prev; vecBrushLast = d; vecBrushPhase = 0
    vecRsOrig.clear()
    ed.vecReshapeLive = null
    if (ed.reshapeMode != 0) vecRsStep(d)
}

internal fun CanvasCtx.vecRsUp() {
    val before = vecRsPrev; val after = vecRsCur
    vecRsPrev = null; vecRsCur = null; ed.vecReshapeLive = null
    val origPts = HashMap<String, ArrayList<VectorPoint>>(vecRsOrig); vecRsOrig.clear()
    if (before == null || after == null || after === before) return
    val afterById = after.associateBy { it.id }
    val offs = HashMap<String, LineOffsets>()
    for (s0 in before) {
        val s1 = afterById[s0.id] ?: continue
        if (s1 === s0 || s1.points == s0.points) continue
        // every control point carries its own move (the brush only moves points and adds handles on the curve), so the line is not re-matched by arc length
        val exact = origPts[s0.id]?.let { o -> lineOffsetsPoints(s0.copy(points = o), s1.points) } ?: lineOffsetsPoints(s0, s1.points)
        offs[s0.id] = exact ?: lineOffsetsBetween(s0, s1)
    }
    if (offs.isEmpty()) return
    ed.vecPlaceSteps = ed.vecPlaceSteps + PreviewWarp(offs.keys.toSet(), null, ed.vecLockWeight, offs) // stays on its lines when the interpolation is dragged; Reset on the bar undoes it
}

// ---------- Move anchor: pick a numbered point and slide it along its line; the line keeps its shape ----------
internal fun CanvasCtx.vecAnchorDown(d: Offset) {
    val sc = vecEnsureScope() ?: return
    val reach = 28f / vecZoom()
    var best = -1L; var bd = Float.MAX_VALUE
    for ((si, s) in sc.strokes.withIndex()) for ((pi, p) in s.points.withIndex()) if (p.anchor > 0) {
        val dd = hypot(p.x - d.x, p.y - d.y)
        if (dd < reach && dd < bd) { bd = dd; best = vecKey(si, pi) }
    }
    if (best < 0) { android.widget.Toast.makeText(vecCtx, "Move anchor: press on an anchor point", android.widget.Toast.LENGTH_SHORT).show(); return }
    val s = sc.strokes[vecKeyStroke(best)]; val pi = vecKeyPoint(best)
    if ((!s.isClosed || AutoAnchors.seamEnds(s)) && (pi == 0 || pi == s.points.lastIndex)) { android.widget.Toast.makeText(vecCtx, "An end anchor stays on the end of its line", android.widget.Toast.LENGTH_SHORT).show(); return }
    st.kind = 31; vecAnchorSc = sc; vecAnchorPick = best; vecAnchorTo = Offset(s.points[pi].x, s.points[pi].y)
}

internal fun CanvasCtx.vecAnchorMoveTo(d: Offset) {
    val sc = vecAnchorSc ?: return; val k = vecAnchorPick ?: return
    val s = sc.strokes[vecKeyStroke(k)]
    vecAnchorTo = curveNearest(VectorTessellator.centerline(s.points, s.isClosed), s.isClosed, d.x, d.y)
}

internal fun CanvasCtx.vecAnchorUp() {
    val sc = vecAnchorSc; val k = vecAnchorPick; val to = vecAnchorTo
    vecAnchorSc = null; vecAnchorPick = null; vecAnchorTo = null
    if (sc == null || k == null || to == null) return
    val si = vecKeyStroke(k)
    val moved = LineGhost.moveAnchor(sc.strokes[si], vecKeyPoint(k), to.x, to.y) ?: return
    val edited = sc.strokes.toMutableList(); edited[si] = moved
    ed.vecSel = emptySet() // point numbers change when the line gets or loses points
    applyScope(cut, sc, sc.split(edited))
    ed.vecSelCels = vecScope(cut, ed.refAll)?.cels ?: emptyList()
}

// ---------- vector eraser: delete a line up to the next crossing ----------
internal fun CanvasCtx.vecEraseUp(l: Layer) {
    val path = vecCutPath
    vecCutPath = emptyList()
    if (path.isEmpty()) return
    // Finer eraser: the radius is the eraser size (the old floor of 8 screen px made anything under about 16 px erase as a 16 px eraser), and the pen path is sampled
    // every 0.3 radius (at least a quarter of a screen px) so the erased stretch has no scallops. The step grows only so that a very long path still ends up with about
    // 1500 samples; the whole path is always covered (it used to stop after 600 samples).
    val radius = max(1.5f / vecZoom(), ed.erasers[ed.eraserIdx].size * 0.5f)
    var pathLen = 0f
    for (i in 1 until path.size) pathLen += hypot(path[i].x - path[i - 1].x, path[i].y - path[i - 1].y)
    val step = max(max(0.25f / vecZoom(), radius * 0.3f), pathLen / 1500f)
    val samples = ArrayList<Offset>()
    samples.add(path[0])
    for (i in 1 until path.size) {
        val a = path[i - 1]; val b = path[i]
        val len = hypot(b.x - a.x, b.y - a.y)
        if (len < 1e-4f) continue
        val k = (len / step).toInt()
        for (j in 1..k) samples.add(Offset(a.x + (b.x - a.x) * j / (k + 1f), a.y + (b.y - a.y) * j / (k + 1f)))
        val last = samples.last()
        if (i == path.size - 1 || hypot(b.x - last.x, b.y - last.y) >= step * 0.5f) samples.add(b) // dense batched pen points closer than half a step add nothing
    }
    // "All layers" (the toggle of the selection tool) lets the eraser work on every visible, unlocked vector layer at once; otherwise only on the layer being drawn
    val targets = if (ed.refAll) cut.layers.filter { it.vector && it.visible && !it.locked } else listOf(l)
    val changes = ArrayList<Triple<Layer, Cel, List<VectorStroke>>>()
    for (tl in targets) {
        val cel = tl.cels.getOrNull(tl.indexAt(cut.time)) ?: continue
        var strokes = cel.vectorStrokes()
        var any = false
        for (q in samples) (if (ed.vecErasePoints) VectorEraser.erasePointsAt(strokes, q.x, q.y, radius, ed.vecAutoAnchor) else VectorEraser.eraseAt(strokes, q.x, q.y, radius, ed.vecAutoAnchor))?.let { strokes = it; any = true }
        // the lines that were cut get anchors on their new ends, and keep the ones they had on the ends that stayed
        if (any) changes.add(Triple(tl, cel, vecRefreshAnchors(tl, tl.indexAt(cut.time), strokes)))
    }
    if (changes.isEmpty()) return
    ed.vecSel = emptySet()
    cut.record { for ((tl, cel, strokes) in changes) swapVectorCel(tl, cel, strokes) } // one undo step for all layers
}

internal fun CanvasCtx.vecCutUp(l: Layer) {
    val path = vecCutPath
    vecCutPath = emptyList()
    val idx = l.indexAt(cut.time)
    val cel = l.cels.getOrNull(idx) ?: return
    var strokes = cel.vectorStrokes()
    var any = false
    for (i in 0 until path.size - 1) {
        val a = path[i]; val b = path[i + 1]
        if (hypot(b.x - a.x, b.y - a.y) < 1e-3f) continue
        VectorEdit.cut(strokes, a.x, a.y, b.x, b.y)?.let { strokes = it; any = true }
    }
    if (!any) return
    ed.vecSel = emptySet()
    // Each cut makes new ends: they get new end anchors (numbers no line of this frame or its neighbours uses, so they pair with nothing). The ends that were not cut keep their anchors.
    if (ed.vecAutoAnchor) {
        val before = cel.vectorStrokes().associateBy { it.id }
        val cutIds = strokes.filter { before[it.id]?.points !== it.points }.map { it.id }.toSet()
        strokes = AutoAnchors.ensureEnds(strokes, AutoAnchors.neighbourNumbers(l, idx, ed), cutIds)
    }
    replaceVectorCel(cut, l, idx, strokes)
}
