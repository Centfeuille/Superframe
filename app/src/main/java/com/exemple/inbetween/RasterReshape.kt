package com.example.inbetween

import android.graphics.Rect
import android.widget.Toast
import androidx.compose.ui.geometry.Offset
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/*
 * Reshape tool on drawing (raster) layers.
 *
 * The pixels of the frame are lifted into an [Xform] session (the same lift the selection Warp uses) and covered with a fine [WarpMesh] whose vertices carry the
 * pixels. The brush moves mesh vertices inside its circle (smooth falloff to the edge):
 *   Shift     drags the pixels along with the pen (the vertices keep following the pen, like Liquify's forward warp),
 *   Smoothen  pulls the outline of the drawing toward its blurred outline (bumps retract, notches fill), so a wobbly line relaxes,
 *   Distort   pushes the pixels by a smooth, time-varying wobble.
 * When the pen lifts the whole stroke is committed as ONE region-warp ink (kind 4, the same ink the selection Warp writes): one undo step, replayable, no `.inb` change.
 * Preview while dragging is the normal warp preview of the canvas (`Xform.mesh`).
 */
class RasterReshape private constructor(private val xf: Xform, private val rest: WarpMesh) {
    /** True once the brush has moved at least one vertex (a tap that changed nothing is cancelled instead of committed). */
    var dirty = false
        private set
    private val sm = FloatArray(rest.verts.size) // Smoothen: the displacement already applied by the smoothing at each vertex
    private var integral: IntArray? = null
    private val bw = xf.lift.bmp.width
    private val bh = xf.lift.bmp.height
    private val cell = max(1f, bw.toFloat() / rest.cols)

    /** Summed-area table of the alpha channel of the lifted pixels (built on first use of Smoothen). */
    private fun table(): IntArray {
        integral?.let { return it }
        val t = IntArray((bw + 1) * (bh + 1))
        val row = IntArray(bw)
        for (y in 0 until bh) {
            xf.lift.bmp.getPixels(row, 0, bw, 0, y, bw, 1)
            var acc = 0
            val o = (y + 1) * (bw + 1)
            val p = y * (bw + 1)
            for (x in 0 until bw) { acc += row[x] ushr 24; t[o + x + 1] = t[p + x + 1] + acc }
        }
        integral = t
        return t
    }

    /** Mean alpha (0..1) in the box of half size [rad] around bitmap point ([cx], [cy]). */
    private fun mean(t: IntArray, cx: Float, cy: Float, rad: Int): Float {
        val x0 = (cx.toInt() - rad).coerceIn(0, bw); val x1 = (cx.toInt() + rad + 1).coerceIn(0, bw)
        val y0 = (cy.toInt() - rad).coerceIn(0, bh); val y1 = (cy.toInt() + rad + 1).coerceIn(0, bh)
        val area = (x1 - x0) * (y1 - y0)
        if (area <= 0) return 0f
        val s = bw + 1
        val sum = t[y1 * s + x1] - t[y0 * s + x1] - t[y1 * s + x0] + t[y0 * s + x0]
        return sum / (255f * area)
    }

    /**
     * One brush step. [mode] 1 Shift, 2 Smoothen, 3 Distort (the vector Reshape numbering). (dx, dy) = pen movement since the last step; [phase] advances every step.
     */
    fun step(mode: Int, cx: Float, cy: Float, r: Float, strength: Float, dx: Float, dy: Float, phase: Int) {
        val m = xf.mesh ?: return
        if (r <= 0.5f || strength <= 0f) return
        if (mode == 1 && hypot(dx, dy) < 1e-4f) return
        val v = m.verts; val rv = rest.verts
        val r2 = r * r
        val ph1 = phase * 1.7f; val ph2 = phase * 2.9f
        val rho = max(3, cell.toInt())
        val tbl = if (mode == 2) table() else null
        val left = xf.lift.left.toFloat(); val top = xf.lift.top.toFloat()
        var any = false
        var k = 0
        while (k < v.size) {
            val ex = v[k] - cx; val ey = v[k + 1] - cy
            val d2 = ex * ex + ey * ey
            if (d2 < r2) {
                val f = VectorEdit.falloff(sqrt(d2), r)
                if (f > 0f) when (mode) {
                    1 -> { v[k] += dx * f * strength; v[k + 1] += dy * f * strength; any = true }
                    2 -> {
                        val px = rv[k] - left; val py = rv[k + 1] - top
                        val a0 = mean(tbl!!, px, py, 1)
                        val aS = mean(tbl, px, py, rho)
                        val h = max(2, rho / 2)
                        val gx = (mean(tbl, px + h, py, rho) - mean(tbl, px - h, py, rho)) / (2f * h)
                        val gy = (mean(tbl, px, py + h, rho) - mean(tbl, px, py - h, rho)) / (2f * h)
                        val g2 = gx * gx + gy * gy
                        var ux = 0f; var uy = 0f
                        if (g2 > 1e-7f) { // content at an outline moves along the blurred gradient so the outline lands on the smoothed outline
                            val s = (a0 - aS) / (g2 + 1e-6f)
                            ux = s * gx; uy = s * gy
                            val l = hypot(ux, uy)
                            if (l > rho) { ux *= rho / l; uy *= rho / l }
                        }
                        val kk = (f * strength * 0.35f).coerceIn(0f, 1f)
                        val ddx = kk * (ux - sm[k]); val ddy = kk * (uy - sm[k + 1])
                        if (ddx != 0f || ddy != 0f) { sm[k] += ddx; sm[k + 1] += ddy; v[k] += ddx; v[k + 1] += ddy; any = true }
                    }
                    else -> {
                        val n1 = kotlin.math.sin(rv[k] * 0.11f + rv[k + 1] * 0.07f + ph1)
                        val n2 = kotlin.math.cos(rv[k + 1] * 0.13f - rv[k] * 0.05f + ph2)
                        val amp = r * 0.05f * strength * f
                        v[k] += n1 * amp; v[k + 1] += n2 * amp; any = true
                    }
                }
            }
            k += 2
        }
        if (any) {
            for (q in v.indices) if (!v[q].isFinite()) { System.arraycopy(rv, 0, v, 0, v.size); return } // never commit a mesh that cannot be drawn
            dirty = true
            xf.rev++
        }
    }

    companion object {
        private const val MAX_VERTS = 25_000
        private const val MIN_CELL = 4f

        /** Lifts the pixels of [cel] (the part inside the work window, grown by the brush radius) into a Reshape session; null when the frame holds no pixels. */
        fun begin(ed: Editor, cut: Cut, cel: Cel, radius: Float, at: Offset): RasterReshape? {
            if (cel.strokes.isEmpty()) return null
            val ts = TileCache.get(cel.strokes)
            val tb = ts.tileBounds() ?: return null
            val win = workWindow(cut, ed.drawOutsideFrame, ts, null, at.x, at.y)
            val m = radius.toInt() + 2
            val reg = Rect(tb.left - m, tb.top - m, tb.right + m, tb.bottom + m)
            if (!reg.intersect(win) || reg.width() < 2 || reg.height() < 2) return null
            val w = reg.width(); val h = reg.height()
            val cellPx = max(MIN_CELL, sqrt(w.toFloat() * h.toFloat() / MAX_VERTS))
            val cols = Math.ceil((w / cellPx).toDouble()).toInt().coerceIn(2, 400)
            val rows = Math.ceil((h / cellPx).toDouble()).toInt().coerceIn(2, 400)
            val runs = IntArray(h * 3)
            for (i in 0 until h) { runs[i * 3] = reg.top + i; runs[i * 3 + 1] = reg.left; runs[i * 3 + 2] = reg.right }
            val lf = ts.liftRuns(runs) ?: return null
            ts.pinned = true // the lifted pixels are shown by the live overlay until the stroke is committed / cancelled
            val xf = Xform(listOf(XformItem(cel, ts, runs, lf)))
            val mesh = WarpMesh.grid(reg.left.toFloat(), reg.top.toFloat(), w.toFloat(), h.toFloat(), cols, rows)
            xf.reshape = true
            xf.mode = 1
            xf.mesh = mesh
            ed.xform = xf
            return RasterReshape(xf, mesh.copy())
        }

        /** Commits the stroke as one region-warp ink (undoable), or cancels the session when nothing moved. */
        fun finish(ed: Editor, cut: Cut, session: RasterReshape?) {
            val x = ed.xform ?: return
            if (!x.reshape) return
            val mesh = x.mesh
            if (session == null || !session.dirty || mesh == null) { cancelTransform(ed); return }
            for (item in x.items) {
                item.entry.drawMeshTiles(item.lift, mesh)
                cut.commit(item.cel, Ink(FloatArray(0), 0, Brush(""), 4, item.runs, mesh.data()))
                item.entry.count = item.cel.strokes.size
                item.entry.pinned = false
            }
            ed.xform = null
        }
    }
}

// ---------- pen handlers (pen kind 35) ----------

internal fun CanvasCtx.rsDown(l: Layer, d: Offset) {
    val cel = l.celAt(cut.time) // no frame is created: there is nothing to reshape on an empty position
    val s = if (cel == null) null else RasterReshape.begin(ed, cut, cel, ed.vecBrushRadius, d)
    if (s == null) {
        Toast.makeText(vecCtx, "Nothing drawn on this frame to reshape", Toast.LENGTH_SHORT).show()
        return
    }
    rr = s; rrLast = d; rrPhase = 0
    st.kind = 35
    rsStep(d) // Shift needs a movement first; Smoothen / Distort start acting at once
}

internal fun CanvasCtx.rsStep(d: Offset) {
    val s = rr ?: return
    val delta = d - rrLast
    rrLast = d; rrPhase++
    s.step(ed.reshapeMode + 1, d.x, d.y, ed.vecBrushRadius, ed.vecBrushStrength, delta.x, delta.y, rrPhase)
}

internal fun CanvasCtx.rsUp() {
    RasterReshape.finish(ed, cut, rr)
    rr = null
}
