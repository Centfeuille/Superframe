package com.example.inbetween

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.runtime.*
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal fun rot(o: Offset, deg: Float): Offset {
    val r = Math.toRadians(deg.toDouble()); val c = cos(r).toFloat(); val s = sin(r).toFloat()
    return Offset(o.x * c - o.y * s, o.x * s + o.y * c)
}

internal fun DrawScope.drawPoly(pts: List<Offset>, closed: Boolean, color: Color, w: Float) {
    if (pts.size < 2) return
    val p = Path().apply { moveTo(pts[0].x, pts[0].y); for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y); if (closed) close() }
    drawPath(p, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
internal fun PerspectiveIconButton(
    icon: ImageVector,
    description: String,
    active: Boolean,
    onHoverText: (String) -> Unit,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    val hoverCallback by rememberUpdatedState(onHoverText)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(34.dp).pointerInput(description) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    when (event.type) {
                        PointerEventType.Enter -> hoverCallback(description)
                        PointerEventType.Exit -> hoverCallback("")
                    }
                }
            }
        }
    ) {
        Box(Modifier.size(24.dp)) {
            Icon(icon, contentDescription = description, tint = if (active) MaterialTheme.colorScheme.primary else Color.White, modifier = Modifier.size(19.dp).align(Alignment.Center))
            if (description.contains("30 degrees")) Text("30°", color = Color.White, fontSize = 7.sp, modifier = Modifier.align(Alignment.BottomEnd).background(Color(0xDD202124), androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).padding(horizontal = 1.dp))
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DrawingCanvas(ed: Editor, cut: Cut, modifier: Modifier = Modifier) {
    val cv = remember(ed) { CanvasCtx(ed, cut) }
    cv.cut = cut
    with(cv) {
        dw = cut.w.toFloat(); dh = cut.h.toFloat()
        vecCtx = androidx.compose.ui.platform.LocalContext.current
        view = androidx.compose.ui.platform.LocalView.current
        val purple = MaterialTheme.colorScheme.primary
        LaunchedEffect(keyBump) {
            if (keyBump > 0) {
                AppHaptics.tick(view)
                keyBumpAnim.snapTo(1f)
                keyBumpAnim.animateTo(0f, androidx.compose.animation.core.tween(220))
            }
        }
        val videoLayers by remember(cut) {
            derivedStateOf { cut.layers.filter { it.kind == 7 && it.visible && it.mediaUri.isNotBlank() } }
        }
        // cut.time changes on every playback tick. derivedStateOf only invalidates this composable
        // when crossing a video clip's active/inactive boundary, avoiding a full recomposition per frame.
        val videoActive by remember(cut) {
            derivedStateOf {
                val t = cut.time
                cut.layers.any { it.kind == 7 && it.visible && it.mediaUri.isNotBlank() &&
                    t >= it.mediaStartFrame && t < it.mediaStartFrame + it.mediaFrames(cut.fps) }
            }
        }
        // GPU layer compositor (GlLayers.kt): layers [0, glK) are drawn by OpenGL in a plane below this Canvas. Compose only skips
        // what the plane really shows (glSkip / glSkipOnion), so a transition can double-draw a layer for a frame but never lose one.
        val glK = gpuPlan(cut, ed)
        val glSkip = if (glK > 0) minOf(glK, GpuLayers.shownK).coerceAtLeast(0) else 0
        val glSkipOnion = glK >= 0 && GpuLayers.shownOnion
        // Page and Behind grid live in their own planes below the video / GPU layers whenever either is in use.
        val planes = videoActive || glK >= 0 || GpuLayers.shownK >= 0
        val delPainter = rememberVectorPainter(Icons.Filled.Delete)
        sgx = if (ed.flipH) -1f else 1f; sgy = if (ed.flipV) -1f else 1f
        fit = if (box.width == 0) 1f else minOf(box.width / dw, box.height / dh)
        cx = box.width / 2f; cy = box.height / 2f

        LaunchedEffect(ed.onionFade, ed.onionOffScrub) {
            // Observe the playhead outside composition. A frame tick restarts only this small
            // effect instead of recomposing DrawingCanvas and rebuilding its local helpers.
            snapshotFlow { cut.time }.collectLatest {
                if (!ed.onionFade && !ed.onionOffScrub) { onionK.snapTo(1f); return@collectLatest }
                onionK.snapTo(if (ed.onionOffScrub) 0f else 1f)
                kotlinx.coroutines.delay(220)
                onionK.snapTo(1f)
                if (ed.onionFade) onionK.animateTo(0f, androidx.compose.animation.core.tween(500))
            }
        }

        LaunchedEffect(ed.tool, ed.selMode, ed.selWand, ed.lineShape, ed.bezHandles) { preSel = emptyList(); preShape = emptyList(); poly.clear(); pend = null; bez = null; liveOn = false; thr = -1 }

        SideEffect { ed.refPinProvider = { pinMatrix() } }
        DisposableEffect(ed) { onDispose { ed.refPinProvider = null } }
        // ----- transform handles: selection / camera / Transformation folder -----
        folderSel = cut.layers.firstOrNull { it.isGroup && it.id == cut.layerId && it.transformFolder }
        selRect = remember(ed.sel) { ed.sel?.let { maskBounds(it) } }
        // Folder content bounds: scanned once per cel on a background thread and cached (the old code rescanned a full bitmap on every scrubbed frame).
        scope = rememberCoroutineScope()
        LaunchedEffect(cut.w, cut.h) { celBounds.clear(); lastFolderRect[0] = null }
        selModHeld = false // Shift / Alt / Ctrl held on a keyboard while the pen goes down: the selection tools then add / erase instead of grabbing the old handles

        val base: DrawTransform.() -> Unit = {
            translate(cx + ed.vOff.x, cy + ed.vOff.y); rotate(ed.vRot, Offset.Zero)
            scale(fit * ed.vScale * sgx, fit * ed.vScale * sgy, Offset.Zero); translate(-dw / 2, -dh / 2)
        }

        // vector layers: strokes of the shown keyframe for the point-edit / cutter overlay
        val vecLayerNow = cut.layer?.takeIf { it.vector && it.visible && ((ed.tool == 0 && ed.vecMode == 2) || ed.tool == 2) && !cut.playing }
        val vecShowStrokes = remember(vecLayerNow, cut.time, ed.refAll, cut.layers.size, tick, ed.vecSel, ed.vecSelCels) { if (vecLayerNow == null) emptyList<VectorStroke>() else vecScope(cut, ed.refAll)?.strokes ?: emptyList<VectorStroke>() }

        // interpolation drag: the in-between of the previous and the current keyframe at the dragged position
        // (the Selection tool keeps the preview up: it picks, transforms, warps and displaces the preview lines)
        val vecPrevLayer = cut.layer?.takeIf { it.vector && it.visible && ed.vecMode == 3 && (ed.tool == 0 || ed.tool == 2 || ed.tool == 6) && !cut.playing }
        val vecJointsOn = vecPrevLayer != null && ed.tool == 2 && ed.vecDisplace // Displace on the preview: guide joints are shown and edited
        ed.vecXfBegin = { vecXfBeginNow() }; ed.vecXfApply = { vecXfApplyNow() }; ed.vecXfCancel = { vecXfCancelNow() }
        val vxNow = ed.vecXf
        LaunchedEffect(cut.layerId) { ed.trajOn = false; ed.trajSeg = -1 } // the trajectory line belongs to the camera / folder it was picked on
        LaunchedEffect(ed.tool, ed.vecMode) { if (ed.tool != 6 || ed.vecMode != 3) { vecRsPrev = null; vecRsCur = null; vecRsOrig.clear(); ed.vecReshapeLive = null } } // a Reshape stroke that never got its pen-up (another finger, a tool switch) must not keep the preview frozen
        LaunchedEffect(vxNow) { if (vxNow != null) snapshotFlow { vxNow.rev }.collect { vecXfRefresh() } }
        LaunchedEffect(cut.time, ed.tool, cut.layerId, vxNow) { if (vxNow != null && (ed.tool != 2 || vecXfCtx[0] != cut.time || vecXfCtx[1] != cut.layerId)) vecXfCancelNow() }
        val vecPreviewCfg = vecPrevLayer?.let { layer -> guideSourceFor(layer)?.first?.vecCfg }
        val vecPreviewKeys = arrayOf<Any?>(vecPrevLayer, cut.time, ed.vecDragT, ed.vecDragFixed, ed.vecPlaceAll, ed.vecPlaceLines, ed.vecPlaceSteps, vecJointsOn, ed.vecLockWeight, ed.vecSmoothAll, ed.vecSmoothLines, ed.vecSmoothCorner, ed.vecDragTLines, ed.series.active, ed.series.rev, ed.series.pos, vecPrevLayer?.cels?.size, vecPreviewCfg, tick, ed.vecSel, ed.vecSelCels, ed.selCels.toList())
        val vecPreview = remember(*vecPreviewKeys) {
            val pl = vecPrevLayer
            val fixedCtx = Pair(cut.time, pl)
            if (vecFixedCtx[0] != fixedCtx) { vecFixedCtx[0] = fixedCtx; ed.vecFixedAll.clear(); ed.vecFixedLines.clear() } // another frame: Fixed pins the preview where it is there
            if (pl == null) emptyList<VectorStroke>() else previewStrokes(pl, true, ed.inbetweenPlace())
        }
        // the unmoved interpolation (no joints, no manual transform): relative joints are measured from it, to be drawn where they are
        val vecPreviewBase = remember(*vecPreviewKeys) {
            val pl = vecPrevLayer
            if (pl == null || !vecJointsOn || vecPreviewCfg?.guideJoints?.any { it.rel } != true) emptyList<VectorStroke>() else {
                val p = ed.inbetweenPlace()
                previewStrokes(pl, false, p?.let { InbetweenPlace(it.fixed, Aff.ID, emptyMap(), it.lockWeight, it.smoothAll, it.smoothLines, it.tLines, fixedAt = it.fixedAt, fixedAtLines = it.fixedAtLines, cornerRad = it.cornerRad, adapt = it.adapt) })
            }
        }

        vecPreviewRef[0] = vecPreview
        ed.vecPreviewNow = vecPreview
        val vecGuideSourceCel = vecPrevLayer?.let { layer -> guideSourceFor(layer)?.first }

        // selection tool, Displace: the selection as it will look once the joints are applied
        val vecDisplaceWarped = remember(vecShowStrokes, ed.tool, ed.vecDisplace, ed.vecDisplaceJoints, ed.vecSel, ed.vecPoints) {
            if (ed.tool != 2 || !ed.vecDisplace || ed.vecDisplaceJoints.isEmpty() || ed.vecSel.isEmpty()) emptyList<Warped>() else {
                val picked = ed.vecSel.map { vecKeyStroke(it) }.toSet()
                displaceSelectionWarped(vecShowStrokes, ed.vecSel, ed.vecDisplaceJoints, !ed.vecPoints).filterIndexed { i, _ -> i in picked }
            }
        }
        vecDisplaceRef[0] = vecDisplaceWarped
        // selection tool, shape flip: the selected lines as they will look with the shapes of the other keyframe picked in the shape bar (Apply commits these same lines)
        val vecShapeShow = remember(ed.vecShapeCel, ed.vecSel, vecShowStrokes, ed.tool, ed.vecMode, vecPreview, ed.vecPreSel) {
            val sc = ed.vecShapeCel
            if (sc == null || ed.tool != 2) emptyList<VectorStroke>() else if (ed.vecMode == 3) VectorShapeFlip.previewOnPreview(cut, ed, sc) else VectorShapeFlip.preview(cut, ed, sc)
        }
        val vecDisplaceShow = remember(vecDisplaceWarped) { vecDisplaceWarped.map { it.stroke } }

        // selection tool AND brush tool: places where separate lines cross or touch without being joined (they shimmer); not while a drag is running.
        // The key holds the screen zoom (the reach is in screen pixels) and the edit counter, so the marks follow zoom and every committed stroke / undo.
        val vecGapBrush = ed.tool == 0 && ed.vecMode == 0 && !cut.playing && cut.layer?.let { it.vector && it.visible } == true
        val vecGapStrokes = remember(vecShowStrokes, vecGapBrush, cut.layerId, cut.time, ed.refAll, tick, cut.edits) {
            if (vecGapBrush) vecScope(cut, ed.refAll)?.strokes ?: emptyList<VectorStroke>() else vecShowStrokes
        }
        val vecGaps = remember(vecGapStrokes, ed.vecMergeRadius, ed.tool, vecLives != null, ed.vecMode, fit * ed.vScale, vecGapBrush) {
            if (!vecGapBrush && (ed.tool != 2 || vecLayerNow == null || vecLives != null || ed.vecMode == 3)) FloatArray(0) else VectorGaps.find(vecGapStrokes, (ed.vecMergeRadius / vecZoom()).coerceAtLeast(2f))
        }

        // line order onion skin: the next untraced line of the previous / next keyframe shimmers, with its anchors; a new line drawn over it takes those anchors
        val ghostLayer = cut.layer?.takeIf { it.vector && it.visible && !it.locked && ed.vecGhost && !cut.playing && ed.vecMode != 3 && ed.vecMode != 4 && ((ed.tool == 0 && ed.vecMode == 0) || ed.tool == 2 || ed.tool == 4) }
        val ghostPhase = if (ghostLayer != null) rememberInfiniteTransition(label = "ghost").animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "ghostPhase") else null
        val ghostStepState = remember(ghostPhase) { derivedStateOf { ((ghostPhase?.value ?: 0f) * 8f).toInt() } } // 8 steps a cycle: the shimmer redraws a few times a second, not every frame
        // the current keyframe's cel object, its revision and line count are keys: a merge / delete made with the selection tool swaps the cel without bumping `tick`
        val ghostCur = ghostLayer?.let { gl -> gl.cels.getOrNull(gl.indexAt(cut.time)) }
        val ghostData = remember(ghostLayer, cut.time, ed.vecGhostNext, ed.vecGhostPin, ed.vecGhostPinKey, tick, ed.vecAutoAnchor, ed.selCels.toList(), ghostCur, ghostCur?.vecRev, ghostCur?.strokes?.size, ed.vecSelCels) {
            val gl = ghostLayer
            val idx = gl?.indexAt(cut.time) ?: -1
            val cur = gl?.cels?.getOrNull(idx)
            val ref = if (gl != null && cur != null) LineGhost.reference(gl, idx, ed.vecGhostNext, ed) else null
            if (cur == null || ref == null) null else {
                val all = LineGhost.lines(ref)
                val open = LineGhost.unclaimed(all, cur.vectorStrokes(), 1f / vecZoom())
                val shown = LineGhost.shown(all, open, ed, LineGhost.key(gl, idx))
                val openIds = open.map { it.id }.toSet()
                // every line of the reference keyframe stays on the ghost: untraced ones in teal, traced ones in yellow-orange
                if (all.isEmpty()) null else GhostView(shown, open.filter { it.id != shown?.id }, all.filter { it.id !in openIds && it.id != shown?.id }, shown != null && shown.id !in openIds)
            }
        }

        val frame = CanvasFrame(
            cv = cv,
            purple = purple,
            planes = planes,
            glSkip = glSkip,
            glSkipOnion = glSkipOnion,
            delPainter = delPainter,
            base = base,
            vecLayerNow = vecLayerNow,
            vecShowStrokes = vecShowStrokes,
            vecPrevLayer = vecPrevLayer,
            vecJointsOn = vecJointsOn,
            vecPreview = vecPreview,
            vecPreviewBase = vecPreviewBase,
            vecGuideSourceCel = vecGuideSourceCel,
            vecDisplaceShow = vecDisplaceShow,
            vecShapeShow = vecShapeShow,
            vecGaps = vecGaps,
            ghostData = ghostData,
            videoLayers = videoLayers,
            videoActive = videoActive,
            ghostStepState = ghostStepState,
        )
        Box(modifier.clipToBounds()) {
            if (planes) {
                if (!ed.gridFront) Media3VideoGridBackground(cut, ed, box.width, box.height, fit)
                Media3VideoPageBackground(cut, ed, box.width, box.height, fit)
            }
            videoLayers.forEach { layer ->
                Media3VideoReferenceLayer(cut, ed, layer, box.width, box.height, fit, hidden = !videoActive && planes)
            }
            GlLayerPlane(cut, ed, box.width, box.height, fit) { onionK.value }
            Canvas(
                Modifier.fillMaxSize()
                .zIndex(2f)
                .clipToBounds()
                .onSizeChanged { box = it }
                .canvasPenInput(cv)
                .canvasHoverInput(cv)
                .canvasFingerInput(cv)
            ) {
                drawCanvasContent(frame)
            }
            CanvasOverlays(frame)
        }
    }
}

/** What the line ghost shows: the pinned (or first untraced) line [shown] that shimmers, the other untraced lines [open], and the traced ones [claimed]; [shownClaimed] = the shimmering line is already traced. */
class GhostView(val shown: VectorStroke?, val open: List<VectorStroke>, val claimed: List<VectorStroke>, val shownClaimed: Boolean)

/** The point of the polyline [poly] (x, y pairs; [closed] joins the last point to the first) nearest to ([x], [y]). */
internal fun curveNearest(poly: FloatArray, closed: Boolean, x: Float, y: Float): Offset {
    val n = poly.size / 2
    if (n == 0) return Offset(x, y)
    if (n == 1) return Offset(poly[0], poly[1])
    var best = Offset(poly[0], poly[1]); var bd = Float.MAX_VALUE
    val segs = if (closed) n else n - 1
    for (i in 0 until segs) {
        val ax = poly[i * 2]; val ay = poly[i * 2 + 1]
        val j = (i + 1) % n
        val dx = poly[j * 2] - ax; val dy = poly[j * 2 + 1] - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 < 1e-9f) 0f else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0f, 1f)
        val px = ax + dx * t; val py = ay + dy * t
        val dd = hypot(x - px, y - py)
        if (dd < bd) { bd = dd; best = Offset(px, py) }
    }
    return best
}
