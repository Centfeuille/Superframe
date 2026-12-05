@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.example.inbetween

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.unit.IntSize

/**
 * The state of the drawing canvas. DrawingCanvas (Canvas.kt) used to keep all of this as local variables and local functions of one
 * composable of about 3,000 lines; it now lives here (state) and in the CanvasView / CanvasTools / CanvasVector* / CanvasPen files (the
 * gesture and editing functions, written as extensions of this class). The values in the first block are assigned by DrawingCanvas on
 * every composition, so the functions always see the latest zoom, size and layer.
 */
internal class CanvasCtx(val ed: Editor, var cut: Cut) {
    // ----- values DrawingCanvas assigns on every composition (the functions below read the latest ones) -----
    var dw = 0f
    var dh = 0f
    var sgx = 1f
    var sgy = 1f
    var fit = 1f
    var cx = 0f
    var cy = 0f
    lateinit var vecCtx: android.content.Context
    lateinit var view: android.view.View
    lateinit var scope: kotlinx.coroutines.CoroutineScope
    var folderSel: Layer? = null
    var selRect: RectF? = null

    var selModHeld = false // Shift / Alt / Ctrl held on a keyboard while the pen goes down: the selection tools then add / erase instead of grabbing the old handles

    var tick by mutableIntStateOf(0)
    var box by mutableStateOf(IntSize.Zero)
    var hover by mutableStateOf<Offset?>(null)
    val sess = arrayOfNulls<Session>(1)
    val st = PenState()
    val gz = GzState()
    var preSel by mutableStateOf<List<Offset>>(emptyList())
    var preShape by mutableStateOf<List<Offset>>(emptyList())
    // vector layers: live stroke, point-edit drag / lasso, cutter path
    val vecPts = ArrayList<VectorPoint>()
    // Merge feedback: rings where the start / current end of the line being drawn would join another line (same reach as the commit)
    var vecMergeStart by mutableStateOf<Offset?>(null)
    var vecMergeEnd by mutableStateOf<Offset?>(null)
    val vecMergeLines = arrayOf<List<VectorStroke>>(emptyList())
    val vecMergeLen = floatArrayOf(0f) // length of the line being drawn (a line can only join its own start once it has gone some way)
    var vecLive by mutableIntStateOf(0) // bumped whenever vecPts changes: redraws the live vector stroke
    var vecLiveCels by mutableStateOf<List<VecLiveCel>?>(null) // incremental editors of the cels being dragged
    var vecLastApply by mutableLongStateOf(0L)                    // drag throttle: time of the last applied edit
    val vecFlushHandler = android.os.Handler(android.os.Looper.getMainLooper())
    var vecPending by mutableStateOf<(() -> Unit)?>(null)          // the newest edit skipped by the throttle, applied on release
    var vecOrig by mutableStateOf<List<VectorStroke>?>(null) // strokes when a point drag began
    var vecLives by mutableStateOf<List<Cel>?>(null)           // the cels being edited in place during a drag (one per cel of the scope)
    var vecSc by mutableStateOf<VecScope?>(null)                // the scope a drag started on
    var vecBefore by mutableStateOf<Snap?>(null)
    var vecGuideChanged by mutableStateOf(false)
    var vecJointTapDel by mutableStateOf(-1)                    // guide joint gesture started on the already selected joint: a tap without drag deletes it (second tap)
    var vecDispTapDel by mutableStateOf(-1)                     // same for a Displace joint
    var vecJointDragged by mutableStateOf(false)                // a joint gesture has left the small joint tap slop (JOINT_TAP_SLOP_PX): it is a drag, not a tap
    var vecJointInv by mutableStateOf(Aff.ID)                   // guide joint drag: canvas -> joint space (undoes the preview's manual transform)
    val vecJointBaseRef = arrayOfNulls<List<VectorStroke>>(1)    // guide joint drag: the unmoved interpolation the joint's offset is measured from
    val vecPreviewRef = arrayOfNulls<List<VectorStroke>>(1)      // the interpolation preview as drawn (set while composing, read by gestures)
    val vecDisplaceRef = arrayOfNulls<List<Warped>>(1)           // Displace: the warped selected lines as drawn, with their arc positions
    var vecDragX0 by mutableFloatStateOf(0f)                    // interpolation drag: pen x and in-between position at the start
    var vecDragT0 by mutableFloatStateOf(0.5f)
    var vecDrag by mutableIntStateOf(0)                         // point edit: 1 dragging points, 2 lasso
    var vecLasso by mutableStateOf<List<Offset>>(emptyList())
    var vecCutPath by mutableStateOf<List<Offset>>(emptyList())
    var vecPen by mutableStateOf<VecPen?>(null)                 // the drawn line's brush state: stabilizer, smoothed pressure, tapers
    var vecBrushCur by mutableStateOf<List<VectorStroke>?>(null) // point-edit brush: the strokes as the brush has left them
    var vecBrushLast by mutableStateOf(Offset.Zero)
    var vecBrushPhase by mutableIntStateOf(0)
    var rr: RasterReshape? = null                               // Reshape on a drawing layer: the running stroke (pen kind 35, RasterReshape.kt)
    var rrLast = Offset.Zero
    var rrPhase = 0
    var vecRsPrev by mutableStateOf<List<VectorStroke>?>(null)  // Reshape on the preview: the preview lines when the pen went down
    var vecRsCur by mutableStateOf<List<VectorStroke>?>(null)   // ... and as the brush has left them
    val vecRsOrig = HashMap<String, ArrayList<VectorPoint>>()   // ... and, per line, the points it had when the pen went down plus every handle the brush added (at its original place), so the offsets are exact per point
    val tg = TrajGesture()                                      // pen gesture on the Camera / folder trajectory line (Trajectory.kt)
    var vecAnchorSc by mutableStateOf<VecScope?>(null)          // Move anchor: the scope the picked anchor is in
    var vecAnchorPick by mutableStateOf<Long?>(null)            // ... its key (scope-wide stroke, point)
    var vecAnchorTo by mutableStateOf<Offset?>(null)            // ... where it will land on its line (drawn while dragging)
    var vecXfHandle by mutableIntStateOf(H_NONE)                // selection tool on a vector layer: handle being dragged
    var vecXfBox by mutableStateOf<List<Offset>>(emptyList())   // its box at drag start (document space)
    var vecXfD0 by mutableStateOf(Offset.Zero)
    var vecXfOrig by mutableStateOf<List<VectorStroke>?>(null)  // Transform / Warp / Puppet session on real lines: the strokes when it began
    var vecXfSc by mutableStateOf<VecScope?>(null)              // ... and the scope it works on
    var vecXfPrev by mutableStateOf<List<VectorStroke>?>(null)  // session on the interpolation preview: the preview lines when it began
    val vecFixedCtx = arrayOfNulls<Any>(1)                      // frame and layer the Fixed pin was taken on
    val vecXfCtx = arrayOfNulls<Any>(2)                         // frame and layer the session began on (it ends when either changes)
    var liveOn by mutableStateOf(false)                  // wand / fill preview overlay (st.bmp)
    var thr by mutableIntStateOf(-1)
    var bez by mutableStateOf<Bez?>(null)                   // Bezier curve: end points set, handles follow the pen until taps
    var pend by mutableStateOf<Ell?>(null)               // ellipse: major axis set, minor follows the pen until a tap
    var pendP by mutableFloatStateOf(1f)
    var glow by mutableIntStateOf(0) // finger scrubbing edge glow: -1 left, 1 right
    var keyBump by mutableIntStateOf(0)
    var bumpDir by mutableIntStateOf(1)      // side of the last scrub bump: -1 left, 1 right
    var newFramePull by mutableFloatStateOf(0f) // 0..1 progress of the pull past the last frame that arms a new frame
    val keyBumpAnim = androidx.compose.animation.core.Animatable(0f)
    var fingerTouches by mutableStateOf(emptyList<Offset>())
    var resetCue by mutableStateOf(false)
    var perspectiveHover by mutableStateOf("")
    var activePerspectiveGuide by mutableIntStateOf(0)
    var fovDialog by mutableIntStateOf(-1)
    var fovValue by mutableFloatStateOf(90f)
    var curvatureDialog by mutableIntStateOf(-1)
    var curvatureStrengthValue by mutableFloatStateOf(1f)
    var raysDialog by mutableIntStateOf(-1)
    var rayCountValue by mutableFloatStateOf(24f)
    var shapePerspective by mutableStateOf<Persp?>(null)
    var shapeMagnetState by mutableStateOf<PerspectiveMagnetState?>(null)
    var shapeMagnetAnchor by mutableStateOf<Offset?>(null)
    var shapeHoverDirection by mutableStateOf<Offset?>(null)
    var hoverLastPosition by mutableStateOf<Offset?>(null)
    var hoverDirection by mutableStateOf<Offset?>(null)
    var hoverDirectionAt by mutableStateOf(0L)
    var penTouching by mutableStateOf(false) // the pen is in contact (used by palm rejection)
    var penBtnSwallow by mutableStateOf(false) // a pen side-button press that was turned into a one-shot action (undo / redo): the rest of that touch is ignored
    var fovText by mutableStateOf("90")
    var focalText by mutableStateOf("18")
    var focalValue by mutableFloatStateOf(18f)
    val poly = mutableStateListOf<Offset>()
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val selPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    val textPaint = Paint().apply { color = 0xFFFFFFFF.toInt(); textSize = 38f; isFakeBoldText = true; setShadowLayer(5f, 0f, 0f, 0xFF000000.toInt()) }
    val red = PorterDuffColorFilter(0xFFE53935.toInt(), PorterDuff.Mode.SRC_IN)
    val green = PorterDuffColorFilter(0xFF43A047.toInt(), PorterDuff.Mode.SRC_IN)
    private var onionPrevF: PorterDuffColorFilter? = null; private var onionPrevC = 0
    private var onionNextF: PorterDuffColorFilter? = null; private var onionNextC = 0
    /** Color filters for the onion skin tints chosen in the onion options (rebuilt only when the color changes). */
    fun onionPrevFilter(c: Int): PorterDuffColorFilter { var f = onionPrevF; if (f == null || onionPrevC != c) { f = PorterDuffColorFilter(c or (0xFF shl 24), PorterDuff.Mode.SRC_IN); onionPrevF = f; onionPrevC = c }; return f }
    fun onionNextFilter(c: Int): PorterDuffColorFilter { var f = onionNextF; if (f == null || onionNextC != c) { f = PorterDuffColorFilter(c or (0xFF shl 24), PorterDuff.Mode.SRC_IN); onionNextF = f; onionNextC = c }; return f }
    // Onion skin strength. Any frame change counts as scrubbing; ~0.22 s without a change ends the scrub.
    //  neither option: always 1 | "Turn off when scrubbing": 0 while scrubbing, 1 once it stops
    //  "Fade out": 1 while scrubbing, fades to 0 over 0.5 s once it stops | both: 0 while scrubbing, then 1 and fades to 0
    val onionK = androidx.compose.animation.core.Animatable(1f)
    val celBounds = java.util.IdentityHashMap<Any, Pair<Int, RectF?>>()
    val celBusy = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    val lastFolderRect = arrayOfNulls<RectF>(1)
    /** Runs of the selection a new stroke / shape is limited to (the same array is shared by consecutive strokes of one selection). */
    val clipCache = arrayOfNulls<Any>(2)
    /**
     * Anchors for a line just drawn on [l]. With the ghost on and the line lying on an untraced ghost line it takes that line's anchor numbers (the ghost gets automatic anchors
     * first, as a separate undo step, when it has none); otherwise it gets automatic anchors at its ends and tips, with numbers that none of the neighbouring keyframes uses.
     */
    val anchorDeferred = BooleanArray(1)
    // A line traced from a ghost must never fall back to fresh endpoint numbering:
    // the ghost's free anchor numbers are the correspondence contract for this stroke.
    val anchorGhostTrace = BooleanArray(1)
    // The ghost line (made ready, with its key) that the stroke being committed could not follow while it was still open: a closed ghost and a trace that only becomes a ring
    // when Merge closes its ends. vecFreshAfterMerge lets the closed trace follow it then.
    val anchorGhostRef = arrayOfNulls<Pair<VectorStroke, Long>>(1)
    /** Wand / fill: threshold from the cached bottleneck map (cheap), expand / reduce, then refresh the preview bitmap in place. */
    // ----- selection: add / erase, stroke-aware refinement, auto fill -----
    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

}

/**
 * Values DrawingCanvas derives on every composition for the draw pass and the overlays (previews, ghost line, gaps, GPU plane plan ...).
 * Immutable, so the extracted functions smart-cast them exactly like the locals they used to be.
 */
internal class CanvasFrame(
    val cv: CanvasCtx,
    val purple: androidx.compose.ui.graphics.Color,
    val planes: Boolean,
    val glSkip: Int,
    val glSkipOnion: Boolean,
    val delPainter: androidx.compose.ui.graphics.painter.Painter,
    val base: androidx.compose.ui.graphics.drawscope.DrawTransform.() -> Unit,
    val vecLayerNow: Layer?,
    val vecShowStrokes: List<VectorStroke>,
    val vecPrevLayer: Layer?,
    val vecJointsOn: Boolean,
    val vecPreview: List<VectorStroke>,
    val vecPreviewBase: List<VectorStroke>,
    val vecGuideSourceCel: Cel?,
    val vecDisplaceShow: List<VectorStroke>,
    val vecShapeShow: List<VectorStroke>,
    val vecGaps: FloatArray,
    val ghostData: GhostView?,
    val videoLayers: List<Layer>,
    val videoActive: Boolean,
    /** The ghost shimmer step: read where it is drawn (draw phase), so a step redraws without recomposing DrawingCanvas. */
    val ghostStepState: androidx.compose.runtime.State<Int>,
) {
    val ghostStep: Int get() = ghostStepState.value
}
