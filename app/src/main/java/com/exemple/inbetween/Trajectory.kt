package com.example.inbetween

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/*
 * Trajectory of a Camera layer or a Transformation folder: the path its centre follows over the frames, drawn on the canvas.
 *
 *  - A dotted line joins the original (neutral) position to where the centre is now. The same dotted trace is drawn by the selection / cut settings handles
 *    (see [drawMoveTrace]).
 *  - Between two position keys the path is drawn in the colour of the segment's interpolation type, with a short tick perpendicular to the path on every frame:
 *    evenly spaced ticks = linear, ticks bunched at one end = ease in / out, at both ends = ease in-out.
 *  - Tap the path to select it. A bar with the interpolation types and the reset buttons opens ([TrajectoryBar]). Tapping a point of a selected path picks that
 *    segment; dragging the path (or its round handle) bends the segment as a quadratic bezier. The bend is stored on the segment's x / y keys ([CamKey.bend]), so it is
 *    animated data like the rest of the camera / folder (saved as .inb V31 only when a bend exists).
 *
 * Geometry: a segment from key time t0 to t1 has eased position e = easeFn(type, u, ease) at u = (t - t0) / (t1 - t0); the centre is the straight value plus
 * 2 e (1 - e) * bend per channel (see [segValue]). The handle sits where e = 0.5 (weight exactly 0.5), so the centre is there at the straight path's point
 * plus half the bend.
 */
class Trajectory(
    val xs: SnapshotStateList<CamKey>, val ys: SnapshotStateList<CamKey>,
    private val ss: List<CamKey>?, private val rs: List<CamKey>?,
    private val folder: Boolean, private val rc: Offset, private val c: Offset,
    /** The neutral position: the camera's frame centred on the Cut, or the folder's untransformed centre. */
    val origin: Offset, private val defX: Float, private val defY: Float
) {
    private fun v(keys: List<CamKey>, tf: Float, def: Float): Float = if (keys.isEmpty()) def else evalChanF(keys, tf)

    /** Where the centre is at (fractional) frame [tf]. */
    fun pos(tf: Float): Offset {
        val x = v(xs, tf, defX); val y = v(ys, tf, defY)
        if (!folder) return Offset(x, y)
        val sc = ss?.let { v(it, tf, 1f) } ?: 1f
        val rot = rs?.let { v(it, tf, 0f) } ?: 0f
        return gRot((rc - c) * sc, rot) + c + Offset(x, y)
    }

    /** The frames that carry a position key, sorted. */
    val times: List<Int> = (xs.map { it.t } + ys.map { it.t }).distinct().sorted()
    val hasPath: Boolean get() = times.size >= 2
    val segmentCount: Int get() = max(0, times.size - 1)
    fun t0(seg: Int): Int = times[seg]
    fun t1(seg: Int): Int = times[seg + 1]
    fun segOf(t0: Int): Int = times.indexOf(t0)

    private fun keyAt(keys: List<CamKey>, t: Int): CamKey? = keys.lastOrNull { it.t <= t }
    fun typeOf(seg: Int): Int = (keyAt(xs, t0(seg)) ?: keyAt(ys, t0(seg)))?.interp ?: 1
    fun easeOf(seg: Int): Float = (keyAt(xs, t0(seg)) ?: keyAt(ys, t0(seg)))?.ease ?: 0.33f
    fun bendOf(seg: Int): Offset = Offset(keyAt(xs, t0(seg))?.bend ?: 0f, keyAt(ys, t0(seg))?.bend ?: 0f)

    /** The frame (fractional) in segment [seg] where the eased position is 0.5, i.e. where a bend has weight 0.5; null for a hold (nothing moves). */
    fun handleTime(seg: Int): Float? {
        val type = typeOf(seg)
        if (type == 0) return null
        val p = 1f + 3f * easeOf(seg)
        val u = when (type) { 3 -> 0.5f.pow(1f / p); 4 -> 1f - 0.5f.pow(1f / p); else -> 0.5f }
        return t0(seg) + u * (t1(seg) - t0(seg))
    }

    /** Eased position at fractional frame [tf] of segment [seg]. */
    fun easedAt(seg: Int, tf: Float): Float {
        val a = t0(seg); val b = t1(seg)
        return easeFn(typeOf(seg), ((tf - a) / (b - a).toFloat()).coerceIn(0f, 1f), easeOf(seg))
    }

    /** Sets the bend of segment [seg] (both channels, creating a holding key on a channel that has none at the segment's start). */
    fun setBend(seg: Int, bend: Offset) {
        val t0 = t0(seg)
        edit(xs, t0, defX) { CamKey(it.t, it.v, it.interp, it.ease, bend.x) }
        edit(ys, t0, defY) { CamKey(it.t, it.v, it.interp, it.ease, bend.y) }
        bumpTimelineRevision()
    }

    /** Sets the interpolation type of segment [seg] (the strength of the ease is kept). */
    fun setType(seg: Int, type: Int) {
        val t0 = t0(seg)
        edit(xs, t0, defX) { CamKey(it.t, it.v, type, it.ease, it.bend) }
        edit(ys, t0, defY) { CamKey(it.t, it.v, type, it.ease, it.bend) }
        bumpTimelineRevision()
    }

    private fun edit(ch: SnapshotStateList<CamKey>, t0: Int, def: Float, f: (CamKey) -> CamKey) {
        var i = ch.indexOfFirst { it.t == t0 }
        if (i < 0) { setKey(ch, t0, evalChan(ch, t0, def)); i = ch.indexOfFirst { it.t == t0 } } // no key of this channel here: hold the current value so the segment has an owner
        if (i >= 0) ch[i] = f(ch[i])
    }

    /** Nearest point of the path to screen point [sp]: (segment, frame, screen distance), or null without a path. */
    fun nearest(sp: Offset, toScr: (Offset) -> Offset): Triple<Int, Float, Float>? {
        var best: Triple<Int, Float, Float>? = null
        for (s in 0 until segmentCount) {
            val a = t0(s); val b = t1(s)
            val n = (b - a).coerceIn(4, 48) * 2
            var prev = toScr(pos(a.toFloat())); var prevT = a.toFloat()
            for (k in 1..n) {
                val tf = a + (b - a) * k / n.toFloat()
                val cur = toScr(pos(tf))
                val ab = cur - prev; val l2 = ab.x * ab.x + ab.y * ab.y
                val q = if (l2 < 1e-6f) 0f else (((sp.x - prev.x) * ab.x + (sp.y - prev.y) * ab.y) / l2).coerceIn(0f, 1f)
                val foot = prev + ab * q
                val dist = hypot(sp.x - foot.x, sp.y - foot.y)
                if (best == null || dist < best.third) best = Triple(s, prevT + (tf - prevT) * q, dist)
                prev = cur; prevT = tf
            }
        }
        return best
    }

    companion object {
        fun forCamera(cam: Camera, cut: Cut): Trajectory =
            Trajectory(cam.xs, cam.ys, null, null, false, Offset.Zero, Offset.Zero, Offset(cut.w / 2f, cut.h / 2f), cut.w / 2f, cut.h / 2f)

        fun forFolder(f: Layer, cut: Cut, content: android.graphics.RectF): Trajectory {
            val c = Offset(cut.w / 2f, cut.h / 2f)
            val rc = Offset(content.centerX(), content.centerY())
            return Trajectory(f.transformX, f.transformY, f.transformScale, f.transformRotation, true, rc, c, rc, 0f, 0f)
        }
    }
}

/** State of a pen gesture on the trajectory line (down on the line or on a bezier handle). */
class TrajGesture {
    var seg = -1; var tf = 0f
    var pos = Offset.Zero; var bend = Offset.Zero
    var w = 1f
    var snap: Snap? = null
    var changed = false
}

/** Colours of the segments by interpolation type: hold, linear, curve, smooth in, smooth out (the same as the timeline's curve lines). */
private val TRAJ_COLORS = listOf(Color(0xFF9E9E9E), Color(0xFF4FC3F7), Color(0xFF81C784), Color(0xFFFFB74D), Color(0xFFBA68C8))
private val TRAJ_ORANGE = Color(0xFFFF9800)

/** A dotted line from the original position [from] to the current one [to] (screen space), with a hollow ring on the original and a dot on the current. */
fun DrawScope.drawMoveTrace(from: Offset, to: Offset, px1: Float) {
    if ((to - from).getDistance() < 3f * px1) return
    val dash = PathEffect.dashPathEffect(floatArrayOf(7f * px1, 6f * px1), 0f)
    drawLine(Color.Black.copy(alpha = 0.55f), from, to, 3.2f * px1, cap = StrokeCap.Round, pathEffect = dash)
    drawLine(Color.White, from, to, 1.8f * px1, cap = StrokeCap.Round, pathEffect = dash)
    drawCircle(Color.Black.copy(alpha = 0.55f), 5.5f * px1, from, style = Stroke(3f * px1))
    drawCircle(Color.White, 5.5f * px1, from, style = Stroke(1.6f * px1))
    drawCircle(Color.White, 4.5f * px1, to)
    drawCircle(Color.Black, 4.5f * px1, to, style = Stroke(1.2f * px1))
}

/**
 * The path of [tr] on the canvas (screen space through [toScr]): coloured segments, a perpendicular tick on every frame (thinned on long segments), the key dots, the
 * playhead's position, and when [selected] the bezier handles. [activeSeg] = segment picked for the bar (-1 = none). [curT] = the playhead frame.
 */
fun DrawScope.drawTrajectory(tr: Trajectory, toScr: (Offset) -> Offset, curT: Int, selected: Boolean, activeSeg: Int, px1: Float) {
    drawMoveTrace(toScr(tr.origin), toScr(tr.pos(curT.toFloat())), px1)
    if (!tr.hasPath) return
    for (s in 0 until tr.segmentCount) {
        val a = tr.t0(s); val b = tr.t1(s)
        val type = tr.typeOf(s)
        val color = TRAJ_COLORS[type.coerceIn(0, TRAJ_COLORS.size - 1)]
        val on = selected && (activeSeg < 0 || s == activeSeg)
        // the line itself, sampled finely enough for a bend
        val n = (b - a).coerceIn(4, 48) * 2
        val pts = ArrayList<Offset>(n + 1)
        for (k in 0..n) pts.add(toScr(tr.pos(a + (b - a) * k / n.toFloat())))
        if (type == 0) { // hold: the value stays and then jumps, so the segment is shown as a faint dashed jump
            drawLine(color.copy(alpha = 0.55f), pts.first(), pts.last(), 1.5f * px1, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * px1, 6f * px1), 0f))
        } else {
            if (selected) for (k in 1 until pts.size) drawLine(Color.Black.copy(alpha = 0.5f), pts[k - 1], pts[k], (if (on) 5.5f else 4.2f) * px1, cap = StrokeCap.Round)
            for (k in 1 until pts.size) drawLine(color, pts[k - 1], pts[k], (if (on) 3f else if (selected) 2.4f else 1.8f) * px1, cap = StrokeCap.Round)
        }
        // perpendicular ticks on every frame: their spacing is the speed (even = linear)
        if (type != 0) {
            val frames = b - a
            val stepF = max(1, (frames + 119) / 120)
            var f = a
            while (f <= b) {
                val p = toScr(tr.pos(f.toFloat()))
                val p0 = toScr(tr.pos(max(a.toFloat(), f - 0.35f))); val p1 = toScr(tr.pos(min(b.toFloat(), f + 0.35f)))
                val tg = p1 - p0; val tl = tg.getDistance()
                if (tl > 1e-3f) {
                    val nrm = Offset(-tg.y / tl, tg.x / tl)
                    val key = f == a || f == b
                    val half = (if (key) 8f else 4.5f) * px1
                    drawLine(Color.Black.copy(alpha = 0.55f), p - nrm * half, p + nrm * half, 2.6f * px1)
                    drawLine(if (f == curT) Color.White else color, p - nrm * half, p + nrm * half, 1.4f * px1)
                }
                f += stepF
            }
        }
    }
    // key dots
    for (t in tr.times) {
        val p = toScr(tr.pos(t.toFloat()))
        drawCircle(Color.Black, 6f * px1, p)
        drawCircle(if (t == curT) Color.White else Color(0xFFFFC107), 4.2f * px1, p)
    }
    // the playhead's own position
    if (curT >= tr.times.first() && curT <= tr.times.last()) {
        val p = toScr(tr.pos(curT.toFloat()))
        drawCircle(Color.White, 9f * px1, p, style = Stroke(2f * px1))
    }
    if (!selected) return
    // bezier handles: the active segment always, any bent segment too; a dashed chord and a line from it to the handle show the bend
    for (s in 0 until tr.segmentCount) {
        val bend = tr.bendOf(s)
        val bent = abs(bend.x) > 0.05f || abs(bend.y) > 0.05f
        if (s != activeSeg && !bent) continue
        val th = tr.handleTime(s) ?: continue
        val h = toScr(tr.pos(th))
        val a = toScr(tr.pos(tr.t0(s).toFloat())); val b = toScr(tr.pos(tr.t1(s).toFloat()))
        val dash = PathEffect.dashPathEffect(floatArrayOf(5f * px1, 5f * px1), 0f)
        drawLine(Color.White.copy(alpha = 0.55f), a, b, 1.2f * px1, pathEffect = dash)
        val mid = (a + b) / 2f
        drawLine(Color.White.copy(alpha = 0.55f), mid, h, 1.2f * px1, pathEffect = dash)
        drawCircle(Color.Black, 11f * px1, h)
        drawCircle(if (s == activeSeg) TRAJ_ORANGE else Color.White, 9f * px1, h)
        drawCircle(Color.Black, 3f * px1, h)
    }
}

/**
 * The bar shown while the trajectory line is selected: the interpolation type of the picked segment (all segments when none is picked), Reset bezier, Reset (bezier
 * and type back to linear) and Done. Uses the same [CurveIcon] buttons as the timeline's curve row.
 */
@Composable
fun TrajectoryBar(ed: Editor, cut: Cut, tr: Trajectory, modifier: Modifier = Modifier) {
    val seg = ed.trajSeg.takeIf { it in 0 until tr.segmentCount } ?: -1
    val shown = if (seg >= 0) tr.typeOf(seg) else if (tr.segmentCount > 0) tr.typeOf(0) else ed.interp
    val segs: List<Int> = if (seg >= 0) listOf(seg) else (0 until tr.segmentCount).toList()
    Row(modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xEE34343C)).padding(4.dp)) {
        androidx.compose.material3.Icon(Icons.Filled.Timeline, null, Modifier.padding(horizontal = 8.dp, vertical = 10.dp), tint = Color(0xFFBDBDC8))
        for (t in 0..4) CurveIcon(t, shown == t, 36.dp) { cut.record { for (s in segs) tr.setType(s, t) } }
        IconBtn(Icons.Filled.Refresh, tip = if (seg >= 0) "Reset the bezier of the picked segment (straight again)" else "Reset the bezier of every segment (straight again)") {
            cut.record { for (s in segs) tr.setBend(s, Offset.Zero) }
        }
        IconBtn(Icons.Filled.Close, tip = "Done: deselect the trajectory line") { ed.trajOn = false; ed.trajSeg = -1 }
    }
}
