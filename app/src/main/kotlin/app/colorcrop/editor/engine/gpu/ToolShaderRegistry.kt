package app.colorcrop.editor.engine.gpu

import android.graphics.Shader
import app.colorcrop.editor.engine.model.JsonMap
import kotlin.math.max

/** One auxiliary bitmap bound as an AGSL `uniform shader` input. */
data class AuxTexture(
    val shader: Shader,
    val width: Int,
    val height: Int,
) {
    val aspect: Float get() = width.toFloat() / max(1, height).toFloat()
}

/** Packed 2D tiled 3D LUT texture plus its lattice layout and input domain. */
data class Lut3dTexture(
    val texture: AuxTexture,
    val size: Int,
    val cols: Int,
    val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
    val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
)

/**
 * Auxiliary bitmap inputs for a layer pass. The renderer builds these on
 * device: brush strokes via `MaskRaster`, healing via `HealingPatch`, the
 * portrait mask via `PortraitMask`, text via `TextOverlayRaster`, the second
 * exposure image from the picker, the curves LUT via [CurvesLut], and 3D `.cube`
 * LUTs via `LutLibrary`.
 */
data class ToolAuxInputs(
    val brushMask: AuxTexture? = null,
    val patch: AuxTexture? = null,
    val faceMask: AuxTexture? = null,
    val textOverlay: AuxTexture? = null,
    val overlayImage: AuxTexture? = null,
    val secondImage: AuxTexture? = null,
    val secondMask: AuxTexture? = null,
    val lut: AuxTexture? = null,
    val lut3d: Lut3dTexture? = null,
    val blurNear: AuxTexture? = null,
    val blurFar: AuxTexture? = null,
)

/**
 * The single 35-tool AGSL registry: Batch A (11) + Batch B (13) + Batch C (11).
 *
 * `bind` writes the tool's scalar/vector uniforms and then binds the auxiliary
 * bitmap inputs for the tools that need them. Presence flags are always driven
 * by the actual bound textures, so a missing bitmap can never sample an
 * unbound shader; the pass degrades to its documented identity instead.
 */
object ToolShaderRegistry {
    /** Canonical tool ids from `assets/tools.json`, in spec order. */
    val TOOL_IDS: List<String> = listOf(
        "tuneImage", "details", "whiteBalance", "color", "colorGrade", "curves",
        "vignette", "chromaticAberration", "blackAndWhite", "grainyFilm", "frames",
        "retrolux", "drama", "noir", "grunge", "dehaze", "tonalContrast", "hdrScape",
        "bloom", "halation", "glamourGlow", "vintage", "lensBlur", "selective",
        "crop", "perspective", "expand", "brush", "healing", "portrait",
        "headPose", "text", "doubleExposure", "lut", "overlay",
    )

    val ALL_SPECS: List<ToolShaders.ToolShaderSpec> =
        ToolShaders.BATCH_A_SPECS + ToolShadersBatchB.BATCH_B_SPECS + ToolShadersBatchC.BATCH_C_SPECS

    val BY_ID: Map<String, ToolShaders.ToolShaderSpec> = ALL_SPECS.associateBy { it.toolId }

    /** Tool ids that have no shader spec (must stay empty). */
    val MISSING_TOOL_IDS: List<String> = TOOL_IDS.filterNot { BY_ID.containsKey(it) }

    /** Specs whose id is not in the canonical catalog (must stay empty). */
    val EXTRA_TOOL_IDS: List<String> = BY_ID.keys.filterNot { it in TOOL_IDS }

    fun supports(toolId: String): Boolean = BY_ID.containsKey(toolId)

    fun spec(toolId: String): ToolShaders.ToolShaderSpec? = BY_ID[toolId]

    fun requireSpec(toolId: String): ToolShaders.ToolShaderSpec =
        BY_ID[toolId] ?: throw IllegalArgumentException("No AGSL spec for tool '$toolId'")

    /**
     * Binds one tool pass. Returns false when the tool has no shader (unknown
     * id), true otherwise. [aux] may be null for tests or for tools that need
     * no bitmap inputs.
     */
    fun bind(
        toolId: String,
        writer: UniformSink,
        params: JsonMap,
        ctx: ToolRenderContext,
        frameSeed: Float = 0f,
        aux: ToolAuxInputs? = null,
    ): Boolean {
        val spec = BY_ID[toolId] ?: return false
        spec.bindUniforms(writer, params, ctx, frameSeed)

        when (toolId) {
            "brush" -> {
                val mask = aux?.brushMask
                writer.float("uHasBrush", if (mask != null) 1f else 0f)
                if (mask != null) bindTexture(writer, "uBrushMask", "uBrushMaskSize", mask)
            }

            "healing" -> {
                val patch = aux?.patch
                writer.float("uHasPatch", if (patch != null) 1f else 0f)
                if (patch != null) bindTexture(writer, "uPatch", "uPatchSize", patch)
            }

            "portrait" -> {
                val mask = aux?.faceMask
                writer.float("uHasMask", if (mask != null) 1f else 0f)
                if (mask != null) bindTexture(writer, "uFaceMask", "uFaceMaskSize", mask)
            }

            "text" -> {
                val overlay = aux?.textOverlay
                writer.float("uHasOverlay", if (overlay != null) 1f else 0f)
                if (overlay != null) bindTexture(writer, "uOverlayTex", "uOverlaySize", overlay)
            }

            "overlay" -> {
                val overlayImg = aux?.overlayImage
                writer.float("uHasOverlayImage", if (overlayImg != null) 1f else 0f)
                if (overlayImg != null) {
                    bindTexture(writer, "uOverlayImageTex", "uOverlayImageSize", overlayImg)
                    writer.float("uAspectOverlay", overlayImg.aspect)
                }
            }

            "doubleExposure" -> {
                val second = aux?.secondImage
                writer.float("uHasSecond", if (second != null) 1f else 0f)
                if (second != null) {
                    bindTexture(writer, "uSecondTex", "uSecondSize", second)
                    writer.float("uAspectSecond", second.aspect)
                }
                val mask = aux?.secondMask
                writer.float("uHasMask", if (mask != null) 1f else 0f)
                if (mask != null) bindTexture(writer, "uSecondMask", "uSecondMaskSize", mask)
            }

            "curves" -> {
                val lut = aux?.lut
                writer.float("uHasLut", if (lut != null) 1f else 0f)
                if (lut != null) writer.input("uLutTex", lut.shader)
            }

            "lut" -> {
                val lut3d = aux?.lut3d
                writer.float("uHasLut3d", if (lut3d != null) 1f else 0f)
                if (lut3d != null) {
                    writer.input("uLut3dTex", lut3d.texture.shader)
                    writer.float("uLutSize", lut3d.size.toFloat())
                    writer.float("uLutCols", lut3d.cols.toFloat())
                    writer.vec3("uDomainMin", lut3d.domainMin[0], lut3d.domainMin[1], lut3d.domainMin[2])
                    writer.vec3("uDomainMax", lut3d.domainMax[0], lut3d.domainMax[1], lut3d.domainMax[2])
                }
            }

            "lensBlur" -> {
                val near = aux?.blurNear
                val far = aux?.blurFar
                val ready = near != null && far != null
                writer.float("uHasBlurPyramid", if (ready) 1f else 0f)
                if (near != null && far != null) {
                    bindTexture(writer, "uBlurNear", "uBlurNearSize", near)
                    bindTexture(writer, "uBlurFar", "uBlurFarSize", far)
                }
            }
        }
        return true
    }

    private fun bindTexture(writer: UniformSink, name: String, sizeName: String, texture: AuxTexture) {
        writer.input(name, texture.shader)
        writer.vec2(sizeName, texture.width.toFloat(), texture.height.toFloat())
    }
}
