@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.example.inbetween

import android.graphics.Matrix
import android.graphics.RectF
import android.view.MotionEvent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.roundToInt

// Canvas coordinates, view, reference images and the transform handles (gizmo) gestures

/** "Relative position": a pinned reference layer lives in HOME-view coordinates (view reset, no flips), i.e. it is anchored to the screen. */
internal fun CanvasCtx.homeScr(p: Offset): Offset = (p - Offset(dw / 2, dh / 2)) * fit + Offset(cx, cy)

internal fun CanvasCtx.homeToDoc(x: Float, y: Float): Offset = Offset((x - cx) / fit + dw / 2, (y - cy) / fit + dh / 2)

internal fun CanvasCtx.pinnedActive(): Boolean = cut.layer?.let { it.kind == 5 && it.refPinned } == true

/** Screen -> document through the CURRENT view only (no layer group). */
internal fun CanvasCtx.viewToDoc(x: Float, y: Float): Offset {
    val q = rot(Offset(x - cx, y - cy) - ed.vOff, -ed.vRot)
    return Offset(q.x * sgx, q.y * sgy) / (fit * ed.vScale) + Offset(dw / 2, dh / 2)
}

/** Home-view coordinates -> document coordinates of the current view; drawing with it makes pinned images stay put on screen. */
internal fun CanvasCtx.pinMatrix(): Matrix {
    val src = floatArrayOf(0f, 0f, dw, 0f, 0f, dh)
    val dst = FloatArray(6)
    val pts = arrayOf(Offset(0f, 0f), Offset(dw, 0f), Offset(0f, dh))
    for (i in 0..2) { val sc = homeScr(pts[i]); val back = viewToDoc(sc.x, sc.y); dst[i * 2] = back.x; dst[i * 2 + 1] = back.y }
    return Matrix().apply { setPolyToPoly(src, 0, dst, 0, 3) }
}

/** A screen point in the coordinates the images of [layer] are stored in. */
internal fun CanvasCtx.refLocal(layer: Layer, sp: Offset): Offset {
    if (layer.refPinned) return homeToDoc(sp.x, sp.y)
    val doc = viewToDoc(sp.x, sp.y)
    if (layer.group < 0) return doc
    val tr = cut.transformFor(layer, cut.time); val center = Offset(cut.w / 2f, cut.h / 2f)
    return rot(doc - center - Offset(tr.x, tr.y), -tr.rotation) / tr.scale + center
}

/** The topmost image of a reference layer under a screen point. */
internal fun CanvasCtx.refInkAt(layer: Layer, sp: Offset): Ink? {
    val local = refLocal(layer, sp)
    val inks = layer.cels.firstOrNull()?.strokes ?: return null
    for (i in inks.indices.reversed()) {
        val ink = inks[i]; if (ink.kind != 3) continue
        val path = ink.data?.toString(Charsets.UTF_8) ?: continue
        val values = ink.m ?: continue
        val dims = ReferenceBitmapCache.dimensions(path) ?: continue
        val inv = Matrix()
        if (!Matrix().apply { setValues(values) }.invert(inv)) continue
        val pt = floatArrayOf(local.x, local.y); inv.mapPoints(pt)
        if (pt[0] >= 0f && pt[1] >= 0f && pt[0] <= dims.first && pt[1] <= dims.second) return ink
    }
    return null
}

/** Pen tap outside every image: the edit is done; go back to the layer the reference layer was entered from. */
internal fun CanvasCtx.exitReference() {
    ed.refSel = null
    val back = cut.layerById(ed.refReturnId)?.takeIf { it.kind != 5 && !it.isGroup } ?: cut.layers.lastOrNull { it.kind == 0 && !it.isGroup }
    if (back != null) cut.layerId = back.id
    tick++
}

internal fun CanvasCtx.toDoc(x: Float, y: Float, applyLayerGroup: Boolean = true): Offset {
    if (applyLayerGroup && ed.cutDraft == null && pinnedActive()) return homeToDoc(x, y)
    val q = rot(Offset(x - cx, y - cy) - ed.vOff, -ed.vRot)
    var p = Offset(q.x * sgx, q.y * sgy) / (fit * ed.vScale) + Offset(dw / 2, dh / 2)
    val active = cut.layer?.takeIf { it.kind == 0 || it.kind == 4 || it.kind == 5 || it.kind == 2 || it.kind == 3 }
    if (applyLayerGroup && ed.cutDraft == null && active != null && active.group >= 0) {
        val tr = cut.transformFor(active, cut.time); val center = Offset(dw / 2, dh / 2)
        p = rot(p - center - Offset(tr.x, tr.y), -tr.rotation) / tr.scale + center
    }
    return p
}

internal fun CanvasCtx.toScr(p: Offset): Offset {
    if (ed.cutDraft == null && pinnedActive()) return homeScr(p)
    var doc = p
    val active = cut.layer?.takeIf { it.kind == 0 || it.kind == 4 || it.kind == 5 || it.kind == 2 || it.kind == 3 }
    if (ed.cutDraft == null && active != null && active.group >= 0) {
        val tr = cut.transformFor(active, cut.time); val center = Offset(dw / 2, dh / 2)
        doc = rot((p - center) * tr.scale, tr.rotation) + center + Offset(tr.x, tr.y)
    }
    val q = Offset((doc.x - dw / 2) * sgx, (doc.y - dh / 2) * sgy) * (fit * ed.vScale)
    return rot(q, ed.vRot) + Offset(cx, cy) + ed.vOff
}

internal fun CanvasCtx.persp(): Persp? = cut.layers.firstOrNull { it.kind == 3 && it.visible }?.persp

/** The visible part of the page in document coordinates (bounding box of the screen corners). */
internal fun CanvasCtx.viewRect(): RectF {
    val bw = box.width.toFloat(); val bh = box.height.toFloat()
    val pts = listOf(toDoc(0f, 0f, false), toDoc(bw, 0f, false), toDoc(0f, bh, false), toDoc(bw, bh, false))
    return RectF(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
}

internal fun CanvasCtx.folderRectNow(f: Layer): RectF {
    var u: RectF? = null; var pending = false
    for (l in cut.layers) {
        if (l.group != f.id || l.isGroup || !l.visible || (l.kind != 0 && l.kind != 4 && l.kind != 5)) continue
        val cel = l.drawCel(cut.time) ?: continue
        val sk = cel.strokes
        if (sk.isEmpty()) continue
        val e = celBounds[sk]
        if (e != null && e.first == sk.size) { e.second?.let { r -> if (u == null) u = RectF(r) else u!!.union(r) } }
        else {
            pending = true
            if (celBusy.add(sk)) {
                val n = sk.size
                scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                    val r = runCatching { celContentBounds(sk, cut.w, cut.h) }.getOrNull()
                    withContext(kotlinx.coroutines.Dispatchers.Main) { celBounds[sk] = n to r; celBusy.remove(sk); tick++ }
                }
            }
        }
    }
    if (pending) return lastFolderRect[0] ?: RectF(0f, 0f, cut.w.toFloat(), cut.h.toFloat())
    val res = u ?: RectF(0f, 0f, cut.w.toFloat(), cut.h.toFloat())
    lastFolderRect[0] = res
    return res
}

/** 0 selection / live transform, 1 camera, 2 Transformation folder, -1 none. */
internal fun CanvasCtx.gCtx(): Int {
    if (cut.playing) return -1
    if (ed.cutDraft != null) return 3
    if (ed.xform != null) return 0
    if (ed.vecXf != null && ed.tool == 2) return 7 // vector Transform / Warp / Puppet session (box handles)
    if (cut.layer?.kind == 2 && cut.layer?.cam != null) return 1
    if (folderSel != null) return 2
    if (cut.layer?.kind == 5 && cut.layer?.visible == true && cut.layer?.locked == false) return 5
    if (cut.layer?.kind == 7 && cut.layer?.visible == true && cut.layer?.locked == false) return 6
    if (ed.outOfPeg && ed.outOfPegSide != 0 && cut.layer?.kind == 0) {
        if (cut.layer!!.adjacentCel(cut.time, ed.outOfPegSide) != null) return 4
    }
    if (ed.sel != null && ed.tool == 2 && cut.drawLayer != null) return 0
    return -1
}

internal fun CanvasCtx.gBox(ctx: Int): List<Offset>? = when (ctx) {
    0 -> ed.xform?.let { x -> rectBox(RectF(x.lift.left.toFloat(), x.lift.top.toFloat(), (x.lift.left + x.lift.bmp.width).toFloat(), (x.lift.top + x.lift.bmp.height).toFloat()), x.mat) }
        ?: selRect?.let { rectBox(it) }
    7 -> ed.vecXf?.let { rectBox(it.rect, it.mat) }
    1 -> cut.layer?.cam?.let { camBox(it, cut, cut.time) }
    2 -> folderSel?.let { fs -> folderBox(cut, fs, cut.time, folderRectNow(fs)) } // (folderSel is a field now: no smart cast)
    3 -> ed.cutDraft?.let { rectBox(RectF(-it.ox.toFloat(), -it.oy.toFloat(), (it.w - it.ox).toFloat(), (it.h - it.oy).toFloat())) } // the pending frame; a pulled left / top edge sits left of / above the page origin
    6 -> run {
        val layer = cut.layer ?: return@run null
        val tr = cut.transformFor(layer, cut.time)
        val c = Offset(cut.w / 2f, cut.h / 2f)
        val sx = tr.scale * layer.mediaScale
        val a = tr.rotation + layer.mediaRotation
        rectBox(RectF(0f, 0f, cut.w.toFloat(), cut.h.toFloat())).map { point ->
            c + rot(Offset((point.x - c.x) * sx, (point.y - c.y) * sx), a) + Offset(tr.x + layer.mediaX, tr.y + layer.mediaY)
        }
    }
    5 -> run {
        val layer = cut.layer
        val picked = ed.refSel
        val ink = if (picked != null && layer?.cels?.firstOrNull()?.strokes?.any { it === picked } == true) picked else null // handles only on the picked image
        val path = ink?.data?.toString(Charsets.UTF_8)
        if (ink == null || path == null) null else {
            val dimensions = ReferenceBitmapCache.dimensions(path) ?: return@run null
            val m = android.graphics.Matrix().apply { setValues(ink.m ?: FloatArray(9)) }
            rectBox(RectF(0f, 0f, dimensions.first.toFloat(), dimensions.second.toFloat()), m)
        }
    }
    4 -> {
        val layer = cut.layer
        if (layer == null) null else {
            val adjacentCel = layer.adjacentCel(cut.time, ed.outOfPegSide)
            if (adjacentCel == null) null else {
                val pose = ed.referencePose(adjacentCel)
                val c = Offset(cut.w / 2f, cut.h / 2f)
                rectBox(RectF(0f, 0f, cut.w.toFloat(), cut.h.toFloat())).map { p ->
                    val sx = pose.scaleX * if (pose.flipX) -1f else 1f
                    val sy = pose.scaleY * if (pose.flipY) -1f else 1f
                    c + gRot(Offset((p.x - c.x) * sx, (p.y - c.y) * sy), pose.rotation) + Offset(pose.x, pose.y)
                }
            }
        }
    }
    else -> null
}

internal fun CanvasCtx.paintClip(): IntArray? {
    val s = ed.sel ?: return null
    if (!ed.paintInSel || ed.xform != null) return null
    if (clipCache[0] !== s) { clipCache[0] = s; clipCache[1] = selRuns(s) }
    return (clipCache[1] as IntArray).takeIf { it.isNotEmpty() }
}

/** Starts a handle drag when the point lies on a handle of the active box. Tapping a reference image auto-selects its own layer. */
internal fun CanvasCtx.gDown(sp: Offset, slop: Float, allowMove: Boolean): Boolean {
    if (!cut.playing && ed.cutDraft == null) {
        // A handle of the picked image wins over any other image below the finger; otherwise the topmost image under the finger is picked
        // (and its layer selected), whichever reference layer it belongs to.
        var keepPicked = false
        val cl0 = cut.layer; val picked0 = ed.refSel
        if (cl0 != null && cl0.kind == 5 && cl0.visible && !cl0.locked && picked0 != null && cl0.cels.firstOrNull()?.strokes?.any { it === picked0 } == true) {
            val bx = gBox(5)
            if (bx != null) { val hh = hitHandle(bx.map { toScr(it) }, sp, slop, slop + 60f); keepPicked = hh != H_NONE && hh != H_MOVE }
        }
        if (!keepPicked) {
            for (layer in cut.layers.asReversed()) {
                if (layer.kind != 5 || !layer.visible || layer.locked) continue
                val k = refInkAt(layer, sp)
                if (k != null) { cut.layerId = layer.id; ed.refSel = k; break }
            }
        }
    }
    val ctx = gCtx(); if (ctx < 0) return false
    if (ctx == 0 && ed.xform == null && (ed.selOp != 0 || selModHeld)) return false // adding to / erasing from the selection: a new outline may start inside the old box
    val box = gBox(ctx) ?: return false
    val handleSlop = if (ctx == 3) max(slop, 38f) else slop
    val h = hitHandle(box.map { toScr(it) }, sp, handleSlop, handleSlop + 60f)
    if (h == H_NONE) return false
    if (h == H_MOVE && !(ctx == 0 || ctx == 7 || ctx == 5 || (ctx == 4 && allowMove) || (ctx == 2 && allowMove) || (ctx == 6 && allowMove))) return false // selection and Out of Peg move directly; Camera has its own nudge path
    if (ctx == 3 && h !in 0..7) return false // Cut: every corner and edge handle resizes it (the page origin stays at the top-left)
    if (ctx == 0 && ed.xform == null) { beginTransform(ed, cut); if (ed.xform == null) return false }
    val b0 = gBox(ctx) ?: return false
    gz.ctx = ctx; gz.h = h; gz.d0 = toDoc(sp.x, sp.y, applyLayerGroup = ctx != 3); gz.box0 = b0; gz.snap = null
    val t = cut.time
    when (ctx) {
        3 -> ed.cutDraft?.let { gz.w0 = it.w; gz.h0 = it.h; gz.ox0 = it.ox; gz.oy0 = it.oy }
        0 -> gz.m0 = Matrix(ed.xform!!.mat)
        7 -> gz.m0 = Matrix(ed.vecXf!!.mat)
        1 -> cut.layer?.cam?.let { c -> gz.x0 = c.x(t, cut.w); gz.y0 = c.y(t, cut.h); gz.s0 = c.sc(t); gz.r0 = c.rot(t); gz.w0 = c.w; gz.h0 = c.h; gz.snap = cut.snap() }
        2 -> folderSel?.let { f -> val tr = f.transformAt(t); gz.x0 = tr.x; gz.y0 = tr.y; gz.s0 = tr.scale; gz.r0 = tr.rotation; gz.folder = f; gz.snap = cut.snap() }
        4 -> cut.layer?.let { l -> gz.referenceCel = l.adjacentCel(cut.time, ed.outOfPegSide); gz.reference0 = ed.referencePose(gz.referenceCel) }
        6 -> cut.layer?.let { l ->
            gz.x0 = l.mediaX; gz.y0 = l.mediaY; gz.s0 = l.mediaScale; gz.r0 = l.mediaRotation
            gz.folder = l
            gz.snap = cut.snap()
        }
        5 -> cut.layer?.let { l ->
            gz.referenceLayer = l
            val picked = ed.refSel
            val ink = if (picked != null && l.cels.firstOrNull()?.strokes?.any { it === picked } == true) picked else null
            gz.referenceInk = ink
            gz.referenceMatrix0 = ink?.m?.copyOf()
        }
    }
    return true
}

internal fun CanvasCtx.gMove(sp: Offset) {
    if (gz.h == H_NONE) return
    val d = toDoc(sp.x, sp.y, applyLayerGroup = gz.ctx != 3); val t = cut.time
    when (gz.ctx) {
        3 -> ed.cutDraft?.let { dr ->
            // Which side the handle is on, read from where it sits on the box (corners 0..3 clockwise from the top-left, edges 4..7 between them): -1 left / top, +1 right / bottom, 0 = this axis is not touched.
            val bx = gz.box0
            val hp = if (gz.h < 4) bx[gz.h] else Offset((bx[gz.h - 4].x + bx[(gz.h - 3) % 4].x) / 2f, (bx[gz.h - 4].y + bx[(gz.h - 3) % 4].y) / 2f)
            val mx = (bx[0].x + bx[2].x) / 2f; val my = (bx[0].y + bx[2].y) / 2f
            val sideX = if (hp.x > mx + 1f) 1 else if (hp.x < mx - 1f) -1 else 0
            val sideY = if (hp.y > my + 1f) 1 else if (hp.y < my - 1f) -1 else 0
            // Dragging a handle outwards makes the Cut bigger whichever side it is on. A left / top handle also moves the page's own left / top edge (dr.ox / dr.oy),
            // so the content is shifted by that amount when the settings are confirmed; the right / bottom edge stays where it was.
            val dx = (d.x - gz.d0.x) * sideX; val dy = (d.y - gz.d0.y) * sideY
            val resizeX = sideX != 0
            val resizeY = sideY != 0
            if (cut.lockA && resizeX && resizeY) {
                when {
                    cut.lockW && !cut.lockH -> dr.changeH(gz.h0 + dy.roundToInt())
                    cut.lockH && !cut.lockW -> dr.changeW(gz.w0 + dx.roundToInt())
                    abs(dx) >= abs(dy) -> dr.changeW(gz.w0 + dx.roundToInt())
                    else -> dr.changeH(gz.h0 + dy.roundToInt())
                }
            } else {
                if (resizeX) dr.changeW(gz.w0 + dx.roundToInt())
                if (resizeY) dr.changeH(gz.h0 + dy.roundToInt())
            }
            // The edge that moved is the one the handle sits on: the offset follows the size that was actually applied (locks and limits may have refused part of the drag).
            // With Stretch on the whole drawing is scaled instead, so nothing is offset.
            if (!dr.stretch) {
                if (sideX < 0) dr.ox = gz.ox0 + (dr.w - gz.w0)
                if (sideY < 0) dr.oy = gz.oy0 + (dr.h - gz.h0)
            }
        }
        6 -> {
            val layer = gz.folder ?: return
            val op = gizmoOp(gz.h, gz.box0, gz.d0, d, true)
            val c = Offset(cut.w / 2f, cut.h / 2f)
            val mapped = op.m.mapOf(c + Offset(gz.x0, gz.y0))
            val tr = cut.transformFor(layer, t)
            // Media translation is expressed in document axes. The renderer applies
            // the folder transform to the page geometry, but keeps the layer offset
            // as a document-space translation, so invert only that translation here.
            layer.mediaX = mapped.x - c.x - tr.x
            layer.mediaY = mapped.y - c.y - tr.y
            if (gz.h != H_MOVE) layer.mediaScale = (gz.s0 * op.sx).coerceIn(0.05f, 20f)
            if (gz.h == H_ROT) { val rot = gz.r0 + op.dRot; layer.mediaRotation = if (ed.rotationSnap) (rot / 30f).roundToInt() * 30f else rot } // magnet: absolute 30-degree steps, like every other transform
        }
        5 -> {
            val ink = gz.referenceInk; val base = gz.referenceMatrix0
            if (ink != null && base != null) {
                val op = gizmoOp(gz.h, gz.box0, gz.d0, d, ed.xfLock)
                val original = android.graphics.Matrix().apply { setValues(base) }
                val result = android.graphics.Matrix().apply { setConcat(op.m, original) }
                if (gz.h == H_ROT && ed.rotationSnap) {
                    val values = FloatArray(9); result.getValues(values)
                    val angle = Math.toDegrees(atan2(values[Matrix.MSKEW_Y], values[Matrix.MSCALE_X]).toDouble()).toFloat()
                    val snapped = (angle / 30f).roundToInt() * 30f
                    val center = (gz.box0[0] + gz.box0[2]) / 2f
                    result.postRotate(snapped - angle, center.x, center.y)
                }
                val target = ink.m ?: return
                result.getValues(target)
                gz.referenceLayer?.let { it.imageRevision++ }
                tick++
            }
        }
        4 -> gz.referenceCel?.let { refCel ->
            val p0 = gz.reference0
            val op = gizmoOp(gz.h, gz.box0, gz.d0, d, ed.xfLock)
            val c = Offset(cut.w / 2f, cut.h / 2f)
            val moved = op.m.mapOf(c + Offset(p0.x, p0.y)) - c
            val sx = (p0.scaleX * op.sx).coerceIn(0.05f, 20f)
            val sy = (p0.scaleY * op.sy).coerceIn(0.05f, 20f)
            val rot = p0.rotation + op.dRot
            ed.setReferencePose(refCel, p0.copy(x = moved.x, y = moved.y, scaleX = sx, scaleY = sy, rotation = if (ed.rotationSnap) (rot / 30f).roundToInt() * 30f else rot))
        }
        0 -> ed.xform?.let { x ->
            val op = gizmoOp(gz.h, gz.box0, gz.d0, d, ed.xfLock)
            val m = Matrix(gz.m0); m.postConcat(op.m)
            if (gz.h == H_ROT && ed.rotationSnap) {
                val values = FloatArray(9); m.getValues(values)
                val angle = Math.toDegrees(atan2(values[Matrix.MSKEW_Y], values[Matrix.MSCALE_X]).toDouble()).toFloat()
                val snapped = (angle / 30f).roundToInt() * 30f
                val center = (gz.box0[0] + gz.box0[2]) / 2f
                m.postRotate(snapped - angle, center.x, center.y)
            }
            x.mat.set(m); x.rev++
        }
        7 -> ed.vecXf?.let { x ->
            val op = gizmoOp(gz.h, gz.box0, gz.d0, d, ed.xfLock)
            val m = Matrix(gz.m0); m.postConcat(op.m)
            if (gz.h == H_ROT && ed.rotationSnap) {
                val values = FloatArray(9); m.getValues(values)
                val angle = Math.toDegrees(atan2(values[Matrix.MSKEW_Y], values[Matrix.MSCALE_X]).toDouble()).toFloat()
                val center = (gz.box0[0] + gz.box0[2]) / 2f
                m.postRotate((angle / 30f).roundToInt() * 30f - angle, center.x, center.y)
            }
            x.mat.set(m); x.rev++
        }
        1 -> cut.layer?.cam?.let { cam ->
            val uni = ed.xfLock || cam.lockA
            val op = gizmoOp(gz.h, gz.box0, gz.d0, d, uni, cam.lockW, cam.lockH)
            val c1 = op.m.mapOf(Offset(gz.x0, gz.y0))
            if (gz.h == H_ROT) {
                val angle = gz.r0 + op.dRot
                setKey(cam.rs, t, if (ed.rotationSnap) (angle / 30f).roundToInt() * 30f else angle, ed.interp, ed.ease)
            }
            else if (gz.h != H_MOVE) {
                if (abs(op.sx - op.sy) < 1e-4f) { // proportional: the frame scale key changes, the frame size stays
                    if (cam.w != gz.w0) cam.w = gz.w0; if (cam.h != gz.h0) cam.h = gz.h0
                    setKey(cam.ss, t, (gz.s0 * op.sx).coerceIn(0.05f, 20f), ed.interp, ed.ease)
                } else { // stretch: the frame's own width / height change (same fields as the Camera frame panel)
                    if (cam.stretchedFrom == null) cam.stretchedFrom = gz.w0 to gz.h0
                    cam.w = (gz.w0 * op.sx).roundToInt().coerceIn(16, 8192); cam.h = (gz.h0 * op.sy).roundToInt().coerceIn(16, 8192)
                }
            }
            setKey(cam.xs, t, c1.x, ed.interp, ed.ease); setKey(cam.ys, t, c1.y, ed.interp, ed.ease)
        }
        2 -> gz.folder?.let { f ->
            val op = gizmoOp(gz.h, gz.box0, gz.d0, d, true) // folder scale is uniform
            val c = Offset(cut.w / 2f, cut.h / 2f)
            val p = op.m.mapOf(c + Offset(gz.x0, gz.y0)) - c
            setKey(f.transformX, t, p.x, ed.interp, ed.ease); setKey(f.transformY, t, p.y, ed.interp, ed.ease)
            if (gz.h == H_ROT) {
                val angle = gz.r0 + op.dRot
                setKey(f.transformRotation, t, if (ed.rotationSnap) (angle / 30f).roundToInt() * 30f else angle, ed.interp, ed.ease)
            }
            else if (gz.h != H_MOVE) setKey(f.transformScale, t, (gz.s0 * op.sx).coerceIn(0.05f, 20f), ed.interp, ed.ease)
        }
    }
    tick++
}

internal fun CanvasCtx.gUp() {
    if (gz.ctx == 1 || gz.ctx == 2 || gz.ctx == 6) gz.snap?.let { cut.pushStruct(it) }
    if (gz.ctx == 5) { val ink = gz.referenceInk; val before = gz.referenceMatrix0; if (ink != null && before != null) gz.referenceLayer?.let { cut.pushReferenceMatrix(it, ink, before) } }
    gz.h = H_NONE; gz.snap = null; gz.folder = null; gz.referenceInk = null; gz.referenceLayer = null; gz.referenceMatrix0 = null; tick++
}

// ---------- Trajectory line of the selected Camera layer / Transformation folder (see Trajectory.kt) ----------
internal fun CanvasCtx.trajNow(): Trajectory? {
    if (cut.playing || ed.cutDraft != null || ed.xform != null || ed.vecXf != null) return null
    val cam = cut.layer?.takeIf { it.kind == 2 }?.cam
    if (cam != null) return Trajectory.forCamera(cam, cut)
    val f = folderSel ?: return null
    return Trajectory.forFolder(f, cut, folderRectNow(f))
}

/** Pen down on a bezier handle or on the line: takes the gesture (kind 33). A tap selects the line / picks the segment, a drag on a selected line bends the segment. */
internal fun CanvasCtx.trajDown(ev: MotionEvent): Boolean {
    val tr = trajNow() ?: return false
    if (!tr.hasPath) return false
    val sp = Offset(ev.x, ev.y)
    val slop = 28f
    var seg = -1; var tf = 0f
    if (ed.trajOn) for (s in 0 until tr.segmentCount) { // a bezier handle (the picked segment's, and every bent one) wins over the line
        val bend = tr.bendOf(s)
        if (s != ed.trajSeg && abs(bend.x) <= 0.05f && abs(bend.y) <= 0.05f) continue
        val th = tr.handleTime(s) ?: continue
        if ((toScr(tr.pos(th)) - sp).getDistance() <= slop * 1.3f) { seg = s; tf = th; break }
    }
    if (seg < 0) {
        val n = tr.nearest(sp) { toScr(it) } ?: return false
        if (n.third > slop) { if (ed.trajOn) { ed.trajOn = false; ed.trajSeg = -1 }; return false } // a pen-down elsewhere deselects the line and works as before
        seg = n.first; tf = n.second
    }
    val e = tr.easedAt(seg, tf)
    tg.seg = seg; tg.tf = tf; tg.pos = tr.pos(tf); tg.bend = tr.bendOf(seg)
    tg.w = (2f * e * (1f - e)).coerceAtLeast(0.3f) // how much of the bend the grabbed point carries (0.5 at the handle)
    tg.snap = cut.snap(); tg.changed = false
    st.kind = 33
    return true
}

internal fun CanvasCtx.trajMove(d: Offset) {
    if (!st.farScr) return // still a tap
    val tr = trajNow() ?: return
    if (!ed.trajOn) {
        // not selected: a drag that starts on a Camera path moves the camera exactly as before; the folder has its own handles
        if (cut.layer?.kind == 2) {
            st.kind = 9; st.snap = tg.snap; st.last = st.start
            cut.layer?.cam?.let { camNudge(ed, cut, it, cut.time, d.x - st.last.x, d.y - st.last.y, 1f, 0f) }
            st.last = d
        } else st.kind = 0
        return
    }
    val seg = tg.seg
    if (seg !in 0 until tr.segmentCount || tr.typeOf(seg) == 0) return // a hold does not travel, so there is nothing to bend
    tr.setBend(seg, tg.bend + (d - tg.pos) / tg.w) // the bend is measured from where the drag began, so it never drifts
    tg.changed = true; ed.trajSeg = seg
    tick++
}

internal fun CanvasCtx.trajUp() {
    val tapped = !st.farScr
    if (!ed.trajOn) { if (tapped) { ed.trajOn = true; ed.trajSeg = -1 }; tg.snap = null; return }
    if (tg.changed) tg.snap?.let { cut.pushStruct(it) }
    if (tg.changed || tapped) ed.trajSeg = tg.seg // a tap on a point of the selected line picks its segment: the handle shows, drag it (or the line) to bend
    tg.snap = null; tg.changed = false
    tick++
}

internal fun CanvasCtx.feedEv(ev: MotionEvent, s: Session) {
    for (h in 0 until ev.historySize) {
        val d = toDoc(ev.getHistoricalX(h), ev.getHistoricalY(h))
        s.feed(d.x, d.y, ev.getHistoricalPressure(h), ev.getHistoricalAxisValue(MotionEvent.AXIS_TILT, h), ev.getHistoricalAxisValue(MotionEvent.AXIS_ORIENTATION, h), ev.getHistoricalEventTime(h))
    }
    val d = toDoc(ev.x, ev.y)
    s.feed(d.x, d.y, ev.pressure, ev.getAxisValue(MotionEvent.AXIS_TILT), ev.getAxisValue(MotionEvent.AXIS_ORIENTATION), ev.eventTime)
}

internal fun CanvasCtx.commitOp(l: Layer, ink: Ink) {
    val cel = cut.ensureCelUniform(l); val ts = TileCache.get(cel.strokes)
    ts.stamp(ink); cut.commit(cel, ink); ts.count = cel.strokes.size
}
