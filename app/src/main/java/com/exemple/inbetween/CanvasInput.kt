@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.example.inbetween

import android.graphics.Matrix
import android.view.MotionEvent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

// The three input layers of the drawing canvas: S Pen (raw MotionEvents), pen / mouse hover, and fingers.

/** S Pen: raw MotionEvents give pressure, tilt and history; the side button and the eraser end are read here. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.canvasPenInput(cv: CanvasCtx): Modifier = with(cv) {
    this@canvasPenInput
            // ----- S Pen: raw MotionEvents give pressure, tilt and history -----
            .pointerInteropFilter { ev ->
                val tt = ev.getToolType(0)
                if ((tt != MotionEvent.TOOL_TYPE_STYLUS && tt != MotionEvent.TOOL_TYPE_ERASER) || cut.playing) return@pointerInteropFilter false
                val metrics = android.content.res.Resources.getSystem().displayMetrics
                val corrected = PenCalibration.correctedEvent(ev, metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat())
                val input = corrected ?: ev
                val handled = when (input.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> {
                        // Start a fresh trajectory on each entry into hover range.
                        val position = Offset(input.x, input.y)
                        hover = position; hoverLastPosition = position
                        hoverDirection = null; hoverDirectionAt = 0L
                        true
                    }
                    MotionEvent.ACTION_HOVER_MOVE -> {
                        val position = Offset(input.x, input.y)
                        hover = position
                        val previous = hoverLastPosition
                        val delta = previous?.let { position - it }
                        if (delta != null && delta.getDistance() >= 0.5f) {
                            val direction = delta / delta.getDistance()
                            val old = hoverDirection
                            val blended = old?.let { it * 0.55f + direction * 0.45f } ?: direction
                            val length = blended.getDistance()
                            hoverDirection = if (length > 0.0001f) blended / length else direction
                            hoverDirectionAt = android.os.SystemClock.uptimeMillis()
                        }
                        hoverLastPosition = position
                        true
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        // Android may send HOVER_EXIT immediately before ACTION_DOWN. Keep the
                        // last direction briefly so pen-down can still use the approach vector.
                        hover = null; hoverLastPosition = null
                        true
                    }
                    MotionEvent.ACTION_DOWN -> {
                        // Settings > Pen input > Side button: 0 nothing (default), 1 eraser, 2 eyedropper, 3 undo, 4 redo (while the button is held at pen-down)
                        val btn = AppSettings.penButton != 0 && tt == MotionEvent.TOOL_TYPE_STYLUS && (input.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
                        penBtnSwallow = false; penTouching = true
                        if (btn && AppSettings.penButton >= 3) {
                            if (AppSettings.penButton == 3) cut.undo() else cut.redo()
                            AppHaptics.tick(view)
                            penBtnSwallow = true; tick++
                        } else {
                            val tool = if (tt == MotionEvent.TOOL_TYPE_ERASER) 1 else if (btn && AppSettings.penButton == 1) 1 else if (btn && AppSettings.penButton == 2) 5 else ed.tool
                            penDown(input, tool); tick++
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> { if (!penBtnSwallow) penMove(input); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { penTouching = false; if (penBtnSwallow) penBtnSwallow = false else penUp(input); true }
                    else -> true
                }
                corrected?.recycle()
                handled
            }
}

/** Pen or mouse hovering above the screen: cursor position, and the minor axis of an ellipse / the handles of a Bezier curve follow it. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.canvasHoverInput(cv: CanvasCtx): Modifier = with(cv) {
    this@canvasHoverInput
            // ----- pen hovering above the screen: cursor preview; also sets the ellipse's minor axis -----
            .pointerInput(box, ed.flipH, ed.flipV) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        val c = ev.changes.firstOrNull() ?: continue
                        if (c.type == PointerType.Stylus || c.type == PointerType.Eraser || c.type == PointerType.Mouse) {
                            if (ev.type == PointerEventType.Exit) {
                                // Keep the last direction through the hover-to-contact transition.
                                hover = null; hoverLastPosition = null
                            } else {
                                hover = c.position
                                hoverLastPosition = c.position
                            }
                            val pe = pend
                            if (pe != null && ed.lineShape == 3 && ev.type != PointerEventType.Exit) { val d = toDoc(c.position.x, c.position.y); pend = minorFrom(pe, d) }
                            bez?.let { z -> if (ev.type != PointerEventType.Exit) { bez = bezSet(z, toDoc(c.position.x, c.position.y)) } }
                        }
                    }
                }
            }
}

/** Fingers: 1 = pan, 2 = pinch zoom / rotate, 3-finger drag = flip through drawings, 2-finger tap = undo, and the transform handles. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.canvasFingerInput(cv: CanvasCtx): Modifier = with(cv) {
    this@canvasFingerInput
            // ----- fingers: 1 = pan, 2 = pinch zoom / rotate, 3-finger drag = flip through drawings, 2-finger tap = undo -----
            .pointerInput(cut, box, ed.flipH, ed.flipV) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.type == PointerType.Stylus) return@awaitEachGesture
                    if (AppSettings.palmReject && (hover != null || penTouching)) return@awaitEachGesture // Settings > Pen input: fingers are ignored while the pen is near or touching
                    fingerTouches = listOf(down.position)
                    resetCue = false
                    var resetArmed = false
                    var refSeed: Ink? = null // the reference image this gesture started on (a finger on it moves it; a second finger turns the gesture into pinch / rotate of that image)
                    if (gDown(down.position, 38f, true)) { // a finger on an active transform handle drags it instead of panning
                        down.consume()
                        val pid = down.id
                        var toPinch = false
                        while (true) {
                            val e = awaitPointerEvent()
                            if (gz.ctx == 5 && e.changes.count { it.pressed } >= 2) { toPinch = true; e.changes.forEach { it.consume() }; break }
                            val ch = e.changes.firstOrNull { it.id == pid } ?: break
                            if (!ch.pressed) { ch.consume(); break }
                            fingerTouches = listOf(ch.position)
                            gMove(ch.position); ch.consume()
                        }
                        refSeed = if (toPinch) ed.refSel else null
                        gUp()
                        if (!toPinch) {
                            fingerTouches = emptyList()
                            return@awaitEachGesture
                        }
                    }
                    val ctr = Offset(cx, cy)
                    val t0 = System.currentTimeMillis()
                    var zt = 1f; var rt = 0f; var mv = 0f; var maxN = 0; var acc = 0f
                    var over = 0f // distance scrubbed past the last frame in this gesture
                    var camBefore: Snap? = null
                    var selectionPivot = Offset.Zero
                    var refGesture = false // two-finger gesture on a reference layer: transforms its images instead of the canvas view
                    var refList: List<Ink> = emptyList(); var refBefore: List<FloatArray> = emptyList(); var refLayerG: Layer? = null
                    val refG = Matrix() // the whole gesture so far (rotation / scale / drag), UNsnapped; the images show refBefore * refG with the magnet applied on top
                    do {
                        val ev = awaitPointerEvent()
                        val n = ev.changes.count { it.pressed }
                        maxN = max(maxN, n)
                        fingerTouches = ev.changes.filter { it.pressed }.map { it.position }
                        if (n == 2) {
                            val pair = ev.changes.filter { it.pressed }.take(2)
                            if (pair.size == 2 && ed.xform == null && cut.layer?.kind != 2 && !(cut.layer?.kind == 5 && cut.layer?.visible == true && cut.layer?.locked == false) && AppSettings.pinchReset && (pair[0].position - pair[1].position).getDistance() <= RESET_PINCH_DP.dp.toPx()) {
                                resetArmed = true
                                resetCue = true
                            } else if (resetArmed && pair.size == 2 && (pair[0].position - pair[1].position).getDistance() > RESET_PINCH_DP.dp.toPx() * 1.6f) {
                                resetArmed = false // the fingers were spread apart again: the reset is disengaged, lifting the fingers now leaves the view as it is
                                resetCue = false
                            }
                        }
                        if (n > 0) {
                            val z = ev.calculateZoom(); val r = ev.calculateRotation()
                            val pan = ev.calculatePan(); val c = ev.calculateCentroid()
                            if (n >= 3 && AppSettings.threeFingerScrub) {
                                val dd = pan.x + pan.y
                                acc += dd; glow = if (dd > 0.5f) 1 else if (dd < -0.5f) -1 else glow
                                val animatedLayer = cut.layers.firstOrNull { it.id == cut.layerId }?.takeIf { it.cam != null || (it.isGroup && it.transformFolder) }
                                val step = 48f
                                if (animatedLayer != null) {
                                    // On Camera / Transformation layers, the same canvas scrub walks the diamond-key times.
                                    val times = keyTimes(animatedLayer)
                                    if (times.isNotEmpty()) {
                                        var idx = times.indices.minByOrNull { abs(times[it] - cut.time) } ?: 0
                                        while (acc >= step && idx < times.lastIndex) {
                                            idx++; acc -= step; cut.time = times[idx]; ed.newFrameArmed = false; bumpDir = 1; keyBump++
                                        }
                                        while (acc <= -step && idx > 0) {
                                            idx--; acc += step; cut.time = times[idx]; ed.newFrameArmed = false; bumpDir = -1; keyBump++
                                        }
                                    }
                                } else {
                                    val flipPreviews = ed.series.flipping(ed, cut) // a preview of the interpolation bar is engaged: the scrub flips between the previews, not the frames
                                    if (flipPreviews) {
                                        while (acc >= step) { ed.series.flip(ed, 1); acc -= step; bumpDir = 1; keyBump++ }
                                        while (acc <= -step) { ed.series.flip(ed, -1); acc += step; bumpDir = -1; keyBump++ }
                                    }
                                    val l = cut.drawLayer?.takeUnless { flipPreviews }
                                    if (l != null && l.kind == 0 && l.cels.isNotEmpty()) {
                                        var idx = l.indexAt(cut.time).let { if (it < 0) l.cels.size - 1 else it }
                                        while (acc >= step) {
                                            if (idx < l.cels.size - 1) { idx++; ed.newFrameArmed = false; bumpDir = 1; keyBump++ }
                                            else {
                                                // Past the last frame: only a deliberate, sustained pull arms the new frame.
                                                over = (over + step).coerceAtMost(NEW_FRAME_PULL + step)
                                                if (over >= NEW_FRAME_PULL) ed.newFrameArmed = true
                                                newFramePull = (over / NEW_FRAME_PULL).coerceIn(0f, 1f)
                                            }
                                            acc -= step
                                        }
                                        while (acc <= -step && (over > 0f || idx > 0)) {
                                            acc += step
                                            if (over > 0f) {
                                                over = (over - step).coerceAtLeast(0f)
                                                if (over < NEW_FRAME_PULL) ed.newFrameArmed = false
                                                newFramePull = (over / NEW_FRAME_PULL).coerceIn(0f, 1f)
                                            } else { idx--; ed.newFrameArmed = false; bumpDir = -1; keyBump++ }
                                        }
                                        cut.playing = false; cut.time = l.startOf(idx)
                                    }
                                }
                                acc = acc.coerceIn(-step, step)
                                cut.playing = false
                            } else if (maxN < 3) {
                                if (n == 2) { zt *= z; rt += abs(r); mv += pan.getDistance() }
                                val xf = ed.xform
                                val selectedVideo = cut.layer?.takeIf { it.kind == 7 && it.visible && !it.locked }
                                val cam = cut.layer?.takeIf { it.kind == 2 }?.cam
                                val refLayer = cut.layer?.takeIf { it.kind == 5 && it.visible && !it.locked && !cut.playing }
                                if (refLayer != null && (n >= 2 || refGesture)) {
                                    // Reference layer: pinch / rotate / two-finger drag. On an image: only that image; on empty space: every image of the layer.
                                    if (n >= 2) {
                                        if (!refGesture) {
                                            refGesture = true; refLayerG = refLayer
                                            val hit = refSeed ?: refInkAt(refLayer, c)
                                            val all = cut.referenceInks(refLayer)
                                            val one = hit?.takeIf { h -> all.any { it === h } }
                                            refList = if (one != null) listOf(one) else all
                                            if (one != null) ed.refSel = one
                                            refBefore = refList.map { it.m?.copyOf() ?: FloatArray(9) }
                                        }
                                        if (z.isFinite() && z > 0f) {
                                            val cd = refLocal(refLayer, c); val pd = refLocal(refLayer, c + pan) - cd
                                            val rr = if (refLayer.refPinned) r else r * sgx * sgy
                                            refG.postRotate(rr, cd.x, cd.y); refG.postScale(z, z, cd.x, cd.y); refG.postTranslate(pd.x, pd.y)
                                            // Magnet (30 degree steps): one image snaps to an absolute angle around its own centre, several images
                                            // snap the gesture's total rotation around the fingers. The raw gesture keeps accumulating underneath,
                                            // so small turns are not swallowed by the snap.
                                            var corr = 0f; var pivot = cd
                                            if (ed.rotationSnap) {
                                                if (refList.size == 1) {
                                                    val b0 = refBefore.getOrNull(0)
                                                    val dims = refList[0].data?.toString(Charsets.UTF_8)?.let { ReferenceBitmapCache.dimensions(it) }
                                                    if (b0 != null && dims != null) {
                                                        val m0 = Matrix().apply { setValues(b0); postConcat(refG) }
                                                        val v0 = FloatArray(9); m0.getValues(v0)
                                                        val ang = Math.toDegrees(atan2(v0[Matrix.MSKEW_Y], v0[Matrix.MSCALE_X]).toDouble()).toFloat()
                                                        val ctrPt = floatArrayOf(dims.first / 2f, dims.second / 2f); m0.mapPoints(ctrPt)
                                                        corr = (ang / 30f).roundToInt() * 30f - ang; pivot = Offset(ctrPt[0], ctrPt[1])
                                                    }
                                                } else {
                                                    val gv = FloatArray(9); refG.getValues(gv)
                                                    val ang = Math.toDegrees(atan2(gv[Matrix.MSKEW_Y], gv[Matrix.MSCALE_X]).toDouble()).toFloat()
                                                    corr = (ang / 30f).roundToInt() * 30f - ang
                                                }
                                            }
                                            for ((i, ink) in refList.withIndex()) {
                                                val mv = ink.m ?: continue
                                                val b = refBefore.getOrNull(i) ?: continue
                                                val mat = Matrix().apply { setValues(b); postConcat(refG) }
                                                if (corr != 0f) mat.postRotate(corr, pivot.x, pivot.y)
                                                mat.getValues(mv)
                                            }
                                            refLayer.imageRevision++; tick++
                                        }
                                    }
                                } else if (selectedVideo != null) {
                                    if (camBefore == null) camBefore = cut.snap()
                                    val delta = screenDeltaToDoc(pan.x, pan.y)
                                    selectedVideo.mediaX += delta.x; selectedVideo.mediaY += delta.y
                                    if (n >= 2) {
                                        selectedVideo.mediaScale = (selectedVideo.mediaScale * z).coerceIn(0.05f, 20f)
                                        selectedVideo.mediaRotation += r
                                    }
                                } else if (xf != null) {
                                    val cd = toDoc(c.x, c.y); val pd = toDoc(c.x + pan.x, c.y + pan.y) - cd
                                    xf.mat.postRotate(r, cd.x, cd.y); xf.mat.postScale(z, z, cd.x, cd.y); xf.mat.postTranslate(pd.x, pd.y)
                                    selectionPivot = cd
                                    xf.rev++; tick++
                                } else if (cam != null) {
                                    if (camBefore == null) camBefore = cut.snap()
                                    val cd = toDoc(c.x, c.y); val pd = toDoc(c.x + pan.x, c.y + pan.y) - cd
                                    camNudge(ed, cut, cam, cut.time, pd.x, pd.y, z, r * sgx * sgy)
                                } else if (n >= 2 || AppSettings.onePan) {
                                    val ns = (ed.vScale * z).coerceIn(0.2f, 20f); val ze = ns / ed.vScale
                                    ed.vOff = c + pan + rot(ctr + ed.vOff - c, r) * ze - ctr
                                    ed.vRot += r; ed.vScale = ns
                                }
                            }
                        }
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                    glow = 0; newFramePull = 0f
                    fingerTouches = emptyList()
                    if (rt > 0.5f && ed.rotationSnap) {
                        cut.layer?.cam?.let { cam ->
                            val angle = cam.rot(cut.time)
                            setKey(cam.rs, cut.time, (angle / 30f).roundToInt() * 30f)
                        }
                        ed.xform?.let { x ->
                            val values = FloatArray(9); x.mat.getValues(values)
                            val angle = Math.toDegrees(atan2(values[Matrix.MSKEW_Y], values[Matrix.MSCALE_X]).toDouble()).toFloat()
                            val snapped = (angle / 30f).roundToInt() * 30f
                            x.mat.postRotate(snapped - angle, selectionPivot.x, selectionPivot.y); x.rev++
                        }
                    }
                    camBefore?.let { cut.pushStruct(it) }
                    refLayerG?.let { rl ->
                        if (refGesture) {
                            cut.pushReferenceMatrices(rl, refList, refBefore) // one undo step for the whole gesture
                            rl.imageRevision++
                        }
                    }
                    // Canvas view rotation is committed in 30-degree increments when the gesture ends.
                    if (rt > 0.5f && cut.layer?.kind != 7 && !refGesture) ed.vRot = (ed.vRot / 30f).roundToInt() * 30f
                    val dt = System.currentTimeMillis() - t0
                    if (maxN == 2 && resetArmed && !refGesture && ed.xform == null && cut.layer?.kind != 7) {
                        ed.resetView()
                    } else if (maxN == 2 && cut.layer?.kind != 7 && dt < 300 && mv < 14f && abs(ln(zt)) < 0.08f && rt < 7f) { when (AppSettings.twoFingerTap) { 1 -> cut.undo(); 2 -> cut.redo() } } // two-finger tap (Settings > Gestures: undo / redo / nothing)
                    resetCue = false
                }
            }
}
