# MIGRATION_SPEC — Softseed (Expo/React Native) → native Kotlin + Compose

Audit of the **existing** app, taken 2026-12-18. Source read end-to-end:

| Source | What it contributes |
|---|---|
| `softseed/legacy-rn/App.tsx` (1712 lines) | Whole UI: top bar, stage, bottom bars, sheets wiring, gestures, looks, export |
| `softseed/legacy-rn/src/store/useMobileStore.ts` | Editor state machine (tool session, history, looks, compare) |
| `softseed/legacy-rn/src/gl/NativePipeline.ts` (1019 lines) | The actual mobile GPU renderer — which tools really render and with what uniforms |
| `softseed/legacy-rn/src/components/*.tsx` | `ToolsSheet`, `StackSheet`, `ExportSheet`, `NativeDialSlider` |
| `softseed/web/src/state/stack.ts`, `math/snap.ts`, `math/spline.ts`, `math/homography.ts`, `math/exif.ts` | Shared stack model, magnetic snapping, curve LUT, perspective math, EXIF |
| `softseed/web/src/tools/registry.ts` → `softseed/shared/spec/tools.json` | Canonical tool/param definitions (33 tools) |
| `softseed/shared/shaders/*.glsl` | Canonical per-tool math (GLSL ES 3.00) |

Nothing in `softseed/` is modified by this migration. This document lives in the new sibling project.

---

## 1. App identity

| Item | Value |
|---|---|
| Display name | **Softseed** |
| Proposed package / applicationId / namespace | `app.softseed.editor` (matches `legacy-rn/app.json` `android.package` and `ios.bundleIdentifier`) |
| New project folder | `..\SoftseedKotlin` (sibling of `softseed`, i.e. `C:\Users\saron\Documents\Code\antigravity\SoftseedKotlin`) |
| compileSdk / targetSdk | 36 / 36 |
| minSdk | 33 (AGSL `RuntimeShader` + `HardwareRenderer` offscreen export) |
| Language / UI | Kotlin only, Jetpack Compose + Material 3 |
| Orientation | portrait (as `app.json`) |
| Theme | dark only (`userInterfaceStyle: "dark"`, `backgroundColor: "#000000"`); status bar light-on-dark |
| Icon | procedural "soft seed" glyph, amber `#F5B800` on black (must not reuse any third-party asset) |
| Privacy | fully on-device; no analytics, no network, no INTERNET permission |

If the OPPO test device still has the Expo build installed, the same applicationId will replace it — that is intended. Fallback id if both must coexist: `app.softseed.native`.

---

## 2. Screens & navigation flow

The Expo app is **one screen** (`SoftseedEditor`) plus four modal surfaces. There is no router and no tab bar of screens; "navigation" is a state machine. The Kotlin port keeps that shape: single `MainActivity`, one `EditorScreen` composable, sheet state in a ViewModel.

```
┌──────────────────────────────────────────────────────────────┐
│ EditorScreen (always mounted)                                │
│                                                              │
│  A. EMPTY state (photo == null)                              │
│     top bar: [OPEN] … (undo/layers/redo/split/eye disabled)  │
│     stage:  [ + Open Photo ] hero pill                       │
│             "Or test a sample photo:"                        │
│             2×2 grid of 4 sample cards (thumb + label)       │
│     bottom: Styles strip hidden, quick tools hidden          │
│                                                              │
│  B. IDLE state (photo != null, no active tool)               │
│     top bar: [OPEN]  undo · layers(+badge) · redo ·          │
│                       split-compare · hold-to-compare        │
│     stage:  fitted canvas (GPU preview) + pinch/pan/2×tap    │
│     bottom: [Styles strip] (optional, toggled)               │
│             horizontal quick-tool strip (10 tools)           │
│             bottom tabs: Styles | ▲ Tools | Export           │
│                                                              │
│  C. ACTIVE TOOL state (activeTool != null)                   │
│     top bar: ● (blue dot) + tool name …  eye · undo · redo · │
│              split-compare                                   │
│     stage:  canvas + tool overlay                            │
│             · lensBlur/vignette: draggable focus ring        │
│             · selective: up to 8 numbered points + loupe     │
│             · showParamMenu: full-width param list overlay   │
│             · HUD pill (label + value) while scrubbing        │
│     bottom: DialSlider (ruler + value + param pill)          │
│             action bar: ✕ cancel · [param list] [auto] [Add] │
│             [reset] · ✓ apply                                │
│                                                              │
│  Sheets (over editor, scrim tap closes)                      │
│   · ToolsSheet  — 33 tools, ALL/REFINE/FIX/STYLE, search      │
│   · StackSheet  — layer list (newest first), undo/redo,       │
│                   copy/paste stack, save as look, per-layer   │
│                   enable/disable, edit, delete, "Original"    │
│   · ExportSheet — Save / Save a copy / Share + format+quality │
│   · Save-Look dialog — name input, Cancel/Save               │
└──────────────────────────────────────────────────────────────┘
```

Transitions:
- `setPhoto` (pick/sample) → idle, history reset, compare off.
- `openTool(id)` → active tool with `createDefaultParams()`, `editingLayerIndex = null`, `activeParamIndex = 0`.
- `reopenLayer(i)` → active tool seeded from `history.present[i]`, `editingLayerIndex = i`.
- `applyActiveTool` → push layer (new id, or reuse id when editing), history push, back to idle.
- `cancelActiveTool` → discard draft, back to idle.
- `resetActiveTool` → params back to defaults, stays in tool.
- Undo/redo → also closes the active tool.
- Back gesture: the Expo app sets `predictiveBackGestureEnabled: false` and handles no back press itself.
  Port behaviour (proposed, not observed): close sheet → cancel active tool → otherwise leave the screen.

---

## 3. Theme tokens (exact)

All values copied from `App.tsx` `StyleSheet.create` and the three sheet components.

### Colour
| Token | Hex | Used for |
|---|---|---|
| `accent` | `#F5B800` | primary accent, active tab/param, apply button, HUD value, thumbs, badge |
| `accentSoft` | `rgba(245,184,0,0.85)` | dial active bar |
| `accentDim` | `#252113` | export card icon circle background |
| `bg` | `#000000` | root, top bar, stage, active-tool bottom |
| `bgCanvas` | `#0A0A0A` | canvas letterbox box |
| `bgBottom` | `#080808` | bottom tab bar |
| `surface` | `#121212` | sheets, sample cards |
| `surfaceCard` | `#1B1B1B` | cards, center pills, tools trigger |
| `surfaceChip` | `#1D1D1D` | export chips |
| `surfaceRaised` | `#1E1E1E` | tool tab pills, search button |
| `surfaceIcon` | `#161616` | quick-tool icon circle, look card |
| `surfaceInput` | `#1C1C1C` | search input, tool icon circle |
| `surfacePrompt` | `#181818` | save-look dialog |
| `surfacePromptInput` | `#101010` | dialog input |
| `surfaceCloseIcon` | `#241414` | export close button |
| `border` | `#262626` | sheet top border, sample card border |
| `borderStrong` | `#303030` | tools trigger, search input |
| `borderSoft` | `#2B2B2B` | look card, param menu |
| `borderFaint` | `#191919` | idle bottom divider |
| `borderActive` | `#1C1C1C` | active-tool divider |
| `borderChip` | `#333333` | dialog input |
| `borderPill` | `#2C2C2C` | dial param pill |
| `borderClose` | `#484848` | tools sheet CLOSE button |
| `textPrimary` | `#FFFFFF` | titles, values |
| `textLabel` | `#E5E5E5` | cell labels, HUD label |
| `textTab` | `#BDBDBD` | bottom tab labels, param values |
| `textTabAlt` | `#C4C4C4` | tool tab labels |
| `textQuick` | `#C8C8C8` | quick-tool labels |
| `textMuted` | `#9E9E9E` | sample heading, muted value, dialog cancel |
| `textSub` | `#8F8F8F` | export card subtitle |
| `textHint` | `#7A7A7A` | search placeholder |
| `textDisabled` | `#4A4A4A` | disabled undo/redo/copy icons |
| `textDisabledSoft` | `#666666` | disabled layer eye |
| `danger` | `#F87171` | errors, delete, export close icon |
| `success` | `#22C55E` | custom look sparkle, Add-point pill |
| `successBg` | `#17261C` | Add-point pill background |
| `info` | `#38BDF8` | 8 px blue dot beside tool title |
| `selectPoint` | `#2563EB` | active selective point fill |
| `loupeCross` | `#EF4444` | loupe crosshair |
| `scrim` | `rgba(0,0,0,0.55)` tools / `0.68` export / `0.72` dialog | |
| `hudBg` | `rgba(15,15,15,0.86)` + border `#2E2E2E` | HUD pill |
| `menuBg` | `rgba(14,14,14,0.94)` + border `#2B2B2B` | param menu overlay |
| `hintBg` | `rgba(18,18,18,0.85)` | "Tap image to add point" |
| `loupeBg` | `rgba(20,20,20,0.86)` + border `#F5B800` | loupe |
| `pointBg` | `rgba(0,0,0,0.72)` + border `#FFFFFF` | inactive selective point |
| `tickMinor` | `#3F3F3F` / `tickMajor` `#6D6D6D` | dial ruler |
| `dialBg` | `rgba(0,0,0,0.92)` | dial container |

### Type scale / geometry
| Token | Value |
|---|---|
| Top bar | height 52, horizontal padding 14, right icon hit 34×34, layers 36×34 |
| Badge | 15×15, radius 8, 9 sp/800 |
| Tool title | 15 sp / 600 |
| Section heading | 16 sp / 700 |
| Body | 13–15 sp |
| Cell label | 11 sp, lineHeight 14 |
| Quick-tool label | 10 sp, item width 64, circle 38 |
| Micro | 9–10 sp / 700–800 |
| Bottom tabs | height 52, background `#080808` |
| Action bar | height 54, horizontal padding 16 |
| Cancel/Apply | 40×40 circle (apply filled accent, icon black) |
| Center pill | 34×34, radius 17 |
| Dial | container padding H18/V6; header row 8 gap; ruler height 38; ticks 41 (major every 5th, minor 8 px / major 15 px tall, 1.5 px wide); thumb 11 px dot with 1.5 px black ring; active bar 3 px tall, top 17; default marker 8×5 triangle at top 1 |
| Dial label pill | maxWidth 72 %, radius 999, border `#2C2C2C`, padding H10/V4, 13 sp/600 + 13 px ArrowUpDown icon in accent |
| Dial value | 14 sp / 700, tabular numerals, accent when ≠ default, muted when at default |
| Tool grid | 4 columns (25 %), cell padding V10/H4, icon circle 44 radius 22, 22 px icon |
| Tools sheet | maxHeight 78 %, radius 18 top, tabs pills 14/6, search input radius 10 |
| Stack sheet | cards, newest first, inline Edit/Delete when expanded |
| Export sheet | radius 18 top, card radius 12, icon circle 38 |
| Look card | min width 82, radius 10, padding 12/8, 11 sp name |
| Sample card | 140 wide, thumb 86 high, radius 10 |
| Empty hero | accent pill radius 999, padding 22/12, "Open Photo" 15 sp/700 |
| Radius scale | 6 (small btn), 8, 10, 12, 14, 18 (sheets), 999 (pills) |
| Spacing scale | 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24 |
| Elevation | none — flat surfaces separated by 1 px borders |

Icons: Lucide outline, strokeWidth 1.75. Compose equivalent: `androidx.compose.material.icons.outlined.*` (see §5 icon map).

---

## 4. Tool catalog (33) — parameters, ranges, defaults

Canonical source: `shared/spec/tools.json`. Every slider below is a dial parameter in the Expo UI, in registry order. "Hidden params" exist in `defaultParams` but have **no UI** in the Expo app (see §12); the port must expose them so no tool is inert.

Normalisation used by the renderer: almost every uniform is `value / 100`; exceptions noted per tool.

### REFINE (8)
| id | name | params (min…max, step, default) | hidden params |
|---|---|---|---|
| `tuneImage` | Tune Image | brightness −100…100/1/0 · contrast · saturation · ambiance · highlights · shadows · warmth | — |
| `details` | Details | structure −100…100/1/0 · sharpening 0…100/1/0 | — |
| `dehaze` | Dehaze | amount −100…100/1/0 | — |
| `tonalContrast` | Tonal Contrast | lowTones 0…100/1/0 · midTones 0…100/1/0 · highTones 0…100/1/0 · protectSkin 0…100/1/50 | — |
| `curves` | Curves | preset 0…6/1/0 | channel `"rgb"`, rgbPoints/rPoints/gPoints/bPoints `[{0,0},{1,1}]` |
| `whiteBalance` | White Balance | temperature −100…100/1/0 · tint −100…100/1/0 | — |
| `color` | Color | hue −100…100/1/0 · sat · lum | activeBand 0, hues/sats/lums = `[0×8]` |
| `colorGrade` | Color Grade | balance −100…100/1/0 · blending 0…100/1/50 · intensity 0…100/1/100 | shadows/midtones/highlights Hue/Sat/Lum = 0 |

### FIX (10)
| id | name | params | hidden params |
|---|---|---|---|
| `lensBlur` | Lens Blur | blurStrength 0…100/1/35 · transition 0…100/1/40 · vignette 0…100/1/0 · radius 5…80/1/28 · angle −90…90/1/0 ° | mode `"radial"`, centerX 0.5, centerY 0.5 |
| `vignette` | Vignette | outerBrightness −100…100/1/−35 · innerBrightness −100…100/1/0 · roundness 0…100/1/50 · feather 0…100/1/60 | centerX 0.5, centerY 0.5 |
| `selective` | Selective | brightness −100…100/1/0 · contrast · saturation · structure · radius 5…80/1/28 | activePoint 0, addMode true, showMask false, points `[]` (max 8) |
| `brush` | Brush | strength −100…100/1/30 · size 1…100/1/28 · flow 10…100/1/65 · hardness 0…100/1/35 | mode `"exposure"` (dodgeBurn/exposure/temperature/saturation), eraser false, showMask false, strokes `[]` |
| `healing` | Healing | size 4…80/1/22 | strokes `[]`, patchDataUrl null, patchBounds null |
| `portrait` | Portrait | faceSpotlight −50…100/1/20 · skinSmoothing 0…100/1/35 · eyeClarity 0…100/1/25 | preset 1 |
| `crop` | Crop | straighten −45…45/0.5/0 ° | left 0, top 0, right 1, bottom 1, aspect `"free"`, rotate90 0, flipH false, flipV false |
| `perspective` | Perspective | tiltX −45…45/1/0 ° · tiltY · rotate · scale −50…50/1/0 | mode `"tilt"`, fillMode `"smart"`, corners `[{0,0},{1,0},{1,1},{0,1}]` |
| `expand` | Expand | top 0…50/1/0 % · right · bottom · left | fillMode `"smart"`, solidColor `#ffffff`, smartFillDataUrl null |
| `headPose` | Head Pose | yaw −25…25/1/0 ° · pitch · roll · focalLength 20…100/1/60 | — |

### STYLE (15)
| id | name | params | hidden params |
|---|---|---|---|
| `grainyFilm` | Grainy Film | grain 0…100/1/30 · size 10…100/1/35 · styleStrength 0…100/1/65 | style 0 |
| `bloom` | Bloom | threshold 0…100/1/65 · intensity 0…100/1/45 · radius 10…100/1/55 · warmth 0…100/1/25 | — |
| `halation` | Halation | threshold 20…100/1/72 · intensity 0…100/1/50 · spread 10…100/1/50 · hueShift −30…30/1/0 | — |
| `chromaticAberration` | Chromatic Aberration | amount −100…100/1/30 · falloff 0…100/1/55 | — |
| `glamourGlow` | Glamour Glow | glow 0…100/1/40 · saturation −100…100/1/15 · warmth −100…100/1/15 | — |
| `vintage` | Vintage | strength 0…100/1/70 · brightness −100…100/1/0 · saturation −100…100/1/−10 · vignette 0…100/1/35 · blur 0…100/1/15 | style 0 (0…11) |
| `blackAndWhite` | Black & White | contrast −100…100/1/15 · brightness −100…100/1/0 · grain 0…100/1/15 | filter `"neutral"` (neutral/red/orange/yellow/green/blue) |
| `hdrScape` | HDR Scape | strength 0…100/1/45 · brightness −100…100/1/0 · saturation −100…100/1/20 | style 0 (0=Nature,1=People,2=Fine,3=Strong) |
| `doubleExposure` | Double Exposure | opacity 0…100/1/55 · scale 25…300/1/100 · rotation −180…180/1/0 | secondImageDataUrl null, blendMode `"screen"` (normal/lighten/darken/add/subtract/overlay/screen), tx 0, ty 0 |
| `frames` | Frames | width 0…100/1/35 · roundness 0…100/1/0 | style 0 (0=Clean,1=DoubleLine,2=Rounded,3=Polaroid,4=Film,5=Rough), color `#f5f4f0` |
| `text` | Text | opacity 0…100/1/95 · scale 20…300/1/100 · rotation −180…180/1/0 | text `"Softseed"`, font `"Inter"`, style 0, color `#ffffff`, x 0.5, y 0.5 |
| `retrolux` | Retrolux | brightness −100…100/1/0 · saturation −100…100/1/−10 · contrast −100…100/1/15 · lightLeaks 0…100/1/45 · scratches 0…100/1/30 · grain 0…100/1/25 | style 0 (0…7) |
| `drama` | Drama | strength 0…100/1/60 · saturation −100…100/1/−20 | style 0 (0…5) |
| `noir` | Noir | brightness −100…100/1/0 · wash 0…100/1/25 · grain 0…100/1/30 · strength 0…100/1/75 | style 0 (0…5) |
| `grunge` | Grunge | textureStrength 0…100/1/55 · contrast −100…100/1/25 · brightness −100…100/1/−5 · saturation −100…100/1/−35 | style 0 (0…5), seed 17 |

Icon map (Lucide → Compose Material outlined): tuneImage `Tune`/SlidersHorizontal, details `CenterFocusStrong`/Focus, dehaze `Waves`, tonalContrast `Contrast`, curves `Speed`/Gauge, whiteBalance `Thermostat`, color `Palette`, colorGrade `Colorize`/Pipette, lensBlur `Camera`/Aperture, vignette `Adjust`/CircleDot, selective `AutoFixHigh`/Wand2, brush `Brush`, healing `Healing`/Eraser, portrait `Face`/ScanFace, crop `Crop`, perspective `ThreeDRotation`/Move3d, expand `OpenInFull`/SquareDashedBottom, headPose `Face`/ScanFace, grainyFilm `Movie`/Film, bloom `WbSunny`/Sun, halation `Sunny`/SunMedium, chromaticAberration `Bolt`/Zap, glamourGlow `AutoAwesome`/Sparkles, vintage `WaterDrop`/Droplets, blackAndWhite `Contrast`, hdrScape `Landscape`/Mountain, doubleExposure `Blend`, frames `CropFree`/Frame, text `TextFields`/Type, retrolux `Movie`/Film, drama `Bolt`/Zap, noir `Contrast`/MoonStar, grunge `AutoAwesome`/Hammer.

### Quick-tool strip (idle, in order)
`tuneImage, grainyFilm, selective, crop, healing, details, curves, whiteBalance, portrait, lensBlur`

### Quick looks (Styles strip, in order)
| Name | Layers (exact params) |
|---|---|
| Portrait | tuneImage `{brightness 8, contrast 6, saturation 5, ambiance 18, highlights −12, shadows 14, warmth 8}` |
| Smooth | glamourGlow `{glow 28, saturation 8, warmth 10}` |
| Pop | tuneImage `{brightness 4, contrast 18, saturation 22, ambiance 28, highlights −10, shadows 10, warmth 4}` + details `{structure 24, sharpening 18}` |
| Accentuate | hdrScape `{style 0, strength 32, brightness 0, saturation 18}` |
| Faded Glow | vintage `{style 2, strength 55, brightness 4, saturation −12, vignette 20, blur 0}` + bloom `{threshold 68, intensity 35, radius 55, warmth 35}` |
| Morning | whiteBalance `{temperature 16, tint 4}` + glamourGlow `{glow 30, saturation 10, warmth 20}` |
| Fine Art | blackAndWhite `{filter "orange", contrast 28, brightness 4, grain 14}` |
| Silhouette | drama `{style 2, strength 70, saturation −15}` |

Custom looks: saved from the current stack (clone of all layers), listed after the presets with a green sparkle; applied by appending cloned layers with fresh ids.

Auto-enhance (wand button, only for two tools):
- `tuneImage` → `{brightness 6, contrast 12, ambiance 18, shadows 14, highlights −10}`
- `whiteBalance` → `{temperature 4, tint −2}`

---

## 5. Shared shader utilities (`shared/shaders/common-utils.glsl`)

Colour pipeline is **sRGB/display space end-to-end** (only White Balance converts to linear). AGSL is float-precision, so keep the same maths; clamp at the end of each pass.

```glsl
getLuma(c)        = dot(c, vec3(0.2126, 0.7152, 0.0722))
srgbToLinear(c)   = c<=0.04045 ? c/12.92 : ((c+0.055)/1.055)^2.4
linearToSrgb(c)   = c<=0.0031308 ? c*12.92 : 1.055*c^(1/2.4)-0.055
rgb2hsl / hsl2rgb = standard HSL (see file)
hash12(p)         = fract((p3.x+p3.y)*p3.z), p3 = fract(vec3(p.xyx)*0.1031); p3 += dot(p3,p3.yzx+33.33)
valueNoise(p)     = bilinear smoothstep interpolation of hash12 on integer lattice
fbm(p)            = 4 octaves, a=0.5, p = mat2(0.8,0.6,-0.6,0.8)*p*2.03 + (13.7,7.1), a*=0.5
softHighlightRoll(c, knee) = min(c,knee) + max(c-knee,0)/(1 + max(c-knee,0)*1.25)
```

Utility passes:
- `gaussBlur` — 9-tap separable, weights `0.2270270270, 0.1945945946, 0.1216216216, 0.0540540541, 0.0162162162`, step `= direction * texelSize * (radius/4)`, radius clamped ≥ 0.5.
- Blur chain (from `NativePipeline.blur`): while `radius > 6.5 && min(w,h) > 32 && steps < 4` → halve the target (min 16 px) and halve the radius; then horizontal + vertical gauss at the reduced size. This is how "wide" blurs stay cheap; replicate it (multi-pass down/up or a pre-blurred mip) in AGSL.
- `downsample` — 2×2 box average.
- `flipY` — source upload flip (image top-left vs GL bottom-left).
- `passthrough`.
- `outputDither` — triangular-PDF dither `(hash12(px+0.13,0.71)+hash12(px+17.3,43.9)-1)/255` added to RGB; also does the split-compare: `if (splitX >= 0 && uv.x < splitX) show original`.
- `maskComposite` — `mix(base, edited, inverted ? 1-mask.a : mask.a)`, optional red overlay `mix(res, vec3(0.95,0.20,0.18), alpha*0.52)`.

---

## 6. Per-tool maths (canonical, from `shared/shaders`)

Uniform naming below matches the GLSL. `v/100` means the slider value divided by 100.

### tuneImage — `tuneImage.frag.glsl`
Needs a blurred copy at radius `max(8, min(w,h)*0.045)` (only when |ambiance| > 0.01).
```
brightness:  c *= 2^(b*0.95);  c += b*0.04;  if b>0 c = softHighlightRoll(c, 0.88)
shadows:     shMask = (1-luma)^2.2;  c += shadows*0.45*shMask * (0.25 + 0.75*c)
highlights:  hiMask = luma^2.2;      c += highlights*0.48*hiMask * (1 - 0.35*(1-c))
ambiance:    detail = (lum - lumBlur)/(1+|lum-lumBlur|*3)
             tonalBalance = (0.48 - lumBlur)*(1 - |2*lum-1|*0.45)
             c += detail*amb*0.95 + tonalBalance*amb*0.38
             sat = (max-min)/max;  vib = amb*0.34*(1 - sat*0.65)
             c = mix(vec3(luma), c, 1+vib)
contrast:    f = contrast>=0 ? 1+contrast*0.85 : 1+contrast*0.55;  c = (c-0.5)*f+0.5
warmth:      l0 = luma; c.r += w*0.095; c.g += w*0.022; c.b -= w*0.105; c += (l0-luma)*0.5
saturation:  s = sat>=0 ? 1+sat*0.95 : 1+sat;  c = mix(vec3(luma), c, s)
```
Order is exactly: brightness → shadows → highlights → ambiance → contrast → warmth → saturation.

### details — `details.frag.glsl`
Blur radius `max(4, min(w,h)*0.014)`.
```
structure:  hp = luma - lumaBlur;  c += (hp/(1+|hp|*4)) * structure * 0.85
sharpening: 4-neighbour cross unsharp: blurSmall = (l*4 + n+s+e+w)/8
            detail = l - blurSmall; gate = smoothstep(0.004, 0.02, |detail|)
            c += detail * sharpening * 2.2 * gate
```

### dehaze — `dehazeDark.frag.glsl` + `dehaze.frag.glsl`
`dehazeDark`: 3×3 min of min(r,g,b) at ±2 texels, output `vec4(center.rgb, minVal)`.
Blur that result at `max(10, min(w,h)*0.035)`.
```
dark     = clamp(darkBlur.a, 0, 0.95)
airlight = mix(vec3(0.86,0.90,0.96), clamp(darkBlur.rgb,0.65,1.0), 0.35)
amount>0: omega = amount*0.85; t = clamp(1-omega*dark, 0.22, 1)
          rec = (c - airlight*(1-t))/t; rec = softHighlightRoll(max(rec,0), 0.92)
          rec = mix(vec3(luma), rec, 1+amount*0.14)
amount<0: haze = -amount*0.65; depthW = mix(0.65,1,smoothstep(0.1,0.9,luma))
          c = mix(c, airlight, haze*depthW)
```

### tonalContrast — `tonalContrast.frag.glsl`
Two blurs: fine `max(3, min*0.01)`, coarse `max(12, min*0.045)`.
```
detail = (l-lFine)*0.65 + (lFine-lCoarse)*0.55;  detail /= 1+|detail|*4.5
wLow  = clamp(1-l*1.8,0,1)^1.4
wMid  = exp(-((l-0.5)/0.28)^2)
wHigh = clamp((l-0.42)/0.58,0,1)^1.4
skin  = YCbCr gaussian gate (cb≈0.38 σ0.09, cr≈0.62 σ0.09) * luma window 0.12..0.96
skinMask = 1 - skin*protectSkin*0.85
gain = (low*wLow + mid*wMid + high*wHigh)*1.45*skinMask
res = c + detail*gain;  res = mix(res, c*(luma(res)/l), 0.25)
```

### curves — `curves.frag.glsl` + `math/spline.ts`
256×1 RGBA8 LUT built from 4 monotone-cubic (Fritsch–Carlson) splines: combined RGB then per-channel R/G/B.
Sample with `u = (c*255 + 0.5)/256`, take `.r/.g/.b` from `vec2(u, 0.5)`.
Preset slider 0…6 maps to the 7 presets in `web/src/ui/CurvesEditor.tsx` (Linear, Medium S, Strong S, Matte Fade, Warm Film, Cool Shadow, Cross Process) — **the Expo renderer ignores this slider**, the port applies the preset.

### whiteBalance — `whiteBalance.frag.glsl`
```
lin  = srgbToLinear(clamp(c))
rGain= 2^(temp*0.36 + tint*0.14);  gGain = 2^(-tint*0.24);  bGain = 2^(-temp*0.36 + tint*0.14)
norm = 1/(0.2126*rGain + 0.7152*gGain + 0.0722*bGain)
out  = linearToSrgb(softHighlightRoll(lin*gain*norm, 0.92))
```

### color — `color.frag.glsl` (8-band HSL)
Centres (hue/360): 0, 30, 60, 120, 180, 240, 280, 320. Widths: 36, 32, 42, 52, 52, 48, 42, 42 (also /360).
```
for i in 0..7: diff = circular |h - centre|; w = smoothstep(width, 0, diff)
dHue/dSat/dLum = Σ w*band[i] / max(1, Σw)
satGate  = smoothstep(0.01,0.18, s)
toneGate = smoothstep(0.01,0.08, l) * (1 - smoothstep(0.90,0.995, l))
h = fract(h + dHue*0.11*satGate)
s = clamp(s*(1 + dSat*0.80*satGate), 0, 1)
l = clamp(l + dLum*0.22*satGate*toneGate, 0, 1)
out = softHighlightRoll(hsl2rgb(...), 0.92)
```

### colorGrade — `colorGrade.frag.glsl`
Tint vectors are precomputed on CPU: `tint(hueDeg, satPct) = cos(rad)*s, cos(rad-120°)*s, cos(rad+120°)*s` with `s = satPct/100*0.45`.
```
pivot = clamp(0.5 - balance*0.22, 0.22, 0.78);  overlap = mix(0.14, 0.45, blending)
wS = 1 - smoothstep(pivot-overlap*1.4, pivot+overlap*0.4, l)
wH = smoothstep(pivot-overlap*0.4, pivot+overlap*1.4, l)
wM = max(0, 1-wS-wH);  normalise all three
graded += shadowTint*wS*(0.35+0.65*(1-l))
graded += shadowLum*0.22*wS*(shadowLum>0 ? 1-c*0.35 : 1)
graded += midToneTint*wM*0.42
graded += midLum*0.22*wM*(midLum>0 ? 1-c*0.4 : 1)
graded += highTint*wH*(0.35+0.65*l)
graded += highLum*0.22*wH*(highLum>0 ? 1-c*0.55 : 1)
out = mix(c, clamp(softHighlightRoll(max(graded,0),0.86),0,1), intensity)
```

### lensBlur — `lensBlur.frag.glsl`
Two pre-blurs: near `max(3, minDim*0.014*(0.25+bs))`, far `max(8, minDim*0.048*(0.25+bs))`, `bs = blurStrength/100`.
```
d = uv - center;  dAspect = (d.x*aspect, d.y)
radial: dist = length(dAspect);  linear: dist = |dot(dAspect, (sin a, cos a))|
transWidth = mix(0.04, 0.52, transition)
mask = smoothstep(radius, radius+transWidth, dist);  blurAmt = clamp(mask*bs, 0, 1)
24-tap golden-angle disc: golden=2.39996323, r=sqrt((i+0.5)/24)*min(7.5, blurAmt*9.5),
  theta=i*golden, weight = 1 + max(r,g,b)^3.5 * 1.8
multiBlur = mix(near, far, smoothstep(0.25,0.95,blurAmt))
bokeh = mix(discSum, multiBlur, smoothstep(0.18,0.65,blurAmt))
res   = mix(sharp, bokeh, smoothstep(0,0.14,blurAmt))
if vignette: res *= mix(1, 1-vig*0.72, smoothstep(0.30,1.05,length(uv-0.5)*1.414))
```
CPU/UI detail: `uCenter = (centerX, 1-centerY)` (Y flipped for GL), `uRadius = radius/100`, `uAngle = angle*π/180`, `uMode` 0/1.

### vignette — `vignette.frag.glsl`
```
d = uv - center;  aspectVec = (mix(1, aspect, roundness), 1)
dist = length(d*aspectVec)*1.4142
edgeStart = mix(0.28, 0.55, 1 - feather*0.5);  edgeWidth = mix(0.12, 0.85, feather)
outer = smoothstep(edgeStart, edgeStart+edgeWidth, dist);  inner = 1-outer
outer>=0: c = mix(c, min(1, c+outerB*0.75), outer)      else c *= mix(1, 1+outerB*0.92, outer)
inner>=0: c += innerB*0.45*inner*(0.35+0.65*(1-c))      else c *= mix(1, 1+innerB*0.7, inner)
```

### selective — `selective.frag.glsl` (≤8 points)
Blur `max(4, min(w,h)*0.014)`. Per point, in order, composited with `mix(c, edited, w)`:
```
spatial = pow(smoothstep(radius*1.15, 0, dist), 1.25)      // dist in aspect-corrected uv
sim = exp(-(Δluma²*16 + Δchroma²*2.2))                     // chroma = c/max(l,0.06) vs target/max(lT,0.06)
w = clamp(spatial * mix(0.12, 1.0, sim), 0, 1)
brightness: c += b*0.42
contrast:   c = (c-0.5)*(cr>=0 ? 1+cr*0.92 : 1+cr*0.55)+0.5
saturation: c = mix(vec3(luma), c, s>=0 ? 1+s*0.95 : 1+s)
structure:  c += detail * st * 0.95,  detail = (l-lBlur)/(1+|l-lBlur|*4)
showMask:   mix toward vec3(0.95,0.18,0.22) by w*0.58
```
Point creation samples the **source** pixel via `readPixels` (RGBA8 → 0..1) and stores `sampleR/G/B`; radius default 0.28 (stored 0..1, slider 5…80 → `/100`).

### crop — `crop.frag.glsl`
Output size = `rotatedW * (right-left)`, `rotatedH * (bottom-top)`; base rotated dims swap when `rotate90` is odd.
UV mapping: flip H/V → map into `[left..right, top..bottom]` → straighten around centre with aspect `rotAspect = (rot odd ? srcH/srcW : srcW/srcH)`, auto-inscribe `scale = 1/max(|c|+|s|/a, |c|+|s|*a)` → undo 90° rotation → GL Y flip → **bicubic (Catmull-Rom) sample** with the exact 4×4 weights in the shader.
Aspect presets (from `web/src/ui/ToolPanel.tsx`): `free, 1:1, 4:3, 3:2, 16:9, 4:5`. Selecting a fixed ratio computes the largest centred rect: `if targetRatio > imgRatio: h = imgRatio/targetRatio else w = targetRatio/imgRatio`, then `left=(1-w)/2, top=(1-h)/2, right=left+w, bottom=top+h`. `free` resets to full frame. 90° button cycles `rotate90 = (n+1) % 4`.

### perspective — `perspective.frag.glsl` + `math/homography.ts`
CPU builds the inverse homography from `mode` (`tilt|rotate|scale|free`), `tiltX/tiltY/rotate/scale` and the 4 `corners`, aspect-corrected, `zoom` from scale. Shader: `p = M⁻¹ * vec3(td,1)`, `srcTd = p.xy/p.z`; inside → sample; outside → fill mode 0 black / 1 white / 2 mirror (`abs(mod(td+1,2)-1)`) / 3 smart (`mix(edgeSharp, edgeSoft, clamp(d*6,0,0.92))`, `d = length(td - clamp(td))`).

### expand — `expand.frag.glsl`
Pads each side by `round(dim * pct/100)`. `innerBounds = (leftPad/outW, topPad/outH, w/outW, h/outH)`. Inside → sample; outside → smart (clamped stretch, worker frame when available) / mirror / solid colour.

### grainyFilm — `grainyFilm.frag.glsl`
8 styles (Classic, Cool Fuji, Matte, Slide, Tungsten, Pastel, Teal/Amber, Mono) with the exact per-style formulas in the shader; `styled = mix(src, style(src), styleStrength)`.
Grain: `scale = mix(1.2, 0.28, size)`, `g = ((valueNoise(px*scale)*0.65 + hash12(floor(px*scale*1.37))*0.35) - 0.5)*2`, `lumaWeight = smoothstep(0.02,0.25,l)*(1-smoothstep(0.72,0.99,l))`, `amp = grain*0.16*(0.35+0.65*lumaWeight)`, add `g*amp`.

### bloom — `brightPass` + 4 blur levels + `bloom.frag.glsl`
Bright pass: `l = max(r,g,b)`, knee 0.14, `soft = clamp((l - thr + knee)/(2*knee),0,1)`, `weight = max(soft², step(thr,l))`, `scale = max(0, l - thr*0.85)/max(l,1e-4)`, out `c*weight*scale`.
Blur levels at radii 4, 8, 12, 16 (chained, each on the previous level's reduced size).
```
bloom = (b1*0.36 + b2*(0.28+0.1r) + b3*(0.22+0.18r) + b4*(0.14+0.25r)) / (1+0.53r)
bloom *= mix(vec3(1), vec3(1.18,0.98,0.76), warmth) * intensity * 1.45
out = 1 - (1-c)*(1-clamp(bloom,0,0.95))          // screen
```

### halation — `brightPass` + 3 blur levels + `halation.frag.glsl`
```
scatter = mix(h1*0.65+h2*0.35, h1*0.25+h2*0.4+h3*0.35, spread)
energy = luma(scatter)
haloColor = vec3(1, clamp(0.24+hueShift*0.22, 0.04,0.58), clamp(0.05+max(0,-hueShift)*0.12, 0,0.25))
glow = haloColor*energy*intensity*1.85;  out = screen(c, clamp(glow,0,0.92))
```
`hueShift` uniform is `value/30`.

### chromaticAberration — `chromaticAberration.frag.glsl`
```
dist = length(uv-0.5)*1.4142;  power = mix(0.6,2.4,falloff);  strength = dist^power*amount*0.018
dir = normalize(uv-0.5)*strength
r = mean(sample(uv+dir*0.85).r, sample(uv+dir*1.15).r)
b = mean(sample(uv-dir*0.85).b, sample(uv-dir*1.15).b)
```

### glamourGlow — `glamourGlow.frag.glsl`
Blur `max(8, min(w,h)*0.035)`.
```
blurPop = clamp((blur-0.45)*1.28+0.5, 0, 1)
screen  = 1-(1-c)*(1-blurPop*0.72)
softLight = mix(2*c*blurPop, 1-2*(1-c)*(1-blurPop), step(0.5, blurPop))
dreamy = mix(softLight, screen, 0.62);  res = mix(c, dreamy, glow*0.92)
warmth: res.r += w*0.095*k, g += w*0.025*k, b -= w*0.105*k, k = 0.35+0.65*glow; then res += (l0-luma)*0.35
saturation: standard mix(vec3(luma), res, s)
out = softHighlightRoll(res, 0.92)
```

### vintage — `vintage.frag.glsl`
12 styles (exact formulas in shader). Edge blur `max(6, min*0.025)` applied by `edgeMask = smoothstep(0.28,1,dist)*blur*0.85`.
Then `styled = mix(base, vintageGrade(base,style), strength)`, `+= brightness*0.3`, saturation (`s>=0 ? 1+s*0.8 : 1+s`), vignette `*=(1 - smoothstep(0.32,1.05,dist)*vignette*0.72)`.

### blackAndWhite — `blackAndWhite.frag.glsl`
Filter weights: neutral `(0.299,0.587,0.114)`, red `(0.68,0.26,0.06)`, orange `(0.54,0.40,0.06)`, yellow `(0.42,0.52,0.06)`, green `(0.16,0.72,0.12)`, blue `(0.12,0.28,0.60)`.
`mono = dot(c,w) + brightness*0.32`; contrast `f = c>=0 ? 1+c*1.15 : 1+c*0.6`; grain as `(valueNoise(px*0.65)*0.65 + hash12(floor(px*0.9))*0.35 - 0.5)*2 * grain*0.14*(0.35+0.65*lumaWeight)`.

### hdrScape — `hdrScape.frag.glsl`
Blurs fine `max(4,min*0.014)`, coarse `max(16,min*0.055)`.
Edge-stopped detail: `edgeStopFine = exp(-dFineRaw²*18)`, `edgeStopCoarse = exp(-(l-lCoarse)²*14)`, `d = raw/(1+|raw|*k) * mix(lo,1,edgeStop)`.
`detailScale` per style: People 0.85, Fine 1.35, Strong 1.65, Nature 1.15. Target luminance, 0.84 compression mix, ratio-based colour preservation `c*mix(1,ratio,0.85) + (compressed-l)*0.15`, saturation boost (People ×0.65), `softHighlightRoll(0.92)`.

### doubleExposure — `doubleExposure.frag.glsl`
Blend modes: normal, lighten(max), darken(min), add, subtract, overlay (`step(0.5,a)` mix), screen.
Transform: `p = uv-0.5-translate`, aspect-corrected, inverse rotate, `/scale`, then `uv2 = p+0.5`; outside → base unchanged.
`out = mix(base, blended, opacity * second.a * maskAlpha)`.

### frames — `frames.frag.glsl`
Rounded-box SDF `length(max(|p|-b+r,0)) + min(max(qx,qy),0) - r`; `pad = width*0.14`; Polaroid shifts the frame up and adds bottom margin; Rounded forces `r >= 0.06`; Rough perturbs `d` with fbm; DoubleLine draws a pinstripe at `d ≈ pad*0.35`; Film draws sprocket holes on the side borders. Frame colour default `#f5f4f0` (shader gets `(0.96,0.96,0.94)`).

### text — Compose overlay (no shader)
Draw text with Compose `Canvas`/`TextMeasurer` into the GPU layer: `opacity`, `scale` (20…300 %), `rotation` (−180…180°), colour, font, style, position `(x,y)` normalised. The Expo app ships no text renderer (tool is a passthrough) — see §12.

### retrolux — `retrolux.frag.glsl`
5 base grades (0…3 explicit, ≥4 procedural shift), then brightness/contrast/saturation, then procedural light leaks (two gaussian flares + fbm), scratches (`hash12` streaks at 260/240 cells) and grain. Exact constants in shader.

### drama — `drama.frag.glsl`
Blur `max(8, min*0.03)`. `detail = (l-lBlur)/(1+|l-lBlur|*3.5)`; `dramaticL = l + detail*(1.2+strength*1.1)`; S-curve `(x-0.48)*(1+strength*0.55)+0.48`; style ±0.07–0.08 luminance; cool/warm editorial tints for styles 4/5; `res = mix(c, c*mix(1,ratio,0.9), strength)`; saturation.

### noir — `noir.frag.glsl`
Weights per style (`(0.32,0.54,0.14)` default, `(0.45,0.45,0.10)` style 1, `(0.2,0.5,0.3)` style 2). Contrast 1.55 (style 3) else 1.35. Wash: `mix(wash*0.18, 1-wash*0.05, moody)`. Vignette `*=(1 - smoothstep(0.35,1.08,dist)*0.42)`. Grain, style tint (4 warm / 5 cool), final `mix(src, noir, strength)`.

### grunge — `grunge.frag.glsl`
`grit = fbm(uv*8 + seed)*0.6 + fbm((uv*8+seed)*4.7 + (9.2,4.1))*0.4`; brightness/contrast; 6 tint styles; `textured = c + (grit-0.5)*0.85*(0.4+0.6*vignette)`; `mix(c, textured, textureStrength)`; `c *= 1 - vignette*textureStrength*0.38`; saturation.

### portrait — `portrait.frag.glsl`
Needs a mask texture `R=skin, G=face, B=eyes`. Skin gate = YCbCr gaussian (σ 0.11). Frequency separation with fine/wide blurs:
`smoothedSkin = mix(midBlur, lowFreq, 0.45) + highFreq*mix(1, 0.28, smoothing*edgeStop)`, `edgeStop = exp(-dot(highFreq,highFreq)*42)`.
Face spotlight `+= spotlight*0.26*faceMask*(0.3+0.7*(1-c))`, background `*= mix(1-max(0,spot)*0.16, 1, faceMask)`.
Eye clarity: 4-neighbour unsharp ×2.4 + catchlight `smoothstep(0.45,0.9,l)*0.12`.

### headPose — `headPose.frag.glsl` + `.vert.glsl`
Landmark-driven mesh warp (yaw/pitch/roll in ±25°, focal 20…100). The Expo app has no landmark source and the pipeline passes the layer through — see §12.

### Output
Final pass = `outputDither` (dither + split-compare), then present.

---

## 7. Stack model, history, compare, serialisation

```ts
EditLayer  = { id: string, tool: ToolId, params: Record<string, unknown>, mask?: LayerMask, enabled: boolean }
LayerMask  = { type: 'brush'|'none', strokes?: BrushStroke[], inverted?: boolean, showOverlay?: boolean }
BrushStroke= { points: {x,y}[], size, flow, hardness, eraser }
HistoryState = { past: EditLayer[][], present: EditLayer[], future: EditLayer[][] }
SerializedStack = { app: 'softseed', version: 1, layers: EditLayer[] }
```
- `pushLayers`: `past = [...past.slice(-49), clone(present)]`, `present = clone(next)`, `future = []` → **history cap 50**.
- `undo`/`redo` swap clones; both clear `activeTool`.
- `addOrUpdateLayer(layers, layer, replaceIndex)` — replace in place when re-editing an existing layer (keeps the layer's position and id), else append.
- `toggleLayer`/`deleteLayer` push a new history entry.
- `serializeStack` **drops** `secondImageDataUrl`, `faceMaskDataUrl`, `facePose`, `patchDataUrl`, `smartFillDataUrl` (photo-specific rasters never travel with a copied stack).
- `deserializeStack` validates `app === 'softseed' && version === 1 && Array.isArray(layers)`, regenerates ids, defaults `enabled` to true.
- Compare: press-and-hold eye → render with an empty layer list (original). Split compare → `splitCompareX = 0.5`, the dither pass shows the original left of the split (the Expo UI has **no draggable divider**).
- Draft preview: while a tool is open, the draft layer is appended (or replaces the edited index) in a memoised `effectiveLayers`; the store is only mutated on Apply (except that live scrubbing writes the value on release).
- `snapWithMagnet(raw, min, max, step, default, 0.035)`: clamp → if `default` is strictly interior and `|raw-default| <= max(step*1.2, span*0.035)` → return default; else round to step, clamp, `toFixed(3)`.

---

## 8. Import

- Photo picker: `ImagePicker.launchImageLibraryAsync({ mediaTypes: ['images'], quality: 1, exif: false })`. The Expo app still declares `READ_MEDIA_IMAGES` / `READ_MEDIA_VISUAL_USER_SELECTED` (plus legacy read/write) in `app.json` for the media-library save path; the picker itself is the system photo picker. Kotlin: `ActivityResultContracts.PickVisualMedia` (ImageOnly) — **no** storage permission at all.
- Preview preparation (`preparePreviewUri`): decode with `maxWidth = maxHeight = 1280` (Glide/`ImageManipulator` downsample), re-encode JPEG q0.92, use that URI as the GPU source. Result: `{uri, width, height}` + original `fileName` (fallback `photo.jpg`).
- GPU texture capped at `min(1280, GL_MAX_TEXTURE_SIZE)`.
- 4 bundled sample photos: Portrait, Landscape, Low-light, High-Contrast Sky (`legacy-rn/assets/samples/*.jpg`, also in `shared/test-assets/`).
- EXIF: the Expo app relies on the picker/manipulator to bake orientation (preview is re-encoded upright). Web has a full parser (`parseExifOrientation` + manual 8-case rotation) for reference.
- Kotlin plan: `ImageDecoder` (API 28+) with `setTargetSampleSize` for the preview, `BitmapFactory` fallback, `ExifInterface` for orientation on the full-res path; keep the source `Uri` for export.

## 9. Export

Expo behaviour (`handleExport`):
1. Re-render current stack (no split), `GLView.takeSnapshotAsync(gl, {format, compress})` → **snapshot of the on-screen canvas** (i.e. preview resolution, at most the fitted view size), not full resolution.
2. `mode = share` → `Share.share({url, message: "Edited with Softseed (<name>)"})`.
3. Otherwise request media-library permission → `saveToLibraryAsync` (Save) or `createAssetAsync` (Save a copy); alerts "Photo saved to your library." / "Saved a copy to your library.".
4. Formats: `JPEG` (default), `PNG`, `WEBP`. Quality chips `80 / 92 / 100` (hidden for PNG, which is always lossless). Default 92.

Kotlin plan (deliberate improvement, no feature loss): full-resolution offscreen render from the source URI (`HardwareRenderer` + `RenderNode` + `ImageReader`), EXIF orientation preserved where sensible, write via `MediaStore` into `Pictures/Softseed`, plus a share intent. Keep the same three actions, formats, quality chips and defaults.

---

## 10. Gestures

| Context | Gesture | Behaviour |
|---|---|---|
| Idle | Pinch | `scale = clamp(savedScale * e.scale, 1, 5)`; on end if `<= 1.05` spring back to 1 (and reset pan) |
| Idle | Pan (1–2 fingers) | translate only when `scale > 1.02`, `tx = savedTx + dx` |
| Idle | Double tap | `scale > 1.05` → spring to 1; else spring to `2.2` |
| Idle | Eye press-and-hold | show original while held |
| Tool | Pan (min distance 3) | see below |
| Tool | Tap | selective: add point at tap (clamped 0.02…0.98), sample colour, max 8 |
| Dial | Pan | `pct = clamp(startPct + dx / max(trackW,180), 0, 1)`, value = min + pct*span, magnetic snap, live preview each change |
| Stage (tool) | Vertical drag > 12 px | switches parameter: `index = startIdx + round(dy/36)` (wraps), opens param menu |
| Stage (tool) | Horizontal drag ≥ 8 px | `value = start + (dx / max(220, width)) * span`, snapped; HUD shows label + value |
| Stage (tool) | Drag on focus ring (< 42 px from centre) | moves lensBlur/vignette centre, clamped 0.05…0.95 |
| Stage (tool) | Drag on selective point (< 38 px) | moves point, re-samples colour, shows loupe |

HUD: shows for 800 ms after the last change; only re-renders when the label/value text actually changes.

---

## 11. Renderer behaviour worth preserving

- One render per animation frame, coalesced (`scheduleRender` guards with a rAF id).
- Interactive scrubbing renders from a **384 px long-edge proxy**; idle renders from the 1280 px source. On release, a full-quality frame is scheduled.
- Prefix cache: when ≥2 enabled layers, the stack minus the last layer is rendered once into a cached FBO keyed by `sourceSize:baseSize:JSON(prefix)` and reused every slider frame. Only the last layer re-renders.
- Uniform locations cached per program; scratch `Float32Array`s preallocated; no per-frame allocations.
- Source texture uploaded once per photo, Y-flipped at upload.
- `samplePixel(normX, normY)` reads the source FBO with `readPixels` (1 px).

AGSL port: use one `RuntimeShader` per tool, cached in a map, uniforms updated in place; `RenderEffect` chain for the preview; a unified multi-stage shader for the last layer where it removes a pass. Full-res export reuses the same shader objects with different uniform values.

---

## 12. Gaps found in the Expo app (and what the port will do)

These are real, verified by reading `NativePipeline.applyLayer` and the UI. They are listed because "preserve the app" cannot mean "preserve a no-op".

| # | Gap in Expo app | Evidence | Port decision |
|---|---|---|---|
| 1 | `brush`, `healing`, `portrait`, `headPose`, `text` fall through to `passthrough` | `applyLayer` `default:` branch | Implement for real: brush = painted mask + per-mode adjustment (shader exists), healing = Kotlin patch inpaint, portrait = YCbCr skin/face-region mask (no ML model), text = Compose text layer, headPose = local mesh/homography warp around a detected/estimated face box |
| 2 | `doubleExposure` binds the source as "second image" and sets `uHasSecond = 0` | same file | Add a second-photo picker + blend-mode selector; shader already complete |
| 3 | `curves` preset slider is inert (params have no curve points, shader reads points) | `case 'curves'` ignores `p.preset` | Wire preset 0…6 to the 7 documented curves |
| 4 | Hidden params unreachable: all `style` selectors, `filter`, `mode` (lensBlur radial/linear), crop `aspect`/`rotate90`/`flipH`/`flipV`, expand `fillMode`, frames colour, doubleExposure `blendMode`, colorGrade wheels, color `activeBand`, brush `mode`/`eraser`, text fields | params arrays in `tools.json` vs UI | Expose as option chips / segmented rows in the tool bottom bar (same visual language as the existing pills) |
| 5 | Crop has no overlay, no rotate/flip, no ratio buttons — only the straighten dial | `App.tsx` has no crop-specific UI | Add a crop overlay (corner handles + rule-of-thirds) and the 6 ratio chips + 90°/flip buttons |
| 6 | No per-layer brush mask UI (`layerMask: true` in spec but no mask editor) | no mask code in `legacy-rn` | Provide the brush tool's own mask (as web does); per-layer masks are optional follow-up |
| 7 | Export is preview-resolution (`takeSnapshotAsync` of the on-screen GLView) | `handleExport` | Full-resolution offscreen export (documented improvement) |
| 8 | Split compare cannot be dragged | `splitCompareX` is only set to 0.5/`null` | Keep the toggle, add a draggable divider (superset) |
| 9 | No EXIF write-back, no album selection | `MediaLibrary.saveToLibraryAsync` | Preserve EXIF orientation on export; save to `Pictures/Softseed` |
| 10 | No haptics | — | Add light haptic ticks on snap-to-default (optional, off by default if unsupported) |

Everything else in §2–§11 is parity and must be reproduced exactly.

---

## 13. Acceptance criteria for the port

1. All 33 tools render with the maths in §6 (no passthrough tools), all dial parameters from §4 present with the same ranges/defaults/units, all hidden params reachable.
2. Same palette, type scale, spacing and layout as §3; the same single-screen state machine as §2; same sheets.
3. Same undo/redo semantics (cap 50, layer-level snapshots), press-and-hold compare, split compare, copy/paste stack JSON (`app:"softseed", version:1`), custom looks.
4. Photo Picker import with no storage permission; full-res export to `Pictures/Softseed` in JPEG/PNG/WebP at 80/92/100.
5. 60 fps scrubbing on the OPPO A74 5G: proxy-resolution preview, cached prefix, uniform-only updates, zero per-frame allocations.
6. No crash for images above the GPU max texture size (cap + tile), no OOM on 48 MP sources.
7. Debug + release build, unit tests for `EditState`/history/clamping, on-device smoke test.
