package app.colorcrop.editor.engine.gpu

import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.mapList
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.str
import kotlin.math.max

/**
 * P3.5 Batch B: 13 styled / multi-pass / point-control tools.
 *
 * Every shader here follows the shared GLSL ES 3.00 source in
 * `shared/shaders/` in the read-only reference and the web uniform math in
 * `web/src/engine/gl/Pipeline.ts`. Multi-pass blur inputs from the web
 * (`uBlurTex`, `uBlurFine`, `uGlowTex`, `uHalo1..3`, ...) are inlined as
 * golden-angle disc gathers against `uTex` via the helpers in [AgslSource]
 * because one Android `RenderEffect` pass cannot fork "original + blurred".
 *
 * Coordinate convention: `uv = fragCoord / uSize` is top-left origin (y down).
 * Point centers are converted from the web GL bottom-up convention to the
 * top-left convention (dehaze / lensBlur / selective).
 */
object ToolShadersBatchB {

    private const val PI_F = 3.14159265358979323846

    // ========================================================================
    // Style tools: retrolux / drama / noir / grunge
    // ========================================================================

    object Retrolux {
        const val SHADER_KEY = "tool:retrolux"

        const val EXTRA_UNIFORMS = """
        uniform vec2 uFullSize;
        uniform vec4 uTileBounds;
        uniform int uStyle;         // 0..7
        uniform float uBrightness;  // -1..1
        uniform float uSaturation;  // -1..1
        uniform float uContrast;    // -1..1
        uniform float uLightLeaks;  // 0..1
        uniform float uScratches;   // 0..1
        uniform float uGrain;       // 0..1
        uniform float uFrameSeed;
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 c = base.rgb;
        float l = getLuma(c);
        if (uStyle == 0) {
            c = c * vec3(1.06, 0.98, 0.88) + vec3(0.03, 0.01, 0.05) * (1.0 - l);
        } else if (uStyle == 1) {
            c = c * vec3(0.95, 1.04, 0.96) + vec3(0.04, 0.02, 0.0);
        } else if (uStyle == 2) {
            c = c * vec3(1.08, 0.94, 1.04) + vec3(0.02, 0.0, 0.06) * (1.0 - l);
        } else if (uStyle == 3) {
            c = mix(vec3(0.06, 0.05, 0.04), c * vec3(1.02, 0.97, 0.86), 0.9);
        } else {
            float shift = float(uStyle) * 0.02;
            c = c * vec3(1.0 + shift, 1.0, 1.04 - shift) + 0.025;
        }

        c += vec3(uBrightness * 0.25);
        if (abs(uContrast) > 1e-4) {
            c = applyContrastCurve(c, uContrast);
        }
        float l2 = getLuma(c);
        c = mix(vec3(l2), c, uSaturation >= 0.0 ? 1.0 + uSaturation * 0.8 : 1.0 + uSaturation);
        c = clamp(c, 0.0, 1.0);

        vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
        if (uLightLeaks > 1e-4) {
            float seed = float(uStyle) * 2.13 + 1.0;
            vec2 p1 = vec2(0.12 + 0.7 * fract(seed * 0.37), 0.15 + 0.7 * fract(seed * 0.71));
            vec2 p2 = vec2(1.0 - p1.x, 0.85 - p1.y * 0.5);
            vec2 leakD = gUv - p1;
            float flare1 = exp(-dot(leakD, leakD) * 5.5);
            float dx = gUv.x - p2.x;
            float flare2 = exp(-dx * dx * 14.0) * (0.5 + 0.5 * fbm(gUv * 4.0 + seed));
            vec3 leakCol = flare1 * vec3(1.0, 0.42, 0.12) + flare2 * vec3(0.95, 0.18, 0.45);
            c = 1.0 - (1.0 - c) * (1.0 - clamp(leakCol * uLightLeaks * 0.85, 0.0, 0.92));
        }

        if (uScratches > 1e-4) {
            float seed = float(uStyle) * 7.3;
            float streakX = hash12(vec2(floor(gUv.x * 260.0), seed));
            float streakMask = smoothstep(0.992, 0.999, streakX) * smoothstep(0.35, 0.8, valueNoise(vec2(gUv.x * 35.0, gUv.y * 6.0 + seed)));
            float dust = smoothstep(0.9965, 0.9995, hash12(floor(gUv * 240.0 + seed)));
            float marks = clamp(streakMask * 0.7 + dust * 0.85, 0.0, 1.0) * uScratches;
            c = mix(c, vec3(0.92, 0.90, 0.85), marks * 0.65);
        }

        if (uGrain > 1e-4) {
            vec2 px = gUv * uFullSize + uFrameSeed * 31.17;
            float g = (valueNoise(px * 0.55) - 0.5) * uGrain * 0.18;
            c += vec3(g);
        }

        edited = float4(clamp(c, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext, frameSeed: Float = 0f) {
            writer.vec2("uFullSize", ctx.fullWidth.toFloat(), ctx.fullHeight.toFloat())
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            writer.int("uStyle", params.num("style", 0.0).toInt())
            writer.float("uBrightness", GpuParamMath.norm(params, "brightness", 0.0))
            writer.float("uSaturation", GpuParamMath.norm(params, "saturation", -10.0))
            writer.float("uContrast", GpuParamMath.norm(params, "contrast", 15.0))
            writer.float("uLightLeaks", GpuParamMath.norm(params, "lightLeaks", 45.0))
            writer.float("uScratches", GpuParamMath.norm(params, "scratches", 30.0))
            writer.float("uGrain", GpuParamMath.norm(params, "grain", 25.0))
            writer.float("uFrameSeed", frameSeed)
        }
    }

    object Drama {
        const val SHADER_KEY = "tool:drama"

        const val EXTRA_UNIFORMS = """
        uniform int uStyle;         // 0..5
        uniform float uStrength;    // 0..1
        uniform float uSaturation;  // -1..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 c = clamp(base.rgb, 0.0, 1.0);
        float l = getLuma(c);
        float3 blur = blurDisc16(uv, max(8.0, min(uSize.x, uSize.y) * 0.03));
        float lBlur = getLuma(blur);

        float detail = (l - lBlur) / (1.0 + abs(l - lBlur) * 3.5);
        float dramaticL = l + detail * (1.2 + uStrength * 1.1);
        dramaticL = clamp((dramaticL - 0.48) * (1.0 + uStrength * 0.55) + 0.48, 0.0, 1.0);

        if (uStyle == 1) dramaticL = clamp(dramaticL + 0.08 * uStrength, 0.0, 1.0);
        if (uStyle == 2 || uStyle == 3) dramaticL = clamp(dramaticL - 0.07 * uStrength, 0.0, 1.0);

        float ratio = l > 1e-3 ? dramaticL / l : 1.0;
        vec3 res = mix(c, clamp(c * mix(1.0, ratio, 0.9), 0.0, 1.0), uStrength);

        if (uStyle == 4) res *= vec3(0.95, 0.99, 1.08);
        if (uStyle == 5) res *= vec3(1.06, 1.0, 0.92);

        float l2 = getLuma(res);
        float sat = uSaturation >= 0.0 ? 1.0 + uSaturation * 0.8 : 1.0 + uSaturation;
        res = mix(vec3(l2), res, sat);

        edited = float4(clamp(res, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.int("uStyle", params.num("style", 0.0).toInt())
            writer.float("uStrength", GpuParamMath.norm(params, "strength", 60.0))
            writer.float("uSaturation", GpuParamMath.norm(params, "saturation", -20.0))
        }
    }

    object Noir {
        const val SHADER_KEY = "tool:noir"

        const val EXTRA_UNIFORMS = """
        uniform vec2 uFullSize;
        uniform vec4 uTileBounds;
        uniform int uStyle;         // 0..5
        uniform float uBrightness;  // -1..1
        uniform float uWash;        // 0..1
        uniform float uGrain;       // 0..1
        uniform float uStrength;    // 0..1
        uniform float uFrameSeed;
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 weights = uStyle == 1 ? vec3(0.45, 0.45, 0.1) : (uStyle == 2 ? vec3(0.2, 0.5, 0.3) : vec3(0.32, 0.54, 0.14));
        float bw = clamp(dot(base.rgb, weights), 0.0, 1.0);

        float contrast = uStyle == 3 ? 1.55 : 1.35;
        float moody = clamp((bw - 0.48) * contrast + 0.46 + uBrightness * 0.25, 0.0, 1.0);
        moody = mix(uWash * 0.18, 1.0 - uWash * 0.05, moody);

        vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
        float dist = length(gUv - 0.5) * 1.4142;
        moody *= 1.0 - smoothstep(0.35, 1.08, dist) * 0.42;

        if (uGrain > 1e-4) {
            vec2 px = gUv * uFullSize + uFrameSeed * 23.41;
            float g = (valueNoise(px * 0.6) - 0.5) * uGrain * 0.18;
            moody += g;
        }

        vec3 tint = uStyle == 4 ? vec3(1.03, 0.99, 0.94) : (uStyle == 5 ? vec3(0.94, 0.98, 1.04) : vec3(1.0));
        vec3 finalNoir = clamp(vec3(moody) * tint, 0.0, 1.0);
        edited = float4(mix(base.rgb, finalNoir, uStrength), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext, frameSeed: Float = 0f) {
            writer.vec2("uFullSize", ctx.fullWidth.toFloat(), ctx.fullHeight.toFloat())
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            writer.int("uStyle", params.num("style", 0.0).toInt())
            writer.float("uBrightness", GpuParamMath.norm(params, "brightness", 0.0))
            writer.float("uWash", GpuParamMath.norm(params, "wash", 25.0))
            writer.float("uGrain", GpuParamMath.norm(params, "grain", 30.0))
            writer.float("uStrength", GpuParamMath.norm(params, "strength", 75.0))
            writer.float("uFrameSeed", frameSeed)
        }
    }

    object Grunge {
        const val SHADER_KEY = "tool:grunge"

        const val EXTRA_UNIFORMS = """
        uniform vec4 uTileBounds;
        uniform int uStyle;          // 0..5
        uniform float uTextureStr;   // 0..1
        uniform float uContrast;     // -1..1
        uniform float uBrightness;   // -1..1
        uniform float uSaturation;   // -1..1
        uniform float uSeed;
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 c = base.rgb;
        vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
        vec2 p = gUv * 8.0 + vec2(uSeed * 1.73, uSeed * 3.11);
        float nCoarse = fbm(p);
        float nFine = fbm(p * 4.7 + vec2(9.2, 4.1));
        float grit = nCoarse * 0.6 + nFine * 0.4;
        float vignette = smoothstep(0.25, 1.05, length(gUv - 0.5) * 1.4142);

        c += vec3(uBrightness * 0.25);
        if (abs(uContrast) > 1e-4) {
            c = applyContrastCurve(c, uContrast);
        }

        vec3 tint = vec3(1.0);
        if (uStyle == 0) tint = vec3(1.04, 0.98, 0.88);
        else if (uStyle == 1) tint = vec3(0.92, 1.02, 0.96);
        else if (uStyle == 2) tint = vec3(0.94, 0.95, 1.06);
        else if (uStyle == 3) tint = vec3(1.06, 0.93, 0.92);
        else if (uStyle == 4) tint = vec3(1.02, 0.96, 0.82);
        else tint = vec3(0.90, 0.96, 1.02);

        c *= tint;
        float gritDelta = (grit - 0.5) * 0.85;
        vec3 textured = c + vec3(gritDelta * (0.4 + 0.6 * vignette));
        c = mix(c, textured, uTextureStr);
        c *= 1.0 - vignette * uTextureStr * 0.38;

        float l = getLuma(c);
        float sat = uSaturation >= 0.0 ? 1.0 + uSaturation * 0.85 : 1.0 + uSaturation;
        c = mix(vec3(l), c, sat);

        edited = float4(clamp(c, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            writer.int("uStyle", params.num("style", 0.0).toInt())
            writer.float("uTextureStr", GpuParamMath.norm(params, "textureStrength", 55.0))
            writer.float("uContrast", GpuParamMath.norm(params, "contrast", 25.0))
            writer.float("uBrightness", GpuParamMath.norm(params, "brightness", -5.0))
            writer.float("uSaturation", GpuParamMath.norm(params, "saturation", -35.0))
            writer.float("uSeed", params.num("seed", 17.0).toFloat())
        }
    }

    // ========================================================================
    // Refine tools: dehaze / tonalContrast / hdrScape
    // ========================================================================

    object Dehaze {
        const val SHADER_KEY = "tool:dehaze"

        const val EXTRA_UNIFORMS = """
        uniform float uAmount; // -1..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        if (abs(uAmount) >= 1e-4) {
            vec3 c = base.rgb;
            float r = max(10.0, min(uSize.x, uSize.y) * 0.035);
            float dark = clamp(darkBlurDisc8(uv, r), 0.0, 0.95);
            vec3 localRgb = blurRgbDisc8(uv, r);
            vec3 airlight = mix(vec3(0.86, 0.90, 0.96), clamp(localRgb, 0.65, 1.0), 0.35);

            if (uAmount > 0.0) {
                float omega = uAmount * 0.85;
                float t = clamp(1.0 - omega * dark, 0.22, 1.0);
                vec3 recovered = (c - airlight * (1.0 - t)) / t;
                recovered = softHighlightRoll(max(recovered, vec3(0.0)), 0.92);
                float l = getLuma(recovered);
                recovered = mix(vec3(l), recovered, 1.0 + uAmount * 0.14);
                edited = float4(clamp(recovered, 0.0, 1.0), base.a);
            } else {
                float hazeAmt = -uAmount * 0.65;
                float lum = getLuma(c);
                float depthWeight = mix(0.65, 1.0, smoothstep(0.1, 0.9, lum));
                vec3 hazed = mix(c, airlight, hazeAmt * depthWeight);
                edited = float4(clamp(hazed, 0.0, 1.0), base.a);
            }
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uAmount", GpuParamMath.norm(params, "amount", 0.0))
        }
    }

    object TonalContrast {
        const val SHADER_KEY = "tool:tonalContrast"

        const val EXTRA_UNIFORMS = """
        uniform float uLowTones;    // 0..1
        uniform float uMidTones;    // 0..1
        uniform float uHighTones;   // 0..1
        uniform float uProtectSkin; // 0..1
        """

        const val EXTRA_FUNCTIONS = """
        float skinProbability(float3 c) {
            float cb = 0.5 - 0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b;
            float cr = 0.5 + 0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b;
            float tCb = (cb - 0.38) / 0.09;
            float tCr = (cr - 0.62) / 0.09;
            float wCb = exp(-tCb * tCb);
            float wCr = exp(-tCr * tCr);
            float l = getLuma(c);
            float wL = smoothstep(0.12, 0.28, l) * (1.0 - smoothstep(0.82, 0.96, l));
            return clamp(wCb * wCr * wL, 0.0, 1.0);
        }
        """

        const val BODY = """
        vec3 c = base.rgb;
        float l = getLuma(c);

        float lFine = getLuma(blurDisc8(uv, max(3.0, min(uSize.x, uSize.y) * 0.01)));
        float lCoarse = getLuma(blurDisc16(uv, max(12.0, min(uSize.x, uSize.y) * 0.045)));

        float detailFine = l - lFine;
        float detailMed = lFine - lCoarse;
        float detail = detailFine * 0.65 + detailMed * 0.55;
        detail = detail / (1.0 + abs(detail) * 4.5);

        float wLow = pow(clamp(1.0 - l * 1.8, 0.0, 1.0), 1.4);
        float midT = (l - 0.5) / 0.28;
        float wMid = exp(-midT * midT);
        float wHigh = pow(clamp((l - 0.42) / 0.58, 0.0, 1.0), 1.4);

        float skinMask = 1.0 - skinProbability(c) * uProtectSkin * 0.85;
        float gain = (uLowTones * wLow + uMidTones * wMid + uHighTones * wHigh) * 1.45 * skinMask;

        vec3 res = c + vec3(detail * gain);
        float lAfter = clamp(getLuma(res), 0.0, 1.0);
        if (l > 1e-3) {
            res = mix(res, c * (lAfter / l), 0.25);
        }
        edited = float4(clamp(res, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uLowTones", GpuParamMath.norm(params, "lowTones", 0.0))
            writer.float("uMidTones", GpuParamMath.norm(params, "midTones", 0.0))
            writer.float("uHighTones", GpuParamMath.norm(params, "highTones", 0.0))
            writer.float("uProtectSkin", GpuParamMath.norm(params, "protectSkin", 50.0))
        }
    }

    object HdrScape {
        const val SHADER_KEY = "tool:hdrScape"

        const val EXTRA_UNIFORMS = """
        uniform int uStyle;         // 0=Nature, 1=People, 2=Fine, 3=Strong
        uniform float uStrength;    // 0..1
        uniform float uBrightness;  // -1..1
        uniform float uSaturation;  // -1..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 c = clamp(base.rgb, 0.0, 1.0);
        float l = getLuma(c);
        float lFine = getLuma(blurDisc8(uv, max(4.0, min(uSize.x, uSize.y) * 0.014)));
        float lCoarse = getLuma(blurDisc16(uv, max(16.0, min(uSize.x, uSize.y) * 0.055)));

        float dFineRaw = l - lFine;
        float dCoarseRaw = lFine - lCoarse;
        float edgeStopFine = exp(-dFineRaw * dFineRaw * 18.0);
        float lCoarseD = l - lCoarse;
        float edgeStopCoarse = exp(-lCoarseD * lCoarseD * 14.0);
        float dFine = (dFineRaw / (1.0 + abs(dFineRaw) * 6.0)) * mix(0.25, 1.0, edgeStopFine);
        float dCoarse = (dCoarseRaw / (1.0 + abs(dCoarseRaw) * 5.0)) * mix(0.15, 1.0, edgeStopCoarse);

        float detailScale = uStyle == 1 ? 0.85 : (uStyle == 3 ? 1.65 : (uStyle == 2 ? 1.35 : 1.15));
        float targetL = l + (dFine * 0.9 + dCoarse * 0.65) * detailScale * uStrength;
        float compressed = mix(targetL, 0.5 + (targetL - 0.5) * 0.84 + (0.5 - lCoarse) * 0.28 * edgeStopCoarse * uStrength, uStrength * 0.72);
        compressed = clamp(compressed + uBrightness * 0.25, 0.0, 1.0);

        float ratio = l > 1e-3 ? compressed / l : 1.0;
        vec3 hdr = clamp(c * mix(1.0, ratio, 0.85) + vec3(compressed - l) * 0.15, 0.0, 1.0);

        float satBoost = uStyle == 1 ? 0.65 : 1.0;
        float lOut = getLuma(hdr);
        float s = uSaturation >= 0.0 ? 1.0 + uSaturation * 0.85 * satBoost : 1.0 + uSaturation;
        hdr = mix(vec3(lOut), hdr, s);

        edited = float4(clamp(softHighlightRoll(hdr, 0.92), 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.int("uStyle", params.num("style", 0.0).toInt())
            writer.float("uStrength", GpuParamMath.norm(params, "strength", 45.0))
            writer.float("uBrightness", GpuParamMath.norm(params, "brightness", 0.0))
            writer.float("uSaturation", GpuParamMath.norm(params, "saturation", 20.0))
        }
    }

    // ========================================================================
    // Glow tools: bloom / halation / glamourGlow
    // ========================================================================

    object Bloom {
        const val SHADER_KEY = "tool:bloom"

        const val EXTRA_UNIFORMS = """
        uniform float uThreshold; // 0..1
        uniform float uIntensity; // 0..1
        uniform float uRadius;    // 0.1..1
        uniform float uWarmth;    // 0..1
        """

        const val EXTRA_FUNCTIONS = ""

        // Pyramid levels replace the web 4-level blurred pyramid (passRadius 4.0):
        // effective full-res disc radii 8 / 16 / 32 / 64 px.
        const val BODY = """
        vec3 b1 = brightBlurDisc8(uv, 8.0, uThreshold);
        vec3 b2 = brightBlurDisc8(uv, 16.0, uThreshold);
        vec3 b3 = brightBlurDisc8(uv, 32.0, uThreshold);
        vec3 b4 = brightBlurDisc8(uv, 64.0, uThreshold);

        float r = uRadius;
        vec3 bloom = (b1 * 0.36 + b2 * (0.28 + 0.1 * r) + b3 * (0.22 + 0.18 * r) + b4 * (0.14 + 0.25 * r)) / (1.0 + 0.53 * r);
        vec3 warmTint = mix(vec3(1.0), vec3(1.18, 0.98, 0.76), uWarmth);
        bloom *= warmTint * uIntensity * 1.45;

        vec3 outC = 1.0 - (1.0 - clamp(base.rgb, 0.0, 1.0)) * (1.0 - clamp(bloom, 0.0, 0.95));
        edited = float4(clamp(outC, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uThreshold", GpuParamMath.norm(params, "threshold", 65.0))
            writer.float("uIntensity", GpuParamMath.norm(params, "intensity", 45.0))
            writer.float("uRadius", GpuParamMath.norm(params, "radius", 55.0))
            writer.float("uWarmth", GpuParamMath.norm(params, "warmth", 25.0))
        }
    }

    object Halation {
        const val SHADER_KEY = "tool:halation"

        const val EXTRA_UNIFORMS = """
        uniform float uThreshold; // 0..1
        uniform float uIntensity; // 0..1
        uniform float uSpread;    // 0.1..1
        uniform float uHueShift;  // -1..1 (web passes hueShift / 30)
        """

        const val EXTRA_FUNCTIONS = ""

        // Pyramid levels replace the web 3-level blurred pyramid (passRadius 4.5):
        // effective full-res disc radii 9 / 18 / 36 px.
        const val BODY = """
        vec3 h1 = brightBlurDisc8(uv, 9.0, uThreshold);
        vec3 h2 = brightBlurDisc8(uv, 18.0, uThreshold);
        vec3 h3 = brightBlurDisc8(uv, 36.0, uThreshold);

        vec3 scatter = mix(h1 * 0.65 + h2 * 0.35, h1 * 0.25 + h2 * 0.4 + h3 * 0.35, uSpread);
        float energy = getLuma(scatter);

        vec3 haloColor = vec3(
            1.0,
            clamp(0.24 + uHueShift * 0.22, 0.04, 0.58),
            clamp(0.05 + max(0.0, -uHueShift) * 0.12, 0.0, 0.25)
        );
        vec3 glow = haloColor * energy * uIntensity * 1.85;

        vec3 outC = 1.0 - (1.0 - clamp(base.rgb, 0.0, 1.0)) * (1.0 - clamp(glow, 0.0, 0.92));
        edited = float4(clamp(outC, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uThreshold", GpuParamMath.norm(params, "threshold", 72.0))
            writer.float("uIntensity", GpuParamMath.norm(params, "intensity", 50.0))
            writer.float("uSpread", GpuParamMath.norm(params, "spread", 50.0))
            writer.float("uHueShift", params.num("hueShift", 0.0).toFloat() / 30.0f)
        }
    }

    object GlamourGlow {
        const val SHADER_KEY = "tool:glamourGlow"

        const val EXTRA_UNIFORMS = """
        uniform float uGlow;       // 0..1
        uniform float uSaturation; // -1..1
        uniform float uWarmth;     // -1..1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 c = clamp(base.rgb, 0.0, 1.0);
        vec3 blur = clamp(blurDisc16(uv, max(8.0, min(uSize.x, uSize.y) * 0.035)), 0.0, 1.0);

        vec3 blurPop = clamp((blur - 0.45) * 1.28 + 0.5, 0.0, 1.0);
        vec3 screenGlow = 1.0 - (1.0 - c) * (1.0 - blurPop * 0.72);
        vec3 softLight = mix(2.0 * c * blurPop, 1.0 - 2.0 * (1.0 - c) * (1.0 - blurPop), step(vec3(0.5), blurPop));
        vec3 dreamy = mix(softLight, screenGlow, 0.62);
        vec3 res = mix(c, dreamy, uGlow * 0.92);

        if (abs(uWarmth) > 1e-4) {
            float l = getLuma(res);
            res.r += uWarmth * 0.095 * (0.35 + 0.65 * uGlow);
            res.g += uWarmth * 0.025 * (0.35 + 0.65 * uGlow);
            res.b -= uWarmth * 0.105 * (0.35 + 0.65 * uGlow);
            res += vec3(l - getLuma(res)) * 0.35;
        }

        if (abs(uSaturation) > 1e-4) {
            float l = getLuma(res);
            float s = uSaturation >= 0.0 ? 1.0 + uSaturation * 0.95 : 1.0 + uSaturation;
            res = mix(vec3(l), res, s);
        }

        edited = float4(clamp(softHighlightRoll(res, 0.92), 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uGlow", GpuParamMath.norm(params, "glow", 40.0))
            writer.float("uSaturation", GpuParamMath.norm(params, "saturation", 15.0))
            writer.float("uWarmth", GpuParamMath.norm(params, "warmth", 15.0))
        }
    }

    // ========================================================================
    // Style / focus: vintage / lensBlur
    // ========================================================================

    object Vintage {
        const val SHADER_KEY = "tool:vintage"

        const val EXTRA_UNIFORMS = """
        uniform vec4 uTileBounds;
        uniform int uStyle;         // 0..11
        uniform float uStrength;    // 0..1
        uniform float uBrightness;  // -1..1
        uniform float uSaturation;  // -1..1
        uniform float uVignette;    // 0..1
        uniform float uBlur;        // 0..1
        """

        const val EXTRA_FUNCTIONS = """
        vec3 vintageGrade(vec3 c, int s) {
            float l = getLuma(c);
            vec3 r = c;
            if (s == 0) {
                r = vec3(pow(c.r, 0.94), pow(c.g, 1.0), pow(c.b, 1.12)) + vec3(0.04, 0.02, 0.05) * (1.0 - l);
            } else if (s == 1) {
                r = vec3(c.r * 1.05, c.g * 0.98 + 0.02, c.b * 0.88 + 0.05);
            } else if (s == 2) {
                r = mix(vec3(0.05, 0.07, 0.09), c * vec3(0.95, 1.02, 0.96), 0.94);
            } else if (s == 3) {
                r = c * vec3(1.08, 0.99, 0.84) + vec3(0.04, 0.02, 0.0);
            } else if (s == 4) {
                r = c * vec3(0.92, 0.98, 1.08) + vec3(0.02, 0.03, 0.06) * (1.0 - l);
            } else if (s == 5) {
                r = vec3(pow(c.r, 0.88), pow(c.g, 0.95), pow(c.b, 1.18)) * 0.92 + 0.06;
            } else if (s == 6) {
                r = mix(c, vec3(l * 1.08, l * 0.96, l * 0.82), 0.45);
            } else if (s == 7) {
                r = c + mix(vec3(0.02, 0.06, 0.06), vec3(0.06, 0.02, -0.02), l);
            } else if (s == 8) {
                r = vec3(c.r * 1.08, c.g * 0.92 + 0.03, c.b * 0.98 + 0.04);
            } else if (s == 9) {
                r = mix(vec3(0.08, 0.06, 0.04), (c - 0.5) * 1.16 + 0.5, 0.88);
            } else if (s == 10) {
                r = c * vec3(0.94, 1.04, 0.92) + vec3(0.02, 0.04, 0.01) * (1.0 - l);
            } else {
                r = mix(vec3(l), c, 0.55) * vec3(1.06, 0.99, 0.90) + 0.03;
            }
            return clamp(r, 0.0, 1.0);
        }
        """

        const val BODY = """
        vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
        float dist = length(gUv - 0.5) * 1.4142;

        float edgeMask = smoothstep(0.28, 1.0, dist) * uBlur * 0.85;
        vec3 baseC = base.rgb;
        if (edgeMask > 1e-4) {
            vec3 blur = blurDisc12(uv, max(6.0, min(uSize.x, uSize.y) * 0.025));
            baseC = mix(base.rgb, blur, edgeMask);
        }

        vec3 styled = mix(baseC, vintageGrade(baseC, uStyle), uStrength);
        styled += vec3(uBrightness * 0.3);

        float l = getLuma(styled);
        float satScale = uSaturation >= 0.0 ? 1.0 + uSaturation * 0.8 : 1.0 + uSaturation;
        styled = mix(vec3(l), styled, satScale);

        float vig = smoothstep(0.32, 1.05, dist) * uVignette * 0.72;
        styled *= 1.0 - vig;

        edited = float4(clamp(styled, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            writer.int("uStyle", params.num("style", 0.0).toInt())
            writer.float("uStrength", GpuParamMath.norm(params, "strength", 70.0))
            writer.float("uBrightness", GpuParamMath.norm(params, "brightness", 0.0))
            writer.float("uSaturation", GpuParamMath.norm(params, "saturation", -10.0))
            writer.float("uVignette", GpuParamMath.norm(params, "vignette", 35.0))
            writer.float("uBlur", GpuParamMath.norm(params, "blur", 15.0))
        }
    }

    object LensBlur {
        const val SHADER_KEY = "tool:lensBlur"

        const val EXTRA_UNIFORMS = """
        uniform vec4 uTileBounds;
        uniform vec2 uTexelSize;
        uniform vec2 uCenter;
        uniform float uAspect;
        uniform int uMode;           // 0 = radial, 1 = linear
        uniform float uBlurStrength; // 0..1
        uniform float uTransition;   // 0..1
        uniform float uVignette;     // 0..1
        uniform float uRadius;       // 0.05..0.8 (image-height units)
        uniform float uAngle;        // radians
        uniform shader uBlurNear;
        uniform vec2 uBlurNearSize;
        uniform shader uBlurFar;
        uniform vec2 uBlurFarSize;
        uniform float uHasBlurPyramid;
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 sharp = base.rgb;
        vec2 gUv = uTileBounds.xy + uv * uTileBounds.zw;
        vec2 d = gUv - uCenter;
        vec2 dAspect = vec2(d.x * uAspect, d.y);

        float dist;
        if (uMode == 0) {
            dist = length(dAspect);
        } else {
            vec2 normal = vec2(sin(uAngle), cos(uAngle));
            dist = abs(dot(dAspect, normal));
        }

        float transWidth = mix(0.04, 0.52, uTransition);
        float mask = smoothstep(uRadius, uRadius + transWidth, dist);
        float blurAmt = clamp(mask * uBlurStrength, 0.0, 1.0);

        vec3 res = sharp;
        if (blurAmt > 1e-4) {
            vec3 nearB;
            vec3 farB;
            if (uHasBlurPyramid > 0.5) {
                vec2 clampedUv = clampUv(uv);
                nearB = float3(uBlurNear.eval(clampedUv * max(uBlurNearSize, float2(1.0))).rgb);
                farB = float3(uBlurFar.eval(clampedUv * max(uBlurFarSize, float2(1.0))).rgb);
                // Compact overlapping 12-tap micro disc bridges sharp -> pyramid
                // with zero sparse-tap ringing or double-halo along the transition.
                vec3 microBlur = sharp;
                float microRadius = min(2.8, blurAmt * 9.0);
                if (microRadius > 0.15 && blurAmt < 0.62) {
                    vec3 mSum = sharp;
                    float mWeight = 1.0;
                    float golden = 2.39996323;
                    for (int i = 0; i < 12; i++) {
                        float fi = float(i);
                        float r = sqrt((fi + 0.5) / 12.0) * microRadius;
                        float theta = fi * golden;
                        vec2 offset = vec2(cos(theta), sin(theta)) * r * uTexelSize;
                        vec3 s = sampleSrc(uv + offset);
                        float w = 1.0 + pow(max(s.r, max(s.g, s.b)), 3.5) * 0.9;
                        mSum += s * w;
                        mWeight += w;
                    }
                    microBlur = mSum / max(mWeight, 1e-4);
                }
                vec3 pyramid = mix(nearB, farB, smoothstep(0.30, 0.96, blurAmt));
                vec3 low = mix(sharp, microBlur, smoothstep(0.0, 0.22, blurAmt));
                res = mix(low, pyramid, smoothstep(0.16, 0.60, blurAmt));
            } else {
                float minDim = min(uSize.x, uSize.y);
                nearB = blurDisc12(uv, max(2.0, minDim * 0.012 * (0.25 + uBlurStrength)));
                farB = blurDisc16(uv, max(6.0, minDim * 0.042 * (0.25 + uBlurStrength)));
                vec3 multiBlur = mix(nearB, farB, smoothstep(0.28, 0.95, blurAmt));
                res = mix(sharp, multiBlur, smoothstep(0.0, 0.28, blurAmt));
            }
        }

        if (uVignette > 1e-4) {
            float vig = smoothstep(0.30, 1.05, length(gUv - 0.5) * 1.414);
            res *= mix(1.0, 1.0 - uVignette * 0.72, vig);
        }

        edited = float4(clamp(res, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.vec4("uTileBounds", ctx.tileBounds()[0], ctx.tileBounds()[1], ctx.tileBounds()[2], ctx.tileBounds()[3])
            writer.vec2("uTexelSize", 1.0f / ctx.w, 1.0f / ctx.h)
            val cx = params.num("centerX", 0.5).toFloat()
            val cy = params.num("centerY", 0.5).toFloat()
            // Top-left origin: the web GL shader receives (centerX, 1 - centerY).
            writer.vec2("uCenter", cx, cy)
            writer.float("uAspect", ctx.w / max(1f, ctx.h))
            writer.int("uMode", if (params.str("mode", "radial") == "linear") 1 else 0)
            writer.float("uBlurStrength", GpuParamMath.norm(params, "blurStrength", 35.0))
            writer.float("uTransition", GpuParamMath.norm(params, "transition", 40.0))
            writer.float("uVignette", GpuParamMath.norm(params, "vignette", 0.0))
            val rawRadius = params.num("radius", 28.0)
            val normRadius = if (rawRadius > 1.0) rawRadius / 100.0 else rawRadius
            writer.float("uRadius", normRadius.toFloat())
            writer.float("uAngle", (params.num("angle", 0.0) * PI_F / 180.0).toFloat())
        }
    }

    // ========================================================================
    // Selective (up to 8 U-Point-style control points)
    // ========================================================================

    object Selective {
        const val SHADER_KEY = "tool:selective"

        const val EXTRA_UNIFORMS = """
        uniform float uAspect;
        uniform int uCount;
        uniform int uShowMaskIndex;      // -1 = normal, 0..7 = highlight point mask
        uniform float uPointPosRad[32];  // per point: x, y (top-left UV), radius, unused
        uniform float uPointAdj[48];     // per point: brightness, contrast, structure, saturation, temperature, tint
        uniform float uPointColor[24];   // per point: sampled target RGB
        """

        const val EXTRA_FUNCTIONS = """
        float selectiveCb(float3 c) {
            return dot(c, float3(-0.114572, -0.385428, 0.5));
        }

        float selectiveCr(float3 c) {
            return dot(c, float3(0.5, -0.454153, -0.045847));
        }
        """

        const val BODY = """
        if (uCount > 0) {
            vec3 c = base.rgb;
            float l = getLuma(c);
            float activeOverlay = 0.0;
            float minDim = max(1.0, min(uSize.x, uSize.y));
            bool anyStructure = false;

            for (int i = 0; i < 8; i++) {
                if (i >= uCount) break;
                if (abs(uPointAdj[i * 6 + 2]) >= 0.001) anyStructure = true;
            }

            float detail = 0.0;
            if (anyStructure) {
                vec3 blurC = blurDisc12(uv, max(4.0, min(uSize.x, uSize.y) * 0.014));
                float lBlur = getLuma(blurC);
                detail = (l - lBlur) / (1.0 + abs(l - lBlur) * 4.0);
            }

            for (int i = 0; i < 8; i++) {
                if (i >= uCount) break;
                vec2 center = vec2(uPointPosRad[i * 4 + 0], uPointPosRad[i * 4 + 1]);
                float radius = max(0.03, uPointPosRad[i * 4 + 2]);
                // Aspect-corrected circular falloff in min-dimension units.
                vec2 deltaPx = fragCoord - center * uSize;
                float distNorm = length(deltaPx) / max(4.0, radius * minDim);
                float wSpatial = smoothstep(1.0, 0.0, distNorm);

                vec3 target = vec3(uPointColor[i * 3 + 0], uPointColor[i * 3 + 1], uPointColor[i * 3 + 2]);
                float dL = abs(getLuma(c) - getLuma(target));
                float dCb = abs(selectiveCb(c) - selectiveCb(target));
                float dCr = abs(selectiveCr(c) - selectiveCr(target));
                float colorDist = sqrt((dL * 1.35) * (dL * 1.35) + (dCb * 2.4) * (dCb * 2.4) + (dCr * 2.4) * (dCr * 2.4));
                float wColor = smoothstep(0.38, 0.06, colorDist);
                float w = wSpatial * wColor;

                if (i == uShowMaskIndex) {
                    activeOverlay = w;
                }

                float adjB = uPointAdj[i * 6 + 0];
                float adjC = uPointAdj[i * 6 + 1];
                float adjD = uPointAdj[i * 6 + 2];
                float adjS = uPointAdj[i * 6 + 3];
                float adjT = uPointAdj[i * 6 + 4];
                float adjTi = uPointAdj[i * 6 + 5];
                vec3 ed = c;
                ed += vec3(adjB * 0.42);
                if (abs(adjC) > 1e-4) {
                    ed = applyContrastCurve(ed, adjC);
                }
                float lEd = getLuma(ed);
                ed = mix(vec3(lEd), ed, adjS >= 0.0 ? 1.0 + adjS * 0.95 : 1.0 + adjS);
                ed += vec3(detail * adjD * 0.95);
                // Temperature and Tint: chromatic adaptation, the same model
                // whiteBalance uses (gains normalized so exposure is stable).
                // Skipped when this point has no temperature/tint adjustment.
                if (abs(adjT) >= 0.001 || abs(adjTi) >= 0.001) {
                    float tAdjR = pow(2.0, adjT * 0.36 + adjTi * 0.14);
                    float tAdjG = pow(2.0, -adjTi * 0.24);
                    float tAdjB = pow(2.0, -adjT * 0.36 + adjTi * 0.14);
                    float wbNorm = 1.0 / (0.2126 * tAdjR + 0.7152 * tAdjG + 0.0722 * tAdjB);
                    ed *= vec3(tAdjR, tAdjG, tAdjB) * wbNorm;
                }
                c = mix(c, clamp(ed, 0.0, 1.0), w);
            }

            if (uShowMaskIndex >= 0 && activeOverlay > 0.01) {
                c = mix(c, vec3(0.95, 0.18, 0.22), activeOverlay * 0.58);
            }

            edited = float4(clamp(c, 0.0, 1.0), base.a);
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            val pts = params.mapList("points").take(8)
            val posRad = FloatArray(32)
            val adj = FloatArray(48)
            val col = FloatArray(24)
            for ((i, pt) in pts.withIndex()) {
                posRad[i * 4 + 0] = pt.num("x", 0.5).toFloat()
                posRad[i * 4 + 1] = pt.num("y", 0.5).toFloat()
                val rawRadius = pt.num("radius", 0.28)
                posRad[i * 4 + 2] = (if (rawRadius > 1.0) rawRadius / 100.0 else rawRadius).toFloat()
                adj[i * 6 + 0] = (pt.num("brightness", 0.0) / 100.0).toFloat()
                adj[i * 6 + 1] = (pt.num("contrast", 0.0) / 100.0).toFloat()
                adj[i * 6 + 2] = (pt.num("structure", 0.0) / 100.0).toFloat()
                adj[i * 6 + 3] = (pt.num("saturation", 0.0) / 100.0).toFloat()
                adj[i * 6 + 4] = (pt.num("temperature", 0.0) / 100.0).toFloat()
                adj[i * 6 + 5] = (pt.num("tint", 0.0) / 100.0).toFloat()
                col[i * 3 + 0] = pt.num("sampleR", 0.5).toFloat()
                col[i * 3 + 1] = pt.num("sampleG", 0.5).toFloat()
                col[i * 3 + 2] = pt.num("sampleB", 0.5).toFloat()
            }
            writer.float("uAspect", ctx.w / max(1f, ctx.h))
            writer.int("uCount", pts.size)
            val showMask = params.bool("showMask", false)
            writer.int("uShowMaskIndex", if (showMask) params.num("activePoint", -1.0).toInt() else -1)
            writer.floats("uPointPosRad", posRad)
            writer.floats("uPointAdj", adj)
            writer.floats("uPointColor", col)
        }
    }

    // ========================================================================
    // Registry
    // ========================================================================

    val BATCH_B_SPECS: List<ToolShaders.ToolShaderSpec> = listOf(
        ToolShaders.ToolShaderSpec("retrolux", Retrolux.SHADER_KEY, Retrolux.EXTRA_UNIFORMS, Retrolux.EXTRA_FUNCTIONS, Retrolux.BODY) { w, p, c, f -> Retrolux.bindUniforms(w, p, c, f) },
        ToolShaders.ToolShaderSpec("drama", Drama.SHADER_KEY, Drama.EXTRA_UNIFORMS, Drama.EXTRA_FUNCTIONS, Drama.BODY) { w, p, c, _ -> Drama.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("noir", Noir.SHADER_KEY, Noir.EXTRA_UNIFORMS, Noir.EXTRA_FUNCTIONS, Noir.BODY) { w, p, c, f -> Noir.bindUniforms(w, p, c, f) },
        ToolShaders.ToolShaderSpec("grunge", Grunge.SHADER_KEY, Grunge.EXTRA_UNIFORMS, Grunge.EXTRA_FUNCTIONS, Grunge.BODY) { w, p, c, _ -> Grunge.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("dehaze", Dehaze.SHADER_KEY, Dehaze.EXTRA_UNIFORMS, Dehaze.EXTRA_FUNCTIONS, Dehaze.BODY) { w, p, c, _ -> Dehaze.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("tonalContrast", TonalContrast.SHADER_KEY, TonalContrast.EXTRA_UNIFORMS, TonalContrast.EXTRA_FUNCTIONS, TonalContrast.BODY) { w, p, c, _ -> TonalContrast.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("hdrScape", HdrScape.SHADER_KEY, HdrScape.EXTRA_UNIFORMS, HdrScape.EXTRA_FUNCTIONS, HdrScape.BODY) { w, p, c, _ -> HdrScape.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("bloom", Bloom.SHADER_KEY, Bloom.EXTRA_UNIFORMS, Bloom.EXTRA_FUNCTIONS, Bloom.BODY) { w, p, c, _ -> Bloom.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("halation", Halation.SHADER_KEY, Halation.EXTRA_UNIFORMS, Halation.EXTRA_FUNCTIONS, Halation.BODY) { w, p, c, _ -> Halation.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("glamourGlow", GlamourGlow.SHADER_KEY, GlamourGlow.EXTRA_UNIFORMS, GlamourGlow.EXTRA_FUNCTIONS, GlamourGlow.BODY) { w, p, c, _ -> GlamourGlow.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("vintage", Vintage.SHADER_KEY, Vintage.EXTRA_UNIFORMS, Vintage.EXTRA_FUNCTIONS, Vintage.BODY) { w, p, c, _ -> Vintage.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("lensBlur", LensBlur.SHADER_KEY, LensBlur.EXTRA_UNIFORMS, LensBlur.EXTRA_FUNCTIONS, LensBlur.BODY) { w, p, c, _ -> LensBlur.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("selective", Selective.SHADER_KEY, Selective.EXTRA_UNIFORMS, Selective.EXTRA_FUNCTIONS, Selective.BODY) { w, p, c, _ -> Selective.bindUniforms(w, p, c) },
    )

    /** Lookup by tool ID. */
    val BATCH_B_BY_ID: Map<String, ToolShaders.ToolShaderSpec> = BATCH_B_SPECS.associateBy { it.toolId }

    /** Check if a tool ID is in Batch B. */
    fun isBatchB(toolId: String): Boolean = BATCH_B_BY_ID.containsKey(toolId)
}
