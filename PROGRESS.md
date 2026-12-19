# SoftseedKotlin — Progress & AI Handoff Tracker

## Current Handoff State
- **Last Updated:** 2026-12-19 (P3.5 Batch C milestone — all 33 tool shaders complete)
- **Active Phase:** Phase 3 — GPU Image-Processing Engine (P3.1–P3.4, P3.5 Batch A/B/C done; next P3.6 full-res export)
- **Next Exact Task ID:** P3.6 full-resolution export
- **Last Verified Command & Result:** `.\gradlew.bat :app:testDebugUnitTest --console=plain` -> BUILD SUCCESSFUL, 165 tests 0 failed; `.\gradlew.bat :app:assembleDebug --console=plain` -> BUILD SUCCESSFUL (P3.5 Batch C complete)
- **Git HEAD:** P3.5 Batch C commit on top of `6e164cf` (`ToolShadersBatchC.kt`, `ToolShaderRegistry.kt`, `CurvesLut.kt`, `engine/math/{ExpandMath,HeadPoseMath,PortraitMath}.kt`, `engine/raster/{HealingPatch,PortraitMask,ExpandSmartFill,TextOverlayRaster}.kt`, `ToolShadersBatchCTest.kt`, `UniformWriter : UniformSink`, curves LUT pixel-coordinate sampling + `uHasLut` guard, `FacePose`/Portrait presets)
- **Known Bugs / Open Blockers:** None. `gemini.md` remains untracked by user choice.
- **Next AI Instructions:**
  - Read `PROGRESS.md`, `AGENTS.md`, `MIGRATION_SPEC.md §9` (export), `web/src/engine/gl/Pipeline.ts` (render targets/export), and `engine/gpu/` (registry, program cache, RenderEffectChain, StackGeometry, PreviewResolution).
  - Start `P3.6` full-resolution export: HardwareRenderer + RenderNode + ImageReader (RGBA_8888/F16 surface), full-res pass chain via `ToolShaderRegistry` + `ToolAuxInputs` (rasterizers at export dims; curves LUT), `Bitmap.wrapHardwareBuffer` → final encode, max-texture-size cap/tiling fallback, EXIF via `ExifInterface`, MediaStore `Pictures/Softseed` JPEG/PNG/WEBP 80/92/100 and share via FileProvider; verify tests/build, update tracker/matrix, commit.
  - Then Phase 4 Compose UI/gestures/overlays/sheets, Phase 5 OPPO audit. The CPU helpers for Text/Healing/Portrait/Expand smart fill are ready for P4.4 tool controls.

## Hard Rules (always apply)
- Workspace edits ONLY in `C:\Users\saron\Documents\Code\antigravity\SoftseedKotlin`. `softseed` is read-only reference; keep its `git status` clean.
- Unpiped foreground Gradle: `.\gradlew.bat :app:testDebugUnitTest --console=plain`, `.\gradlew.bat :app:assembleDebug --console=plain`, `.\gradlew.bat :app:assembleRelease --console=plain`. NEVER pipe output.
- Always `.\gradlew.bat --stop` at session end. Keep `-Xmx2048m`.
- Zero dead sliders / zero silent passthroughs: every control must alter rendered pixels (preview + export).
- Canonical counts: grainyFilm 8 (0..7), vintage 12 (0..11), hdrScape 4 (0..3), frames 6 (0..5), retrolux 8 (0..7), drama 6 (0..5), noir 6 (0..5), grunge 6 (0..5), blackAndWhite 6 filters, curves 7 presets + custom spline points, portrait 4 presets.
- Use Android built-in `org.json` (no extra JSON lib). Vendor `tools.json` + 4 samples into `app/src/main/assets/`.

---

## Phase 1 — Audit (`MIGRATION_SPEC.md` + `AGENTS.md`)
- [x] P1.1 `MIGRATION_SPEC.md` written (45,637 B, 631 lines, 15 sections: identity, screens, tokens/geometry, 33 tools, shader utils, per-tool maths, stack/history, import, export, gestures, renderer behaviour, Expo gaps, acceptance criteria)
- [x] P1.2 `AGENTS.md` created (hard rules, build commands, device notes, working style)

## Phase 2 — Scaffold & Compile Baseline
- [x] P2.1 Project scaffolded: root project `Softseed`, `:app`, package `app.softseed.editor`, `minSdk=33`, `compileSdk=36`, `targetSdk=36`
- [x] P2.2 AGP 9.0.1 / Gradle 9.1.0 / Kotlin 2.3.20 / Compose BOM 2026.03.01; no `org.jetbrains.kotlin.android` plugin
- [x] P2.3 Release R8 flags set (`isMinifyEnabled=true`, `isShrinkResources=true`) — `proguard-rules.pro` created in P2.5.2
- [x] P2.4 Dark theme scaffold (`Color.kt`, `Theme.kt`, `Type.kt`), edge-to-edge `MainActivity`, minimal deps
- [x] P2.5 Baseline debug APK built (61,810,901 B, verified on disk 2026-12-18 15:58:32)

## Phase 2.5 — Pre-Flight Hygiene & Config Fixes
- [x] P2.5.1 Create `PROGRESS.md` (handoff block, checklists, 33-tool matrix, decision/bug log)
- [x] P2.5.2 Create `app/proguard-rules.pro` (safe keep rules; R8 release builds succeed)
- [x] P2.5.3 Attach debug-keystore signing to `release` buildType (`assembleRelease` installable on OPPO)
- [x] P2.5.4 Fix `AGENTS.md` build/run commands (`:app@debug` / `:app@release`, wireless adb install + monkey, no piping)
- [x] P2.5.5 Add 3 tokens to `Color.kt` (`SsAccentSoft`, HUD border `#2E2E2E`, loupe border `#F5B800`); add `android:screenOrientation="portrait"`; replace launcher icon with amber seed vector on black; vendor `tools.json` + 4 samples into `app/src/main/assets/`
- [x] P2.5.6 Verify `.\gradlew.bat :app:assembleDebug --console=plain`, update tracker, commit

## Phase 3 — GPU Image-Processing Engine (`engine/`)
- [x] P3.1 Core state/spec/history/math (`engine/model/`, `engine/math/`): `ToolSpec` loader (`org.json`) + `ToolCatalog`, `EditLayer`/`LayerMask`/`BrushStroke`/`SelectivePoint`, immutable `EditState` snapshots, `HistoryState` cap 50 + undo/redo, `addOrUpdateLayer`/`toggleLayerAt`/`removeLayerAt`, `snapWithMagnet` (web-exact), `StackSerializer` (drops 5 raster/landmark fields, regen ids, enabled default true), `CropMath` rect/rotate90/flip/straighten UV mapping, `Homography` perspective inverse, `Spline` monotone Hermite + combined RGBA8 LUT, `CurvePresets` (7), `Inpaint` (pure ARGB pixel core + Bitmap wrapper), `MaskRaster` (Bitmap brush strokes), `QuickLooks` (8) + `CanonicalSpecs` + Auto-wand presets. *Note:* `TextRaster` deferred to text tool wiring (P3.5 Batch C/P4.4).
- [x] P3.2 JVM unit tests (`app/src/test/kotlin/app/softseed/editor/`): 70 tests across `ToolSpecTest`, `ParamSnapTest`, `EditStateTest`, `StackSerializerTest`, `CurvePresetsTest`, `QuickLooksTest`, `SplineTest`, `HomographyTest`, `CropMathTest`, `InpaintTest`; `:app:testDebugUnitTest` 70/70 pass. (`testImplementation(libs.org.json)` added because android.jar stubs throw in local JVM tests.)
- [x] P3.3 Smart decode (`engine/io/`): `ImageDecoder` preview at 1920 px long edge (software allocator, `setTargetSampleSize` floor-ratio + exact fit scale, ARGB_8888, EXIF applied; aspect-mismatch guard for swap orientations) + `BitmapFactory` power-of-two fallback with `ExifInterface` read and web-identical 8-case affine orientation matrices; `ImageSource` (`ContentUri` / `Asset`) retained for export; `DecodedImage` with oriented full-res dims + `displayName`; `SamplePhotos` (Portrait, Landscape, Low-light, High-Contrast Sky); `DecodeMath`/`ExifTransform` JVM-tested (7 new tests, 77 total).
- [x] P3.4 AGSL pipeline infrastructure (`engine/gpu/`): `AgslSource` (common uniforms/functions + tool shader assembly: top-left coordinates, `.eval()` sampling, inline 9-tap blur, mask compositing), `AgslUtilityPasses` (passthrough, gaussBlur, downsample, brightPass, outputDither + split compare, overlayAlpha, maskComposite), `BlurChain` plan (radius > 6.5 halving, max 4 steps, min 16 px), `StackGeometry` (web-exact crop/expand output dims), `PreviewResolution` (384 px proxy scrubbing / 1920 px idle, never upscale), `PrefixKeys` + `LayerSplit` (prefix cache when ≥2 enabled layers), `AgslProgramCache` + `UniformWriter` + `RenderEffectChain`; 30 new JVM tests (107 total).
- [x] P3.5 Batch A (11 single-pass tools): `tuneImage`, `details`, `whiteBalance`, `color`, `colorGrade`, `curves`, `vignette`, `chromaticAberration`, `blackAndWhite`, `grainyFilm`, `frames` — AGSL shaders + uniform binders + JVM tests; `:app:testDebugUnitTest` (133 tests) + `:app:assembleDebug` verified.
- [x] P3.5 Batch B (13 styled/multi-pass/point tools): `retrolux`, `drama`, `noir`, `grunge`, `dehaze`, `tonalContrast`, `hdrScape`, `bloom`, `halation`, `glamourGlow`, `vintage`, `lensBlur`, `selective` — AGSL shaders + uniform binders + JVM tests (`ToolShadersBatchB.kt`); inline disc gathers replace web blur/pyramid FBOs (`blurDisc12/16`, `brightBlurDisc8`, `darkBlurDisc8`); `:app:testDebugUnitTest` (150 tests) + `:app:assembleDebug` verified.
- [x] P3.5 Batch C (final 9 geometry/raster/overlay tools): `crop` (Catmull-Rom bicubic + rotate90/straighten/flip), `perspective` (CPU inverse homography + inline smart-fill disc blur + 4 fillModes), `expand` (real padding + inner bounds + 3 fillModes + `ExpandSmartFill`), `brush` (`uBrushMask` BitmapShader + 4 modes + showMask), `healing` (patch overlay + `HealingPatch` via `Inpaint`), `portrait` (YCbCr mask + inline blur + `PortraitMask`/`PortraitMath`), `headPose` (local spherical warp forward + fixed-point inverse, `HeadPoseMath`), `text` (`TextOverlayRaster` Canvas + `uHasOverlay` overlay composite), `doubleExposure` (second image + 7 blend modes + mask); `UniformWriter : UniformSink`; unified `ToolShaderRegistry` (33 tools, no overlap); `CurvesLut` 256×1 LUT bitmap/cache + curves shader pixel-coordinate sampling; 15 new tests (165 total) + debug APK verified.
- [ ] P3.6 Full-resolution export (`engine/export/`): `HardwareRenderer` + `RenderNode` + `ImageReader` (`USAGE_GPU_SAMPLED_IMAGE | USAGE_GPU_COLOR_OUTPUT`) → `Bitmap.wrapHardwareBuffer` → software copy only at final encode; max-texture-size cap & tiling fallback; EXIF via `ExifInterface`; `MediaStore` `Pictures/Softseed` JPEG/PNG/WEBP 80/92/100; `FileProvider` share intent ("Edited with Softseed (<name>)"); verify tests + debug build, update tracker, commit

## Phase 4 — Compose UI, Gestures, Overlays & Export Flow
- [ ] P4.1 Theme/type/geometry + `EditorViewModel` (`EMPTY`/`IDLE`/`ACTIVE_TOOL`, draft preview, sheets, save-look dialog, compare flags, `splitCompareX`, export state, back handler)
- [ ] P4.2 EMPTY & IDLE screens (top bar, hero pill + 4 sample cards, GPU preview with pinch 1..5×/pan >1.02/double-tap 2.2×/hold eye, Styles strip 8 looks + custom), 10-tool quick strip, bottom tabs)
- [ ] P4.3 ACTIVE TOOL UI & gestures (`DialSlider` 41 ticks/3 px accent/thumb/default triangle/tabular accent value + haptic snap; stage vertical param sweep >12 px wrapping `round(dy/36)`, horizontal scrub ≥8 px `dx/max(220,w)`, 800 ms HUD; action bar cancel/param list/auto wand/add/reset/apply; zero-recomposition scrubbing)
- [ ] P4.4 Tool-specific controls & overlays (all hidden params: styles, filters, modes, fillModes, colors, 8 color bands, colorGrade 3×3 wheels, curves 7 presets + spline editor, doubleExposure picker + 7 blend modes, text editor/5 fonts/color, lensBlur/vignette focus ring, selective ≤8 points + loupe, crop box + thirds + ratios + rotate90 + flip, brush/healing canvas, draggable text, draggable split divider)
- [ ] P4.5 Sheets & import/export wiring (`ToolsSheet` 33 tools ALL/REFINE/FIX/STYLE + search + 4-col grid icons; `StackSheet`; `ExportSheet`; `PickVisualMedia(ImageOnly)`)
- [ ] P4.6 Verify `testDebugUnitTest` + `assembleDebug`, update tracker, commit, stop daemon

## Phase 5 — Release Build, On-Device Testing & Final Bug Audit
- [ ] P5.1 Build `.\gradlew.bat :app:assembleRelease --console=plain`; record debug vs release APK sizes
- [ ] P5.2 Install `app-release.apk` on OPPO A74 5G (`adb-ba010f09-tqBr2c._adb-tls-connect._tcp`), launch, cold start, check logcat for crashes/AGSL compile errors
- [ ] P5.3 Systematic 33-tool bug audit on device (sliders, presets, overlays, undo/redo, compare, apply); fix artefacts/uniform mismatches/dead controls until all 33 tools `[x]`
- [ ] P5.4 Real high-res photo test (12–48 MP via `adb push`), multi-layer stack + export JPEG/PNG/WEBP, verify full-res, EXIF orientation, zero OOM
- [ ] P5.5 Final cleanup: `softseed` git status clean, tracker final metrics + documented approximations, commit, `.\gradlew.bat --stop`

---

## 33-Tool Verification Matrix

| Tool ID | Category | AGSL Shader | Uniforms/Math Wired | UI Controls & Overlays | Preview Verified | Export Verified | Notes |
|---|---|---|---|---|---|---|---|---|
| tuneImage | REFINE | [x] | [x] | [ ] | [ ] | [ ] | inline disc blur |
| details | REFINE | [x] | [x] | [ ] | [ ] | [ ] | inline disc blur |
| dehaze | REFINE | [x] | [x] | [ ] | [ ] | [ ] | inline dark-channel + disc blur |
| tonalContrast | REFINE | [x] | [x] | [ ] | [ ] | [ ] | inline fine/coarse disc blur, skin protect |
| curves | REFINE | [x] | [x] | [ ] | [ ] | [ ] | 7 presets + spline editor; LUT texture input |
| whiteBalance | REFINE | [x] | [x] | [ ] | [ ] | [ ] | |
| color | REFINE | [x] | [x] | [ ] | [ ] | [ ] | 8 hue bands |
| colorGrade | REFINE | [x] | [x] | [ ] | [ ] | [ ] | 3×3 wheels |
| lensBlur | FIX | [x] | [x] | [ ] | [ ] | [ ] | radial/linear, inline disc blur, focus ring |
| vignette | FIX | [x] | [x] | [ ] | [ ] | [ ] | focus ring |
| selective | FIX | [x] | [x] | [ ] | [ ] | [ ] | ≤8 points + loupe, inline disc blur |
| brush | FIX | [x] | [x] | [ ] | [ ] | [ ] | 4 modes, eraser, showMask; `uBrushMask` BitmapShader |
| healing | FIX | [x] | [x] | [ ] | [ ] | [ ] | on-device inpaint via `HealingPatch`/`Inpaint`, patch overlay |
| portrait | FIX | [x] | [x] | [ ] | [ ] | [ ] | 4 presets, YCbCr mask via `PortraitMask` |
| crop | FIX | [x] | [x] | [ ] | [ ] | [ ] | bicubic straighten, rotate90, flip; overlay/ratios pending P4.4 |
| perspective | FIX | [x] | [x] | [ ] | [ ] | [ ] | 4 modes, 4 fillModes (black0 white1 mirror2 smart3) |
| expand | FIX | [x] | [x] | [ ] | [ ] | [ ] | 3 fillModes (smart0 mirror1 solid2), `ExpandSmartFill` |
| headPose | FIX | [x] | [x] | [ ] | [ ] | [ ] | face-box local warp + fixed-point inverse (`HeadPoseMath`) |
| grainyFilm | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 8 styles |
| bloom | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 4-level bright-pass disc pyramid |
| halation | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 3-level bright-pass disc pyramid |
| chromaticAberration | STYLE | [x] | [x] | [ ] | [ ] | [ ] | |
| glamourGlow | STYLE | [x] | [x] | [ ] | [ ] | [ ] | inline disc blur |
| vintage | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 12 styles |
| blackAndWhite | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 6 filters |
| hdrScape | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 4 styles, inline fine/coarse blur |
| doubleExposure | STYLE | [x] | [x] | [ ] | [ ] | [ ] | second image, 7 blend modes, mask |
| frames | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 6 styles |
| text | STYLE | [x] | [x] | [ ] | [ ] | [ ] | overlay raster (`TextOverlayRaster`), 5 mapped font families, 5 styles |
| retrolux | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 8 styles |
| drama | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 6 styles, inline disc blur |
| noir | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 6 styles |
| grunge | STYLE | [x] | [x] | [ ] | [ ] | [ ] | 6 styles |

Legend: columns are ticked only after the code compiles, runs, and visibly alters preview/export pixels.

---

## Decision & Bug Log

- **2026-12-18 — Spec/count mismatches.** `softseed/android` `STYLE_COUNTS` under-counts (grainyFilm 7, retrolux 4, noir 5, grunge 5, curves 4) vs canonical `shared/shaders` (grainyFilm 8, retrolux 8, noir 6, grunge 6, frames 6, vintage 12, hdrScape 4, drama 6) and `web/src/ui/CurvesEditor.tsx` (7 presets). Use canonical counts above; never copy the old counts.
- **2026-12-18 — Fill-mode int mappings differ by tool.** `perspective`: smart=3, mirror=2, white=1, black=0. `expand`: smart=0, mirror=1, solid=2. Verified in `legacy-rn/src/gl/NativePipeline.ts` (`fillMap`) and `MIGRATION_SPEC.md §6`.
- **2026-12-18 — Expo gaps to implement on-device.** Expo passed through `brush`, `healing`, `portrait`, `headPose`, `text`; `curves` preset inert; `doubleExposure` broken; crop lacked overlay/ratios/rotate/flip; export was preview-resolution. Port implements all for real (see Phase 3/4 tasks).
- **2026-12-18 — AGSL translation constraints.** GLSL ES 3.00 shaders in `softseed/shared/shaders` use `#include "common-utils.glsl"`, `texture()`, `vUv` varying, and `uTex`/`uTileBounds` uniforms from the GLES3 renderer. AGSL requires `half4 main(float2)`, `uniform shader` sampled with `.eval()`, and inlined helpers. Re-derive every shader with the same math; no shared GLSL can be compiled verbatim.
- **2026-12-18 — Env quirk reminders.** `android build` bare fails on root (use `:app@debug`/`:app@release` or gradlew `:app:assembleDebug`); piping build output hangs the daemon; `:app:stripDebugDebugSymbols` notice for `libandroidx.graphics.path.so` is harmless; `android run :app` returned silently on wireless device (use adb install + monkey or `--device=<serial>`).
- **2026-12-18 — Phase 2.5 hygiene.** `PROGRESS.md` created; `proguard-rules.pro` was missing while referenced in release config; release build had no signing config.
- **2026-12-18 — P3.1/P3.2 engine core decisions.** Params are stored as immutable `JsonMap` trees (normalized Doubles from `org.json`) so deep copies/undo snapshots are cheap; `org.json` only at asset/serialization edges. Test-only `org.json:json:20240303` dependency added for JVM tests (main APK keeps Android's built-in `org.json`). `MaskRaster`/`Inpaint` Bitmap helpers live in main; pixel-level Inpaint has a pure ARGB core for JVM tests. `TextRaster` still pending for the Text tool. Note Kotlin block comments nest, so never write `/*` inside KDoc (e.g. glob paths).
- **2026-12-18 — P3.4 GPU conventions.** All AGSL shaders use top-left pixel coordinates (`fragCoord / uSize` = web UV with no Y flip) because Android bitmaps and AGSL `RuntimeShader` agree on top-down rows; texture inputs are `uniform shader` sampled with `.eval()` and aux bitmaps use `BitmapShader` at identity scale in the same coordinate space. Mask compositing (optional painted mask, inverted flag, show-overlay red `#F2332E` at 52% alpha) is folded into each tool shader through the shared `applyMaskComposite(base, edited, uv)` helper so layers stay one RenderEffect per tool. `PreviewResolution` caps scrubbing at 384 px long edge and idle at 1920 px (1280–2048 window), never upscaling; `StackGeometry` applies crop/expand dimension changes (rotate90 odd swaps, crop min span 0.05, expand adds percentages) before capping. Prefix cache keys include source key, source dimensions and the JSON of every prefix layer's id/tool/params/mask/enabled; used when ≥2 enabled layers exist (all but the last enabled layer).
- **2026-12-18 — P3.3 decode choices.** Preview long edge = 1920 px (`ImageLoader.DEFAULT_PREVIEW_LONG_EDGE`), software ARGB_8888. ImageDecoder sample = floor(longEdge/1920) (never below the cap) then exact `fitLongEdge` scale; BitmapFactory fallback = power-of-two sample that stays ≥ cap. EXIF orientation matrices are explicit affine values (same matrices as `web/src/math/exif.ts`, converted to Android Matrix ordering) with unit tests for all 8 orientations. Sample cards order/labels match legacy `App.tsx`: Portrait, Landscape, Low-light, High-Contrast Sky. Source `ImageSource` kept in `DecodedImage` for full-res export (P3.6).
- **2026-12-18 — P3.5 Batch A complete.** 11 single-pass tools implemented with AGSL shaders, uniform binders, and JVM tests. Shaders use inline disc blur approximations (`blurDisc8`) for tools that need blur (tuneImage, details) since AGSL cannot fork multi-pass in one RenderEffect. All 133 tests pass (107 existing + 26 new Batch A tests). Debug APK builds successfully.
- **2026-12-19 — P3.5 Batch B complete (multi-pass approximations).** 13 tools (`retrolux`, `drama`, `noir`, `grunge`, `dehaze`, `tonalContrast`, `hdrScape`, `bloom`, `halation`, `glamourGlow`, `vintage`, `lensBlur`, `selective`) implemented in `ToolShadersBatchB.kt` with exact web uniform defaults and shader math. Because one RenderEffect pass cannot fork original+blurred textures, web blur FBOs are replaced with golden-angle disc gathers against `uTex`: `blurDisc8/12/16` for Gaussian blurs, `brightBlurDisc8` for bright-pass pyramid levels (bloom 8/16/32/64 px from passRadius 4.0; halation 9/18/36 px from passRadius 4.5), and `darkBlurDisc8` (average per-pixel min channel) for dehaze's 3×3 dark-channel + blur chain. Coordinates stay top-left: `lensBlur.uCenter` = `(centerX, centerY)` (web sends `1 - centerY` to its GL shader) and `selective` points use top-left `y` directly. `halation.uHueShift` keeps web's `/30` divisor (not `/100`). `skinProbability`/`tonalContrast` mid-tone weights square explicitly instead of `pow(x, 2.0)` to avoid undefined negative-base pow. All 150 tests pass (133 + 17 new Batch B tests); debug APK builds.
- **2026-12-19 — P3.5 Batch C complete (all 33 shaders registered).** `ToolShadersBatchC.kt` implements the 9 remaining tools with `ToolShaderRegistry` as the unified 33-tool lookup (11 + 13 + 9, disjoint ids, shader keys `tool:<id>`). Auxiliary bitmaps are `uniform shader` inputs sampled in bitmap pixel space (`uv * size`), and every optional aux has a presence flag (`uHasBrush`, `uHasPatch`, `uHasMask`, `uHasOverlay`, `uHasSecond`, `uHasLut`) so an unbound texture degrades to `base` instead of sampling garbage. Curves LUT: fixed Batch A's `uLutTex` lookup to sample BitmapShader pixel coordinates `(c*255+0.5, 0.5)` and added `CurvesLut`/`CurvesLutCache` for the 256×1 ARGB bitmap. `ToolShadersBatchC` details: crop keeps the exact 4×4 Catmull-Rom weights and rotate90/straighten/flip mapping; perspective uniforms are the CPU inverse homography (column-major 9 floats) and smart fill uses inline `blurDisc12` at `max(8, min(w,h)*0.025)`; expand uniforms use `ExpandMath` exact per-side pixel pads; brush/DE mask/inpaint/patch reuse `MaskRaster`/`Inpaint`; Portrait uses `PortraitMath` Gaussian YCbCr gate and skin-moment face estimate (no ML), with RGB mask R=skin G=spotlight B=eyes; headPose forward warp matches web vertex shader, inverted per pixel with 5 fixed-point iterations (CPU reference `HeadPoseMath` tested with 12 iterations); doubleExposure maps the 7 blend names to 0..6 (screen=6) and rebuilds web GL bottom-up UVs before sampling the top-down second bitmap. Text overlay uses Android `Canvas`/system families mapped from the 5 web fonts (Inter→sans-serif, Playfair Display→serif, Space Mono→monospace, Caveat→cursive, Bebas Neue→sans-serif-condensed); font metrics may differ a few px from web. Documented approximations: Inpaint/ExpandSmartFill are Telea-style diffusion (soft on large holes), portrait face box is heuristic, headPose uses pixel fixed-point inverse rather than a 24×24 vertex mesh. 15 new tests, 165 total; debug APK builds. Matrix tool rows now have AGSL+math ticked; preview/export verification waits for P3.6/P5.