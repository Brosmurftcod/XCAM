package com.xcam.camera.stabilization

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure, deterministic quaternion and geometric crop math for XCAM Horizon Lock 360°.
 * Zero Android framework dependencies so it runs directly in JVM unit tests.
 */
data class Quaternion(
    val w: Float = 1f,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f
) {
    fun normalized(): Quaternion {
        val len = sqrt(w * w + x * x + y * y + z * z)
        if (len < 1e-8f) return IDENTITY
        val inv = 1f / len
        return Quaternion(w * inv, x * inv, y * inv, z * inv)
    }

    fun conjugate(): Quaternion = Quaternion(w, -x, -y, -z)

    operator fun times(other: Quaternion): Quaternion = Quaternion(
        w = w * other.w - x * other.x - y * other.y - z * other.z,
        x = w * other.x + x * other.w + y * other.z - z * other.y,
        y = w * other.y - x * other.z + y * other.w + z * other.x,
        z = w * other.z + x * other.y - y * other.x + z * other.w
    )

    fun dot(other: Quaternion): Float = w * other.w + x * other.x + y * other.y + z * other.z

    /**
     * Rotates a 3D vector [vx, vy, vz] by this unit quaternion.
     */
    fun rotateVector(vx: Float, vy: Float, vz: Float): FloatArray {
        val qv = Quaternion(0f, vx, vy, vz)
        val res = this * qv * conjugate()
        return floatArrayOf(res.x, res.y, res.z)
    }

    /**
     * Converts quaternion to Euler angles (radians): Triple(roll, pitch, yaw).
     * Roll is rotation around the optical Z axis (horizon tilt).
     */
    fun toEulerRadians(): EulerAngles {
        val sinrCosp = 2f * (w * x + y * z)
        val cosrCosp = 1f - 2f * (x * x + y * y)
        val pitch = atan2(sinrCosp, cosrCosp)

        val sinp = 2f * (w * y - z * x)
        val yaw = if (abs(sinp) >= 1f) {
            (Math.PI.toFloat() / 2f) * if (sinp >= 0f) 1f else -1f
        } else {
            asin(sinp)
        }

        val sinyCosp = 2f * (w * z + x * y)
        val cosyCosp = 1f - 2f * (y * y + z * z)
        val roll = atan2(sinyCosp, cosyCosp)
        return EulerAngles(rollRad = roll, pitchRad = pitch, yawRad = yaw)
    }

    companion object {
        val IDENTITY = Quaternion(1f, 0f, 0f, 0f)

        /**
         * Integrates angular velocity (rad/s) over dt seconds via exponential map.
         */
        fun fromAngularVelocity(wx: Float, wy: Float, wz: Float, dtSec: Float): Quaternion {
            val omega = sqrt(wx * wx + wy * wy + wz * wz)
            val theta = omega * dtSec
            if (theta < 1e-7f) {
                return Quaternion(1f, 0.5f * wx * dtSec, 0.5f * wy * dtSec, 0.5f * wz * dtSec).normalized()
            }
            val half = 0.5f * theta
            val s = sin(half) / omega
            return Quaternion(cos(half), wx * s, wy * s, wz * s).normalized()
        }

        fun fromAxisAngle(ax: Float, ay: Float, az: Float, angleRad: Float): Quaternion {
            val len = sqrt(ax * ax + ay * ay + az * az)
            if (len < 1e-8f) return IDENTITY
            val half = 0.5f * angleRad
            val s = sin(half) / len
            return Quaternion(cos(half), ax * s, ay * s, az * s).normalized()
        }

        /**
         * Shortest-arc Spherical Linear Interpolation (SLERP).
         */
        fun slerp(a: Quaternion, b: Quaternion, t: Float): Quaternion {
            val clampedT = t.coerceIn(0f, 1f)
            var dot = a.dot(b)
            var target = b
            if (dot < 0f) {
                target = Quaternion(-b.w, -b.x, -b.y, -b.z)
                dot = -dot
            }
            if (dot > 0.9995f) {
                return Quaternion(
                    a.w + clampedT * (target.w - a.w),
                    a.x + clampedT * (target.x - a.x),
                    a.y + clampedT * (target.y - a.y),
                    a.z + clampedT * (target.z - a.z)
                ).normalized()
            }
            val theta0 = acos(dot.coerceIn(-1f, 1f))
            val theta = theta0 * clampedT
            val sinTheta = sin(theta)
            val sinTheta0 = sin(theta0)
            val s0 = cos(theta) - dot * sinTheta / sinTheta0
            val s1 = sinTheta / sinTheta0
            return Quaternion(
                s0 * a.w + s1 * target.w,
                s0 * a.x + s1 * target.x,
                s0 * a.y + s1 * target.y,
                s0 * a.z + s1 * target.z
            ).normalized()
        }
    }
}

data class EulerAngles(
    val rollRad: Float,
    val pitchRad: Float,
    val yawRad: Float
) {
    val rollDeg: Float get() = Math.toDegrees(rollRad.toDouble()).toFloat()
    val pitchDeg: Float get() = Math.toDegrees(pitchRad.toDouble()).toFloat()
    val yawDeg: Float get() = Math.toDegrees(yawRad.toDouble()).toFloat()
}

data class CropSolution(
    /** Normalized UV scale (<= 1.0) inside source frame so no rotated corner escapes [0, 1]. */
    val uvScaleX: Float,
    val uvScaleY: Float,
    /** Effective roll applied (radians) — may be clamped if user caps max crop. */
    val appliedRollRad: Float,
    /** Safe normalized pitch/yaw pan margin remaining inside source frame. */
    val maxPanMarginX: Float,
    val maxPanMarginY: Float,
    /** Percentage of source pixels cropped out (0..100). */
    val cropPercentage: Float
)

object HorizonCropSolver {

    /**
     * Computes the LARGEST axis-aligned rectangle of aspect ratio [outWidth]/[outHeight]
     * that fits completely inside a source frame [srcWidth]x[srcHeight] when rotated by [rollRad].
     *
     * Mathematical guarantee:
     * All 4 corners of the output rectangle, when rotated by [rollRad] around the source center,
     * remain strictly inside [-srcWidth/2, +srcWidth/2] x [-srcHeight/2, +srcHeight/2].
     * Therefore, NO black borders or invalid texels are ever exposed at any angle in [0°, 360°].
     */
    fun solveZeroBorderCrop(
        srcWidth: Int,
        srcHeight: Int,
        outWidth: Int,
        outHeight: Int,
        rollRad: Float,
        extraSafetyMargin: Float = 0.01f,
        maxPitchYawReserve: Float = 0.0f
    ): CropSolution {
        val sw = srcWidth.toFloat().coerceAtLeast(1f)
        val sh = srcHeight.toFloat().coerceAtLeast(1f)
        val outAspect = outWidth.toFloat().coerceAtLeast(1f) / outHeight.toFloat().coerceAtLeast(1f)

        val c = abs(cos(rollRad))
        val s = abs(sin(rollRad))

        // Half-extents of output rectangle with half-height h and half-width (h * outAspect):
        // Rotated bounding box half-width  = h * (outAspect * c + s) <= sw / 2
        // Rotated bounding box half-height = h * (outAspect * s + c) <= sh / 2
        val denomW = (outAspect * c + s).coerceAtLeast(1e-5f)
        val denomH = (outAspect * s + c).coerceAtLeast(1e-5f)

        val usableScale = (1f - extraSafetyMargin.coerceIn(0f, 0.15f) - maxPitchYawReserve.coerceIn(0f, 0.25f))
            .coerceAtLeast(0.35f)

        val maxHalfHeight = minOf((sw * 0.5f) / denomW, (sh * 0.5f) / denomH) * usableScale
        val maxHalfWidth = maxHalfHeight * outAspect

        val uvScaleX = ((2f * maxHalfWidth) / sw).coerceIn(0.1f, 1f)
        val uvScaleY = ((2f * maxHalfHeight) / sh).coerceIn(0.1f, 1f)

        // Remaining margin along X and Y in source normalized coordinates
        val rotBboxW = (2f * maxHalfHeight * denomW) / sw
        val rotBboxH = (2f * maxHalfHeight * denomH) / sh
        val marginX = ((1f - rotBboxW) * 0.5f).coerceAtLeast(0f)
        val marginY = ((1f - rotBboxH) * 0.5f).coerceAtLeast(0f)

        val areaKept = (2f * maxHalfWidth * 2f * maxHalfHeight) / (sw * sh)
        val cropPct = ((1f - areaKept.coerceIn(0f, 1f)) * 100f)

        return CropSolution(
            uvScaleX = uvScaleX,
            uvScaleY = uvScaleY,
            appliedRollRad = rollRad,
            maxPanMarginX = marginX,
            maxPanMarginY = marginY,
            cropPercentage = cropPct
        )
    }

    /**
     * Verifies all 4 output corners lie inside [0, 1] x [0, 1] source UV space after rotation and pan.
     */
    fun allCornersInsideSource(
        srcWidth: Int,
        srcHeight: Int,
        solution: CropSolution,
        panX: Float = 0f,
        panY: Float = 0f
    ): Boolean {
        val sw = srcWidth.toFloat()
        val sh = srcHeight.toFloat()
        val hw = solution.uvScaleX * sw * 0.5f
        val hh = solution.uvScaleY * sh * 0.5f
        val c = cos(solution.appliedRollRad)
        val s = sin(solution.appliedRollRad)
        val corners = arrayOf(
            -hw to -hh,
            hw to -hh,
            hw to hh,
            -hw to hh
        )
        for ((x, y) in corners) {
            val rx = x * c - y * s
            val ry = x * s + y * c
            val u = 0.5f + rx / sw + panX
            val v = 0.5f + ry / sh + panY
            if (u < -1e-4f || u > 1.0001f || v < -1e-4f || v > 1.0001f) return false
        }
        return true
    }
}

/**
 * Gimbal-lock-free horizon roll estimator using gravity projection onto the camera image plane.
 * Avoids Euler-angle singularity when pitching straight up/down (zenith/nadir).
 */
data class CameraHorizonEstimate(
    /** True camera image-plane roll angle in radians [-PI, PI]. */
    val rollRad: Float,
    /** Smooth confidence weight [0..1] that drops toward 0 when pointing straight up/down (|pitch| > ~65°). */
    val horizonConfidence: Float,
    /** Estimated pitch tilt in degrees [0 = horizontal, 90 = straight up/down]. */
    val tiltFromHorizonDeg: Float
)

object HorizonGeometry {
    /**
     * Projects world gravity (0, +1, 0) through [deviceOrientation] into the device body frame,
     * accounts for [displayRotationDeg] (0/90/180/270) and rear/front facing, and returns
     * the exact optical-axis roll angle plus nadir/zenith attenuation weight.
     */
    fun estimateCameraRoll(
        deviceOrientation: Quaternion,
        displayRotationDeg: Int = 0,
        isFrontCamera: Boolean = false
    ): CameraHorizonEstimate {
        // Gravity direction in Android sensor body frame (+X right, +Y up, +Z out of screen)
        val gBody = deviceOrientation.conjugate().rotateVector(0f, 1f, 0f)
        val gx = gBody[0]
        val gy = gBody[1]
        val gz = gBody[2]

        // Magnitude of gravity projected onto the camera's XY image plane
        val horizMag = sqrt(gx * gx + gy * gy).coerceIn(0f, 1f)
        val tiltDeg = Math.toDegrees(acos(horizMag.toDouble())).toFloat()

        // Smooth Hermite ramp-down near nadir/zenith so camera never spins when pointing at floor/sky
        val confidence = smoothstep(0.15f, 0.42f, horizMag)

        // Optical-axis roll in portrait upright frame (0 when phone is upright and gy = +1, gx = 0)
        var roll = atan2(gx, gy)
        val rotRad = Math.toRadians((((displayRotationDeg % 360) + 360) % 360).toDouble()).toFloat()
        roll = wrapPi(roll - rotRad)
        if (isFrontCamera) roll = -roll

        return CameraHorizonEstimate(
            rollRad = roll,
            horizonConfidence = confidence,
            tiltFromHorizonDeg = tiltDeg
        )
    }

    /**
     * Softly clamps roll magnitude near [limitRad] using smooth saturation
     * so hitting the stabilization margin never feels like a hard mechanical bump.
     */
    fun softClampRoll(rollRad: Float, limitRad: Float): Float {
        if (limitRad >= Math.PI.toFloat() * 1.9f) return rollRad
        val safeLimit = limitRad.coerceAtLeast(0.05f)
        val normalized = rollRad / safeLimit
        return safeLimit * kotlin.math.tanh(normalized.toDouble()).toFloat()
    }

    fun wrapPi(rad: Float): Float {
        var r = rad
        val twoPi = (Math.PI * 2.0).toFloat()
        while (r > Math.PI) r -= twoPi
        while (r < -Math.PI) r += twoPi
        return r
    }

    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0).coerceAtLeast(1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/**
 * Complementary Gyroscope + Accelerometer sensor fusion filter that resists
 * linear acceleration spikes (walking, rapid rotation) while preventing long-term roll drift.
 */
class ImuOrientationFilter(
    private val baseAccelWeight: Float = 0.018f,
    private val linearAccelThresholdMs2: Float = 1.6f
) {
    private var orientation: Quaternion = Quaternion.IDENTITY
    private var lastGyroTimestampNs: Long = -1L
    private var initialized: Boolean = false
    private var lastAngularVel: FloatArray = floatArrayOf(0f, 0f, 0f)

    fun reset() {
        orientation = Quaternion.IDENTITY
        lastGyroTimestampNs = -1L
        initialized = false
        lastAngularVel = floatArrayOf(0f, 0f, 0f)
    }

    fun onGyroscopeSample(wx: Float, wy: Float, wz: Float, timestampNs: Long): Quaternion {
        lastAngularVel = floatArrayOf(wx, wy, wz)
        if (lastGyroTimestampNs > 0L) {
            val dtSec = ((timestampNs - lastGyroTimestampNs) * 1e-9).toFloat()
            if (dtSec in 1e-6f..0.1f) {
                val delta = Quaternion.fromAngularVelocity(wx, wy, wz, dtSec)
                orientation = (orientation * delta).normalized()
            }
        }
        lastGyroTimestampNs = timestampNs
        return orientation
    }

    /**
     * Fuses gravity vector only when magnitude is near 1g (9.80665 m/s²)
     * so rapid hand shakes or spinning do not corrupt the horizon estimate.
     */
    fun onAccelerometerSample(ax: Float, ay: Float, az: Float): Quaternion {
        val norm = sqrt(ax * ax + ay * ay + az * az)
        if (norm < 1e-3f) return orientation

        val gravityDeviation = abs(norm - 9.80665f)
        val gx = ax / norm
        val gy = ay / norm
        val gz = az / norm

        // Gravity direction in current body frame predicted by orientation
        val pred = orientation.conjugate().rotateVector(0f, 1f, 0f)

        // Cross product gives tilt correction axis (roll & pitch only; yaw untouched)
        val cx = pred[1] * gz - pred[2] * gy
        val cy = pred[2] * gx - pred[0] * gz
        val cz = pred[0] * gy - pred[1] * gx
        val cLen = sqrt(cx * cx + cy * cy + cz * cz)
        val dot = (pred[0] * gx + pred[1] * gy + pred[2] * gz).coerceIn(-1f, 1f)
        val angle = acos(dot)

        if (cLen > 1e-5f && angle > 1e-5f) {
            val gain = when {
                !initialized -> {
                    initialized = true
                    1.0f
                }
                gravityDeviation > linearAccelThresholdMs2 -> 0.0f // Ignore linear accel spikes
                else -> baseAccelWeight * (1f - gravityDeviation / linearAccelThresholdMs2)
            }
            if (gain > 0f) {
                val correction = Quaternion.fromAxisAngle(cx / cLen, cy / cLen, cz / cLen, angle * gain)
                orientation = (orientation * correction).normalized()
            }
        }
        return orientation
    }

    fun predictAhead(leadTimeSec: Float): Quaternion {
        val clampedLead = leadTimeSec.coerceIn(0f, 0.05f)
        if (clampedLead <= 0f) return orientation
        val delta = Quaternion.fromAngularVelocity(
            lastAngularVel[0],
            lastAngularVel[1],
            lastAngularVel[2],
            clampedLead
        )
        return (orientation * delta).normalized()
    }

    fun currentOrientation(): Quaternion = orientation
    fun currentAngularVelocity(): FloatArray = lastAngularVel.copyOf()
}
