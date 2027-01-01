package app.colorcrop.editor.engine.gpu

/**
 * AGSL (Android Graphics Shading Language / SkSL) source assembly shared by
 * every colorCrop GPU pass.
 *
 * The canonical maths lives in the shared GLSL ES 3.00 shaders under
 * `/shared/shaders` (GL bottom-up UVs). AGSL differs from GLSL: there is no
 * `vUv` varying, shaders are written `half4 main(float2 fragCoord)`, input
 * textures are `uniform shader` values sampled with `.eval(coord)`, and
 * includes are not available. The
 * helpers below are direct translations of `shared/shaders/common-utils.glsl`
 * plus the sampling/mask helpers every tool uses.
 *
 * Coordinate convention: `fragCoord`, `uSize` and `uv = fragCoord / uSize` are
 * all top-left origin (y grows downward), matching the web/Android canonical
 * "top-down" coordinates. The GL Y-flip from the shared shaders is therefore
 * never applied here.
 */
object AgslSource {
    /** Common uniform declarations present in every tool shader. */
    const val COMMON_UNIFORMS: String = """
uniform shader uTex;
uniform float2 uSize;
uniform shader uMask;
uniform float2 uMaskSize;
uniform float uMaskEnabled;
uniform float uMaskInverted;
uniform float uMaskShowOverlay;
"""

    /** Shared AGSL helpers (translation of common-utils.glsl + GPU sampling). */
    const val COMMON_FUNCTIONS: String = """
float getLuma(float3 c) {
  return dot(c, float3(0.2126, 0.7152, 0.0722));
}

float3 srgbToLinear(float3 c) {
  float3 lo = c / 12.92;
  float3 hi = pow(max((c + 0.055) / 1.055, float3(0.0)), float3(2.4));
  return mix(lo, hi, step(float3(0.04045), c));
}

float3 linearToSrgb(float3 c) {
  float3 cc = max(c, float3(0.0));
  float3 lo = cc * 12.92;
  float3 hi = 1.055 * pow(cc, float3(1.0 / 2.4)) - 0.055;
  return mix(lo, hi, step(float3(0.0031308), cc));
}

float3 rgb2hsl(float3 c) {
  float mx = max(max(c.r, c.g), c.b);
  float mn = min(min(c.r, c.g), c.b);
  float l = 0.5 * (mx + mn);
  float d = mx - mn;
  if (d < 1e-5) {
    return float3(0.0, 0.0, l);
  }
  float s = l > 0.5 ? d / max(1e-5, 2.0 - mx - mn) : d / max(1e-5, mx + mn);
  float h;
  if (mx == c.r) {
    h = (c.g - c.b) / d + (c.g < c.b ? 6.0 : 0.0);
  } else if (mx == c.g) {
    h = (c.b - c.r) / d + 2.0;
  } else {
    h = (c.r - c.g) / d + 4.0;
  }
  return float3(h / 6.0, s, l);
}

float hue2rgb(float p, float q, float t) {
  if (t < 0.0) t += 1.0;
  if (t > 1.0) t -= 1.0;
  if (t < 1.0 / 6.0) return p + (q - p) * 6.0 * t;
  if (t < 0.5) return q;
  if (t < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - t) * 6.0;
  return p;
}

float3 hsl2rgb(float3 hsl) {
  float h = fract(hsl.x);
  float s = clamp(hsl.y, 0.0, 1.0);
  float l = clamp(hsl.z, 0.0, 1.0);
  if (s < 1e-5) return float3(l);
  float q = l < 0.5 ? l * (1.0 + s) : l + s - l * s;
  float p = 2.0 * l - q;
  return float3(
    hue2rgb(p, q, h + 1.0 / 3.0),
    hue2rgb(p, q, h),
    hue2rgb(p, q, h - 1.0 / 3.0)
  );
}

float hash12(float2 p) {
  float3 p3 = fract(float3(p.x, p.y, p.x) * 0.1031);
  p3 = p3 + dot(p3, float3(p3.y, p3.z, p3.x) + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

float valueNoise(float2 p) {
  float2 i = floor(p);
  float2 f = fract(p);
  float2 u = f * f * (3.0 - 2.0 * f);
  float a = hash12(i);
  float b = hash12(i + float2(1.0, 0.0));
  float c = hash12(i + float2(0.0, 1.0));
  float d = hash12(i + float2(1.0, 1.0));
  return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float fbm(float2 p) {
  float v = 0.0;
  float a = 0.5;
  for (int i = 0; i < 4; i++) {
    v += a * valueNoise(p);
    float2 rp = float2(0.8 * p.x - 0.6 * p.y, 0.6 * p.x + 0.8 * p.y);
    p = rp * 2.03 + float2(13.7, 7.1);
    a *= 0.5;
  }
  return v;
}

float3 softHighlightRoll(float3 c, float knee) {
  float3 excess = max(c - float3(knee), float3(0.0));
  return min(c, float3(knee)) + excess / (1.0 + excess * 1.25);
}

// Perceptual double-smoothstep S-curve contrast around neutral gray 0.5.
// Positive contrast boosts midtone punch (slope ~2.19 at +1.0) with soft
// shadow/highlight shoulders (never hard-clips); negative flattens to [0.36..0.64].
float contrastCurveScalar(float x, float amount) {
  float cx = clamp(x, 0.0, 1.0);
  float k = clamp(amount, -1.0, 1.0);
  if (k >= 0.0) {
    float s1 = cx * cx * (3.0 - 2.0 * cx);
    float s2 = s1 * s1 * (3.0 - 2.0 * s1);
    return mix(cx, s2, k * 0.95);
  }
  return mix(cx, 0.5, (-k) * 0.72);
}

float3 applyContrastCurve(float3 c, float amount) {
  float3 cc = clamp(c, float3(0.0), float3(1.0));
  float k = clamp(amount, -1.0, 1.0);
  float3 perChannel = float3(
    contrastCurveScalar(cc.r, k),
    contrastCurveScalar(cc.g, k),
    contrastCurveScalar(cc.b, k)
  );
  if (k >= 0.0) {
    float lum = clamp(getLuma(cc), 0.0, 1.0);
    float lumOut = contrastCurveScalar(lum, k);
    float3 lumShifted = clamp(cc + float3(lumOut - lum), float3(0.0), float3(1.0));
    return mix(lumShifted, perChannel, 0.5);
  }
  return perChannel;
}

float2 clampUv(float2 uv) {
  return clamp(uv, float2(0.0), float2(1.0));
}

float4 sampleSrc4(float2 uv) {
  float2 p = clampUv(uv) * uSize;
  return float4(uTex.eval(p));
}

float3 sampleSrc(float2 uv) {
  return sampleSrc4(uv).rgb;
}

float3 sampleSrcPx(float2 p) {
  float2 q = clamp(p, float2(0.0), uSize);
  return float3(uTex.eval(q).rgb);
}

// 9-tap separable Gaussian weights from shared/shaders/gaussBlur.frag.glsl.
float3 blurH3(float2 uv, float radiusPx) {
  float r = max(0.5, radiusPx);
  float stepX = (r * 0.25) / max(uSize.x, 1.0);
  float3 sum = sampleSrc(uv) * 0.2270270270;
  sum = sum + (sampleSrc(uv + float2(stepX, 0.0)) + sampleSrc(uv - float2(stepX, 0.0))) * 0.1945945946;
  sum = sum + (sampleSrc(uv + float2(stepX * 2.0, 0.0)) + sampleSrc(uv - float2(stepX * 2.0, 0.0))) * 0.1216216216;
  sum = sum + (sampleSrc(uv + float2(stepX * 3.0, 0.0)) + sampleSrc(uv - float2(stepX * 3.0, 0.0))) * 0.0540540541;
  sum = sum + (sampleSrc(uv + float2(stepX * 4.0, 0.0)) + sampleSrc(uv - float2(stepX * 4.0, 0.0))) * 0.0162162162;
  return sum;
}

float3 blur9(float2 uv, float radiusPx) {
  float r = max(0.5, radiusPx);
  float stepY = (r * 0.25) / max(uSize.y, 1.0);
  float3 sum = blurH3(uv, r) * 0.2270270270;
  sum = sum + (blurH3(uv + float2(0.0, stepY), r) + blurH3(uv - float2(0.0, stepY), r)) * 0.1945945946;
  sum = sum + (blurH3(uv + float2(0.0, stepY * 2.0), r) + blurH3(uv - float2(0.0, stepY * 2.0), r)) * 0.1216216216;
  sum = sum + (blurH3(uv + float2(0.0, stepY * 3.0), r) + blurH3(uv - float2(0.0, stepY * 3.0), r)) * 0.0540540541;
  sum = sum + (blurH3(uv + float2(0.0, stepY * 4.0), r) + blurH3(uv - float2(0.0, stepY * 4.0), r)) * 0.0162162162;
  return sum;
}

// Compose the edited result over the base through the optional painted mask
// (maskComposite.frag.glsl semantics, including the 0.52 red overlay).
float4 applyMaskComposite(float4 base, float4 edited, float2 uv) {
  if (uMaskEnabled < 0.5) return edited;
  float2 mp = clampUv(uv) * max(uMaskSize, float2(1.0));
  float m = float(uMask.eval(mp).a);
  float alpha = uMaskInverted > 0.5 ? (1.0 - m) : m;
  alpha = clamp(alpha, 0.0, 1.0);
  float3 res = mix(base.rgb, edited.rgb, alpha);
  if (uMaskShowOverlay > 0.5 && alpha > 0.01) {
    res = mix(res, float3(0.95, 0.20, 0.18), alpha * 0.52);
  }
  return float4(res, edited.a);
}

// Clamped triangle mirror in [0,1], equivalent to abs(mod(x + 1, 2) - 1).
float mirror01(float x) {
  float t = x + 1.0 - 2.0 * floor((x + 1.0) * 0.5);
  return abs(t - 1.0);
}

float2 mirrorUv(float2 uv) {
  return float2(mirror01(uv.x), mirror01(uv.y));
}

// Bright-pass sample in pixel coordinates (brightPass.frag.glsl maths).
float3 brightPassPx(float2 p, float threshold) {
  float3 c = sampleSrcPx(p);
  float l = max(c.r, max(c.g, c.b));
  float knee = 0.14;
  float soft = clamp((l - threshold + knee) / (2.0 * knee), 0.0, 1.0);
  float weight = max(soft * soft, step(threshold, l));
  float scale = max(0.0, l - threshold * 0.85) / max(l, 1e-4);
  return c * weight * scale;
}

float3 brightPassAt(float2 uv, float threshold) {
  float2 p = clamp(uv, float2(0.0), float2(1.0)) * uSize;
  return brightPassPx(p, threshold);
}

// Golden-angle disc blur approximations of BlurChain's separable Gaussian.
// The renderer cannot fork "original + blurred" inside one RenderEffect, so
// multi-pass tools sample the main input with these fixed-tap discs.
float3 blurDisc8(float2 uv, float radiusPx) {
  float2 center = clamp(uv, float2(0.0), float2(1.0)) * uSize;
  float r = max(0.5, radiusPx);
  float3 sum = sampleSrcPx(center);
  for (int i = 0; i < 8; i++) {
    float fi = float(i);
    float rr = sqrt((fi + 0.5) / 8.0) * r;
    float theta = fi * 2.39996323;
    float2 off = float2(cos(theta), sin(theta)) * rr;
    sum += sampleSrcPx(center + off);
  }
  return sum / 9.0;
}

float3 blurDisc12(float2 uv, float radiusPx) {
  float2 center = clamp(uv, float2(0.0), float2(1.0)) * uSize;
  float r = max(0.5, radiusPx);
  float3 sum = sampleSrcPx(center);
  for (int i = 0; i < 12; i++) {
    float fi = float(i);
    float rr = sqrt((fi + 0.5) / 12.0) * r;
    float theta = fi * 2.39996323;
    float2 off = float2(cos(theta), sin(theta)) * rr;
    sum += sampleSrcPx(center + off);
  }
  return sum / 13.0;
}

float3 blurDisc16(float2 uv, float radiusPx) {
  float2 center = clamp(uv, float2(0.0), float2(1.0)) * uSize;
  float r = max(0.5, radiusPx);
  float3 sum = sampleSrcPx(center);
  for (int i = 0; i < 16; i++) {
    float fi = float(i);
    float rr = sqrt((fi + 0.5) / 16.0) * r;
    float theta = fi * 2.39996323;
    float2 off = float2(cos(theta), sin(theta)) * rr;
    sum += sampleSrcPx(center + off);
  }
  return sum / 17.0;
}

// Dark channel (3x3 min of the per-pixel min channel) at 2-texel spacing.
float darkChannelAt(float2 uv) {
  float2 center = clamp(uv, float2(0.0), float2(1.0)) * uSize;
  float m = 1.0;
  for (int y = -1; y <= 1; y++) {
    for (int x = -1; x <= 1; x++) {
      float3 s = sampleSrcPx(center + float2(float(x), float(y)) * 2.0);
      m = min(m, min(s.r, min(s.g, s.b)));
    }
  }
  return m;
}

// Golden-angle disc average of the bright pass. Used by bloom / halation in
// place of the web bright-pass + blurred-pyramid FBO chain.
float3 brightBlurDisc8(float2 uv, float radiusPx, float threshold) {
  float2 center = clamp(uv, float2(0.0), float2(1.0)) * uSize;
  float r = max(0.5, radiusPx);
  float3 sum = brightPassPx(center, threshold);
  for (int i = 0; i < 8; i++) {
    float fi = float(i);
    float rr = sqrt((fi + 0.5) / 8.0) * r;
    float theta = fi * 2.39996323;
    float2 off = float2(cos(theta), sin(theta)) * rr;
    sum += brightPassPx(center + off, threshold);
  }
  return sum / 9.0;
}

// Golden-angle disc average of source RGB (stands in for a Gaussian blur pass).
float3 blurRgbDisc8(float2 uv, float radiusPx) {
  float2 center = clamp(uv, float2(0.0), float2(1.0)) * uSize;
  float r = max(0.5, radiusPx);
  float3 sum = sampleSrcPx(center);
  for (int i = 0; i < 8; i++) {
    float fi = float(i);
    float rr = sqrt((fi + 0.5) / 8.0) * r;
    float theta = fi * 2.39996323;
    float2 off = float2(cos(theta), sin(theta)) * rr;
    sum += sampleSrcPx(center + off);
  }
  return sum / 9.0;
}

// Golden-angle disc average of the per-pixel dark channel (min RGB). Stands in
// for the web 3x3 dark-channel pass followed by a Gaussian blur.
float darkBlurDisc8(float2 uv, float radiusPx) {
  float2 center = clamp(uv, float2(0.0), float2(1.0)) * uSize;
  float r = max(0.5, radiusPx);
  float3 s0 = sampleSrcPx(center);
  float sum = min(s0.r, min(s0.g, s0.b));
  for (int i = 0; i < 8; i++) {
    float fi = float(i);
    float rr = sqrt((fi + 0.5) / 8.0) * r;
    float theta = fi * 2.39996323;
    float2 off = float2(cos(theta), sin(theta)) * rr;
    float3 s = sampleSrcPx(center + off);
    sum += min(s.r, min(s.g, s.b));
  }
  return sum / 9.0;
}
"""

    private const val MAIN_HEADER: String = """
half4 main(float2 fragCoord) {
  float2 uv = fragCoord / max(uSize, float2(1.0));
  float4 base = float4(uTex.eval(fragCoord));
  float4 edited = base;
"""

    private const val MAIN_FOOTER: String = """
  return half4(applyMaskComposite(base, edited, uv));
}
"""

    /**
     * Assembles a complete tool AGSL shader.
     *
     * [body] runs after `uv`, `base` and `edited` are declared and should assign
     * `edited` (a `float4`); common mask compositing and the `half4` return are
     * appended automatically.
     */
    fun buildToolShader(
        extraUniforms: String = "",
        extraFunctions: String = "",
        body: String,
    ): String = buildString {
        appendLine("// colorCrop AGSL tool shader (generated from shared canonical maths).")
        append(COMMON_UNIFORMS)
        if (extraUniforms.isNotBlank()) {
            appendLine()
            appendLine(extraUniforms.trim())
        }
        appendLine()
        append(COMMON_FUNCTIONS)
        if (extraFunctions.isNotBlank()) {
            appendLine()
            appendLine(extraFunctions.trim())
        }
        appendLine()
        append(MAIN_HEADER)
        appendLine(body.trim())
        append(MAIN_FOOTER)
    }

    /** Assembles a complete single-purpose utility AGSL shader. */
    fun buildUtilityShader(
        uniforms: String,
        functions: String = "",
        mainBody: String,
    ): String = buildString {
        appendLine("// colorCrop AGSL utility shader.")
        appendLine(uniforms.trim())
        if (functions.isNotBlank()) {
            appendLine()
            appendLine(functions.trim())
        }
        appendLine()
        appendLine("half4 main(float2 fragCoord) {")
        appendLine(mainBody.trim())
        appendLine("}")
    }
}
