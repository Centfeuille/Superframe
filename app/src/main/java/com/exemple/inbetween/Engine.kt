package com.example.inbetween

import android.graphics.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.geometry.Offset
import kotlin.math.*

/** A finished stroke. p = repeated (x, y, widthScale, alphaScale) in document space. */
/** kind 0 = stroke (runs = the selection it was drawn inside, if any), 1 = fill, 2 = region transform, 3 = external reference image path + matrix m, 4 = region warp (runs + m = [cols, rows, mesh vertices...]). */
class Ink(val p: FloatArray, val color: Int, val b: Brush, val kind: Int = 0, val runs: IntArray? = null, val m: FloatArray? = null, val data: ByteArray? = null,
          /** Seed of the dab jitter (scatter, size, rotation, opacity): stored with the stroke so it is drawn the same every time it is rebuilt. */
          val seed: Int = 0, val tilts: FloatArray? = null, val orientations: FloatArray? = null) {
    /** Parsed form of a vector line (kind 5), kept by [toVectorStroke] so a line that did not change is parsed once, not on every hover, selection, commit and rebuild. An Ink is never edited in place. */
    @Volatile @JvmField var vecStroke: VectorStroke? = null
}

/** A fresh jitter seed for a new stroke of brush [b] (0 when the brush has no dab jitter). */
fun newInkSeed(b: Brush): Int = if (b.scatter > 0f || b.sizeJitter > 0f || b.angleJitter > 0f || b.opacityJitter > 0f || b.spacingJitter > 0f) java.util.Random().nextInt() else 0

private fun lerpRgb(a: Int, b: Int, t: Float): Int {
    val ar = (a shr 16) and 255; val ag = (a shr 8) and 255; val ab = a and 255
    val br = (b shr 16) and 255; val bg = (b shr 8) and 255; val bb = b and 255
    return ((ar + (br - ar) * t).roundToInt().coerceIn(0, 255) shl 16) or ((ag + (bg - ag) * t).roundToInt().coerceIn(0, 255) shl 8) or (ab + (bb - ab) * t).roundToInt().coerceIn(0, 255)
}

/** Dab speed (document px per second) that counts as "fastest" for the velocity taper. */
private const val VEL_MAX = 2500f

private fun smooth(t: Float) = t * t * (3f - 2f * t)
private fun hash(x: Float, y: Float): Float { val h = sin(x * 73.1f + y * 19.7f) * 43758.547f; return h - floor(h) }

// ---------- dab tips ----------
/** Built-in dab tips. Ids 0–3 are preserved for existing brushes; new shapes are append-only. */
val TIP_NAMES = listOf("Circle", "Triangle", "Square", "Etched", "Ellipse", "Chisel", "Pointed oval", "Bristle", "Tapered", "Splatter", "Diamond", "Rough edge")
private object Tips {
    private val m = HashMap<Int, Bitmap>()
    /** Bitmap masks for the soft circle and etched tip; the other built-in silhouettes are drawn in PathStamper. */
    @Synchronized fun get(shape: Int, h: Float): Bitmap = m.getOrPut(shape * 100000 + (h * 50).roundToInt()) { build(shape, h) }
    private fun build(shape: Int, h: Float): Bitmap {
        val n = 128
        val px = IntArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
            val dx = x + 0.5f - n / 2f; val dy = y + 0.5f - n / 2f
            val r = hypot(dx, dy) / (n / 2f)
            val a = if (shape == 3) {
                // etched: the rim wanders with the angle, and the band along it is eaten away speckle by speckle
                val ang = atan2(dy, dx)
                val edge = 0.80f + 0.12f * sin(ang * 7f) + 0.06f * sin(ang * 17f + 1.3f)
                val band = 0.16f
                if (r >= edge + 0.04f) 0f else if (r <= edge - band) 1f else if (hash(x.toFloat(), y.toFloat()) > (r - (edge - band)) / (band + 0.04f)) 1f else 0f
            } else if (r >= 1f) 0f else if (r <= h) 1f else 1f - smooth((r - h) / (1f - h))
            px[y * n + x] = ((a * 255).toInt() shl 24) or 0xFFFFFF
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }
}

// ---------- brush textures: seamless ALPHA_8 tiles anchored to the document (paper tooth stays put under the pen) ----------
val TEXTURE_NAMES = listOf("None", "Paper", "Canvas", "Stipple", "Hatch", "Graphite", "Dry Brush", "Charcoal", "Washi", "Halftone", "Watercolor", "Crosshatch", "Woodcut", "Impasto", "Sponge", "Spray")
object Textures {
    private const val LEGACY_N = 128
    private const val PAINTERLY_N = 256
    private fun lattice(i: Int, j: Int, period: Int): Float = hash(Math.floorMod(i, period).toFloat() * 1.7f + 3f, Math.floorMod(j, period).toFloat() * 2.3f + 5f)
    private fun noise(x: Float, y: Float, cell: Int, tileSize: Int): Float {
        val period = tileSize / cell
        val gx = x / cell; val gy = y / cell
        val i = floor(gx).toInt(); val j = floor(gy).toInt()
        val fx = smooth(gx - i); val fy = smooth(gy - j)
        val a = lattice(i, j, period); val b = lattice(i + 1, j, period); val c = lattice(i, j + 1, period); val d = lattice(i + 1, j + 1, period)
        return (a + (b - a) * fx) * (1f - fy) + (c + (d - c) * fx) * fy
    }
    /** Soft, jittered circular deposits. Cell hashes wrap at the tile boundary, so particles remain seamless. */
    private fun spots(x: Float, y: Float, spacing: Int, tileSize: Int, radiusMin: Float, radiusMax: Float): Float {
        val period = tileSize / spacing
        val gx = floor(x / spacing).toInt(); val gy = floor(y / spacing).toInt()
        var best = 0f
        for (oy in -1..1) for (ox in -1..1) {
            val cx = gx + ox; val cy = gy + oy
            val a = lattice(cx, cy, period)
            val b = lattice(cx + 19, cy - 7, period)
            val c = lattice(cx - 11, cy + 23, period)
            val px = (cx + 0.18f + 0.64f * a) * spacing
            val py = (cy + 0.18f + 0.64f * b) * spacing
            val radius = radiusMin + (radiusMax - radiusMin) * c
            val d = hypot(x - px, y - py)
            val edge = (1f - smooth(((d - radius * 0.58f) / max(radius * 0.72f, 0.5f)).coerceIn(0f, 1f)))
            best = max(best, edge)
        }
        return best
    }
    /** 1 = full ink, lower = less ink at that pixel. Every pattern repeats on its tile. */
    private fun ink(id: Int, x: Int, y: Int, tileSize: Int): Float {
        val xf = x.toFloat() + 0.5f
        val yf = y.toFloat() + 0.5f
        fun n(cell: Int) = noise(xf, yf, cell, tileSize)
        return when (id) {
            1 -> { val v = n(4) * 0.65f + n(2) * 0.35f; 0.12f + 0.88f * smooth(((v - 0.25f) / 0.4f).coerceIn(0f, 1f)) }
            2 -> { val u = abs(sin(PI.toFloat() * x / 4f)); val w = abs(sin(PI.toFloat() * y / 4f)); 0.35f + 0.65f * (if (((x / 4) + (y / 4)) % 2 == 0) u else w) }
            3 -> if (lattice(x, y, tileSize) > 0.45f) 1f else 0.08f
            4 -> if ((x + y) % 8 < 4) 1f else 0.12f
            // Graphite: soft layered tooth, fine directional pencil grain and occasional paper flecks.
            5 -> {
                val tooth = n(8) * 0.42f + n(4) * 0.34f + n(2) * 0.24f
                val grain = 0.78f + 0.22f * (0.5f + 0.5f * sin(2f * PI.toFloat() * (yf + 0.22f * sin(xf * PI.toFloat() / 16f)) / 4f))
                (0.18f + 0.82f * smooth(((tooth * grain - 0.18f) / 0.7f).coerceIn(0f, 1f)))
            }
            // Dry brush: broken, horizontal bristle tracks with uneven pigment deposits.
            6 -> {
                val track = abs(sin(2f * PI.toFloat() * yf / 8f + 0.35f * (n(16) - 0.5f)))
                val breakup = n(4) * 0.62f + n(2) * 0.38f
                if (track < 0.42f && breakup > 0.22f) (0.22f + 0.78f * breakup) else 0.06f + 0.12f * breakup
            }
            // Charcoal: broad dusty masses, granular midtones and scattered darker particles.
            7 -> {
                val dust = n(16) * 0.48f + n(8) * 0.32f + n(2) * 0.20f
                val fleck = lattice(floor(xf / 2f).toInt(), floor(yf / 2f).toInt(), tileSize / 2)
                (0.08f + 0.92f * smooth(((dust + (if (fleck > 0.84f) 0.16f else 0f) - 0.24f) / 0.62f).coerceIn(0f, 1f)))
            }
            // Washi: fine, mostly vertical paper fibres over a soft handmade-paper base.
            8 -> {
                val fibre = abs(sin(2f * PI.toFloat() * xf / 4f + 0.45f * (n(16) - 0.5f)))
                val base = n(8) * 0.55f + n(2) * 0.45f
                (0.48f + 0.34f * base + 0.18f * (1f - fibre)).coerceIn(0f, 1f)
            }
            // Halftone: clean, evenly spaced dots with a tiny organic variation in dot radius.
            9 -> {
                val dx = Math.floorMod(x, 8).toFloat() - 3.5f
                val dy = Math.floorMod(y, 8).toFloat() - 3.5f
                val r = 2.35f + (n(8) - 0.5f) * 0.35f
                0.08f + 0.92f * (1f - smooth(((hypot(dx, dy) - r) / 0.8f).coerceIn(0f, 1f)))
            }
            // Watercolor: softly pooled pigment edges with fine granulation inside each wash.
            10 -> {
                val wash = n(16) * 0.48f + n(8) * 0.30f + n(4) * 0.22f
                val edge = 1f - abs(n(8) - 0.5f) * 2f
                val granule = n(2)
                (0.16f + 0.60f * wash + 0.16f * edge + 0.08f * granule).coerceIn(0f, 1f)
            }
            // Crosshatch: two crossing families of fine engraved lines, unlike the single Hatch pattern.
            11 -> {
                val a = abs(sin(2f * PI.toFloat() * (x + y) / 8f))
                val b = abs(sin(2f * PI.toFloat() * (x - y) / 8f))
                val lines = min(a, b)
                (0.10f + 0.90f * (1f - smooth(((lines - 0.16f) / 0.32f).coerceIn(0f, 1f))))
            }
            // Woodcut: long, gently wandering carved channels with occasional ink breaks.
            12 -> {
                val wander = 1.8f * sin(2f * PI.toFloat() * yf / 32f) + 0.7f * sin(2f * PI.toFloat() * yf / 16f)
                val ridge = abs(sin(2f * PI.toFloat() * (xf + wander) / 8f))
                val grain = n(16) * 0.55f + n(4) * 0.45f
                if (ridge < 0.30f && grain > 0.20f) 0.18f + 0.82f * grain else 0.08f + 0.10f * grain
            }
            // Impasto: broad, continuous pigment relief with softly blended ridges, not thresholded pixel islands.
            13 -> {
                val body = n(32) * 0.48f + n(16) * 0.32f + n(8) * 0.20f
                val ridge = abs(n(8) - n(16))
                val crest = smooth(((ridge - 0.035f) / 0.34f).coerceIn(0f, 1f))
                (0.22f + 0.58f * smooth(((body - 0.16f) / 0.72f).coerceIn(0f, 1f)) + 0.20f * crest).coerceIn(0f, 1f)
            }
            // Sponge: connected soft pigment blooms with rounded, feathered pores at several scales.
            14 -> {
                val bloom = n(32) * 0.46f + n(16) * 0.34f + n(8) * 0.20f
                val pores = max(spots(xf, yf, 8, tileSize, 1.2f, 2.2f), spots(xf + 13f, yf - 9f, 16, tileSize, 1.8f, 3.4f) * 0.62f)
                val body = 0.18f + 0.78f * smooth(((bloom - 0.20f) / 0.62f).coerceIn(0f, 1f))
                (body * (1f - 0.68f * pores)).coerceIn(0f, 1f)
            }
            // Spray: individually feathered droplets over a fine continuous mist; no block-cell sampling.
            15 -> {
                val mist = n(8) * 0.30f + n(4) * 0.24f + n(2) * 0.16f
                val fine = spots(xf, yf, 4, tileSize, 0.45f, 1.15f)
                val drops = max(spots(xf + 7f, yf + 17f, 32, tileSize, 1.6f, 3.8f), spots(xf - 11f, yf + 3f, 16, tileSize, 0.8f, 2.0f) * 0.72f)
                (0.035f + 0.18f * mist + 0.30f * fine + 0.48f * drops).coerceIn(0f, 1f)
            }
            else -> 1f
        }
    }
    private val tiles = HashMap<Int, Bitmap>()
    /** Seamless ALPHA_8 tile for texture [id] at strength [amt] (0..1), or null for "None". Alpha 255 = full ink. */
    @Synchronized fun tile(id: Int, amt: Float, invert: Boolean = false): Bitmap? {
        if (id <= 0 || id >= TEXTURE_NAMES.size) return null
        val q = (amt.coerceIn(0f, 1f) * 20f).roundToInt()
        val size = if (id >= 13) PAINTERLY_N else LEGACY_N
        return tiles.getOrPut(id * 100 + q + (if (invert) 1_000_000 else 0)) {
            val strength = q / 20f
            val bytes = ByteArray(size * size)
            for (y in 0 until size) for (x in 0 until size) {
                val v = ink(id, x, y, size)
                val alpha = (1f - strength * (1f - (if (invert) 1f - v else v))).coerceIn(0f, 1f) * 255f
                bytes[y * size + x] = (if (id <= 12) alpha.toInt() else alpha.roundToInt()).toByte()
            }
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
            bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(bytes))
            bmp
        }
    }
}

/** Where brush dabs end up: one bitmap canvas, or the tiles of an unbounded cel (see Tiles.kt). */
interface DabSink {
    fun circle(x: Float, y: Float, r: Float, paint: Paint)
    fun tip(bmp: Bitmap, rect: RectF, paint: Paint)
    /** The colour already under (x, y): alpha-weighted average ARGB (not premultiplied) of a few samples within [r], or 0 when there is nothing. For wet mixing; sinks that cannot read back return 0. */
    fun sample(x: Float, y: Float, r: Float): Int = 0
}

class CanvasSink(private val cv: Canvas) : DabSink {
    override fun circle(x: Float, y: Float, r: Float, paint: Paint) { cv.drawCircle(x, y, r, paint) }
    override fun tip(bmp: Bitmap, rect: RectF, paint: Paint) { cv.drawBitmap(bmp, null, rect, paint) }
}

/** Stamps dabs along a Catmull-Rom curve through the points it is fed. */
class PathStamper(private val sink: DabSink, private val b: Brush, private val argb: Int, seed: Int = 0) {
    constructor(cv: Canvas, b: Brush, argb: Int, seed: Int = 0) : this(CanvasSink(cv), b, argb, seed)
    private val q = FloatArray(24)
    private var cnt = 0; private var begun = false; private var carry = 0f
    var dabCount: Long = 0; private set
    var scratchPixels: Long = 0; private set
    var footprintPixels: Long = 0; private set
    var segmentNanos: Long = 0; private set
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        isAntiAlias = b.aa > 0.02f
        val c = if (b.erase) Color.BLACK else argb
        color = c; colorFilter = PorterDuffColorFilter(c, PorterDuff.Mode.SRC_IN)
        if (b.erase) xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }
    // Paint per dab. Classic brushes: opacity x flow builds up where dabs overlap. Capped brushes: only flow does, and opacity is applied
    // once to the whole stroke (the stroke is stamped into its own tile set and laid on the cel at b.opacity: see Session / TileSet.stamp).
    private val flow = 1f - (1f - (if (b.capped && !b.erase) 1f else b.opacity.coerceIn(0f, 1f)) * b.flow.coerceIn(0f, 1f)).pow(b.spacing.coerceIn(0.02f, 1f))
    private val imgTip: Bitmap? = if (b.tipImg != 0) BrushAssets.mask(b.tipImg) else null
    // Anti-aliasing slider: 0 = hard, aliased edges. Above that the edges are anti-aliased, and the extra feather grows slowly at first
    // (cubic: 0.5 -> 0.4 px, 0.75 -> 1.3 px, 1 -> 3 px), so the low end of the slider is easy to control.
    private val aaBlur = if (b.aa > 0.02f) 3f * b.aa * b.aa * b.aa else 0f
    private val tileShader = (if (b.texImg != 0) BrushAssets.textureTile(b.texImg, b.textureAmt, b.texInvert) else Textures.tile(b.textureId, b.textureAmt, b.texInvert))
        ?.let { BitmapShader(it, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
    private val shapePaint = Paint().apply { color = Color.WHITE; isAntiAlias = b.aa > 0.02f }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val multPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN); shader = tileShader }
    private val blurs = HashMap<Int, BlurMaskFilter>()
    private val tmpMatrix = Matrix()
    private val tri = Path()
    // dab jitter: every dab draws the same number of random values from this seeded generator
    private val jit = b.scatter > 0f || b.sizeJitter > 0f || b.angleJitter > 0f || b.opacityJitter > 0f || b.spacingJitter > 0f
    private val rng = java.util.Random(seed.toLong() * 2654435761L + 12345L)
    // wet mix: the colour picked up from under the brush, and how far the brush has moved since it last touched paint
    private val wet = b.wet > 0.01f && !b.erase
    private val wetLen = 30f + 800f * b.wetLength.coerceIn(0f, 1f)
    private var carryOn = false; private var carryRgb = 0; private var wetDist = 0f; private var wetLast = 0
    private var lastDabX = Float.NaN; private var lastDabY = 0f
    // stroke direction (smoothed unit vector) for tips that follow the stroke, and the stroke start for textures that move with it
    private var dirX = 1f; private var dirY = 0f; private var startX = 0f; private var startY = 0f

    private fun wetColor(x: Float, y: Float, r: Float, press: Float) {
        if (!lastDabX.isNaN()) wetDist += hypot(x - lastDabX, y - lastDabY)
        lastDabX = x; lastDabY = y
        val under = sink.sample(x, y, r)
        val ua = under ushr 24
        if (ua > 12) { // over paint: the carried colour moves toward it, faster where the paint is denser
            carryRgb = if (carryOn) lerpRgb(carryRgb, under and 0xFFFFFF, (0.35f * ua / 255f).coerceAtMost(0.6f)) else under and 0xFFFFFF
            carryOn = true; wetDist = 0f
        }
        // pressure -> wetness: positive = a heavy press mixes more (uses the pressure -> flow curve); negative = a light touch mixes more
        val wp = b.wetPressure
        val pf = if (wp >= 0f) 1f - wp * (1f - press) else 1f + wp * press
        val sigma = if (carryOn) (b.wet * pf * exp(-wetDist / wetLen)).coerceIn(0f, 1f) else 0f // fades back to the ink colour with distance
        val c = (argb and 0xFF000000.toInt()) or (lerpRgb(argb and 0xFFFFFF, carryRgb, sigma) and 0xFFFFFF)
        if (c != wetLast) { wetLast = c; paint.color = c; paint.colorFilter = PorterDuffColorFilter(c, PorterDuff.Mode.SRC_IN) }
    }

    private fun set(i: Int, x: Float, y: Float, w: Float, a: Float, tilt: Float, orientation: Float) { q[i * 6] = x; q[i * 6 + 1] = y; q[i * 6 + 2] = w; q[i * 6 + 3] = a; q[i * 6 + 4] = tilt; q[i * 6 + 5] = orientation }

    fun add(x: Float, y: Float, w: Float, a: Float, tilt: Float = 0f, orientation: Float = 0f) {
        if (cnt == 0) { for (i in 0 until 4) set(i, x, y, w, a, tilt, orientation); cnt = 1; startX = x; startY = y; return }
        System.arraycopy(q, 6, q, 0, 18); set(3, x, y, w, a, tilt, orientation); cnt++
        val t0 = if (Perf.active) System.nanoTime() else 0L
        segment()
        if (t0 != 0L) segmentNanos += System.nanoTime() - t0
    }

    fun finish() {
        if (cnt == 1) dab(q[18], q[19], q[20], q[21], q[22], q[23]) else if (cnt > 1) add(q[18], q[19], q[20], q[21], q[22], q[23])
    }

    private fun cr(p0: Float, p1: Float, p2: Float, p3: Float, t: Float) =
        0.5f * (2f * p1 + (-p0 + p2) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t * t + (-p0 + 3f * p1 - 3f * p2 + p3) * t * t * t)

    private fun segment() {
        val len = hypot(q[12] - q[6], q[13] - q[7])
        if (!begun) {
            if (len > 0.01f) { dirX = (q[12] - q[6]) / len; dirY = (q[13] - q[7]) / len } // the first dab already faces the way the stroke starts
            dab(q[6], q[7], q[8], q[9], q[10], q[11]); begun = true
        }
        if (len < 0.01f) return
        val m = max(1, ceil(len / 1.5f).toInt())
        var lx = q[6]; var ly = q[7]
        for (k in 1..m) {
            val t = k / m.toFloat()
            val x = cr(q[0], q[6], q[12], q[18], t); val y = cr(q[1], q[7], q[13], q[19], t)
            val w = q[8] + (q[14] - q[8]) * t; val a = q[9] + (q[15] - q[9]) * t; val tilt = q[10] + (q[16] - q[10]) * t
            var orientationDelta = q[17] - q[11]; while (orientationDelta > PI.toFloat()) orientationDelta -= 2f * PI.toFloat(); while (orientationDelta < -PI.toFloat()) orientationDelta += 2f * PI.toFloat()
            val orientation = q[11] + orientationDelta * t
            val sx = x - lx; val sy = y - ly; val sl = hypot(sx, sy)
            if (sl > 1e-4f) {
                dirX += (sx / sl - dirX) * 0.3f; dirY += (sy / sl - dirY) * 0.3f
                val dl = hypot(dirX, dirY)
                if (dl > 1e-4f) { dirX /= dl; dirY /= dl }
            }
            carry += sl; lx = x; ly = y
            val spacingVar = if (b.spacingJitter > 0f) b.spacingJitter * (rng.nextFloat() * 2f - 1f) else 0f
            val step = max(0.6f, b.spacing * b.size * w * (1f + spacingVar))
            while (carry >= step) { carry -= step; dab(x, y, w, a, tilt, orientation) }
        }
    }

    private fun dab(x0: Float, y0: Float, w: Float, a: Float, tilt: Float = 0f, orientation: Float = 0f) {
        dabCount++
        // Dab jitter: the same number of random draws for every dab, before anything can return early, so rebuilding the
        // stroke (same seed, same points) places the same dabs.
        var jx = 0f; var jy = 0f; var js = 0f; var ja = 0f; var jo = 0f
        if (jit) { jx = rng.nextFloat() * 2f - 1f; jy = rng.nextFloat() * 2f - 1f; js = rng.nextFloat() * 2f - 1f; ja = rng.nextFloat() * 2f - 1f; jo = rng.nextFloat() }
        val r = b.size * w / 2f * (1f + b.sizeJitter * js).coerceAtLeast(0.2f)
        if (r < 0.25f) return
        footprintPixels += (2f * r + 4f).toLong() * (2f * r + 4f).toLong()
        val press = a.coerceIn(0f, 1f)
        var al = flow * press * (1f - b.opacityJitter * jo)
        var x = x0 + jx * r * b.scatter; var y = y0 + jy * r * b.scatter
        val squash = (b.roundness - b.pressureRoundness * (press - 0.5f) * 0.8f).coerceIn(0.1f, 1f)
        val shaped = b.tip != 0 || imgTip != null || squash < 0.99f // a full round tip looks the same at any angle
        val tiltAngle = b.tiltRotation * (tilt / 1.5708f).coerceIn(0f, 1f) * orientation * 57.29578f
        val angle = if (shaped) b.tipAngle + (if (b.tipFollow) atan2(dirY, dirX) * 57.29578f else 0f) + tiltAngle + b.angleJitter * ja * 180f else 0f
        val rotated = shaped && (abs(angle) > 0.01f || squash < 0.99f)
        if (b.texture > 0f) {
            al *= 1f - b.texture * hash(x0, y0)
            x += (hash(y0, x0) - 0.5f) * r * b.texture * 0.6f
            y += (hash(x0 + 7f, y0 + 3f) - 0.5f) * r * b.texture * 0.6f
        }
        if (wet) wetColor(x, y, r, press)
        paint.alpha = (al * 255).toInt().coerceIn(1, 255)
        val soft = b.hardness < 0.99f
        val direct = tileShader == null && !rotated && (imgTip != null || b.tip == 3 || (b.tip == 0 && (soft || aaBlur < 0.3f)))
        if (direct) {
            if (imgTip != null) sink.tip(imgTip, RectF(x - r, y - r, x + r, y + r), paint)
            else if (b.tip == 0 && !soft) sink.circle(x, y, r, paint)
            else sink.tip(Tips.get(b.tip, b.hardness), RectF(x - r, y - r, x + r, y + r), paint)
            return
        }
        // Shaped / textured / feathered / rotated dab: drawn at its real size into a small scratch bitmap (vector edges, so no scaled-bitmap aliasing),
        // multiplied by the texture, then stamped 1:1.
        val blur = (if (imgTip == null && b.tip != 0 && b.tip != 3) (1f - b.hardness) * r * 0.5f else 0f) + aaBlur
        val margin = ceil(blur * 2f).toInt() + 2
        val ext = if (rotated) r * 1.45f else r // a rotated square reaches further than its radius (a squash only makes it smaller)
        val ox = floor(x - ext).toInt() - margin; val oy = floor(y - ext).toInt() - margin
        val n = ((ceil(2f * ext).toInt() + 2 * margin + 2 + 7) / 8) * 8
        scratchPixels += n.toLong() * n.toLong()
        val sc = ScratchCache.get(n)
        sc.first.eraseColor(0)
        val cv = sc.second
        val cx = x - ox; val cy = y - oy
        shapePaint.maskFilter = if (blur > 0.3f) blurs.getOrPut((blur * 4f).roundToInt()) { BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) } else null
        if (rotated) { cv.save(); cv.rotate(angle, cx, cy); cv.scale(1f, squash, cx, cy) }
        when {
            imgTip != null -> cv.drawBitmap(imgTip, null, RectF(cx - r, cy - r, cx + r, cy + r), bitmapPaint)
            b.tip == 1 -> { tri.rewind(); tri.moveTo(cx, cy - r); tri.lineTo(cx + r, cy + r * 0.85f); tri.lineTo(cx - r, cy + r * 0.85f); tri.close(); cv.drawPath(tri, shapePaint) }
            b.tip == 2 -> cv.drawRect(cx - r * 0.9f, cy - r * 0.9f, cx + r * 0.9f, cy + r * 0.9f, shapePaint)
            b.tip == 3 -> cv.drawBitmap(Tips.get(3, b.hardness), null, RectF(cx - r, cy - r, cx + r, cy + r), bitmapPaint)
            b.tip == 4 -> cv.drawOval(cx - r, cy - r * 0.62f, cx + r, cy + r * 0.62f, shapePaint)
            b.tip == 5 -> { tri.rewind(); tri.moveTo(cx - r, cy - r * 0.38f); tri.lineTo(cx + r, cy - r * 0.38f); tri.lineTo(cx + r * 0.42f, cy + r * 0.38f); tri.lineTo(cx - r * 0.42f, cy + r * 0.38f); tri.close(); cv.drawPath(tri, shapePaint) }
            b.tip == 6 -> { tri.rewind(); tri.moveTo(cx, cy - r); tri.quadTo(cx + r * 0.42f, cy - r * 0.2f, cx + r, cy + r); tri.quadTo(cx, cy + r * 0.48f, cx - r, cy + r); tri.quadTo(cx - r * 0.42f, cy - r * 0.2f, cx, cy - r); tri.close(); cv.drawPath(tri, shapePaint) }
            b.tip == 7 -> { for (j in -3..3) cv.drawLine(cx + j * r * 0.18f, cy - r * 0.8f, cx + j * r * 0.18f, cy + r * 0.8f, Paint(shapePaint).apply { strokeWidth = max(1f, r * 0.12f); strokeCap = Paint.Cap.ROUND }) }
            b.tip == 8 -> { tri.rewind(); tri.moveTo(cx, cy - r); tri.quadTo(cx + r * 0.18f, cy + r * 0.25f, cx + r * 0.34f, cy + r); tri.quadTo(cx, cy + r * 0.78f, cx - r * 0.34f, cy + r); tri.quadTo(cx - r * 0.18f, cy + r * 0.25f, cx, cy - r); tri.close(); cv.drawPath(tri, shapePaint) }
            b.tip == 9 -> { for (j in 0 until 18) { val a0 = j * 2.3999632f; val rr = r * (0.15f + 0.82f * ((j * 37 % 19) / 19f)); val pr = r * (0.035f + 0.085f * ((j * 13 % 11) / 11f)); cv.drawCircle(cx + cos(a0) * rr, cy + sin(a0) * rr, pr, shapePaint) } }
            b.tip == 10 -> { tri.rewind(); for (j in 0 until 4) { val a0 = -PI.toFloat() / 2f + j * PI.toFloat() / 2f; val xx = cx + cos(a0) * r; val yy = cy + sin(a0) * r; if (j == 0) tri.moveTo(xx, yy) else tri.lineTo(xx, yy) }; tri.close(); cv.drawPath(tri, shapePaint) }
            b.tip == 11 -> { tri.rewind(); tri.moveTo(cx - r, cy - r * 0.45f); tri.lineTo(cx - r * 0.42f, cy - r * 0.22f); tri.lineTo(cx - r * 0.12f, cy - r * 0.72f); tri.lineTo(cx + r * 0.2f, cy - r * 0.18f); tri.lineTo(cx + r, cy - r * 0.4f); tri.lineTo(cx + r * 0.48f, cy + r * 0.22f); tri.lineTo(cx + r * 0.18f, cy + r * 0.75f); tri.lineTo(cx - r * 0.34f, cy + r * 0.28f); tri.close(); cv.drawPath(tri, shapePaint) }
            else -> if (soft) cv.drawBitmap(Tips.get(0, b.hardness), null, RectF(cx - r, cy - r, cx + r, cy + r), bitmapPaint) else cv.drawCircle(cx, cy, r, shapePaint)
        }
        if (rotated) cv.restore()
        tileShader?.let {
            val ts = b.texScale.coerceIn(0.25f, 4f) * if (b.texImg == 0 && b.textureId >= 13) 2f else 1f
            tmpMatrix.setScale(ts, ts)
            if (b.texMoving) tmpMatrix.postTranslate(startX - ox, startY - oy) else tmpMatrix.postTranslate(-ox.toFloat(), -oy.toFloat())
            it.setLocalMatrix(tmpMatrix)
            cv.drawRect(0f, 0f, n.toFloat(), n.toFloat(), multPaint)
        }
        sink.tip(sc.first, RectF(ox.toFloat(), oy.toFloat(), (ox + n).toFloat(), (oy + n).toFloat()), paint)
    }
}

/** Per-thread scratch bitmaps for shaped / textured dabs, keyed by their (multiple-of-8) size. */
private object ScratchCache {
    private val local = ThreadLocal<HashMap<Int, Pair<Bitmap, Canvas>>>()
    fun get(n: Int): Pair<Bitmap, Canvas> {
        val m = local.get() ?: HashMap<Int, Pair<Bitmap, Canvas>>().also { local.set(it) }
        if (m.size > 48) m.clear()
        return m.getOrPut(n) { Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).let { it to Canvas(it) } }
    }
}

fun stampInk(cv: Canvas, bmp: Bitmap, k: Ink) {
    when (k.kind) {
        1 -> {
            val p = Paint().apply { color = k.color }; val r = k.runs ?: return
            var i = 0
            while (i < r.size) { cv.drawRect(r[i + 1].toFloat(), r[i].toFloat(), r[i + 2].toFloat(), r[i] + 1f, p); i += 3 }
        }
        2 -> lift(bmp, k.runs ?: return)?.let { drawLift(cv, it, k.m ?: return) }
        3 -> {
            val path = k.data?.toString(Charsets.UTF_8) ?: return
            val img = ReferenceBitmapCache.get(path) ?: return
            val mt = Matrix(); mt.setValues(k.m ?: return)
            cv.drawBitmap(img, mt, Paint(Paint.FILTER_BITMAP_FLAG))
        }
        5 -> k.toVectorStroke()?.let { VectorTessellator.draw(cv, it, Paint(Paint.ANTI_ALIAS_FLAG)) }
        else -> {
            val s = PathStamper(cv, k.b, k.color, k.seed)
            var i = 0
            while (i < k.p.size) { s.add(k.p[i], k.p[i + 1], k.p[i + 2], k.p[i + 3], k.tilts?.getOrNull(i / 4) ?: 0f, k.orientations?.getOrNull(i / 4) ?: 0f); i += 4 }
            s.finish()
        }
    }
}

// ---------- external reference-image bitmap cache (LRU) ----------
object ReferenceBitmapCache {
    @Volatile var resolver: android.content.ContentResolver? = null
    private val map = LinkedHashMap<String, Bitmap>(8, 0.75f, true)
    private val dimensionsMap = HashMap<String, Pair<Int, Int>>()
    private var bytes = 0L
    private const val BUDGET = 96L shl 20

    private fun openLocation(location: String): java.io.InputStream? = try {
        val uri = android.net.Uri.parse(location)
        when (uri.scheme) {
            "content", "file" -> resolver?.openInputStream(uri)
            else -> java.io.FileInputStream(java.io.File(location))
        }
    } catch (_: Exception) { null }

    fun exists(location: String): Boolean = runCatching { openLocation(location)?.use { true } ?: false }.getOrDefault(false)

    private fun sampleFor(w: Int, h: Int): Int {
        var sample = 1
        while (w / sample > 4096 || h / sample > 4096 || (w.toLong() / sample) * (h.toLong() / sample) > 12_000_000L) sample *= 2
        return sample
    }

    @Synchronized fun dimensions(location: String): Pair<Int, Int>? {
        dimensionsMap[location]?.let { return it }
        map[location]?.let { return (it.width to it.height).also { size -> dimensionsMap[location] = size } }
        val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = openLocation(location) ?: return null
        stream.use { BitmapFactory.decodeStream(it, null, opt) }
        if (opt.outWidth <= 0 || opt.outHeight <= 0) return null
        val sample = sampleFor(opt.outWidth, opt.outHeight)
        return ((opt.outWidth / sample).coerceAtLeast(1) to (opt.outHeight / sample).coerceAtLeast(1)).also { dimensionsMap[location] = it }
    }

    @Synchronized fun peek(location: String): Bitmap? = map[location]
    @Synchronized fun get(location: String): Bitmap? {
        map[location]?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val first = openLocation(location) ?: return null
        first.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = sampleFor(bounds.outWidth, bounds.outHeight)
        val second = openLocation(location) ?: return null
        val bmp = second.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        map[location] = bmp; dimensionsMap[location] = bmp.width to bmp.height; bytes += bmp.byteCount.toLong()
        val it = map.entries.iterator()
        while (bytes > BUDGET && map.size > 1 && it.hasNext()) {
            val e = it.next(); if (e.value === bmp) continue
            bytes -= e.value.byteCount.toLong(); it.remove()
        }
        return bmp
    }

    @Synchronized fun removeMissing() {
        val missing = dimensionsMap.keys.filterNot { exists(it) }
        for (key in missing) {
            map.remove(key)?.let { bytes -= it.byteCount.toLong() }
            dimensionsMap.remove(key)
        }
    }
}

// ---------- per-cel Cut-sized bitmap cache (LRU), derived from the tiles ----------
/** Cut-cropped view of a cel for export, thumbnails, flatten and gizmo bounds. The tiles (Tiles.kt) are the source of truth,
 *  so an export always matches what the canvas shows inside the Cut. Entries redraw only when the tiles changed. */
object CelCache {
    class Entry(val bmp: Bitmap) { @Volatile var version = -1L }
    private class Id(val l: Any) {
        override fun equals(other: Any?) = other is Id && other.l === l
        override fun hashCode() = System.identityHashCode(l)
    }
    private val map = LinkedHashMap<Id, Entry>(32, 0.75f, true)
    private var bytes = 0L
    /** Memory budget; the tile cache (what the canvas and playback draw from) follows it with a little headroom. */
    @Volatile var budget = 192L shl 20
        set(v) { field = v; TileCache.budget = maxOf(v + (32L shl 20), TileCache.floorBytes) }

    fun get(list: SnapshotStateList<Ink>, w: Int, h: Int): Entry {
        val ts = TileCache.get(list)
        val e = synchronized(this) {
            val key = Id(list)
            var x = map[key]
            if (x != null && (x.bmp.width != w || x.bmp.height != h)) { map.remove(key); bytes -= x.bmp.byteCount; x = null }
            if (x == null) {
                val n = Entry(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)); map[key] = n; bytes += n.bmp.byteCount
                val iter = map.entries.iterator()
                while (bytes > budget && iter.hasNext()) {
                    val en = iter.next()
                    if (en.value === n) continue
                    bytes -= en.value.bmp.byteCount; iter.remove()
                }
                n
            } else x
        }
        synchronized(e) {
            val v = ts.version
            if (e.version != v) { e.bmp.eraseColor(0); ts.drawCrop(Canvas(e.bmp), w, h); e.version = v }
        }
        return e
    }

    /** Prepare the current frame and upcoming frames off the UI thread (builds the tile sets the canvas draws from). */
    fun prefetch(cut: Cut, from: Int, ahead: Int) {
        val total = cut.total().coerceAtLeast(1)
        fun estimatedBytes(t: Int): Long {
            val seen = java.util.IdentityHashMap<Any, Boolean>()
            var sum = 0L
            for (layer in cut.layers) {
                if (!layer.visible || layer.kind == 2 || layer.kind == 3 || layer.kind == 5 || layer.isGroup) continue
                val cel = layer.drawCel(t) ?: continue
                if (cel.strokes.isNotEmpty() && seen.put(cel.strokes, true) == null) sum += TileCache.peek(cel.strokes)?.approxBytes ?: (cut.w.toLong() * cut.h.toLong() * 4L)
            }
            return sum
        }
        val cap = TileCache.budget
        // If one frame cannot fit as a whole, don't churn the LRU cache; the canvas renders its layers in order.
        if (estimatedBytes(from) > cap) return
        // Prepare only a short rolling window; current frame is processed last and remains hottest in the cache.
        for (k in ahead.coerceIn(0, 2) downTo 0) {
            if (estimatedBytes((from + k) % total) > cap) continue
            val t = (from + k) % total
            for (l in cut.layers) {
                if (!l.visible || l.kind == 2 || l.kind == 3 || l.isGroup) continue
                val c = l.drawCel(t) ?: continue
                if (c.strokes.isNotEmpty() && l.kind != 5) TileCache.get(c.strokes)
            }
        }
    }
    /** The frame [k] steps after [t] inside the playback window [a, b] (wrapping, like the playback clock). */
    private fun stepIn(t: Int, k: Int, a: Int, b: Int): Int { val span = (b - a + 1).coerceAtLeast(1); return a + ((t - a + k) % span + span) % span }

    private fun playCels(cut: Cut, t: Int): List<SnapshotStateList<Ink>> {
        val out = ArrayList<SnapshotStateList<Ink>>(); val seen = java.util.IdentityHashMap<Any, Boolean>()
        for (l in cut.layers) {
            if (!l.visible || l.kind == 2 || l.kind == 3 || l.kind == 5 || l.isGroup) continue
            val c = l.drawCel(t) ?: continue
            if (c.strokes.isNotEmpty() && seen.put(c.strokes, true) == null) out.add(c.strokes)
        }
        return out
    }

    /**
     * Playback look-ahead: builds the drawings of the frames after [from] inside the playback window [a, b], nearest first, up to [ahead] frames (about a second) and
     * while their tiles fit in 60 % of the tile budget (a window bigger than the cache only evicts what it just built). Runs on the caller's background thread and stops
     * between cels when [cancelled] says so. Returns how many frames, counted from [from], are ready in a row.
     */
    fun prefetchWindow(cut: Cut, from: Int, a: Int, b: Int, ahead: Int, cancelled: () -> Boolean): Int {
        val cap = TileCache.budget * 6L / 10L
        var used = 0L; var ready = 0; var unbroken = true
        val known = ArrayList<Long>()
        val counted = java.util.IdentityHashMap<Any, Boolean>()
        for (k in 0..ahead) {
            if (cancelled()) return ready
            val t = stepIn(from, k, a, b)
            val cels = playCels(cut, t)
            var frameBytes = 0L
            for (s in cels) if (counted.put(s, true) == null) {
                val have = TileCache.peek(s)?.approxBytes
                if (have != null) known.add(have)
                frameBytes += have ?: (if (known.isEmpty()) cut.w.toLong() * cut.h.toLong() * 4L else known.sum() / known.size)
            }
            if (k == 0 && frameBytes > TileCache.budget) return 0 // one frame does not fit: drawn layer by layer on demand
            used += frameBytes
            if (k > 0 && used > cap) break
            for (s in cels) { if (cancelled()) return ready; try { TileCache.get(s) } catch (_: Throwable) { unbroken = false } }
            if (unbroken && frameReady(cut, t)) ready++ else unbroken = false
        }
        return ready
    }

    /** True when the next [n] frames from [from] (inside the window [a, b]) are all ready. Never waits for a rebuild. */
    fun windowReady(cut: Cut, from: Int, a: Int, b: Int, n: Int): Boolean { for (k in 0 until n) if (!frameReady(cut, stepIn(from, k, a, b))) return false; return true }

    /** True when all visible raster cels for this tick are ready. Oversized frames are rendered on demand, still in order. */
    fun frameReady(cut: Cut, t: Int): Boolean {
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        var needed = 0L
        for (layer in cut.layers) {
            if (!layer.visible || layer.kind == 2 || layer.kind == 3 || layer.kind == 5 || layer.isGroup) continue
            val cel = layer.drawCel(t) ?: continue
            if (cel.strokes.isNotEmpty() && seen.put(cel.strokes, true) == null) needed += TileCache.peek(cel.strokes)?.approxBytes ?: (cut.w.toLong() * cut.h.toLong() * 4L)
        }
        if (needed > TileCache.budget) return true // Can't retain the whole frame: canvas will draw each layer sequentially.
        return cut.layers.all { l ->
            if (!l.visible || l.kind == 2 || l.kind == 3 || l.isGroup || l.kind == 5) true
            else l.drawCel(t)?.let { c -> c.strokes.isEmpty() || TileCache.peek(c.strokes)?.let { it.count >= c.strokes.size } == true } ?: true
        }
    }
}

// ---------- stabilizers ----------
/** method: 0 none, 1 lazy follow, 2 One Euro (time-based), 3 moving average, 4 spline (distance-resampled), 5 spring (mass-spring-damper string). */
class Stabilizer(method: Int, strength: Int) {
    private val m = if (strength == 0) 0 else method
    private val s = strength / 100f
    var ox = 0f; var oy = 0f
    private var init = false; private var lt = 0L; private var prx = 0f; private var pry = 0f
    private var vx = 0f; private var vy = 0f
    private val e = s.pow(0.6f) // steep start: even low strengths already smooth clearly
    private val k = ((1 - e) * (1 - e) * (1 - e)).coerceAtLeast(0.003f)
    private val minCut = 0.02f + 25f * (1 - e) * (1 - e) * (1 - e) * (1 - e)
    private val n = 1 + (e * 80).toInt()
    private val bx = ArrayDeque<Float>(); private val by = ArrayDeque<Float>()
    private val d = 1.5f + e * 120f
    // method 5: the nib follows the pen through a spring-damper; the pen can move freely inside the string length
    private val slack = 0.5f + 30f * e * e
    private val omega = 6f + 44f * (1f - e) * (1f - e)
    private var nvx = 0f; private var nvy = 0f

    private fun spring(tx: Float, ty: Float, dt: Float) {
        val steps = ceil(dt / 0.004f).toInt().coerceAtLeast(1) // small fixed steps: stable, and independent of the touch sampling rate
        val h = dt / steps
        val w2 = omega * omega; val cd = 2f * 0.9f * omega
        repeat(steps) {
            nvx += (w2 * (tx - ox) - cd * nvx) * h; nvy += (w2 * (ty - oy) - cd * nvy) * h
            ox += nvx * h; oy += nvy * h
        }
    }

    /** One 16 ms step toward the pen's last position (no string slack) when the pen has lifted. True while the nib is still moving. */
    fun settleStep(tx: Float, ty: Float): Boolean {
        if (m != 5) return false
        spring(tx, ty, 0.016f)
        return hypot(tx - ox, ty - oy) > 0.4f || hypot(nvx, nvy) > 4f
    }

    private fun alpha(fc: Float, dt: Float): Float { val a = 2f * PI.toFloat() * fc * dt; return a / (a + 1f) }

    /** Feeds a raw sample; returns true when a new filtered point is available in (ox, oy). */
    fun push(x: Float, y: Float, t: Long): Boolean {
        if (!init) { init = true; ox = x; oy = y; lt = t; prx = x; pry = y; bx.addLast(x); by.addLast(y); return true }
        when (m) {
            1 -> { ox += (x - ox) * k; oy += (y - oy) * k }
            2 -> {
                val dt = max(0.001f, (t - lt) / 1000f); lt = t
                val ad = alpha(1f, dt)
                vx += ((x - prx) / dt - vx) * ad; vy += ((y - pry) / dt - vy) * ad
                prx = x; pry = y
                val a = alpha(minCut + 0.02f * hypot(vx, vy), dt)
                ox += (x - ox) * a; oy += (y - oy) * a
            }
            3 -> {
                bx.addLast(x); by.addLast(y)
                if (bx.size > n) { bx.removeFirst(); by.removeFirst() }
                ox = bx.sum() / bx.size; oy = by.sum() / by.size
            }
            4 -> { if (hypot(x - ox, y - oy) < d) return false; ox = x; oy = y }
            5 -> {
                val dt = ((t - lt) / 1000f).coerceIn(0.001f, 0.05f); lt = t
                val dx = x - ox; val dy = y - oy; val dist = hypot(dx, dy)
                val pull = if (dist <= slack) 0f else (dist - slack) / dist // the string only pulls once it is taut
                spring(ox + dx * pull, oy + dy * pull, dt)
            }
            else -> { ox = x; oy = y }
        }
        return true
    }
}

/** Ramer-Douglas-Peucker in (x, y, radius) space so widths survive simplification. */
private fun simplify(p: FloatArray, size: Float, eps: Float = 0.4f): FloatArray {
    val n = p.size / 4
    if (n < 3) return p
    val keep = BooleanArray(n); keep[0] = true; keep[n - 1] = true
    val st = ArrayList<IntArray>(); st.add(intArrayOf(0, n - 1))
    while (st.isNotEmpty()) {
        val s = st.removeAt(st.size - 1); val a = s[0]; val b = s[1]
        if (b - a < 2) continue
        val ax = p[a * 4]; val ay = p[a * 4 + 1]; val ar = p[a * 4 + 2] * size / 2
        val dx = p[b * 4] - ax; val dy = p[b * 4 + 1] - ay; val dr = p[b * 4 + 2] * size / 2 - ar
        val l2 = dx * dx + dy * dy + dr * dr
        var md = 0f; var mi = -1
        for (i in a + 1 until b) {
            val x = p[i * 4] - ax; val y = p[i * 4 + 1] - ay; val r = p[i * 4 + 2] * size / 2 - ar
            val t = if (l2 > 0f) ((x * dx + y * dy + r * dr) / l2).coerceIn(0f, 1f) else 0f
            val ex = x - t * dx; val ey = y - t * dy; val er = r - t * dr
            val dd = ex * ex + ey * ey + er * er
            if (dd > md) { md = dd; mi = i }
        }
        if (mi >= 0 && md > eps * eps) { keep[mi] = true; st.add(intArrayOf(a, mi)); st.add(intArrayOf(mi, b)) }
    }
    val out = FloatArray(keep.count { it } * 4); var o = 0
    for (i in 0 until n) if (keep[i]) { System.arraycopy(p, i * 4, out, o, 4); o += 4 }
    return out
}

// ---------- one live pen stroke ----------
/** Stabilizes input, computes width/alpha per point (pressure, tilt, tapers) and stamps live into the cel bitmap. */
/** The single thread that stamps live strokes (see Session.stampLater). */
private object StrokeWorker {
    val exec: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "stroke-stamp").also { it.isDaemon = true } }
}

/** [clipRuns]: the selection (y, x0, x1 triples) the stroke is limited to, or null. It is stored in the stroke (Ink.runs) so a replay paints the same pixels. */
class Session(val cel: Cel, val entry: TileSet, val b: Brush, val color: Int, val clipRuns: IntArray? = null, private val magnet: ((Offset, Offset) -> Offset)? = null) {
    val list: SnapshotStateList<Ink> get() = cel.strokes
    val line = b.stab >= 100 // 100 = straight line only; previewed, stamped on pen lift
    private val st = Stabilizer(b.stabMethod, b.stab)
    private val seed = newInkSeed(b) // stored with the stroke: the dab jitter is drawn the same every time the stroke is rebuilt
    /** Dabs go straight into the tiles they touch, anywhere in the document: Bleed needs no separate live bitmap. */
    /** A capped stroke (opacity = ceiling for the whole stroke) is stamped here at full strength; the canvas shows it at b.opacity and `finish` lays it on the cel. */
    val scratch: TileSet? = if (b.capped && !b.erase) TileSet() else null
    private val clipPath: android.graphics.Path? = clipRuns?.takeIf { it.isNotEmpty() }?.let { clipPathOf(it) }
    private val sink = if (scratch != null) TileSink(scratch, false, entry) else TileSink(entry, b.erase, null, clipPath)
    private val stamper = PathStamper(sink, b, color, seed)
    /** The pixels this stroke overwrites, so undoing it does not have to replay the whole cel (committed with the stroke, see Cut.commit). */
    val backup = StrokeBackup()
    init { entry.pinned = true; entry.recorder = backup } // the set must not be evicted or rebuilt while this stroke is live
    /** Always called when the pen goes up or the gesture is cancelled. */
    fun release() { onWorker { sink.endClip() }; entry.pinned = false; entry.recorder = null; scratch?.clear(); if (!backup.owned) backup.release() } // the queue is empty first: no dab may land after the backup is gone
    private var buf = FloatArray(256); private var tiltBuf = FloatArray(64); private var orientationBuf = FloatArray(64); private var n = 0
    var ax = 0f; var ay = 0f; var bx = 0f; var by = 0f
    private var started = false; private var dist = 0f; private var lx = 0f; private var ly = 0f
    private var ps = 0f; private var psum = 0f; private var raw = 0
    private var rx = 0f; private var ry = 0f; private var rp = 0f; private var rt = 0f; private var ro = 0f
    private var vel = 0f; private var velT = 0L; private var velX = 0f; private var velY = 0f; private var wvS = 1f // pen speed (document px / s), smoothed

    /**
     * Dabs are stamped on one background thread (a big soft brush costs milliseconds per dab, which used to run inside the pen-event
     * handler: input waited up to ~2 s). The pen thread only smooths and queues points; [finish] / [release] wait for the queue.
     * [onStamped] (set by the canvas) asks for a redraw when stamped pixels are ready.
     */
    @Volatile var onStamped: (() -> Unit)? = null
    private val queued = java.util.concurrent.atomic.AtomicInteger(0)
    private val pendingLock = Any()
    private val pending = java.util.ArrayDeque<FloatArray>()
    private val workerScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastPost = 0L // worker thread only

    /** One worker task drains a batch of pen samples; do not enqueue one Executor Runnable per MotionEvent sample. */
    private fun stampLater(x: Float, y: Float, w: Float, a: Float, tilt: Float, orientation: Float) {
        synchronized(pendingLock) { pending.addLast(floatArrayOf(x, y, w, a, tilt, orientation)); queued.incrementAndGet() }
        scheduleDrain()
    }

    private fun scheduleDrain() {
        if (workerScheduled.compareAndSet(false, true)) StrokeWorker.exec.execute { drainPending() }
    }

    private fun drainPending() {
        while (true) {
            val batch = ArrayList<FloatArray>(96)
            val done = synchronized(pendingLock) {
                if (pending.isEmpty()) {
                    // Producers take the same lock before enqueueing, so they will observe false and schedule a new drain.
                    workerScheduled.set(false)
                    true
                } else {
                    repeat(minOf(96, pending.size)) { batch.add(pending.removeFirst()) }
                    false
                }
            }
            if (done) return
            for (point in batch) {
                try { stamper.add(point[0], point[1], point[2], point[3], point[4], point[5]) } catch (_: Exception) { }
                queued.decrementAndGet()
            }
            val now = android.os.SystemClock.uptimeMillis()
            if (queued.get() == 0 || now - lastPost > 33L) { lastPost = now; onStamped?.invoke() }
        }
    }

    /** Runs [block] on the worker after everything queued so far and waits for it. */
    private fun onWorker(block: () -> Unit) {
        try { StrokeWorker.exec.submit(Runnable { block() }).get() } catch (_: Exception) { }
    }

    private fun add(x: Float, y: Float, w: Float, a: Float, tilt: Float, orientation: Float) {
        if (n + 4 > buf.size) buf = buf.copyOf(buf.size * 2)
        val point = n / 4; if (point >= tiltBuf.size) { tiltBuf = tiltBuf.copyOf(tiltBuf.size * 2); orientationBuf = orientationBuf.copyOf(orientationBuf.size * 2) }
        buf[n] = x; buf[n + 1] = y; buf[n + 2] = w; buf[n + 3] = a; tiltBuf[point] = tilt; orientationBuf[point] = orientation; n += 4
        stampLater(x, y, w, a, tilt, orientation)
    }

    private fun emit(x: Float, y: Float, p: Float, tilt: Float, orientation: Float) {
        ps += (p - ps) * 0.5f
        if (started) dist += hypot(x - lx, y - ly)
        val ts = if (b.taperStart > 0f) 0.1f + 0.9f * smooth(min(1f, dist / (b.size * b.taperStart * 3f + 1f))) else 1f
        val wp = curveEval(b.sizeCurve, ps)
        val wt = 1f + b.tilt * 2f * (tilt / 1.5708f).coerceIn(0f, 1f)
        // velocity taper: R = R_base * ((1 - w) + w * (1 - v_norm)), v_norm on a log scale so a fast flick does not jump (never thinner than 12 %)
        val wv = if (b.velSize > 0f) {
            val vn = (ln(1f + vel) / ln(1f + VEL_MAX)).coerceIn(0f, 1f)
            wvS += (((1f - b.velSize) + b.velSize * (1f - vn)).coerceAtLeast(0.12f) - wvS) * 0.35f
            wvS
        } else 1f
        add(x, y, (wp * wt * ts * wv).coerceAtLeast(0.03f), curveEval(b.opacityCurve, ps).coerceIn(0f, 1f), tilt, orientation)
        lx = x; ly = y; started = true
    }

    /** Apply perspective attraction to the stabilized nib position, immediately before its live dab is queued. */
    private fun emitMapped(x: Float, y: Float, p: Float, tilt: Float, orientation: Float) {
        val q = magnet?.invoke(Offset(ax, ay), Offset(x, y)) ?: Offset(x, y)
        emit(q.x, q.y, p, tilt, orientation)
    }

    fun feed(x: Float, y: Float, p: Float, tilt: Float, orientation: Float, t: Long) {
        if (raw == 0) { ax = x; ay = y; ps = p; velX = x; velY = y; velT = t }
        else if (t > velT) { vel += (hypot(x - velX, y - velY) / (t - velT) * 1000f - vel) * 0.25f; velX = x; velY = y; velT = t }
        raw++; rx = x; ry = y; rp = p; rt = tilt; ro = orientation; psum += p; bx = x; by = y
        if (!line && st.push(x, y, t)) emitMapped(st.ox, st.oy, p, tilt, orientation)
    }

    private fun tail() {
        val i = n - 4
        val x1 = buf[i]; val y1 = buf[i + 1]; val w1 = buf[i + 2]; val a1 = buf[i + 3]
        var dx = x1 - buf[i - 4]; var dy = y1 - buf[i - 3]
        val d = hypot(dx, dy); if (d < 0.01f) return
        dx /= d; dy /= d
        val len = b.size * w1 * b.taperEnd * 4f
        for (k in 1..8) { val t = k / 8f; val q = magnet?.invoke(Offset(ax, ay), Offset(x1 + dx * len * t, y1 + dy * len * t)) ?: Offset(x1 + dx * len * t, y1 + dy * len * t); add(q.x, q.y, max(0.03f, w1 * (1f - smooth(t))), a1, tiltBuf.getOrElse(n / 4 - 1) { 0f }, orientationBuf.getOrElse(n / 4 - 1) { 0f }) }
    }

    fun finish(): Ink? {
        if (raw == 0) return null
        if (line) {
            ps = psum / raw
            val steps = max(1, (hypot(bx - ax, by - ay) / 6f).toInt())
            for (i in 0..steps) emitMapped(ax + (bx - ax) * i / steps, ay + (by - ay) * i / steps, ps, rt, ro)
        } else {
            if (b.stabMethod == 5 && b.stab > 0) { var g = 0; while (g++ < 120 && st.settleStep(rx, ry)) emitMapped(st.ox, st.oy, rp, rt, ro) } // the spring finishes its swing to the pen
            if (b.stabMethod != 0 && b.stab > 0 && (abs(rx - lx) > 0.5f || abs(ry - ly) > 0.5f)) emitMapped(rx, ry, rp, rt, ro) // catch up to the pen
        }
        if (b.taperEnd > 0f && n >= 8) tail()
        onWorker { stamper.finish(); sink.endClip(); scratch?.let { entry.compositeFrom(it, b.opacity, clipPath) } }
        if (Perf.active) Perf.event("stroke", "stamp-summary", "samples ${n / 4}; dabs ${stamper.dabCount}; footprint ${stamper.footprintPixels / 1_000_000f} MP; scratch ${stamper.scratchPixels / 1_000_000f} MP; segment ${stamper.segmentNanos / 1_000_000f} ms; tiles ${entry.tileCount}")
        val raw = buf.copyOf(n)
        val keepRaw = b.tiltRotation > 0f
        return Ink(if (keepRaw) raw else simplify(raw, b.size), color, b, 0, clipRuns?.takeIf { it.isNotEmpty() }, null, null, seed, if (keepRaw) tiltBuf.copyOf(n / 4) else null, if (keepRaw) orientationBuf.copyOf(n / 4) else null)
    }
}
