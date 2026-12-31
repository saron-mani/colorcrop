package app.colorcrop.editor.engine.video

/**
 * Pure-Kotlin GLSL ES 3.00 shader source assembly for the video pipeline.
 *
 * The fragment bodies are direct ports of the photo AGSL tool bodies
 * (`engine/gpu/ToolShaders.kt` and `ToolShadersBatchB.kt`) with the same
 * formulas and top-left UV convention, so live preview and hardware export
 * (both driven by `ColorCropVideoGlEffect`) match the photo editor.
 *
 * No Android dependencies live here so JVM unit tests can verify shader
 * assembly and the uniform contracts.
 */
object VideoShaderSource {
    /** Tools supported by the video GLSL pipeline, in document order of the stack. */
    val SUPPORTED_TOOLS: Set<String> = linkedSetOf(
        "selective",
        "vignette",
        "tuneImage",
        "whiteBalance",
        "details",
        "blackAndWhite",
        "grainyFilm",
        "drama",
        "noir",
        "vintage",
        "curves",
    )

    /** Maximum Selective points the shader loops over. */
    const val SELECTIVE_MAX_POINTS: Int = 8

    /** Per-field strides of the Selective uniform arrays. */
    const val SELECTIVE_POS_RAD_STRIDE: Int = 4
    const val SELECTIVE_ADJ_STRIDE: Int = 6
    const val SELECTIVE_COLOR_STRIDE: Int = 3

    /** Element counts of the Selective uniform arrays (must match the shader). */
    const val SELECTIVE_POS_RAD_COUNT: Int = SELECTIVE_MAX_POINTS * SELECTIVE_POS_RAD_STRIDE
    const val SELECTIVE_ADJ_COUNT: Int = SELECTIVE_MAX_POINTS * SELECTIVE_ADJ_STRIDE
    const val SELECTIVE_COLOR_COUNT: Int = SELECTIVE_MAX_POINTS * SELECTIVE_COLOR_STRIDE

    const val VERTEX_SHADER: String = """#version 300 es
precision highp float;
precision highp int;
out vec2 vUv;
void main() {
    vec2 pos = vec2(
        (gl_VertexID & 1) == 0 ? -1.0 : 1.0,
        (gl_VertexID & 2) == 0 ? -1.0 : 1.0
    );
    vUv = pos * 0.5 + 0.5;
    gl_Position = vec4(pos, 0.0, 1.0);
}
"""

    /** Plain copy/blit shader used for the final pass into the Media3 output FBO. */
    const val BLIT_FRAGMENT_SHADER: String = """#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTex;
void main() {
    fragColor = texture(uTex, vUv);
}
"""

    private const val HEADER = """#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTex;
uniform vec2 uSize;
"""

    private const val COMMON_FUNCTIONS = """
float getLuma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

vec3 srgbToLinear(vec3 c) {
    vec3 lo = c / 12.92;
    vec3 hi = pow(max((c + 0.055) / 1.055, vec3(0.0)), vec3(2.4));
    return mix(lo, hi, step(vec3(0.04045), c));
}

vec3 linearToSrgb(vec3 c) {
    vec3 cc = max(c, vec3(0.0));
    vec3 lo = cc * 12.92;
    vec3 hi = 1.055 * pow(cc, vec3(1.0 / 2.4)) - 0.055;
    return mix(lo, hi, step(vec3(0.0031308), cc));
}

vec3 softHighlightRoll(vec3 c, float knee) {
    vec3 excess = max(c - vec3(knee), vec3(0.0));
    return min(c, vec3(knee)) + excess / (1.0 + excess * 1.25);
}

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.x, p.y, p.x) * 0.1031);
    p3 = p3 + dot(p3, vec3(p3.y, p3.z, p3.x) + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float valueNoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = hash12(i);
    float b = hash12(i + vec2(1.0, 0.0));
    float c = hash12(i + vec2(0.0, 1.0));
    float d = hash12(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

// Sample with top-left uv coordinates (y down); Media3 textures are sampled
// straight from the GL uv with the y axis flipped.
vec3 sampleSrc(vec2 uvTopLeft) {
    vec2 t = clamp(uvTopLeft, vec2(0.0), vec2(1.0));
    return texture(uTex, vec2(t.x, 1.0 - t.y)).rgb;
}

vec3 sampleSrcPx(vec2 p) {
    vec2 q = clamp(p, vec2(0.0), uSize);
    vec2 t = vec2(q.x / max(uSize.x, 1.0), 1.0 - q.y / max(uSize.y, 1.0));
    return texture(uTex, t).rgb;
}

vec3 blurDisc8(vec2 uv, float radiusPx) {
    vec2 center = clamp(uv, vec2(0.0), vec2(1.0)) * uSize;
    float r = max(0.5, radiusPx);
    vec3 sum = sampleSrcPx(center);
    for (int i = 0; i < 8; i++) {
        float fi = float(i);
        float rr = sqrt((fi + 0.5) / 8.0) * r;
        float theta = fi * 2.39996323;
        vec2 off = vec2(cos(theta), sin(theta)) * rr;
        sum += sampleSrcPx(center + off);
    }
    return sum / 9.0;
}

vec3 blurDisc12(vec2 uv, float radiusPx) {
    vec2 center = clamp(uv, vec2(0.0), vec2(1.0)) * uSize;
    float r = max(0.5, radiusPx);
    vec3 sum = sampleSrcPx(center);
    for (int i = 0; i < 12; i++) {
        float fi = float(i);
        float rr = sqrt((fi + 0.5) / 12.0) * r;
        float theta = fi * 2.39996323;
        vec2 off = vec2(cos(theta), sin(theta)) * rr;
        sum += sampleSrcPx(center + off);
    }
    return sum / 13.0;
}

vec3 blurDisc16(vec2 uv, float radiusPx) {
    vec2 center = clamp(uv, vec2(0.0), vec2(1.0)) * uSize;
    float r = max(0.5, radiusPx);
    vec3 sum = sampleSrcPx(center);
    for (int i = 0; i < 16; i++) {
        float fi = float(i);
        float rr = sqrt((fi + 0.5) / 16.0) * r;
        float theta = fi * 2.39996323;
        vec2 off = vec2(cos(theta), sin(theta)) * rr;
        sum += sampleSrcPx(center + off);
    }
    return sum / 17.0;
}
"""

    private const val TUNE_IMAGE = """
uniform float uBrightness;
uniform float uContrast;
uniform float uSaturation;
uniform float uAmbiance;
uniform float uHighlights;
uniform float uShadows;
uniform float uWarmth;
"""
    private const val TUNE_IMAGE_BODY = """
        vec3 c = base.rgb;

        if (abs(uBrightness) > 1e-4) {
            float expScale = pow(2.0, uBrightness * 0.95);
            c = c * expScale + uBrightness * 0.04;
            if (uBrightness > 0.0) {
                c = softHighlightRoll(c, 0.88);
            }
        }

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

        if (abs(uAmbiance) > 1e-4) {
            vec3 blur = blurDisc8(uv, max(8.0, min(uSize.x, uSize.y) * 0.045));
            float blurLum = clamp(getLuma(blur), 0.0, 1.0);
            float curLum = clamp(getLuma(c), 0.0, 1.0);
            float localDetail = (curLum - blurLum) / (1.0 + abs(curLum - blurLum) * 3.0);
            float tonalBalance = (0.48 - blurLum) * (1.0 - abs(2.0 * curLum - 1.0) * 0.45);
            float contrastGain = uAmbiance * 0.95;
            float balanceGain = uAmbiance * 0.38;
            c += vec3(localDetail * contrastGain + tonalBalance * balanceGain);
            float mx = max(max(c.r, c.g), c.b);
            float mn = min(min(c.r, c.g), c.b);
            float sat = mx > 1e-4 ? (mx - mn) / mx : 0.0;
            float vib = uAmbiance * 0.34 * (1.0 - sat * 0.65);
            float l = getLuma(c);
            c = mix(vec3(l), c, 1.0 + vib);
        }

        if (abs(uContrast) > 1e-4) {
            float factor = uContrast >= 0.0 ? 1.0 + uContrast * 0.85 : 1.0 + uContrast * 0.55;
            c = (c - 0.5) * factor + 0.5;
        }

        if (abs(uWarmth) > 1e-4) {
            float lBefore = getLuma(c);
            c.r += uWarmth * 0.095;
            c.g += uWarmth * 0.022;
            c.b -= uWarmth * 0.105;
            float lAfter = getLuma(c);
            c += vec3(lBefore - lAfter) * 0.5;
        }

        if (abs(uSaturation) > 1e-4) {
            float l = getLuma(c);
            float s = uSaturation >= 0.0 ? 1.0 + uSaturation * 0.95 : 1.0 + uSaturation;
            c = mix(vec3(l), c, s);
        }

        edited = vec4(clamp(c, 0.0, 1.0), base.a);
"""

    private const val WHITE_BALANCE = """
uniform float uTemperature;
uniform float uTint;
"""
    private const val WHITE_BALANCE_BODY = """
        vec3 lin = srgbToLinear(clamp(base.rgb, 0.0, 1.0));
        float rGain = pow(2.0, uTemperature * 0.36 + uTint * 0.14);
        float gGain = pow(2.0, -uTint * 0.24);
        float bGain = pow(2.0, -uTemperature * 0.36 + uTint * 0.14);
        float norm = 1.0 / (0.2126 * rGain + 0.7152 * gGain + 0.0722 * bGain);
        lin *= vec3(rGain, gGain, bGain) * norm;
        vec3 outSrgb = linearToSrgb(softHighlightRoll(lin, 0.92));
        edited = vec4(clamp(outSrgb, 0.0, 1.0), base.a);
"""

    private const val DETAILS = """
uniform float uStructure;
uniform float uSharpening;
"""
    private const val DETAILS_BODY = """
        vec3 c = base.rgb;
        float l = getLuma(c);

        if (abs(uStructure) > 1e-4) {
            float blurL = getLuma(blurDisc16(uv, max(4.0, min(uSize.x, uSize.y) * 0.014)));
            float hp = l - blurL;
            float clampedHp = hp / (1.0 + abs(hp) * 4.0);
            float delta = clampedHp * uStructure * 0.85;
            c += vec3(delta);
        }

        if (uSharpening > 1e-4) {
            vec2 texel = vec2(1.0 / uSize.x, 1.0 / uSize.y);
            float n = getLuma(sampleSrc(uv + vec2(0.0, texel.y)));
            float s = getLuma(sampleSrc(uv - vec2(0.0, texel.y)));
            float e = getLuma(sampleSrc(uv + vec2(texel.x, 0.0)));
            float w = getLuma(sampleSrc(uv - vec2(texel.x, 0.0)));
            float blurSmall = (l * 4.0 + n + s + e + w) / 8.0;
            float detail = l - blurSmall;
            float weight = smoothstep(0.004, 0.02, abs(detail));
            c += vec3(detail * uSharpening * 2.2 * weight);
        }

        edited = vec4(clamp(c, 0.0, 1.0), base.a);
"""

    private const val CURVES = """
uniform sampler2D uLutTex;
uniform float uHasLut;
"""
    private const val CURVES_BODY = """
        if (uHasLut < 0.5) {
            edited = base;
        } else {
            vec3 c = clamp(base.rgb, 0.0, 1.0);
            float r = texture(uLutTex, vec2((c.r * 255.0 + 0.5) / 256.0, 0.5)).r;
            float g = texture(uLutTex, vec2((c.g * 255.0 + 0.5) / 256.0, 0.5)).g;
            float b = texture(uLutTex, vec2((c.b * 255.0 + 0.5) / 256.0, 0.5)).b;
            edited = vec4(r, g, b, base.a);
        }
"""

    private const val VIGNETTE = """
uniform vec2 uCenter;
uniform float uAspect;
uniform float uOuterBrightness;
uniform float uInnerBrightness;
uniform float uRoundness;
uniform float uFeather;
"""
    private const val VIGNETTE_BODY = """
        vec2 gUv = uv;
        vec2 d = gUv - uCenter;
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

        edited = vec4(clamp(c, 0.0, 1.0), base.a);
"""

    private const val BLACK_AND_WHITE = """
uniform vec3 uWeights;
uniform float uContrast;
uniform float uBrightness;
uniform float uGrain;
uniform float uFrameSeed;
"""
    private const val BLACK_AND_WHITE_BODY = """
        float mono = clamp(dot(base.rgb, uWeights), 0.0, 1.0);

        mono += uBrightness * 0.32;
        float cFactor = uContrast >= 0.0 ? 1.0 + uContrast * 1.15 : 1.0 + uContrast * 0.6;
        mono = (mono - 0.5) * cFactor + 0.5;
        mono = clamp(mono, 0.0, 1.0);

        if (uGrain > 1e-4) {
            vec2 px = uv * uSize + uFrameSeed * 13.73;
            float g = (valueNoise(px * 0.65) * 0.65 + hash12(floor(px * 0.9)) * 0.35 - 0.5) * 2.0;
            float lw = smoothstep(0.02, 0.25, mono) * (1.0 - smoothstep(0.75, 0.99, mono));
            mono += g * uGrain * 0.14 * (0.35 + 0.65 * lw);
        }

        edited = vec4(vec3(clamp(mono, 0.0, 1.0)), base.a);
"""

    private const val GRAINY_FILM = """
uniform int uStyle;
uniform float uGrain;
uniform float uGrainSize;
uniform float uStyleStrength;
uniform float uFrameSeed;
"""
    private const val GRAINY_FILM_FUNCTIONS = """
vec3 applyFilmStyle(vec3 c, int style) {
    float l = getLuma(c);
    vec3 res = c;
    if (style == 0) {
        res = pow(max(c, 0.0), vec3(0.96, 1.0, 1.05));
        res.r += 0.025 * (1.0 - l);
        res.b -= 0.02 * l;
    } else if (style == 1) {
        res.g += 0.02 * (1.0 - l);
        res.b += 0.03 * (1.0 - l);
        res = (res - 0.5) * 1.08 + 0.5;
    } else if (style == 2) {
        res = mix(vec3(0.06, 0.055, 0.05), res * 0.94 + 0.04, 0.92);
        res = mix(vec3(getLuma(res)), res, 0.85);
    } else if (style == 3) {
        res = (res - 0.5) * 1.24 + 0.5;
        res = mix(vec3(getLuma(res)), res, 1.18);
    } else if (style == 4) {
        res.r += 0.035;
        res.b += 0.045 * (1.0 - l);
        res = (res - 0.5) * 1.1 + 0.5;
    } else if (style == 5) {
        res = mix(res, vec3(1.0, 0.94, 0.84) * res, 0.28);
        res = res * 0.95 + 0.04;
    } else if (style == 6) {
        res += mix(vec3(-0.02, 0.03, 0.05), vec3(0.05, 0.02, -0.03), smoothstep(0.2, 0.8, l));
    } else {
        float bw = dot(c, vec3(0.3, 0.58, 0.12));
        res = vec3((bw - 0.5) * 1.18 + 0.5);
    }
    return clamp(res, 0.0, 1.0);
}
"""
    private const val GRAINY_FILM_BODY = """
        vec3 styled = mix(base.rgb, applyFilmStyle(base.rgb, uStyle), uStyleStrength);

        if (uGrain > 1e-4) {
            vec2 px = uv * uSize;
            float scale = mix(1.2, 0.28, uGrainSize);
            vec2 gCoord = px * scale + uFrameSeed * 19.19;
            float n1 = valueNoise(gCoord);
            float n2 = hash12(floor(gCoord * 1.37));
            float grainVal = ((n1 * 0.65 + n2 * 0.35) - 0.5) * 2.0;
            float l = getLuma(styled);
            float lumaWeight = smoothstep(0.02, 0.25, l) * (1.0 - smoothstep(0.72, 0.99, l));
            float amp = uGrain * 0.16 * (0.35 + 0.65 * lumaWeight);
            styled += vec3(grainVal * amp);
        }

        edited = vec4(clamp(styled, 0.0, 1.0), base.a);
"""

    private const val DRAMA = """
uniform int uStyle;
uniform float uStrength;
uniform float uSaturation;
"""
    private const val DRAMA_BODY = """
        vec3 c = clamp(base.rgb, 0.0, 1.0);
        float l = getLuma(c);
        vec3 blur = blurDisc16(uv, max(8.0, min(uSize.x, uSize.y) * 0.03));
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

        edited = vec4(clamp(res, 0.0, 1.0), base.a);
"""

    private const val NOIR = """
uniform int uStyle;
uniform float uBrightness;
uniform float uWash;
uniform float uGrain;
uniform float uStrength;
uniform float uFrameSeed;
"""
    private const val NOIR_BODY = """
        vec3 weights = uStyle == 1 ? vec3(0.45, 0.45, 0.1) : (uStyle == 2 ? vec3(0.2, 0.5, 0.3) : vec3(0.32, 0.54, 0.14));
        float bw = clamp(dot(base.rgb, weights), 0.0, 1.0);

        float contrast = uStyle == 3 ? 1.55 : 1.35;
        float moody = clamp((bw - 0.48) * contrast + 0.46 + uBrightness * 0.25, 0.0, 1.0);
        moody = mix(uWash * 0.18, 1.0 - uWash * 0.05, moody);

        float dist = length(uv - 0.5) * 1.4142;
        moody *= 1.0 - smoothstep(0.35, 1.08, dist) * 0.42;

        if (uGrain > 1e-4) {
            vec2 px = uv * uSize + uFrameSeed * 23.41;
            float g = (valueNoise(px * 0.6) - 0.5) * uGrain * 0.18;
            moody += g;
        }

        vec3 tint = uStyle == 4 ? vec3(1.03, 0.99, 0.94) : (uStyle == 5 ? vec3(0.94, 0.98, 1.04) : vec3(1.0));
        vec3 finalNoir = clamp(vec3(moody) * tint, 0.0, 1.0);
        edited = vec4(mix(base.rgb, finalNoir, uStrength), base.a);
"""

    private const val VINTAGE = """
uniform int uStyle;
uniform float uStrength;
uniform float uBrightness;
uniform float uSaturation;
uniform float uVignette;
uniform float uBlur;
"""
    private const val VINTAGE_FUNCTIONS = """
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
    private const val VINTAGE_BODY = """
        float dist = length(uv - 0.5) * 1.4142;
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

        edited = vec4(clamp(styled, 0.0, 1.0), base.a);
"""

    private const val SELECTIVE = """
uniform int uCount;
uniform int uShowMaskIndex;
uniform float uPointPosRad[32];
uniform float uPointAdj[48];
uniform float uPointColor[24];
"""
    private const val SELECTIVE_FUNCTIONS = """
float selectiveCb(vec3 c) {
    return dot(c, vec3(-0.114572, -0.385428, 0.5));
}
float selectiveCr(vec3 c) {
    return dot(c, vec3(0.5, -0.454153, -0.045847));
}
"""
    private const val SELECTIVE_BODY = """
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
                ed = (ed - 0.5) * (adjC >= 0.0 ? 1.0 + adjC * 0.92 : 1.0 + adjC * 0.55) + 0.5;
                float lEd = getLuma(ed);
                ed = mix(vec3(lEd), ed, adjS >= 0.0 ? 1.0 + adjS * 0.95 : 1.0 + adjS);
                ed += vec3(detail * adjD * 0.95);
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

            edited = vec4(clamp(c, 0.0, 1.0), base.a);
        }
"""

    private data class ToolDefinition(
        val uniforms: String,
        val functions: String = "",
        val body: String,
        val uniformNames: List<String>,
    )

    private val TOOLS: Map<String, ToolDefinition> = mapOf(
        "tuneImage" to ToolDefinition(
            TUNE_IMAGE,
            body = TUNE_IMAGE_BODY,
            uniformNames = listOf(
                "uBrightness", "uContrast", "uSaturation", "uAmbiance", "uHighlights", "uShadows", "uWarmth",
            ),
        ),
        "whiteBalance" to ToolDefinition(
            WHITE_BALANCE,
            body = WHITE_BALANCE_BODY,
            uniformNames = listOf("uTemperature", "uTint"),
        ),
        "details" to ToolDefinition(
            DETAILS,
            body = DETAILS_BODY,
            uniformNames = listOf("uStructure", "uSharpening"),
        ),
        "curves" to ToolDefinition(
            CURVES,
            body = CURVES_BODY,
            uniformNames = listOf("uLutTex", "uHasLut"),
        ),
        "vignette" to ToolDefinition(
            VIGNETTE,
            body = VIGNETTE_BODY,
            uniformNames = listOf(
                "uCenter", "uAspect", "uOuterBrightness", "uInnerBrightness", "uRoundness", "uFeather",
            ),
        ),
        "blackAndWhite" to ToolDefinition(
            BLACK_AND_WHITE,
            body = BLACK_AND_WHITE_BODY,
            uniformNames = listOf("uWeights", "uContrast", "uBrightness", "uGrain", "uFrameSeed"),
        ),
        "grainyFilm" to ToolDefinition(
            GRAINY_FILM, GRAINY_FILM_FUNCTIONS, GRAINY_FILM_BODY,
            listOf("uStyle", "uGrain", "uGrainSize", "uStyleStrength", "uFrameSeed"),
        ),
        "drama" to ToolDefinition(
            DRAMA,
            body = DRAMA_BODY,
            uniformNames = listOf("uStyle", "uStrength", "uSaturation"),
        ),
        "noir" to ToolDefinition(
            NOIR,
            body = NOIR_BODY,
            uniformNames = listOf("uStyle", "uBrightness", "uWash", "uGrain", "uStrength", "uFrameSeed"),
        ),
        "vintage" to ToolDefinition(
            VINTAGE, VINTAGE_FUNCTIONS, VINTAGE_BODY,
            listOf("uStyle", "uStrength", "uBrightness", "uSaturation", "uVignette", "uBlur"),
        ),
        "selective" to ToolDefinition(
            SELECTIVE, SELECTIVE_FUNCTIONS, SELECTIVE_BODY,
            listOf("uCount", "uShowMaskIndex", "uPointPosRad", "uPointAdj", "uPointColor"),
        ),
    )

    fun isSupported(tool: String): Boolean = tool in SUPPORTED_TOOLS

    /** Full fragment shader text for [tool], or null when unsupported. */
    fun fragmentShader(tool: String): String? {
        val def = TOOLS[tool] ?: return null
        return buildString {
            append(HEADER)
            append(def.uniforms)
            append(COMMON_FUNCTIONS)
            if (def.functions.isNotEmpty()) append(def.functions)
            append(
                """
void main() {
    vec2 uv = vec2(vUv.x, 1.0 - vUv.y);
    vec2 fragCoord = uv * uSize;
    vec4 base = texture(uTex, vUv);
    vec4 edited = base;
    {
""",
            )
            append(def.body)
            append(
                """
    }
    fragColor = edited;
}
""",
            )
        }
    }

    /** Names of tool-specific uniforms expected by the shader for [tool]. */
    fun toolUniformNames(tool: String): List<String> = TOOLS[tool]?.uniformNames ?: emptyList()

    /** Names of uniforms shared by every tool fragment shader. */
    val COMMON_UNIFORM_NAMES: List<String> = listOf("uTex", "uSize")
}
