@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.example.inbetween

import android.view.MotionEvent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.roundToInt

// Pen down / move / up: routes the S Pen to the active tool

internal fun CanvasCtx.penDown(ev: MotionEvent, tl: Int) {
    val d = toDoc(ev.x, ev.y); hover = Offset(ev.x, ev.y)
    st.kind = 0; st.tl = tl; st.start = d; st.last = d; st.moved = false; st.sx0 = ev.x; st.psum = 0f; st.pn = 0
    st.downScr = Offset(ev.x, ev.y); st.farScr = false; st.refOutside = false
    shapePerspective = null; shapeMagnetState = null; shapeMagnetAnchor = null; shapeHoverDirection = null
    val cl = cut.layer
    // A selected video owns stylus drags; don't let stale selection handles or
    // drawing-tool state redirect the gesture into the canvas.
    if (cl != null && cl.kind == 7) {
        if (!cl.locked && cl.visible && gDown(Offset(ev.x, ev.y), 26f, true)) { st.kind = 11; return }
        if (!cl.locked && cl.visible) { st.kind = 12; st.snap = cut.snap(); st.last = Offset(ev.x, ev.y) }
        return
    }
    selModHeld = (ev.metaState and (android.view.KeyEvent.META_SHIFT_ON or android.view.KeyEvent.META_ALT_ON or android.view.KeyEvent.META_CTRL_ON)) != 0
    if (ed.xform?.reshape == true) { cancelTransform(ed); rr = null } // a Reshape stroke that never got its pen-up
    val xw = ed.xform
    if (xw != null && xw.mode != 0) { wpDown(xw, ev, d); return } // Warp / Puppet Warp: grid points or pins instead of the box handles
    val vxw = ed.vecXf
    if (vxw != null && vxw.mode != 0) { vwpDown(vxw, ev, d); return } // the same on vector lines
    if (gDown(Offset(ev.x, ev.y), 26f, true)) {
        st.kind = 11
        // a pen-down in the handle zone but outside every image still counts as a tap on empty space
        st.refOutside = gz.ctx == 5 && cut.layer?.let { it.kind == 5 && refInkAt(it, Offset(ev.x, ev.y)) == null } == true
        return
    }
    if (trajDown(ev)) return // the Camera / folder trajectory line (or one of its bezier handles) is under the pen
    cut.layer?.let { rl -> if (rl.kind == 5 && rl.visible && !rl.locked && !cut.playing) { st.kind = 14; return } } // pen on empty space of a reference layer: a tap ends the edit
    if (ed.xform != null || ed.vecXf != null) { st.kind = 5; return }
    val bz = bez
    if (bz != null) { st.kind = 23; bez = bezSet(bz, d); return }
    val pe = pend
    if (pe != null) { st.kind = 6; pend = minorFrom(pe, d); return }
    if (cl != null && cl.kind == 2) { st.kind = 9; st.snap = cut.snap(); return } // selecting a camera layer is enough to move / scale / rotate it
    if (cl != null && cl.kind == 3) { cl.persp?.let { pDown(ev, d, it) }; return }
    val l = cut.drawLayer ?: return
    if (tl == 5) {
        val sx = d.x.toInt().coerceIn(0, cut.w - 1); val sy = d.y.toInt().coerceIn(0, cut.h - 1)
        val sample = renderWindow(cut, cut.time, sx, sy, 1, 1)
        ed.color = Color(sample.getPixel(0, 0)); sample.recycle()
        st.kind = 0
        return
    }
    if (tl == 6) { // Reshape tool: vector lines (point brush) or the pixels of a drawing layer (mesh warp, RasterReshape.kt)
        if (l.locked || !l.visible) return
        if (!l.vector) { if (!cut.playing) rsDown(l, d); return }
        if (ed.vecMode == 3 && !cut.playing) { vecRsDown(d); return } // the interpolation preview is up: the brush reshapes the PREVIEW lines
        vecBrushDown(d)
        return
    }
    if (l.vector) { // vector layer: the Brush tool draws vector strokes; point edit and cutter work on the strokes already there
        if (tl != 0 && tl != 1 && tl != 2 && tl != 3 && tl != 4) { android.widget.Toast.makeText(vecCtx, "Vector layers: Brush (draw, edit points, cut), Eraser, Fill, Selection and Line / shapes", android.widget.Toast.LENGTH_SHORT).show(); return }
        if (l.locked || !l.visible) return
        if (ed.vecGhostPick) { // Select ghost line: this pen tap picks the ghost line nearest to it instead of drawing / selecting
            ed.vecGhostPick = false
            if (ed.vecGhost) {
                if (!LineGhost.pick(ed, cut, l, d, 28f / vecZoom())) android.widget.Toast.makeText(vecCtx, "No ghost line there", android.widget.Toast.LENGTH_SHORT).show()
                return
            }
        }
        if (tl == 2) { // Selection tool: Points on = pick / drag single points (and the point brushes), off = select whole lines
            if (ed.vecMode == 3) { // the interpolation preview is up: the Selection tool works on the PREVIEW lines
                if (ed.vecDisplace) vecJointDown(l, d) else { st.kind = 29; preSel = listOf(d) } // Displace: joints on the preview; otherwise tap a line / drag a rectangle to pick
                return
            }
            if (ed.vecSelCut && ed.vecXf == null) { st.kind = 17; vecCutPath = listOf(d); return } // Cut: draw across lines to slice them (see vecCutUp)
            if (ed.vecAnchorMove && ed.vecXf == null) { vecAnchorDown(d); return } // Move anchor: slide a numbered point along its line
            if (ed.vecDisplace) { vecDisplaceDown(l, d); return } // Displace: tap a selected line to add a joint, drag a joint to warp the selection
            if (ed.vecPoints) vecEditDown(l, d) else vecSelectDown(l, ev, d)
            return
        }
        if (tl == 1) { st.kind = 25; vecCutPath = listOf(d); return } // eraser: deletes a line up to its crossings when the pen lifts
        if (tl == 0) {
            when (ed.vecMode) {
                2 -> { st.kind = 17; vecCutPath = listOf(d) }
                3 -> { st.kind = 22; vecDragX0 = ev.x; vecDragT0 = ed.dragTShown() }
                4 -> vecJointDown(l, d)
                else -> { materialize(l); cut.ensureCelUniform(l); st.kind = 15; vecPts.clear(); vecMergeLen[0] = 0f; vecMergeStart = null; vecMergeEnd = null; vecMergeLines[0] = if (ed.vecMerge) (l.celAt(cut.time)?.vectorStrokes() ?: emptyList()) else emptyList(); vecPen = VecPen(ed.brushes[ed.brushIdx]); vecSample(d.x, d.y, ev.pressure, ev.eventTime) }
            }
            return
        }
        // tl == 3 (Fill) and tl == 4 (line / shape) continue below; commitShape writes a vector stroke on this layer, the fill a closed fill stroke
    }
    if (tl != 2 && (l.locked || !l.visible)) return
    if (tl != 2) materialize(l)
    when (tl) {
        0, 1 -> {
            val br = if (tl == 1) ed.erasers[ed.eraserIdx] else ed.brushes[ed.brushIdx]
            val cel = cut.ensureCelUniform(l)
            val perspective = cut.layers.firstOrNull { it.kind == 3 && it.visible }?.persp
            // One latch per stroke: stronger capture, then continuous projection onto that same guide/ray.
            val magnetState = PerspectiveMagnetState()
            // A visible perspective layer owns every brush and eraser stroke: there is
            // no ordinary freehand fallback. Hover direction helps choose the intended
            // path; if unavailable, the first contact movement selects it.
            val hoverDirectionDoc = hoverDirection?.takeIf { android.os.SystemClock.uptimeMillis() - hoverDirectionAt < 900L }?.let { screenDeltaToDoc(it.x, it.y) }
            val magnet: ((Offset, Offset) -> Offset)? = perspective?.let { p -> { anchor, point -> p.magnet(anchor, point, 42f / (fit * ed.vScale).coerceAtLeast(0.0001f), magnetState, max(dw, dh) * 4f, hoverDirectionDoc) } }
            val s = Session(cel, TileCache.get(cel.strokes), br, ed.color.toArgb(), paintClip(), magnet)
            s.onStamped = { tick++ } // dabs are stamped on a worker thread: redraw when pixels are ready
            sess[0] = s; st.kind = 1; feedEv(ev, s)
        }
        2 -> { st.selOp = selOpOf(ev); when (if (ed.selWand) 3 else ed.selMode) {
            0, 1 -> { st.kind = 2; preSel = listOf(d) }
            2 -> st.kind = 8
            else -> st.kind = 3
        } }
        3 -> st.kind = 3
        4 -> {
            st.kind = 4; preShape = emptyList(); st.psum = ev.pressure; st.pn = 1
            if (ed.lineShape != 3) {
                val perspective = cut.layers.firstOrNull { it.kind == 3 && it.visible }?.persp
                if (perspective != null) {
                    val state = PerspectiveMagnetState()
                    val hd = hoverDirection?.takeIf { android.os.SystemClock.uptimeMillis() - hoverDirectionAt < 900L }?.let { screenDeltaToDoc(it.x, it.y) }
                    shapePerspective = perspective; shapeMagnetState = state; shapeMagnetAnchor = d; shapeHoverDirection = hd
                    perspective.magnet(d, d, 42f / (fit * ed.vScale).coerceAtLeast(0.0001f), state, max(dw, dh) * 4f, hd)
                    if (state.kind >= 0) st.start = perspective.magnet(d, d, 42f / (fit * ed.vScale).coerceAtLeast(0.0001f), state, max(dw, dh) * 4f, hd)
                }
            }
        }
    }
    if (st.kind == 3) {
        // The mask window is the Cut with Bleed off; with Bleed on it also covers painted content and the visible area.
        val celSet = TileCache.get(cut.ensureCelUniform(l).strokes)
        val win = workWindow(cut, ed.drawOutsideFrame, celSet, viewRect(), d.x, d.y)
        st.wx = win.left; st.wy = win.top; st.ww = win.width(); st.wh = win.height()
        val n = st.ww * st.wh
        val px = IntArray(n)
        if (l.vector) {
            val walls = vecFillPixels(cut, l, ed.vecFillAcross, cut.time, st.wx, st.wy, st.ww, st.wh)
            System.arraycopy(walls, 0, px, 0, n)
        } else if (ed.refAll) {
            val src = renderWindow(cut, cut.time, st.wx, st.wy, st.ww, st.wh)
            src.getPixels(px, 0, st.ww, 0, 0, st.ww, st.wh); src.recycle()
        } else celSet.readRect(st.wx, st.wy, st.ww, st.wh, px)
        st.sx = (d.x.toInt() - st.wx).coerceIn(0, st.ww - 1); st.sy = (d.y.toInt() - st.wy).coerceIn(0, st.wh - 1)
        if (tl == 3) { val sn = snapSeed(px, st.ww, st.wh, st.sx, st.sy, tolToLevel(WAND_FILL_TOL)); st.sx = sn[0]; st.sy = sn[1] } // a tap on / beside a line moves to the open area next to it
        st.lvl = floodMap(px, st.ww, st.wh, st.sx, st.sy)
        val ws = FillWork(n); st.work = ws; st.autoGap = -1; st.gapEdited = false
        st.baseMask = ws.region; st.mask = BooleanArray(n); st.gapTmp = ws.tmp; st.buf = ws.queue
        st.gap0 = if (tl == 3) ed.fillGap else ed.wandGap; st.gapNow = st.gap0.coerceIn(0, MAX_GAP_FILL)
        st.grow = if (tl == 3) ed.fillGrow else 0; st.g0 = st.grow; st.y0 = ev.y
        recompute()
    }
}

internal fun CanvasCtx.lineEnd(d: Offset): Offset {
    val p = shapePerspective ?: return d
    val state = shapeMagnetState ?: return d
    val anchor = shapeMagnetAnchor ?: st.start
    val radius = 42f / (fit * ed.vScale).coerceAtLeast(0.0001f)
    val mapped = p.magnet(anchor, d, radius, state, max(dw, dh) * 4f, shapeHoverDirection)
    if (state.kind >= 0) st.start = p.magnet(anchor, anchor, radius, state, max(dw, dh) * 4f, shapeHoverDirection)
    return mapped
}

internal fun CanvasCtx.lineShapePoints(d: Offset): List<Offset> {
    val end = lineEnd(d)
    if (ed.lineShape == 0 || ed.lineShape == 4) {
        val p = shapePerspective
        val state = shapeMagnetState
        val anchor = shapeMagnetAnchor
        if (p != null && state != null && anchor != null) {
            p.magnet(anchor, d, 42f / (fit * ed.vScale).coerceAtLeast(0.0001f), state, max(dw, dh) * 4f, shapeHoverDirection)
            p.magnetPathBetween(anchor, d, state)?.takeIf { it.size >= 2 }?.let { return it }
        }
    }
    return shapePts(ed.lineShape, st.start, end)
}

/** Joint gestures use a small tap slop (screen px) instead of the general TAP_SLOP_PX, so a joint can be nudged a little; once it is exceeded the gesture stays a drag. */
internal fun CanvasCtx.jointDragNow(ev: MotionEvent): Boolean {
    if (!vecJointDragged && (Offset(ev.x, ev.y) - st.downScr).getDistance() > JOINT_TAP_SLOP_PX) vecJointDragged = true
    return vecJointDragged
}

internal fun CanvasCtx.penMove(ev: MotionEvent) {
    val d = toDoc(ev.x, ev.y); hover = Offset(ev.x, ev.y)
    if (!st.moved && (d - st.start).getDistance() > 6f) st.moved = true
    if (!st.farScr && (Offset(ev.x, ev.y) - st.downScr).getDistance() > AppSettings.tapSlopPx) st.farScr = true // tap slop in SCREEN px: pen jitter must not turn a tap into a drag
    when (st.kind) {
        1 -> sess[0]?.let { feedEv(ev, it) }
        15 -> vecFeed(ev)
        16 -> vecEditMove(ev, d)
        24 -> vecBrushStep(d)
        35 -> rsStep(d)
        30 -> vecRsStep(d)
        33 -> trajMove(d)
        31 -> vecAnchorMoveTo(d)
        25 -> { // vector eraser: every batched pen sample is kept (a fast stroke used to be reduced to one point per frame, so the erased path was a coarse polyline)
            val add = ArrayList<Offset>(ev.historySize + 1)
            for (h in 0 until ev.historySize) add.add(toDoc(ev.getHistoricalX(h), ev.getHistoricalY(h)))
            add.add(d)
            vecCutPath = vecCutPath + add
        }
        17 -> vecCutPath = vecCutPath + d
        18 -> vecXfMove(d)
        22 -> ed.setDragT((vecDragT0 + (ev.x - vecDragX0) / (260f * vecCtx.resources.displayMetrics.density)).coerceIn(0f, 1f)) // only the picked preview lines when there are any
        29 -> preSel = listOf(st.start, Offset(d.x, st.start.y), d, Offset(st.start.x, d.y))
        28 -> if (vecDispTapDel < 0 || jointDragNow(ev)) { val j = ed.vecDisplaceJoints; val at = ed.vecDisplaceSelected; if (at in j.indices) ed.vecDisplaceJoints = j.toMutableList().also { it[at] = it[at].copy(x = d.x, y = d.y) } }
        26 -> if (vecJointTapDel < 0 || jointDragNow(ev)) cut.drawLayer?.let { layer -> guideSourceFor(layer)?.first?.let { source ->
            val cfg = source.vecCfg
            val at = ed.vecGuideSelected
            if (cfg != null && at in cfg.guideJoints.indices) {
                val old = cfg.guideJoints[at]
                val q = vecJointInv.map(d.x, d.y) // the pen is on the canvas; the joint lives in the preview's own space
                val moved = if (old.rel) vecJointBaseAt(vecJointBaseRef[0], old)?.let { b -> old.copy(x = q.x - b.x, y = q.y - b.y) } ?: old else old.copy(x = q.x, y = q.y)
                if (moved != old) {
                    source.vecCfg = cfg.copy(guideJoints = cfg.guideJoints.toMutableList().also { it[at] = moved })
                    vecGuideChanged = true
                }
            }
        } }
        20 -> preSel = if (!ed.selWand && ed.selMode == 0) listOf(st.start, Offset(d.x, st.start.y), d, Offset(st.start.x, d.y)) else preSel + d
        2 -> preSel = if (!ed.selWand && ed.selMode == 0) listOf(st.start, Offset(d.x, st.start.y), d, Offset(st.start.x, d.y)) else preSel + d
        3 -> { // horizontal drag = gap fill (1 px per 3 screen px), vertical drag = expand / reduce
            val nt = (st.gap0 + ((ev.x - st.sx0) / 3f).toInt()).coerceIn(0, MAX_GAP_FILL)
            val ng = (st.g0 + ((st.y0 - ev.y) / 10f).toInt()).coerceIn(-15, 15)
            val now = System.currentTimeMillis()
            if ((nt != st.gapNow || ng != st.grow) && now - st.lastT > 45) { if (nt != st.gapNow) st.gapEdited = true; st.gapNow = nt; st.grow = ng; st.lastT = now; recompute() }
        }
        4 -> { st.psum += ev.pressure; st.pn++; preShape = lineShapePoints(d) }
        11 -> gMove(Offset(ev.x, ev.y))
        13 -> wpMove(d)
        12 -> cut.layer?.takeIf { it.kind == 7 }?.let { l ->
            val delta = screenDeltaToDoc(ev.x - st.last.x, ev.y - st.last.y)
            l.mediaX += delta.x; l.mediaY += delta.y; st.last = Offset(ev.x, ev.y)
        }
        5 -> { ed.xform?.let { x -> val t = d - st.last; x.mat.postTranslate(t.x, t.y); x.rev++; st.last = d }; ed.vecXf?.let { x -> val t = d - st.last; x.mat.postTranslate(t.x, t.y); x.rev++; st.last = d } }
        34 -> vwpMove(d)
        6 -> pend?.let { pend = minorFrom(it, d) }
        23 -> bez = bez?.let { bezSet(it, d) }
        9 -> { cut.layer?.cam?.let { camNudge(ed, cut, it, cut.time, d.x - st.last.x, d.y - st.last.y, 1f, 0f) }; st.last = d }
        10 -> if (st.moved) cut.layer?.persp?.let { p ->
            if (st.vi >= 0 && st.vi in p.vps.indices) {
                val v = p.vps[st.vi]; val next = p.coordinate(v.kind, d); val delta = next - v.t
                if (p.guide(v.kind).lockVpDistance) {
                    p.vps.indices.filter { p.vps[it].kind == v.kind }.forEach { i -> val other = p.vps[i]; p.vps[i] = Vp(other.kind, other.t + delta) }
                } else p.vps[st.vi] = Vp(v.kind, next)
            } else if (st.drag in 1..2) {
                val kind = st.drag - 1; val g = p.guide(kind)
                if (g.rotationUnlocked) {
                    val q = d - st.guidePivot0
                    val angle = atan2(q.y, q.x) * 180f / PI.toFloat()
                    val rawDelta = ((angle - st.guideDownAngle + 180f) % 360f + 360f) % 360f - 180f
                    val delta = if (g.rotationSnap30) (rawDelta / 30f).roundToInt() * 30f else rawDelta
                    p.rotateGuideFrom(kind, st.guidePivot0, st.guideOrigin0, st.guideRotation0, st.guideVpPositions0, delta)
                } else {
                    val n = p.axisNormal(kind); val delta = d - st.guideDown0
                    val shift = delta.x * n.x + delta.y * n.y
                    p.center = st.guideOrigin0.x + n.x * shift; p.horizon = st.guideOrigin0.y + n.y * shift
                }
            }
        }
    }
    tick++
}

internal fun CanvasCtx.penUp(ev: MotionEvent) {
    val d = toDoc(ev.x, ev.y)
    when (st.kind) {
        15 -> { vecFeed(ev); cut.drawLayer?.let { vecCommitStroke(it) }; vecPts.clear(); vecPen = null; preShape = emptyList(); vecMergeStart = null; vecMergeEnd = null; vecMergeLines[0] = emptyList(); vecLive++ }
        16 -> cut.drawLayer?.let { vecEditUp(it, d) }
        24 -> vecBrushUp()
        35 -> rsUp()
        30 -> vecRsUp()
        33 -> trajUp()
        31 -> vecAnchorUp()
        25 -> cut.drawLayer?.let { vecEraseUp(it) }
        17 -> cut.drawLayer?.let { vecCutUp(it) }
        26 -> {
            if (vecJointTapDel >= 0 && !vecJointDragged) cut.drawLayer?.let { layer -> guideSourceFor(layer)?.first?.let { source -> // second tap on the selected joint: delete it
                val cfg = source.vecCfg
                if (cfg != null && vecJointTapDel in cfg.guideJoints.indices) {
                    source.vecCfg = cfg.copy(guideJoints = cfg.guideJoints.toMutableList().also { it.removeAt(vecJointTapDel) })
                    ed.vecGuideSelected = -1; vecGuideChanged = true
                }
            } }
            vecJointTapDel = -1
            if (vecGuideChanged) vecBefore?.let { cut.pushStruct(it) }; vecBefore = null; vecGuideChanged = false
        }
        28 -> {
            if (vecDispTapDel in ed.vecDisplaceJoints.indices && !vecJointDragged) { ed.vecDisplaceJoints = ed.vecDisplaceJoints.toMutableList().also { it.removeAt(vecDispTapDel) }; ed.vecDisplaceSelected = -1 } // second tap on the selected joint
            vecDispTapDel = -1
        }
        18 -> vecXfUp()
        29 -> vecPreSelectUp(ev, d)
        19, 20, 21 -> cut.drawLayer?.let { vecSelectUp(it, ev, d) }
        1 -> sess[0]?.let { s ->
            feedEv(ev, s)
            s.finish()?.let { ink ->
                cut.commit(s.cel, ink, s.backup)
                s.entry.count = s.list.size
            }
        }
        2 -> { if (st.moved && preSel.size >= 3) finishSelection(selFromPath(androidPath(preSel), cut, ed.drawOutsideFrame), st.selOp, true); preSel = emptyList() }
        8 -> {
            val first = poly.firstOrNull()
            if (first != null && poly.size >= 3 && (d - first).getDistance() * fit * ed.vScale < 28f) {
                finishSelection(selFromPath(androidPath(poly.toList()), cut, ed.drawOutsideFrame), selOpOf(ev), true); poly.clear()
            } else poly.add(d)
        }
        3 -> {
            val mk = st.mask
            if (mk != null && liveOn) {
                if (st.tl == 3) {
                    if (ed.paintInSel && ed.xform == null) ed.sel?.let { clipMaskToSel(mk, st.wx, st.wy, st.ww, st.wh, it) } // fill inside the selection only
                    val fl = cut.drawLayer
                    if (fl != null && fl.vector) {
                        val pts = maskToFillPoints(mk, st.ww, st.wh, st.wx, st.wy)
                        if (pts != null) {
                            val sdx = st.sx + st.wx + 0.5f; val sdy = st.sy + st.wy + 0.5f
                            val fill = VectorStroke(newStrokeId(), pts, ed.color.toArgb() or (0xFF shl 24), 0f, "", true, 1f)
                                .copy(fill = if (ed.vecFillLive) 2 else 1, fillGap = st.gapNow, fillGrow = st.grow, fillAcross = ed.vecFillAcross, fillSeedX = sdx, fillSeedY = sdy)
                            addVectorFill(cut, fl, cut.time, fill, sdx, sdy)
                        }
                    } else {
                    val fr = runsOf(mk, st.ww, st.wh, st.wx, st.wy)
                    if (fr.isNotEmpty()) cut.drawLayer?.let { l -> commitOp(l, Ink(FloatArray(0), ed.color.toArgb() or (0xFF shl 24), Brush(""), 1, fr, null)) }
                    }
                    ed.fillGap = st.gapNow
                } else { finishSelection(Sel(st.wx, st.wy, st.ww, st.wh, mk.copyOf()), st.selOp, false); ed.wandGap = st.gapNow }
            }
            liveOn = false; thr = -1
            st.lvl = null; st.baseMask = null; st.mask = null; st.gapTmp = null; st.buf = null; st.work = null; st.bmp?.recycle(); st.bmp = null
        }
        4 -> {
            val avg = if (st.pn > 0) st.psum / st.pn else 1f
            if (ed.lineShape == 3) {
                val a = st.start; val len = (d - a).getDistance()
                if (len > 6f) { pend = Ell(Offset((a.x + d.x) / 2, (a.y + d.y) / 2), len / 2, len / 4, atan2(d.y - a.y, d.x - a.x)); pendP = avg }
            } else if (ed.lineShape == 4) {
                val pts = lineShapePoints(d); val a = pts.firstOrNull(); val b = pts.lastOrNull()
                if (a != null && b != null && (b - a).getDistance() > 6f) { bez = Bez(a, b, if (ed.bezHandles == 1) (a + b) / 2f else a + (b - a) / 3f, b, 1, ed.bezHandles == 1); pendP = avg }
            } else commitShape(lineShapePoints(d), avg, apexes = ed.lineShape == 2)
            preShape = emptyList(); shapePerspective = null; shapeMagnetState = null; shapeMagnetAnchor = null; shapeHoverDirection = null
        }
        // e.a points from the drag start to its end: + 180 degrees starts the ring (and its numbering) at the drag start
        6 -> { pend?.let { e -> commitShape(ellPts(e.c, e.rx, e.ry, e.a + Math.PI.toFloat()), pendP, apexes = true) }; pend = null }
        23 -> bez?.let { z -> if (z.stage == 1 && !z.one) { bez = z.copy(stage = 2, c2 = z.b) } else { commitShape(z.points(), pendP); bez = null } }
        9 -> st.snap?.let { cut.pushStruct(it) }
        11 -> {
            val tapOut = st.refOutside && !st.farScr
            if (tapOut) gz.referenceInk?.m?.let { m -> gz.referenceMatrix0?.copyInto(m) } // undo the jitter of the tap before ending the drag
            gUp()
            if (tapOut) exitReference()
        }
        14 -> if (!st.farScr) exitReference()
        13 -> wpUp()
        34 -> vwpUp()
        12 -> if (st.moved) st.snap?.let { cut.pushStruct(it) }
        10 -> cut.layer?.persp?.let { p ->
            if (!st.moved) {
                if (st.vi >= 0) ed.vpSel = st.vi // pressing a point shows its trash bin
                else if (st.drag == 1) { cut.record { p.vps.add(Vp(0, p.coordinate(0, d))) }; ed.vpSel = -1 }
                else if (st.drag == 2) { cut.record { p.vps.add(Vp(1, p.coordinate(1, d))) }; ed.vpSel = -1 }
                else ed.vpSel = -1
            } else st.snap?.let(cut::pushStruct)
        }
    }
    sess[0]?.release(); sess[0] = null; st.kind = 0; tick++
}
