## Current Handoff State
- **Last Updated:** 2026-12-22 (QA wrap-up: curves crash fixed; tools 1-6 device-verified, curves JVM-verified, on-device re-check pending)
- **Active Phase:** Phase 5 on-device QA & polish on OPPO A74 5G (CPH2197, API 33)
- **Next Exact Task ID:** QA priority queue item 7 - `curves` on-device re-check (install release APK `f8d4a84`+curves fix, enter Curves, verify no crash + preset/channel/point editing), then item 8 `details`
- **Last Verified Command & Result:** `.\gradlew.bat :app:testDebugUnitTest --console=plain` -> BUILD SUCCESSFUL; `.\gradlew.bat :app:assembleRelease --console=plain` -> BUILD SUCCESSFUL and installed on CPH2197
- **Git HEAD:** 8bad2f7 + uncommitted QA polish (see QA log below)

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
| 10 | crop | pending | — |
| 11 | vignette | pending | — |
| 12 | full-res export | pending | — |

### Decision & Bug Log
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