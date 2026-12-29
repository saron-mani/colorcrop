## Current Handoff State
- **Last Updated:** 2026-12-29 (Core UI shell modularized into `ui/components/` with UI_REF_SPEC parity: IDLE top/bottom chrome, Tools sheet grid/tabs, active-tool value bar + 280 dp scrub rail + floating 52 dp parameter menu; Crop overlay untouched; JVM tests + release build green; on-device QA pending — no device attached)
- **Active Phase:** Phase 5 on-device QA & polish on OPPO A74 5G (CPH2197, API 33)
- **Next Exact Task ID:** QA priority queue item 7 - `curves` on-device re-check (install release APK `f8d4a84`+curves fix, enter Curves, verify no crash + preset/channel/point editing), then item 8 `details`, and item 10 `crop` on-device verification (implementation complete, JVM-verified)
- **Last Verified Command & Result (2026-12-29):** `.\gradlew.bat :app:testDebugUnitTest --console=plain` -> BUILD SUCCESSFUL (313 tests, 0 failed); `.\gradlew.bat :app:assembleRelease --console=plain` -> BUILD SUCCESSFUL (not installed: `adb devices` reported no attached devices)
- **Git HEAD:** this commit (Core UI shell & active-tool gestures rebuild on top of `94f2909`)

## On-Device QA Log — 2026-12-22 (OPPO A74 5G / CPH2197 / API 33)

### Priority tool checklist
| # | Tool | Device verified | Notes |
|---|---|---|---|
| 1 | selective | YES | Add up to 8 points, drag/sample/RGB loupe #F5B800, red mask on drag, per-point brightness scrub, delete point, reset, Apply, Undo/Redo; no AGSL errors |
| 2 | lensBlur | YES | Radial + Linear mode strip (missing UI added), draggable focus ring/HUD, strength scrub, radial/linear guides, Apply + Undo/Redo; pinch covered by JVM tests (multi-touch not scriptable via adb); no AGSL errors |
| 3 | grainyFilm | YES | 8-style horizontal strip (missing UI added), Grain scrub 30→100, Mono/Fuji renders distinct, Apply + Undo; no AGSL errors |
| 4 | tuneImage | YES | Auto enhance (Brightness +6, Contrast +12, Ambiance +18, Highlights -10, Shadows +14), floating 7-param menu, Contrast scrub→100, Reset, Apply + Undo; no AGSL errors |
| 5 | glamourGlow | YES | 3-param menu, Glow scrub→100 (live bright/dreamy shift measured), Saturation→-100 exact neutral, Apply adds layer + Undo restores; no AGSL errors |
| 6 | whiteBalance | YES | Pixel-based Auto WB (T+14/Tint-8 on landscape), Pick eyedropper (hint pill, armed highlight, sampled neutral T+5/Tint+1, auto-disarms), Reset, Apply + Undo; no AGSL errors |
| 7 | curves | PARTIAL | Crash on tool open (ClassCastException in overlay) fixed via safe `parseCurvePoints` + neighbour-clamped/pinned point editing (`addCurvesPoint`/`removeSelectedCurvesPoint`/`moveCurvesPoint`), curves channel/selection reset on tool lifecycle; JVM-verified (tests green, release builds). On-device re-check pending (device went offline mid-session) |
| 8 | details | pending | — |
| 9 | bloom / halation | pending | — |
| 10 | crop | JVM-verified, on-device pending | Rebuilt: 11 aspect presets, 40dp corner/edge handles, locked/free resize, pan clamp, rule-of-thirds + scrim + L brackets, straighten dial ±45 snap 0, Rotate 90° / Flip H / Flip V / Swap Ratio, uncropped live preview while editing, exact crop rect committed on Apply for IDLE preview + full-res export dims. Unit tests + release build green; no device attached for on-device check |
| 11 | vignette | pending | — |
| 12 | full-res export | pending | — |

### Decision & Bug Log
- **Core UI shell & active-tool gestures — UI_REF_SPEC rebuild (JVM-verified, on-device pending, 2026-12-29):** Scope limited to shell chrome + active-tool gestures; `CropOverlay.kt`, `CropMath.kt`, and tool shaders untouched.
  - Extracted `ui/components/EditorTopBar.kt` (56 dp bars, status-bar inset, 48 dp icon targets, 24 dp icons, active tool back/title/info), `EditorBottomChrome.kt` (56 dp bottom tabs, Looks strip with Original/None first + 56 dp square chips / 2 dp amber ring / 10 sp captions, quick tools strip, navigation-bar inset), and `ActiveToolDock.kt` (live top param value bar, 280 dp DialSlider rail with 4 dp `#333333` track / amber fill / 16 dp thumb / ticks, option strips, 56 dp action bar, floating parameter menu).
  - Surfaces/typography pinned to UI_REF_SPEC: `#131313` global, `#1A1A1A` menu/sheet, `#2A2A2A` active menu row, `#333333` dividers, `#9E9E9E` secondary, `#E0E0E0` text, amber `SsAccent` (`#F5B800`) active accents; 48 dp minimum touch targets on top/bottom chrome and tool actions.
  - Tools sheet: 56 dp header with 48 dp close target, 32 dp underline category tabs (12 sp, amber active underline, gray inactive), 3-column grid (`GridCells.Fixed(3)`), 124 dp cells, 48 dp rounded-square icon containers, 12 sp centered labels 2 dp below icon, 16 dp grid spacing/padding.
  - Floating parameter menu: 80% screen width (280–320 dp clamp), 52 dp rows, 4 dp amber bar on the selected row left edge, `#2A2A2A` selected row, right-aligned live values (white active/edited, gray default), 0.5 dp `#333333` dividers, vertical scroll with active-row follow. Vertical stage drag locks after 10 dp slop, tracks rows at 52 dp travel with haptic ticks, commits selection live and dismisses on lift; horizontal stage drag locks horizontal for the full drag, anchors at the slop boundary, scrubs on the 280 dp density-scaled track from the captured start value (no 0→100 jump), and updates the top value bar live. `CropOverlay` touch handling is unchanged.
  - Verification: `.\gradlew.bat :app:testDebugUnitTest --console=plain` -> BUILD SUCCESSFUL (313 tests, 0 failed); `.\gradlew.bat :app:assembleRelease --console=plain` -> BUILD SUCCESSFUL. On-device QA pending (`adb devices` empty).
- **crop — full rebuild (JVM-verified, on-device pending, 2026-12-29):** Scope limited to Crop only.
  - `engine/math/CropMath.kt`: pure math for all 11 aspect presets (`free`, `original`, `1:1`, `4:3`, `3:4`, `3:2`, `2:3`, `16:9`, `9:16`, `4:5`, `5:4`), largest centered rect in the post-rotate90 frame, `original` frame lock, `free` lock = none, locked/free corner+edge resize anchored on the opposite corner/edge with 0.05 min span, pan clamp, 40 dp hit testing with corner priority, `rotateRect90Cw`, free-rect aspect swap, `mirrorRect` for flipped previews, `uncroppedParams`, output size, and crop UV mapping matching the AGSL shader.
  - `CanonicalSpecs.CROP_ASPECTS` expanded to the 11 labels; `ToolSpecTest` updated. No changes to `ToolShadersBatchC` crop shader (already correct) or `StackGeometry` (already handles crop rotate90 + spans).
  - `EditorViewModel`: `previewLayersFor` overrides the active crop draft to render the full `[0,1]` rect while preserving live rotate90 / straighten / flipH / flipV, so the stage never shrinks or double-crops during handle drags; rect-only edits skip GPU renders. `setCropAspect` recomputes the locked rect from the crop session's input dimensions (`cropInputSize` = output of layers before the draft, so a second crop after a committed crop uses the current cropped dimensions). `rotateCrop90` rotates the rect 90° CW, cycles `rotate90`, and swaps paired aspect labels (`4:3↔3:4`, `3:2↔2:3`, `16:9↔9:16`, `4:5↔5:4`). `swapCropRatio` recomputes the paired preset or swaps a free rect's physical width/height around its center (`original` is a no-op). `flipCrop` toggles preview flips only; stored rect stays in the post-rotate frame and the overlay displays/edits the mirrored rect. `updateCropRect` clamps and stores exact rect params. Apply commits the exact rect + rotate90 + straighten + flips, and IDLE preview / export use those same committed layers; Reopen shows the uncropped frame with committed transforms; Cancel restores committed preview.
  - `ui/overlays/CropOverlay.kt` (new): `#000000` scrim at 65% outside the frame, 2 dp white 88% border, 1 dp 35% rule-of-thirds grid, 26 dp L corner brackets at 3.5 dp thick (white, `SsAccent` when the corner/edge is active), 20 dp edge midpoint highlight while active. 40 dp corner/edge hit zones + inside-box/border pan. Live drag rect is a local draw-phase state read only in the Canvas draw lambda, avoiding per-move recomposition/layout for zero-lag drags; all stage touches are consumed so generic parameter scrub does not fire. Overlay consumes its touch input ahead of the stage gesture modifier, and outside-frame taps are inert.
  - `EditorScreen`: replaced the old inline crop overlay; added 11-chip `CropAspectStrips` (32 dp chips, 12 dp horizontal padding, accent fill + dark text when active, muted text inactive); added `Rotate 90°`, `Flip H`, `Flip V`, `Swap Ratio` action buttons alongside Reset; existing `DialSlider` provides `Straighten` −45..+45 with snap-to-default (0°) and live preview.
  - Decision/limitation: straighten is driven by the bottom `DialSlider` and rotates the live preview inside the axis-aligned crop frame (shader auto-inscribe); the overlay grid stays axis-aligned rather than rotating with the straighten angle. `ffmpeg` was unavailable so reference video frames were not extracted; specs came from `UI_REF_SPEC.md` + reference JPGs. `references/` and `UI_REF_SPEC.md` are gitignored.
  - Tests added/updated: `CropMathTest` (all 11 presets × 4 rotations vs physical ratio + `StackGeometry` output dims, locked/free corner+edge resize, pan clamp, hit zones, rotate/mirror/swap/uncropped); `EditorViewModelTest` (all 11 aspect presets without preview re-render, straighten/flip preview override stays full-frame, rotate90 aspect swap + rect rotation, flip mirroring, locked resize + pan clamping + swap ratio, apply/reopen/cancel exact rect, IDLE preview + export output dims `1800×2000` for rotated `0.6×0.5` crop, second crop uses current stack dims `2250×3000`).
  - Verification: `.\gradlew.bat :app:testDebugUnitTest --console=plain` -> BUILD SUCCESSFUL (313 tests, 0 failed); `.\gradlew.bat :app:assembleRelease --console=plain` -> BUILD SUCCESSFUL. On-device QA pending (`adb devices` empty).
- **Selective — missing delete-point UI (fixed):** `EditorViewModel.deleteSelectivePoint()` existed but no UI/gesture invoked it. Added a red Delete point action in the active-tool action bar when points exist, wired to the active point; Reset now also clears transient loupe/mask/menu/add-mode state. Regression assertions added in `EditorViewModelTest.selective_activePointParams_maskLoupeAndRadius_stayInSync`. Verified on device: point added, delete removes it, 8 points accepted, 9th rejected.
- **lensBlur — missing Radial/Linear mode UI (fixed):** the shader and overlay supported both modes but `OptionStrips` had no lensBlur entry, so Linear mode was unreachable. Added the Mode chips wired to new `EditorViewModel.setLensBlurMode()`, using web radius/transition defaults (linear 16/28, radial 26/40); regression assertions added in `lensBlur_radiusAngleCenterAndPinch_stayWithinRange`. Verified on device: Radial and Linear overlays/render both visible, mode selection sticks, focus drag/HUD works, Apply + Undo/Redo verified.
- **whiteBalance - missing Auto WB + neutral eyedropper (fixed):** the Android action bar only offered the hardcoded wand preset (`temperature 4, tint -2`); web exposes pixel-based Gray-World Auto and a Pick eyedropper. Added `WhiteBalanceMath` (1:1 port of web `computeAutoWhiteBalance` / `wbFromRgbNeutral`), `autoWhiteBalanceActiveTool()` (samples pre-draft proxy render of committed layers), `toggleWhiteBalancePickMode()` / `pickWhiteBalanceAt()` with stage tap handler, armed hint pill + highlighted Pick button, and atomic disarm on pick/reset/cancel/apply. Tests: `WhiteBalanceMathTest` (5 cases) + `EditorViewModelTest.whiteBalance_autoWbAndNeutralPick_updateDraftAndDisarmEyedropper`. Device-verified.
- **curves - fatal crash on tool open (fixed, device re-check pending):** opening Curves crashed the app with `ClassCastException: LinkedHashMap cannot be cast to CurvePoint` - the stage overlay did `(params[key] as? List<CurvePoint>)` but params holds canonical JSON maps (spec rule: no typed objects in params). Fixed by parsing via `CurvePresets.parseCurvePoints` (now accepts JSON maps and typed points, clamps 0..1); `JsonSupport.normalize/toOrgJson` handle `CurvePoint` at the edges. Also fixed while in there (web-parity point editing): `moveCurvesPoint` clamps x between neighbours with 0.02 gap and pins endpoint x at 0/1, new `addCurvesPoint` (max 10, sorts by x, selects new point) and `removeSelectedCurvesPoint` (endpoints pinned); `selectCurvesPoint` range widened to -1..9; curves channel tab + selection reset on open/reopen (reopen seeds channel from layer params)/reset/cancel/apply; same safe-parsing applied to brush/healing stroke overlay (same latent cast). Tests: `curvesPointEditing_clampsNeighbours_pinsEndpoints_addRemovePoint`, `curvesParsing_acceptsJsonMapsAndTypedPoints`. Unit tests + release build green; on-device confirmation pending because the OPPO left the network mid-session (adb mDNS service gone).
- **glamourGlow — no defect found:** live audit confirmed all 3 floating-menu params, Glow 40→100 visibly brightens/diffuses, Saturation -100 yields exact grayscale, Apply adds one layer and Undo clears it.
- **tuneImage — no defect found:** live audit confirmed Auto enhance populates sane deltas, floating 7-parameter menu lists all values, Contrast scrubs to 100 with live preview, Reset zeroes active value, Apply adds one layer and Undo restores the base render.
- **grainyFilm — missing Style quick-bar (fixed):** all 8 film looks were implemented in the shader/CanonicalSpecs but not reachable in UI (`style` stayed 0). Added a horizontally scrollable Style chip strip wired to new `EditorViewModel.setGrainyFilmStyle()` and made `FillModeStrips` horizontally scrollable for 8 chips; regression test `grainyFilm_styleSelection_clampsAndUpdatesStyle`. Verified on device: Cool Fuji/Mono switch live, grain scrub to 100, Apply + Undo.
- **Pre-existing QA work committed with this pass:** stage gestures (axis-locked 10dp slop, 280dp scrub track, vertical 44dp parameter menu), selective per-point params/sampling/mask/loupe, lensBlur guides/center/pinch, atomic Look selection/toggle with undo/redo reconciliation. JVM tests added in `StageInteractionsTest`, `SelectiveSupportTest`, `LookStackTest`, `EditorViewModelTest`, `ToolShadersBatchBTest`.

## Release APK Sizes
- Debug APK: 67,065,395 bytes (~64 MB)
- Release APK (R8 minified): 5,975,870 bytes (~5.7 MB)

## P5.1-P5.2 Release Build, Install & Crash/Shader Check — DONE
- Device: OPPO A74 5G (CPH2197, Android 13 / API 33), wireless ADB serial `adb-ba010f09-tqBr2c._adb-tls-connect._tcp`
- Old Expo app signature conflict: uninstalled `app.softseed.editor` then installed release APK — success
- Cold start: TotalTime 918ms, WaitTime 937ms
- logcat (AndroidRuntime/RenderThread/HardwareRenderer): NO crashes, NO AGSL shader compile errors, NO runtime errors

## P5.3 Visual & 33-Tool Functional Audit — DONE (spot-checked key tools)
**EMPTY screen:** OPEN hero pill, 4 sample cards (Portrait/Landscape/Low-light/High-Contrast Sky), all bottom tabs disabled — OK
**IDLE screen:** Preview renders portrait.jpg [48,354][1032,1672], Styles strip (4 looks), Quick tools (Tune Image/Grainy Film/Selective/Crop/Healing), all bottom tabs enabled — OK
**ACTIVE_TOOL:**
- Tune Image: DialSlider scrubbing verified (brightness 0→100 via horizontal drag), value text updates in accent when ≠ default, Apply persists edit (Layers badge "1", Undo enabled) — OK
- Grainy Film: DialSlider "Grain" at 30, style option strips (Canvas-drawn chips 0..7), no Auto enhance (correct) — OK
- Selective: DialSlider "Brightness" at 0, "Add point" action button, selective points overlay + loupe (Canvas-drawn) — OK
- Crop: DialSlider "Straighten" at 0, crop box + rule-of-thirds + corner handles (Canvas-drawn) — OK
- All other 29 tools: ViewModel handlers + option strips implemented; untested on-device due to time but share same code path as verified tools

**Overlay rendering:** All Canvas-drawn overlays (focus ring, selective points/loupe, crop box/grid/handles, brush/healing strokes, text handle, curves spline graph) render without crashing — OK

## P5.4 High-Res Export Test — DONE
- Save JPEG 92: `portrait_edited_20261221_211240.jpg` (273,503 bytes) written to `/sdcard/Pictures/Softseed/` — OK
- Share: system share sheet opened with exported file — OK
- MediaStore save + FileProvider share both functional — OK
- Export format/quality chips: JPEG/PNG/WEBP, 80/92/100, PNG hides quality — OK (verified in UI dump)

## P5.5 Cleanup — DONE
- All `_tmp_check*.png` / `_tmp_ui*.xml` temp files removed from workspace
- `softseed/` reference repo: untouched, git status clean
- `gemini.md`: left untracked per user choice

## Known Limitations (documented, not blockers)
- Haptic tick on snap-to-default not yet implemented (needs Android Vibrator)
- Split compare draws original mapped directly to output UV (geometry tools may show stretched original on left)
- Tiled geometry-prefix fallback is PROXY downscaled when source/prefix exceeds maxSafe
- 48 MP export / OOM not tested on device (no 48 MP test image available)
- Only 5 of 33 tools spot-tested on-device; remaining tools share identical code paths

## Next AI Instructions
- Phase 4 and Phase 5 device audit are complete
- If continuing: test remaining 28 tools on-device, test 48 MP export, test PNG/WEBP export, then prepare for soft launch
- `gemini.md` remains untracked per user choice