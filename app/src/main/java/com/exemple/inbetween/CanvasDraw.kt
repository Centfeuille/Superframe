@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.example.inbetween

import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Paint
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// The main draw pass of the drawing canvas: page, layers, onion skin, overlays, handles and cues.

/** Draws everything of the canvas (the body of the big Canvas of DrawingCanvas). [f] carries the values DrawingCanvas derives per composition. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun DrawScope.drawCanvasContent(f: CanvasFrame) {
    with(f) {
        with(cv) {
            val base = f.base // a local, so `{ base() }` inside the receiver lambdas resolves like it did before
            val tk = tick
            val px1 = 1f / (fit * ed.vScale)
            val xf = ed.xform
            val xrev = xf?.rev ?: 0
            // During playback the GL plane normally contains every drawing layer. Avoid
            // rebuilding Compose-side folder transforms and walking those layers again.
            // A selected overlay can still need the active layer's folder transform.
            val drawComposeLayers = glSkip < cut.layers.size
            val needActiveOverlayTransform = !drawComposeLayers && xf == null && (ed.sel != null || liveOn)
            val folderTr: Map<Int, GroupTransform> = if (drawComposeLayers || needActiveOverlayTransform) {
                HashMap<Int, GroupTransform>().apply {
                    for (fl in cut.layers) if (fl.isGroup && fl.transformFolder) put(fl.id, fl.transformAt(cut.time))
                }
            } else emptyMap()
            fun drawGridOverlay() {
                if (!ed.gridOn || box.width <= 0 || box.height <= 0) return
                val cs = listOf(toDoc(0f, 0f), toDoc(box.width.toFloat(), 0f), toDoc(0f, box.height.toFloat()), toDoc(box.width.toFloat(), box.height.toFloat()))
                val minX = cs.minOf { it.x }; val maxX = cs.maxOf { it.x }; val minY = cs.minOf { it.y }; val maxY = cs.maxOf { it.y }
                val step = adaptiveGridStep(ed.gridStep, fit * ed.vScale, maxX - minX, maxY - minY)
                val g = Color(0x44607080)
                var x = floor(minX / step) * step
                while (x <= maxX) { drawLine(g, Offset(x, minY), Offset(x, maxY), strokeWidth = px1); x += step }
                var y = floor(minY / step) * step
                while (y <= maxY) { drawLine(g, Offset(minX, y), Offset(maxX, y), strokeWidth = px1); y += step }
            }
            // Behind: draw the workspace grid first; the opaque Cut page masks it.
            // Front: draw the white page, then the grid across the ENTIRE workspace.
            // Artwork is drawn in a later pass in either mode, so it always stays above the grid.
            if (!ed.gridFront && !planes) withTransform({ base() }) { drawGridOverlay() }
            if (!planes) withTransform({ base() }) { drawRect(Color.White, size = Size(dw, dh)) }
            if (ed.gridFront) withTransform({ base() }) { drawGridOverlay() }
            withTransform({ base(); if ((drawComposeLayers || ed.sel != null || liveOn) && !ed.drawOutsideFrame && cut.layers.none { it.kind == 5 && it.visible }) clipRect(0f, 0f, dw, dh) }) {
                drawIntoCanvas { cv ->
                    val nc = cv.nativeCanvas
                    val onionA = (255f * ed.onionOpacity * onionK.value).toInt().coerceIn(0, 255)
                    val warm = OnionWarmup.ready.intValue // read so the canvas redraws when a neighbouring drawing finished rebuilding in the background
                    // Persistent cels remain as a subdued red canvas reference regardless of the playhead.
                    for (l in cut.layers) {
                        if (!l.visible || l.kind != 0) continue
                        val activeCel = l.celAt(cut.time)
                        for (c in l.cels) if (c.persistent && c !== activeCel && c.strokes.isNotEmpty()) {
                            val persistentSet = TileCache.peekReady(c.strokes) ?: run { OnionWarmup.request(c.strokes); null } ?: continue
                            paint.colorFilter = red; paint.alpha = 105
                            val tick = l.startOf(l.cels.indexOf(c)); val tr = cut.transformFor(l, tick)
                            val transformed = tr != GroupTransform()
                            if (transformed) { nc.save(); nc.translate(cut.w / 2f + tr.x, cut.h / 2f + tr.y); nc.rotate(tr.rotation); nc.scale(tr.scale, tr.scale); nc.translate(-cut.w / 2f, -cut.h / 2f) }
                            if (!ed.drawOutsideFrame) { nc.save(); nc.clipRect(0f, 0f, cut.w.toFloat(), cut.h.toFloat()) }
                            persistentSet.draw(nc, nc.clipBounds, paint)
                            if (!ed.drawOutsideFrame) nc.restore()
                            if (transformed) nc.restore()
                        }
                    }
                    // Interpolation drag / preview on a vector layer: the keyframes the preview is made from are shown as onion skins (previous red, next green) and the
                    // layer's own picture is replaced by the preview, which is drawn in its natural colour. With reference frames picked the references are the
                    // picked reference frames (see vecDragRefs); otherwise the previous keyframe (red) and the current one (green).
                    if (vecPrevLayer != null && vecPreview.isNotEmpty()) {
                        val pl = vecPrevLayer
                        val dr = vecDragRefs(pl, ed, cut.time)
                        val pi = pl.indexAt(cut.time)
                        val refs: List<Pair<Cel, android.graphics.ColorFilter?>> =
                            if (dr != null) listOf(Pair(dr.a, red), Pair(dr.b, green))
                            else listOfNotNull(pl.cels.getOrNull(pi - 1)?.let { Pair(it, red) }, pl.cels.getOrNull(pi)?.let { Pair(it, green) })
                        for ((rc, flt) in refs) {
                            if (rc.strokes.isEmpty()) continue
                            val refSet = TileCache.peekReady(rc.strokes) ?: run { OnionWarmup.request(rc.strokes); null } ?: continue
                            paint.colorFilter = flt
                            paint.alpha = (pl.opacity * 120).toInt().coerceIn(0, 255)
                            val rIdx = pl.cels.indexOfFirst { it === rc }
                            val tr = cut.transformFor(pl, pl.startOf(rIdx.coerceAtLeast(0)))
                            val transformed = pl.group >= 0 && cut.layers.any { it.isGroup && it.id == pl.group && it.transformFolder }
                            if (transformed) { nc.save(); nc.translate(cut.w / 2f + tr.x, cut.h / 2f + tr.y); nc.rotate(tr.rotation); nc.scale(tr.scale, tr.scale); nc.translate(-cut.w / 2f, -cut.h / 2f) }
                            if (!ed.drawOutsideFrame) { nc.save(); nc.clipRect(0f, 0f, cut.w.toFloat(), cut.h.toFloat()) }
                            refSet.draw(nc, nc.clipBounds, paint)
                            if (!ed.drawOutsideFrame) nc.restore()
                            if (transformed) nc.restore()
                        }
                        // The previews of the interpolation bar that are not engaged join the onion skin (earlier than the shown one: previous tint, later: next tint)
                        if (ed.onion && !cut.playing && onionA > 0 && ed.series.open) {
                            val prevF = onionPrevFilter(ed.onionPrevColor); val nextF = onionNextFilter(ed.onionNextColor)
                            val gTr = cut.transformFor(pl, pl.startOf(pi.coerceAtLeast(0)))
                            val gTransformed = pl.group >= 0 && cut.layers.any { it.isGroup && it.id == pl.group && it.transformFolder }
                            for ((gc, gt) in ed.series.ghostCels(ed, pl, cut.time)) {
                                if (gc.strokes.isEmpty()) continue
                                val gSet = TileCache.peekReady(gc.strokes) ?: run { OnionWarmup.request(gc.strokes); null } ?: continue
                                paint.colorFilter = if (gt < ed.vecDragT) prevF else nextF
                                paint.alpha = onionA
                                if (gTransformed) { nc.save(); nc.translate(cut.w / 2f + gTr.x, cut.h / 2f + gTr.y); nc.rotate(gTr.rotation); nc.scale(gTr.scale, gTr.scale); nc.translate(-cut.w / 2f, -cut.h / 2f) }
                                if (!ed.drawOutsideFrame) { nc.save(); nc.clipRect(0f, 0f, cut.w.toFloat(), cut.h.toFloat()) }
                                gSet.draw(nc, nc.clipBounds, paint)
                                if (!ed.drawOutsideFrame) nc.restore()
                                if (gTransformed) nc.restore()
                            }
                        }
                    }
                    if (ed.onion && !cut.playing && onionA > 0 && !glSkipOnion) for (l in cut.layers) {
                        if (!l.visible || l.kind == 5) continue
                        if (vecPrevLayer != null && l === vecPrevLayer && vecPreview.isNotEmpty()) continue // its references are drawn above
                        val activeDrawingLayerId = cut.drawLayer?.id ?: cut.layerId
                        if (!ed.onionAllLayers && l.id != activeDrawingLayerId) continue
                        val i = l.indexAt(cut.time)
                        val refs = ArrayList<Triple<Int, android.graphics.ColorFilter?, Int>>()
                        val prevF = onionPrevFilter(ed.onionPrevColor); val nextF = onionNextFilter(ed.onionNextColor)
                        for (distance in 1..ed.onionPrevious) refs.add(Triple((if (i < 0) l.cels.size - distance else i - distance), prevF, distance))
                        for (distance in 1..ed.onionFollowing) refs.add(Triple((if (i < 0) -1 else i + distance), nextF, distance))
                        for ((idx, flt, distance) in refs) {
                            val c = l.cels.getOrNull(idx) ?: continue
                            if (c.strokes.isEmpty()) continue
                            val refSet = TileCache.peekReady(c.strokes) ?: run { OnionWarmup.request(c.strokes); null } ?: continue
                            paint.colorFilter = flt
                            // The nearest drawing is strongest; each additional drawing is progressively fainter.
                            paint.alpha = (onionA * Math.pow(0.68, (distance - 1).toDouble())).toInt().coerceIn(0, 255)
                            val sourceTick = l.startOf(idx)
                            val tr = cut.transformFor(l, sourceTick)
                            val pose = if (ed.outOfPeg) ed.referencePose(c) else ReferencePose()
                            val transformed = (l.group >= 0 && cut.layers.any { it.isGroup && it.id == l.group && it.transformFolder }) ||
                                pose != ReferencePose()
                            if (transformed) {
                                nc.save()
                                nc.translate(cut.w / 2f + tr.x + pose.x, cut.h / 2f + tr.y + pose.y)
                                nc.rotate(tr.rotation + pose.rotation)
                                nc.scale(tr.scale * pose.scaleX * (if (pose.flipX) -1f else 1f), tr.scale * pose.scaleY * (if (pose.flipY) -1f else 1f))
                                nc.translate(-cut.w / 2f, -cut.h / 2f)
                            }
                            if (!ed.drawOutsideFrame) { nc.save(); nc.clipRect(0f, 0f, cut.w.toFloat(), cut.h.toFloat()) }
                            refSet.draw(nc, nc.clipBounds, paint)
                            if (!ed.drawOutsideFrame) nc.restore()
                            if (transformed) nc.restore()
                        }
                    }
                    paint.colorFilter = null
                    if (drawComposeLayers) for ((layerIdx, l) in cut.layers.withIndex()) {
                        if (layerIdx < glSkip) continue // drawn by the GPU compositor plane
                        if (!l.visible) continue
                        if (l.kind == 7) continue
                        if (l === vecPrevLayer && vecPreview.isNotEmpty()) continue // interpolation preview: the keyframes are the onion references above, the preview is drawn on top
                        val ls = l.drawCel(cut.time)?.strokes ?: continue
                        if (l.kind == 5) {
                            val imageRevision = l.imageRevision
                            paint.alpha = ((l.opacity * 255).toInt() + (imageRevision and 0)).coerceIn(0, 255)
                            val refTransform = if (l.refPinned) null else folderTr[l.group] // pinned images ignore the view and any folder: they sit on the screen
                            val refTransformed = refTransform != null
                            if (l.refPinned) { nc.save(); nc.concat(pinMatrix()) }
                            if (refTransform != null) { nc.save(); nc.translate(cut.w / 2f + refTransform.x, cut.h / 2f + refTransform.y); nc.rotate(refTransform.rotation); nc.scale(refTransform.scale, refTransform.scale); nc.translate(-cut.w / 2f, -cut.h / 2f) }
                            for (ink in ls) {
                                val path = ink.data?.toString(Charsets.UTF_8) ?: continue
                                val image = ReferenceBitmapCache.peek(path) ?: ReferenceBitmapCache.get(path) ?: continue
                                val values = ink.m ?: continue
                                val matrix = android.graphics.Matrix().apply { setValues(values) }
                                nc.drawBitmap(image, matrix, paint)
                            }
                            if (refTransformed) nc.restore()
                            if (l.refPinned) nc.restore()
                            continue
                        }
                        if (ls.isEmpty() && sess[0]?.list !== ls) continue
                        paint.alpha = (l.opacity * 255).toInt()
                        val tr = folderTr[l.group]
                        val transformed = tr != null
                        if (tr != null) {
                            nc.save(); nc.translate(cut.w / 2f + tr.x, cut.h / 2f + tr.y); nc.rotate(tr.rotation); nc.scale(tr.scale, tr.scale); nc.translate(-cut.w / 2f, -cut.h / 2f)
                        }
                        // Unbounded cel: draw only the tiles in view. With Bleed off the Cut rectangle clips them (nothing is deleted).
                        val layerSet = TileCache.getForDraw(ls) // never replays strokes on the UI thread (scrubbing / frame changes used to wait for it)
                        if (!ed.drawOutsideFrame) { nc.save(); nc.clipRect(0f, 0f, cut.w.toFloat(), cut.h.toFloat()) }
                        layerSet?.draw(nc, nc.clipBounds, paint)
                        sess[0]?.let { s -> // a capped stroke is stamped into its own tile set and shown at its opacity until the pen lifts
                            val sc = s.scratch
                            if (sc != null && s.list === ls) sc.draw(nc, nc.clipBounds, android.graphics.Paint(paint).apply { alpha = (l.opacity * s.b.opacity.coerceIn(0f, 1f) * 255).toInt() })
                        }
                        if (!ed.drawOutsideFrame) nc.restore()
                        if (xf != null && xrev >= 0) {
                            val item = xf.itemFor(ls)
                            if (item != null) {
                                val mesh = xf.mesh
                                if (mesh != null) { // Warp / Puppet Warp: the lifted pixels through the deformation mesh, then the transform
                                    nc.save(); nc.concat(xf.mat)
                                    nc.drawBitmapMesh(item.lift.bmp, mesh.cols, mesh.rows, mesh.verts, 0, null, 0, paint)
                                    nc.restore()
                                } else {
                                    val m = Matrix(xf.mat); m.preTranslate(item.lift.left.toFloat(), item.lift.top.toFloat())
                                    nc.drawBitmap(item.lift.bmp, m, paint)
                                }
                            }
                        }
                        if (transformed) nc.restore()
                    }
                    val activeTransform = if (xf == null && (ed.sel != null || liveOn)) folderTr[cut.layer?.group ?: -1] else null
                    if (activeTransform != null) {
                        nc.save(); nc.translate(cut.w / 2f + activeTransform.x, cut.h / 2f + activeTransform.y)
                        nc.rotate(activeTransform.rotation); nc.scale(activeTransform.scale, activeTransform.scale); nc.translate(-cut.w / 2f, -cut.h / 2f)
                    }
                    // A completed selection is indicated by its marching-ants outline only; do not tint its pixels.
                    if (liveOn) st.bmp?.let { nc.drawBitmap(it, st.wx.toFloat(), st.wy.toFloat(), selPaint) }
                    if (activeTransform != null) nc.restore()
                }
                val blue = Color(0xFF3B82F6)
                if (preSel.size > 1) { drawPoly(preSel, !ed.selWand && ed.selMode == 0, Color.White, 3f * px1); drawPoly(preSel, !ed.selWand && ed.selMode == 0, blue, 1.5f * px1) }
                if (poly.isNotEmpty()) {
                    val pl = poly.toList()
                    drawPoly(pl, false, Color.White, 3f * px1); drawPoly(pl, false, blue, 1.5f * px1)
                    pl.forEachIndexed { i, o -> drawCircle(if (i == 0) Color.Red else blue, (if (i == 0) 7f else 4f) * px1, o) }
                }
                val pe = pend
                val bzNow = bez
                val sp: List<Offset> = if (preShape.isNotEmpty()) preShape else if (pe != null) ellPts(pe.c, pe.rx, pe.ry, pe.a) else if (bzNow != null) bzNow.points() else emptyList()
                if (sp.size > 1) drawPoly(sp, false, ed.color.copy(alpha = 0.85f), max(1f, ed.brushes[ed.brushIdx].size))
                if (bzNow != null) { // Bezier handles: the active one is orange
                    drawPoly(listOf(bzNow.a, bzNow.c1), false, Color.White.copy(alpha = 0.9f), 1.5f * px1); if (bzNow.one) drawPoly(listOf(bzNow.b, bzNow.c1), false, Color.White.copy(alpha = 0.9f), 1.5f * px1) else if (bzNow.stage == 2) drawPoly(listOf(bzNow.b, bzNow.c2), false, Color.White.copy(alpha = 0.9f), 1.5f * px1)
                    for (o in listOf(bzNow.a, bzNow.b)) drawCircle(Color(0xFF3B82F6), 4f * px1, o)
                    listOf(bzNow.c1, bzNow.c2).forEachIndexed { i, o ->
                        if (i == 1 && bzNow.stage < 2) return@forEachIndexed // the second handle only exists once the first one is set
                        drawCircle(if (bzNow.stage == i + 1) Color(0xFFFF9800) else Color.White, 7f * px1, o)
                        drawCircle(Color(0xFF1E3A8A), 7f * px1, o, style = Stroke(1.5f * px1))
                    }
                }
                vecAnchorTo?.let { to -> // Move anchor: where the picked anchor will land
                    val fromK = vecAnchorPick; val scA = vecAnchorSc
                    if (fromK != null && scA != null) scA.strokes.getOrNull(vecKeyStroke(fromK))?.points?.getOrNull(vecKeyPoint(fromK))?.let { fp ->
                        drawCircle(Color(0xFFFF9800).copy(alpha = 0.6f), 8f * px1, Offset(fp.x, fp.y), style = Stroke(2f * px1))
                        drawLine(Color(0xFFFF9800).copy(alpha = 0.6f), Offset(fp.x, fp.y), to, 1.5f * px1)
                    }
                    drawCircle(Color.White, 9f * px1, to)
                    drawCircle(Color(0xFFFF9800), 6f * px1, to)
                    drawCircle(Color.Black.copy(alpha = 0.8f), 9f * px1, to, style = Stroke(1.2f * px1))
                }
                val vxp = ed.vecXf?.takeIf { it.onPreview }
                val vecPreviewDraw = if (vxp != null && vxp.rev >= 0) vecDeform(vecXfPrev ?: vecPreview, vxp.sel, vxp.frozen(), ed.vecLockWeight, false) else (ed.vecReshapeLive?.takeIf { vecRsCur != null } ?: vecPreview) // a running session (or the Reshape brush while the pen is down) shows its result on the preview; a stale brush result never replaces it
                // The interpolation preview is drawn in its natural colour (the previous / next keyframes are the onion-skin references, see below); a picked line gets an orange outline.
                if (vecPreviewDraw.isNotEmpty()) {
                    drawIntoCanvas { cv -> val pt = android.graphics.Paint(); for (vs in vecPreviewDraw) VectorTessellator.draw(cv.nativeCanvas, vs, pt) }
                    for (vs in vecPreviewDraw) if (vs.id in ed.vecPreSel && vs.points.size > 1) {
                        val pl = vs.points.map { Offset(it.x, it.y) }
                        drawPoly(pl, vs.isClosed, Color.White, 3f * px1); drawPoly(pl, vs.isClosed, Color(0xFFFF9800), 1.5f * px1)
                    }
                }
                if (vecDisplaceShow.isNotEmpty()) drawIntoCanvas { cv -> val pt = android.graphics.Paint(); for (vs in vecDisplaceShow) VectorTessellator.draw(cv.nativeCanvas, vs.copy(color = 0xFFFF9800.toInt() or (0xFF shl 24), opacity = (vs.opacity * 0.55f).coerceIn(0.2f, 1f)), pt) }
                if (vecShapeShow.isNotEmpty()) drawIntoCanvas { cv -> val pt = android.graphics.Paint(); for (vs in vecShapeShow) VectorTessellator.draw(cv.nativeCanvas, vs.copy(color = 0xFF26C6DA.toInt() or (0xFF shl 24), opacity = (vs.opacity * 0.75f).coerceIn(0.2f, 1f)), pt) }
                if (ed.tool == 2 && ed.vecDisplace) ed.vecDisplaceJoints.forEachIndexed { i, g ->
                    val p = Offset(g.x, g.y)
                    drawCircle(Color.White, 9f * px1, p)
                    drawCircle(if (i == ed.vecDisplaceSelected) Color(0xFFFF9800) else Color(0xFF00BCD4), 6f * px1, p)
                    drawCircle(Color.Black.copy(alpha = 0.8f), 9f * px1, p, style = Stroke(1.2f * px1))
                }
                val placeNow = ed.inbetweenPlace()
                if (vecJointsOn) vecGuideSourceCel?.vecCfg?.guideJoints?.forEachIndexed { i, g ->
                    val p = vecJointSpot(vecPreviewBase, g).let { (placeNow?.total(g.strokeId) ?: Aff.ID).map(it.x, it.y) } // a joint lives in the preview's own space (an offset from the unmoved line); draw it where the preview is
                    drawCircle(Color.White, 9f * px1, p)
                    drawCircle(if (i == ed.vecGuideSelected) Color(0xFFFF9800) else Color(0xFF00BCD4), 6f * px1, p)
                    drawCircle(Color.Black.copy(alpha = 0.8f), 9f * px1, p, style = Stroke(1.2f * px1))
                }
                // The stroke being drawn with the vector brush, rendered like the committed line (ribbon with pressure width, curve and opacity), so lifting the pen does not change how it looks.
                if (vecLive >= 0 && st.kind == 15 && vecPts.isNotEmpty()) {
                    val lb = ed.brushes[ed.brushIdx]
                    val liveStroke = VectorStroke("live", vecPts.toList(), ed.color.toArgb() or (0xFF shl 24), lb.size, "", false, lb.opacity.coerceIn(0.05f, 1f), lb.aa).withBrush(lb)
                    drawIntoCanvas { cv -> VectorTessellator.draw(cv.nativeCanvas, liveStroke, android.graphics.Paint()) }
                    for (ring in listOfNotNull(vecMergeStart, vecMergeEnd)) { // Merge: this end will join the line it is on
                        drawCircle(Color.White, 10f * px1, ring, style = Stroke(3.5f * px1))
                        drawCircle(Color(0xFF3B82F6), 10f * px1, ring, style = Stroke(1.8f * px1))
                    }
                }
                // Vector edit overlay: hairline centrelines, points (selected = orange, raised = green, lowered = purple, size follows elevation), lasso and cutter path
                if (vecLayerNow != null) {
                    val numPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * px1; typeface = android.graphics.Typeface.DEFAULT_BOLD }
                    // Interpolation drag with the Selection tool: the current frame shows no lines and no points (only the preview is worked on).
                    // Points view (Selection tool button): 0 = every point, 1 = only the anchor points, 2 = none.
                    val pointView = if (ed.tool == 2) ed.vecPointView else 0
                    val selMasks = if (ed.vecSel.isEmpty()) null else SelMasks.of(vecShowStrokes, ed.vecSel) // per-point mask instead of a boxed set lookup for every point on every frame
                    if (vecPrevLayer == null) for ((si, vs) in vecShowStrokes.withIndex()) {
                        if (vs.points.size > 1 && ed.tool != 2) drawPoly(vs.points.map { Offset(it.x, it.y) }, vs.isClosed, Color(0xAA3B82F6), 1.2f * px1) // the thin blue centreline is not drawn with the Selection tool
                        val anchorCols = AnchorRanks(vs.points)
                        for ((pi, vp) in vs.points.withIndex()) {
                            if (pointView == 2 || (pointView == 1 && vp.anchor <= 0)) continue
                            val picked = selMasks?.masks?.get(si)?.get(pi) == true
                            val e = vp.elevationOffset
                            val r = (3.5f + kotlin.math.min(abs(e), 12f) * 0.25f + (if (vp.anchor > 0) 2.5f else 0f)) * px1
                            val tint = if (vp.anchor > 0) Color(anchorCols.color(vp.anchor)) else if (picked) Color(0xFFFF9800) else if (e > 0.5f) Color(0xFF66BB6A) else if (e < -0.5f) Color(0xFFAB47BC) else Color.White
                            if (vp.hidden) { // invisible point: a hollow ring (orange when selected), its anchor number is still shown
                                drawCircle(if (picked) Color(0xFFFF9800) else Color(0xFF9CA3AF), r, Offset(vp.x, vp.y), style = Stroke(1.6f * px1))
                            } else drawCircle(tint, r, Offset(vp.x, vp.y))
                            if (vp.junction > 0) drawCircle(Color(0xFF22D3EE), r + 3.2f * px1, Offset(vp.x, vp.y), style = Stroke(1.5f * px1)) // a junction: this point is linked to a point of another line (a branch)
                            if (vp.anchor > 0) drawIntoCanvas { cv -> // the number sits on the outside of the point (up and to the right)
                                val label = vp.anchor.toString()
                                val tx = vp.x + r * 0.8f + 2f * px1; val ty = vp.y - r * 0.8f - 1f * px1
                                numPaint.style = android.graphics.Paint.Style.STROKE; numPaint.strokeWidth = 3f * px1; numPaint.color = 0xFF111827.toInt()
                                cv.nativeCanvas.drawText(label, tx, ty, numPaint)
                                numPaint.style = android.graphics.Paint.Style.FILL; numPaint.color = tint.toArgb() or (0xFF shl 24)
                                cv.nativeCanvas.drawText(label, tx, ty, numPaint)
                            }
                            if (!vp.hidden) drawCircle(if (picked && vp.anchor > 0) Color(0xFFFF9800) else if (vp.anchor > 0) Color.White else Color(0xFF1E3A8A), r, Offset(vp.x, vp.y), style = Stroke((if (vp.anchor > 0) 2f else 1f) * px1))
                        }
                    }
                    if (vecLasso.size > 1) { drawPoly(vecLasso, true, Color.White, 3f * px1); drawPoly(vecLasso, true, Color(0xFF3B82F6), 1.5f * px1) }
                    if (vecCutPath.size > 1) { drawPoly(vecCutPath, false, Color.White, 3.5f * px1); drawPoly(vecCutPath, false, Color(0xFFEF4444), 2f * px1) }
                }
                if (ed.tool == 1 && vecCutPath.size > 1 && cut.layer?.vector == true) { drawPoly(vecCutPath, false, Color.White, 3.5f * px1); drawPoly(vecCutPath, false, Color(0xFFEF4444), 2f * px1) } // vector eraser path
                if (ed.tool == 6 && !cut.playing) hover?.let { h -> // Reshape tool: the brush circle
                    val c = toDoc(h.x, h.y)
                    drawCircle(Color.White.copy(alpha = 0.9f), ed.vecBrushRadius, c, style = Stroke(2.5f * px1))
                    drawCircle(Color(0xFFFF9800), ed.vecBrushRadius, c, style = Stroke(1.2f * px1))
                }
                sess[0]?.takeIf { it.line }?.let { s ->
                    drawLine(if (s.b.erase) Color(0x88888888) else Color(s.color), Offset(s.ax, s.ay), Offset(s.bx, s.by), strokeWidth = max(1f, s.b.size), cap = StrokeCap.Round)
                }
                if (ed.drawOutsideFrame) drawRect(Color(0xFFFFC107), Offset.Zero, Size(dw, dh), style = Stroke(2f * px1))
            }
            // overlays that may extend beyond the page: camera frame and perspective guides
            withTransform({ base() }) {
                // The line ghost is drawn here, outside the page clip above: with Bleed off the page rectangle clips the drawing overlay, but the ghost must also show in the bleed area
                ghostData?.let { gv ->
                    val shown = gv.shown
                    val pulse = 0.5f + 0.5f * kotlin.math.sin(ghostStep / 8f * 2f * Math.PI.toFloat())
                    drawIntoCanvas { cv ->
                        val gp = android.graphics.Paint()
                        for (o in gv.open) VectorTessellator.draw(cv.nativeCanvas, o.copy(color = 0xFF22D3EE.toInt(), opacity = 0.14f), gp)
                        for (o in gv.claimed) VectorTessellator.draw(cv.nativeCanvas, o.copy(color = 0xFFFFA726.toInt(), opacity = 0.24f), gp) // already traced: still shown, in yellow-orange
                        if (shown != null) VectorTessellator.draw(cv.nativeCanvas, shown.copy(color = (if (gv.shownClaimed) 0xFFFFA726 else 0xFF22D3EE).toInt(), opacity = 0.28f + 0.42f * pulse), gp)
                    }
                    if (shown == null) return@let
                    val gCols = AnchorRanks(shown.points)
                    val np = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 17f * px1; typeface = android.graphics.Typeface.DEFAULT_BOLD; color = android.graphics.Color.WHITE }
                    // the way the line should be drawn: arrows along the shown ghost line
                    val gArrows = LineGhost.arrowMarks(VectorTessellator.centerline(shown.points, shown.isClosed), shown.isClosed, LineGhost.runsForward(shown), 90f * px1)
                    val aS = 7f * px1
                    var ai = 0
                    while (ai + 3 < gArrows.size) {
                        val ax = gArrows[ai]; val ay = gArrows[ai + 1]; val dx = gArrows[ai + 2]; val dy = gArrows[ai + 3]
                        val tri = Path().apply {
                            moveTo(ax + dx * aS, ay + dy * aS)
                            lineTo(ax - dx * aS * 0.7f - dy * aS * 0.8f, ay - dy * aS * 0.7f + dx * aS * 0.8f)
                            lineTo(ax - dx * aS * 0.7f + dy * aS * 0.8f, ay - dy * aS * 0.7f - dx * aS * 0.8f)
                            close()
                        }
                        drawPath(tri, Color(0xFF0B1220).copy(alpha = 0.85f), style = Stroke(2.2f * px1, join = StrokeJoin.Round))
                        drawPath(tri, Color.White.copy(alpha = 0.7f + 0.3f * pulse))
                        ai += 4
                    }
                    // every anchor point of the shimmering ghost line, with its number (big, dark outline so it reads on any drawing)
                    val npo = android.graphics.Paint(np).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f * px1; strokeJoin = android.graphics.Paint.Join.ROUND; color = android.graphics.Color.argb(230, 11, 18, 32) }
                    shown.points.forEach { vp -> if (vp.anchor > 0) {
                        drawCircle(Color.White.copy(alpha = 0.95f), 8.5f * px1, Offset(vp.x, vp.y))
                        drawCircle(Color(gCols.color(vp.anchor)).copy(alpha = 0.6f + 0.4f * pulse), 6.5f * px1, Offset(vp.x, vp.y))
                        drawIntoCanvas { cv ->
                            val label = vp.anchor.toString()
                            cv.nativeCanvas.drawText(label, vp.x + 10f * px1, vp.y - 9f * px1, npo)
                            cv.nativeCanvas.drawText(label, vp.x + 10f * px1, vp.y - 9f * px1, np)
                        }
                    } }
                }
                val sel = cut.layer
                // The camera's animation is seen across all layers while playing; on the camera layer itself the frame is also the canvas frame (only the outside is shaded).
                val camLayer = if (sel != null && sel.kind == 2) sel else if (cut.playing) cut.layers.firstOrNull { it.kind == 2 && it.visible && it.cam != null } else null
                val onCamLayer = camLayer != null && camLayer === sel
                if (camLayer != null) camLayer.cam?.let { cam ->
                    val s = cam.sc(cut.time); val fw = cam.w * s; val fh = cam.h * s
                    val fx = cam.x(cut.time, cut.w); val fy = cam.y(cut.time, cut.h)
                    withTransform({ translate(fx, fy); rotate(cam.rot(cut.time), Offset.Zero) }) {
                        val fr = Rect(-fw / 2, -fh / 2, fw / 2, fh / 2); val big = max(dw, dh) * 6
                        // Darken only OUTSIDE the camera frame: four plain rectangles around it (no even-odd path), so the frame itself always stays clear, also during playback.
                        val shade = Color(if (onCamLayer) 0x66000000L else 0x40000000L)
                        drawRect(shade, Offset(-big, -big), Size(2 * big, big + fr.top))
                        drawRect(shade, Offset(-big, fr.bottom), Size(2 * big, big - fr.bottom))
                        drawRect(shade, Offset(-big, fr.top), Size(big + fr.left, fr.height))
                        drawRect(shade, Offset(fr.right, fr.top), Size(big - fr.right, fr.height))
                        drawRect(Color(0xFFFFC107), fr.topLeft, fr.size, style = Stroke(2.5f * px1))
                        drawLine(Color(0xAAFFC107), Offset(-12 * px1, 0f), Offset(12 * px1, 0f), strokeWidth = px1)
                        drawLine(Color(0xAAFFC107), Offset(0f, -12 * px1), Offset(0f, 12 * px1), strokeWidth = px1)
                    }
                }
                for (pl in cut.layers) {
                    if (pl.kind != 3 || !pl.visible) continue
                    val p = pl.persp ?: continue
                    val big = max(dw, dh) * 4; val pink = Color(0xFFE91E63)
                    for (kind in 0..1) {
                        // The guide itself is always a straight axis. Curvilinear mode adds a fan
                        // of curved rays from each VP; rays closest to the horizon have least bend.
                        drawPoly(p.guidePoints(kind, big), false, pink, 2f * px1)
                        if (p.guide(kind).curvilinear) {
                            val arcs = p.curvilinearArcs(kind, steps = 48, span = big)
                            arcs.forEach { arc ->
                                val middleRay = (p.guide(kind).curvilinearRayCount - 1) / 2
                                val oneVp = p.vps.count { it.kind == kind } == 1
                                val isHorizonRay = if (oneVp) arc.curveIndex == 0 || arc.curveIndex == p.guide(kind).curvilinearRayCount / 2 else arc.curveIndex == middleRay || arc.curveIndex == middleRay + 1
                                drawPoly(arc.points, false, if (isHorizonRay) Color(0x99E91E63) else Color(0x55E91E63), if (isHorizonRay) 1.7f * px1 else 1.1f * px1)
                            }
                        }
                    }
                    p.vps.forEachIndexed { i, vp ->
                        val v = p.pos(vp)
                        if (!p.guide(vp.kind).curvilinear) {
                            for (k in 0 until 30) { val a = (k * 6f + p.axisAngle(vp.kind)) * (PI.toFloat() / 180f); val ray = Offset(cos(a), sin(a)); drawLine(Color(0x33E91E63), v - ray * big, v + ray * big, strokeWidth = px1) }
                        }
                        drawCircle(if (i == ed.vpSel) Color.White else pink, 8f * px1, v); drawCircle(Color.Black, 8f * px1, v, style = Stroke(1.5f * px1))
                    }
                    // The blue cone shows horizontal camera FOV. The lens model also scales VP
                    // offsets around this optical centre when focal length changes.
                    val fovLeft = p.fovEdgeDir(-1f); val fovRight = p.fovEdgeDir(1f)
                    drawLine(Color(0x6674B9FF), p.origin, p.origin + fovLeft * big, strokeWidth = 1.2f * px1)
                    drawLine(Color(0x6674B9FF), p.origin, p.origin + fovRight * big, strokeWidth = 1.2f * px1)
                    drawCircle(Color.White, 4f * px1, p.origin); drawCircle(pink, 2f * px1, p.origin)
                }
            }
            // vector selection box: corners scale, sides stretch, outside the corners rotates, inside moves
            if (vecLayerNow != null && ed.tool == 2 && vecPrevLayer == null && ed.vecXf == null) vecSelBox()?.let { drawGizmo(it.map { p -> toScr(p) }, Color(0xFFFF9800)) }
            // picked preview lines (Selection tool on the interpolation preview) are drawn orange with the preview; the session's handles come from the transform handles below
            // transform handles (corners scale, sides stretch, outside the corners rotates)
            gCtx().let { c ->
                val box = if (c >= 0) gBox(c) else null
                if (box != null && !((c == 0 && (ed.xform?.mode ?: 0) != 0) || (c == 7 && (ed.vecXf?.mode ?: 0) != 0))) drawGizmo(box.map { toScr(it) }, when (c) { 7 -> Color(0xFFFF9800); 1 -> Color(0xFFFFC107); 2 -> Color(0xFF8E7CFF); 3 -> Color(0xFF26C6DA); 4 -> Color(0xFFB56CFF); 6 -> Color(0xFF26C6DA); else -> Color(0xFF3B82F6) }, tint = c == 2)
            }
            // Dotted trace from the original position of the selection / frame to where its centre is now. Camera and Transformation folder also get their whole trajectory line
            // (coloured segments, a tick on every frame, tap to select, drag to bend: see Trajectory.kt).
            gCtx().let { c ->
                fun mid(r: RectF) = Offset((r.left + r.right) / 2f, (r.top + r.bottom) / 2f)
                val trace: Pair<Offset, Offset>? = when (c) {
                    0 -> ed.xform?.takeIf { !it.reshape }?.let { x ->
                        val r = RectF(x.lift.left.toFloat(), x.lift.top.toFloat(), (x.lift.left + x.lift.bmp.width).toFloat(), (x.lift.top + x.lift.bmp.height).toFloat())
                        mid(r) to x.mat.mapOf(mid(r))
                    }
                    7 -> ed.vecXf?.let { x -> mid(x.rect) to x.mat.mapOf(mid(x.rect)) }
                    3 -> ed.cutDraft?.let { dr -> Offset(cut.w / 2f, cut.h / 2f) to Offset((dr.w - 2f * dr.ox) / 2f, (dr.h - 2f * dr.oy) / 2f) }
                    else -> null
                }
                if (trace != null) drawMoveTrace(toScr(trace.first), toScr(trace.second), 1.25f)
                if (c == 1 || c == 2) trajNow()?.let { tr -> drawTrajectory(tr, { toScr(it) }, cut.time, ed.trajOn, ed.trajSeg, 1.25f) }
            }
            // Warp: the grid points; Puppet Warp: the pins (document space before the transform matrix -> screen)
            ed.xform?.takeIf { it.mode != 0 && !it.reshape && !cut.playing }?.let { xw ->
                val xr = xw.rev
                val m = xw.mesh
                if (m != null && xr >= 0) {
                    if (xw.mode == 1) {
                        val pts = Array(m.rows + 1) { j -> Array(m.cols + 1) { i -> val o = m.idx(i, j); preToScr(xw, Offset(m.verts[o], m.verts[o + 1])) } }
                        for (j in 0..m.rows) for (i in 0..m.cols) {
                            if (i < m.cols) { drawLine(Color.White, pts[j][i], pts[j][i + 1], strokeWidth = 3f); drawLine(Color(0xFF8E7CFF), pts[j][i], pts[j][i + 1], strokeWidth = 1.5f) }
                            if (j < m.rows) { drawLine(Color.White, pts[j][i], pts[j + 1][i], strokeWidth = 3f); drawLine(Color(0xFF8E7CFF), pts[j][i], pts[j + 1][i], strokeWidth = 1.5f) }
                        }
                        for (j in 0..m.rows) for (i in 0..m.cols) { drawCircle(Color.White, 8f, pts[j][i]); drawCircle(Color(0xFF8E7CFF), 5.5f, pts[j][i]) }
                    } else {
                        val bb = m.bounds(); val c4 = rectBox(bb, xw.mat).map { toScr(it) }
                        drawPoly(c4, true, Color(0x88FFFFFF), 1.5f)
                        xw.pins.forEachIndexed { pi, p ->
                            val q = preToScr(xw, Offset(p.qx, p.qy))
                            if (p.r > 0f && pi == xw.pinSel) { val rr = (preToScr(xw, Offset(p.qx + p.r, p.qy)) - q).getDistance(); drawCircle(Color(0x33E91E63), rr, q); drawCircle(Color(0xFFE91E63), rr, q, style = Stroke(2f)) } // reach of the selected pin
                            drawCircle(Color.White, 14f, q); drawCircle(Color(0xFFE91E63), 10f, q); drawCircle(if (pi == xw.pinSel) Color(0xFFFFC107) else Color.White, 3.5f, q)
                        }
                    }
                }
            }
            // vector Warp: the grid points; vector Puppet Warp: the pins (with the selected pin's reach)
            ed.vecXf?.takeIf { it.mode != 0 && !cut.playing }?.let { xv ->
                val m = xv.mesh
                if (m != null && xv.rev >= 0) {
                    if (xv.mode == 1) {
                        val pts = Array(m.rows + 1) { j -> Array(m.cols + 1) { i -> val o = m.idx(i, j); vPreToScr(xv, Offset(m.verts[o], m.verts[o + 1])) } }
                        for (j in 0..m.rows) for (i in 0..m.cols) {
                            if (i < m.cols) { drawLine(Color.White, pts[j][i], pts[j][i + 1], strokeWidth = 3f); drawLine(Color(0xFF8E7CFF), pts[j][i], pts[j][i + 1], strokeWidth = 1.5f) }
                            if (j < m.rows) { drawLine(Color.White, pts[j][i], pts[j + 1][i], strokeWidth = 3f); drawLine(Color(0xFF8E7CFF), pts[j][i], pts[j + 1][i], strokeWidth = 1.5f) }
                        }
                        for (j in 0..m.rows) for (i in 0..m.cols) { drawCircle(Color.White, 8f, pts[j][i]); drawCircle(Color(0xFF8E7CFF), 5.5f, pts[j][i]) }
                    } else {
                        drawPoly(rectBox(xv.rect, xv.mat).map { toScr(it) }, true, Color(0x88FFFFFF), 1.5f)
                        xv.pins.forEachIndexed { pi, p ->
                            val q = vPreToScr(xv, Offset(p.qx, p.qy))
                            if (p.r > 0f && pi == xv.pinSel) { val rr = (vPreToScr(xv, Offset(p.qx + p.r, p.qy)) - q).getDistance(); drawCircle(Color(0x33E91E63), rr, q); drawCircle(Color(0xFFE91E63), rr, q, style = Stroke(2f)) }
                            drawCircle(Color.White, 14f, q); drawCircle(Color(0xFFE91E63), 10f, q); drawCircle(if (pi == xv.pinSel) Color(0xFFFFC107) else Color.White, 3.5f, q)
                        }
                    }
                }
            }
            // trash widget of a pressed vanishing point
            val pp = cut.layer?.takeIf { it.kind == 3 }?.persp
            if (pp != null && ed.vpSel in pp.vps.indices) {
                val c0 = toScr(pp.pos(pp.vps[ed.vpSel])) + Offset(40f, -40f)
                drawCircle(Color(0xFFD32F2F), 24f, c0)
                translate(c0.x - 13f, c0.y - 13f) { with(delPainter) { draw(Size(26f, 26f), colorFilter = ColorFilter.tint(Color.White)) } }
            }
            // scrubbing feedback at the left / right canvas edge (a purple-to-white gradient that bumps with every frame step);
            // a growing purple pull at the right edge past the last frame = a new frame will be created by the next stroke
            val gw = 70f
            val white = Color.White
            if (glow != 0 && AppSettings.cueEdgeGlow) { val left = glow < 0; drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0x33FFFFFF), Color.Transparent), startX = if (left) 0f else size.width, endX = if (left) gw else size.width - gw), topLeft = Offset(if (left) 0f else size.width - gw, 0f), size = Size(gw, size.height)) }
            if (AppSettings.cueEdgeGlow && keyBumpAnim.value > 0.01f) {
                val a = keyBumpAnim.value
                val left = bumpDir < 0
                val bw = gw * (1f + 0.6f * a)
                drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(purple.copy(alpha = 0.85f * a), white.copy(alpha = 0.45f * a), Color.Transparent), startX = if (left) 0f else size.width, endX = if (left) bw else size.width - bw), topLeft = Offset(if (left) 0f else size.width - bw, 0f), size = Size(bw, size.height))
            }
            if (AppSettings.cueNewFramePull && (ed.newFrameArmed || newFramePull > 0f)) {
                val p = if (ed.newFrameArmed) 1f else newFramePull
                val pw = gw * (0.5f + 0.5f * p)
                drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(purple.copy(alpha = (if (ed.newFrameArmed) 0.85f else 0.15f + 0.5f * p)), Color.Transparent), startX = size.width, endX = size.width - pw), topLeft = Offset(size.width - pw, 0f), size = Size(pw, size.height))
            }
            if (AppSettings.cueTouchRings) fingerTouches.forEach { point ->
                drawCircle(purple.copy(alpha = 0.14f), 22f, point)
                drawCircle(purple.copy(alpha = 0.8f), 22f, point, style = Stroke(2f))
            }
            if (resetCue) {
                drawRect(purple.copy(alpha = 0.10f), size = size)
                drawRect(purple.copy(alpha = 0.9f), size = size, style = Stroke(4f))
            }
            Unit
        }
    }
}
