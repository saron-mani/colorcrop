# colorCrop — Deep Engineering Audit

Date: 2026-12-31
Scope: resource lifecycle, hidden bugs, structural limits, Android 13–14 mid-range
performance and Android 15–16 flagship readiness.
Package: `app.colorcrop.editor` (minSdk 33, target/compileSdk 36, pure Kotlin +
Compose + Material 3 + AGSL `RuntimeShader`/`RenderEffect`, no NDK).

## 1. Method and verification baseline

- Static audit of all Kotlin sources under `app/src/main/kotlin`, manifest, Gradle
  config, ProGuard rules, resources and tests.
- Resource ownership was traced through preview, live `RenderEffect`, export,
  decoding, sharing and ViewModel teardown paths.
- No source was changed in the read-only reference tree.
- After the fixes below:
  - `.\gradlew.bat :app:testDebugUnitTest --console=plain` -> **BUILD SUCCESSFUL**
    (36 test classes, **357 tests**, 0 failures, 0 errors; 2 new streaming-cap tests).
  - `.\gradlew.bat :app:assembleRelease --console=plain` -> **BUILD SUCCESSFUL**
    (2 min, R8 minify + resource shrinking enabled).
  - Release APK: `app\build\outputs\apk\release\app-release.apk`, **6,139,724 bytes**
    (5.86 MiB), 4 ABI copies of the AndroidX path native library (10,760 bytes
    each, 43 KB total), `classes.dex` 2,341,288 bytes; four bundled sample JPEGs
    total ~3.56 MB uncompressed.
  - `zipalign -c -P 16 -v 4 app-release.apk` -> **Verification successful**;
    all four `.so` entries are stored uncompressed and 16 KB-aligned at
    offsets 2,359,296 / 2,375,680 / 2,392,064 / 2,408,448 (multiples of 16,384).
  - Installed with `adb install -r` on the test device (CPH2197, Android 13 /
    API 33, wireless ADB): **Success**; cold launch `am start -W` ->
    `Status: ok`, `LaunchState: COLD`, **TotalTime 1010 ms**, `topResumedActivity`
    confirmed; `logcat -d -s AndroidRuntime:E LiveRenderEffect:E RenderThread:E`
    -> **0 lines**.
- Not verified in this pass: GPU frame-time traces, Android 14/15/16 devices,
  foldable posture hardware, and visual/side-by-side export checks on the test
  device (only launch/install/logcat were re-run after these engine-only fixes;
  the previous audit pass verified 355 tests + release + on-device launch after
  the icon change).

## 2. Resource and lifecycle audit

### 2.1 Bitmap ownership and recycles

| Area | Finding | Status |
|---|---|---|
| `HardwarePreviewEngine.scaleSource` / `close()` | When the caller source already had the target dimensions, `scaleSource()` stored the **caller's** bitmap in `scaledSource`; `close()` unconditionally recycled `scaledSource`, potentially recycling a bitmap owned by the ViewModel or caller (subsequent use = recycled-bitmap crash). | **Fixed**: added `scaledOwned`; only engine-allocated scaled bitmaps are recycled on replacement and `close()`. The cached bitmap is also only recycled when previously owned. |
| `StackRenderer.buildStage()` | If a later pass, `ToolShaderRegistry.bind`, mask raster, `RenderEffectChain.build` or dither setup threw, aux bitmaps already created (brush, healing patch, portrait mask, text overlay, second-exposure mask, curves LUT, blur pyramid, layer mask) leaked until GC. | **Fixed**: `buildStage()` now tracks pending owned bitmaps and wraps the whole build in `try/catch`; on failure it detaches bound shader inputs through `release(fallback)` and recycles every owned/pending bitmap, then rethrows. |
| `BlurPyramid.build()` | `nearBitmap` was allocated before `farBitmap`; a far pass failure leaked `nearBitmap`. A failure creating the linear `BitmapShader` wrappers leaked both. | **Fixed**: both paths now recycle already-allocated bitmaps before rethrowing. |
| `ImageLoader.applyExifTransform` / `scaleToFit` | An `OutOfMemoryError` or other throw from `Bitmap.createBitmap`/`createScaledBitmap` left the original decoded bitmap allocated; the fallback path then decoded a second copy, doubling peak heap on large photos. | **Fixed**: recycle the original before rethrowing. |
| `FullResDecoder.applyExifTransform` / `scaleExact` / orientation copy | `scaleExact` caught OOM without recycling the input; `applyExifTransform` did not recycle on throw; a null/failed hardware-to-software copy for the orientation guard threw without recycling the hardware bitmap. | **Fixed**: recycle the source bitmap on every failure path before rethrowing (`scaleExact` still maps OOM to `IOException`). |
| `BlurPyramid.Result` in `LiveRenderEffect` | `release()` cleared `baseBitmap`/`blurPyramidBase` but left the `blurPyramid` result (two blurred bitmaps + shaders) strongly referenced. | **Fixed**: `release()` now nulls `blurPyramid`. Pyramid bitmaps are still dropped, not recycled, when the base changes because RenderThread may still sample the last frame; they become collectible. |
| `LiveRenderEffect` aux caches | Portrait face mask is rasterized from base-frame pixels, but the aux cache signature omitted the base identity, so a stale mask could be reused after the base frame changed while the same tool/params stayed selected. | **Fixed**: portrait aux signature includes `System.identityHashCode(baseBitmap)`. Replaced aux bitmaps are dropped (not recycled mid-frame) for RenderThread safety; `CurvesLutCache` explicitly recycles its retired LUT one generation later. |
| `LiveRenderEffect.release()` / composition | `DisposableEffect(liveHost)` calls `release()` on dispose; `key(state.sourceVersion)` recreates the stage host on photo switch. Fallback 1×1 bitmap and cache bitmaps are released by reference drop (intentional: no recycle while RenderThread may draw the last frame). | Accepted; no long-lived strong reference after disposal. |
| Preview frame replacement | Every accepted `PreviewFrame.bitmap` replaces the old frame in `EditorUiState`; the old **displayed** preview bitmap is not recycled eagerly, only dropped for GC. Dropped/superseded frames not posted to UI are recycled immediately in `renderJob`. | Accepted tradeoff (avoid recycling a bitmap Compose may still be drawing). `onCleared` cleanup now recycles the last posted preview bitmap. |

### 2.2 `ImageReader`, `Image`, `HardwareBuffer`, `HardwareRenderer`, `RenderNode`

| Area | Finding | Status |
|---|---|---|
| `GpuStageRenderer.render()` | `Image` and `HardwareBuffer` are closed in nested `finally` blocks even when `wrapHardwareBuffer` fails, and the wrapped hardware `Bitmap` is handed to the caller. Correct. | Verified, unchanged. |
| `GpuStageRenderer` thread pool | The preview thread's pool (created by `BlurPyramid`/preview stage rendering via `GpuStageRenderer.render`) was never disposed when the ViewModel was cleared: `EditorViewModel.onCleared()` called `GpuStageRenderer.closeCurrentThread()` nowhere, and `onCleared` runs on the main thread, not the render thread. `poolRegistry` keeps a strong `Thread -> StagePool` entry, retaining `ImageReader`, `HardwareRenderer`, `RenderNode` and a dead render thread reference after the executor shuts down. | **Fixed**: `EditorViewModel`'s render loop has a `finally` that runs `GpuStageRenderer.closeCurrentThread()` **on the render thread** after cancellation/drain, then closes the preview engine, recycles bitmaps and closes the owned executor. Export already closed its worker-thread pool in `ExportPipeline.render`'s `finally`. |
| `GpuStageRenderer.close()` / `StagePool` | `close()` disposes all registered pools but cannot clear other threads' `ThreadLocal` references; a thread reusing a disposed pool would touch a destroyed `HardwareRenderer`/closed `ImageReader`. | **Fixed**: `StagePool` has an idempotent `disposed` flag; `poolFor` rejects disposed pools and recreates them. `dispose()` is now idempotent. |
| `GpuStageRenderer.render()` status handling | Retries `SYNC_FRAME_DROPPED`/`SYNC_REDRAW_REQUESTED` up to 4 attempts; any other non-`SYNC_OK` status throws `IOException`. Callers release aux bitmaps in `finally` before rethrow. | Verified, unchanged. |

### 2.3 `RuntimeShader`, `BitmapShader`, `RenderEffect`

- `AgslProgramCache` / `StackRenderer.programCache` cache compiled `RuntimeShader`s
  per pass/tool key; `StackRenderer.close()` clears the cache and recycles the
  fallback bitmap; `HardwarePreviewEngine.close()` calls `renderer.close()`.
- `LiveRenderEffect.effectFor()` intentionally creates a **fresh** `RenderEffect`
  wrapper on every uniform update (older wrappers are tiny JVM objects collected
  by GC) so RenderNode invalidates after uniform-only changes; the compiled
  `RuntimeShader` itself is cached. This is a deliberate correctness/perf
  tradeoff; it is the only per-tick allocation in the live path.
- `CurvesLutCache` recycles a LUT bitmap only one generation later, preserving
  the frame already submitted to RenderThread. `CurvesLut.bind()` (uncached
  bitmap per call) is only used by tests/unused renderer path; the real renderer
  uses `CurvesLut.bitmap()` inside `StackRenderer`/`LiveRenderEffect` with owned
  bitmaps collected by `releaseAux()`.
- All `uniform shader` inputs are bound to a fallback 1×1 transparent shader
  before tool binders run, so a missing aux texture cannot leave an unbound
  sampler.

### 2.4 `InputStream`, coroutine scopes, `Context`, teardown hooks

| Area | Finding | Status |
|---|---|---|
| `SharedImageImporter.importToCache()` | Streamed an incoming shared URI entirely to disk before checking `MAX_BYTES = 96 MB`, allowing a huge/endless stream to fill app cache/disk; also deleted **every** file in `cacheDir/shared` before copying, including active export share files kept there for `FileProvider` sharing. | **Fixed**: streaming copy with a 64 KB buffer and hard 96 MiB cap (`copyWithLimit`, unit tested at exact/under/over limit); on failure the partial target is deleted and existing files are untouched; old `shared_*` imports are pruned only after the new file is validated, and export share files are never deleted. |
| `EditorViewModel.loadPhoto()` | If the photo load generation changed (new pick or ViewModel cleared) after decoding completed, the freshly decoded bitmap was discarded without recycling. | **Fixed**: recycle stale decoded bitmap before returning. |
| `EditorViewModel.onCleared()` | Closed the preview engine and recycled `sourceBitmap`/retired bitmaps on the main thread immediately after `renderScope.cancel()`, while the render thread could still be inside `previewEngine.render()` (recycled-bitmap race). | **Fixed**: cleanup moved to the render coroutine's `finally` on the render thread; `onCleared` cancels export/HUD jobs, closes the channel and cancels the scope. Also cancels `hudJob` explicitly and closes the owned render dispatcher after the final cleanup. |
| `Context` | All long-lived components use `applicationContext` (`EditorViewModel.Factory`, `AndroidPhotoLoader`, `ExportAuxProvider`, `ExportPipeline`, `SharedImageImporter`, `GpuStageRenderer` has no Context). No Activity leak found in singletons/engines. | Verified. |
| `onTrimMemory()` / `onLowMemory()` | **Not implemented** anywhere in the app (`MainActivity` overrides only `onCreate`/`onNewIntent`; no `ComponentCallbacks2`). System memory pressure relies on GC/native bitmap finalization and process kill/state loss. | Not changed: adding an unsafe trim path that recycles preview bitmaps while Compose may draw is riskier than the current GC-managed behavior. Recommendation: add a carefully serialized trim in the render loop (drop cached prefix/scaled source/LUT only after next render boundary) if low-RAM profiling shows pressure. |
| `onDestroy()` | `MainActivity` does not override `onDestroy`; Compose disposes `LiveRenderEffect` and `viewModelScope`/`onCleared` drives `EditorViewModel` cleanup. Activity is single-activity; configuration changes retain the ViewModel. | Verified. |
| Export cleanup | `ExportPipeline.render()` closes `StackRenderer`, `ExportAuxProvider` (recycles all decoded second-image bitmaps) and the worker's `GpuStageRenderer` pool in `finally`; `ExportService` recycles the rendered result bitmap in `finally`; `ExportSaver` deletes temp/partial files. | Verified. |

## 3. Hidden bugs and structural limits

### 3.1 `minSdk 33` / AGSL floor

- `RuntimeShader` requires API 33, so Android 13 is the hard floor; there is no
  non-AGSL rendering fallback below 33 (by design per project rules).
- All tool shaders are compiled from runtime strings (`AgslSource`). JVM unit
  tests assert shader text/formulas and binder uniforms, not device GPU
  compilation. `LiveRenderEffect` catches compile/bind failures and falls back to
  the offscreen base with `Log.e("LiveRenderEffect", ...)`; offscreen/export
  compile failures propagate as render/export errors (`StackRenderer` uses cached
  `RuntimeShader`s; `PreviewEngine` surfaces the error in `previewError`).
- Risk: a shader that compiles on API 33 may still fail on another vendor's
  AGSL compiler; there is no automated on-device shader smoke test in CI.

### 3.2 Tiled export and PROXY geometry-prefix downscale

- `ExportPlanner.MAX_SAFE_TEXTURE = 4096` caps every GPU stage/ImageReader
  surface; `ExportPlanner.tileBodyFor`/`buildTileGrid` split output into
  overlapping tiles (`TILE_PAD = 64`, minimum body 256) for images/stages that
  exceed the cap or when `forceTiling` is requested.
- When enabled layers include a geometry-prefix tool (`crop`, `perspective`,
  `expand`, `headPose`), all layers up to and including the last geometry layer
  are pre-baked once (`PREFIX_GEOMETRY_TOOLS`, `geometryPrefixCount`).
  - If source and every prefix intermediate fit ≤ 4096, the prefix is baked at
    EXACT resolution.
  - Otherwise `chooseProxyScale` uniformly shrinks the **entire geometry
    prefix** (including any colour/detail layers before the last geometry tool)
    so every stage fits ≤ 4096, and the cached proxy bitmap is then sampled per
    suffix tile. That means an oversized source (for example 48 MP 8000×6000)
    with a crop/perspective/expand/headPose layer can lose native-resolution
    detail across the prefix region even though the final output is full
    resolution; suffix layers run at full tile resolution over the proxy base.
- `ExportPlanner.MAX_SAFE_TEXTURE` is used as the default device cap
  (`ExportPipeline.render` and `ExportService` do not query `deviceMaxTextureSize`
  from the actual GPU). 4096 is intentionally conservative and safe across
  devices; it leaves possible resolution on the table on GPUs capable of
  8192/16384 for images where direct path would fit, but guarantees no
  surface-allocation failures at 4096.
- `forceTiling` and `ExportPlannerTest` cover plan math; no real 48 MP image was
  exported on-device in this pass (OOM/time risk on the mid-range test device).

### 3.3 Double Exposure second-image persistence

- `MainActivity`'s second-image picker calls `viewModel.setSecondImageRef(uri.toString())`,
  storing the transient `content://` URI inside the layer params
  (`secondImageDataUrl`). No persistable URI grant is taken, no cache copy is
  made, and `ExportAuxProvider`/`LiveRenderEffect` decode it by opening the
  content URI at render time.
- After process death, app restart, stack paste into another install, or grant
  revocation, `openInputStream` can fail; `decodeSecondImage` returns null and
  the layer renders without the second image (the shader uniform falls back to
  the 1×1 transparent shader). A `data:` URL also works but embeds the encoded
  image inside stack JSON/params, bloating saved looks/serialized stacks.
- Recommendation: copy picked second images into app cache with a persistent
  FileProvider URI (similar to `SharedImageImporter` but with its own
  directory/prefix so cache pruning cannot delete it), and keep URI copies for
  exported/saved stacks.

### 3.4 Head Pose heuristic box

- `headPose` requires `params["facePose"]`. `openTool("headPose")` estimates it
  once from the preview source bitmap: a 64-pixel downsample is classified with
  `PortraitMath.skinProbability` and `PortraitMath.estimateFacePose`, falling
  back to `FacePose(0.5, 0.45, 0.28, 0.34)`.
- Limitations: skin-colour heuristic only (fails on unusual lighting, makeup,
  non-skin-tone faces, multi-face scenes), computed once at tool open (does not
  follow later crops/rotations/edits), 64 px grid gives coarse box bounds, no
  on-stage face widget, no rotation/landmark tracking. It is a documented
  approximation, not ML face detection.

### 3.5 Single-pass disc blur vs separable Gaussian pyramids

- `AgslSource` provides `blurDisc8`/`blurDisc12`/`blurDisc16` (9/13/17 golden-angle
  point samples in one fragment evaluation) and bright/dark/rgb variants.
  `BlurChain`/`BlurChainPlan` (downsample chain + separable 9-tap Gaussian) exists
  as tested planning math but is **not used** by the tool shaders.
- `lensBlur` is the exception: it uses `BlurPyramid` — API 33
  `RenderEffect.createBlurEffect` on 1/2-res near and 1/4-res far buffers with
  bilinear `BitmapShader`s, padded tiles for seam-free tiled export, replacing
  sparse taps. This eliminated reported high-blur ghosting.
- Other tools (`details`, `tonalContrast`, `bloom`, `halation`,
  `glamourGlow`, `vintage`, `dehaze`, `selective` structure, etc.) still use
  single-pass disc blurs, with two visible consequences:
  1. At large radii / high-contrast edges, fixed-tap discs can show sparse-tap
     ringing/ghosting compared with a true separable Gaussian (quality gap,
     documented as approximation).
  2. Per-pixel sample count is 9–17× (up to 34× for tools calling both fine and
     coarse discs) at full render resolution, dominating fragment cost during
     live scrubbing.

## 4. Older / mid-range Android 13–14 optimization

### 4.1 `blurDisc12`/`blurDisc16` fill-rate

- Worst current tool paths:
  - `details`: one `blurDisc16` (17 taps) over the whole output.
  - `tonalContrast`: `blurDisc8` + `blurDisc16` (26 taps).
  - `glamourGlow`/`vintage`/others in Batch B/C: `blurDisc12` (13 taps),
    `blurDisc16` (17 taps), or fine+coarse combinations.
  - `bloom`/`halation`: four `brightBlurDisc8` calls (36 taps total) or three
    (27 taps), with `brightPassPx` also adding taps.
  - `selective`: `blurDisc12` only when at least one point has nonzero structure
    (`anyStructure` gate), and loop breaks at `uCount`.
  - `lensBlur` live path uses `BlurPyramid` when `uHasBlurPyramid > 0.5`; the
    adaptive 24-tap bokeh disc remains for `blurAmt > 0.01` mixed with the
    pyramid, so it still costs up to 24 samples per pixel in the blurred zone.
- The live zero-copy path applies these shaders on the **display-size** stage
  (`graphicsLayer` size in pixels), not on the 384 px scrubbing proxy, because
  it bypasses `HardwarePreviewEngine`'s proxy render. On a 1080p-class stage
  (~2.1 MP) 17 taps ≈ 36 MP texture samples per frame; at 60 Hz that is a large
  fill-rate load for mid-range GPUs, and on 120 Hz flagships the frame budget is
  only 8.3 ms. No `benchmark`/frame-metrics instrumentation exists; measured
  behavior on device is limited to prior interactive drag checks, not draw-time
  traces.
- Recommendation (not done here to keep changes safe/behavior-identical):
  replace per-tool disc blurs with the existing pyramid/separable approach
  (render blurred near/far aux textures once per base change like `lensBlur`,
  then sample 2 textures in the tool shader), or at minimum lower the live
  RenderEffect resolution during active drag and upscale (note: live path cannot
  simply use `uSize` as logical size without adjusting uniforms).

### 4.2 12–48 MP decode / export heap

- Preview decode is bounded: `ImageLoader.DEFAULT_PREVIEW_LONG_EDGE = 1920`;
  `ImageDecoder` target sample is `floor(longEdge / 1920)` (bounded transient
  decode at < 2× target long edge), then exact scale-down. `PreviewResolution`
  caps idle preview at 1920 long edge (and 384 while scrubbing on offscreen
  path); 1920×1440 ARGB_8888 is ~11 MB, 1920×1080 ~8.3 MB. Preview deliberately
  avoids full-res bitmap allocation.
- Full-resolution export:
  - Direct path (all stage dimensions ≤ 4096): decodes full source; hardware
    allocation is preferred when possible, so a 12 MP 4032×3024 source is one
    ~48 MB RGBA GPU bitmap plus each stage's hardware output (same size) plus
    the final software copy ~48 MB; peak is generally 2–3 frame-sized buffers
    (roughly 100–150 MB).
  - Tiled path without geometry prefix (`NONE`): `FullResDecoder.decode` is
    called with `preferHardware = true`, `targetSize = null`, so a 48 MP
    (8000×6000) source is decoded at full resolution (~192 MB if RGBA hardware),
    then each tile renders ≤ 4096² hardware buffers and the final stitched
    ARGB_8888 output is ~192 MB: peak can exceed 400 MB before compression,
    risking OOM/foreground-process pressure on 8 GB / mid-range devices. OOM is
    caught and mapped to `IOException("Not enough memory to export...")`, not
    retried with a fallback.
  - Tiled path with geometry prefix and PROXY: `FullResDecoder` decodes directly
    to the proxy target (software) so a huge source avoids the full allocation,
    at the cost of prefix resolution noted in §3.2.
  - `BitmapFactory` fallback always requests `ARGB_8888`; if `ImageDecoder`
    fails on a 48 MP file, fallback decodes full software ARGB (~192 MB) before
    scaling/tiling.
- Recommendation: stream/tile source decoding (region decode per tile via
  `ImageDecoder.setCrop`/`setTargetSize` or `BitmapRegionDecoder`), or always
  route >4096 sources through tile-local source crops instead of decoding the
  full frame first.

### 4.3 Preview cap and interaction

- Idle preview long edge 1920 px; scrubbing offscreen path 384 px proxy; prefix
  cache keyed by source key/dimensions + serialized prefix layers (JSON string
  built on every key computation — check `PrefixKeys.key` allocates a JSON
  payload on each render; acceptable at render cadence but can be optimized with
  hashing/structural equality later).
- Live path skips offscreen re-renders while scrubbing and reuses a cached
  `RuntimeShader`; only uniform writes + fresh `RenderEffect` wrapper per frame.
  This is the main interaction optimization and was verified previously on the
  test device.

### 4.4 APK size / `material-icons-extended` vs R8 / cold start

- Release build has `isMinifyEnabled = true`, `isShrinkResources = true`, R8
  full mode (AGP 9 default) with optimized ProGuard config. Result APK 5.86 MiB:
  - `classes.dex` 2.34 MB (R8-shrunk Compose + Material3 + only referenced
    Material icons, despite the `material-icons-extended` dependency metadata
    still appearing in `META-INF` version files);
  - 4 sample JPEGs in `assets/samples` ~3.56 MB uncompressed (58% of APK size);
    they are storage-compressed already, so they dominate the APK. Reducing the
    bundled sample resolution/quality or removing bundled samples would have the
    largest size impact; `material-icons-extended` is already effectively
    tree-shaken by R8, though replacing it with explicit vector assets would
    remove its metadata and build-time overhead.
  - Native libs ~43 KB total (four ABIs of AndroidX path, 10.7 KB each).
- Cold start measured 1010 ms total on the API 33 test device (`am start -W`).
  Startup does `EditorViewModel.Factory` on the main thread, which reads and
  parses `tools.json` (45 KB) synchronously in `loadCatalog` and constructs the
  preview engine/export provider; Compose first frame then composes the empty
  screen with four sample cards (`produceState` thumbnails decoded
  asynchronously). Recommendation: move catalog JSON parsing off the main thread
  or cache a compact compiled catalog; lazy-create `ExportAuxProvider`/preview
  engine; avoid recomputing sample thumbnails on each recomposition (already
  keyed by asset path).

## 5. Newer flagship Android 15–16 readiness

### 5.1 120 Hz / 8.3 ms frame budget

- The live shader path runs in RenderThread via Compose `graphicsLayer`
  `RenderEffect`. Each drag tick creates a new `RenderEffect` wrapper (needed to
  force invalidation) and rewrites uniforms; the fragment shader cost is the
  main risk (17-tap discs at display resolution, multi-disc bloom/halation,
  24-tap lens bokeh). On 120 Hz panels an 8.3 ms budget is tight for these
  shaders on all but high-end GPUs.
- No VRR/refresh-rate API usage, no frame-time instrumentation, no
  `onFrameMetricsAvailable` or Baseline Profile-based shader warmup beyond the
  generated baseline profile in the APK. Heavy AGSL compilation happens on
  first tool use / first export stage; `LiveRenderEffect` caches per tool but
  `StackRenderer` has its own program cache (compilation may repeat between
  preview/export). Recommendation: warm shader cache asynchronously after load
  and share one `AgslProgramCache` or precompile common tools; move disc blurs
  to pyramid aux passes.

### 5.2 Display-P3 / Ultra HDR / wide-gamut

- `ImageDecoder`/`BitmapFactory` do not request a specific color space; P3
  images may decode as wide-gamut bitmaps, but `GpuStageRenderer` wraps every
  output `HardwareBuffer` with `ColorSpace.Named.SRGB` and the final encode has
  no ICC profile/gainmap handling. `ExportExif` copies original EXIF attributes
  only (no color profile / HDR metadata). Result: HDR/Ultra HDR inputs are
  rendered and exported as SDR sRGB (gainmap discarded, wide-gamut clipped or
  converted by the GPU surface), and PNG/WebP outputs do not carry an embedded
  color profile.
- No `ColorSpace`/`Display-P3` or `Gainmap`/Ultra HDR APIs are referenced anywhere
  in the source. Recommendation: capture and propagate source color space
  (convert/retain), embed ICC/color space metadata on export, and explicitly
  decide product support for HDR gainmap editing/export; add tests for P3 and
  HDR input handling.

### 5.3 16 KB page size

- No custom native code/NDK. Only native artifacts are the four AndroidX
  `libandroidx.graphics.path.so` copies (path parsing library pulled by Compose
  UI). `zipalign -c -P 16 -v 4` passes; the APK aligns uncompressed `.so`
  entries to 16 KB boundaries (offsets all multiples of 16384). ELF segment
  alignment inside the AndroidX library was not inspected directly; modern
  AndroidX releases support 16 KB page sizes, and no additional 16 KB work is
  required in app code unless a future dependency adds a non-compliant `.so`.
- `AndroidManifest.xml` has no `extractNativeLibs` override; AGP 9 default
  packaging produced aligned uncompressed libs as verified.

### 5.4 Foldables, multi-window, large screens

- Manifest sets `resizeableActivity="true"` on application and activity and no
  orientation lock; `EditorScreen` uses `BoxWithConstraints` with compact mode
  when height < 480 dp or width < 320 dp, compact chrome/dock/sheets, and
  scrollable containers; ViewModel survives configuration changes and photo
  state is in Compose/ViewModel (not tied to orientation).
- Gaps: no `WindowSizeClass`, no hinge/posture (`FoldingFeature`) awareness —
  the stage and control overlays assume one contiguous canvas; no camera-cutout
  avoidance beyond `safeDrawingPadding`; multi-window split-screen was verified
  earlier at 360 dp width, but not on a foldable or tablet at large window
  sizes/tabletop posture; sheets use a 94% height cap and horizontal-only tool
  grids (3 columns) without adaptive grid columns for wide windows. Canvas
  coordinates/tile logic use one rectangular viewport; a fold hinge crossing the
  stage would split the preview draw across the hinge without hinge-aware layout.
- Recommendation: adopt adaptive window size classes, hinge-aware stage layout
  (`WindowLayoutInfo`/`FoldingFeature`), and test on Android 15/16 large-screen
  configurations.

## 6. Fixes applied in this pass (file summary)

| File | Change |
|---|---|
| `engine/gpu/PreviewEngine.kt` | `scaledOwned` flag; never recycle caller-owned source in `close()`/cache replacement. |
| `engine/gpu/StackRenderer.kt` | Exception-safe `buildStage()` cleans up all aux bitmaps and detaches shaders on any failure. |
| `engine/gpu/BlurPyramid.kt` | Recycle near/far bitmaps on partial build failure. |
| `engine/io/ImageLoader.kt` | Recycle source bitmap when EXIF transform/scaling throws or OOMs. |
| `engine/io/FullResDecoder.kt` | Recycle source bitmap on orientation-copy/scaling/transform failures and OOM. |
| `engine/io/SharedImageImporter.kt` | Streaming 96 MiB cap (`copyWithLimit`), prune only old `shared_*` imports after successful copy, preserve export share files, delete partial target on failure. |
| `ui/EditorViewModel.kt` | Render-loop `finally` cleanup on render thread: `GpuStageRenderer.closeCurrentThread()`, `previewEngine.close()`, recycle source/retired/preview bitmaps, close owned executor; `onCleared()` cancels scope/channel/jobs; stale decoded photo bitmap recycled. |
| `engine/export/GpuStageRenderer.kt` | Idempotent pool disposal and disposed-pool detection in `poolFor()`. |
| `ui/LiveRenderEffect.kt` | Clear `blurPyramid` in `release()`; invalidate portrait aux cache when base bitmap changes. |
| `test/.../SharedImageImporterTest.kt` | 2 new tests for exact/under/over-limit streaming copy. |

## 7. Remaining recommendations (prioritized)

1. **HDR/gamut correctness**: define and implement color-space preservation and
   explicit Ultra HDR/gainmap policy; do not silently wrap all exports in SRGB
   if wide-gamut inputs are supported.
2. **Large-image export memory**: tile-local source decode/crop for >4096 sources
   (including no-prefix tiled path) to eliminate 48 MP full-frame software/hardware
   allocations and OOM failure.
3. **Blur performance/quality**: migrate remaining single-pass disc blurs to
   `BlurPyramid`-style pre-blurred aux textures or separable passes; measure
   frame time on 60 Hz mid-range and 120 Hz flagship hardware.
4. **Double Exposure persistence**: copy picked second images into an app-owned
   file cache and store a persistent grant/URI; prune carefully and document
   stack portability limits.
5. **Head Pose**: replace the one-shot skin-box heuristic with a better
   on-device estimator/refinement or expose an editable face box when detection
   is unreliable; document the heuristic in UI or release notes if kept.
6. **`onTrimMemory` strategy**: add a render-thread-safe trim hook that releases
   preview caches/retired bitmaps under memory pressure without recycling
   bitmaps that Compose/RenderThread may still draw.
7. **Startup and APK**: move catalog parsing/lazy engine creation off the main
   thread; reduce sample asset size/quality or allow optional sample download
   is not possible offline, so recompress/resize samples; consider removing
   `material-icons-extended` metadata by vendoring used icons.
8. **Adaptive layouts**: add window size classes and fold posture handling for
   Android 15/16 foldables/tablets.
9. **Automated shader/instrumentation coverage**: on-device shader compile smoke
   test for all 33 tools, frame-time metrics in benchmark builds, and a real
   large-image export regression test on a constrained test device.

## 8. Deep Optimization Pass (O1) — 2027-01-01

Static audit across `app/src/main/kotlin` (`engine/gpu/`, `engine/video/`, `engine/export/`, `engine/math/`, `ui/`, `EditorViewModel`, `MainActivity`). Exact leaks, wasted allocations, and compiler warnings found & fixed:

| File | Finding | Fix |
|---|---|---|
| `ui/EditorScreen.kt` (`ZoomableCanvas`) | `BlurPyramid.build(bmp)` ran on shared `Dispatchers.Default` workers without calling `GpuStageRenderer.closeCurrentThread()`, permanently leaking an `ImageReader` + `HardwareRenderer` + `RenderNode` `StagePool` per worker thread, and could install a pyramid after coroutine cancellation. | Added `finally { GpuStageRenderer.closeCurrentThread() }`, guarded `setBlurPyramid` with `isActive`, and called `liveHost.retainOnlyTool(activeToolId)` on tool switches/close. |
| `ui/LiveRenderEffect.kt` | (1) `auxSignature` serialized full `layer.params`, so dragging any `portrait` slider ran `PortraitMask.render` on the full preview bitmap (~24 MB transient arrays per tick) on the UI thread, and `brush`/`doubleExposure`/`curves` rebuilt aux textures on unrelated param ticks. (2) `auxCache`/`curvesCache`/`blurPyramid` retained dead bitmaps after switching away from a tool. | Keyed `auxSignature` strictly on texture inputs (`portrait`: `base` identity + `facePose`; `curves`: `CurvesLut.key`; `brush`: `strokes`; `doubleExposure`: `secondImageDataUrl` + `maskStrokes`). Added `retainOnlyTool(activeToolId)` dropping dead tool caches without recycling bitmaps mid-frame. |
| `ui/EditorScreen.kt` (`ActiveToolOverlay`) | `lensBlur` allocated `PathEffect.dashPathEffect` + `Stroke` objects inside `Canvas` every frame; `brush`/`healing` parsed JSON stroke lists and allocated a **dead unused `Path()`** per stroke every draw frame; `curves` re-parsed spline points inside `Canvas`. | Hoisted `lensDash`/`lensInnerStroke`/`lensOuterStroke` via `remember(densityD)` and hoisted `parsedStrokes`/`parsedCurvePoints` via `remember(...)`; removed dead `Path()`. |
| `ui/overlays/SelectiveOverlay.kt` | Allocated a new `Path()` for loupe clipping, `Stroke(2f * d)`, and re-parsed `params.selectivePoints()` inside `Canvas` on every drag frame. | Hoisted `loupeClipPath` (reused with `reset()`/`addOval`), `guideStroke`, and `parsedPoints = remember(params)`. |
| `ui/video/KeyframeTimelineBar.kt` | Allocated a new `Path()` per keyframe diamond inside `Canvas` on every scrub/playback tick; recomputed `hasKeyframeAtHead`/`prevTarget`/`nextTarget` on every recomposition. | Hoisted a single reused `diamondPath` (`reset()`) and memoized keyframe queries with `remember(tracks, activeLayerId, playhead)`. |
| `ui/components/ActiveToolDock.kt` | Recreated `names`, `swatches`, zone/channel/size `listOf(...)` on every recomposition. | Hoisted to top-level `private val` constants. |
| `engine/video/VideoShare.kt` | Deleted previous `video_share_*` cache files *before* the new copy succeeded, left partial files on failure, and spawned an unnamed non-daemon `Thread`. | Prune older share files only after copy succeeds, delete partial output on throw, and name/mark worker thread `isDaemon = true`. |
| `ui/EditorViewModel.kt` + `MainActivity.kt` + `VideoMemoryTrim.kt` | `onTrimMemory` did not evict the `VideoFrameScrubber` 8-frame LRU cache under system pressure; `onLowMemory` referenced deprecated `ComponentCallbacks2.TRIM_MEMORY_COMPLETE`. | Call `videoFrameScrubber?.evictAll()` safely in `onTrimMemory` (never recycles bitmaps Compose may draw); replaced deprecated constant with `VideoMemoryTrim.LEVEL_LOW_MEMORY = 80`. |
| `engine/math/CropMath.kt` | Redundant `else -> Unit` warning on exhaustive `when`. | Removed dead branch. |
| `engine/video/AgslVideoExporter.kt` | Kotlin warnings for `java.lang.Object()` monitor lock and redundant `?: return` on non-null local `encoder`/`muxer`. | Replaced `Object()`/`wait`/`notifyAll` with `ReentrantLock` + `Condition` (`awaitNanos`) and removed redundant elvis operators. |

**Notes / verified already clean:**
- `VideoFrameScrubber` uses a bounded 8-frame 100 ms `FrameLruCache` with safe drop-on-evict, `OPTION_CLOSEST_SYNC` / `OPTION_CLOSEST`, and serialized `retriever.release()`.
- `VideoFramePickerScreen` serializes `MediaMetadataRetriever` on one daemon executor and safely retires/releases superseded scrub frames.
- `EditorViewModel.updateState` skips redundant `HardwarePreviewEngine` renders while `LiveToolSupport.isLiveActive` stays true (`if (!forceRender && nowLive && wasLive) return`).
- `EditorViewModel.Factory.loadCatalog` reads the small bundled `tools.json` synchronously on ViewModel creation so initial composition has the catalog immediately (documented tradeoff; zero disk decoding of images/videos on the main thread).
- `ExportPipeline`, `ExportSaver`, `ExportAuxProvider`, `MediaUriClassifier`, and `VideoMediaLoader` close all streams/cursors/descriptors/retrievers and recycle transient bitmaps on every path.
