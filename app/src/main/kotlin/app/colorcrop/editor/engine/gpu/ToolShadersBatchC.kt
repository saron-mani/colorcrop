package app.colorcrop.editor.engine.gpu

import app.colorcrop.editor.engine.io.OverlayTransform
import app.colorcrop.editor.engine.math.CropMath
import app.colorcrop.editor.engine.math.ExpandMath
import app.colorcrop.editor.engine.math.Homography
import app.colorcrop.editor.engine.model.CanonicalSpecs
import app.colorcrop.editor.engine.model.FacePose
import app.colorcrop.editor.engine.model.JsonMap
import app.colorcrop.editor.engine.model.bool
import app.colorcrop.editor.engine.model.mapList
import app.colorcrop.editor.engine.model.num
import app.colorcrop.editor.engine.model.str
import kotlin.math.abs
import kotlin.math.max

/**
 * P3.5 Batch C: the nine geometry / raster / overlay tools.
 *
 * Shader maths follows the shared GLSL ES 3.00 sources in
 * `shared/shaders/` in the read-only reference and the uniform setup in
 * `web/src/engine/gl/Pipeline.ts`. The web multi-pass inputs
 * (`uBlurFine`, `uBlurWide`, `uBlurTex`) are inlined as golden-angle disc
 * gathers because one Android RenderEffect pass cannot fork "original +
 * blurred".
 *
 * Coordinate convention: `uv = fragCoord / uSize` is top-left origin (y down).
 * Web shaders receive GL bottom-up `vUv`; the Y flips in those shaders are
 * therefore dropped here and the crop/expand/perspective mappings are applied
 * directly in top-down space.
 *
 * Auxiliary bitmaps (brush mask, healing patch, portrait mask, text overlay,
 * second exposure image, curves LUT) are declared as `uniform shader` inputs
 * and are bound by [ToolShaderRegistry] from [ToolAuxInputs]. Their `eval()`
 * coordinates are bitmap pixels, so every sampler multiplies by its size.
 */
object ToolShadersBatchC {

    // ========================================================================
    // Crop: rotate90 / straighten / flips / rect + Catmull-Rom bicubic sample
    // ========================================================================

    object Crop {
        const val SHADER_KEY = "tool:crop"

        const val EXTRA_UNIFORMS = """
        uniform vec2 uSrcSize;
        uniform vec4 uCropRect;     // left, top, right, bottom in rotated-space [0..1]
        uniform int uRotate90;      // 0, 1, 2, 3 clockwise
        uniform float uStraighten;  // radians
        uniform float uFlipH;       // 0 or 1
        uniform float uFlipV;       // 0 or 1
        uniform float uFullFrame;   // 1 = map output over [0,1] (active crop preview)
        """

        const val EXTRA_FUNCTIONS = """
        // Catmull-Rom cubic weights (a = -0.5) from crop.frag.glsl.
        float cubicWeight(float f, int idx) {
            if (idx == 0) return -0.5 * f + f * f - 0.5 * f * f * f;
            if (idx == 1) return 1.0 - 2.5 * f * f + 1.5 * f * f * f;
            if (idx == 2) return 0.5 * f + 2.0 * f * f - 1.5 * f * f * f;
            return -0.5 * f * f + 0.5 * f * f * f;
        }

        // 4x4 bicubic sample of the crop source.
        float4 sampleBicubicSrc(float2 uv, float2 texSize) {
            float2 px = uv * texSize - 0.5;
            float2 f = fract(px);
            float2 i = floor(px);

            float4 sum = float4(0.0);
            for (int yy = -1; yy <= 2; yy++) {
                float4 row = float4(0.0);
                for (int xx = -1; xx <= 2; xx++) {
                    float2 sampleUv = clamp(
                        (i + float2(float(xx), float(yy)) + 0.5) / max(texSize, float2(1.0)),
                        float2(0.0), float2(1.0)
                    );
                    row += float4(uTex.eval(sampleUv * texSize)) * cubicWeight(f.x, xx + 1);
                }
                sum += row * cubicWeight(f.y, yy + 1);
            }
            return clamp(sum, 0.0, 1.0);
        }
        """

        const val BODY = """
        vec2 topDown = uv;
        if (uFlipH > 0.5) topDown.x = 1.0 - topDown.x;
        if (uFlipV > 0.5) topDown.y = 1.0 - topDown.y;

        vec4 outRect = uFullFrame > 0.5 ? vec4(0.0, 0.0, 1.0, 1.0) : uCropRect;
        vec2 rotUv = float2(
            mix(outRect.x, outRect.z, topDown.x),
            mix(outRect.y, outRect.w, topDown.y)
        );

        // Exact, singularity-free straighten auto-inscribe in physical pixel
        // space. The target box is the full post-rotate90 frame during the
        // active crop preview (uFullFrame) and the crop rect otherwise. A
        // single mirror (flipH XOR flipV) reverses the visible rotation
        // direction, so negate the angle to keep positive = clockwise on screen.
        float theta = abs(uFlipH - uFlipV) > 0.5 ? -uStraighten : uStraighten;
        theta = clamp(theta, -0.7853981634, 0.7853981634);
        if (abs(theta) > 1e-4) {
            vec2 rotSize = (uRotate90 == 1 || uRotate90 == 3)
                ? uSrcSize.yx
                : uSrcSize;
            rotSize = max(rotSize, float2(1.0));
            vec2 pivot = (outRect.xy + outRect.zw) * 0.5;
            vec2 halfExtent = 0.5 * (outRect.zw - outRect.xy) * rotSize;
            float absC = abs(cos(theta));
            float absS = abs(sin(theta));
            float rotHalfW = halfExtent.x * absC + halfExtent.y * absS;
            float rotHalfH = halfExtent.x * absS + halfExtent.y * absC;
            float availW = max(1.0, min(pivot.x, 1.0 - pivot.x) * rotSize.x);
            float availH = max(1.0, min(pivot.y, 1.0 - pivot.y) * rotSize.y);
            float scale = max(1.0, max(rotHalfW / availW, rotHalfH / availH));
            float2 p = (rotUv - pivot) * rotSize;
            float c = cos(-theta);
            float s = sin(-theta);
            float2 spun = float2(p.x * c - p.y * s, p.x * s + p.y * c) / scale;
            rotUv = pivot + spun / rotSize;
        }

        vec2 srcTopDown = rotUv;
        if (uRotate90 == 1) {
            srcTopDown = float2(rotUv.y, 1.0 - rotUv.x);
        } else if (uRotate90 == 2) {
            srcTopDown = float2(1.0 - rotUv.x, 1.0 - rotUv.y);
        } else if (uRotate90 == 3) {
            srcTopDown = float2(1.0 - rotUv.y, rotUv.x);
        }

        // Outside the source frame (only reachable outside the crop rect when
        // the full-frame preview is straightened): render an opaque canvas.
        if (srcTopDown.x < -0.002 || srcTopDown.x > 1.002 ||
            srcTopDown.y < -0.002 || srcTopDown.y > 1.002) {
            edited = vec4(0.0, 0.0, 0.0, 1.0);
        } else {
            edited = sampleBicubicSrc(srcTopDown, uSize);
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.vec2("uSrcSize", ctx.iw, ctx.ih)
            writer.vec4(
                "uCropRect",
                params.num("left", 0.0).toFloat(),
                params.num("top", 0.0).toFloat(),
                params.num("right", 1.0).toFloat(),
                params.num("bottom", 1.0).toFloat(),
            )
            writer.int("uRotate90", CropMath.normalizeRotate90(params.num("rotate90", 0.0).toInt()))
            val straightenDeg = params.num("straighten", 0.0)
                .coerceIn(-CropMath.MAX_STRAIGHTEN_DEG, CropMath.MAX_STRAIGHTEN_DEG)
            writer.float("uStraighten", (straightenDeg * Math.PI / 180.0).toFloat())
            writer.float("uFlipH", if (params.bool("flipH", false)) 1f else 0f)
            writer.float("uFlipV", if (params.bool("flipV", false)) 1f else 0f)
            writer.float("uFullFrame", if (params.bool("fullFrame", false)) 1f else 0f)
        }
    }

    // ========================================================================
    // Perspective: CPU inverse homography + inline smart-fill blur
    // ========================================================================

    object Perspective {
        const val SHADER_KEY = "tool:perspective"

        const val EXTRA_UNIFORMS = """
        uniform float3x3 uInvHomography;
        uniform int uFillMode; // 0=black, 1=white, 2=mirror, 3=smart
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec3 p = uInvHomography * float3(uv, 1.0);
        float z = abs(p.z) < 1e-5 ? (p.z >= 0.0 ? 1e-5 : -1e-5) : p.z;
        vec2 srcTd = p.xy / z;

        if (srcTd.x >= 0.0 && srcTd.x <= 1.0 && srcTd.y >= 0.0 && srcTd.y <= 1.0) {
            edited = float4(uTex.eval(clamp(srcTd, float2(0.0), float2(1.0)) * uSize));
        } else if (uFillMode == 0) {
            edited = float4(0.0, 0.0, 0.0, 1.0);
        } else if (uFillMode == 1) {
            edited = float4(1.0, 1.0, 1.0, 1.0);
        } else if (uFillMode == 2) {
            vec2 m = mirrorUv(srcTd);
            edited = float4(uTex.eval(m * uSize));
        } else {
            // Smart edge-aware fill: clamped sharp edge blended into a blurred
            // border extrapolation (web uses a pre-blurred uBlurTex).
            vec2 cUv = clamp(srcTd, float2(0.0), float2(1.0));
            float d = length(srcTd - cUv);
            vec3 edgeSharp = float3(uTex.eval(cUv * uSize).rgb);
            vec3 edgeSoft = blurDisc12(cUv, max(8.0, min(uSize.x, uSize.y) * 0.025));
            edited = float4(mix(edgeSharp, edgeSoft, clamp(d * 6.0, 0.0, 0.92)), 1.0);
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            val inverse = Homography.buildPerspectiveInverseHomography(
                Homography.paramsFrom(params),
                ctx.aspect.toDouble(),
            )
            writer.floats("uInvHomography", Homography.toColumnMajor3x3(inverse))
            writer.int("uFillMode", CanonicalSpecs.perspectiveFillMode(params.str("fillMode", "smart")))
        }
    }

    // ========================================================================
    // Expand: real per-side pixel padding
    // ========================================================================

    object Expand {
        const val SHADER_KEY = "tool:expand"

        const val EXTRA_UNIFORMS = """
        uniform vec4 uInnerBounds; // leftFrac, topFrac, widthFrac, heightFrac in output top-down space
        uniform int uFillMode;     // 0=smart(clamped), 1=mirror, 2=solid
        uniform vec3 uSolidColor;
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        vec2 rel = (uv - uInnerBounds.xy) / max(uInnerBounds.zw, float2(1e-4));

        if (rel.x >= 0.0 && rel.x <= 1.0 && rel.y >= 0.0 && rel.y <= 1.0) {
            edited = float4(uTex.eval(clamp(rel, float2(0.0), float2(1.0)) * uSize));
        } else if (uFillMode == 2) {
            edited = float4(uSolidColor, 1.0);
        } else if (uFillMode == 1) {
            vec2 m = mirrorUv(rel);
            edited = float4(uTex.eval(m * uSize));
        } else {
            // Smart fallback when the on-device smart-fill bitmap is not ready.
            vec2 c = clamp(rel, float2(0.0), float2(1.0));
            edited = float4(uTex.eval(c * uSize));
        }
        """

        fun pads(params: JsonMap, inputWidth: Int, inputHeight: Int) = ExpandMath.computePads(
            inputWidth = inputWidth,
            inputHeight = inputHeight,
            topPct = params.num("top", 0.0),
            rightPct = params.num("right", 0.0),
            bottomPct = params.num("bottom", 0.0),
            leftPct = params.num("left", 0.0),
        )

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            val pads = pads(params, ctx.inputWidth, ctx.inputHeight)
            val outW = max(1, ctx.width)
            val outH = max(1, ctx.height)
            writer.vec4(
                "uInnerBounds",
                pads.left.toFloat() / outW,
                pads.top.toFloat() / outH,
                ctx.iw / outW,
                ctx.ih / outH,
            )
            writer.int("uFillMode", CanonicalSpecs.expandFillMode(params.str("fillMode", "smart")))
            val solid = GpuParamMath.parseHexColor(params.str("solidColor", "#ffffff"))
            writer.vec3("uSolidColor", solid[0], solid[1], solid[2])
        }
    }

    // ========================================================================
    // Brush: painted mask + dodge/burn, exposure, temperature, saturation
    // ========================================================================

    object Brush {
        const val SHADER_KEY = "tool:brush"

        const val EXTRA_UNIFORMS = """
        uniform shader uBrushMask;
        uniform float2 uBrushMaskSize;
        uniform float uHasBrush;
        uniform int uMode;        // 0=dodgeBurn, 1=exposure, 2=temperature, 3=saturation
        uniform float uStrength;  // -1..1
        uniform float uShowMask;  // 0 or 1
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        float mask = 0.0;
        if (uHasBrush > 0.5) {
            mask = float(uBrushMask.eval(
                clamp(uv, float2(0.0), float2(1.0)) * max(uBrushMaskSize, float2(1.0))
            ).a);
        }
        vec3 c = base.rgb;
        vec3 res = c;

        if (uMode == 0) {
            if (uStrength >= 0.0) {
                res = c + float3(uStrength * 0.42) * (0.25 + 0.75 * c);
            } else {
                res = c * (1.0 + uStrength * 0.65);
            }
        } else if (uMode == 1) {
            res = c * pow(2.0, uStrength * 1.25);
            res = softHighlightRoll(res, 0.9);
        } else if (uMode == 2) {
            res.r += uStrength * 0.14;
            res.g += uStrength * 0.03;
            res.b -= uStrength * 0.15;
        } else {
            float l = getLuma(c);
            float s = uStrength >= 0.0 ? 1.0 + uStrength * 1.1 : 1.0 + uStrength;
            res = mix(float3(l), c, s);
        }

        vec3 outC = mix(c, clamp(res, 0.0, 1.0), mask);
        if (uShowMask > 0.5 && mask > 0.01) {
            outC = mix(outC, float3(0.95, 0.22, 0.25), mask * 0.48);
        }
        edited = float4(clamp(outC, 0.0, 1.0), base.a);
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.int("uMode", CanonicalSpecs.brushModeIndex(params.str("mode", "exposure")))
            writer.float("uStrength", GpuParamMath.norm(params, "strength", 30.0))
            writer.float("uShowMask", if (params.bool("showMask", false)) 1f else 0f)
        }
    }

    // ========================================================================
    // Healing: full-size inpainted patch composited through its alpha
    // ========================================================================

    object Healing {
        const val SHADER_KEY = "tool:healing"

        const val EXTRA_UNIFORMS = """
        uniform shader uPatch;
        uniform float2 uPatchSize;
        uniform float uHasPatch;
        uniform float uOpacity;
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        if (uHasPatch > 0.5) {
            float4 patch = float4(uPatch.eval(
                clamp(uv, float2(0.0), float2(1.0)) * max(uPatchSize, float2(1.0))
            ));
            float pa = clamp(patch.a, 0.0, 1.0);
            vec3 pc = pa > 1e-4 ? clamp(patch.rgb / pa, 0.0, 1.0) : base.rgb;
            edited = float4(mix(base.rgb, pc, pa * uOpacity), base.a);
        } else {
            edited = base;
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            // The renderer generates a patch bitmap from the strokes via
            // HealingPatch; while it is pending the layer passes through.
            writer.float("uHasPatch", if (params.mapList("strokes").isNotEmpty()) 1f else 0f)
            writer.float("uOpacity", 1f)
        }
    }

    // ========================================================================
    // Portrait: YCbCr skin mask + frequency separation + spotlight + eyes
    // ========================================================================

    object Portrait {
        const val SHADER_KEY = "tool:portrait"

        const val EXTRA_UNIFORMS = """
        uniform shader uFaceMask;     // R=skin, G=faceSpotlight, B=eyes
        uniform float2 uFaceMaskSize;
        uniform float uHasMask;
        uniform float uSkinSmoothing; // 0..1
        uniform float uFaceSpotlight; // -0.5..1
        uniform float uEyeClarity;    // 0..1
        uniform vec2 uTexelSize;
        """

        const val EXTRA_FUNCTIONS = """
        float skinColorGate(vec3 c) {
            float cb = 0.5 - 0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b;
            float cr = 0.5 + 0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b;
            float wCb = exp(-pow((cb - 0.38) / 0.11, 2.0));
            float wCr = exp(-pow((cr - 0.62) / 0.11, 2.0));
            return clamp(wCb * wCr, 0.0, 1.0);
        }
        """

        const val BODY = """
        if (uHasMask < 0.5) {
            edited = base;
        } else {
            vec3 c = base.rgb;
            vec3 mask = float3(uFaceMask.eval(
                clamp(uv, float2(0.0), float2(1.0)) * max(uFaceMaskSize, float2(1.0))
            ).rgb);
            float skinMask = mask.r * mix(0.45, 1.0, skinColorGate(c));
            float faceMask = mask.g;
            float eyeMask = mask.b;

            vec3 lowFreq = blurDisc16(uv, max(10.0, min(uSize.x, uSize.y) * 0.028));
            vec3 midBlur = blurDisc8(uv, max(3.0, min(uSize.x, uSize.y) * 0.009));
            vec3 highFreq = c - midBlur;
            float edgeStop = exp(-dot(highFreq, highFreq) * 42.0);
            vec3 smoothedSkin = mix(midBlur, lowFreq, 0.45)
                + highFreq * mix(1.0, 0.28, uSkinSmoothing * edgeStop);
            vec3 res = mix(c, smoothedSkin, skinMask * uSkinSmoothing * 0.85);

            if (abs(uFaceSpotlight) > 1e-4) {
                float lift = uFaceSpotlight * 0.26 * faceMask;
                res += float3(lift) * (0.3 + 0.7 * (1.0 - res));
                res *= mix(1.0 - max(0.0, uFaceSpotlight) * 0.16, 1.0, faceMask);
            }

            if (uEyeClarity > 1e-4 && eyeMask > 0.01) {
                vec2 d = uTexelSize * 1.4;
                float l = getLuma(res);
                float blurEye = 0.25 * (
                    getLuma(float3(uTex.eval(clamp(uv + float2(d.x, 0.0), float2(0.0), float2(1.0)) * uSize).rgb)) +
                    getLuma(float3(uTex.eval(clamp(uv - float2(d.x, 0.0), float2(0.0), float2(1.0)) * uSize).rgb)) +
                    getLuma(float3(uTex.eval(clamp(uv + float2(0.0, d.y), float2(0.0), float2(1.0)) * uSize).rgb)) +
                    getLuma(float3(uTex.eval(clamp(uv - float2(0.0, d.y), float2(0.0), float2(1.0)) * uSize).rgb))
                );
                float irisDetail = (l - blurEye) * uEyeClarity * 2.4;
                float catchlight = smoothstep(0.45, 0.9, l) * uEyeClarity * 0.12;
                res += float3(irisDetail + catchlight) * eyeMask;
            }

            edited = float4(clamp(softHighlightRoll(res, 0.94), 0.0, 1.0), base.a);
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uHasMask", 1f)
            writer.float("uSkinSmoothing", GpuParamMath.norm(params, "skinSmoothing", 35.0))
            writer.float("uFaceSpotlight", GpuParamMath.norm(params, "faceSpotlight", 20.0))
            writer.float("uEyeClarity", GpuParamMath.norm(params, "eyeClarity", 25.0))
            writer.vec2("uTexelSize", 1f / ctx.w, 1f / ctx.h)
        }
    }

    // ========================================================================
    // Head Pose: local spherical face warp, inverted per pixel
    // ========================================================================

    object HeadPose {
        const val SHADER_KEY = "tool:headPose"

        const val EXTRA_UNIFORMS = """
        uniform float uHasPose;
        uniform float uFaceCx;
        uniform float uFaceCy;
        uniform float uFaceRx;
        uniform float uFaceRy;
        uniform float uYaw;
        uniform float uPitch;
        uniform float uRoll;
        uniform float uFocal;
        """

        const val EXTRA_FUNCTIONS = """
        // Same forward displacement as the web headPose vertex shader.
        float2 headPoseForward(float2 g) {
            if (g.x <= 0.0 || g.x >= 1.0 || g.y <= 0.0 || g.y >= 1.0) return g;
            float faceRx = max(0.05, uFaceRx);
            float faceRy = max(0.05, uFaceRy);
            float2 d = float2((g.x - uFaceCx) / faceRx, (g.y - uFaceCy) / faceRy);
            float r = length(d);
            float env = max(0.0, 1.0 - min(1.0, r / 1.75));
            float weight = env * env * (3.0 - 2.0 * env);
            if (weight <= 1e-4) return g;

            float lx = g.x - uFaceCx;
            float ly = g.y - uFaceCy;
            float zSphere = sqrt(max(0.0, 1.0 - min(1.0, r * r * 0.72))) * faceRx * 0.85;

            float cy = cos(uYaw);
            float sy = sin(uYaw);
            float cp = cos(uPitch);
            float sp = sin(uPitch);
            float cr = cos(uRoll);
            float sr = sin(uRoll);

            float rx1 = lx * cr - ly * sr;
            float ry1 = lx * sr + ly * cr;
            float rx2 = rx1 * cy + zSphere * sy;
            float rz2 = -rx1 * sy + zSphere * cy;
            float ry3 = ry1 * cp - rz2 * sp;
            float rz3 = ry1 * sp + rz2 * cp;

            float persp = uFocal / max(0.4, uFocal - (rz3 - zSphere));
            float warpedX = uFaceCx + rx2 * persp;
            float warpedY = uFaceCy + ry3 * persp;
            return g + (float2(warpedX, warpedY) - g) * weight;
        }
        """

        const val BODY = """
        if (uHasPose < 0.5) {
            edited = base;
        } else {
            // Fixed-point inverse of the smooth displacement field.
            float2 p = uv;
            for (int i = 0; i < 5; i++) {
                float2 warped = headPoseForward(p);
                p = clamp(p + (uv - warped), float2(-0.25), float2(1.25));
            }
            edited = float4(uTex.eval(clamp(p, float2(0.0), float2(1.0)) * uSize));
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            val face = FacePose.fromJson(params["facePose"])
            val yaw = params.num("yaw", 0.0)
            val pitch = params.num("pitch", 0.0)
            val roll = params.num("roll", 0.0)
            val hasPose = face != null && abs(yaw) + abs(pitch) + abs(roll) > 1e-4
            writer.float("uHasPose", if (hasPose) 1f else 0f)
            writer.float("uFaceCx", (face?.cx ?: 0.5).toFloat())
            writer.float("uFaceCy", (face?.cy ?: 0.5).toFloat())
            writer.float("uFaceRx", (face?.rx ?: 0.25).toFloat())
            writer.float("uFaceRy", (face?.ry ?: 0.3).toFloat())
            writer.float("uYaw", Math.toRadians(yaw).toFloat())
            writer.float("uPitch", Math.toRadians(pitch).toFloat())
            writer.float("uRoll", Math.toRadians(roll).toFloat())
            writer.float("uFocal", (1.2 + params.num("focalLength", 60.0) / 50.0).toFloat())
        }
    }

    // ========================================================================
    // Text: Canvas/TextMeasurer-style overlay bitmap composited over the image
    // ========================================================================

    object Text {
        const val SHADER_KEY = "tool:text"

        const val EXTRA_UNIFORMS = """
        uniform shader uOverlayTex;
        uniform float2 uOverlaySize;
        uniform float uHasOverlay;
        uniform float uOpacity;
        """

        const val EXTRA_FUNCTIONS = ""

        const val BODY = """
        if (uHasOverlay < 0.5) {
            edited = base;
        } else {
            float4 ov = float4(uOverlayTex.eval(
                clamp(uv, float2(0.0), float2(1.0)) * max(uOverlaySize, float2(1.0))
            ));
            float oa = clamp(ov.a, 0.0, 1.0);
            vec3 oc = oa > 1e-4 ? clamp(ov.rgb / oa, 0.0, 1.0) : base.rgb;
            edited = float4(mix(base.rgb, oc, oa * uOpacity), base.a);
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uOpacity", GpuParamMath.norm(params, "opacity", 95.0))
        }
    }

    // ========================================================================
    // Double Exposure: second image transform + 7 blend modes + painted mask
    // ========================================================================

    object DoubleExposure {
        const val SHADER_KEY = "tool:doubleExposure"

        const val EXTRA_UNIFORMS = """
        uniform shader uSecondTex;
        uniform float2 uSecondSize;
        uniform shader uSecondMask;
        uniform float2 uSecondMaskSize;
        uniform float uHasSecond;
        uniform float uHasMask;
        uniform float uSecondMaskInverted;
        uniform float uAspectBase;
        uniform float uAspectSecond;
        uniform int uBlendMode;   // 0=Normal, 1=Lighten, 2=Darken, 3=Add, 4=Subtract, 5=Overlay, 6=Screen
        uniform float uOpacity;   // 0..1
        uniform vec2 uTranslate;  // normalized
        uniform float uScale;     // 0.25..3
        uniform float uRotation;  // radians
        """

        const val EXTRA_FUNCTIONS = """
        vec3 blendOp(vec3 a, vec3 b, int m) {
            if (m == 1) return max(a, b);
            if (m == 2) return min(a, b);
            if (m == 3) return clamp(a + b, 0.0, 1.0);
            if (m == 4) return clamp(a - b, 0.0, 1.0);
            if (m == 5) {
                vec3 lo = 2.0 * a * b;
                vec3 hi = 1.0 - 2.0 * (1.0 - a) * (1.0 - b);
                return mix(lo, hi, step(float3(0.5), a));
            }
            if (m == 6) return 1.0 - (1.0 - a) * (1.0 - b);
            return b;
        }
        """

        const val BODY = """
        if (uHasSecond < 0.5) {
            edited = base;
        } else {
            // Web shader receives GL bottom-up UVs; rebuild that convention so
            // the exact translate/rotate/scale maths is preserved, then flip
            // back for the top-down second bitmap.
            vec2 webUv = float2(uv.x, 1.0 - uv.y);
            vec2 p = webUv - 0.5 - float2(uTranslate.x, -uTranslate.y);
            p.x *= uAspectBase;
            float c = cos(-uRotation);
            float s = sin(-uRotation);
            p = float2(p.x * c - p.y * s, p.x * s + p.y * c) / max(0.05, uScale);
            p.x /= max(0.01, uAspectSecond);
            vec2 uv2 = p + 0.5;

            if (uv2.x < 0.0 || uv2.x > 1.0 || uv2.y < 0.0 || uv2.y > 1.0) {
                edited = base;
            } else {
                vec2 sampleUv = float2(uv2.x, 1.0 - uv2.y);
                float4 second = float4(uSecondTex.eval(sampleUv * max(uSecondSize, float2(1.0))));
                vec3 blended = blendOp(base.rgb, clamp(second.rgb, 0.0, 1.0), uBlendMode);
                float maskAlpha = 1.0;
                if (uHasMask > 0.5) {
                    float m = float(uSecondMask.eval(
                        clamp(uv, float2(0.0), float2(1.0)) * max(uSecondMaskSize, float2(1.0))
                    ).a);
                    maskAlpha = uSecondMaskInverted > 0.5 ? (1.0 - m) : m;
                }
                edited = float4(
                    mix(base.rgb, blended, uOpacity * clamp(second.a, 0.0, 1.0) * maskAlpha),
                    base.a
                );
            }
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            val hasSecond = params.bool("hasSecond", false) ||
                params.str("secondImageDataUrl", "").isNotEmpty()
            val hasMask = params.mapList("maskStrokes").isNotEmpty() || params.bool("hasMask", false)
            writer.float("uHasSecond", if (hasSecond) 1f else 0f)
            writer.float("uHasMask", if (hasMask) 1f else 0f)
            writer.float("uSecondMaskInverted", if (params.bool("maskInverted", false)) 1f else 0f)
            writer.float("uAspectBase", ctx.aspect)
            writer.float("uAspectSecond", max(0.01, params.num("secondAspect", 1.0)).toFloat())
            writer.int("uBlendMode", CanonicalSpecs.doubleExposureBlendIndex(params.str("blendMode", "screen")))
            writer.float("uOpacity", GpuParamMath.norm(params, "opacity", 55.0))
            writer.vec2("uTranslate", params.num("tx", 0.0).toFloat(), params.num("ty", 0.0).toFloat())
            writer.float("uScale", max(0.05, params.num("scale", 100.0) / 100.0).toFloat())
            writer.float("uRotation", GpuParamMath.angleRadians(params, "rotation", 0.0))
        }
    }

    // ========================================================================
    // 3D LUT (.cube) — exact 8-corner trilinear lookup over 2D tiled slices
    // ========================================================================

    object Lut {
        const val SHADER_KEY = "tool:lut"

        const val EXTRA_UNIFORMS = """
        uniform shader uLut3dTex;
        uniform float uHasLut3d;
        uniform float uLutSize;
        uniform float uLutCols;
        uniform float uLutIntensity;
        uniform vec3 uDomainMin;
        uniform vec3 uDomainMax;
        """

        const val EXTRA_FUNCTIONS = """
        float3 sampleLutSlice(float rIdx, float gIdx, float bSlice, float n, float cols) {
            float col = bSlice - cols * floor(bSlice / cols);
            float row = floor(bSlice / cols);
            float px = col * n + clamp(rIdx, 0.0, n - 1.0) + 0.5;
            float py = row * n + clamp(gIdx, 0.0, n - 1.0) + 0.5;
            return float3(uLut3dTex.eval(float2(px, py)).rgb);
        }

        float3 evalLut3dTrilinear(float3 srcRgb, float n, float cols, float3 domMin, float3 domMax) {
            float3 span = max(domMax - domMin, float3(1e-5));
            float3 t = clamp((srcRgb - domMin) / span, 0.0, 1.0) * (n - 1.0);
            float3 i0 = floor(t);
            float3 i1 = min(i0 + 1.0, float3(n - 1.0));
            float3 f = t - i0;

            float3 c000 = sampleLutSlice(i0.r, i0.g, i0.b, n, cols);
            float3 c100 = sampleLutSlice(i1.r, i0.g, i0.b, n, cols);
            float3 c010 = sampleLutSlice(i0.r, i1.g, i0.b, n, cols);
            float3 c110 = sampleLutSlice(i1.r, i1.g, i0.b, n, cols);
            float3 c001 = sampleLutSlice(i0.r, i0.g, i1.b, n, cols);
            float3 c101 = sampleLutSlice(i1.r, i0.g, i1.b, n, cols);
            float3 c011 = sampleLutSlice(i0.r, i1.g, i1.b, n, cols);
            float3 c111 = sampleLutSlice(i1.r, i1.g, i1.b, n, cols);

            float3 c00 = mix(c000, c100, f.r);
            float3 c10 = mix(c010, c110, f.r);
            float3 c01 = mix(c001, c101, f.r);
            float3 c11 = mix(c011, c111, f.r);
            float3 c0 = mix(c00, c10, f.g);
            float3 c1 = mix(c01, c11, f.g);
            return mix(c0, c1, f.b);
        }
        """

        const val BODY = """
        float4 edited = base;
        if (uHasLut3d > 0.5 && uLutIntensity > 0.0001) {
            float3 mapped = evalLut3dTrilinear(
                clamp(base.rgb, 0.0, 1.0),
                max(uLutSize, 2.0),
                max(uLutCols, 1.0),
                uDomainMin,
                uDomainMax
            );
            edited = float4(mix(base.rgb, clamp(mapped, 0.0, 1.0), clamp(uLutIntensity, 0.0, 1.0)), base.a);
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap) {
            val intensity = (params.num("intensity", 100.0) / 100.0).coerceIn(0.0, 1.0).toFloat()
            writer.float("uHasLut3d", 0f)
            writer.float("uLutSize", 17f)
            writer.float("uLutCols", 5f)
            writer.float("uLutIntensity", intensity)
            writer.vec3("uDomainMin", 0f, 0f, 0f)
            writer.vec3("uDomainMax", 1f, 1f, 1f)
        }
    }

    // ========================================================================
    // Image Overlay: imported PNG/logo/watermark with transform & 5 blend modes
    // ========================================================================

    object Overlay {
        const val SHADER_KEY = "tool:overlay"

        const val EXTRA_UNIFORMS = """
        uniform shader uOverlayImageTex;
        uniform float2 uOverlayImageSize;
        uniform float uHasOverlayImage;
        uniform float uAspectBase;
        uniform float uAspectOverlay;
        uniform int uBlendMode;   // 0=Normal, 1=Screen, 2=Multiply, 3=Overlay, 4=Add
        uniform float uOpacity;   // 0..1
        uniform vec2 uTranslate;  // normalized (-1..1)
        uniform float uScale;     // 0.1..4.0
        uniform float uRotation;  // radians
        """

        const val EXTRA_FUNCTIONS = """
        vec3 overlayBlendOp(vec3 a, vec3 b, int m) {
            if (m == 1) return 1.0 - (1.0 - a) * (1.0 - b);
            if (m == 2) return a * b;
            if (m == 3) {
                vec3 lo = 2.0 * a * b;
                vec3 hi = 1.0 - 2.0 * (1.0 - a) * (1.0 - b);
                return mix(lo, hi, step(float3(0.5), a));
            }
            if (m == 4) return clamp(a + b, 0.0, 1.0);
            return b;
        }
        """

        const val BODY = """
        if (uHasOverlayImage < 0.5 || uOpacity <= 0.0001) {
            edited = base;
        } else {
            vec2 p = uv - 0.5 - uTranslate;
            p.x *= uAspectBase;
            float c = cos(-uRotation);
            float s = sin(-uRotation);
            p = float2(p.x * c - p.y * s, p.x * s + p.y * c) / max(0.05, uScale);
            p.x /= max(0.01, uAspectOverlay);
            vec2 imgUv = p + 0.5;
            if (imgUv.x < 0.0 || imgUv.x > 1.0 || imgUv.y < 0.0 || imgUv.y > 1.0) {
                edited = base;
            } else {
                float4 ov = float4(uOverlayImageTex.eval(imgUv * max(uOverlayImageSize, float2(1.0))));
                float oa = clamp(ov.a, 0.0, 1.0);
                vec3 straightOv = oa > 1e-4 ? clamp(ov.rgb / oa, 0.0, 1.0) : vec3(0.0);
                vec3 blended = overlayBlendOp(base.rgb, straightOv, uBlendMode);
                edited = float4(mix(base.rgb, blended, clamp(uOpacity, 0.0, 1.0) * oa), base.a);
            }
        }
        """

        fun bindUniforms(writer: UniformSink, params: JsonMap, ctx: ToolRenderContext) {
            writer.float("uAspectBase", ctx.aspect)
            writer.float("uAspectOverlay", max(0.01, params.num("overlayAspect", 1.0)).toFloat())
            writer.int("uBlendMode", OverlayTransform.blendIndex(params.str("blendMode", "normal")))
            writer.float("uOpacity", (params.num("opacity", 100.0) / 100.0).coerceIn(0.0, 1.0).toFloat())
            writer.vec2(
                "uTranslate",
                OverlayTransform.clampTranslate(params.num("tx", 0.0)).toFloat(),
                OverlayTransform.clampTranslate(params.num("ty", 0.0)).toFloat(),
            )
            writer.float("uScale", (OverlayTransform.clampScale(params.num("scale", 100.0)) / 100.0).toFloat())
            writer.float("uRotation", Math.toRadians(OverlayTransform.wrapRotation(params.num("rotation", 0.0))).toFloat())
        }
    }

    // ========================================================================
    // Registry
    // ========================================================================

    val BATCH_C_SPECS: List<ToolShaders.ToolShaderSpec> = listOf(
        ToolShaders.ToolShaderSpec("crop", Crop.SHADER_KEY, Crop.EXTRA_UNIFORMS, Crop.EXTRA_FUNCTIONS, Crop.BODY) { w, p, c, _ -> Crop.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("perspective", Perspective.SHADER_KEY, Perspective.EXTRA_UNIFORMS, Perspective.EXTRA_FUNCTIONS, Perspective.BODY) { w, p, c, _ -> Perspective.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("expand", Expand.SHADER_KEY, Expand.EXTRA_UNIFORMS, Expand.EXTRA_FUNCTIONS, Expand.BODY) { w, p, c, _ -> Expand.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("brush", Brush.SHADER_KEY, Brush.EXTRA_UNIFORMS, Brush.EXTRA_FUNCTIONS, Brush.BODY) { w, p, c, _ -> Brush.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("healing", Healing.SHADER_KEY, Healing.EXTRA_UNIFORMS, Healing.EXTRA_FUNCTIONS, Healing.BODY) { w, p, c, _ -> Healing.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("portrait", Portrait.SHADER_KEY, Portrait.EXTRA_UNIFORMS, Portrait.EXTRA_FUNCTIONS, Portrait.BODY) { w, p, c, _ -> Portrait.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("headPose", HeadPose.SHADER_KEY, HeadPose.EXTRA_UNIFORMS, HeadPose.EXTRA_FUNCTIONS, HeadPose.BODY) { w, p, c, _ -> HeadPose.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("text", Text.SHADER_KEY, Text.EXTRA_UNIFORMS, Text.EXTRA_FUNCTIONS, Text.BODY) { w, p, c, _ -> Text.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("doubleExposure", DoubleExposure.SHADER_KEY, DoubleExposure.EXTRA_UNIFORMS, DoubleExposure.EXTRA_FUNCTIONS, DoubleExposure.BODY) { w, p, c, _ -> DoubleExposure.bindUniforms(w, p, c) },
        ToolShaders.ToolShaderSpec("lut", Lut.SHADER_KEY, Lut.EXTRA_UNIFORMS, Lut.EXTRA_FUNCTIONS, Lut.BODY) { w, p, _, _ -> Lut.bindUniforms(w, p) },
        ToolShaders.ToolShaderSpec("overlay", Overlay.SHADER_KEY, Overlay.EXTRA_UNIFORMS, Overlay.EXTRA_FUNCTIONS, Overlay.BODY) { w, p, c, _ -> Overlay.bindUniforms(w, p, c) },
    )

    val BATCH_C_BY_ID: Map<String, ToolShaders.ToolShaderSpec> = BATCH_C_SPECS.associateBy { it.toolId }

    fun isBatchC(toolId: String): Boolean = BATCH_C_BY_ID.containsKey(toolId)
}
