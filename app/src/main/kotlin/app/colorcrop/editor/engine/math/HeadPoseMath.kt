package app.colorcrop.editor.engine.math

import app.colorcrop.editor.engine.model.FacePose
import app.colorcrop.editor.engine.model.Point2D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Local spherical face warp for the Head Pose tool.
 *
 * Exact Kotlin mirror of the web vertex-shader displacement
 * (`web/src/engine/gl/Pipeline.ts` case `headPose`): a sphere of radius
 * `rx * 0.85` around the face box is rolled, yawed and pitched, projected with
 * a virtual focal length, then blended back to the pinned frame boundary by a
 * smooth envelope.
 *
 * AGSL cannot move vertices, so the GPU shader in `ToolShadersBatchC` performs
 * the same forward displacement per pixel and inverts it with fixed-point
 * iteration. [inverseWarp] is the CPU reference for that iteration and is
 * covered by unit tests.
 */
data class HeadPoseParams(
    val yawDeg: Double = 0.0,
    val pitchDeg: Double = 0.0,
    val rollDeg: Double = 0.0,
    val focalLength: Double = 60.0,
    val face: FacePose = FacePose(),
) {
    val focal: Double get() = 1.2 + focalLength / 50.0

    val hasRotation: Boolean
        get() = abs(yawDeg) + abs(pitchDeg) + abs(rollDeg) > 1e-4
}

object HeadPoseMath {
    private const val ENVELOPE_RADIUS = 1.75
    private const val SPHERE_SCALE = 0.72

    /**
     * Maps a source (pre-warp) top-left normalized point to its destination
     * position. Boundary points are pinned so the frame never pulls away.
     */
    fun forwardWarp(gx: Double, gy: Double, params: HeadPoseParams): Point2D {
        if (gx <= 0.0 || gx >= 1.0 || gy <= 0.0 || gy >= 1.0) return Point2D(gx, gy)

        val rx = max(0.05, params.face.rx)
        val ry = max(0.05, params.face.ry)
        val dx = (gx - params.face.cx) / rx
        val dy = (gy - params.face.cy) / ry
        val r = sqrt(dx * dx + dy * dy)
        val env = max(0.0, 1.0 - min(1.0, r / ENVELOPE_RADIUS))
        val weight = env * env * (3.0 - 2.0 * env)
        if (weight <= 1e-4) return Point2D(gx, gy)

        val yaw = params.yawDeg * PI / 180.0
        val pitch = params.pitchDeg * PI / 180.0
        val roll = params.rollDeg * PI / 180.0
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)
        val cr = cos(roll)
        val sr = sin(roll)

        val lx = gx - params.face.cx
        val ly = gy - params.face.cy
        val zSphere = sqrt(max(0.0, 1.0 - min(1.0, r * r * SPHERE_SCALE))) * rx * 0.85

        val rx1 = lx * cr - ly * sr
        val ry1 = lx * sr + ly * cr
        val rx2 = rx1 * cy + zSphere * sy
        val rz2 = -rx1 * sy + zSphere * cy
        val ry3 = ry1 * cp - rz2 * sp
        val rz3 = ry1 * sp + rz2 * cp

        val persp = params.focal / max(0.4, params.focal - (rz3 - zSphere))
        val warpedX = params.face.cx + rx2 * persp
        val warpedY = params.face.cy + ry3 * persp
        return Point2D(
            x = gx + (warpedX - gx) * weight,
            y = gy + (warpedY - gy) * weight,
        )
    }

    /**
     * Fixed-point inverse of [forwardWarp]: finds the source point whose
     * displaced position is [dst]. Converges quickly for the small (±25°)
     * rotations the tool exposes.
     */
    fun inverseWarp(dstX: Double, dstY: Double, params: HeadPoseParams, iterations: Int = 8): Point2D {
        var px = dstX
        var py = dstY
        repeat(iterations.coerceAtLeast(1)) {
            val warped = forwardWarp(px, py, params)
            px = (px + (dstX - warped.x)).coerceIn(-0.25, 1.25)
            py = (py + (dstY - warped.y)).coerceIn(-0.25, 1.25)
        }
        return Point2D(px, py)
    }
}
