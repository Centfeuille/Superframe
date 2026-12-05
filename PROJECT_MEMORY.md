Inbetween — Project Memory

«Purpose: Current project architecture, feature inventory, source map and technical constraints. This document describes the current known state, not the full development history.

Mandatory: Every AI contributor must read this document and "AI_WORKING_AGREEMENT.md" before working. Historical changes are recorded in "CHANGELOG.md".

Source of truth: The code is authoritative for actual implementation. When code and documentation disagree, investigate and update this document.»

1. Project identity

- App name: Inbetween
- Repository: Superframe
- Platform: Android
- UI: Jetpack Compose and Material 3
- Language: Kotlin
- Application ID / namespace: `com.example.inbetween`
- Android Gradle Plugin: 8.7.3
- Kotlin: 2.0.21
- CI Gradle version: 8.9
- Compile SDK: 34
- Target SDK: 34
- Minimum SDK: 26
- Java/Kotlin target: Java 17
- Version in this update: CI version code from `github.run_number` (local fallback 2), version name 0.4

The project is a native Android 2D drawing and frame-by-frame animation editor.

The central document concept is called a Cut. A Cut contains layers, cels, drawing operations, timing and optional camera/perspective guides.

Source/package naming note

The Kotlin package, Android namespace and application ID are `com.example.inbetween`. The source files are physically stored under `app/src/main/java/com/exemple/inbetween/` in the GitHub repository. This directory spelling is intentional for this repository snapshot: `exemple` is the folder name, while `example` is the declared Kotlin package. Do not rename either or treat the difference as an error without an explicit migration plan.

2. Feature inventory

2.1 Project and document management

- Landing screen lists saved Cuts and supports creating a new Cut.
- New Cut settings include name, frame rate, DPI, width and height. Current creation defaults are 24 fps and 144 DPI.
- Preset canvas sizes: 720p, 1080p, 4K and square.
- Document settings support width/height/aspect-ratio and DPI/frame-rate locks.
- Cuts are stored in the app's files directory.
- Native ".inb" format stores document metadata, layers, cels, drawing operations, camera data and perspective data.
- Packed ".inbetween" documents are ZIP files containing "cut.inb" and "thumb.png".
- Import assigns a new document ID.
- Storage reader supports V1–V30; the writer picks V25 / V26 / V28 / V29 / V30 from what the Cut contains (see the later entries; corrected 2026-11-29). V12 adds per-cel link indices; V13 brush tip / texture / anti-aliasing; V14 dab jitter and wet mix; V15 persistent-cel flags and inbetween labels; V16 brush flow / cap, texture controls, wet pressure and embedded brush assets; V17 selection-clipped strokes and warp meshes; V18 independent perspective-guide rotation / lock / curvilinear settings; V19 per-guide curvature strength; V20 per-guide 30-degree rotation snapping and horizontal camera FOV; V21 per-guide curvilinear ray counts; V22 stores physical focal length directly; V23 stores the choice between vanishing-point-ray and guide-line magnetism. Builds older than V23 may not open V23 files. V9 introduced audio/video clip metadata; V10 embeds imported audio/video media bytes in the `.inb` document while retaining older-reader compatibility.
- Saving uses a temporary file and rename.
- Deleting a Cut removes its saved file.

2.2 Canvas and input

- Compose-based drawing canvas.
- Multi-frame selection transform: when the current playhead cel is among `ed.selCels`, `beginTransform` lifts the current selection mask from each selected editable drawing cel; one shared matrix is previewed and committed to each cel as its own existing region-transform operation. The playhead cel is the gizmo reference. Selected cels sharing the same stroke list are deduplicated.
- Onion skin: `onionAllLayers` controls whether neighbouring cels are drawn from every visible drawing layer (default on, preserving prior behavior) or only the active drawing layer. Opacity decays by a factor of 0.68 for each additional cel away from the playhead. The detailed Onion Options pop-up exposes this toggle.
- Document-to-screen and screen-to-document transforms.
- Stylus and eraser input through Android "MotionEvent", including pressure, tilt and event history.
- Stylus hover cursor preview; recent hover movement direction is used to choose perspective magnet paths. Optional app-wide pen calibration applies a 5×5 bicubic screen-space displacement mesh to raw S Pen / eraser MotionEvents before the drawing handlers; the correction covers hover, contact, historical samples and all canvas tools, and is stored in `settings.json` (not `.inb`). The 25-point guided calibration records target-to-contact errors normalized to display dimensions. Calibration target centres are obtained with Compose `positionOnScreen()` so they share the same physical screen-coordinate space as `MotionEvent.rawX/rawY`.
- When a perspective layer is visible, brush and eraser strokes latch to the selected perspective path. The perspective layer has a saved magnet mode: vanishing-point mode uses VP rays as authoritative candidates (not competing with the horizon/perpendicular axes); guide mode magnetizes only to those two straight axes. If VP mode is selected with no VPs placed, the guide axes are used as a safe fallback. The straight-line shape tool shares the hover-guided latch and follows a sampled curved VP path when curvilinear mode is active.
- Finger gestures:
  - One finger pans.
  - Two fingers pinch-zoom and rotate.
  - Two-finger tap invokes Undo.
  - Two fingers coming within `RESET_PINCH_DP` (112 dp, `Tools.kt`) of one another and then releasing resets the view; the canvas tints purple while the reset gesture is armed. The old quick-pinch reset is removed.
  - All active finger contacts show touch rings on the canvas.
  - Three-finger drag scrubs through drawings/cels; with a Camera or Transformation layer selected, it steps through that layer's diamond-key times. Every cel / key step bumps a purple-to-white gradient on the left or right canvas edge, on the side the scrub moves toward (the old bottom-centre dot is removed).
- Canvas supports zoom, rotation, pan, horizontal flip and vertical flip. Finger gesture rotation snaps to 30° increments when the rotation gesture ends.
- Grid is always enabled and defaults to 30 document-pixel spacing. Its renderer uses adaptive level of detail: as zooming out makes base grid lines too dense or the visible document span would exceed the line budget, it draws a coarser exact-multiple interval (1, 2, 5, 10, 20... times the configured spacing). This keeps lines about 8 screen pixels apart and limits each axis to roughly 180 lines; zooming in restores the configured spacing. Tapping the grid toolbar button switches between Behind and In Front; the detailed Grid popup contains density only. In Behind mode the grid is drawn before the opaque white Cut page, so it is visible in the surrounding workspace but fully hidden over the white page. In Front mode the grid is drawn over the white page across the entire drawing workspace, including outside the Cut. In both modes all artwork is rendered after the grid and therefore always appears above it. Long-pressing the grid button opens density options. The video-mode Behind-grid plane uses the same adaptive interval.
- Onion skin for adjacent cels. Hold the onion button for Fade out / Turn off when scrubbing options. Out of Peg is a separate timeline control.
- Out of Peg: an independent timeline toggle, with Previous / Following adjustment buttons. The active adjacent onion reference (the previous / following drawing relative to the selected frame) can be moved, scaled, rotated and flipped on-canvas; the pose belongs to that specific drawing (cel), not to every onion skin of the layer, and a cyan dot in the top-right corner of its timeline cel shows it has an Out of Peg pose (it disappears when that pose is reset); its toolbar provides horizontal / vertical invert, aspect lock, 30-degree rotation magnet, reset and Apply. Apply retains the session-only pose and exits adjustment mode; turning Out of Peg off hides all reference poses and restores original onion positions. Source cels are never modified, and poses are not serialized into `.inb`.
- Unbounded drawing / Bleed button in the upper bar (`BleedBtn`, a frame with a stroke running past its edge; tap toggles, hold opens Bleed options via `ed.viewOpt == 3`). The options popup has the same toggle plus **Delete bleed ink** with a scope (`Editor.bleedScope`: This frame / This layer / Whole Cut). `clearBleedInk` (`Tools.kt`) replaces each touched cel with a trimmed copy inside one undo step: brush/eraser strokes keep every point whose dab can still touch the Cut (the Cut grown by the brush radius) and segments crossing that boundary are cut there, so the part inside the Cut looks the same and a stroke leaving and re-entering becomes several strokes; fills are clipped to the Cut; selection moves (kind 2) and imported images (kind 3) are not trimmed; locked layers are skipped. Unbounded drawing: ink is stored in unbounded document coordinates and every cel is rasterized into a sparse tile set (`Tiles.kt`: `TileCache` / `TileSet`, 512 px tiles that exist only where ink exists, within ±40960 px of the origin; farther ink is kept in the document but not rasterized). The canvas draws only the tiles in view. Bleed on = tiles are shown outside the Cut; Bleed off = the Cut rectangle clips them (nothing is deleted). Live strokes stamp straight into the touched tiles, so a stroke is visible in real time anywhere, including beyond the frame, with no release hitch. Standard render, thumbnails, flatten and exports use `CelCache`, a Cut-cropped bitmap derived from the tiles, so they stay cropped to the Cut and always match the canvas inside it (a moving Camera therefore does not reveal ink outside the Cut in exports). Tile memory budget follows `CelCache.budget` + 32 MB; sets are evicted LRU and rebuilt by replaying strokes (a set being drawn into live, by a stroke or a selection transform, is pinned). Selection, wand and fill masks cover the Cut with Bleed off (unchanged); with Bleed on they cover a document-space window (`Sel.ox/oy`, `workWindow`): the path bounds for lasso/rectangle selection, and Cut + painted content + visible area for wand/fill (capped to 8 MP, else a 3200x2400 window around the touch). Fill is therefore bounded by that window, not infinite.
- Reference image layers (kind 5): one import (one or several images picked together) becomes one static layer holding all of them (one cel, one kind-3 ink per image); the timeline's "Add reference" adds images to the selected reference layer. The layer has independent visibility, opacity, locking and z-order. The `.inb` stores, per image, only the Android document-provider URI and a 3×3 document-space matrix; image pixels are never embedded in `.inb` or its thumbnail. Details of the multi-image editing: see "2026-11-15 (4) — Reference layers" at the end of this file. The app requests persistable read access and decodes images on demand into a bounded cache (maximum 4096 px edge / 12 MP). If a URI can no longer be opened when a project loads, that image is silently dropped (the layer too when no image is left). Tapping an image auto-selects its layer; finger and S Pen can move it from inside the image, scale from corner handles, stretch from side handles, and rotate from exterior-corner zones. Flip H/V, aspect lock and rotation magnet are available. Reference layers can extend beyond the Cut frame on the canvas; they are guide-only and are excluded from exports and project thumbnails.
- Audio layers (kind 6) and video reference layers (kind 7): import through Android's document picker, copy the selected media into app-owned storage, and embed the media bytes in V10 `.inb` documents. The URI stored in the live layer points to the app-owned copy, not the original provider URI. Place the clip at the current playhead. Clip duration is derived from source duration and the Cut frame rate. Timeline blocks can be dragged horizontally to move clips; deleting the layer removes the reference. Audio uses one Media3 ExoPlayer per visible audio clip, with continuous playback and seeks only on clip entry, pause/resume, or timeline jumps. Video uses Media3 ExoPlayer / Android MediaCodec hardware decoding into an opaque TextureView, composited inside the Compose window beneath the drawing Canvas. The TextureView must NOT be flagged `isOpaque = true`: on the tablet that made the video darken (blended against black) instead of fading toward the white page when layer opacity was below 100%. The layer's user-controlled opacity stays on the parent graphicsLayer with the default compositing strategy (`ModulateAlpha` was also tried and removed together with `isOpaque`, 2026-11-13). TextureView is intentional: a separate SurfaceView / GLSurfaceView plane previously lagged during viewport pan / zoom / rotation and punched through the Compose page and grid. Workspace viewport transforms are applied on a workspace-sized graphics layer; the fitted video image has a second graphics layer for its saved media transform, animated Transformation-folder transform and opacity. The folder channels are evaluated as scalar values in the graphics-layer block to avoid allocating a temporary GroupTransform on each playback frame. Drawing remains in Compose above the video. Video-layer transform handles are shown only when that unlocked video layer is selected; selected-video stylus/finger gestures edit its media transform, while drawing layers retain normal drawing input. The video page is laid out at its fitted screen-space dimensions before applying user transforms, avoiding Compose constraint clamping that could distort the canvas/video aspect ratio. When video is active and Grid is set to Behind, the grid plane is placed above the white page but below the video texture; when Front is selected, the normal foreground grid pass is used. GL video surface alpha is the layer opacity directly (1.0 means fully opaque). Consequently, video references currently behave as background guides beneath all drawing layers rather than preserving arbitrary interleaving in the layer stack. Video is reference-only and is excluded from canvas artwork exports, thumbnails and MP4 output.
- MP4 export has an “Include visible audio layers” option. For compatible source codecs, visible audio clips intersecting the playback range are muxed as separate audio tracks with timeline offsets. This is track inclusion, not a downmix; playback apps may expose track selection rather than automatically mixing tracks. Formats not accepted by Android's MP4 muxer may fail export; audio transcoding / downmix remains follow-up work.
- Camera framing and perspective guides. Perspective guides have independent Curvilinear toggles, per-guide curvature strength (0–200%, default 100%), rotation-unlock and 30-degree snap locks. Curvilinear mode keeps each guide axis straight and emits an adjustable radial ray fan from every vanishing point; rays parallel to the guide remain flat, while curvature increases with angular distance from the guide and along the ray. S Pen hover direction helps select the intended guide or ray. While a perspective layer is visible, brush and eraser strokes are always constrained to a guide or ray; they are never left as ordinary freehand. If hover data is unavailable, the first contact movement selects the path. The camera lens links horizontal FOV and focal length for a 36 mm full-frame sensor; focal-length changes scale VP offsets around the optical centre. V22 persists physical focal length and per-guide ray counts; the reader supports V1–V22.
- New-frame cue: scrubbing past the last drawing builds a growing purple pull at the right edge; the next stroke creates a new frame only after a deliberate pull of `NEW_FRAME_PULL` (168 screen px, about 3.5 scrub steps); scrubbing back cancels it.

2.3 Magic Wand and Fill sampling

- Magic Wand and Fill share the `refAll` sampling option in their detailed tool options. The option is labelled “All visible drawing layers” and defaults on. When enabled, visible drawing layers are composited for region-boundary detection; hidden layers are ignored. When disabled, sampling uses only the selected drawing layer. The setting is shared by both tools.
- Colour tolerance is fixed (`WAND_FILL_TOL`, 24 %); there is no threshold control. While holding, a horizontal drag adjusts only the gap fill (1 px per 3 screen px, 0–`MAX_GAP_FILL` = 60 px, remembered per tool in `Editor.wandGap` / `fillGap`) and a vertical drag expands / reduces. The live blue preview uses the same resulting mask that is committed.

2.4 Drawing tools

| ID | Tool | Main behavior |
|---:|---|---|
| 0 | Brush | Pressure/tilt-aware strokes and presets |
| 1 | Eraser | Brush-based erasing and presets |
| 2 | Selection | Rectangular/freehand selection, inversion and transforms |
| 3 | Fill | Flood fill with tolerance and grow/shrink |
| 4 | Line / shapes | Line, rectangle, circle and ellipse |

Additional behavior:

- Straight-line endpoints are freehand; the line tool does not snap to perspective axes or vanishing-point directions.
- Two-stage ellipse creation.
- Interpolated brush path rendering.
- Cel bitmap cache with invalidation.
- Pixel masks and compact horizontal selection runs.
- Selection transforms use document-space matrices.
- Selection, camera, Transformation folders and Reference image layers share on-canvas transform handles (`Gizmo.kt`): corner squares scale, side squares/edges stretch, and dragging outside a corner rotates; handles work with finger and S Pen. The padlock (`Editor.xfLock`) keeps the aspect ratio. Reference image matrices are undoable. Cut-settings resizing uses ungrouped document coordinates and the fixed top-left page origin; its bottom-right corner and right/bottom edges resize the page. Stylus and finger input both route through the shared gizmo hit test while the settings draft is open. The settings panel is anchored at the canvas top-left so it does not cover the right/bottom resize handles. Camera corners write the scale key, camera sides change the frame's own width/height; folders scale uniformly and show a tinted content-box preview when selected.
- Transform bars expose a rotation magnet (`Editor.rotationSnap`, drawn as a horseshoe icon by `MagnetBtn` in `Panels.kt`, same 40 dp box / colours as `IconBtn`) that snaps gizmo rotation to absolute 30-degree angles measured from 0° (not relative drag increments) across selection, Camera, Transformation folders and Reference / Out of Peg transforms. Two-finger Camera / selection rotation also snaps on release when enabled.
- Fill and wand share flood-map calculations. Gap closing expands the tolerance-excluded barrier pixels by the dragged radius (square dilation, `dilateSquare`, O(N) regardless of radius) before reflooding from the seed; the blue live preview is generated from the same final mask that is committed. Fill retains its separate Grow / shrink adjustment.
- Fill can sample the current layer or all layers.

2.5 Brushes, erasers and color

- Brush presets: Ink pen, Fine liner, Pencil, Marker, Soft brush.
- Eraser presets: Hard eraser, Soft eraser, Pencil eraser.
- Built-in tip ids in `Engine.kt` (`TIP_NAMES`): 0 Circle, 1 Triangle, 2 Square, 3 Etched (preserved); 4 Ellipse, 5 Chisel, 6 Pointed oval, 7 Bristle, 8 Tapered, 9 Splatter, 10 Diamond, 11 Rough edge (append-only). New tips use the same scratch-bitmap / texture-composite path and the existing rotation, follow-direction and roundness controls.
- Built-in texture ids in `Engine.kt` (`TEXTURE_NAMES` / `Textures.ink`): 0 None, 1 Paper, 2 Canvas, 3 Stipple, 4 Hatch, 5 Graphite, 6 Dry Brush, 7 Charcoal, 8 Washi, 9 Halftone, 10 Watercolor, 11 Crosshatch, 12 Woodcut, 13 Impasto, 14 Sponge, 15 Spray. Legacy built-ins 1–12 remain procedural seamless 128 x 128 ALPHA_8 tiles. Painterly ids 13–15 (Impasto, Sponge, Spray) use seamless 256 x 256 ALPHA_8 tiles with soft continuous noise and feathered particle / pore fields; their shader scale is compensated so the existing texture-scale setting retains its prior document-space period. Tiles are cached by texture id, strength and invert; all use the existing page-anchored / stroke-moving shader transform and texture controls. Bitmap filtering is enabled for raster and vector texture-composite paints. `Panels.kt` builds brush and vector-line texture pickers from `TEXTURE_NAMES`.
- Optional brush dynamics: `pressureRoundness` alters nib squash from the pressure-shaped per-point alpha; `tiltRotation` rotates the nib using per-point S Pen tilt magnitude and `AXIS_ORIENTATION` azimuth; `spacingJitter` varies dab spacing with the saved per-stroke random seed. Tilt magnitude and azimuth samples are retained unsimplified only when `tiltRotation` is enabled, and are replayed in the same PathStamper path for live, cached and committed raster drawing.
- `Brush.kt` serializes the dynamics as optional JSON keys; missing keys default to zero. `Store.kt` writes `.inb` V30 only when a raster stroke uses one of these dynamics. V30 adds three brush values and two quantized stylus tilt / azimuth bytes per raster point, and carries the V29/V28 guide-joint and uniform-timing trailing blocks. V1–V29 remain readable; cuts with no new dynamics retain the prior version-selection behavior.
- Parameters also include size, opacity, hardness, spacing, pressure curves, tilt-to-width, taper, texture, stabilization method and strength.
- Stabilization methods include None, Lazy follow, One Euro, Moving average and Spline.
- Presets can be selected, edited, renamed, copied, deleted, reset, saved and exported.
- Presets persist in "brushes.json".
- ".inbrush" JSON import/export, format marker "inbetween-brush", version 1.
- Color picker uses a hue ring and saturation/value triangle.

2.6 Timeline, frames and layers

- Timeline is organized around per-layer cels.
- Each cel has its own duration.
- Add, duplicate, delete, retime and reposition frames.
- Long-press drag-to-reposition.
- Two-finger pinch changes horizontal timeline time scale.
- Timeline edge handle changes panel height.
- Playback controls include play/pause and first/last frame of the selected playback window. Playback uses a monotonic real-time frame clock and background pre-rendering of a short rolling window (current frame plus up to two upcoming ticks). The playhead does not wait for raster-cache readiness: late drawing frames may be skipped to keep timeline time aligned with continuous audio/video playback. The Buffering indicator reports a cache miss but does not pause media. Frames too large to fit together in the bitmap cache are rendered layer-by-layer on demand. GIF export is independent and renders every output frame with its timeline timing.
- Playback window has draggable start/end markers; Reset includes visible drawing cels and Camera / Transformation diamond-key times. When timeline items are selected, "Set playback window to selection" sets the range to the first and last selected cel / diamond key.
- Camera and Transformation diamond keys can be duplicated one frame later or deleted through the timeline copy/delete controls when such a layer is selected.
- Ruler shows frame numbers and a second count above elapsed seconds (e.g. frame 24 is marked second 1 at 24 fps). Frame and second labels thin out adaptively as zoom decreases to avoid overlap; tick positions, playhead and range markers share the same horizontal scroll and zoom scale.
- Playback end can extend into a blank timeline tail.
- Onion skin toggle; hold it for options: Fade out (shows after a scrub ends, fades in 0.5 s) and Turn off when scrubbing (`Editor.onionFade`, `onionOffScrub`, strength `onionK` in `DrawingCanvas`; session state).
- Layers support visibility, lock, opacity, rename, duplicate, delete and reorder. Dragging a layer (or selected layer set) near the top / bottom edge of the visible layer list auto-scrolls the list; the final drop index accounts for the scroll movement.
- Timeline toolbar chronometer opens a numeric keypad to set the duration in frames of the selected cel(s); when there is no cel multi-selection, it targets the current drawing cel, so it is available with a single active frame. Duration changes use the undoable Cut snapshot pathway.
- Layer groups/folders support membership and collapsed state.
- Transformation folders support animated X/Y offset, uniform scale and rotation.
- Transformation-folder children inherit interpolated transforms in canvas and supported exports.
- Camera and Transformation-folder channels have timeline controls and keyframes.
- Ruler is pinned above vertically scrolling layer rows and scrolls horizontally with cels. Only the S Pen (or a mouse) scrubs it: the playhead goes to the frame under the pen using the live cell width; fingers only pan. The timeline cell width is always a whole number of pixels (`cellPxUi` is rounded and `cell` derived from it) so tick / cel boxes, playhead and window markers share exactly the same frame grid.
- Timeline multi-selection: tap, then touch again within 350 ms near the first tap and move before the 0.2 s hold time to draw a selection rectangle (finger or pen). On the cel/key grid it selects frames and diamond keys; on the layer-name column it selects layers. A quick tap clears the selection. Hold + drag on a selected frame / key / layer moves the whole selection (frames reorder as a block per layer, keys shift in time, layers reorder together). State lives in `Editor` (`selCels`, `selKeys`, `selLayers`); keys are identified by `KeySel(layerId, channel or -1, time)`.
- Curve (interpolation) buttons and the ease slider apply to the selected diamond keys when any are selected; otherwise to the segment at the playhead. The shake button beside them opens Strength / Density / Horizontal lock / Vertical lock and shakes between the selected keys (`shakeSelected`).
- Add-layer menu entries and every layer-column row show a type icon in the same slot; Camera and Transformation three-dot menus have "Select all" (selects every diamond key).
- Frame drag hold is controlled by "CEL_HOLD_MS" in "Panels.kt".
- Playback performance rule: do not read `cut.time` in composition of large composables (`Timeline`, editor screen). Use layout/draw-phase lambdas (`offset { }`, `drawBehind`) or small scoped composables (`ChanValue`, `KeyMark`, `TransformBars`). Camera / folder channel evaluation (`evalChan`) is a binary search over time-sorted keys.
- Layer types documented in the model:
  - Drawing ("kind == 0")
  - Camera ("kind == 2")
  - Perspective ("kind == 3")
  - Background ("kind == 4")
- Background layers are inserted at the bottom.
- Flatten-down merges drawing layers while respecting timing overlap and opacity.
- Undo/Redo use action stacks and structural snapshots.

2.7 Camera and perspective

- Camera layers store dimensions and aspect/size locks.
- Camera keyframe channels: X, Y, scale and rotation.
- Interpolation/easing supported.
- Camera editing includes nudging, interpolation settings, shake between selected keys, rasterization and reset.
- Rasterize draws a red rectangle only at existing diamond key times and joins matching corners of consecutive rectangles with red lines; it creates no keys.
- Perspective layers store the shared intersection of a horizon guide and its perpendicular, plus vanishing points attached to either guide. Existing V1–V17 files load with the original horizontal / vertical defaults and a 90° camera FOV.
- The intersection is the optical centre. Each guide has independent rotation (locked by default), an independent 30° snap toggle (off by default), vanishing-point spacing lock, and Curvilinear mode. Unlock rotation with the 30° snap toggle off for freeform rotation. Guide controls are shown one guide at a time while a perspective layer is selected; S Pen hover displays each button's description.
- The camera-lens control sets horizontal FOV and focal length as linked values for a 36 mm full-frame sensor (default 90° / 18 mm). FOV = 2 atan(sensor width / (2 × focal length)). Changing focal length scales every vanishing-point offset from the optical centre by the focal-length ratio: longer focal lengths push VPs outward and shorter focal lengths pull them inward. The canvas also shows the horizontal camera view cone around the perpendicular optical axis.
- Vanishing points can be added, moved and deleted. When a guide's VP-distance lock is on, moving one point translates the other points on that same guide by the same amount, preserving their spacing.
- Each guide's Curvilinear mode preserves its guide axis as a straight line (the horizon is never bowed) and emits an adjustable 8–48 ray fan from every VP. Rays parallel to the guide remain straight; sagitta increases with the squared vertical component of ray direction and with distance along the ray. Per-guide ray count is serialized in V21; physical focal length is serialized in V22.
- Brush and eraser magnetism is applied to stabilized incoming samples immediately before stamping, not as a post-stroke rewrite. When any perspective layer is visible, every brush / eraser stroke is constrained to a guide or ray: there is no freehand fallback. Raw S Pen hover events estimate the approach direction and help select the intended path; if hover is unavailable, the first contact movement selects it. Once selected, every sample is fully projected onto that path until pen-up. Raw pressure and tilt values still feed the existing brush size / opacity / tilt curves unchanged. The straight-line tool endpoint does not use the perspective snapping helper.
- Each guide has its own Reset button. It restores that guide's rotation and guide-specific toggles about its vanishing point; the other guide keeps its direction and settings, while its line follows the moved intersection. Camera FOV is a separate shared lens setting.

2.8 Import and export

- Image import through Android document picker.
- Image-sequence ZIP import.
- PNG, JPG and JPEG supported.
- Numbered filenames sorted numerically.
- Optional parent folder interpreted as a group.
- Images fitted and centered; empty cels filled first, overflow creates one-frame cels.
- Export options:
  - MP4
  - GIF
  - Current-frame PNG/JPG
  - Image-sequence ZIP
  - Unique-frames image-sequence ZIP
- MP4 uses MediaCodec and MediaMuxer with AVC/H.264.
- GIF generation uses a per-frame adaptive median-cut 256-color palette, local color tables and LZW; frame delays use cumulative centisecond rounding to preserve the average frame rate without per-frame rounding drift.
- Image-sequence export supports visible drawing/background layers and optional group folders.
- Current-frame export renders without camera transform; animation/video uses camera-aware rendering.
- GIF size scale options: 100%, 50%, 25%.

2.9 Keyboard support

- Hardware keyboard support through "Keys.kt". Shortcuts are action-based and rebindable: `KeyAction` (enum, with app-default keys) -> `KeyBind(code, ctrl, shift)`; `KeyBindings` holds the active map, loads `keybinds.json` from the app files directory at editor start (no file = defaults; actions missing from the file get their defaults unless a saved key already uses the combination), `save` writes it, `resetToDefaults` deletes it. Settings > Keyboard shows `KeyboardShortcutsPanel` directly (two columns, no separate dialog): tap a key to change it, + adds another, × removes one; every change is applied and stored at once, Reset to defaults restores the app defaults. A combination already used by another action is moved to the new action. Alt combinations cannot be bound. If a Shift combination has no binding of its own, Shift is ignored. New actions: Previous / Next keyframe (default Ctrl+Left / Ctrl+Right) jump between diamond keys on a Camera layer / Transformation folder, or between drawings on a drawing layer.
- Editor root handles focus; text fields retain their own key handling.
- Alt combinations are left to the system; Cmd behaves like Ctrl.
- One-shot actions ignore auto-repeat.
- Shortcuts include playback, frame stepping, layer navigation, frame operations, key creation, tool selection, brush size, selection, zoom, fullscreen, onion skin, mirror, grid depth (Shift+G), timeline, undo/redo, save and export.
- Add new shortcut actions to `KeyAction` and handle them in `handleKey` (the Settings list is generated from `KeyAction`).
- Canvas zoom/rotation/pan state lives in "Editor".

2.10 User interface

- Cut list, new-Cut dialog, editor, export flow and settings.
- Tool panel, quick panel, options panel, brush list/detail, color dialog, Cut settings, timeline, camera overlays and contextual popups.
- Fullscreen canvas mode. In fullscreen the top bar holds a minimal timeline: the current-layer bar (`MiniLayerButton`) is at the far left, with its up / down layer-navigation buttons immediately to the right, followed by compact timeline buttons (`Timeline(mode = 1)`) and the single-layer timeline unfold (`mode = 2`); tap or hold the layer name to unfold the list; hold a row inside the unfolded list and drag it to reorder. The minimal timeline is hidden when fullscreen ends. A translucent radial tool puck appears near the lower-right corner; long-press and drag outward to unfold the five tools, release toward one to select it, tap a selected tool again to open its detailed options, and tap away to dismiss. Detailed options are layered above the radial menu / dismiss surface so controls remain interactive.
- Cut settings is a side panel (`CutSettingsPanel`, tap the Cut name) with pending values (`Editor.cutDraft`: `CutDraft`) and on-canvas resize handles (bottom-right corner and right/bottom edges; the page origin remains anchored); Confirm applies and closes it. Aspect and dimension locks are respected. Selection transform handles also support moving the selected content by dragging inside the selection box.
- Contextual options and tooltip/long-press affordances.
- The Cut-list header exposes Diagnostics. `CrashDiagnostics.kt` maintains a bounded local log, records startup checkpoints and installs an uncaught-exception handler. A recovery screen can expose diagnostics after an incomplete startup or a saved-Cut load failure; a ZIP report can be exported through the document picker. Reports contain diagnostic/device/app information, not project or drawing files.
- Fullscreen current-layer control: up/down buttons beside the layer button move selection to the adjacent layer; tapping or holding the layer name unfolds/folds the list. Hold a row in the unfolded list and drag it to reorder. The former arrow below the layer button is removed.

## 3. Source map

| File | Main responsibility |
|---|---|
| `MainActivity.kt` | Activity lifecycle, startup recovery, navigation, Cut list, dialogs, editor, pickers and export orchestration. |
| `CrashDiagnostics.kt` | Bounded local diagnostic log, uncaught-exception capture, startup checkpoints and ZIP report generation. |
| `PerformanceMetrics.kt`, `PerformanceProfiler.kt`, `PerformanceHud.kt` | Opt-in frame / media / GL / process / per-thread profiler, HUD and diagnostic exports. |
| `Waveform.kt` | Audio decode to mono PCM (`AudioPeaks`, memory + cacheDir cache), `WaveformCanvas`, scrub engine (`AudioScrub`) and `AudioScrubHost`. |
| `CurveView.kt` | Curve view of Camera / Transformation channels (`KeyCurveEditor`): graph, channel list, key drag. |
| `Recovery.kt` | Crash-recovery snapshots of the open cut (`filesDir/recovery`), pending-restore detection at launch, `RecoveryAutosave` and `RecoveryDialog`. |
| `Settings.kt`, `SettingsUi.kt` | `AppSettings` (user options as Compose state, `settings.json`) and the Settings dialog. |
| `WhatsNew.kt` | In-app release notes (`ReleaseNote` list) and the one-time "What's new" dialog after an update. |
| `MediaSync.kt` | Main-thread owner of audio/video playback start, stop, preroll and drift correction. |
| `GlLayers.kt` | OpenGL ES layer compositor and ImageReader/EGL frame delivery. |
| `Editor.kt` | Core data model, undo/redo, frame/layer operations, editor state, brush/eraser presets and canvas view state. |
| `Keys.kt` | Rebindable hardware-keyboard shortcuts: `KeyAction` / `KeyBindings` (keybinds.json), `handleKey`, and `KeyboardShortcutsPanel` (the Settings > Keyboard page, shown inline in two columns). |
| `Canvas.kt` | `DrawingCanvas`: the composition of the drawing canvas (creates `CanvasCtx`, assigns the per-composition values, effects, derives previews / ghost / gaps, builds `CanvasFrame`, lays out the `Box`) plus a few small helpers. Split on 2026-11-29 (18); the pieces are below. |
| `CanvasState.kt` | `CanvasCtx` (all session state of the canvas: pen / vector / perspective gesture state, paints, handlers) and `CanvasFrame` (immutable per-composition values for the draw pass and the overlays). |
| `CanvasView.kt` | `CanvasCtx` extensions: coordinate conversion (`toDoc`, `toScr`, ...), reference images, Transformation folders and the transform-handle (gizmo) gestures `gDown` / `gMove` / `gUp`. |
| `CanvasTools.kt` | `CanvasCtx` extensions: vector anchors and zoom, `commitShape`, selection finishing, Warp / Puppet sessions (`wp*`), perspective tool (`pDown`). |
| `CanvasVectorDraw.kt` | `CanvasCtx` extensions: vector line drawing and live editing, point-edit brush, Reshape, Move anchor, erase and cut. |
| `CanvasVectorSelect.kt` | `CanvasCtx` extensions: vector selection, Transform / Warp on lines, guide joints, the interpolation preview (`previewStrokes`). |
| `CanvasPen.kt` | `CanvasCtx` extensions: `penDown` / `penMove` / `penUp` (routes the S Pen to the active tool; kinds are documented in the vector sections). |
| `CanvasInput.kt` | The three input modifiers of the canvas: `canvasPenInput` (raw MotionEvents, side button), `canvasHoverInput`, `canvasFingerInput` (pan, pinch, scrub, 2-finger tap). |
| `CanvasDraw.kt` | `DrawScope.drawCanvasContent(frame)`: the main draw pass (page, layers, onion skin, overlays, handles, cues). |
| `CanvasOverlays.kt` | `BoxScope.CanvasOverlays(frame)`: hover cursor, selection outline, ghost line, perspective panel and dialogs, vector / selection bars. |
| `Grid.kt` | Shared adaptive grid spacing used by the main canvas and video-mode Behind grid. |
| `Panels.kt` | Compose UI for tools, brushes, color, timeline, layers, camera/perspective controls and dialogs. |
| `BrushAssets.kt` | Imported brush stamps and textures: mask PNG library (`filesDir/stamps`), CRC-32 ids, import / decode, texture tiles. |
| `Brush.kt` | Brush model, presets, pressure curves, stabilization and serialization. |
| `Engine.kt` | Stroke sampling/stamping (including live perspective magnet mapping after stabilization and before stamping), Cut-cropped `CelCache`, playback prefetch and stabilization. |
| `Tiles.kt` | Sparse tiled cel cache (`TileCache`, `TileSet`, `TileSink`), tile transforms and fill/selection windows. |
| `Gizmo.kt` | Shared transform-handle hit testing, drag math, bounds and drawing. |
| `Camera.kt` | Camera/folder keyframes, interpolation, camera operations and perspective model. |
| `Tools.kt` | Selection, transforms, shapes, flood fill/wand, image helpers and flattening. |
| `Export.kt` | Rendering, playback segments, GIF/MP4 (including optional external audio tracks) and image-sequence exports. |
| `Media.kt` | Copies imported audio/video files into app-owned storage and reads media duration metadata. |
| `Store.kt` | `.inb` serialization/migrations, packed ZIP documents and local Cut loading. |
| `app/build.gradle.kts` | Android/Kotlin plugins, SDK levels, dependencies and app version. |
| `.github/workflows/build.yml` | Builds a permanently signed release APK when signing secrets are configured; otherwise uploads a debug-only fallback. |
| `RELEASE_SIGNING_SETUP.md` | One-time keystore creation, GitHub Actions secret setup and first-install transition instructions. |

## 4. Core model

- `Cut` is the document/project.
- `Layer` belongs to a Cut and represents a drawing layer, group/folder, camera, perspective or background layer. Reference-image layers are also supported.
- Drawing layers contain ordered `Cel` objects. A cel has a duration and replayable `Ink` operations.
- Transformation folders store ordered transform keys and interpolate translation, uniform scale and rotation for their child layers.
- `Ink` represents drawing and other replayable cel operations.
- `TileSet` rasterizes cel operations into sparse tiles for canvas display. `CelCache` is a Cut-cropped bitmap derived from those tiles for standard rendering/export paths.
- `Editor` holds editing state, document operations, undo/redo and brush/eraser preset state.

## 5. Critical maintenance constraints

1. **Document compatibility:** `Store.kt` reads V1–V30 and writes the version its content needs, V25 to V30 (see §2.1 and the 2026-11-29 entries). V9 adds external media metadata; V10 appends an embedded media payload for each audio/video layer. All older versions remain readable. Any further serialization change must deliberately update writer and reader, increment the version and preserve older readers unless a migration decision is documented.
2. **Rendering/export consistency:** Check canvas, thumbnails, GIF, MP4, current-frame and image-sequence export as applicable when changing rendering or layers.
3. **Timeline semantics:** Cels have independent per-layer durations. Do not assume all layers share one frame list.
4. **Undo/redo:** User-visible document mutations should use the existing action pathway (`Cut.record`, `commit` or equivalent).
5. **Cache invalidation:** Keep `TileSet` operation counts and versions correct. `CelCache` derives from `TileSet.version`. Do not invalidate live-stamped tiles during `commit`; inspect the relevant cache code before changing this pathway.
6. **Input separation:** `CanvasInput.kt` (used by `DrawingCanvas` in `Canvas.kt`) has distinct stylus `MotionEvent`, hover and finger-gesture paths. Pointer changes can affect pressure, tilt, hover, pan, zoom and scrubbing.
7. **Import/export round trips:** Test both directions when changing naming, folder interpretation or image placement.
8. **Testing:** The supplied ZIP contains no test source set or test files. Check the current repository before making claims about automated coverage.
9. **Known gaps:** Record partial, device-dependent or untested behavior explicitly.
10. **Out of Peg:** Previous/following drawings are light-table references, not editable source cels. Their position, independent X/Y scale, rotation and flip values are stored per adjacent `Cel` in session state (`Editor.referencePoses`), not in `.inb`. They are rendered in the onion pass and resettable per drawing. Persistent alignment would require an explicit versioned format change.

## 6. Build and verification status

- The supplied project uses Android Gradle Plugin 8.7.3, Kotlin / Compose compiler plugin 2.0.21, CI Gradle 8.9, compile/target SDK 34, min SDK 26 and Java 17. Verify current configuration before changing or relying on these values.
- The GitHub Actions workflow builds a signed release APK when all four signing secrets are configured; otherwise it builds a debug APK fallback. The fallback is not suitable for in-place updates across signing identities.
- Release signing uses the stable Android application ID `com.example.inbetween` and the `release` build type. The GitHub workflow sets `versionCode` from `github.run_number`; local builds default to version code 2 and version name 0.4.
- Required GitHub Actions repository secrets: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` (currently `superframe`), and `ANDROID_KEY_PASSWORD`. Generate the permanent key once with `scripts/prepare-release-signing.ps1`, store the Base64 file contents and passwords in repository Actions secrets, and keep a secure offline backup of `superframe-release.jks`. Never regenerate or replace this key after publishing signed builds; losing it prevents normal updates.
- The first install after switching from an APK signed with a different key requires uninstalling the old app. Subsequent release APKs signed with the same key can update in place. Uninstalling deletes app-private data, so back up documents before the one-time transition.
- The timeline UI was decomposed into smaller composables after Android 13 repeatedly reported a DEX `VerifyError` in the former monolithic `PanelsKt.Timeline`. A build from that refactor was reported successful, but later feature batches in the supplied history were not all built or tested on the tablet. Do not treat the earlier successful build as validation of later changes.
- After the latest feature batch, verify on the Android tablet: fullscreen layer navigation and row reordering; radial-menu detailed options; timeline duration keypad and ruler alignment; Out of Peg pose behavior; selection/Cut/reference-layer gizmos with finger and S Pen; reference-image URI import/save/reopen and missing-file behavior; layer auto-scroll; rotation magnet; Bleed performance/overflow; and sequential buffered playback under heavy frames.

## 7. Documentation map

- `PROJECT_MEMORY.md` describes current known architecture, behavior, source locations and maintenance constraints. It is not a historical changelog.
- `CHANGELOG.md` records dated historical changes, attribution and validation.
- `AI_WORKING_AGREEMENT.md` defines contributor workflow and project rules.
- Update the current-state inventory when behavior or architecture changes; add a separate changelog entry for each meaningful accepted change.

## Recent interaction update (2026-11-10)
- Canvas pinch-to-reset activation distance: `RESET_PINCH_DP` = 112 dp (80 was too hard to reach, 160 armed during ordinary pinches).
- Timeline supports centroid-anchored two-finger zoom and two-finger horizontal pan, in addition to ordinary one-finger scrolling.
- App version name: 0.4; CI continues to supply the monotonically increasing version code.


## Media timeline implementation (2026-11-10)
- Added `Layer.kind == 6` audio clips and `Layer.kind == 7` video reference clips. New imports are copied into app-owned `filesDir/media_assets`; the original provider URI is no longer needed after the copy.
- `.inb` writer advanced to V10. Each audio/video layer stores its metadata followed by the source media bytes. `Store.load` and package import restore the payload to app-owned storage and rewrite the live URI to the restored file. V1–V9 readers remain supported; V9 content URIs are migrated into app storage when their persisted provider grants are still available, then embedded on the next save. If an old provider grant has already been revoked, that source must be reimported.
- Visible audio clips now use Media3 ExoPlayer instances for continuous decoding/playback and timeline-boundary synchronization. Video references now use Media3 ExoPlayer with TextureView output; Media3 delegates decoding to Android MediaCodec hardware decoders when available. Video TextureViews are rendered beneath drawing artwork to preserve transparent canvas compositing; arbitrary video/drawing interleaving in the layer stack is not yet supported by this overlay architecture. Media3 version: 1.4.1 stable. MP4 export remains unchanged: compatible compressed audio tracks are muxed separately, not mixed down; audio transcoding/downmix remains follow-up work. Video reference clips remain excluded from exports and thumbnails.
- The old per-frame MediaMetadataRetriever decode/cache loop and the old MediaPlayer polling/seeking loop have been removed from preview playback.
- Timeline cell width is automatically reduced when a long media clip would otherwise make the Compose timeline exceed a safe width, preventing the oversized-constraint crash observed when importing longer audio/video.
- Validation: inspected the supplied Android 13 diagnostic report; the fatal stack is a Compose `Constraints` exception with an oversized width and zero height, not an audio-decoder stack. Ran a Kotlin compiler invocation without Android/Compose dependencies; it could not type-check the app and reported no parser `expecting`/syntax diagnostics. No Gradle wrapper/executable or Android SDK is present in this environment, so compilation, CI, serialization round-trip, media codec compatibility and tablet playback/export remain unverified.

### Media3 follow-up
- Video reference TextureView is composited below the drawing canvas; the canvas remains the sole stylus/touch interaction surface. The video layer itself is passive unless future explicit selected-layer transform handles are implemented.
- Grid depth follows the explicit Behind / In Front toggle: Behind grid is below the page and video plane; In Front grid is drawn in the canvas foreground.
- Timeline uses a monotonic real-time clock and does not wait for drawing-cache readiness. Late drawing frames may be skipped, while audio/video remain clocked to real time. Audio playback does not treat ordinary frame skips as user seeks; it seeks on clip entry, explicit backward timeline jumps and scrubbing.
- Audio decoding is not GPU-accelerated; Media3 uses the platform audio decoder/output path. The primary optimization here is continuous playback without per-frame pause/resume or seek churn.


## Media renderer follow-up (2026-11-10)

Latest follow-up patch changes preview to a monotonic real-time clock so media playback does not wait for raster-cache preparation. Late drawing frames can be skipped. Audio clip players are driven by timeline state changes and seek only on clip entry, backward timeline jumps / loop wrap, and scrubbing; ordinary forward frame skips do not restart audio. Video playback also reacts to frame changes and loop wrap without 16 ms polling. TextureView is disabled for touch and focus, and the drawing canvas is assigned a higher Compose z-index. Behind grid is drawn on a separate lower plane, below the white page and video; Front grid remains in the canvas foreground. No project format bump was needed because no serialized fields changed. Limitation: video is still a Compose TextureView plane behind the drawing Canvas, not a unified GPU-composited layer in arbitrary timeline stack order. Full arbitrary layer interleaving and selection-only independent video transforms remain a separate renderer project.


## 2026-11-10 — Video layer interaction separation
Video layers now store independent mediaX/mediaY/mediaScale/mediaRotation values. These are applied in Media3VideoReferenceLayer and edited only when the video layer itself is selected and unlocked. Canvas stylus and finger gestures route to the selected video transform instead of changing the global viewport. Drawing coordinate conversion ignores video-layer folder transforms. Drawing clip-to-document is no longer disabled merely because a video layer is visible. Store format V11 persists these values and continues reading V1–V10.


## 2026-11-10 — Workspace-centred media/page transform
The video page and Media3 video view now use a full-workspace-sized Compose parent for the viewport transform. This matches the pivot used by `DrawingCanvas.base()` (workspace centre), avoiding the prior mismatch where page-sized views transformed around their own centres while the drawing renderer transformed around the workspace centre. The video’s own media position, scale and rotation remain on the video image child, so the viewport is applied once and media-local transforms stay separate. No `.inb` format change. GitHub Actions push triggers include `main`, `master`, and `beta`; manual dispatch is preserved. Build/device verification is pending.


## GPU compositor migration — first implementation stage (2026-11-10)
- Replaced the video TextureView output with a dedicated OpenGL ES 2.0 rendering surface. Media3 still selects the device's MediaCodec decoder; decoded frames arrive through a Surface backed by an external `GL_TEXTURE_EXTERNAL_OES` texture and are drawn by a small shader on a dedicated GLSurfaceView render thread.
- The video surface is transparent and configured as a media overlay below the app window, so Compose drawing and interaction remain in the foreground. Existing page, viewport, media-local transform, clipping and opacity modifiers are retained.
- This is an incremental GPU video-output stage, **not yet the unified compositor**: drawing cels, grid and page are still rendered by the existing Compose renderer, and arbitrary video/drawing layer interleaving is not yet supported. The GL surface introduces a separate SurfaceView plane and therefore needs device validation for transparency, z-order, alpha, transforms and lifecycle.
- No `.inb` format change. No Gradle dependency or protected build configuration changes. Existing GitHub Actions workflow already includes `beta` alongside `main` and `master`.
- Validation: source inspection, Kotlin parser diagnostics and ZIP integrity checks. No Android SDK / Gradle build or tablet runtime test was available.


### 2026-11-10 — OpenGL video orientation correction
The GL external-OES quad uses canonical UVs `(0,0) (1,0) (0,1) (1,1)` and applies `SurfaceTexture.getTransformMatrix()` once in the vertex shader. Do not add a manual vertical flip on top of this producer matrix. Video layer rotation and workspace rotation remain geometry transforms. Confirm actual orientation on a device because decoder/producer transform behavior must be validated with the target hardware.

### GPU video quad coordinate and transparency follow-up (2026-11-10)

- The GL quad vertex order is bottom-left, bottom-right, top-left, top-right in NDC, where positive Y points upward. Compose/document coordinates use positive Y downward. When converting transformed document-space corners into NDC, pair the GL vertices with document-space bottom corners first (`localY = +halfH`), then top corners (`localY = -halfH`); otherwise the image is vertically inverted even when the SurfaceTexture producer matrix is correct.
- **Video output is a Media3 TextureView again (2026-11-10).** The GL SurfaceView stage-1 path is backed out for the video layer; `GlVideoSurface.kt` was kept for a while but unreferenced; it was deleted on 2026-11-29 (still in the git history). Reasons, found on the tablet: a SurfaceView is presented independently of the Compose window, so its baked-in viewport transform trailed the ink during rotate / pinch (laggy, worst zoomed out; snappy with the video layer hidden), and its hole punched through the window and erased the Compose page / grid / workspace colour (black canvas; an interim fix moved those into GL, which made the lag worse). Do not put viewport-dependent content on a separate SurfaceView again.
- Current design (`Media3Video.kt`): Compose draws grid (`Media3VideoGridBackground`, zIndex -1.5) and white page (`Media3VideoPageBackground`, zIndex -1); `Media3VideoReferenceLayer` (zIndex -0.5) is a workspace-sized node with the viewport `graphicsLayer` (pivot = workspace centre like the Canvas) containing a video-image-sized node with the folder + media transform and layer opacity as a second `graphicsLayer`, hosting the TextureView (`player.setVideoTextureView`). Every changing value is read inside the layer blocks, so viewport gestures and playback ticks do not recompose it. Drawing canvas stays at zIndex 2.

## Media playback synchronisation (2026-11-10)

- `MediaSync.kt` (object, main thread only) is the single owner of audio and video clip start / stop / seek during playback. Players are built by `newMediaPlayer` (short read-ahead `DefaultLoadControl` 1.5 s / 3 s, 150 ms to start) and registered by `Media3AudioLayerPlayback` and `Media3VideoReferenceLayer`. Supersedes the earlier per-composable `snapshotFlow` start logic and the "no drift correction" rule.
- Playback start: the clock effect in `MainActivity.kt` calls `MediaSync.begin` (pause + seek every clip under the playhead, wait until all are READY, max 700 ms, then `play()` them together) **before** taking `startNanos`. Each frame change calls `MediaSync.tick`: clips starting within ~0.5 s are primed (seek 0, paused) and started on their exact frame; running clips are re-seeked once on a loop wrap; leaving a clip pauses it. Drift checks run about once a second after an 0.8 s settling period. Current correction policy (2026-11-12): video requires 2 consecutive samples beyond 120 ms and has a 2 s cooldown; audio requires 3 consecutive samples beyond 300 ms and has a 5 s cooldown, because the supplied tablet report showed a stable ~190 ms audio player-position lag that triggered a seek/rebuffer/restart every second under the old shared 120 ms threshold. This suppresses repeated hard seeks but does not prove the underlying audio offset is inaudible or correct. `MediaSync.stop` pauses everything when playback ends or is cancelled. Scrub seeks while paused stay in the two composables.
- `Media3VideoReferenceLayer` does not recompose per playback frame or viewport gesture: all changing values are read in `graphicsLayer` blocks (see the TextureView bullets above).
- Still no unified GL compositor: drawing cels, tiles, onion skin, selection, handles and grids are Compose drawn. Any future GL compositor must not live on a separate SurfaceView next to Compose overlays / live ink (async presentation, extra pen latency); candidates are rendering layers below the active one into a TextureView-hosted texture in document space with the viewport applied by `graphicsLayer`, or moving everything including overlays into one GL surface. Measure on the tablet before and after.
- Unverified: all of this is source-reviewed only. Needs tablet testing with audio + video playing together (start alignment, sync after a minute, loop wrap, clip boundaries, scrubbing then play, hiding / showing layers during playback).

## GPU layer compositor (GlLayers.kt, 2026-11-10)

- What: the layers BELOW the active layer while editing (NOT during playback since 2026-11-13, see the profiler comparison at the end of this file), plus onion skins, are composited by OpenGL ES 2.0 and shown by `GlLayerPlane` (zIndex -0.25) between the page / video and the drawing Canvas (zIndex 2). Compose still draws the active layer, the layers above it, the live stroke, selection / lift, overlays and the Front grid, so pen latency and tools are unchanged. Z-order: grid -1.5, page -1, video -0.5, GPU plane -0.25, Canvas 2.
- How a frame gets to the screen (important): the GL thread renders into an `ImageReader` surface (RGBA_8888, GPU usage flags, Android 10+, 5 buffers). Each frame reaches Compose as a hardware `Bitmap` (`Bitmap.wrapHardwareBuffer`) paired with the `ScreenView` (document -> workspace px) it was rendered with; the pairing uses the EGL presentation time (= frame sequence number) read back as `Image.timestamp`. The plane's Canvas draws it through "viewport of the frame -> viewport now" (read in the draw phase), so a pan / rotate / zoom is exact in the same frame as the Canvas even before the next GL frame arrives; GL only supplies pixels. The surface is 10 % larger than the workspace on every side so the plane still covers the screen while it is a frame or two stale. Frames still sampled by the UI renderer are kept open (displayed + 2 older) before `Image.close()`.
- Why not SurfaceView / TextureView: both are presented a frame behind the Compose Canvas, so a viewport baked into the GL output trails the ink (jitter when rotating), and a SurfaceView also punches a hole through the window. Do not go back to either for viewport-dependent content.
- Decision rule: `gpuPlan(cut, ed)` returns K = number of leading `cut.layers` drawn on the GPU (editing: index of the active layer; playing: always -1), or -1 = Compose draws everything. -1 when the switch (Cut settings > "GPU layer compositor") is off, GL failed, no frame has been delivered yet, a visible reference-image layer (kind 5) exists, or there is nothing to draw (K = 0 and no onion). Reference images, camera / perspective overlays, gizmos, selection and live strokes always stay on Compose.
- Consistency: Compose skips only what the displayed frame really contains (`GpuLayers.shownK` / `shownOnion`, set together with the frame on the main thread), so a transition may double-draw a layer for a frame but never lose one. When the plane is in use (`planes` in `DrawingCanvas`) the page and Behind grid come from `Media3VideoPageBackground` / `Media3VideoGridBackground` beneath it; the Canvas does not draw them.
- Scene: `buildGlScene` (main thread, inside `snapshotFlow`, so it re-runs when any state it read changes) mirrors the Canvas layer / onion passes: opacity, folder transform, onion tint (red previous, green next, SRC_IN), out-of-peg pose, Bleed clipping (local tile clip + page clip in the shader). `screenView` is the same viewport transform as `DrawingCanvas.base()`. Scene and viewport changes re-render (a few textured quads per cel), coalesced to the latest state.
- GL thread (`GlLayerRenderer`): own EGL context and one window surface on the reader, premultiplied blending, asynchronous `eglSwapBuffers` without a per-frame `glFinish` (the EGL/ImageReader buffer queue carries GPU completion fences), tile textures uploaded from `TileSet.forEachTile` whenever `TileSet.version` changes (whole set), LRU budget 128 tiles (128 MB). Any EGL / GL / frame-wrap failure sets `GpuLayers.failed` and the app falls back to the Compose path for the session. Renderer is rebuilt when the workspace size changes. The explicit GPU wait was removed on 2026-11-12; verify frame delivery and viewport pairing on the tablet.
- Not done / ideas: per-tile versions (a changed set re-uploads all its tiles), texture prefetch for the next frames during playback, reference-image layers on the GPU, mipmaps for zoomed-out quality, older than Android 10 (uses the Compose path).
- Unverified: source-reviewed only. Check on the tablet: no jitter rotating / panning / pinching, layers / opacity / folder transforms / onion / Bleed identical to the standard renderer (toggle the switch to compare), drawing with layers below, switching the active layer, playback with audio + video, fast frame scrubbing (texture uploads), edges of the plane during very fast pans, and the fallback when the switch is off.


## 2026-11-11 batch (see CHANGELOG)
- `Cel.strokes` may be shared by clones (`cloneLinked`, `sameDrawing`); TileCache is keyed by that list so clones share tiles. Unique-frame export skips clones.
- `Cut.relabelLayers()` runs from `invalidateStructureCaches()` and after load: single-letter drawing-layer names follow position.
- `Editor` flags: `rippleRetime`, `tlPanRequest/tlPanFrame`, `tlFitRequest` (Timeline reacts via LaunchedEffect); `palettes` persisted to palettes.json.
- Brush gained `tip`, `textureId`, `textureAmt` (JSON keys optional); `texture` is the Grain slider. Textures are 128 px document-anchored shader tiles (Engine.kt `Textures`).
- Timeline: `Cut.maxTick()/tail()` allow a blank tail up to one minute; channel rows draw `ChannelSegments`; frame split lives in `timelineCutFrame` via the marquee gesture.
- Unverified by CI: everything in this batch (no build was possible).

## 2026-11-11 (2) notes
- Dab rendering (Engine.kt PathStamper): circle hard / soft / etched without texture are drawn directly; triangle, square, any textured brush, or aa > 0.5 go through a per-thread scratch bitmap (ScratchCache) and are stamped 1:1. Textures are ALPHA_8 128 px tiles (`Textures.tile`) multiplied in with DST_IN, anchored to document coordinates.
- `curveEval` is a monotone cubic through the points.
- Timeline ruler is a single Canvas; the empty tail of drawing rows is drawn in `TimelineDrawingTrack`.
- Camera overlay in Canvas.kt shows during playback on all layers (`camLayer`).
- Still unverified by CI.

## 2026-11-12 (2) notes
- Brush curves are (x, y, tangent) triples (`TAN_AUTO` = medium/smooth, `TAN_LINEAR`, or a slope); `curveEval` is a cubic Hermite. Old (x, y) pair files load as auto-tangent points.
- Ruler (Panels.kt `TimelineRuler`): one Canvas, levels of detail chosen from px per frame / second; frame numbers are multiples of a divisor of fps, or of 2/5/10 s.
- Anti-aliasing: `aaBlur = 3 * aa^3` px (aa > 0.02), 0 = aliased.
- Crash lesson: never `coerceIn(a, b)` with b possibly < a; check the range first.

## Performance profiler (2026-11-12)
- Spec: "Superframe - Performance Profiler" implementation plan. Implemented: phases 1-6 in code (foundation, frame metrics, audio/video analytics, GL + playback instrumentation, HUD and controls, export). Phase 7 (validation) NOT done: nothing was built or run.
- `Perf` (PerformanceProfiler.kt) is a singleton; `Perf.active` (volatile) = HUD shown or recording; every hook starts with that check.
- Hooks: `MediaSync.register/unregister` attach/detach the Media3 `AnalyticsListener` (`PlayerProbe`, audio vs video by `layer.kind == 7`); `MediaSync.tick/begin/checkDrift` report tick time, preroll, seeks, clip enter/exit and drift; `GlLayers.loop()` times prepare (`ensure()`), commands, explicit GPU wait (now zero because per-frame `glFinish` was removed), and swap; `GlLayers.fail()` counts failures; `CrashDiagnostics.makeReport()` appends the performance files when `Perf.hasData()`.
- The process sampler reads `/proc/self/task/*/stat` once per second and exports `thread-statistics.csv` with per-thread CPU percentages (one-core basis). The summary lists the busiest sampled threads. Access is best-effort; the rest of the profiler remains functional if task stats cannot be read. Profiler format version is 2.
- UI: `PerformanceHud` / `PerformanceRecordingIndicator` / `PerformanceEffects` are mounted in `EditorScreen`; the toolbar button is the Speed icon next to Share.
- Memory bounds: FloatRing 600/300/200, event and media-row caps 4000, frame and GL logs 36 000 rows, system log 3600 rows, per-thread CPU rows 16 000.
- Decoder dropped frames (Media3) and window frame metrics (Android) are separate numbers by design.
- 2026-11-12 allocation pass in `GlLayers.kt`: `GlItem` stores affine coefficients as scalar fields (no per-item `FloatArray`); `buildGlScene()` resolves transform-folder channels directly instead of creating a temporary transform map / `GroupTransform` objects and avoids temporary onion pairs/lists and default Out-of-Peg pose objects; GL texture IDs use one renderer-owned scratch array; GPU tile count is maintained incrementally and LRU eviction no longer sorts / allocates a temporary entries list every frame. Scene list / `GlScene` / `GlItem` objects are still created for each emitted scene; this is a targeted reduction, not a zero-allocation renderer.
- Latest Scenario F evidence (330 s, profiler v2): 10,653 UI frames, avg 25.90 ms, 80.46% over 16.67 ms, p95 33.66 ms in the final 600-frame window; process CPU avg 137.51% of one core; `HeapTaskDaemon` 37.81%, `RenderThread` 33.49%, app main 21.86%; 1,346 GC collections and 124,398 ms cumulative ART GC time; GL command / swap averages 0.80 / 0.83 ms; zero decoder drops, audio underruns or player errors; two seeks associated with loop handling. This confirms playback remains CPU / GC / UI-render limited, but does not identify allocation call sites.
- Follow-up: repeat the same 3–5 minute Scenario F test after this allocation reduction. If `HeapTaskDaemon` remains high, obtain an Android Studio allocation recording / heap allocation trace before additional pooling. `Media3VideoReferenceLayer` currently uses a `TextureView`; RenderThread cost may include video texture composition and should be investigated separately before changing that architecture. Drawing and editing remain intentionally locked during playback.


## Profiler build correction (2026-11-12)
- Fixed the first CI compilation error: `hudVisible` is a mutable Compose state property, so Kotlin generates `setHudVisible(boolean)` for its setter. The explicit `Perf.setHudVisible(Boolean)` method collided with that JVM signature.
- The control method is now `Perf.setHudVisibility(Boolean)`; UI call sites and `toggleHud()` use the new name. The observable property remains `Perf.hudVisible`, so UI state observation and profiler behavior are unchanged.
- This is a source-only naming correction. No profiler metrics, recording, export, playback, GL, media, project serialization or build configuration behavior changed.
- CI rebuild and device validation remain pending.


## 2026-11-12 — First performance optimization pass
- Diagnostics interpretation: the 8-core SM-P610 report's process CPU averaged 131.55% of one core (max 191.90%), so it was not literally single-core-only; however, aggregate CPU cannot identify the hot thread. UI frame metrics averaged 24.41 ms with 92.17% over the 16.67 ms budget. GL compositor samples were comparatively modest (commands avg 0.68 ms, explicit wait avg 0.42 ms, swap avg 0.68 ms). Audio player position averaged about 152 ms behind the timeline (median -192 ms); the report recorded 86 drift-correction seeks, each triggering a short buffering / stop / restart cycle. Decoder-reported audio underruns and video dropped frames were both zero.
- Changes: profiler now samples `/proc/self/task/*/stat` once per second and exports per-thread CPU samples in `thread-statistics.csv`, plus a top-thread summary. This is best-effort and reports each thread as percent of one core. Audio drift correction now requires three consecutive samples beyond 300 ms and has a 5 s cooldown; video correction requires two samples beyond 120 ms and has a 2 s cooldown. This avoids the observed repeated one-second audio seek/rebuffer loop while retaining recovery for larger sustained drift. Per-frame `glFinish()` was removed from the ImageReader EGL producer path; `eglSwapBuffers` now relies on the buffer queue's GPU completion fence rather than synchronously blocking the CPU.
- Important caveat: the audio player's stable ~190 ms offset has not been proven to equal audible output latency or the audible A/V offset. This pass prevents repeated disruptive seeks but does not claim to eliminate the underlying offset. Re-test with audio/video clapper or transient alignment and a new Scenario D recording before tuning thresholds or adding audio rate correction.
- Validation status: source-level review and Kotlin parser checks only; no Android SDK / Gradle build or tablet run available in this environment. Protected workflow, Gradle files, manifest, signing and project serialization are unchanged.

## 2026-11-12 — Playback rendering optimization (interaction policy preserved)
- The 231 s Scenario F diagnostic was requested to characterize the combined playback workload; it was not a request to enable drawing during playback. S Pen stylus input remains intentionally rejected while `cut.playing` is true, preserving the existing product behaviour. Selection, transform and drawing interactions remain unavailable during playback.
- Retained the independent Compose-side rendering optimization in `Canvas.kt`: when the GPU plane has presented every drawing layer, Compose skips the redundant drawing-layer walk and avoids rebuilding folder transforms that are not needed for active overlays. Compose still renders any layers not yet presented by the GPU plane and required selection / fill overlays.
- Diagnostic context: UI frame time avg 31.96 ms, 98.25% over the 16.67 ms budget; sampled per-thread CPU averages: RenderThread 47.87%, HeapTaskDaemon 35.22%, app main thread 25.73% (one-core basis). GC counters increased by 942 collections and 82,880 ms cumulative ART GC time during the recording. GL compositor CPU commands averaged 0.78 ms, EGL swap 2.56 ms (p95 15.37 ms). Media3 reported zero audio underruns, zero decoder-dropped video frames and zero player errors; MediaSync reported two seeks associated with loop handling.
- Interpretation: playback rendering / RenderThread load and GC activity are concerns, but the GC counters and HeapTaskDaemon sampling do not identify allocation call sites. Obtain an allocation trace before broad allocation changes. The inability to draw during playback is expected and is not a defect.
- Validation: source-level review only; no Gradle / Android SDK build or device validation has been performed for this update.

## 2026-11-13 (3) — Video opacity darkening backed out; What's new window
- Video opacity: both the opaque TextureView flag (2026-11-13) and `CompositingStrategy.ModulateAlpha` (2026-11-13 (2)) were removed after an on-device screenshot showed the video darkening at 25% opacity. Not re-verified on a device after the revert. Do not retry either without an A/B on the SM-P610 at partial opacity.
- `WhatsNew.kt`: `ReleaseNote` / `WhatsNew.notes` (newest first, plain-language, hand-written) and `WhatsNewHost()`, mounted in `MainActivity` next to `App(ed)`. Shows an `AlertDialog` once on startup when `WhatsNew.latestId` is above the id stored in SharedPreferences `whats_new` / `seen_id` (dismiss by "Got it" or tapping outside stores it). First run shows the 3 newest notes; later runs show only unseen notes (max 6). Title shows versionName and versionCode. Rule: every user-visible accepted change adds a note with the next id at the top of the list (also in `AI_WORKING_AGREEMENT.md` §8). No `.inb` or build-configuration change.
- Unverified: not compiled, not run on a device.

## 2026-11-13 (4) — Playback: GPU plane off, evidence (SM-P610, build 134, scenario F)
- Same media, compositor ON (113 s) vs OFF (70 s): UI frame avg 28.19 vs 25.18 ms (96.6% vs 97.3% over 16.67 ms); GC 431 collections (~3.8/s) vs 14; process CPU 154% vs 104% of one core; HeapTaskDaemon 32.8% vs not in the top threads; timeline tick interval avg 43.02 ms / max 446 ms vs 41.67 / 44.85 ms. GC per second tracked the GL frame rate (about 0.14 GC per GL frame), pointing at the per-frame `Bitmap.wrapHardwareBuffer` in `GlLayerRenderer.handleImage` (multi-MB native allocation registered per frame). Cause is inferred, not proven by an allocation trace.
- Change: `gpuPlan` returns -1 while `cut.playing`; playback uses the Compose renderer, editing keeps the plane.
- Video is NOT the bottleneck: frame cost is about the same with and without the video clip playing, and video opacity (50%) made no difference.
- Still open (both modes): about 25 ms per UI frame, RenderThread ~48% of a core, command issue ~10 ms and GPU ~8.5 ms per frame, even when little changes (frames before / after playback cost the same). In the OFF run, audio-only playback frames (page and grid drawn inside the Canvas) cost ~30 ms vs ~24 ms with the video clip active (page / grid in their own layers): hypothesis only, the in-Canvas page + grid (up to ~180 lines per axis) is a suspect. Next A/B candidates: grid off / coarser, fullscreen mode (hides the timeline UI), hiding the camera overlay.
- Unverified after the change: not compiled, not run.

## 2026-11-13 (5) — Crash recovery and range retiming
- `Cut.edits` (plain Long, not observable) counts undoable changes; `Recovery.tick` (about 1 Hz from `RecoveryAutosave` in the UI) snapshots the open cut after 2.5 s idle or 60 s of continuous editing, never while playing. Snapshot = normal `.inb` (V13) via `Store.write(c, out, embedMedia = false)`; media layers are written with size 0 and the reader keeps the app-owned `file://` copy (that branch already existed for v10+). Snapshots are removed by `Recovery.afterSave` after `Editor.saveAll` / `Editor.close`, by `Recovery.clear` in `Editor.remove`. `Editor.load` sets `recoveryPending` once per process; `ed.recoveryResolved` stops the dialog reappearing after a rotation. Do not call `Recovery.pending` outside the first load: live snapshots of the open cut would look like a crash.
- The range-retiming feature added here was removed again the same day (redundant with the duration pad and the interpolation buttons); there is no `Retime.kt`.

## 2026-11-13 (6) — Curve view, waveform, audio scrub
- Curve view: when a Camera layer or Transformation folder is selected AND expanded (`Layer.expanded`), `Timeline` (Panels.kt) shows `KeyCurveEditor` instead of the layer column + track rows (the < button sets `expanded = false`). Each channel is drawn in its OWN value range fitted to its keys (px, % and degrees cannot share an axis); the vertical axis labels follow the active channel. Selection is the existing `ed.selKeys`, so the toolbar copy / delete / interpolation buttons keep working. Drag a key: the dominant axis locks (time: `moveKeysSel`; value: `shiftValues`), one undo step via `cut.record`; drag on empty space pans, tap on empty space moves the playhead. No opacity channel (not in the data model).
- Waveform: `AudioPeaks.get(ctx, uri)` decodes once (MediaExtractor + MediaCodec, mono, <= 22050 Hz, max 20 min, 16-bit PCM only), keeps up to 96 MB in memory and writes `cacheDir/waveforms/*.wf` for app-owned `file://` media. `TimelineMediaTrack` draws `WaveformCanvas` behind the clip label.
- Audio scrub: `AudioScrubHost` (MainActivity) watches `open.time`; a change while not playing and with `ed.audioScrub` on calls `AudioScrub.scrub`. The engine plays Hann-windowed 1024-sample grains (hop 512) from the decoded PCM through one AudioTrack at the normal rate, so pitch is preserved; backwards scrubbing reverses the grain; the thread stops after 400 ms idle. Sources with a rate below 22050 Hz and audio that is not decoded yet are silent. Unverified: not compiled or run on a device.

## 2026-11-13 (7) — Curve view selection rule, audio status
- Curve view layer = selected expanded Camera / Transformation layer, else the first expanded one (saved cuts keep `expanded` but select another layer). The channel list is the LEFT column (240 dp). `AudioPeaks.status` (SnapshotStateMap keyed by media uri) drives the text after the audio clip label. Open problem: on the SM-P610 the waveform and scrub did not work in the build before this one; cause unknown, read the clip label and the "Audio decode" / "Audio scrub" lines of the diagnostics log first.

## 2026-11-13 (8) — Brush engine upgrade (CPU stamping kept)
- Stamping stays on the CPU (`PathStamper` into the tiles); the blueprint's GL ES 3.0 stamp shader was NOT built because `GlLayers.kt` only composites finished tiles.
- Spring stabilizer = `Stabilizer` method 5 ("Spring (string)"): critically-damped-ish mass-spring-damper (zeta 0.9) with a string dead zone, integrated in 4 ms substeps from the event timestamps; `settleStep` lets the nib finish its swing to the pen on lift. Strength maps to the string length (0.5-30 px) and the spring frequency (6-50 rad/s).
- Velocity taper (`Brush.velSize`): pen speed (EMA of document px / s, log-normalized against 2500 px/s) scales the width in `Session.emit`; it is baked into each point's width, so nothing extra is stored. Floor 12 %.
- Dab jitter (`scatter`, `sizeJitter`, `angleJitter`, `opacityJitter`): `PathStamper.dab` draws 5 random values per dab from `java.util.Random(seed)` BEFORE any early return; `Ink.seed` (new, stored in V14) makes a rebuild place the same dabs. Strokes copied or split keep `seed`; new shape-tool strokes get `newInkSeed`. Rotation only applies to triangle / square / etched tips (a round tip looks the same at any angle) and uses a larger scratch bitmap.
- Wet mix (`wet`, `wetLength`): `DabSink.sample` (implemented by `TileSink` from the tile bitmaps, 5 samples) gives the colour under the dab; the carried colour moves toward it and fades back to the ink colour with the distance since it last touched paint (`exp(-d / L)`, L = 30..830 px). Replaying a cel applies strokes in order, so it sees the same paint underneath. Not for erasers; previews (`CanvasSink`) show no mixing.
- Not built: separate "Pressure sensitivity" / "Minimum size" sliders (the pressure -> size curve already covers both), shader grain with `gl_FragCoord`, instanced draws, true smudge that drags paint into empty areas. Unverified: not compiled or run on a device.



## 2026-11-14 (1) — Timeline annotations and selection tools
- `Cel` now has `persistent` and `inbetweenName` state. V15 stores both immediately after each cel duration; V1–V14 remain readable. Undo snapshots preserve these annotations.
- Persistent cels are rendered as subdued red canvas references (excluding the active cel) and shown red in the timeline.
- Timeline selection mode enables direct tap selection and drag-marquee selection for frames and diamond-key rows. The pre-existing double-touch marquee remains when the mode is off.
- Detailed onion options control previous / following drawing counts independently (0–8).
- Eyedropper is tool index 5 and is available in the tool panel, fullscreen radial menu and minimal fullscreen upper bar. F6 toggles all reference-image layers; it is rebindable.
- Remaining user-requested work is explicitly listed in the 2026-11-14 (1) changelog entry. The current ZIP was not compiled because no Gradle executable or wrapper is available in the environment.

## 2026-11-14 (3) — Brush tips / textures import, flow and per-stroke opacity, brush page layout
- Imported stamps and textures (`BrushAssets`): a grey-scale mask kept as a PNG (white, alpha = ink), id = CRC-32 of the PNG, at most 256 px. Tips: transparent images use their alpha, others use dark = ink; textures: bright = ink; both are stretched to the full range. `Brush.tipImg` / `texImg` hold the id (0 = built-in). The library persists in `filesDir/stamps` (`t_<hex>.png`, `x_<hex>.png`); `Store` V16 embeds the assets the strokes use at the END of the cut and registers them on read, so a cut opens correctly on a device that never imported them. Long-press in the picker only forgets an asset from the library (it stays in memory and in cuts). `.inbrush` export / import carries the PNGs (`assets` array, base64).
- Tip pipeline: `PathStamper` tracks a smoothed stroke direction; angle = `tipAngle` + (direction if `tipFollow`) + jitter; `roundness` squashes the tip along its local y axis (scratch bitmap path, `ext` = 1.45 r when rotated). Round, full-aspect, unrotated tips keep the fast direct path. Textures: `texScale`, `texInvert`, `texMoving` (anchored to the stroke start instead of the page; the stroke start is `startX/startY`).
- Flow / opacity: dab paint = `flow` (and, for classic brushes, opacity) with spacing compensation; `Brush.capped` (not for erasers) makes opacity a ceiling for the whole stroke: the stroke is stamped at full opacity into its own `TileSet` (`Session.scratch` live, a temporary set in `TileSet.stamp` on rebuild) and laid on the cel with `TileSet.compositeFrom` at `b.opacity`; `DrawingCanvas` draws the live scratch set over the layer at layer opacity x stroke opacity. Wet mix reads from the cel (`TileSink(under = ...)`). The old "pressure -> opacity" curve is now labelled pressure -> flow (same data, `opacityCurve`). `wetPressure` scales the wet mix with that curve's output (no raw pressure is stored per point).
- Brush detail page: `OptionsPanel` no longer scrolls as a whole in detail mode; `BrushDetail` pins the preview and scrolls the collapsible `Section`s below it (`Editor.brushSections`, session only). Tips and textures are picture buttons (`PicButton`, `stampPreview`).
- Not built: deleting an asset from existing strokes, a texture offset / rotation control, brush folders, a per-point stored pressure. Unverified: not compiled or run on a device.

## 2026-11-14 (4) — Undo backups, onion warm-up, image inks, media load, brush selection
- Undo of a drawn stroke: `Session.backup` (`StrokeBackup`) records the pre-stroke tiles through `TileSet.recorder`; `Cut.commit(cel, ink, backup)` hands it to `UndoPixels` (80 MB budget). `Cut.undo` restores them via `TileSet.restoreFrom` only when the stroke is the last of its cel and the set's `count == strokes.size + 1`; otherwise the set rebuilds (`sync`: count > size -> clear + replay). `commitOp` (fill, shape, transform) passes no backup. Any new code that writes tiles during a live stroke must call `set.noteWrite(tile)`.
- Kind-3 inks have TWO data forms: encoded image bytes (imported / flattened images, on drawing layers) and a UTF-8 location (reference-image layers, kind 5, drawn directly by `DrawingCanvas`). `TileSet.stampImage` tells them apart by the image header (`isEncodedImage`) and decodes bytes through `InkImageCache`. Never read `Ink.data` as a string without that check.
- Onion skin / persistent reference cels: `DrawingCanvas` draws `TileCache.peekReady` sets only and calls `OnionWarmup.request` for the rest; it reads `OnionWarmup.ready` so it redraws when one is done (a 1.5 s cool-down per list avoids rebuild loops when the memory budget evicts).
- Kotlin trap fixed in `Store.read`: inside `apply { }`, `name = name` assigns the LOCAL variable to itself when a local has the same name as the receiver's property; use `this.name = name`.
- Brush choice: `brushes.json` now also holds `brushIdx` / `eraserIdx` (`Editor.selectBrush`, `saveAll`, `loadBrushes`). Unsaved edits to a preset are still not persisted across a process restart.
- `Store.read` repairs empty audio / video layers (V10+, blank `mediaUri`) from `media_assets/<cut>_<layer>.media` when that file exists, re-reading the duration; start frame resets to 0.

## 2026-11-15 — Performance changes from the SM-P610 report (see CHANGELOG)
- `Recovery.snapshot` serializes the cut to memory on the main thread (consistency rule: the cut is only mutated there) and hands the bytes to the single `recovery-io` thread for write, `fsync`, rename and pruning. `Recovery.invalidated` (cut id -> time of the last normal save / clear) lets the writer discard a snapshot that was serialized before that; `snapEdits` is a `ConcurrentHashMap` because the writer removes the entry when a write fails. Never move the serialization itself off the main thread without a consistent copy of the cut.
- The pen hover cursor is drawn by its own overlay `Canvas` (zIndex 3, no pointer input) in `CanvasOverlays.kt` (the end of the `DrawingCanvas` `Box`). Do not read `hover`, `fingerTouches`-style high-frequency state inside `drawCanvasContent` (`CanvasDraw.kt`) unless the redraw is needed anyway.
- `buildGlScene` must never call `TileCache.get` for onion cels (UI-thread rebuild): it uses `peekReady` + `OnionWarmup.request` and reads `OnionWarmup.ready`. Layers below the active one still use `TileCache.get` because the displayed GPU frame must really contain them (`GpuLayers.shownK`).
- `Store.read` keeps an existing `media_assets/<cut>_<layer>.media` of identical length instead of rewriting it from the `.inb` payload.
- Profiler event log: category `tiles`, events `rebuild-ui` / `rebuild-bg` (>= 8 ms, only while the HUD or a recording is active). Application log: "Startup load: ..." phase timings.
- Known open: tile budget while editing (128 MB) may be too small for dense multi-layer frames; unverified. Documentation and reader discrepancy found during the V20 update: the prior V19 writer was not listed in the reader magic-number switch. V19 is now explicitly recognized by the V20 reader.
- Unverified: not compiled, not run on a device.

## 2026-11-15 (2) — Stroke worker, no UI-thread replays, tile budget floor (see CHANGELOG)
- Live dabs: `Session.add` queues each point to `StrokeWorker` (single thread "stroke-stamp"); `PathStamper` is only used from that thread after construction. `Session.finish()` and `release()` run a task on the worker and wait, so call them before reading tiles, committing or discarding the backup. Do not stamp from the UI thread any more. `Session.onStamped` triggers a redraw (the canvas sets it to `tick++`).
- UI-thread draw code must use `TileCache.getForDraw` (never `get`): it returns a drawable set or null and requests a background rebuild (`OnionWarmup.request(list, urgent = true)`, thread "tile-build"); `TileSet.building` is true while `sync` replays (the set lock is held; never draw such a set on the UI thread). Pen down, fill / wand, export and background threads still use `TileCache.get` (may replay).
- `TileCache.floorBytes` (from device RAM in `MainActivity.onCreate`) is the minimum tile budget; `CelCache.budget`'s setter applies `max(v + 32 MB, floor)`.
- Cut thumbnails at startup are rendered by the "cut-thumbnails" background thread (`Cut.thumb` is Compose state).
- Unverified: not compiled, not run on a device.

## 2026-11-15 (3) — Selection / Warp / Puppet / Fill (see CHANGELOG)
- File format is now **V18** (reader V1-V18). Ink kinds: 0 stroke (`runs` = selection it was drawn inside, optional), 1 fill, 2 region transform, 3 reference image, 4 region warp (`runs` + `m = [cols, rows, verts...]`, vertices in final document space).
- `Xform.mesh` lives in document space before `Xform.mat`; commit bakes the matrix (`WarpMesh.mapped`). `Xform.mode` 0 / 1 / 2 (handles / grid warp / puppet). Puppet base mesh is the mesh at tool entry; pins hold rest (p) and current (q) positions.
- The selection widget bar is `SelectionBar` inside `DrawingCanvas` (not in `MainActivity`); it gets the on-screen box from a lambda read in its layout phase. The shimmering outline and the hover cursor are separate overlay canvases above the big canvas.
- Drawing inside a selection: `Session(clipRuns)` / `TileSink(clip)`; always call `TileSink.endClip()` (done by `Session.finish` / `release` and `TileSet.stamp`) or tile canvases keep a stale clip.
- Fill / Wand: `smartFlood` replaced the inline flood in `recompute`; `FillWork` holds the scratch arrays; `snapSeed` runs at pen down for Fill.
- Unverified: not compiled, not run on a device.

## 2026-11-15 (4) — Reference layers: several images, pick / delete, Relative position (see CHANGELOG)
- Model: a reference layer = one cel whose `strokes` are kind-3 inks, one per image (`Ink.data` = UTF-8 file location, NOT image bytes; `Ink.m` = 3×3 matrix). `Cut.referenceInks(layer)` lists them. `Editor.refSel` is the picked image (session only); gizmo, drag, Flip and Delete act on it. Never use `strokes.firstOrNull { kind == 3 }` to mean "the reference image" any more.
- Picking: `gDown` (Canvas.kt) picks the topmost image under a finger / pen over every visible, unlocked reference layer (`refInkAt`, uses `ReferenceBitmapCache.dimensions`, no decode) and selects its layer; a handle of the already picked image has priority. `Editor.refReturnId` = the non-reference layer the reference layer was entered from (set in `MainActivity`'s `LaunchedEffect(cut.layerId)`).
- Pen: down on empty space of a visible, unlocked reference layer = pen kind 14; a tap without movement calls `exitReference` (back to `refReturnId`). Fingers: one finger on an image moves it (handle drag); one finger elsewhere pans the canvas; two or more fingers on a reference layer transform images (target = image under the gesture centre or the image the first finger started on, else all images of the layer) as ONE undo step (`Cut.pushReferenceMatrices`, `ReferenceMatricesAct`); that gesture neither zooms the canvas, resets the view nor snaps the view rotation.
- Relative position (`Layer.refPinned`, session state, NOT in `.inb`): pinned images are stored in HOME-view coordinates (view reset, no flips; `homeScr` / `homeToDoc`) and drawn through `pinMatrix()` (home -> document of the current view) inside the normal view transform, so they stay on the screen. While a pinned reference layer is active `toDoc` / `toScr` use the home mapping (gizmo and drags work in screen space). `Editor.toggleRefPinned` converts the matrices in one undo step (includes the folder transform of an unpinned layer). Persisting the pin would need a V19 layer flag.
- Delete: `Cut.removeReferenceImage` (undo restores the index; the last image removes the empty layer instead). Load: `Store.read` drops only missing image files and removes a reference layer left without images.
- Unverified: not compiled, not run on a device.
- Follow-up (2026-11-15 (7)): tap detection on reference layers uses screen pixels (`PenState.farScr`, `TAP_SLOP_PX` = 40), not `PenState.moved` (document units). A pen-down in the handle zone outside every image (`PenState.refOutside`) that ends as a tap reverts the tiny drag and leaves the layer. Two-finger reference gestures keep the raw transform in `refG` and apply the rotation magnet live (single image: absolute 30-degree angle around its centre; several: total gesture rotation).


## 2026-11-16 — Perspective layer revamp (historical V18 behavior)
- `Persp` now treats the horizon / perpendicular intersection as the optical centre and supports independently rotated guide axes. Vanishing-point coordinates remain backward-compatible with V1–V17 values by storing their scalar axis coordinate relative to the existing intersection component.
- Each guide has an unlock-rotation toggle, 30° rotation step about its selected (or first) vanishing point, VP-distance lock, curvilinear toggle and independent reset. The shared FOV is the angular separation of the two guide axes at the optical centre; setting it keeps the selected guide's direction fixed and rotates the other about its vanishing point, moving the intersection so the guides continue to meet.
- Curvilinear mode renders a bowed / fisheye-style guide and uses a sampled curved path for brush magnetism. Straight perspective magnetism is applied to each incoming sample in `Session.feed` after stabilization and before stamping; pressure and tilt are still passed unchanged into the brush engine.
- Perspective brush / eraser magnetism uses a per-stroke path latch. When a perspective layer is visible, the nearest direction-compatible guide or vanishing-point ray is selected from S Pen hover trajectory (or first contact movement) and every sample is fully projected onto that path until pen-up. There is no capture-radius threshold and no ordinary freehand fallback. Pressure and tilt remain independent of position projection.
- `Store.kt` writes V18 and reads V1–V18. V18 stores both guides' rotation, rotation-unlock, VP-distance-lock and curvilinear flags.
- Perspective UI lives in `DrawingCanvas` (`Canvas.kt`): two icon rows, S Pen hover descriptions, FOV slider dialog and per-guide Reset.
- Validation in this change: source review and structural checks only. No Gradle executable / wrapper or Android SDK build was available; not compiled and not tested on the tablet.


## 2026-11-16 — Perspective bar interaction and smooth magnet acquisition (historical V19 state)
- The perspective widget bar is explicitly above the full-canvas drawing surface (`zIndex(3)` versus canvas `zIndex(2)`), so its buttons receive pointer input.
- The bar presents one guide at a time. `activePerspectiveGuide` follows taps on a vanishing point or either guide axis in `pDown`; the per-guide settings remain stored independently in `Persp`.
- Magnet acquisition no longer returns the fully projected point on the first captured sample. `PerspectiveMagnetState` tracks the last raw point and blend progress; the captured path is eased in with smoothstep over 0.85 × capture radius. This prevents a sudden position discontinuity when the latch is acquired while preserving the per-stroke path latch and pressure / tilt data.
- Manual `Canvas.kt` import correction remains intact: `KeyboardOptions` is from `androidx.compose.foundation.text`; `KeyboardType` remains from `androidx.compose.ui.text.input`.
- Validation: ZIP integrity, source assertions and targeted diff review. No Gradle build or tablet interaction test was run.


## 2026-11-16 — Curvilinear VP arcs, camera lens FOV and independent rotation locks
- Curvilinear geometry: each adjacent pair of vanishing points on the same guide now defines a family of circular arcs. Every arc is constructed through the exact two VP endpoints; positive and negative arc multipliers bend on either side of the chord. This replaces the prior quadratic guide bend and the per-VP sine-offset ray approximation. With fewer than two VPs on a guide, Curvilinear has no pair to define an arc and falls back to the straight guide.
- Rendering and magnetism use the same sampled circular arcs. Curvilinear magnet acquisition latches a specific adjacent VP pair and a specific arc for the remainder of the stroke; sampled geometry is retained for the stroke to avoid regenerating the arc family on every input sample. Guide hit-testing also measures distance to the displayed arc family.
- Rotation: each guide has an independent 30-degree snap toggle, default off. Rotation remains locked until unlocked; with the snap toggle off, drag rotation follows the pointer freely; with it on, drag rotation snaps to 30-degree increments. Both settings are included in undo snapshots.
- Camera lens: FOV is now horizontal camera field of view for a 36 mm full-frame sensor, linked to focal length by `f = 36 / (2 tan(FOV/2))`. The lens dialog edits either value and updates the other. FOV is no longer interpreted as the angle between the horizon and perpendicular guides, and it no longer rotates a guide. The canvas displays the horizontal camera view cone around the perpendicular optical axis; it does not change the separately controlled curvilinear arc strength.
- Line tool: removed perspective endpoint snapping from both the line-shape tool and straight-line brush mode.
- Persistence: `Store.kt` writes V20 and reads V1–V20. V20 appends the per-guide 30-degree snap booleans after the V19 curvature-strength floats, then the perspective camera FOV. The V19 magic number is now explicitly recognized in the reader; the previous reader switch had omitted it. V1–V19 projects default to 30-degree guide snapping disabled and 90-degree camera FOV.
- Files: `Camera.kt`, `Canvas.kt`, `Store.kt`, `WhatsNew.kt`, `README.md`, `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Protected files untouched: `.github/workflows/**`, Gradle wrapper / build scripts / dependency versions, `gradle.properties`, manifest, SDK / Java and signing configuration.
- Validation: source-level review, targeted searches, binary-format read/write ordering review, mathematical check of the full-frame FOV/focal relationship, and ZIP structure/integrity checks. No Gradle wrapper / executable or Android SDK build was available; not compiled and not tested on the tablet.
- Known limitations: Curvilinear arc families require at least two VPs on the same guide. Arc-family appearance and snapping thresholds need S Pen validation. FOV uses a full-frame sensor reference rather than a user-selectable sensor size.


## 2026-11-16 — Horizon-stable curvilinear rays, focal-length VP scaling and hover-gated magnetism

- AI model: GPT-6
- Category: Improved / Perspective tools and stylus input
- Curvilinear geometry: Replaced the previous VP-to-VP arc strips with an adjustable radial ray fan from every vanishing point. The guide axis itself is always drawn and hit-tested as a straight line. Rays parallel to the guide have zero curvature; ray sagitta grows with the vertical component of direction and along the ray, so the horizon remains flat. One VP is sufficient to display a ray fan.
- UI: Added a per-guide ray-count button that opens a slider (8–48 rays, even counts) and resets to 24. Curvature strength remains independently adjustable.
- Lens: Changing focal length scales VP offsets from the optical centre by `new focal length / old focal length`; FOV and focal length remain linked. This makes focal length visibly reposition existing VPs instead of changing only the blue view-cone overlay.
- Stylus: Tracks the S Pen's pre-contact hover cursor trajectory. Perspective magnetism is only eligible when a recent hover direction, initial stroke direction and candidate guide/ray direction agree; no recent hover trajectory means no magnet attraction. The existing per-stroke latch and pressure/tilt path remain intact.
- Persistence: V21 appends per-guide ray counts after the V20 camera FOV fields. V22 stores physical focal length directly in that lens field position. V20/V21 stored FOV values are converted to focal length on read; V1–V20 load with the default 24 rays, while V21 retains its stored ray counts.
- Files: `Camera.kt`, `Canvas.kt`, `Store.kt`, `WhatsNew.kt`, `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Protected files untouched: Gradle wrapper/build scripts, `gradle.properties`, `.github/workflows/**`, manifest, SDK/Java and signing configuration.
- Validation: Source-level checks and archive integrity only. No Gradle wrapper/executable or Android SDK is present in this environment; no Android build or tablet test is claimed.
- Known follow-up: Validate hover-trajectory capture on the target S Pen and adjust the 900 ms freshness / 0.70 directional threshold if the tablet reports sparse or noisy hover samples. Check the visual ray fan at several zoom levels and with rotated guides.


## 2026-11-16 — V22 Release Kotlin nullability compile fix
- `Persp.magnet` accepts `hoverDirection: Offset?`; the local `normalized` helper accepts only a non-null `Offset`. Normalize the optional hover vector with `hoverDirection?.let { normalized(it) }` so absence remains `null` and the existing contact-movement fallback remains available.
- This is a source-only compile correction. It does not change the V22 file format, magnet selection thresholds, hover freshness window, or protected build configuration.
- Validation: the corrected nullable expression was compiled in an isolated Kotlin check and all `normalized(...)` call sites in `Camera.kt` were reviewed. Full Android build and tablet test remain outstanding.


[2026-11-16] — Vanishing-point ray authority and line-tool magnetism

- AI model: GPT-6
- Category: Fixed / Perspective magnetism
- Summary: Curvilinear ray families now connect adjacent vanishing points along each guide. The two central rays coincide with the straight guide; circular-arc sagitta grows quadratically away from the horizon and both ends meet the actual VP centres. A single VP retains an outward radial fallback fan.
- Magnetism modes: Added a saved per-perspective-layer toggle. VP mode makes vanishing-point paths authoritative and removes horizon/perpendicular axes as competing candidates; guide mode magnetizes only to the two guide axes. If VP mode is enabled but no VPs exist, guide axes remain a fallback so visible perspective layers do not produce unconstrained brush strokes.
- Line tool: The straight-line shape tool now uses the same hover-direction path acquisition as brush/eraser. When it acquires a curved VP path, the committed line follows the sampled curve between the projected endpoints rather than drawing a chord.
- Files: `app/src/main/java/com/exemple/inbetween/Camera.kt`, `Canvas.kt`, `Store.kt`, `WhatsNew.kt`, `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Protected files untouched: Gradle wrapper/build scripts, `gradle.properties`, `.github/workflows/**`, manifest, SDK/Java and signing configuration.
- Validation: Source inspection and focused geometry/format checks are pending. No Android SDK / Gradle build or tablet runtime test is claimed.
- Known follow-up: Verify the ray-family appearance with multiple VPs on each guide, hover-guided capture for brush/eraser and line tool, mode-toggle behavior, and old V1–V22 document loading on tablet.


## V24 — Direction-aware VP family selection and averaged curvilinear paths
- Perspective magnet selection now chooses the VP family whose guide axis best matches the initial stroke / recent hover direction. This prevents horizontal gestures from selecting the perpendicular VP family and vertical gestures from selecting the horizontal family.
- Curvilinear magnet candidates are now generated as pointwise averages between adjacent ray paths within each neighbouring-VP family. The magnet selects these intermediate paths rather than snapping directly to one individual displayed ray.
- Existing V23 storage format is unchanged; no new persisted settings were introduced.
- Validation remains source-level only unless a Gradle/Android build and S Pen device test are performed.


## 2026-11-16 — Vector layers (format V24)
- A vector layer = `Layer.vector` on a kind-0 layer. Cels are keyframes; strokes are Ink kind 5 (`Vector.kt`: `toInk` / `toVectorStroke`). Never treat kind-5 ink `p` as brush points. `TileSet.stampVector` rasterizes via `VectorTessellator.path`.
- Editing a keyframe's strokes: swap the `Cel` for a new object (`swapVectorCel` / `replaceVectorCel`) so undo snapshots keep the old one; during a point drag the fresh cel is edited in place and `TileCache.invalidate` + `get` rebuild its tiles. `Cel.vecCfg` (interpolation settings) is in `LSnap`.
- Pen kinds 15 draw / 16 point edit / 17 cutter (`Canvas.kt`); `Editor.vecMode`, `vecSel`, `vecFalloff`, `vecRaise`. Bake = `bakeVectorKeys` (shortens the key to the step and inserts cels). `Store` writes V24 and reads V1-V24.
- Open: GL ribbon renderer / FBO export, live interpolation preview, Bezier editor. Not compiled or tested.
- Live interpolation: render paths call `Layer.drawCel(t)` (vector layers: `VectorLive`, cached transient cels, opt-in via `Cel.vecCfg`); editing paths keep `celAt`. In-place stroke edits must bump `Cel.vecRev`.
- Vector selection / transform: `Editor.vecSel` (points of `vecSelCel`) is shared by Point edit and the Selection tool; pen kinds 18-21 in `Canvas.kt`; `VectorEdit.transform` / `delete`. Shapes: `commitShape` writes a vector stroke when the layer is a vector layer.
- Reference anchors (V25): `VectorPoint.anchor`, stored sparsely in Ink kind 5 `m` after the 3 header floats. `VectorInterpolation.anchoredBlend` pairs same-rank anchors; the store writes V25 and reads V1-V25.
- Vector UI: timeline strip = draw / point edit / interpolation drag / cutter (`vecMode` 0 / 1 / 3 / 2). Everything else lives in `VectorWidgetBar` (bottom centre of the canvas). Interpolation drag = pen kind 22 + `createDraggedInbetween`; `rippleRetime` makes the new frame take time from the current key instead of pushing.
- Bezier line shape = `ed.lineShape == 4`, pen kind 23, `Bez` state in `DrawingCanvas`. Interpolation pairing is automatic (`pairAuto`: anchor colours, then ids, then geometry); `InterpolationMode` is only Interpolate (SAME_STROKE) or Hold (NONE) in the UI. `autoAnchor` assigns free colours in order.
- Vector selection scope: `vecScope(cut, ed.refAll)` -> `VecScope` (concatenated strokes of the active layer or all visible unlocked vector layers; `localKeys`, `split`); `applyScope` swaps cels as one undo step; selection cels live in `Editor.vecSelCels` (observable). Widget-bar state must be read unconditionally (no short-circuit) or the buttons go stale. Smooth = `VectorSmooth.refine`.

## 2026-11-17 — Vector crash fix, Merge, point brushes, vector eraser, pen
- `VectorLive.celAt` must never fill a state list inside a read-only snapshot (layout / draw): from such a snapshot it returns the held key and builds the transient cel on the main handler, then bumps `ready` (observed). Any new code that writes `Cel.strokes` must run in event handlers, global-snapshot threads or `cut.record`, never in draw lambdas.
- Vector draw: `VecPen` (Vector.kt) carries the brush's `Stabilizer`, smoothed pressure and tapers; `Canvas.kt` `vecSample` / `vecCommitStroke`. Merge = `Editor.vecMerge` + `VectorMerge.attach` (ends / T-junctions only). Point-edit brushes = pen kind 24 (`VectorBrush`, `Editor.vecBrush*`); vector eraser = pen kind 25 (`VectorEraser`). Widget bar (`VectorWidgetBar`) now also appears in Vector draw mode (Merge). Bezier second handle only exists in stage 2. See CHANGELOG 2026-11-17. Not compiled or run.

## 2026-11-18 (8) — Vector fills, incremental live editing (see CHANGELOG)
- Fills are closed `VectorStroke`s with `fill` 1 / 2, kept at the start of the cel list (under all lines); live fills (2) keep seed / gap / grow / across so `refillLiveFills` can recompute them. The raster Fill flow is shared; only the pixel source and commit differ for vector layers. Interpolated in-betweens morph fills; they are not recomputed.
- Live vector edits go through `VecLiveCel` (base tile set + dirty-tile reset). `VectorEdit` edit functions must keep returning the same instance for untouched strokes, or the optimisation degrades to redrawing everything. Not compiled or run.

## 2026-11-18 (7) — Brush look on vector lines (see CHANGELOG)
- Style fields live on `VectorStroke` (`hardness`, texture, tip shape / roundness / angle / follow) in the kind-5 data text; set from the brush by `withBrush`, carried through interpolation by `styleFrom`. Width follows the tip in `ribbon` (`tipFactor`); blur and texture are applied in `VectorTessellator.render` from `stampVector` only. New code building a stroke from another must `copy` it (or call `styleFrom`) or the look is lost. Not compiled or run.

## 2026-11-18 (6) — Vector wobble, Interpolation button (see CHANGELOG)
- Wobble lives on `VectorStroke` (`wobble`, `wobbleScale`, `wobbleSeed`, kind-5 data text, no format bump) and is applied only in `VectorTessellator.ribbon` (`wobbleDense`); set per keyframe by `setVectorWobble`. Live-interpolated in-betweens have none. New code that builds a `VectorStroke` from another must use `copy` (or pass these fields) or the wobble is lost.
- `VectorInterpolationHost` (in `DrawingCanvas`) owns the interpolation dialog; the timeline strip button and the drag bar button only set `ed.vecInterpOpen`. Not compiled or run.

## 2026-11-18 (5) — Rounded turns, point-preserving vector brushes (see CHANGELOG)
- `VectorTessellator.fillet` rounds turns of 55-170 degrees before the Catmull-Rom pass; only near-reversals stay corners and get round joins in `ribbon` (arrays grow on demand). Do not reintroduce per-vertex hard corners for ordinary turns.
- `VectorBrush` must not add points per segment: it moves existing points and only calls `ensureHandle` when no point is inside the radius. `VectorWidgetBar` shows the regular selection widgets (add / erase / invert / aspect lock / magnet / done) with the Selection tool; `vecXfMove` applies the rotation magnet. Not compiled or run.

## 2026-11-18 (4) — Vector Lock weight, anchor shortcuts, per-stroke anti-aliasing (see CHANGELOG)
- `Editor.vecLockWeight` (session) makes `VectorEdit.transform` leave `baseWidth` / `elevationOffset` unchanged. `KeyAction.SET_ANCHOR` (A) / `CLEAR_ANCHOR` (Shift+A) call `autoAnchor` / `clearAnchors` for the selected points (Selection tool, vector layer).
- `VectorStroke.aa` = `Brush.aa` at draw time; stored as an optional third `|` field of the kind-5 Ink data text (absent = 1 = anti-aliased), so no format bump. Rendering uses only the on / off threshold (> 0.02); the raster brush's `aaBlur` softness is not used for vectors. Not compiled or run.

## 2026-11-18 — Smooth vector curves, Uniform timing, flicker fixes (see CHANGELOG)
- Vector outline: `VectorTessellator.ribbon` densifies the control points along a centripetal Catmull-Rom curve (`smoothThrough`); corners (turn over about 55 degrees) stay sharp. Stored points are unchanged; hit tests still use the control polyline. `VectorSimplify.fit` (used by `vecCommitStroke` and `commitShape`) fits points to that drawn curve; `rdp` stays for other uses. `TileSet.stampVector` builds the outline once per stroke.
- Tile sets: the canvas skips a cel that has no tile set (`TileCache.getForDraw`). Anything that puts a NEW `Cel` object on the timeline for the active frame must build its tiles first (`swapVectorCel` does). `VectorLive.celAt` in a read-only snapshot returns a transient cel only when its tiles are ready, else the previous transient (`Entry.prev`) or the held key.
- Uniform timing: `Layer.uniformTiming` (folder), `Layer.uniformAttached` (layer), saved as V26 only when used. Sync lives in `Cut.syncUniformTiming`, called from `pushStruct`: any recorded step that changes the cels or durations of an attached layer is mirrored by cel identity onto the other attached layers of the same folder, inside the same undo step. New operations that change timing must go through `record` / `pushStruct` to be mirrored; frames made while drawing past the end use `ensureCelUniform`. Layers added to the folder later start detached.
- `Cut.duplicateEmptyVector()`: empty vector layer with the timing of the selected drawing layer.
- Smooth only inserts points between selected points (`VectorSmooth.refineMapped`).
- Vector Merge: `ed.vecMerge` toggle is `ToggleChip` in `VectorWidgetBar`. Reach = `VectorMerge.REACH_PX` (14 screen px) or half the brush size; the live rings (`vecMergeStart` / `vecMergeEnd` in `DrawingCanvas`) use `VectorMerge.snapTarget`, which must keep following the same rules as `VectorMerge.attach`.
- Vector tool layout (2026-11-18 (3)): no Vector draw / Point edit buttons any more. Brush tool on a vector layer draws (`vecMode` 0); Selection tool uses `Editor.vecPoints` (true = old Point edit behaviour, false = whole-line selection). Timeline strip keeps only Interpolation drag (`vecMode` 3) and Cutter (`vecMode` 2). `VectorWidgetBar` follows `ed.tool` (0 draw / drag bar, 2 point bar). Merge reach = `Editor.vecMergeRadius`; a line may close onto its own start (`VectorMerge.attach`).

## 2026-11-19 — Refill is incremental, clone after Select all, dragged in-between timing (see CHANGELOG)
- `refillLiveFills` is `suspend`: one fill per step with `yield()`, then one `cut.record` for the swap. Call it only from a coroutine on the main dispatcher; never run the floods off the main thread (the cut is only consistent there). `VectorFillBar` disables the buttons while it runs.
- `Cut.cloneFrames` treats `selAll == layer.id` as "every frame of the layer" when `ed.selCels` is empty.
- `createDraggedInbetween`: the new frame is carved from the previous keyframe first (`p.dur > 1`); the retime toggle only matters when the previous keyframe lasts one frame. Not compiled or run.

## 2026-11-19 (2) — Line weight on vector lines (see CHANGELOG)
- Weight design lives on `VectorStroke` (`inkCurve`, `inkLight`, `inkAngle`, `taperIn`, `taperOut`, kind-5 data text fields 21-25, no format bump) and is applied only in `VectorTessellator.inkWeight` (called from `ribbon`). Points, `baseWidth`, hit tests and interpolation use the clean data. New code that builds a stroke from another must `copy` it (or call `styleFrom`) or the weight is lost. Set per keyframe by `setVectorInk` (`VectorInkBar`). Not compiled or run.

## 2026-11-19 (3) — Line weight additions (see CHANGELOG)
- `inkIrr` / `inkIrrScale` (irregular weight, id-seeded noise along the line) and `aaSoft` (extra edge feather, shares the hardness blur in `VectorTessellator.render`) are stored as kind-5 data fields 26-28, no format bump. `InkParams` is what the bar applies (`setVectorInk(cut, layer, targets, params)`).
- `VectorInkPreview.wrap` is called from `Layer.drawCel`: while the Line weight bar's Preview is on, the targeted keyframes are drawn from a transient cel. It must stay main-thread only and must never be written to the document. Not compiled or run.

## 2026-11-19 (4) — Line weight bar layout and irregular ranges (see CHANGELOG)
- `VectorInkBar` sits bottom-left (`Canvas.kt`) and is scaled to 0.75 with `graphicsLayer` (origin bottom-left); do not also shrink its fonts or paddings. `inkIrr` range is 0..3, `inkIrrScale` 0.5..400 px (clamped in `Store`-side parsing in `Vector.kt` and in `inkWeight`). Not compiled or run.

## 2026-11-19 (5) — Merge sharpness / Merge button, eraser All layers, clone-preserving Duplicate layer, Copy frame selection (see CHANGELOG)
- `VectorStroke.joinSharp` is style field 29; `Editor.vecDocZoom` is set from `vecZoom()` in `Canvas.kt`. `duplicateLayer(true)` keeps clone groups; `duplicateFrame(selected)` copies the selection. Not compiled or run.
- Correction: Merge lives on the Brush tool and the Line / shapes tool (not the selection tool); `joinSelected` is currently unused.
- Correction 2: the selection tool (Points off) has the Merge button again (`joinSelected` is used); Merge is on Brush, Line / shapes and selection tools.
- 2026-11-19 (7): fills are traced without ring smoothing and drawn with `smoothThrough(..., sharp = 1f)`; selection-transform lag report open (see CHANGELOG).
- 2026-11-19 (8): `VectorPoint.hidden` (stored as anchor rank + 128), anchors are numbers (`anchorColor`, `ANCHOR_MAX` 99), `VectorGaps` + `VecGapShimmer`, `interpolateSelected`. Not compiled or run.
- 2026-11-19 (9): `VectorMerge.mergePoints` (point bar), crossing merge in `attach`, `interpolateIntoFrame` (three selected frames). Not compiled or run.
- 2026-11-20: interpolation drag with a selection uses `pairSelected` / `interpolateChosen` (partners by anchor, else id; no fading, no geometric guess), three frames resolve the selection with `vecSelectedLinesIn`. Not compiled or run.
- 2026-11-20: Copy / Paste of the selection: `SelectionClipboard` (session clipboard; pixels as embedded-image Ink kind 3, lines via `VectorEdit.delete` inverse + `applyScope`), `TileSet.copyRuns`, buttons in `SelectionBar` / `VectorWidgetBar`, `ClipboardBar` paste widget. Not compiled or run.
- 2026-11-20: vector widget bar text controls and the timeline Selection button are icons (`VIconBtn` in VectorUi.kt, `HighlightAlt` in Panels.kt). Not compiled or run.
- 2026-11-20: numbers are typed on the keypad (`NumberPad.kt`: `NumberField`, `NumberPadDialog`, expressions with + − × ÷, value opens selected); the Android keyboard stays for names only. Timeline numbers by drawing (`drawingNumber` / `frameLabel` in Editor.kt: a clone shows its source's number). Dialogs hide the system bars (`ImmersiveDialog.kt`: package-level `AlertDialog` shadows Material's; never import `androidx.compose.material3.AlertDialog` explicitly). Not compiled or run.
- 2026-11-20: auto anchors (`AutoAnchors.kt`: ends + curve tips, `VectorPoint.auto`, saved as AUTO_FLAG_OFFSET entries in the Ink's sparse anchor list; `refresh` after merge / delete; manual and traced anchors are never redone) and the line ghost (`LineGhost`, shimmer in Canvas.kt, previous / next toggle, `inherit` copies the ghost's anchor numbers onto a traced line). Not compiled or run; thresholds are a first guess.


## 2026-11-22 — Ordered vector interpolation anchors across merged strokes
- Open vector strokes receive automatic anchors at their two outer endpoints and an adaptive number of detected interior shape features (`AutoAnchors.targets`). Feature detection places curve anchors at lobe apexes (maximum perpendicular deviation from the chord between lobe boundaries), using inflections to segment S-curves; sharp corners are a separate feature class. A hard safety ceiling of 24 intermediate anchors prevents pathological over-detection. Simple curves receive fewer anchors than complex contours. Structural endpoints have an explicit `VectorPoint.endpoint` marker; feature anchors remain automatic interior anchors. The existing tip-sensitivity setting controls corner / feature thresholds.
- `AutoAnchors.refresh` uses separate identity pools: structural endpoint identities can only be assigned to the two outer points of an open stroke, while automatic feature identities can only be assigned to interior targets. Neighbour-keyframe correspondence endpoint numbers are preferred over unrelated endpoint numbers introduced by a merged stroke. Manual and inherited correspondence anchors (`auto=false`) retain their positions, numbers and order; nearby automatic detections are suppressed to avoid duplicate anchors crowding those fixed correspondences.
- `VectorMerge.mid` temporarily carries both structural endpoint identities when two endpoints collapse into one join (`endpointAliases`); refresh relocates the correct pair to the outer ends and clears the aliases. Legacy automatic endpoints without the explicit marker are recognized when they occupy the first or last point.
- `AutoAnchors.inherit` marks only the actual first/last anchors inherited from an open ghost as structural (`auto=true`); all interior ghost anchors, including its automatic curve-tip anchors, are inherited as fixed correspondence anchors with their original numbers/order. This lets traced endpoints move to the outer edge when separately traced pieces are merged without losing intermediate ghost correspondence.
- Curve feature detection is apex-oriented: detected inflections divide an S-curve into lobes, and each lobe's anchor is placed at its maximum perpendicular deviation from the chord between its boundaries. Sharp corners remain a separate feature class; incidental smooth-curvature maxima and inflection points are not preferred anchor locations. When tracing with the ghost, inherited automatic interior anchors are mapped in order to the newly drawn stroke's detected lobe extrema using normalized path progress; manually placed ghost anchors retain nearest-path projection. The inherited numbers remain fixed correspondence anchors after placement.
- No `.inb` version bump. Structural endpoint markers and temporary endpoint aliases are stored as additional sparse Ink metadata (`ENDPOINT_FLAG_OFFSET` / `ENDPOINT_ALIAS_OFFSET`), alongside the existing `AUTO_FLAG_OFFSET`; older readers ignore these out-of-range entries. Older automatic curve-tip anchors remain compatible; a subsequent refresh can restore detected tips on open strokes.
- Files: `app/src/main/java/com/exemple/inbetween/Vector.kt`, `app/src/main/java/com/exemple/inbetween/AutoAnchors.kt`, `app/src/main/java/com/exemple/inbetween/WhatsNew.kt`, `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Validation: source-level review, targeted Kotlin harness for endpoint-vs-tip identity refresh and collapsed-join endpoint aliases, serialization marker read/write path inspection, diff and ZIP integrity checks. No Android Gradle build or tablet runtime test; complex multi-piece merge chains and cross-keyframe interpolation remain to be tested in the app.


## 2026-11-22 — Ghost tracing preserves available reference anchor correspondence
- `AutoAnchors.inherit` no longer requires every anchor on the reference ghost to be free in the current cel before using the remaining free anchors. When the new stroke is offset from the ghost, those available anchors are still placed by their relative path positions and retain their original numbers/order.
- `Canvas.kt` tracks whether a stroke was actually traced from the ghost. Such strokes do not fall back to fresh automatic endpoint numbering when inheritance is partial or all reference anchors are already present in the current cel. This prevents a ghost with anchors 1 and 2 from producing an unrelated traced stroke with fresh anchors 3 and 4. Merge refresh continues to maintain structural outer endpoints on the complete merged stroke.
- No `.inb` format change. Files: `AutoAnchors.kt`, `Canvas.kt`, `WhatsNew.kt` (note 55), `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Validation: source-level assertions, diff review and ZIP integrity only. Not compiled or tested on a device.


## 2026-11-22 — Preserve ghost correspondence identities during merge refresh
- `AutoAnchors.refresh` now distinguishes reuse of an existing automatic anchor identity from allocation of a new anchor number. Existing anchors shared with neighbouring keyframes are prioritized when structural endpoints move, ahead of unrelated automatic anchors brought in by another merged stroke; they can be reassigned to the new outer endpoints even though their numbers also occur in adjacent keyframes.
- Numbers shared with neighbouring keyframes remain reserved for genuinely new anchors. This fixes the merge regression where ghost-traced endpoints 1/2 were rejected or displaced and replaced by fresh 3/4 after another stroke was merged. No `.inb` format or persistence change.
- Files: `app/src/main/java/com/exemple/inbetween/AutoAnchors.kt`, `app/src/main/java/com/exemple/inbetween/WhatsNew.kt`, `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Validation: focused source inspection and diff review; no Android SDK / Gradle build or tablet runtime test available.


## 2026-11-22 — Restore automatic curve-tip anchors with ghost correspondence
- Open vector strokes receive automatic anchors at both outer endpoints and an adaptive number of interior shape features (local turning / curvature peaks and S-curve inflections), with a hard ceiling of 24. The feature count varies with contour complexity; smooth arcs can receive a single midpoint anchor. The tip-sensitivity control sets the feature threshold.
- Structural endpoint anchors remain distinct from interior automatic curve-tip anchors. After merges, `AutoAnchors.refresh` relocates the structural endpoints to the outer edges of the complete merged stroke and recalculates curve-tip targets. Manual and inherited anchors are not regenerated or reordered.
- `AutoAnchors.inherit` continues to copy every available ghost anchor number. Interior ghost anchors, including curve-tip anchors, become fixed correspondence anchors (`auto=false`) so they survive later merge refreshes with their original numbers and order.
- No `.inb` format change. Files: `app/src/main/java/com/exemple/inbetween/AutoAnchors.kt`, `app/src/main/java/com/exemple/inbetween/WhatsNew.kt`, `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Validation: compared the target-detection logic with the original implementation, inspected merge refresh and ghost inheritance paths, and reviewed the source/documentation diff. No Android SDK / Gradle build or device runtime test was available.


## 2026-11-22 — Adaptive feature anchors for ghost interpolation
- Reworked `AutoAnchors.targets` to detect geometry features rather than enforce a fixed six-tip quota. It resamples by path distance, detects local turning / curvature peaks and sign-changing S-curve inflections, and spaces selected features relative to stroke length. The number of intermediate anchors adapts to detected shape complexity, with a hard safety ceiling of 24.
- The existing sensitivity control remains the feature threshold. During merge refresh, automatically detected features are suppressed near fixed manual or inherited correspondence anchors so the system does not crowd or duplicate ghost anchors. Structural endpoints and inherited anchor identities remain in their separate protected paths.
- No `.inb` format change. Files: `app/src/main/java/com/exemple/inbetween/AutoAnchors.kt`, `app/src/main/java/com/exemple/inbetween/WhatsNew.kt`, `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Validation: source review and focused geometry harness checks; no Android Gradle build or tablet test was performed.


## 2026-11-22 — Curve-aware fitting preserves ghost curve apexes
- Ghost-traced vector strokes use the same curve-aware `VectorSimplify.fit` algorithm as ordinary vector brush strokes, after ghost anchor inheritance.
- `VectorSimplify.fitAnchored` now performs one continuous fit over the complete open stroke while marking correspondence anchors, structural endpoints and merge endpoint aliases as non-removable samples. It no longer splits the stroke into independent fitting spans.
- Reason: splitting at every anchor made `smoothThrough` treat each anchor as an artificial open-span endpoint. That changed its Catmull–Rom tangent context and could make a detected curve apex render like a corner or shift the visible extreme away from the detected anchor. A global fit preserves neighbouring control-point context while retaining the exact anchor samples and order.
- The screen-zoom-aware tolerance and brush-width pressure weighting still follow the existing vector brush capture path. No `.inb` format change.
- Files: `app/src/main/java/com/exemple/inbetween/Vector.kt`, `WhatsNew.kt`, `PROJECT_MEMORY.md`, `CHANGELOG.md`. `Canvas.kt` call site unchanged.
- Validation: source inspection and focused Kotlin harness for protected-sample retention and redundant-point reduction; ZIP integrity and full diff review. Full Android Gradle build and tablet behavior remain unverified.


## 2026-11-22 — Non-destructive guide joints for vector interpolation
- `VectorGuideJoint(strokeId, u, x, y)` is stored in the starting keyframe's `InterpolationConfig.guideJoints`. `strokeId` identifies the matched generated stroke (the interpolation result retains the starting stroke id for paired lines); `u` is normalized arc-length progress; `x/y` are the guide target in document coordinates. These are interpolation constraints, not `VectorPoint.anchor` correspondence anchors.
- `VectorInterpolation.applyGuideJoints` applies each target as a local Gaussian displacement around its normalized arc position (`sigma = 0.10` of path length). The guide location is exact at its own `u`, influence fades smoothly along the rest of the curve, and unrelated stroke ids are untouched. Guides are applied after ordinary interpolation and are not written into either source drawing.
- `VectorInterpolation.interpolateConfigured` is the common guided path used by live interpolation, interpolation drag preview / commit, and bake. Three-frame interpolation uses the first selected frame's guides. The editor's `vecMode = 4` is Guide joints mode: tap the preview curve to add a joint, drag a joint, and use the widget-bar Delete action to remove the selected joint. `cut.snap` / `pushStruct` makes add, move and delete undoable.
- `.inb` V27 adds per-config guide count and records (`strokeId`, `u`, `x`, `y`) after the custom Bezier data. V27 is selected only if at least one guide exists; V25/V26 selection and parsing remain unchanged otherwise. V1–V26 reading is unchanged. `InterpolationConfig.equals/hashCode` includes guide records so `VectorLive` cache signatures rebuild when a guide moves.
- Files: `Vector.kt`, `Canvas.kt`, `Editor.kt`, `VectorUi.kt`, `Store.kt`, `WhatsNew.kt`, `CHANGELOG.md`.
- Validation: isolated Kotlin harnesses compiled the actual guide deformation and canvas hit-projection functions. They checked exact inserted guide samples, smooth local falloff, multiple joints, closed-path seam projection, unrelated-stroke isolation and local endpoint stability. No full Android Gradle build or device test was available (the ZIP has no wrapper and the environment has no system Gradle). Remaining device checks: S Pen drag feel, very tight / overlapping guides, old-file roundtrips, V27 roundtrip, clone-linked keyframes, and undo/redo.

## 2026-11-22 — Ghost curve anchor inheritance uses projected trace progress
- `AutoAnchors.inherit` classifies a trace against all anchored points on the reference ghost, not just the currently unblocked subset. This prevents a partial trace from being treated as a complete aligned trace after earlier traced pieces have claimed the anchors outside it.
- When the new stroke spatially follows the ghost (complete or partial overlap), automatic curve-feature correspondence uses monotonically ordered projection of each ghost feature onto the new stroke. The projected progress then selects the corresponding detected lobe apex on the new trace. This avoids assuming the artist's stroke has the same normalized path-length distribution as the ghost, which can shift intermediate anchors when a curve is stretched or compressed. A trace drawn elsewhere still uses relative path progress; manual anchors retain nearest-path projection.
- Existing anchor IDs, order, endpoint identities, curve-feature detection, curve-aware smoothing and the non-destructive Guide joints feature are unchanged. No `.inb` format change.
- Files: `app/src/main/java/com/exemple/inbetween/AutoAnchors.kt`, `app/src/main/java/com/exemple/inbetween/WhatsNew.kt`, `CHANGELOG.md`, `PROJECT_MEMORY.md`.
- Validation: compiled the actual `AutoAnchors.kt` with minimal model stubs and ran a focused Kotlin geometry harness for a partial trace with previously claimed anchors; verified remaining anchor order and projected positions; the same regression assertion fails against the pre-fix implementation (first inherited feature at 64.7 px instead of the correctly projected 55.7 px). Reviewed the complete source diff and ZIP integrity. No Android Gradle build or tablet runtime test has been performed.

## 2026-11-22 — Open lines: automatic anchors only on the end points (see CHANGELOG)
- `AutoAnchors.targets` returns only the two end points for open lines; closed lines still get detected features. This supersedes every earlier note above that describes automatic curve-tip / feature anchors on open lines: in-between anchors are now only inherited from a ghost (`AutoAnchors.inherit`, projected or proportional placement) or set by the user. Automatic in-between anchors stored in older files are dropped when the line is next refreshed. No `.inb` change.
- Unverified: not compiled, not run on a device.

## 2026-11-22 — Ghost tracing in pieces (see CHANGELOG)
- `AutoAnchors.inherit`, ghost-elsewhere case: a short piece (< 75 % of the free ghost) consumes free ghost anchors in order at absolute arc-length spacing from `startF` = max(arc of the last claimed anchor, `consumed`), where `consumed` = `AutoAnchors.tracedLength(current strokes carrying ghost numbers)` supplied by `Canvas.kt` `vecAnchorNew`; anchors beyond the piece stay free. Direction of a piece = ghost tangent test; direction of a full-length line = forward / reversed shape comparison (clear win only). Pieces are expected in ghost order. No `.inb` change.
- Unverified: not compiled, not run on a device.

## 2026-11-22 — Ghost mode inherits end anchors only (see CHANGELOG)
- `AutoAnchors.inherit` and `Canvas.kt` `vecAnchorNew` use only the first and last anchor of an open ghost line (`ghostEnds`); in-between ghost anchors are ignored (closed ghost lines keep theirs). This narrows the piece logic of the previous section: a piece consumes only the ghost's end anchors. No `.inb` change.
- Unverified: not compiled, not run on a device.

## 2026-11-22 — Ghost line with the selection tool and the framing inset (see CHANGELOG)
- `Canvas.kt`: `ghostLayer` also for `ed.tool == 2`. A top-left inset (non-interactive Canvas, zIndex 3) appears when the shown ghost line is partly or fully outside the canvas box; it fits the ghost's screen-space points (via `toScr`) into the window with anchors and the visible-area rectangle. No `.inb` change.
- Unverified: not compiled, not run on a device.

## 2026-11-22 — Guide joints warp (see CHANGELOG)
- `applyGuideJoints` (`Vector.kt`): the line is densified (max gap 1/150 of its length) and each joint's displacement is applied through an exact smooth offset field (quintic smoothstep between neighbouring joints, fade-out over `reach` = 0.25 of the line length otherwise) instead of summed Gaussians with normalisation. This supersedes any earlier note describing the Gaussian (sigma 0.10) falloff. No `.inb` change.
- Unverified: not compiled, not run on a device.

## 2026-11-22 — Interpolation drag bar and Displace (see CHANGELOG)
- Guide joints are part of the Interpolation drag bar (Joints chip, vecMode 4); no separate guide bar or toolstrip button. Drag bar chips: Fixed (`Editor.vecDragFixed`), Shift (`vecShiftOn`, `vecShiftX/Y`), Joints. `InbetweenPlace` is applied before `applyGuideJoints`. Selection tool: Displace chip (`vecDisplace`, `vecDisplaceJoints`, `vecDisplaceSelected`), `displaceSelection` / `displaceStroke`, shared field `guideOffset`. No `.inb` change.
- Unverified: not compiled, not run on a device.


## 2026-11-22 — AutoAnchors rewrite: ends + apex tips, ghost trace, dynamic merge (see CHANGELOG)
- `AutoAnchors.kt` was rewritten around one model. This SUPERSEDES every earlier AutoAnchors note above (ends-only open lines, `targets`, `tracedLength` / `consumed`, ghost "end anchors only", fixed inherited anchors, endpoint / tip identity pools).
- Roles: an open line has an END anchor on its first and last point (`auto` + `endpoint`) and a TIP anchor at the apex of every bend (`auto`); closed lines have tips only. Manual anchors (`auto = false`) are never touched and keep automatic tips away. Inherited ghost numbers are now automatic (dynamic), not fixed.
- Everything goes through `layout(stroke, Plan, sens, taken)`. A `Plan` = number for the first end, number for the last end, ordered numbered tip positions (0..1 progress), `fresh` (unmatched apexes get new numbers: true for new lines and merges, false for traces), optional `toPlanU` (pairs apexes by where they lie ON the ghost, for whole or partial traces). Apexes are detected on the DRAWN curve (`VectorTessellator.centerline`); an anchor goes on a point within 1 % of the length, otherwise a point is inserted exactly on the curve.
- Pairing: `matchOrdered` (equal counts pair in order; else ordered alignment of least distance, skip cost 0.15), `matchCyclic` for closed lines.
- Trace (`inherit`): both ghost end numbers always; direction = where the line lies along the ghost (`orientationOverGhost`, clear stretch only), else the ghost end its start is nearest to; in-between ghost anchors pair with the new line's apexes in order. If any ghost end number is already used in the cel (an earlier piece), the new piece gets nothing (Canvas `vecAnchorNew`).
- Merge / delete (`refresh`, now with `refs` = reference-keyframe lines from `referenceLines`): a line carrying a ghost's end number keeps following that ghost: end that started keeps its number and position, the other end takes the other ghost end number wherever the line now ends, apexes are detected again on the whole line and re-paired. Other lines keep their numbers (`selfPlan`: an end already holding a number keeps it, a number shared with a neighbour keyframe beats one that is not, tips pair in order). A line in `only` with no anchors at all gets a full set.
- `completeGhost` (Canvas, before a trace): a ghost with no anchors gets ends + tips; a ghost with automatic anchors only (older ends-only lines) is laid out again, keeping its numbers and gaining tips.
- `refreshFor(..., nextFirst)` gets `ed.vecGhostNext` from VectorUi. No `.inb` format change. The tip-sensitivity slider (`vecTipSens`) now also scales how gentle a bend may be (0 = sharp corners only).
- Unverified: not compiled (no Kotlin compiler in the sandbox), not run on a device. Check the next GitHub build log first.

## 2026-11-23 — Interpolation drag: Shift handles, Select, relative joints; Displace on the preview (see CHANGELOG)
- Preview placement is `InbetweenPlace(fixed, all: Aff, lines: Map<id, Aff>, lockWeight)` (session state in `Editor.vecPlaceAll` / `vecPlaceLines`, never saved). Order per line in `VectorInterpolation.finish`: blend, Fixed offset, guide joints, `all`, then the line's own `lines[id]` (`InbetweenPlace.total(id)`). Guide joints (`InterpolationConfig.guideJoints`, `.inb` V27) are stored in the space BEFORE the manual transform, so the preview can be moved / scaled / rotated without warping. Canvas code that turns a touch into a joint must use `place.total(id).inverse()` (`vecJointInv`), and code that draws a joint must map it through `total(id)`. This SUPERSEDES the earlier note that joints live in the placed space.
- Interpolation drag bar: Fixed, Select (`Editor.vecPreSelOn`, picked preview line ids in `vecPreSel`, gesture kind 29), Shift (`vecShiftOn`, handles via `Gizmo.kt`, gesture kind 27), Reset chip, Joints (vecMode 4). Select and Shift are mutually exclusive. Shift / Select act on the picked lines when there are any, else on the whole preview. Gesture code reads the drawn preview through `vecPreviewRef` (set while composing) because the preview value is declared after the gesture functions.
- Joint warp: `warpStroke(stroke, joints): Warped` (stroke + arc position of every point on the unwarped line). Open lines are thinned afterwards with `VectorSimplify.fitIndices` (tolerance `WARP_FIT_EPS` = 0.5 px; joint samples, anchors, ends and hidden points protected); closed lines are not thinned. `displaceSelectionWarped` / `displaceStrokeWarped` give Displace the same arcs; `Canvas.kt` hit-tests the warped preview (`vecDisplaceRef`) for new Displace joints once a joint exists.
- Unverified: not compiled, not run on a device.
- Smooth slider (interpolation drag bar, 2026-11-23): `InbetweenPlace.smoothAll` / `smoothLines` drive `relaxStroke` (point-preserving Taubin smoothing) inside `VectorInterpolation.finish`, after Fixed and before the guide joints. Session state `Editor.vecSmoothAll` / `vecSmoothLines`, applied when the in-between is created. Not the same as `VectorSmooth.refine`, which adds points.
- Guide joints (2026-11-23, supersedes the earlier "joints live in the space before the manual transform" note for NEW joints): `VectorGuideJoint.rel = true` joints store an OFFSET from the unmoved interpolated line at arc position `u` (not a canvas position), so they follow the line when the position T, Fixed, smoothness or the manual transform change; absolute joints (V27 files, Displace) are unchanged. `.inb` is V28 whenever a joint exists (adds the `rel` byte per joint); V27 is still read. Interpolation position can be per line: `InbetweenPlace.tLines` / `Editor.vecDragTLines` (picked preview lines), everything else follows `vecDragT`.

## 2026-11-24 — Freer joints, second tap deletes, magnet in Interpolation drag (see CHANGELOG)
- `guideOffset(js, closed, p, total)` (Vector.kt) now uses a per-joint reach `guideReach` (2.5 x pull / line length, 3 %..25 %) with a continuous cross-fade between the smoothstep blend and the per-joint falloffs; this SUPERSEDES the fixed `reach = 0.25` described in the 2026-11-22 "Guide joints warp" note. Used by `warpStroke` and `displaceStrokeWarped`. No `.inb` change.
- Interpolation drag bar: rotation magnet (`MagnetBtn`) while Shift is on. Lock weight (`Editor.vecLockWeight`, session) has a button in the Selection tool bar AND in the Interpolation drag bar (feeds `InbetweenPlace.lockWeight`). Joint gestures 26 (Interpolation drag) and 28 (Displace): pen down on the already selected joint + lift within the tap slop deletes it (`vecJointTapDel`, `vecDispTapDel`; tap slop `JOINT_TAP_SLOP_PX` = 12 screen px via `jointDragNow`, not the general `TAP_SLOP_PX`). Delete buttons remove all joints of the picked / selected lines.
- Unverified: not compiled, not run on a device.

## 2026-11-25 — Cut resize, self-merge ends, dragged in-betweens
- Cut settings: `CutDraft.ox / oy` = left / top edge pull; `apply()` -> `stretchCutContent` (Stretch) or `shiftCutContent` (`CutStretch.kt`), then `Cut.clearHistory()`. Both need the OLD Cut size and run before it is replaced. Right / bottom-only resizes touch no content.
- Self-merge keeps both end points (`VectorMerge.closeOntoOwnStart`). `AutoAnchors.seamEnds` = closed line with end anchors on its first and last point; the anchor code handles it as an open line and re-closes it. Old collapsed rings still use the ring plans.
- `nameAsInbetween` (`Editor.kt`) names in-betweens (3a, 3b); used by the interpolation drag and "Set inbetweens".

## 2026-11-26 — Ghost anchor matching by position and bend; anchor numbers up to 999 (see CHANGELOG)
- Trace pairing (`AutoAnchors.kt`): for an open line traced over an open ghost, `ghostPlan` sets `Plan.smart` and `Plan.freshTips`. `layout` then pairs detected apexes with the ghost's in-between anchors with `matchDescs` (ordered alignment; cost = position as progress and as distance from the nearest end, plus bend side and sharpness from `bendAt`; opposite bend sides are never paired; pair limit 0.45, skip cost 0.25). A ghost number with no acceptable apex is dropped; an apex with no ghost partner gets a new number (never one of the ghost plan's numbers). Ends are numbered as before. Closed lines, `selfPlan` (new lines, merge / delete refresh without a ghost) and `matchCyclic` still use `matchOrdered` / the old rules. This supersedes the 2026-11-22 notes that say apexes with no ghost number get nothing on a trace.
- `ANCHOR_MAX` = 999. Sparse anchor values in the kind-5 `Ink.m`: 0..99 as before (+128 = hidden), 100..999 as 1000 + number (hidden 3000 + number) via `encodeAnchorRank` / `decodeAnchorRank`; endpoint alias values are plain numbers. `Store.kt` writes **V29** only when a value is above 255 (the value is then a variable-length number instead of one byte); V29 has the V28 layout (guide counts and the Uniform flags block always present). The writer is otherwise V25 / V26 / V28 as before; the reader handles V1-V29. Older builds cannot open V29 files and misread numbers above 99.
- Correction of older text: §2.1 / §5 above still say "writer V22 / V23"; the code writes V25 (plain), V26 (Uniform timing), V28 (guide joints) or V29 (wide anchors) and reads V1-V29.
- Unverified: not compiled, not run on a device.

## 2026-11-26 (3) — 5×5 pen calibration (see CHANGELOG)
- `PenCalibration.kt`: guided 25-target S Pen calibration records a 5×5 normalized screen-space displacement mesh. Runtime correction uses smooth bicubic interpolation between nodes and is applied to a copied `MotionEvent` using `setLocation`, preserving the Android-owned original event and all pressure / tilt / history data. `Canvas.kt` applies it at the stylus / eraser interop boundary, before hover, drawing, vector, transform and editing handlers. Calibration is independent of Cut / `.inb` files. `Settings.kt` persists the enabled flag and mesh arrays in `settings.json`; Settings provides calibrate, enable / disable, recalibrate and reset.
- Current limitation: the mesh is a first-pass interpolation of measured target errors, not a fitted least-squares affine model plus residual field. Validate target positioning and correction quality on the actual tablet, including edges, rotated screen orientation and hover-to-contact.

## 2026-11-26 (2) — Settings (see CHANGELOG)
- `AppSettings` (`Settings.kt`) holds every user option as Compose state and saves `settings.json` (files dir, temp file + rename); `Editor.load` loads it once. Defaults ARE the previous behaviour, so never change a default without a migration decision. To add an option: property + JSON key + `resetAll` in `AppSettings`, a row in `SettingsUi.kt`, and a plain property read where the behaviour happens (no plumbing through `Editor`).
- Handedness: `AppSettings.leftHanded` is read directly by the overlay placements (`MainActivity.kt` editor `Row` and overlays, `ViewPopups` / `CameraOverlays` in `Panels.kt`, `VectorInkBar` / `ClipboardBar` in `Canvas.kt`, the side columns in `VectorWidgetBar`). `Modifier.toolSidePadding(w)` is the padding that clears the tool panel on its current side. Any NEW hand-placed overlay must pick its side from `leftHanded` (and a NEW element on the tool panel's side must use `toolSidePadding`), or it will land under the panel when mirrored. The timeline, top bar and centre-aligned bars are not mirrored.
- Gesture / timing / cue options are read in the finger handler (`CanvasInput.kt`), the draw pass (`CanvasDraw.kt`) and in the timeline hold / marquee code of `Panels.kt` (`AppSettings.celHoldMs`, `doubleTouchMs`, `tapSlopPx`, `twoFingerTap`, `threeFingerScrub`, `pinchReset`, `onePan`, `cueTouchRings`, `cueEdgeGlow`, `cueNewFramePull`, `cueHoverCursor`). `CEL_HOLD_MS`, `MULTI_GAP_MS` and `TAP_SLOP_PX` remain as the defaults.
- Startup: `App` opens `AppSettings.lastCutId` once per process when `openLastCut` is on (`Editor.autoOpenDone`; skipped after an incomplete previous launch or with recovery pending). `confirmDestructive` (default off) guards Cut deletion (`Editor.pendingDelete`, dialog in `MenuScreen`) and a history-clearing Cut resize (`CutSettingsPanel`).
- Not built yet: pen-button mapping, pen-vs-finger drawing choice, UI scale, toolbar customisation, tooltips switch, light / dark theme, haptics, number-entry choice, timeline-selection default, auto-hide panels, presets, settings export / import.
- Unverified: not compiled, not run on a device.


## 2026-11-26 — Pen calibration target UI refinement
- `PenCalibrationDialog` now draws a fine crosshair (14 dp arms, 1 dp stroke, 1.25 dp centre dot) in a 28 dp stylus hit area. The recorded target coordinate is the centre of that hit area, not the visible line edge.
- Cancel is in the top-right header. The calibration grid begins 84 dp below the dialog top, keeping the first row clear of the header controls; the last row remains 40 dp above the bottom. Horizontal margins are at least 36 dp or 6% of the dialog width.
- No change to calibration math, raw `MotionEvent` capture, settings persistence or `.inb` format.
- AI model: GPT-6. Files changed: `PenCalibration.kt`, `WhatsNew.kt` (note 92), `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Validation: source review and geometry/bounds inspection only; no Android Gradle build or tablet test performed.


## 2026-11-26 — Pen calibration target coordinate-space alignment
- `PenCalibrationDialog` now records each target centre with Compose `positionOnScreen()` directly, matching the physical screen coordinate space used by S Pen `MotionEvent.rawX/rawY`. Removed the manual `positionInWindow()` plus `rootView.getLocationOnScreen()` conversion, which could introduce a window-origin / inset displacement on tablet dialogs.
- Calibration mesh math, target layout, capture order, settings persistence and `.inb` format are unchanged.
- AI model: GPT-6. Files changed: `PenCalibration.kt`, `WhatsNew.kt` (note 93), `PROJECT_MEMORY.md`, `CHANGELOG.md`.
- Validation: inspected Compose target-coordinate and Android raw-event coordinate paths; source diff and ZIP integrity checked. No Android Gradle build or tablet runtime test performed.
- Follow-up: repeat all 25 targets on the tablet and verify the corrected crosshair intersection against straight-edge and centre-screen test strokes.

## 2026-11-26 — Interpolation drag references, points view, vector timeline curves, calibration affine fit
- Pen calibration: error field = least-squares affine part (`affX/affY`, functions of the RAW normalized position) + residual 5×5 mesh on the target grid, looked up at the affine-corrected position. Persisted as `penCalibrationAffineX/Y` (missing = 0, old files behave as before).
- Interpolation "on" for a keyframe = `Cel.interpolationOn()` (`vecCfg != null && mode != NONE`); Off = `vecInterpolationOff` (clears `vecCfg`, or keeps guide joints as a Hold config). `vecInterpTargets` = selected keyframes, else all after Select all (`cut.selAll`), else the span at the playhead. The dialog Apply keeps each key's own guide joints.
- Interpolation drag / Selection preview (`vecMode == 3`): `gpuPlan` returns -1; Canvas draws the preview in natural colour, the previous / next keyframes (the picked reference frames, see below) as red / green onion references, hides the layer's own picture, and the Selection tool shows no current-frame points. Reference frames: the selected frames OTHER than the current one (`vecRefSelected`; the current frame needs no selection); `vecDragRefs` resolves them: two picked = both ends, one picked = that end plus the nearest keyframe on the other side of the current frame, result lands in the current frame (`interpolateIntoFrame`); more than two = invalid; none = classic previous + current keyframe (creates a frame). `LineGhost.reference(..., ed)` uses the same picks (two: first = previous ghost, last = next ghost; one: ghost on its own side only).
- `Editor.vecPointView` (0 all, 1 anchors only, 2 none) is session-only.
- Vector layers with `hasInterpolation()` get the expand arrow (reuses `Layer.expanded`) and `VectorCurveEditor` (`VectorCurveView.kt`).
- AI model: Claude. Not compiled or device-tested; see CHANGELOG (6).

## 2026-11-27 — Unmerged-lines shimmer on the Brush tool
- `vecGaps` (Canvas.kt) is computed for the Selection tool (as before) and for the Brush tool on a visible vector layer (`vecGapBrush`, strokes from `vecScope(cut, ed.refAll)`). Its `remember` keys must include the screen zoom and `cut.edits` / `tick`; the reach is `ed.vecMergeRadius / zoom` screen-to-document. `VectorGaps.find` works on the drawn curve (`VectorTessellator.centerline`), not the control polygon; the "merged" tests still use control points. Not compiled or run.

## 2026-11-27 (2) — Selection merge / delete and the ghost
- `AutoAnchors.refreshFor(layer, cel, strokes, sens, nextFirst, ed)` is the selection-bar counterpart of `Canvas.kt` `vecRefreshAnchors`: same changed-lines-only ids, `ensureEnds`, and `referenceLines(..., ed)` (picked reference frames). Keep the two in step. `ghostData` (Canvas.kt) must be keyed on the current cel object / `vecRev` / stroke count, because edits made outside `DrawingCanvas` (the selection bar) do not bump `tick`. Not compiled or run.

## 2026-11-27 (3) — Reshape tool
- Tool id 6 = Reshape (tool column, fullscreen wheel with seven slots). Sub-tool `Editor.reshapeMode` (0 Shift default, 1 Smoothen, 2 Distort); size = `vecBrushRadius` (document px), strength = `vecBrushStrength`; both set in the tool's options panel (`OptionsPanel` branch 6). It runs the vector point-brush session (`Canvas.kt` `vecBrushDown` / `vecBrushStep` / `vecBrushUp`, pen kind 24, `VectorBrush.apply(mode = reshapeMode + 1)`); this SUPERSEDES the older notes about `Editor.vecBrush` and the brush buttons on the Selection tool's vector bar. Vector layers only: on a drawing layer the tool shows a message. Not compiled or run.

## 2026-11-27 (4) — Ghost claim and Unclaim (see CHANGELOG)
- A ghost line is "claimed" (yellow-orange) purely by number equality: any anchor / alias in the current keyframe equal to one of the ghost's end numbers (`LineGhost.isClaimed`, `claimNumbers`); `vecAnchorNew` applies the same rule. Fresh numbering must therefore avoid the numbers of every frame the ghost can come from: `AutoAnchors.neighbourNumbers(layer, idx, ed)` includes the picked reference frames. Any new numbering path must pass `ed`.
- `LineGhost.unclaim(ed, cut, layer)` renumbers the colliding points of the current keyframe (one undo step); button in the ghost controls of `VectorWidgetBar`. Open question: the claim test still counts interior tips and hidden points of current lines. Not compiled or run.

## 2026-11-27 (5) — Selection merge keeps the longest line's end numbers (see CHANGELOG)
- Selection merge only (`mergePoints` -> `join(byLength = true)`, `refreshFor` -> `refresh(longest = true)`); the pen merge is unchanged. `VectorMerge.mid` puts the longer line's numbers first at a join. `AutoAnchors.selfPlan` gives the numbers bounding the longest piece (`piecesOf`) to the ends of the merged line; `ghostFor` prefers the ghost line matched by the longest piece. Join points are recognised by `endpointAliases`, which exist only until the next refresh. Not compiled or run.

## 2026-11-27 (7) — Live points, New frame, Select ghost line, timeline pinch, Pin Warp fitting, pinch reset (see CHANGELOG)
- Every live vector edit goes through `vecApplyAll`, which bumps `tick` so the point overlay follows; `vecThrottled` flushes a skipped edit after 16 ms. `Editor.addFrame` inserts after the playhead (splitting a hold, rest = linked clone). `LineGhost.pick` + `ed.vecGhostPick` = Select ghost line. Timeline pinch: `pendingScroll` + `pxForScale`. `vecDeform` thins whole lines, closed too, live and on Apply. Vector line behavior rules are in `AI_WORKING_AGREEMENT.md` section 4. Not compiled or run.

## 2026-11-27 (6) — Selection tool Cut, beside-bar, see CHANGELOG
- `ed.vecSelCut` (Selection bar scissors) makes a pen stroke cut lines through the shared `vecCutUp`, which now gives new end anchors to the cut ends only (`AutoAnchors.ensureEnds` on the changed lines). With the interpolation preview up and the Selection tool picked, `VectorWidgetBar` shows the selection bar and the drag controls (`InterpDragContent`) side by side. No blue centreline with the Selection tool. Not compiled or run.

## 2026-11-27 (8) — Merge on the drawn curve, Merge with Points off, ghost reclaim after erase (see CHANGELOG)
- Body tests for Merge (`attach` T junction, `snapTarget`, `mergePoints`) use `VectorMerge.onBody` (distance to the DRAWN curve via `VectorTessellator.curveAt`, not to the control polygon; `BodyHit.at` >= 0 = the touch is on an existing control point, nothing is inserted; the ends of an open line are never a body hit). Any NEW body / snap test must use it: lines have few points, so their polygon is far from what is drawn. Crossings in `attach` still use the polygons.
- The Selection bar Merge button (`mergePoints`) is shown with Points on and off.
- `AutoAnchors.reclaimFreed(before, after, refs, sens)` runs at the end of `refreshFor` and `Canvas.kt` `vecRefreshAnchors`: a ghost line freed by an erase / delete is inherited (`inherit`) by the nearest line that follows no ghost line. Keep the two call sites in step. Not compiled or run.
- Pen Merge T junction (`VectorMerge.attach`): an end drawn onto the body of a line snaps onto it and the line gets the same vertex; the other line is never cut (a split-and-join version was tried and backed out).
- Branches: `VectorPoint.junction` links points of different lines (same number = one junction); stored as `JUNCTION_OFFSET + point index, number` in the Ink metadata (no format version bump); helpers in `VectorJunctions` (`groups`, `partners`, `newId`, `normalize`). Merge (pen `attach`, selection `mergePoints`) creates the link on an end that lands on the body of another line; the target is never cut and gets no copied number. Junction points are protected from thinning. A cyan ring marks them. Next: move together, select together, join after erasing between junctions, interpolation. Not compiled or run.
- Junction behaviour: `VectorJunctions.follow` (moved junction points drag partners; used by `Canvas.vecApplyAll`), `Canvas.vecJunctionKeys` (tap selects the partners), `VectorMerge.joinLinkedEnds` (two linked ENDS become one line; run at the start of `vecRefreshAnchors` / `AutoAnchors.refreshFor`). Still open: interpolation of junction points, tools that bypass `vecApplyAll`, numbers at the new joint. Not compiled or run.
- Linked lines: `VectorJunctions.expandSelection` / `Canvas.vecExpandLinked` (called by `vecSelect`) select the whole tree when one line is wholly selected. `joinLinkedEnds` makes the joint a plain in-between point with one number and does NOT pass end identities to the outer ends (pairing in interpolation is by shared numbers, one to one). Not compiled or run.

## 2026-11-27 (12) — Build fix (see CHANGELOG)
- (Obsolete since 2026-11-29 (18).) The `vec*` helpers (`vecSelect`, `vecExpandLinked`, ...) used to be LOCAL functions of `DrawingCanvas` that had to be declared above their callers. They are now `CanvasCtx` extension functions in the `CanvasVector*.kt` / `CanvasTools.kt` files, where the order does not matter.

## 2026-11-28 — Shape flip bar, switchable bars, finer vector eraser (see CHANGELOG)
- `VectorWidgetBar`: with the interpolation preview up (`ed.vecMode == 3`) the selection bar and the drag bar are both shown for the Selection tool AND the drag tool; `BarSwitch` outlines the active one (`ed.tool == 2` selection, `0` drag), dims the other and flips on a tap. In the drag tool `pointBar` is therefore true too (`pointBar = selActive || bothBars`); keep that in mind when adding conditions on `pointBar` / `prevBar`. The Displace buttons are removed from the UI; the Displace code (`ed.vecDisplace*`, `displaceSelection`) is now unreachable and can be deleted in a separate step.
- Shape flip (`VectorShapes.kt` `VectorShapeFlip`, `VectorShapeBar` in `VectorUi.kt`, preview `vecShapeShow` in `Canvas.kt`, state `Editor.vecShapeCel`): selected lines with end anchors take the shapes of the lines with the same end anchor numbers in another keyframe of the layer, placed with one translation + uniform scale for the group (same bounding-box centre and diagonal as the current selected lines). Applied through `replaceVectorCel` (one undo step); junction numbers of the borrowed points are cleared. Not compiled or run.
- Vector eraser: `vecEraseUp` uses a radius floor of 1.5 screen px and samples the whole pen path (history samples included) every 0.3 radius; `VectorEraser` is unchanged. Not compiled or run.

## 2026-11-28 (2) — Drag bar switch fix, Reshape / Ghost icons, two-pane Settings (see CHANGELOG)
- `Editor.tool`'s setter sets `vecMode = 0` when the Brush tool (0) is chosen from another tool. Any code that moves from the Selection tool back to the drag tool while the interpolation preview is up (`BarSwitch` in `VectorWidgetBar`) must set `ed.vecMode = 3` again after `ed.tool = 0`.
- `AppIcons.kt` holds custom flat `ImageVector` icons in the Material glyph style (`ReshapeIcon`, `GhostFadeIcon`); new tool / button icons that no Material icon fits go there (24 x 24 viewport, one colour, round 2-unit strokes, tint applied by `Icon`).
- `SettingsDialog` (`SettingsUi.kt`) is an 80% x 80% two-pane window: categories in `SETTINGS_PAGES`, one private `@Composable` page function per category. To add an option, put its row in the matching page function (or add a category: entry in `SETTINGS_PAGES` plus a branch in the `when (page)`). Not compiled or run.

## 2026-11-28 (3) — Interpolation drag Smooth (see CHANGELOG)
- `relaxStroke` (`Vector.kt`) = densify along the drawn curve (`VectorTessellator.curveAt`), relax (`round(128 * amount^2)` neighbour-average passes, ends / hidden / endpoint / alias / junction points fixed, numbered anchors free but protected from dropping), fit back with `VectorSimplify.fitIndices` (`WARP_FIT_EPS`). This SUPERSEDES the 2026-11-23 note that calls it "point-preserving Taubin smoothing" and the older "points are not added" text: points ARE added where the smoothed line bends. Closed lines are fitted as a ring. Not compiled or run.
- 2026-11-28 (4): `relaxStroke` pins sharp turns (turn above `SMOOTH_CORNER_RAD` within +-k dense samples, k = 1.5 % of the points) so only curves are smoothed; see CHANGELOG. Not compiled or run.

## 2026-11-28 (5) — Interpolation drag Sharp turns slider (see CHANGELOG)
- `relaxStroke(s, amount, cornerRad = SMOOTH_CORNER_RAD)`: `cornerRad` (radians, 0.35..pi) is the turn above which a sample is pinned as a corner; pi means no corners. It travels as `InbetweenPlace.cornerRad` (set from `Editor.vecSmoothCorner` in `Editor.inbetweenPlace()`). Any new code that rebuilds an `InbetweenPlace` from another one (as the two copies in `Canvas.kt` do) must pass `cornerRad` on, or the preview silently falls back to the default. The value is session state, reset by `resetPlace()`, shared by all lines of the preview, and part of `vecPreviewKeys`. Not compiled or run.

## 2026-11-28 (6) — Bezier handle count, icon-only tool sub-options (see CHANGELOG)
- Line tool Bezier curve: `Editor.bezHandles` (2 default, 1) sets `Bez.one`; `Bez.points()` is the one place that turns a `Bez` into points (cubic, or the quadratic with control point c1). Use it instead of calling `bezierPts` with c1 / c2 directly. Session state.
- Sub-options of the tool panels (`OptionsPanel`) are icon-only: add new ones with `OptIcon(icon, on, tip) { }` / `OptBox` inside an `OptRow` (`Panels.kt`); put new icons in `AppIcons.kt` (`Opt...Icon`, same style as `ReshapeIcon`). The name goes in `tip` (hover tip and accessibility label); there is no visible text label. Not compiled or run.

## 2026-11-28 (7) — Line filtering window (see CHANGELOG)
- SUPERSEDES the 2026-11-18 (6) "Wobble bar" and the Line weight bar entries as separate windows: both are one window, `VectorInkBar` (timeline button "Line filtering"), driven by `InkParams` (weight, wobble, end variation, seed, texture, anti-aliasing). `VectorWobbleBar`, `Editor.vecWobbleOpen` and `setVectorWobble` no longer exist. Wobble is still `VectorStroke.wobble / wobbleScale / wobbleSeed` and is applied only in `VectorTessellator.ribbon`.
- `VectorStroke.endVar` (0..0.5) / `endSeed` (data text positions 30, 31, no `.inb` version bump; older builds ignore them): `VectorTessellator.endVaryDense` shortens or extends each end of an open line by a random share of its length, only when the outline is drawn; `bounds` adds `endVar` x control-polygon length. Not carried by interpolation (`styleFrom` does not copy it, like wobble).
- Random seeds are derived from `InkParams.seed` + `inkSalt(keyframe index, line index)`, so the live preview (`VectorInkPreview`) and `setVectorInk` agree. A new feature that edits lines through `InkParams` must pass the same salt in both places.
- Texture of vector lines: `texId` / `texImg` / `texAmt` / `texScale` / `texInvert` on `VectorStroke` (stored since the brush look was added); `TextureChoice` (`Panels.kt`) is the shared picker + sliders. Not compiled or run.

## 2026-11-28 (8) — Ghost tracing: relative placement, arrows, end points only (see CHANGELOG)
- SUPERSEDES the 2026-11-26 note on trace pairing (`matchDescs`, `Plan.smart`, `freshTips`) for an OPEN line over an OPEN ghost: `ghostPlan` now returns `Plan(place = true, over = ...)` and `layout` places each ghost in-between tip as a NEW anchor on the drawn curve by relative position (same share of the line's length; over the ghost: the ghost tip's position projected onto the line, dropped when off the piece). No apex search, no fresh numbers for apexes on a trace. `PlanTip` carries the ghost tip position (`x`, `y`). Closed lines, ring / open mismatch plans, `selfPlan` and `refresh` of lines without a ghost still use detected apexes. `matchDescs` / `bendAt` / `pairCost` remain, used only when a plan sets `smart` (none does now).
- Ghost view: hidden while `ed.vecMode` is 3 or 4 (`ghostLayer` in `Canvas.kt`); the shimmering ghost line has direction arrows (`LineGhost.arrowMarks`, `runsForward`) on the canvas and in the inset, and only its end points are marked (`LineGhost.showsAnchor`; closed ghost lines show all anchors). Not compiled or run.

## 2026-11-28 (9) — Apex balance, Reshape on the preview, Move / Add / Delete anchor (see CHANGELOG)
- Trace placement (open over open ghost) is now a balance: relative position pulled halfway to a close detected apex (`APEX_WINDOW` 0.12, `APEX_PULL` 0.5, bend side must agree). Supersedes the "no apex search" line of entry (8).
- Reshape (tool 6) works on the interpolation preview (`vecMode == 3`): pen kind 30, result kept as a `PreviewWarp` offsets step (`lineOffsetsBetween`); both bars show dimmed with Reshape, a tap goes back to Selection or Interpolation drag.
- Move anchor (`ed.vecAnchorMove`, pen kind 31, `LineGhost.moveAnchor`): slides an anchor along its line without warping it; end anchors stay. The Anchor button only adds; Delete anchor button uses `clearAnchors`. The number dialog (`VectorAnchorDialog`) is no longer reachable from the bar. Not compiled or run.

## 2026-11-29 (10) — Keyframes, Color + palettes, tool shortcut cycling, minimal timeline (see CHANGELOG)
- In-between frame naming is gone: `Cel.key` (keyframe flag, purple on the timeline, stored as "k" in the old label slot of the cel, no format version change) replaces `Cel.inbetweenName`. Frame labels are drawing numbers. Keys: Previous / Next drawing (ids prevKeyframe / nextKeyframe), Previous / Next keyframe = marked keyframes (prevMarkedKeyframe / nextMarkedKeyframe, `flipMarkedKeyframe`).
- Anchor colors: six-stop spectrum, by rank among the line's numbers (`AnchorRanks`). The ghost line shows all its anchors with big outlined numbers; other ghost lines have no marks.
- Color + palettes are one dialog (`ColorDialog` + `PaletteSection`). Minimal timeline (fullscreen top row = mode 1, current-layer timeline = mode 2): lip toggle at the bottom centre, ripple / zoom-to-brackets row also in mode 2, Reshape size + strength sliders in mode 1, tappable numbers open `NumberPadDialog`, `ed.miniTlH` is the top inset the canvas widgets clear.
- A tool shortcut pressed again flips the sub-tool (`pickTool` in `Keys.kt`) and shows `ToolHint` at the top centre. Reshape has its own shortcut (R). Not compiled or run.

## 2026-11-29 (11) — More settings (see CHANGELOG)
- New `AppSettings` keys: `penButton`, `palmReject`, `haptics`, `tooltips`, `recoveryOn`, `recoveryIdleTenths`, `recoveryForceSec`, `uiScalePct`, `hiddenTools`, `defTimelineSelect`, `defRipple`, `defMergeRadius`, `defTipSens`, `tileBudgetMb`. Defaults equal the previous behaviour. Settings pages added: Defaults, Performance, Backup.
- Pen side button and palm rejection live in the `pointerInteropFilter` / finger handler of `Canvas.kt`; `PenState`-based drawing is untouched. `AppHaptics.tick(view)` is the one haptics entry point.
- `uiScalePct` overrides `LocalDensity` at the root; the canvas works in pixels, but check hit-test sizes given in dp if scale problems are reported.
- Settings backup file: JSON with `format = inbetween-settings`, including calibration and the `keybinds` object. `lastCutId` is never imported.
- The `Not built yet` list in the 2026-11-26 (2) entry is now: finger drawing, pen-button pan, light / dark theme, auto-hide panels, presets, number-entry choice. Not compiled or run.

## 2026-11-29 (12) — Keyboard page inline (see CHANGELOG)
- `KeyboardShortcutsDialog` no longer exists; `KeyboardShortcutsPanel(filesDir)` in `Keys.kt` is rendered by the Settings Keyboard page and saves each edit immediately. Not compiled or run.


## 2026-11-29 — Large-brush live rendering optimization (see CHANGELOG)
- The 2026-11-29 profiler v2 drawing-only session on SM-P610 / Android 13 recorded 908 UI frames over 28 s, average 29.75 ms and 89.76% over the 16.67 ms budget. The main thread's average draw time was 1.31 ms and layout/measure 0.08 ms, so Compose layout is not the first target. The `stroke-stamp` worker averaged 39.16% of one core; `RenderThread` averaged 24.23%. GPU time averaged 10.79 ms (p95 15.51 ms).
- Source inspection found two concrete avoidable costs: `Session.stampLater` submitted one Executor Runnable per input sample; `GlLayerRenderer.ensure` deleted and re-uploaded every GPU texture whenever the cel-wide `TileSet.version` changed, even though a live dab touched only one or a few 512 px tiles.
- `Session` now batches queued samples into one drain task (up to 96 samples per batch) while preserving exact sample order and keeping `finish` / `release` barriers on the same single worker. `PathStamper` records per-stroke sample / dab counts, approximate stamp footprint, scratch pixels and segment processing time as a profiler event.
- `Tile` has a per-pixel-content version. Live `TileSink` writes update only the affected tile version; `TileSet.touch()` still invalidates every tile for full-set operations such as rebuild / restore. `GlLayerRenderer.ensure` keeps unchanged texture IDs and uses `GLUtils.texSubImage2D` for changed tile bitmaps, creates textures only for new tiles, and deletes textures for removed tiles. The capped-stroke composite similarly marks only destination tiles it writes. `.inb` format and final brush sampling / dab geometry are unchanged.
- This is a targeted first pass: it does not yet introduce a lower-quality live preview or adaptive brush sampling. The profiler data did not isolate the cost of individual brush shapes or textures; new per-stroke events should help correlate dab density and scratch-bitmap area with the next recording.
- Validation in this environment: source inspection, targeted call-site searches, Kotlin delimiter checks, diff review and ZIP integrity only. No Android SDK / Gradle wrapper is available; NOT compiled and NOT tested on device.
- Tablet follow-up: compare same large brush / same stroke length before and after; check visual continuity while drawing, texture / pressure / tilt / wet mix, capped opacity, selection-clipped strokes, eraser, undo / redo, and first redraw after pen-up. Capture a new profiler v2 drawing-only report; compare `stroke-stamp`, `RenderThread`, GPU p95 and the new `stroke/stamp-summary` events.

## 2026-11-29 (17) — Code health cleanup and documentation refresh (see CHANGELOG)
- Deleted code that no source file referenced: `GlVideoSurface.kt` (`GlVideoSurfaceView`), `RulerNum` (Panels), `VectorInterpolation.pairSame` / `interpolateSelected`, `displaceStroke`, `vecSelectedLineIds` (Vector.kt), `vecPlaceDown` with its helpers `vecPreTargets` / `vecPreBox` (Canvas.kt), `distanceToAxis` / `projectToGuide` / `setFov` (Camera.kt), `resetSettings` / `resetReferencePoses` (Editor.kt), `binCount` (PerformanceMetrics.kt). `vecPlaceDown` was never called: pen kind 27 was only set by it, so `vecPlaceMove`, the `27 ->` branch in `penMove` and the six `vecPl*` state variables were unreachable and are removed too. Consequence to know about: `Editor.vecPlaceAll` / `vecPlaceLines` are now only ever reset to identity / emptied (they were never given another value before either); their readers in `Editor.inbetweenPlace`, `VectorUi.kt` and the preview cache key are vestigial and can be removed in a later, separate change.
- `CutBrowser.kt` no longer imports Material's `AlertDialog`, so its rename dialog uses the immersive `AlertDialog` of `ImmersiveDialog.kt` like every other dialog (the explicit import would win and bring the system bars back).
- Still unreferenced and left in place on purpose: the properties `Editor.shakeSel` / `shakeLen` / `shakeAxis` (legacy playhead shake) and the constants `ANCHOR_COLORS` / `ANCHOR_NAMES` (Vector.kt).
- README refreshed: media layers are implemented (no longer "planned"), vector layers, Settings and the `.inb` V30 reader are described, and the profiler section moved above Project files.
- Largest remaining health item: `DrawingCanvas` in `Canvas.kt` is a single composable of roughly 3,000 lines (split on 2026-11-29 (18), see below). There are no automated tests. Not compiled or run.

## 2026-11-29 (18) — DrawingCanvas split into a state holder and extension files (see CHANGELOG)
- Why: `DrawingCanvas` was one composable of about 3,000 lines with about 100 `remember`ed values and 97 local functions (hence the old "declare a helper above its caller" build errors) and its local helpers were rebuilt on every recomposition.
- Now: `Canvas.kt` (about 310 lines) holds only the composition. All gesture / editing state lives in `CanvasCtx` (`remember(ed) { CanvasCtx(ed, cut) }`, `cv.cut = cut` every composition) and the 97 former local functions are `internal fun CanvasCtx.name(...)` in `CanvasView` / `CanvasTools` / `CanvasVectorDraw` / `CanvasVectorSelect` / `CanvasPen`. The Box content is split into `CanvasInput.kt` (three `Modifier.canvas...Input(cv)`), `CanvasDraw.kt` (`DrawScope.drawCanvasContent(frame)`) and `CanvasOverlays.kt` (`BoxScope.CanvasOverlays(frame)`). Function bodies were moved verbatim.
- Rules for future work on the canvas:
  1. A new gesture / edit function is an `internal fun CanvasCtx.name(...)` in the matching file. Order does not matter any more.
  2. New session state is a member of `CanvasCtx`: `var x by mutableStateOf(...)` when a change must recompose or redraw, a plain `val` for arrays, handles and caches. Do not add `remember` for gesture state to `DrawingCanvas`.
  3. A value derived on every composition that the draw pass or overlays need (previews, ghost data, GPU plan) is a `val` of `CanvasFrame` and is passed in the `CanvasFrame(...)` call in `DrawingCanvas`. A value the gesture functions need is a `var` field of `CanvasCtx` assigned at the top of `DrawingCanvas` (`dw`, `dh`, `sgx`, `sgy`, `fit`, `cx`, `cy`, `vecCtx`, `view`, `scope`, `folderSel`, `selRect`). Fields cannot be smart-cast: copy a nullable one into a local first (see `gBox` and `folderSel`).
  4. High-frequency state stays out of composition: `ghostStep` is a getter on `CanvasFrame` so it is read in the draw pass only; `hover` is read in its own overlay `Canvas`.
  5. `rot`, `drawPoly`, `PerspectiveIconButton` and `curveNearest` are `internal` (were `private`) because they are used from the new files.
- Behaviour notes: the functions now read the latest values (fields) instead of the ones captured by the composition they were created in; `selModHeld` is still reset on every composition (as before); the helpers are no longer rebuilt on each recomposition.
- Verification (no compiler here): every line of the old `Canvas.kt` appears in the new files (only header, wrapper and assignment lines differ), brace balance, a heuristic unresolved-name check and a check that nothing extracted still uses a local of `DrawingCanvas`. Not compiled or run.
- Still large: `drawCanvasContent` (about 470 lines, one draw pass sharing its locals), `canvasFingerInput` (about 210 lines) and `penDown` / `penUp`. Splitting the draw pass further is the next step if it is wanted.

## 2026-11-29 (19) — Trajectory lines, Reshape-on-preview exact offsets (see CHANGELOG)
- `Trajectory.kt`: the path of a Camera layer / Transformation folder on the canvas. `Trajectory.forCamera` / `forFolder`, `pos(tf)` (fractional frame), `times` (position key frames), segments between them, `handleTime`, `setBend`, `setType`, `nearest`. Drawn by `drawTrajectory` (from `drawCanvasContent`, ctx 1 / 2); `drawMoveTrace` is the dotted original-to-current line (also for ctx 0, 3, 7). Session state `Editor.trajOn` / `trajSeg`; gesture = pen kind 33 (`trajDown` / `trajMove` / `trajUp`, `CanvasCtx.tg`).
- `CamKey.bend` (x / y keys only) = trajectory bezier of the segment starting at that key; `segValue(a, b, e)` is the one place that evaluates a segment. Any new code that rebuilds a `CamKey` must pass `bend` along. `.inb` V31 (V30 layout + a bend float per camera / folder key) is written only when a bend exists.
- Reshape on the preview: offsets come from `lineOffsetsPoints` (exact per control point, from `CanvasCtx.vecRsOrig` = original points + inserted handles via `VectorBrush.apply(onInsert)`); `lineOffsetsBetween` (arc-length pairing) is only the fallback. This SUPERSEDES the note that `vecRsUp` uses `lineOffsetsBetween`. `Editor.vecReshapeLive` is honoured only while `vecRsCur != null`.
- Unverified: not compiled, not run on a device.
- Pen kinds: 30 = Reshape on the preview, 31 = Move anchor, 33 = trajectory line, 34 = vector Warp / Puppet (`vwpDown`). Never reuse a kind: the first matching `when` branch in `penMove` / `penUp` wins (kind 30 was shared by Warp and Reshape, which broke every vector Warp / Puppet drag).

## 2026-11-29 (20) — Lazy cut loading and playback buffering (see CHANGELOG)
- `Editor.cuts` holds STUBS at startup (`Cut.stub`, header + `.meta` only). Open a cut with `Editor.openCut`, never `ed.open = c` for a list entry. Never save / pack / render a stub (`Store.save` throws). Sidecars next to each `.inb`: `cut_<id>.meta` ("layers frames"), `cut_<id>.thumb.png`.
- `TileSet.sync` holds the set lock for a whole rebuild: UI-thread code must not call anything `synchronized` on a TileSet (`bytes`, `forEachTile`, `tileBounds`...) for a set that may be building; use `approxBytes`, `building`, `count`. `TileCache.trim` must skip `building` sets.
- Playback: `MainActivity` clock = pre-roll -> run -> re-buffer; look-ahead by `CelCache.prefetchWindow` (window-aware, 60 % of the tile budget).

## 2026-11-29 (21) — Vector parse / encode memo (see CHANGELOG)
- `Ink.vecStroke` (parsed cache) and `VectorStroke.inkCache` (encoded cache) make `toVectorStroke()` / `toInk()` cheap for unchanged lines. Never edit an `Ink`'s arrays or a `VectorStroke`'s point list in place; always `copy()`. `VectorEdit.weights` uses a grid. Open candidates: `VectorGaps` (grid, off the UI thread, no 20 000-point cut-off), outline `Path` LRU in `TileSet.stampStroke`.

## 2026-11-30 — Live vector edit cost (see CHANGELOG)
- `TileSet.liveVector(base, moving, rects, outlines)` redraws only the tiles under `rects`, which must be the old AND new bounds of the strokes that CHANGED in the step (not of every moving stroke); a moving stroke is drawn only on those tiles. Anything that calls it must keep that contract or pixels of unchanged strokes will be missing / doubled on other tiles. `VecLiveCel` owns the `LiveOutline` cache (identity of an unchanged `VectorStroke`), the cached bounds of static strokes and the local base-set patch (`TileSet.restampRegion`).
- `SelMasks.of(strokes, sel)` gives per-stroke selection masks (identity cache on the list and the set, size checked, 4 slots, `release()` at the end of a drag). Never mutate a selection set in place while a drag runs.
- `VectorSimplify.fitFlags` stops its centre-line scan early (`distToLineAbove`); results equal the full scan. Not compiled or run.

## 2026-11-30 (2) — Interpolation bar: several in-betweens at once (see CHANGELOG)
- The timeline Interpolation button toggles `Editor.series.open` (`VecSeries`, `VectorSeries.kt`); `VectorSeriesBar` is composed by `VectorWidgetBar` above its tool bars (alone when the current tool has no vector bar). The old settings dialog (`VectorInterpolationDialog`, `Editor.vecInterpOpen`) is reached from the bar's tune button, the drag bar and the curve view.
- Preview coupling: a tapped notch sets `series.active` and `vecMode = 3`; the notch's own session values (`SeriesSnap`: `vecDragFixed`, `vecPlaceAll/Lines/Steps`, `vecSmooth*`, `vecDragTLines`, `vecFixedAll/Lines`) are loaded into the `Editor` fields the preview machinery already reads and saved back when another notch is picked or the preview is left. `vecDragT` = the notch position and follows the drag back (`VecSeries.followDrag`). While `series.engagedFor(layerId)`, `vecDragRefs` returns the series' edge frames (`vecSeriesEdges`); any new code that decides "reference frames picked?" must use `vecUsesRefs(layer, ed, time)`, not `vecRefSelected(...).isNotEmpty()`. The picked-frames logic is `vecDragRefsPicked`.
- Frame flipping while engaged (`VecSeries.flipping`): `handleKey` (previous / next frame, drawing, marked keyframe) and the three-finger scrub in `CanvasInput.kt` step the notch instead of the playhead. A new frame-stepping input must check it too.
- Apply = `VecSeries.createFrames` (one `cut.record`): see CHANGELOG for the timing rule and the Over empty frames mode. Session only, nothing is saved in `.inb`.
- Unverified: not compiled, not run on a device.


## 2026-11-30 (3) — Live vector edit: tile copies and draft look (see CHANGELOG)
- `TileCache.adopt(to, from)` / `TileSet.cloneTilesFrom(src, n)` copy the pixels of a complete set; used by `swapVectorCel` (fresh cel) and by the first `VecLiveCel.apply` (base set). A set that is building or not complete for `n` strokes is never copied.
- `TileSet.liveVector(..., fast)` returns the number of tile renders; `fast` = plain `drawPath` instead of `render` (no blur / texture layer). `VecLiveCel` latches `fast` when the costly lines of a step exceed `FAST_TILE_RENDERS` tile renders and redraws them exactly in `finish` (`fastUsed`). Anything that adds a new live editor must call `finish` so the exact look is drawn.
- `VecLiveCel.finish` rebuilds in stroke order only if `orderMatters()` (a moved line overlaps a static line that was above it).
- Profiler event `vector / live-step` (>= 30 ms, max 20 per edit).
- Unverified: not compiled, not run on a device.

## 2026-11-30 (4) — One Interpolation button (see CHANGELOG)
- The timeline has ONE Interpolation button: on = `vecMode == 3 || series.open`. Turning it on sets both (drag preview + `series.open`); `VecSeries.end(ed)` turns both off and is what close / Apply call. `VecSeries.close` alone (bar only, previews dropped) is internal to `end`; do not call it from UI without `end` or a bar-less drag mode is left behind.
- `VecSeries.expanded` (false on open and after `close`) switches `VectorSeriesBar` between the thin row and the full bar. A new control that needs the notch line must expand the bar first.
- Unverified: not compiled, not run on a device.

## 2026-11-30 (5) — Interpolation bar stacked on the drag bar (see CHANGELOG)
- `VectorSeriesBar(width = ...)` takes the width of the drag bar it sits on (`VectorWidgetBar.dragW`); `null` = its own width (centred placements). The drag bar column must stay the element that carries `onSizeChanged`, and gets `widthIn(min = 360.dp)` while the series bar is expanded.
- Unverified: not compiled, not run on a device.

## 2026-11-30 (6) — swapVectorCel tile copy only for the same strokes (see CHANGELOG)
- `swapVectorCel(layer, old, strokes, sameStrokes)`: `sameStrokes = true` ONLY when `strokes` is exactly what `old` shows (`vecBeginLive`); it copies the old tiles. Any caller that passes changed strokes must leave it false so the tiles are rebuilt. `TileCache.adopt` compares counts only and cannot detect changed content.
- The interpolation bar is drawn only inside the In-between bar's column (`VectorWidgetBar`); `VectorSeriesBar(width = null)` is no longer used anywhere.
- With the Reshape tool the toolbar size button (`ToolPanel` / `QuickPanel`) edits `vecBrushRadius` / `vecBrushStrength`.
- Unverified: not compiled, not run on a device.

## 2026-11-30 (7) — Tile cache: cold sets (see CHANGELOG)
- `TileSet.cold` marks the tile set of a cel that an edit replaced (kept only for undo). `TileCache.trim` evicts cold sets before the LRU order and `markCold` caps them at `budget / COLD_SHARE`. Anything that replaces a cel and keeps the old one for undo should go through `swapVectorCel` so the old set is marked.
- `TileSet.release()` recycles bitmaps: only for private sets the UI never draws (the live edit's base set). Never call it on a set in `TileCache.map`.
- `TileSet.dropBlankTiles()` runs at the end of a live vector edit; it bumps `version` so `GlLayers.ensure` prunes the tiles.
- Unverified: not compiled, not run on a device.

## 2026-11-30 (8) — Onion skin in the GPU plane, colors and opacity (see CHANGELOG)
- There are TWO onion passes that must stay in step: `buildGlScene` (`GlLayers.kt`, GPU plane while editing) and the onion loop in `drawCanvasContent` (`CanvasDraw.kt`, Compose fallback: playback, reference layers, interpolation preview, GL failure). Both read `Editor.onionPrevious` / `onionFollowing` / `onionAllLayers` / `onionPrevColor` / `onionNextColor` / `onionOpacity`; any new onion option must be added to both. The GL pass had silently been limited to +-1 cel of every layer before this change.
- `GlItem.tint` = 0 (none) or the ARGB colour of the onion drawing. Onion colors / opacity are session state in `Editor` (not persisted). Not compiled or run.

## 2026-12-01 (1) — Line hierarchy, End variation range, series reset (see CHANGELOG)
- Line stacking order = order of the lines in the cel (last on top). `VectorOrder.apply` reorders through `replaceVectorCel` and remaps `ed.vecSel`. Interpolated in-betweens are stacked like the later keyframe (`VectorInterpolation.interpolate`).
- `VecSeries.reset` must not leave the interpolation mode (`vecMode == 3`): the effect in `VectorUi.kt` closes the series bar when the mode is left. Use `disengage(ed, leaveMode = false)` for anything that only drops previews.
- End variation is stored as a fraction of line length (0..0.5); "on" threshold is `> 0.00005f`. Not compiled or run.

## 2026-12-01 (2) — Series previews on the timeline / scrub / onion (see CHANGELOG)
- While `vecMode == 3` on a vector layer the GL plane is off (`gpuPlan` -1): the Compose canvas draws the references, the preview and the onion ghosts of the unselected series previews (`VecSeries.ghostCels`). Timeline ghost frames come from `VecSeries.slots`. Not compiled or run.

## 2026-12-01 (3) — Line names, series timeline push, split (see CHANGELOG)
- `VectorStroke.name` is the 33rd (index 32) field of the stroke style text; keep new per-line fields APPENDED the same way. Never put a `fillMaxWidth()` child in the hierarchy bar's card: the card stretches to the screen. Series scrubbing must not engage notches while the finger is down. Not compiled or run.

## 2026-12-01 (4) — Round ghost lines, preview adaptation (see CHANGELOG)
- Rings are numbered from a ghost at detected apexes; when there are fewer than the ghost's tips the numbers are placed by progress (`AutoAnchors.layout`). A transformation on one series preview reaches the others through `InbetweenPlace.adapt` / `AdaptWarp` (tent weight over the notch positions); any new consumer of the series' per-notch place must use `VecSeries.placeOf` / `Editor.inbetweenPlace()`. Not compiled or run.

## 2026-12-01 (5) — Transformed previews locked, follow by neighbour blend (see CHANGELOG)
- SUPERSEDES the "tent weight over the notch positions" description above. `VecSeries.isTransformed` marks a preview with a hand transformation (amber on the notch line); it takes no follow-up from the other previews (it keeps `lastSources[j]`, the follow-up it had when it was last untransformed). An untransformed preview follows the nearest transformed preview on each side, blended linearly by position with the edge frames as zero (`adaptSources`). `VecSeries.resetTransform` clears the engaged preview's transformation; `VecSeries.rev` and `series.active` are keys of the preview cache in `Canvas.kt`. Any new per-notch edit that counts as a transformation must be part of `sourceOf`. Not compiled or run.

## 2026-12-01 (6) — Series bar effect must not reset on re-entry (see CHANGELOG)
- `VectorSeriesBar` is hidden while a vector Transform session runs (`if (prevBar && !sess)` in `VectorWidgetBar`), so its effects run again when it returns. `VecSeries.sync` (inputs recorded in `sig`) replaced the direct `reset` call: the previews, notch positions and engaged notch survive the bar leaving and returning. Any new effect in that bar must be safe to run again with unchanged inputs. Not compiled or run.

## 2026-12-01 (7) — Previews interpolate through the transformed ones (see CHANGELOG)
- SUPERSEDES the displacement-blend follow-up (`adaptSources` / `AdaptWarp`) of 2026-12-01 (5). Transformed previews are waypoints: `VecSeries.bracket` / `routedFor` / `previewRoute` give the two shapes (`SeriesRoute`) a preview is interpolated between; transformed previews keep their `frozen` route; `finalOf` is a transformed waypoint's finished strokes. `Editor.inbetweenPlace()` = `placeOwn()` (no follow-up). Anything that shows or creates a series preview must go through `strokesOf` / `previewRoute`, never plain A-B interpolation. Not compiled or run.

## 2026-12-02 (1) — Pairing rules, Invisible merges, apex anchors, preview shape flip (see CHANGELOG)
- SUPERSEDES: unpaired lines no longer "shrink and fade" in `interpolate` (they stay as they are, anchors stripped by `bare`); `pairDifferent` never pairs an anchored with a non-anchored line; `Editor.addFrame` no longer splits a hold (no linked clone of the remainder). `VectorMerge` skips hidden points / invisible stretches everywhere (a new merge function must too). Circles / ellipses: `ellPts` has a multiple of 4 samples and `commitShape(apexes = true)` numbers the 4 apexes. The shape flip bar has a preview mode (`VectorShapeFlip.previewContext`, `applyToPreview`, `ShapeStep`). Not compiled or run.

## 2026-12-05 (1) — Raster Reshape, circle / ellipse start and ghost claiming, series default (see CHANGELOG)
- Raster Reshape: `RasterReshape.kt`. Pen kind 35 (`rsDown` / `rsStep` / `rsUp`, state `rr`, `rrLast`, `rrPhase` in `CanvasState`). Reuses the selection-Warp machinery: `Xform` with `reshape = true`, `mode = 1`, a fine `WarpMesh`; commit writes one kind-4 ink (`Ink(..., 4, runs, mesh.data())`), so replay, undo and the `.inb` format are unchanged. The lifted region is the frame's tile bounds + brush radius, clipped to `workWindow`; each replay of such an ink lifts and redraws that whole region. Keep the `reshape` gates in `CanvasDraw` (trace, grid points) and `CanvasOverlays` (selection bar).
- Circle / ellipse rings start at the drag start (`shapePts` circle, ellipse commit in `penUp` kind 6). `vecApexFromGhost` numbers the four apexes from the shown ghost line and marks it claimed.
- `AppSettings.defSeriesCount` (default 1) -> `series.count` at editor load; `VecSeries.count` initial value is 1.
- Not compiled, not run on a device.
