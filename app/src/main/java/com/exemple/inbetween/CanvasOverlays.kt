@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.example.inbetween

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.BoxScope

// What sits on top of the main canvas: pen cursor, selection outline, ghost line, perspective panel and dialogs, vector and selection bars.

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun BoxScope.CanvasOverlays(f: CanvasFrame) {
    with(f) {
        with(cv) {
            val base = f.base // a local, so `{ base() }` inside the receiver lambdas resolves like it did before
            // Pen hover cursor in its own light layer: the pen reports hover hundreds of times a second, and as part of the big canvas above
            // every report re-drew the page, grid and all tiles (diagnostics 2026-11-15: ~20 frames/s of ~10 ms GPU while idle). No pointer input here.
            Canvas(Modifier.fillMaxSize().zIndex(3f)) {
                hover?.takeIf { !cut.playing }?.let { hp ->
                    val r = if (ed.tool == 0 || ed.tool == 1 || ed.tool == 4) max(ed.brush.size * fit * ed.vScale / 2f, 2f) else 8f
                    if (AppSettings.cueHoverCursor) { // the Gap fill / Grow read-out below is working feedback, not a cue: it stays
                        drawCircle(Color.White, r + 1f, hp, style = Stroke(3f))
                        drawCircle(Color.Black, r, hp, style = Stroke(1.5f))
                    }
                    if (thr >= 0) drawIntoCanvas { it.nativeCanvas.drawText("Gap fill ${thr}px   Grow ${st.grow}px", hp.x + 30f, hp.y - 30f, textPaint) }
                }
            }
            // Shimmering selection outline ("marching ants") in its own light layer: animating it must not redraw the page and every tile.
            val shimmer = remember { mutableFloatStateOf(0f) }
            val antsWhite = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; color = android.graphics.Color.WHITE } }
            val antsBlack = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; color = android.graphics.Color.BLACK } }
            LaunchedEffect(ed.sel != null) { while (ed.sel != null) { kotlinx.coroutines.delay(70); shimmer.floatValue = (shimmer.floatValue + 1f) % 10f } }
            LaunchedEffect(ed.sel) { // the outline is traced once per selection, off the UI thread
                val sl = ed.sel ?: return@LaunchedEffect
                if (sl.outlineState != 0) return@LaunchedEffect
                sl.outlineState = 1
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { sl.outline = runCatching { buildOutline(sl) }.getOrNull() }
                sl.outlineState = 2
            }
            Canvas(Modifier.fillMaxSize().zIndex(3f)) {
                val sl = ed.sel ?: return@Canvas
                val ph = shimmer.floatValue
                val xw = ed.xform
                if (xw != null && xw.mesh != null) return@Canvas // deformed: the grid points / pins show the shape
                val path = sl.outline ?: return@Canvas
                if (cut.playing) return@Canvas
                withTransform({ base() }) {
                    drawIntoCanvas { cv ->
                        val nc = cv.nativeCanvas
                        var z = 1f / (fit * ed.vScale).coerceAtLeast(0.0001f)
                        nc.save()
                        val gl = cut.layer
                        if (gl != null && gl.group >= 0 && xw == null) {
                            val tr = cut.transformFor(gl, cut.time)
                            nc.translate(dw / 2f + tr.x, dh / 2f + tr.y); nc.rotate(tr.rotation); nc.scale(tr.scale, tr.scale); nc.translate(-dw / 2f, -dh / 2f)
                            z /= tr.scale.coerceAtLeast(0.0001f)
                        }
                        if (xw != null) {
                            nc.concat(xw.mat)
                            val v = FloatArray(9); xw.mat.getValues(v)
                            z /= kotlin.math.sqrt(kotlin.math.abs(v[0] * v[4] - v[1] * v[3])).coerceAtLeast(0.0001f)
                        }
                        antsWhite.strokeWidth = 2.2f * z
                        antsBlack.strokeWidth = 2.2f * z
                        antsBlack.pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * z, 5f * z), ph * z)
                        nc.drawPath(path, antsWhite); nc.drawPath(path, antsBlack)
                        nc.restore()
                    }
                }
            }
            // Ghost inset: while the ghost line is partly or fully outside the visible canvas (zoom / pan), a small window in the
            // upper left frames the whole ghost line (same orientation as the canvas) with its anchors and the visible area.
            ghostData?.shown?.takeIf { box.width > 0 && box.height > 0 }?.let { ghostLine ->
                val gScr = ghostLine.points.map { toScr(Offset(it.x, it.y)) }
                val edge = 3f
                val cropped = gScr.any { it.x < edge || it.y < edge || it.x > box.width - edge || it.y > box.height - edge }
                if (cropped) {
                    val minX = gScr.minOf { it.x }; val maxX = gScr.maxOf { it.x }
                    val minY = gScr.minOf { it.y }; val maxY = gScr.maxOf { it.y }
                    val bw = (maxX - minX).coerceAtLeast(1f); val bh = (maxY - minY).coerceAtLeast(1f)
                    val asp = (bw / bh).coerceIn(0.4f, 2.5f)
                    val wDp = if (asp >= 1f) 170f else max(90f, 170f * asp)
                    val hDp = if (asp >= 1f) max(90f, 170f / asp) else 170f
                    val inCols = AnchorRanks(ghostLine.points)
                    val shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
                    Canvas(
                        Modifier.align(Alignment.TopStart).zIndex(3f).padding(start = 10.dp, end = 10.dp, bottom = 10.dp, top = (10f + ed.miniTlH).dp).size(wDp.dp, hDp.dp)
                            .background(Color(0xE6111827), shape)
                            .border(1.dp, Color(0x6622D3EE), shape)
                            .clipToBounds()
                    ) {
                        val pad = 12.dp.toPx()
                        val k = min((size.width - 2f * pad) / bw, (size.height - 2f * pad) / bh)
                        val ox = (size.width - bw * k) / 2f - minX * k
                        val oy = (size.height - bh * k) / 2f - minY * k
                        fun m(p: Offset) = Offset(p.x * k + ox, p.y * k + oy)
                        // the part of the page currently visible on the canvas
                        val v0 = m(Offset(0f, 0f))
                        drawRect(Color(0xFFFFC107), topLeft = v0, size = Size(box.width * k, box.height * k), style = Stroke(1.5.dp.toPx()))
                        // the ghost line
                        val path = Path()
                        gScr.forEachIndexed { i, q -> val mp = m(q); if (i == 0) path.moveTo(mp.x, mp.y) else path.lineTo(mp.x, mp.y) }
                        if (ghostLine.isClosed) path.close()
                        drawPath(path, Color(0xFF22D3EE), style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                        val np = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 14.dp.toPx(); typeface = android.graphics.Typeface.DEFAULT_BOLD; color = android.graphics.Color.WHITE }
                        // arrows: the way the line should be drawn (the drawn curve, mapped like the points)
                        val cl = VectorTessellator.centerline(ghostLine.points, ghostLine.isClosed)
                        val clScr = FloatArray(cl.size)
                        for (ci in 0 until cl.size / 2) { val q = m(toScr(Offset(cl[ci * 2], cl[ci * 2 + 1]))); clScr[ci * 2] = q.x; clScr[ci * 2 + 1] = q.y }
                        val insetArrows = LineGhost.arrowMarks(clScr, ghostLine.isClosed, LineGhost.runsForward(ghostLine), 44.dp.toPx())
                        val aS = 5.dp.toPx()
                        var ai = 0
                        while (ai + 3 < insetArrows.size) {
                            val ax = insetArrows[ai]; val ay = insetArrows[ai + 1]; val dx = insetArrows[ai + 2]; val dy = insetArrows[ai + 3]
                            val tri = Path().apply {
                                moveTo(ax + dx * aS, ay + dy * aS)
                                lineTo(ax - dx * aS * 0.7f - dy * aS * 0.8f, ay - dy * aS * 0.7f + dx * aS * 0.8f)
                                lineTo(ax - dx * aS * 0.7f + dy * aS * 0.8f, ay - dy * aS * 0.7f - dx * aS * 0.8f)
                                close()
                            }
                            drawPath(tri, Color(0xFF0B1220), style = Stroke(1.6.dp.toPx(), join = StrokeJoin.Round))
                            drawPath(tri, Color.White)
                            ai += 4
                        }
                        val npo = android.graphics.Paint(np).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 3.dp.toPx(); strokeJoin = android.graphics.Paint.Join.ROUND; color = android.graphics.Color.argb(230, 11, 18, 32) }
                        ghostLine.points.forEachIndexed { i, vp ->
                            if (vp.anchor > 0) { // every anchor point of the ghost line, with its number
                                val mp = m(gScr[i])
                                drawCircle(Color.White, 6.5.dp.toPx(), mp)
                                drawCircle(Color(inCols.color(vp.anchor)), 4.8.dp.toPx(), mp)
                                drawIntoCanvas { cv ->
                                    val label = vp.anchor.toString()
                                    cv.nativeCanvas.drawText(label, mp.x + 8.dp.toPx(), mp.y - 6.dp.toPx(), npo)
                                    cv.nativeCanvas.drawText(label, mp.x + 8.dp.toPx(), mp.y - 6.dp.toPx(), np)
                                }
                            }
                        }
                    }
                }
            }
            // The bar shows only the selected guide. Guide settings remain independent in Persp.
            val selectedPerspective = cut.layer?.takeIf { it.kind == 3 && it.visible && !cut.playing }?.persp
            if (selectedPerspective != null) {
                Column(Modifier.align(Alignment.TopStart).zIndex(3f).padding(start = 10.dp, top = (6f + ed.miniTlH).dp).background(Color(0xDD202124), androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(horizontal = 8.dp, vertical = 5.dp)) {
                    Text(
                        if (activePerspectiveGuide == 0) "HORIZON" else "PERPENDICULAR",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(start = 4.dp, bottom = 2.dp)
                    )
                    val kind = activePerspectiveGuide
                    val g = selectedPerspective.guide(kind)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PerspectiveIconButton(if (g.rotationUnlocked) Icons.Filled.LockOpen else Icons.Filled.Lock, if (g.rotationUnlocked) "Lock rotation" else "Unlock rotation about this guide's vanishing point", g.rotationUnlocked, { perspectiveHover = it }, { cut.record { g.rotationUnlocked = !g.rotationUnlocked } })
                        PerspectiveIconButton(Icons.Filled.RotateRight, if (g.rotationSnap30) "30-degree rotation lock is on" else "30-degree rotation lock is off; rotation is freeform", g.rotationSnap30, { perspectiveHover = it }, { cut.record { g.rotationSnap30 = !g.rotationSnap30 } })
                        PerspectiveIconButton(if (g.lockVpDistance) Icons.Filled.Lock else Icons.Filled.LockOpen, "Lock vanishing-point spacing", g.lockVpDistance, { perspectiveHover = it }, { cut.record { g.lockVpDistance = !g.lockVpDistance } })
                        PerspectiveIconButton(Icons.Filled.CameraAlt, "Camera horizontal field of view ${selectedPerspective.fovDegrees.roundToInt()} degrees; ${selectedPerspective.focalLengthMm.roundToInt()} mm equivalent", false, { perspectiveHover = it }, { fovValue = selectedPerspective.fovDegrees; fovText = "%.1f".format(java.util.Locale.US, fovValue); focalValue = selectedPerspective.focalLengthMm; focalText = "%.1f".format(java.util.Locale.US, focalValue); fovDialog = kind })
                        PerspectiveIconButton(if (selectedPerspective.vanishingPointMagnet) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, if (selectedPerspective.vanishingPointMagnet) "Vanishing-point magnetism on; VP rays override the horizon and perpendicular guides" else "Guide-line magnetism on; horizon and perpendicular lines override vanishing points", selectedPerspective.vanishingPointMagnet, { perspectiveHover = it }, { cut.record { selectedPerspective.vanishingPointMagnet = !selectedPerspective.vanishingPointMagnet } })
                        PerspectiveIconButton(Icons.Filled.Waves, "Curvilinear fisheye perspective", g.curvilinear, { perspectiveHover = it }, { cut.record { g.curvilinear = !g.curvilinear } })
                        PerspectiveIconButton(Icons.Filled.Tune, "Set curvilinear curvature strength", false, { perspectiveHover = it }, { curvatureStrengthValue = g.curvatureStrength; curvatureDialog = kind }, enabled = g.curvilinear)
                        PerspectiveIconButton(Icons.Filled.Add, "Set the number of curvilinear rays", false, { perspectiveHover = it }, { rayCountValue = g.curvilinearRayCount.toFloat(); raysDialog = kind }, enabled = g.curvilinear)
                        PerspectiveIconButton(Icons.Filled.Refresh, "Reset this guide", false, { perspectiveHover = it }, {
                            cut.record {
                                selectedPerspective.rotateGuide(kind, -g.rotation, ed.vpSel)
                                g.rotationUnlocked = false; g.rotationSnap30 = false; g.lockVpDistance = false; g.curvilinear = false; g.curvatureStrength = 1f; g.curvilinearRayCount = 24
                            }
                        })
                    }
                    // Keep a fixed-height hover label slot so showing/hiding text cannot move the buttons.
                    Box(Modifier.fillMaxWidth().height(16.dp)) {
                        if (perspectiveHover.isNotBlank()) Text(perspectiveHover, color = Color.White, fontSize = 10.sp, maxLines = 1)
                    }
                }
            }
            if (fovDialog >= 0 && selectedPerspective != null) {
                AlertDialog(
                    onDismissRequest = { fovDialog = -1 },
                    title = { Text("Camera lens") },
                    text = { Column {
                        NumberField(fovText, { value -> value.toFloatOrNull()?.let { f -> fovValue = f.coerceIn(4.1f, 170f); fovText = "%.1f".format(java.util.Locale.US, fovValue); focalValue = focalLengthForFov(fovValue); focalText = "%.1f".format(java.util.Locale.US, focalValue) } }, Modifier.fillMaxWidth(), label = "Horizontal FOV (degrees)", min = 4.1, max = 170.0)
                        Slider(value = fovValue, onValueChange = { fovValue = it; fovText = "%.1f".format(java.util.Locale.US, it); focalValue = focalLengthForFov(it); focalText = "%.1f".format(java.util.Locale.US, focalValue) }, valueRange = 4.1f..170f)
                        NumberField(focalText, { value -> value.toFloatOrNull()?.let { mm -> focalValue = mm.coerceIn(1.57f, 500f); fovValue = fovFromFocalLength(focalValue); fovText = "%.1f".format(java.util.Locale.US, fovValue); focalText = "%.1f".format(java.util.Locale.US, focalValue) } }, Modifier.fillMaxWidth(), label = "Focal length (mm)", min = 1.57, max = 500.0)
                        Text("Linked camera values for a 36 mm full-frame sensor. Changing focal length also scales vanishing-point offsets around the optical centre: longer focal lengths push them outward; shorter focal lengths pull them inward. The blue rays show the horizontal camera view cone.", fontSize = 12.sp)
                    } },
                    confirmButton = { TextButton(onClick = { val mm = focalText.toFloatOrNull()?.coerceIn(1.57f, 500f) ?: focalValue; cut.record { selectedPerspective.setFocalLength(mm) }; fovDialog = -1 }) { Text("Apply") } },
                    dismissButton = { TextButton(onClick = { fovDialog = -1 }) { Text("Cancel") } }
                )
            }
            if (curvatureDialog >= 0 && selectedPerspective != null) {
                val kind = curvatureDialog
                AlertDialog(
                    onDismissRequest = { curvatureDialog = -1 },
                    title = { Text("Curvilinear strength") },
                    text = { Column {
                        Text("${(curvatureStrengthValue * 100f).roundToInt()}%", fontSize = 16.sp)
                        Slider(value = curvatureStrengthValue, onValueChange = { curvatureStrengthValue = it }, valueRange = 0f..2f, steps = 19)
                        Text("Controls how strongly rays bow away from the guide. The guide axis and horizon stay straight; rays parallel to it remain straight.", fontSize = 12.sp)
                    } },
                    confirmButton = { TextButton(onClick = { val strength = curvatureStrengthValue; cut.record { selectedPerspective.guide(kind).curvatureStrength = strength }; curvatureDialog = -1 }) { Text("Apply") } },
                    dismissButton = { TextButton(onClick = { curvatureDialog = -1 }) { Text("Cancel") } }
                )
            }
            if (raysDialog >= 0 && selectedPerspective != null) {
                val kind = raysDialog
                AlertDialog(
                    onDismissRequest = { raysDialog = -1 },
                    title = { Text("Curvilinear ray count") },
                    text = { Column {
                        Text("${rayCountValue.roundToInt().coerceIn(8, 48)} rays per neighbouring VP pair", fontSize = 16.sp)
                        Slider(value = rayCountValue, onValueChange = { rayCountValue = it }, valueRange = 8f..48f, steps = 19)
                        Text("Each curved ray joins neighbouring vanishing points. The central horizon paths stay perfectly flat; rays bow progressively more as they move farther from the horizon.", fontSize = 12.sp)
                    } },
                    confirmButton = { TextButton(onClick = { val count = (rayCountValue.roundToInt().coerceIn(8, 48) / 2) * 2; cut.record { selectedPerspective.guide(kind).curvilinearRayCount = count }; raysDialog = -1 }) { Text("Apply") } },
                    dismissButton = { TextButton(onClick = { raysDialog = -1 }) { Text("Cancel") } }
                )
            }
            if (vecGaps.isNotEmpty() && !cut.playing) VecGapShimmer(vecGaps, base, 1f / (fit * ed.vScale), Modifier.fillMaxSize().zIndex(3f))
            // Vector widget bar: bottom centre, tied to the active vector tool (point edit / selection, interpolation drag)
            if (!cut.playing) VectorWidgetBar(cut, ed, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 14.dp).zIndex(5f))
            if (!cut.playing) VectorInterpolationHost(cut, ed)
            if (!cut.playing) VectorFillBar(cut, ed, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp).zIndex(5f))
            if (!cut.playing) VectorInkBar(cut, ed, Modifier.align(if (AppSettings.leftHanded) Alignment.BottomEnd else Alignment.BottomStart).padding(start = if (AppSettings.leftHanded) 0.dp else 14.dp, end = if (AppSettings.leftHanded) 14.dp else 0.dp, bottom = 14.dp).zIndex(6f))
            // top right: the shape flip bar (VectorShapes.kt) with the line hierarchy bar (VectorOrder.kt) under it
            if (!cut.playing) Column(Modifier.align(Alignment.TopEnd).padding(top = (14f + ed.miniTlH).dp, end = 14.dp).zIndex(6f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                VectorShapeBar(cut, ed)
                VectorOrderBar(cut, ed)
            }
            ClipboardBar(ed, cut, Modifier.align(if (AppSettings.leftHanded) Alignment.BottomStart else Alignment.BottomEnd).padding(start = if (AppSettings.leftHanded) 14.dp else 0.dp, end = if (AppSettings.leftHanded) 0.dp else 14.dp, bottom = 14.dp).zIndex(5f))
            // Selection widget bar: follows the selection (and its transform) instead of staying at the top of the screen
            if ((ed.sel != null || ed.xform != null) && ed.xform?.reshape != true && !(ed.outOfPeg && ed.outOfPegSide != 0) && !cut.playing) {
                SelectionBar(ed, cut) {
                    val xw = ed.xform
                    if (xw != null) { xw.rev; rectBox(xw.contentBounds(), xw.mat).map { toScr(it) } }
                    else selRect?.let { r -> rectBox(r).map { toScr(it) } }
                }
            }
            Unit
        }
    }
}
