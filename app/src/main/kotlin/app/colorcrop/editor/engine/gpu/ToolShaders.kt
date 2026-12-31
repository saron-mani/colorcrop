package app.colorcrop.editor.engine.gpu

import android.graphics.Shader
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.str
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * AGSL tool shader definitions + uniform binders for all 33 colorCrop tools.
 *
 * Each tool provides:
 * - `shaderKey`: stable cache key for [AgslProgramCache]
 * - `extraUniforms`: AGSL uniform declarations beyond the common ones
 * - `extraFunctions`: AGSL helper functions specific to this tool
 * - `body`: the main shader body that assigns `edited`
 * - `bindUniforms(writer, params, ctx)`: writes all uniforms for the current parameter set
 *
 * The shader source is assembled via [AgslSource.buildToolShader] so the common
 * uniforms (uTex, uSize, uMask, uMaskSize, uMaskEnabled, uMaskInverted, uMaskShowOverlay)
 * and common functions (getLuma, srgbToLinear, etc.) are automatically included.
 * Mask compositing via `applyMaskComposite(base, edited, uv)` is appended in the footer.
 *
 * Parameter normalization follows the web Pipeline.ts exactly: almost all sliders
 * are `value / 100`. Exceptions are noted per tool.
 *
 * Coordinate convention: `uv = fragCoord / uSize` is top-left origin (y down).
 * `ctx` provides the pass dimensions and full-frame context for tile-aware tools.
 */
object ToolShaders {

    // ========================================================================
    // Batch A: 11 single-pass tools
    // ========================================================================

    /**
     * tuneImage — Brightness, Contrast, Saturation, Ambiance, Highlights, Shadows, Warmth.
     *
     * Web uses a separate blur pass (radius = max(8, min(w,h)*0.045)) fed as uBlurTex.
     * In AGSL we cannot fork "original + blurred" in one RenderEffect, so we inline
     * a fixed-tap disc blur approximation against uTex using blurDisc8.
     */
    object TuneImage {
        const val SHADER_KEY = "tool:tuneImage"

        const val EXTRA_UNIFORMS = """
        uniform float uBrightness;   // -1..1
        uniform float uContrast;     // -1..1
        uniform float uSaturation;   // -1..1
        uniform float uAmbiance;     // -1..1
        uniform float uHighlights;   // -1..1
        uniform float uShadows;      // -1..1
        uniform float uWarmth;       // -1..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        float3 c = base.rgb;

        // Brightness (smooth exposure-like lift)
        if (abs(uBrightness) > 1e-4) {
            float expScale = pow(2.0, uBrightness * 0.95);
            c = c * expScale + uBrightness * 0.04;
            if (uBrightness > 0.0) {
                c = softHighlightRoll(c, 0.88);
            }
        }

        // Shadows & Highlights recovery
        float lum = clamp(getLuma(c), 0.0, 1.0);
        if (abs(uShadows) > 1e-4) {
            float shMask = pow(1.0 - lum, 2.2);
            float shGain = uShadows * 0.45 * shMask;
            c = c + vec3(shGain) * (0.25 + 0.75 * c);
        }
        if (abs(uHighlights) > 1e-4) {
            float hiMask = pow(lum, 2.2);
            float hiGain = uHighlights * 0.48 * hiMask;
            c = c + vec3(hiGain) * (1.0 - 0.35 * (1.0 - c));
        }

        // Ambiance: luminous local contrast
        if (abs(uAmbiance) > 1e-4) {
            float3 blur = blurDisc8(uv, max(8.0, min(uSize.x, uSize.y) * 0.045));
            float blurLum = clamp(getLuma(blur), 0.0, 1.0);
            float curLum = clamp(getLuma(c), 0.0, 1.0);
            float localDetail = (curLum - blurLum) / (1.0 + abs(curLum - blurLum) * 3.0);
            float tonalBalance = (0.48 - blurLum) * (1.0 - abs(2.0 * curLum - 1.0) * 0.45);
            float contrastGain = uAmbiance * 0.95;
            float balanceGain = uAmbiance * 0.38;
            c += vec3(localDetail * contrastGain + tonalBalance * balanceGain);
            // Gentle vibrance
            float mx = max(max(c.r, c.g), c.b);
            float mn = min(min(c.r, c.g), c.b);
            float sat = mx > 1e-4 ? (mx - mn) / mx : 0.0;
            float vib = uAmbiance * 0.34 * (1.0 - sat * 0.65);
            float l = getLuma(c);
            c = mix(vec3(l), c, 1.0 + vib);
        }

        // Contrast: S-curve around 0.5
        if (abs(uContrast) > 1e-4) {
            float factor = uContrast >= 0.0 ? 1.0 + uContrast * 0.85 : 1.0 + uContrast * 0.55;
            c = (c - 0.5) * factor + 0.5;
        }

        // Warmth: red/amber vs cool blue
        if (abs(uWarmth) > 1e-4) {
            float lBefore = getLuma(c);
            c.r += uWarmth * 0.095;
            c.g += uWarmth * 0.022;
            c.b -= uWarmth * 0.105;
            float lAfter = getLuma(c);
            c += vec3(lBefore - lAfter) * 0.5;
        }

        // Saturation
        if (abs(uSaturation) > 1e-4) {
            float l = getLuma(c);
            float s = uSaturation >= 0.0 ? 1.0 + uSaturation * 0.95 : 1.0 + uSaturation;
            c = mix(vec3(l), c, s);
        }

        edited = float4(clamp(c, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uBrightness", GpuParamMath.norm(params, "brightness"))
            writer.float("uContrast", GpuParamMath.norm(params, "contrast"))
            writer.float("uSaturation", GpuParamMath.norm(params, "saturation"))
            writer.float("uAmbiance", GpuParamMath.norm(params, "ambiance"))
            writer.float("uHighlights", GpuParamMath.norm(params, "highlights"))
            writer.float("uShadows", GpuParamMath.norm(params, "shadows"))
            writer.float("uWarmth", GpuParamMath.norm(params, "warmth"))
        }
    }

    /**
     * details — Structure (local contrast) + Sharpening (fine unsharp mask).
     *
     * Web uses a separate blur pass (radius = max(4, min(w,h)*0.014)) fed as uStructBlurTex.
     * In AGSL we inline a golden-angle disc blur via blurDisc16 (17 taps) so local
     * contrast stays smooth on fine texture instead of ringing from an 8-tap kernel.
     */
    object Details {
        const val SHADER_KEY = "tool:details"

        const val EXTRA_UNIFORMS = """
        uniform float uStructure;    // -1..1
        uniform float uSharpening;   // 0..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        float3 c = base.rgb;
        float l = getLuma(c);

        // Structure: medium-radius local luminance clarity
        if (abs(uStructure) > 1e-4) {
            float blurL = getLuma(blurDisc16(uv, max(4.0, min(uSize.x, uSize.y) * 0.014)));
            float hp = l - blurL;
            float clampedHp = hp / (1.0 + abs(hp) * 4.0);
            float delta = clampedHp * uStructure * 0.85;
            c += vec3(delta);
        }

        // Sharpening: fine luminance unsharp mask
        if (uSharpening > 1e-4) {
            float2 texel = float2(1.0 / uSize.x, 1.0 / uSize.y);
            float n = getLuma(sampleSrc(uv + float2(0.0, texel.y)));
            float s = getLuma(sampleSrc(uv - float2(0.0, texel.y)));
            float e = getLuma(sampleSrc(uv + float2(texel.x, 0.0)));
            float w = getLuma(sampleSrc(uv - float2(texel.x, 0.0)));
            float blurSmall = (l * 4.0 + n + s + e + w) / 8.0;
            float detail = l - blurSmall;
            float weight = smoothstep(0.004, 0.02, abs(detail));
            c += vec3(detail * uSharpening * 2.2 * weight);
        }

        edited = float4(clamp(c, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uStructure", GpuParamMath.norm(params, "structure"))
            writer.float("uSharpening", GpuParamMath.norm(params, "sharpening"))
        }
    }

    /**
     * whiteBalance — Temperature and Tint in linear space with chromatic adaptation.
     */
    object WhiteBalance {
        const val SHADER_KEY = "tool:whiteBalance"

        const val EXTRA_UNIFORMS = """
        uniform float uTemperature; // -1..1
        uniform float uTint;        // -1..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 lin = srgbToLinear(clamp(base.rgb, 0.0, 1.0));

        // Smooth chromatic adaptation multipliers in linear space
        float rGain = pow(2.0, uTemperature * 0.36 + uTint * 0.14);
        float gGain = pow(2.0, -uTint * 0.24);
        float bGain = pow(2.0, -uTemperature * 0.36 + uTint * 0.14);

        // Normalize average gain so exposure doesn't drift
        float norm = 1.0 / (0.2126 * rGain + 0.7152 * gGain + 0.0722 * bGain);
        lin *= vec3(rGain, gGain, bGain) * norm;

        vec3 outSrgb = linearToSrgb(softHighlightRoll(lin, 0.92));
        edited = float4(clamp(outSrgb, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uTemperature", GpuParamMath.norm(params, "temperature"))
            writer.float("uTint", GpuParamMath.norm(params, "tint"))
        }
    }

    /**
     * color — 8-band HSL adjustments (hue, saturation, luminance per band).
     */
    object Color {
        const val SHADER_KEY = "tool:color"

        const val EXTRA_UNIFORMS = """
        uniform float uHues[8];
        uniform float uSats[8];
        uniform float uLums[8];
        """

        // Hue band centers and widths from the shared shader
        const val EXTRA_FUNCTIONS = """
        float hueBandCenter(int i) {
            if (i == 0) return 0.0;
            if (i == 1) return 30.0 / 360.0;
            if (i == 2) return 60.0 / 360.0;
            if (i == 3) return 120.0 / 360.0;
            if (i == 4) return 180.0 / 360.0;
            if (i == 5) return 240.0 / 360.0;
            if (i == 6) return 280.0 / 360.0;
            return 320.0 / 360.0;
        }
        float hueBandWidth(int i) {
            if (i == 0) return 36.0 / 360.0;
            if (i == 1) return 32.0 / 360.0;
            if (i == 2) return 42.0 / 360.0;
            if (i == 3) return 52.0 / 360.0;
            if (i == 4) return 52.0 / 360.0;
            if (i == 5) return 48.0 / 360.0;
            if (i == 6) return 42.0 / 360.0;
            return 42.0 / 360.0;
        }
        """

        const val BODY = """
        vec3 c = clamp(base.rgb, 0.0, 1.0);
        vec3 hsl = rgb2hsl(c);

        float dHue = 0.0;
        float dSat = 0.0;
        float dLum = 0.0;
        float totalW = 0.0;

        for (int i = 0; i < 8; i++) {
            float diff = abs(hsl.x - hueBandCenter(i));
            diff = min(diff, 1.0 - diff);
            float w = smoothstep(hueBandWidth(i), 0.0, diff);
            dHue += w * uHues[i];
            dSat += w * uSats[i];
            dLum += w * uLums[i];
            totalW += w;
        }

        float norm = 1.0 / max(1.0, totalW);
        dHue *= norm;
        dSat *= norm;
        dLum *= norm;

        // Smoothly gate by saturation and mid-tone envelope
        float satGate = smoothstep(0.01, 0.18, hsl.y);
        float toneGate = smoothstep(0.01, 0.08, hsl.z) * (1.0 - smoothstep(0.90, 0.995, hsl.z));
        hsl.x = fract(hsl.x + dHue * 0.11 * satGate);
        hsl.y = clamp(hsl.y * (1.0 + dSat * 0.80 * satGate), 0.0, 1.0);
        hsl.z = clamp(hsl.z + dLum * 0.22 * satGate * toneGate, 0.0, 1.0);

        vec3 outRgb = softHighlightRoll(hsl2rgb(hsl), 0.92);
        edited = float4(clamp(outRgb, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            // Arrays from params are -100..100, normalize to -1..1
            val hues = (params["hues"] as? Iterable<*>)?.toList() ?: listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
            val sats = (params["sats"] as? Iterable<*>)?.toList() ?: listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
            val lums = (params["lums"] as? Iterable<*>)?.toList() ?: listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
            val hArr = FloatArray(8) { ((hues[it] as? Number ?: 0).toDouble() / 100.0).toFloat() }
            val sArr = FloatArray(8) { ((sats[it] as? Number ?: 0).toDouble() / 100.0).toFloat() }
            val lArr = FloatArray(8) { ((lums[it] as? Number ?: 0).toDouble() / 100.0).toFloat() }
            writer.floats("uHues", hArr)
            writer.floats("uSats", sArr)
            writer.floats("uLums", lArr)
        }
    }

    /**
     * colorGrade — 3-wheel (shadows/midtones/highlights) grading with blend/balance/intensity.
     *
     * The web computes tint offsets in Kotlin (wheelTint) and passes vec3 uniforms.
     * We replicate that math in the binder.
     */
    object ColorGrade {
        const val SHADER_KEY = "tool:colorGrade"

        const val EXTRA_UNIFORMS = """
        uniform vec3 uShadowTint;
        uniform float uShadowLum;
        uniform vec3 uMidtoneTint;
        uniform float uMidtoneLum;
        uniform vec3 uHighlightTint;
        uniform float uHighlightLum;
        uniform float uBalance;    // -1..1
        uniform float uBlending;   // 0..1
        uniform float uIntensity;  // 0..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 c = clamp(base.rgb, 0.0, 1.0);
        float l = getLuma(c);

        float pivot = clamp(0.5 - uBalance * 0.22, 0.22, 0.78);
        float overlap = mix(0.14, 0.45, uBlending);

        float wS = 1.0 - smoothstep(max(0.0, pivot - overlap * 1.4), min(1.0, pivot + overlap * 0.4), l);
        float wH = smoothstep(max(0.0, pivot - overlap * 0.4), min(1.0, pivot + overlap * 1.4), l);
        float wM = max(0.0, 1.0 - wS - wH);
        float wSum = max(1e-4, wS + wM + wH);
        wS /= wSum;
        wM /= wSum;
        wH /= wSum;

        vec3 graded = c;
        graded += uShadowTint * wS * (0.35 + 0.65 * (1.0 - l));
        graded += vec3(uShadowLum * 0.22 * wS) * (uShadowLum > 0.0 ? (1.0 - c * 0.35) : vec3(1.0));

        graded += uMidtoneTint * wM * 0.42;
        graded += vec3(uMidtoneLum * 0.22 * wM) * (uMidtoneLum > 0.0 ? (1.0 - c * 0.4) : vec3(1.0));

        graded += uHighlightTint * wH * (0.35 + 0.65 * l);
        graded += vec3(uHighlightLum * 0.22 * wH) * (uHighlightLum > 0.0 ? (1.0 - c * 0.55) : vec3(1.0));

        vec3 outColor = mix(c, clamp(softHighlightRoll(max(graded, 0.0), 0.86), 0.0, 1.0), uIntensity);
        edited = float4(outColor, base.a);
        """

        // Helper: convert hue (degrees) + saturation (%) -> RGB offset, matching Pipeline.ts wheelTint
        private fun wheelTint(hueDeg: Double, satPct: Double): FloatArray {
            val rad = hueDeg * PI / 180.0
            val s = (satPct / 100.0) * 0.45
            val r = cos(rad) * s
            val g = cos(rad - 2.0 * PI / 3.0) * s
            val b = cos(rad + 2.0 * PI / 3.0) * s
            return floatArrayOf(r.toFloat(), g.toFloat(), b.toFloat())
        }

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            val st = wheelTint(params.num("shadowsHue"), params.num("shadowsSat"))
            val mt = wheelTint(params.num("midtonesHue"), params.num("midtonesSat"))
            val ht = wheelTint(params.num("highlightsHue"), params.num("highlightsSat"))
            writer.vec3("uShadowTint", st[0], st[1], st[2])
            writer.float("uShadowLum", GpuParamMath.norm(params, "shadowsLum"))
            writer.vec3("uMidtoneTint", mt[0], mt[1], mt[2])
            writer.float("uMidtoneLum", GpuParamMath.norm(params, "midtonesLum"))
            writer.vec3("uHighlightTint", ht[0], ht[1], ht[2])
            writer.float("uHighlightLum", GpuParamMath.norm(params, "highlightsLum"))
            writer.float("uBalance", GpuParamMath.norm(params, "balance"))
            writer.float("uBlending", params.num("blending", 50.0).toFloat() / 100.0f)
            writer.float("uIntensity", params.num("intensity", 100.0).toFloat() / 100.0f)
        }
    }

    /**
     * curves — 256×1 RGBA8 LUT sampled at texel centers.
     *
     * The LUT is built on the CPU (Spline.monotoneHermite + CurvePresets) and passed
     * as a separate texture. The shader just samples it.
     * Uniform: uLutTex (sampler2D) — but in AGSL we use uniform shader for the LUT.
     * The LUT is a 256×1 bitmap bound via BitmapShader, whose eval coordinates are
     * bitmap pixels: texel centre for input c is `c * 255 + 0.5`.
     */
    object Curves {
        const val SHADER_KEY = "tool:curves"

        const val EXTRA_UNIFORMS = """
        uniform shader uLutTex;
        uniform float uHasLut;
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        if (uHasLut < 0.5) {
            edited = base;
        } else {
            vec3 c = clamp(base.rgb, 0.0, 1.0);
            // 256×1 BitmapShader is sampled in bitmap pixels, not normalized UVs.
            float r = uLutTex.eval(float2(c.r * 255.0 + 0.5, 0.5)).r;
            float g = uLutTex.eval(float2(c.g * 255.0 + 0.5, 0.5)).g;
            float b = uLutTex.eval(float2(c.b * 255.0 + 0.5, 0.5)).b;

            edited = float4(r, g, b, base.a);
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext, lutShader: Shader) {
            writer.input("uLutTex", lutShader)
        }

        /** Binder overload without LUT shader (for tests / preview without LUT). */
        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            // No scalar uniforms for curves; only the LUT texture input
        }
    }

    /**
     * vignette — Elliptical falloff with inner/outer brightness, roundness, feather.
     * Uses uTileBounds for tiled rendering context.
     */
    object Vignette {
        const val SHADER_KEY = "tool:vignette"

        const val EXTRA_UNIFORMS = """
        uniform vec4 uTileBounds;
        uniform vec2 uCenter;         // cx, 1-cy in top-left UV
        uniform float uAspect;
        uniform float uOuterBrightness; // -1..1
        uniform float uInnerBrightness; // -1..1
        uniform float uRoundness;       // 0..1
        uniform float uFeather;         // 0..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
        vec2 d = gUv - uCenter;
        // Blend between image-aspect oval (roundness=0) and true circle (roundness=1)
        vec2 aspectVec = vec2(mix(1.0, uAspect, uRoundness), 1.0);
        float dist = length(d * aspectVec) * 1.4142;

        float edgeStart = mix(0.28, 0.55, 1.0 - uFeather * 0.5);
        float edgeWidth = mix(0.12, 0.85, uFeather);
        float outerMask = smoothstep(edgeStart, edgeStart + edgeWidth, dist);
        float innerMask = 1.0 - outerMask;

        vec3 c = base.rgb;
        if (uOuterBrightness >= 0.0) {
            c = mix(c, min(vec3(1.0), c + uOuterBrightness * 0.75), outerMask);
        } else {
            c *= mix(1.0, 1.0 + uOuterBrightness * 0.92, outerMask);
        }

        if (uInnerBrightness >= 0.0) {
            c = c + vec3(uInnerBrightness * 0.45 * innerMask * (0.35 + 0.65 * (1.0 - c)));
        } else {
            c *= mix(1.0, 1.0 + uInnerBrightness * 0.7, innerMask);
        }

        edited = float4(clamp(c, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            val cx = params.num("centerX", 0.5)
            val cy = params.num("centerY", 0.5)
            // Web passes cy as 1 - cy (GL bottom-up). We use top-left, so cy is already correct.
            writer.vec2("uCenter", cx.toFloat(), (1.0 - cy).toFloat())
            writer.float("uAspect", ctx.aspect)
            writer.float("uOuterBrightness", GpuParamMath.norm(params, "outerBrightness", -35.0))
            writer.float("uInnerBrightness", GpuParamMath.norm(params, "innerBrightness", 0.0))
            writer.float("uRoundness", params.num("roundness", 50.0).toFloat() / 100.0f)
            writer.float("uFeather", params.num("feather", 60.0).toFloat() / 100.0f)
        }
    }

    /**
     * chromaticAberration — Radial RGB shift with multi-tap spectral blend.
     * Uses uTileBounds for tiled rendering context.
     */
    object ChromaticAberration {
        const val SHADER_KEY = "tool:chromaticAberration"

        const val EXTRA_UNIFORMS = """
        uniform vec4 uTileBounds;
        uniform float uAmount;  // -1..1
        uniform float uFalloff; // 0..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        if (abs(uAmount) < 1e-4) {
            edited = base;
        } else {
            vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
            vec2 d = gUv - 0.5;
            float dist = length(d) * 1.4142;
            float power = mix(0.6, 2.4, uFalloff);
            float strength = pow(dist, power) * uAmount * 0.018;
            vec2 dir = dist > 1e-5 ? (d / dist) * strength : vec2(0.0);

            // Multi-tap spectral blend per channel
            vec2 uvR1 = clamp(uv + dir * 0.85, vec2(0.0), vec2(1.0));
            vec2 uvR2 = clamp(uv + dir * 1.15, vec2(0.0), vec2(1.0));
            vec2 uvB1 = clamp(uv - dir * 0.85, vec2(0.0), vec2(1.0));
            vec2 uvB2 = clamp(uv - dir * 1.15, vec2(0.0), vec2(1.0));

            float r = 0.5 * (sampleSrc(uvR1).r + sampleSrc(uvR2).r);
            float g = base.g;
            float b = 0.5 * (sampleSrc(uvB1).b + sampleSrc(uvB2).b);

            edited = float4(r, g, b, base.a);
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            writer.float("uAmount", GpuParamMath.norm(params, "amount", 30.0))
            writer.float("uFalloff", params.num("falloff", 55.0).toFloat() / 100.0f)
        }
    }

    /**
     * blackAndWhite — Filter weights (6 presets) + contrast + brightness + grain.
     * Uses uTileBounds and uFullSize for grain coordinates.
     */
    object BlackAndWhite {
        const val SHADER_KEY = "tool:blackAndWhite"

        const val EXTRA_UNIFORMS = """
        uniform vec2 uFullSize;
        uniform vec4 uTileBounds;
        uniform vec3 uWeights;
        uniform float uContrast;   // -1..1
        uniform float uBrightness; // -1..1
        uniform float uGrain;      // 0..1
        uniform float uFrameSeed;  // per-frame noise offset
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        float mono = clamp(dot(base.rgb, uWeights), 0.0, 1.0);

        mono += uBrightness * 0.32;
        float cFactor = uContrast >= 0.0 ? 1.0 + uContrast * 1.15 : 1.0 + uContrast * 0.6;
        mono = (mono - 0.5) * cFactor + 0.5;
        mono = clamp(mono, 0.0, 1.0);

        if (uGrain > 1e-4) {
            vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
            vec2 px = gUv * uFullSize + uFrameSeed * 13.73;
            float g = (valueNoise(px * 0.65) * 0.65 + hash12(floor(px * 0.9)) * 0.35 - 0.5) * 2.0;
            float lw = smoothstep(0.02, 0.25, mono) * (1.0 - smoothstep(0.75, 0.99, mono));
            mono += g * uGrain * 0.14 * (0.35 + 0.65 * lw);
        }

        edited = float4(vec3(clamp(mono, 0.0, 1.0)), base.a);
        """

        // Filter weights matching Pipeline.ts filterMap
        private val FILTER_WEIGHTS = mapOf(
            "neutral" to floatArrayOf(0.299f, 0.587f, 0.114f),
            "red" to floatArrayOf(0.68f, 0.26f, 0.06f),
            "orange" to floatArrayOf(0.54f, 0.40f, 0.06f),
            "yellow" to floatArrayOf(0.42f, 0.52f, 0.06f),
            "green" to floatArrayOf(0.16f, 0.72f, 0.12f),
            "blue" to floatArrayOf(0.12f, 0.28f, 0.60f),
        )

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext, frameSeed: Float = 0f) {
            writer.vec2("uFullSize", ctx.fullWidth.toFloat(), ctx.fullHeight.toFloat())
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            val filter = params.str("filter", "neutral")
            val weights = FILTER_WEIGHTS[filter] ?: FILTER_WEIGHTS["neutral"]!!
            writer.vec3("uWeights", weights[0], weights[1], weights[2])
            writer.float("uContrast", GpuParamMath.norm(params, "contrast", 15.0))
            writer.float("uBrightness", GpuParamMath.norm(params, "brightness", 0.0))
            writer.float("uGrain", params.num("grain", 15.0).toFloat() / 100.0f)
            writer.float("uFrameSeed", frameSeed)
        }
    }

    /**
     * grainyFilm — 8 film styles + grain (styleStrength blends style, grain adds noise).
     * Uses uTileBounds and uFullSize for grain coordinates.
     */
    object GrainyFilm {
        const val SHADER_KEY = "tool:grainyFilm"

        const val EXTRA_UNIFORMS = """
        uniform vec2 uFullSize;
        uniform vec4 uTileBounds;
        uniform int uStyle;            // 0..7
        uniform float uGrain;          // 0..1
        uniform float uGrainSize;      // 0.1..1
        uniform float uStyleStrength;  // 0..1
        uniform float uFrameSeed;      // per-frame noise offset
        """

        const val EXTRA_FUNCTIONS = """
        vec3 applyFilmStyle(vec3 c, int style) {
            float l = getLuma(c);
            vec3 res = c;
            if (style == 0) {
                // Classic warm Kodak-inspired
                res = pow(max(c, 0.0), vec3(0.96, 1.0, 1.05));
                res.r += 0.025 * (1.0 - l);
                res.b -= 0.02 * l;
            } else if (style == 1) {
                // Cool Fuji-inspired emerald shadow
                res.g += 0.02 * (1.0 - l);
                res.b += 0.03 * (1.0 - l);
                res = (res - 0.5) * 1.08 + 0.5;
            } else if (style == 2) {
                // Matte faded cinema
                res = mix(vec3(0.06, 0.055, 0.05), res * 0.94 + 0.04, 0.92);
                res = mix(vec3(getLuma(res)), res, 0.85);
            } else if (style == 3) {
                // High-contrast slide film
                res = (res - 0.5) * 1.24 + 0.5;
                res = mix(vec3(getLuma(res)), res, 1.18);
            } else if (style == 4) {
                // Warm tungsten night
                res.r += 0.035;
                res.b += 0.045 * (1.0 - l);
                res = (res - 0.5) * 1.1 + 0.5;
            } else if (style == 5) {
                // Golden pastel
                res = mix(res, vec3(1.0, 0.94, 0.84) * res, 0.28);
                res = res * 0.95 + 0.04;
            } else if (style == 6) {
                // Teal & amber split
                res += mix(vec3(-0.02, 0.03, 0.05), vec3(0.05, 0.02, -0.03), smoothstep(0.2, 0.8, l));
            } else {
                // Monochrome silver film
                float bw = dot(c, vec3(0.3, 0.58, 0.12));
                res = vec3((bw - 0.5) * 1.18 + 0.5);
            }
            return clamp(res, 0.0, 1.0);
        }
        """

        const val BODY = """
        vec3 styled = mix(base.rgb, applyFilmStyle(base.rgb, uStyle), uStyleStrength);

        if (uGrain > 1e-4) {
            vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
            vec2 px = gUv * uFullSize;
            float scale = mix(1.2, 0.28, uGrainSize);
            vec2 gCoord = px * scale + uFrameSeed * 19.19;
            // Two-octave organic silver-halide grain
            float n1 = valueNoise(gCoord);
            float n2 = hash12(floor(gCoord * 1.37));
            float grainVal = ((n1 * 0.65 + n2 * 0.35) - 0.5) * 2.0;

            float l = getLuma(styled);
            // Film grain peaks in midtones/upper-shadows, tapers smoothly in clipped whites/pure blacks
            float lumaWeight = smoothstep(0.02, 0.25, l) * (1.0 - smoothstep(0.72, 0.99, l));
            float amp = uGrain * 0.16 * (0.35 + 0.65 * lumaWeight);
            styled += vec3(grainVal * amp);
        }

        edited = float4(clamp(styled, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext, frameSeed: Float = 0f) {
            writer.vec2("uFullSize", ctx.fullWidth.toFloat(), ctx.fullHeight.toFloat())
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            writer.int("uStyle", params.num("style", 0.0).toInt())
            writer.float("uGrain", params.num("grain", 30.0).toFloat() / 100.0f)
            writer.float("uGrainSize", params.num("size", 35.0).toFloat() / 100.0f)
            writer.float("uStyleStrength", params.num("styleStrength", 65.0).toFloat() / 100.0f)
            writer.float("uFrameSeed", frameSeed)
        }
    }

    /**
     * frames — 6 frame styles with width, roundness, color.
     * Uses uTileBounds and uFullSize for frame coordinates.
     */
    object Frames {
        const val SHADER_KEY = "tool:frames"

        const val EXTRA_UNIFORMS = """
        uniform vec2 uFullSize;
        uniform vec4 uTileBounds;
        uniform int uStyle;       // 0..5
        uniform float uWidth;     // 0..1
        uniform float uRoundness; // 0..1
        uniform vec3 uColor;
        """

        const val EXTRA_FUNCTIONS = """
        float roundedBoxSdf(vec2 p, vec2 b, float r) {
            vec2 q = abs(p) - b + r;
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
        }
        """

        const val BODY = """
        if (uWidth < 1e-4) {
            edited = base;
        } else {
            vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
            float aspect = uFullSize.x / max(1.0, uFullSize.y);
            vec2 p = (gUv - 0.5) * vec2(aspect, 1.0);
            float pad = uWidth * 0.14;
            vec2 halfExt = vec2(aspect * 0.5, 0.5) - vec2(pad);

            if (uStyle == 3) {
                // Polaroid extra bottom margin
                p.y -= pad * 0.65;
                halfExt.y -= pad * 0.55;
            }

            float r = uRoundness * min(halfExt.x, halfExt.y) * 0.45;
            if (uStyle == 2) r = max(r, 0.06);

            float d = roundedBoxSdf(p, halfExt, r);
            if (uStyle == 5) {
                // Organic wet-plate rough edge perturbation
                float grit = (fbm(gUv * vec2(26.0 * aspect, 26.0)) - 0.5) * 0.025 * (0.4 + uWidth);
                d += grit;
            }

            float pxSize = 1.5 / max(1.0, min(uFullSize.x, uFullSize.y));
            float frameMask = smoothstep(-pxSize, pxSize, d);

            vec3 frameCol = uColor;
            if (uStyle == 1) {
                // Double pinstripe
                float line = smoothstep(0.004, 0.0, abs(d - pad * 0.35));
                frameCol = mix(frameCol, vec3(1.0) - frameCol * 0.85, line * 0.7);
            } else if (uStyle == 4) {
                // Film sprocket holes along left/right or top/bottom borders
                frameCol = mix(uColor, vec3(0.06), 0.92);
                if (d > 0.0 && (abs(gUv.x - 0.5) > 0.5 - pad * 0.85)) {
                    float cellY = fract(gUv.y * 14.0);
                    float cellX = abs(gUv.x - (gUv.x < 0.5 ? pad * 0.42 : 1.0 - pad * 0.42));
                    if (cellY > 0.28 && cellY < 0.72 && cellX < pad * 0.22) {
                        frameCol = vec3(0.85);
                    }
                }
            }

            vec3 res = mix(base.rgb, frameCol, frameMask);
            edited = float4(res, base.a);
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.vec2("uFullSize", ctx.fullWidth.toFloat(), ctx.fullHeight.toFloat())
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            writer.int("uStyle", params.num("style", 0.0).toInt())
            writer.float("uWidth", params.num("width", 35.0).toFloat() / 100.0f)
            writer.float("uRoundness", params.num("roundness", 0.0).toFloat() / 100.0f)
            val color = GpuParamMath.parseHexColor(params.str("color", "#f5f4f0"))
            writer.vec3("uColor", color[0], color[1], color[2])
        }
    }

    // ========================================================================
    // Registry: maps tool ID -> shader spec + binder
    // ========================================================================

    /** Minimal descriptor for a tool shader. */
    data class ToolShaderSpec(
        val toolId: String,
        val shaderKey: String,
        val extraUniforms: String,
        val extraFunctions: String,
        val body: String,
        val bindUniforms: (UniformSink, JsonMap, ToolRenderContext, Float) -> Unit,
    ) {
        /** Assemble the complete AGSL source for this tool. */
        fun assemble(): String = AgslSource.buildToolShader(extraUniforms, extraFunctions, body)
    }

    /** All Batch A tool specs. */
    val BATCH_A_SPECS: List<ToolShaderSpec> = listOf(
        ToolShaderSpec("tuneImage", TuneImage.SHADER_KEY, TuneImage.EXTRA_UNIFORMS, TuneImage.EXTRA_FUNCTIONS, TuneImage.BODY) { w, p, c, f -> TuneImage.bindUniforms(w, p, c) },
        ToolShaderSpec("details", Details.SHADER_KEY, Details.EXTRA_UNIFORMS, Details.EXTRA_FUNCTIONS, Details.BODY) { w, p, c, f -> Details.bindUniforms(w, p, c) },
        ToolShaderSpec("whiteBalance", WhiteBalance.SHADER_KEY, WhiteBalance.EXTRA_UNIFORMS, WhiteBalance.EXTRA_FUNCTIONS, WhiteBalance.BODY) { w, p, c, f -> WhiteBalance.bindUniforms(w, p, c) },
        ToolShaderSpec("color", Color.SHADER_KEY, Color.EXTRA_UNIFORMS, Color.EXTRA_FUNCTIONS, Color.BODY) { w, p, c, f -> Color.bindUniforms(w, p, c) },
        ToolShaderSpec("colorGrade", ColorGrade.SHADER_KEY, ColorGrade.EXTRA_UNIFORMS, ColorGrade.EXTRA_FUNCTIONS, ColorGrade.BODY) { w, p, c, f -> ColorGrade.bindUniforms(w, p, c) },
        ToolShaderSpec("curves", Curves.SHADER_KEY, Curves.EXTRA_UNIFORMS, Curves.EXTRA_FUNCTIONS, Curves.BODY) { w, p, c, f -> Curves.bindUniforms(w, p, c) },
        ToolShaderSpec("vignette", Vignette.SHADER_KEY, Vignette.EXTRA_UNIFORMS, Vignette.EXTRA_FUNCTIONS, Vignette.BODY) { w, p, c, f -> Vignette.bindUniforms(w, p, c) },
        ToolShaderSpec("chromaticAberration", ChromaticAberration.SHADER_KEY, ChromaticAberration.EXTRA_UNIFORMS, ChromaticAberration.EXTRA_FUNCTIONS, ChromaticAberration.BODY) { w, p, c, f -> ChromaticAberration.bindUniforms(w, p, c) },
        ToolShaderSpec("blackAndWhite", BlackAndWhite.SHADER_KEY, BlackAndWhite.EXTRA_UNIFORMS, BlackAndWhite.EXTRA_FUNCTIONS, BlackAndWhite.BODY) { w, p, c, f -> BlackAndWhite.bindUniforms(w, p, c, f) },
        ToolShaderSpec("grainyFilm", GrainyFilm.SHADER_KEY, GrainyFilm.EXTRA_UNIFORMS, GrainyFilm.EXTRA_FUNCTIONS, GrainyFilm.BODY) { w, p, c, f -> GrainyFilm.bindUniforms(w, p, c, f) },
        ToolShaderSpec("frames", Frames.SHADER_KEY, Frames.EXTRA_UNIFORMS, Frames.EXTRA_FUNCTIONS, Frames.BODY) { w, p, c, f -> Frames.bindUniforms(w, p, c) },
    )

    /** Lookup by tool ID. */
    val BATCH_A_BY_ID: Map<String, ToolShaderSpec> = BATCH_A_SPECS.associateBy { it.toolId }

    /** Check if a tool ID is in Batch A. */
    fun isBatchA(toolId: String): Boolean = BATCH_A_BY_ID.containsKey(toolId)
}