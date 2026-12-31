package app.colorcrop.editor.engine.gpu

/**
 * Utility AGSL passes shared by the preview effect chain, prefix cache and the
 * full-resolution export compositor. Sources mirror the shared GLSL utilities
 * in `/shared/shaders` (`passthrough`, `gaussBlur`, `downsample`, `brightPass`,
 * `outputDither`, `overlayAlpha`, `maskComposite`), rewritten against AGSL
 * top-left pixel coordinates and `.eval()` sampling.
 */
data class UtilityPassSpec(
    val key: String,
    val source: String,
)

object AgslUtilityPasses {
    /** Identity sampling of the effect input. */
    val PASSTHROUGH = UtilityPassSpec(
        key = "passthrough",
        source = AgslSource.buildUtilityShader(
            uniforms = """
uniform shader uTex;
uniform float2 uSize;
""",
            mainBody = """
  return uTex.eval(clamp(fragCoord, float2(0.0), uSize));
""",
        ),
    )

    /** 9-tap separable Gaussian; run twice (direction (1,0) then (0,1)). */
    val GAUSS_BLUR = UtilityPassSpec(
        key = "gaussBlur",
        source = AgslSource.buildUtilityShader(
            uniforms = """
uniform shader uTex;
uniform float2 uSize;
uniform float2 uDirection;
uniform float uRadius;
""",
            mainBody = """
  float r = max(0.5, uRadius);
  float2 stepPx = uDirection * (r / 4.0);
  float2 p = clamp(fragCoord, float2(0.0), uSize);
  float4 sum = float4(uTex.eval(p)) * 0.2270270270;
  sum = sum + (float4(uTex.eval(clamp(p + stepPx, float2(0.0), uSize))) + float4(uTex.eval(clamp(p - stepPx, float2(0.0), uSize)))) * 0.1945945946;
  sum = sum + (float4(uTex.eval(clamp(p + stepPx * 2.0, float2(0.0), uSize))) + float4(uTex.eval(clamp(p - stepPx * 2.0, float2(0.0), uSize)))) * 0.1216216216;
  sum = sum + (float4(uTex.eval(clamp(p + stepPx * 3.0, float2(0.0), uSize))) + float4(uTex.eval(clamp(p - stepPx * 3.0, float2(0.0), uSize)))) * 0.0540540541;
  sum = sum + (float4(uTex.eval(clamp(p + stepPx * 4.0, float2(0.0), uSize))) + float4(uTex.eval(clamp(p - stepPx * 4.0, float2(0.0), uSize)))) * 0.0162162162;
  return half4(clamp(sum, float4(0.0), float4(1.0)));
""",
        ),
    )

    /** 2x2 tent downsample used at every pyramid step of the blur chain. */
    val DOWNSAMPLE = UtilityPassSpec(
        key = "downsample",
        source = AgslSource.buildUtilityShader(
            uniforms = """
uniform shader uTex;
uniform float2 uSize;
uniform float2 uTexelSize;
""",
            mainBody = """
  float2 p = clamp(fragCoord, float2(0.0), uSize);
  float2 d = float2(0.5, 0.5);
  float4 c = float4(uTex.eval(clamp(p + float2(-d.x, -d.y), float2(0.0), uSize)));
  c = c + float4(uTex.eval(clamp(p + float2(d.x, -d.y), float2(0.0), uSize)));
  c = c + float4(uTex.eval(clamp(p + float2(-d.x, d.y), float2(0.0), uSize)));
  c = c + float4(uTex.eval(clamp(p + float2(d.x, d.y), float2(0.0), uSize)));
  return half4(c * 0.25);
""",
        ),
    )

    /** Bright pass feeding bloom and halation; `uThreshold` is in 0..1. */
    val BRIGHT_PASS = UtilityPassSpec(
        key = "brightPass",
        source = AgslSource.buildUtilityShader(
            uniforms = """
uniform shader uTex;
uniform float2 uSize;
uniform float uThreshold;
""",
            functions = """
float maxChannel(float3 c) {
  return max(c.r, max(c.g, c.b));
}
""",
            mainBody = """
  float3 c = float3(uTex.eval(clamp(fragCoord, float2(0.0), uSize)).rgb);
  float l = maxChannel(c);
  float knee = 0.14;
  float soft = clamp((l - uThreshold + knee) / (2.0 * knee), 0.0, 1.0);
  float weight = max(soft * soft, step(uThreshold, l));
  float scale = max(0.0, l - uThreshold * 0.85) / max(l, 1e-4);
  return half4(c * weight * scale, 1.0);
""",
        ),
    )

    /**
     * Final output pass: triangular-PDF dither in output pixel coordinates and
     * the draggable vertical split-compare (`uSplitX < 0` disables it; left of
     * the split shows `uOrigTex`).
     */
    val OUTPUT_DITHER = UtilityPassSpec(
        key = "outputDither",
        source = AgslSource.buildUtilityShader(
            uniforms = """
uniform shader uTex;
uniform shader uOrigTex;
uniform float2 uSize;
uniform float2 uOrigSize;
uniform float uSplitX;
uniform float2 uOutputSize;
uniform float2 uTileOrigin;
uniform float2 uFullSize;
""",
            functions = """
float hash12(float2 p) {
  float3 p3 = fract(float3(p.x, p.y, p.x) * 0.1031);
  p3 = p3 + dot(p3, float3(p3.y, p3.z, p3.x) + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}
""",
            mainBody = """
  float2 uv = fragCoord / max(uSize, float2(1.0));
  float4 c = float4(uTex.eval(clamp(fragCoord, float2(0.0), uSize)));
  if (uSplitX >= 0.0 && uv.x < uSplitX) {
    float2 op = clamp(uv, float2(0.0), float2(1.0)) * max(uOrigSize, float2(1.0));
    c = float4(uOrigTex.eval(op));
  }
  float2 px = uTileOrigin + uv * uOutputSize;
  float r1 = hash12(px + float2(0.13, 0.71));
  float r2 = hash12(px + float2(17.3, 43.9));
  float tpdf = (r1 + r2 - 1.0) / 255.0;
  float3 rgb = clamp(c.rgb + float3(tpdf), float3(0.0), float3(1.0));
  return half4(half3(rgb), half(clamp(c.a, 0.0, 1.0)));
""",
        ),
    )

    /**
     * Overlay pass for text layers: blits a transparent RGBA overlay bitmap
     * (Compose-rendered text) over the input with `uOpacity`.
     */
    val OVERLAY_ALPHA = UtilityPassSpec(
        key = "overlayAlpha",
        source = AgslSource.buildUtilityShader(
            uniforms = """
uniform shader uTex;
uniform shader uOverlayTex;
uniform float2 uSize;
uniform float2 uOverlaySize;
uniform float uOpacity;
""",
            mainBody = """
  float2 p = clamp(fragCoord, float2(0.0), uSize);
  float4 base = float4(uTex.eval(p));
  float2 uv = p / max(uSize, float2(1.0));
  float2 op = clamp(uv, float2(0.0), float2(1.0)) * max(uOverlaySize, float2(1.0));
  float4 ov = float4(uOverlayTex.eval(op));
  float a = clamp(ov.a * uOpacity, 0.0, 1.0);
  float3 ovRgb = ov.a > 1e-4 ? ov.rgb / ov.a : float3(0.0);
  return half4(half3(mix(base.rgb, ovRgb, a)), half(base.a));
""",
        ),
    )

    /**
     * Standalone mask compositing (base + edited + painted mask) used by the
     * offscreen compositor paths. Tool shaders embed the same maths inline via
     * `applyMaskComposite`.
     */
    val MASK_COMPOSITE = UtilityPassSpec(
        key = "maskComposite",
        source = AgslSource.buildUtilityShader(
            uniforms = """
uniform shader uBaseTex;
uniform shader uEditedTex;
uniform shader uMaskTex;
uniform float2 uSize;
uniform float2 uMaskSize;
uniform float uInverted;
uniform float uShowOverlay;
""",
            mainBody = """
  float2 p = clamp(fragCoord, float2(0.0), uSize);
  float4 base = float4(uBaseTex.eval(p));
  float4 edited = float4(uEditedTex.eval(p));
  float2 uv = p / max(uSize, float2(1.0));
  float2 mp = clamp(uv, float2(0.0), float2(1.0)) * max(uMaskSize, float2(1.0));
  float m = float(uMaskTex.eval(mp).a);
  float alpha = uInverted > 0.5 ? (1.0 - m) : m;
  alpha = clamp(alpha, 0.0, 1.0);
  float3 res = mix(base.rgb, edited.rgb, alpha);
  if (uShowOverlay > 0.5 && alpha > 0.01) {
    res = mix(res, float3(0.95, 0.20, 0.18), alpha * 0.52);
  }
  return half4(half3(res), half(edited.a));
""",
        ),
    )

    val ALL: List<UtilityPassSpec> = listOf(
        PASSTHROUGH,
        GAUSS_BLUR,
        DOWNSAMPLE,
        BRIGHT_PASS,
        OUTPUT_DITHER,
        OVERLAY_ALPHA,
        MASK_COMPOSITE,
    )

    private val byKey: Map<String, UtilityPassSpec> = ALL.associateBy { it.key }

    fun byKey(key: String): UtilityPassSpec? = byKey[key]

    fun sourceFor(key: String): String? = byKey[key]?.source
}
