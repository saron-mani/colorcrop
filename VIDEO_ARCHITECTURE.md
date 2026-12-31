# Video Editing Architecture — colorCrop

This document describes the video pipeline added alongside the existing photo
editor. The photo editor (AGSL `RuntimeShader` preview, layers, history, photo
export) is unchanged; video mode is a separate, opt-in path that reuses the same
layer/parameter model and canonical tool maths.

## 1. Pipeline overview

```
PickVisualMedia(ImageAndVideo) / ACTION_SEND video/* / ACTION_EDIT video/*
        │ (MIME routed in MainActivity)
        ▼
VideoEditState  ── layers + keyframeTracks + playhead/trim/auto-keyframe
        │
        ├── ExoPlayer  ──► setVideoEffects([ColorCropVideoGlEffect(snapshot)])   live WYSIWYG preview
        │
        └── Transformer ─► EditedMediaItem(effects = [same ColorCropVideoGlEffect]) ──► H.264 MP4
                                                                                       (original audio preserved)
                                                                                       ▼
                                                                         MediaStore.Video / Movies/colorCrop
```

Both the live player and the hardware exporter execute the **same**
`ColorCropVideoGlEffect`, a Media3 `GlEffect` backed by a `BaseGlShaderProgram`
running GLSL ES 3.00 fragment shaders on Media3's EGL context. There is no
second "export-only" shader path: the effect receives one immutable, atomically
published snapshot of the edit state, evaluates keyframes at the frame's
`presentationTimeUs`, and draws the layer stack. This gives 100% WYSIWYG parity
between preview and export.

### Frame evaluation

`ColorCropVideoGlEffect.toGlShaderProgram()` creates one gl program per player
or transformer pipeline. On every `drawFrame(inputTexId, presentationTimeUs,
outputTexId)`:

1. Read the current immutable `VideoFrameSnapshot` (an `AtomicReference`;
   the UI/ViewModel writes a new snapshot on edits, the GL thread never blocks
   on UI locks).
2. `timeMs = presentationTimeUs / 1000`. For each enabled video-compatible
   layer, call `KeyframeEvaluator.evaluateLayer(layer, tracks, timeMs)` to
   overlay animated values onto the layer's base params. No allocation churn
   beyond the small evaluated uniform arrays; programs and textures are cached.
3. Bind source texture, size and uniforms for the supported tools, then draw
   each pass in order into the target FBO (ping-pong textures between layers).
4. `release()` deletes all GL programs, VAOs/VBOs, textures and releases the
   EGL surface state deterministically.

Supported video tools in the GLSL ES 3.00 passes: `selective` (all six
per-point parameters + YCbCr colour + radius U-Point mask + `showMask`),
`vignette` (animated centre, inner/outer brightness, roundness, feather),
`tuneImage`, `whiteBalance`, `details`, `blackAndWhite`, `grainyFilm`, `drama`,
`noir`, `vintage`, and `curves` (256×1 LUT uploaded as a texture). Every tool
uses the same formulas as the photo AGSL implementations and the canonical
shared shaders, in sRGB display space with top-left UV convention
(`uv = (0,0)` top-left, y down). Media3 delivers upright frames, so no Y-flip
is applied.

### Concurrency & snapshots

- The UI thread publishes a `VideoFrameSnapshot(layers, tracks, ...)` through an
  `AtomicReference`; snapshots are immutable Kotlin data classes with copied
  param maps. Writing is lock-free and non-blocking for the UI; the GL thread
  does a single `get()` per frame.
- Shader programs, vertex buffers and the curves LUT texture are created lazily
  on the GL thread and reused across frames (only uniform/pointer updates per
  frame). The LUT texture is only re-uploaded when the curve configuration
  changes.
- `release()` (called by Media3 when the player/transformer is released) clears
  the snapshot reference and deletes programs, buffers, textures and the LUT
  cache.

## 2. Keyframe model (`engine/video/KeyframeModels.kt`)

Pure Kotlin, JVM-testable, no Android dependencies:

| Type | Fields / meaning |
|---|---|
| `EasingType` | `LINEAR`, `EASE_IN`, `EASE_OUT`, `EASE_IN_OUT` (cubic easing on the segment from this keyframe). |
| `Keyframe` | `timeMs: Long`, `value: Double`, `easing: EasingType = EASE_IN_OUT`. |
| `KeyframeTrack` | `layerId`, `paramKey`, `keyframes` sorted by `timeMs` and unique per timestamp. |
| `VideoMediaInfo` | `uri`, `displayName`, `durationMs`, `width`, `height`, `frameRate`, `rotationDegrees`. |
| `VideoEditState` | `layers`, `keyframeTracks`, `playheadMs`, `trimStartMs`, `trimEndMs`, `isPlaying`, `autoKeyframeEnabled`. |

### Parameter key convention

- Numeric tool slider (e.g. `tuneImage.brightness`, `vignette.centerX`,
  `whiteBalance.temperature`): the params key itself, e.g. `"brightness"`.
- Selective per-point values: `"point.<index>.<field>"` where field is one of
  `x`, `y`, `radius`, `brightness`, `contrast`, `structure`, `saturation`,
  `temperature`, `tint`. This allows moving-subject tracking (`point.0.x`,
  `point.0.y`) together with animated radius/intensity.
- Vignette centre: `"centerX"` / `"centerY"`, plus `"outerBrightness"`,
  `"innerBrightness"`, `"roundness"`, `"feather"`.

### Evaluation semantics (`KeyframeEvaluator.kt`)

- Before the first keyframe: clamp to the first value. After the last: clamp
  to the last value. A single keyframe is constant. An empty track leaves the
  base parameter untouched.
- Between adjacent keyframes: normalized `u ∈ [0,1]`, eased with the outgoing
  keyframe's `EasingType` (cubic: `u³`, `1-(1-u)³`,
  `u<0.5 ? 4u³ : 1-(-2u+2)³/2`, or identity), then `lerp(v0, v1, eased)`.
- Helper operations: `upsertKeyframe`, `removeKeyframeAt`, `prevKeyframeMs`,
  `nextKeyframeMs`, `allKeyframeTimestampsForLayer`, plus JSON round-trip via
  `VideoEditJson` (`encodeState` / `decodeState`) and `toJson` / `fromJson`
  extensions.

## 3. Hardware export & storage (zero permissions)

`engine/video/VideoExporter.kt` drives Media3 `Transformer`:

- Input: the picked `content://` video URI, the same `ColorCropVideoGlEffect`
  as preview, optional `Presentation` scale for resolution presets
  (`Original`, `1080p`, `720p`), and optional `ClippingConfiguration` for the
  trim range (`trimStartMs..trimEndMs`).
- Codec: H.264 (`video/avc`) MP4 with the source audio track passed through
  unchanged; Media3 muxes into a temp file under `cacheDir/video_export`.
- Live progress: the UI polls elapsed position / `durationMs` (Transformer
  start + player position or transformer duration) for a 0–100% bar; Cancel
  calls `transformer.cancel()` and deletes the temp file.
- Publish: on success the temp MP4 is streamed into
  `MediaStore.Video.Media` with `RELATIVE_PATH = Movies/colorCrop`,
  `MIME_TYPE = video/mp4`, `IS_PENDING = 1` while writing, then
  `IS_PENDING = 0`. This needs **no** storage permission on API 33+; nothing
  is written to shared storage before the atomic publish. Temp files are
  always deleted on cancel, error, or after publish.
- Share: the exported MediaStore URI is shared with
  `Intent.ACTION_SEND`, `type = video/mp4`, `EXTRA_TEXT =
  "Edited with colorCrop (<name>)"`, and `FLAG_GRANT_READ_URI_PERMISSION`.
  No `INTERNET` or storage permission is declared in the manifest.

## 4. UI integration (Video Mode)

- Photo picker uses `PickVisualMedia(ImageAndVideo)`; image MIME results go to
  the existing photo editor unchanged, video MIME results enter video mode.
  Shared `video/*` intents open video mode directly.
- `VideoStage`: `ExoPlayer` + `ColorCropVideoGlEffect`, exact seeking when
  paused (`SeekParameters.EXACT`), play/pause, hold-to-compare original
  (bypass snapshot), interactive Selective points and Vignette focus ring over
  the fitted video rect. Dragging a point/centre or scrubbing a tool parameter
  upserts a keyframe at `playheadMs` when auto-keyframe is on or the layer
  already has a keyframe track.
- `KeyframeTimelineBar`: play/pause, tabular `MM:SS.d / MM:SS.d`, scrub track
  with `#F5B800` diamond markers, previous/add-remove/next keyframe, and the
  Auto-Keyframe toggle.
- `VideoExportSheet`: resolution chips, Save to `Movies/colorCrop`, Share MP4,
  progress bar + Cancel, success/error message.
