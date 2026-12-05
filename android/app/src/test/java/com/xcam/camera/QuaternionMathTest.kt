package com.xcam.camera

import com.xcam.camera.stabilization.HorizonCropSolver
import com.xcam.camera.stabilization.ImuOrientationFilter
import com.xcam.camera.stabilization.Quaternion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class QuaternionMathTest {

    @Test
    fun zeroBorderCropHoldsAcrossFull360Degrees() {
        val resolutions = listOf(
            4000 to 3000, // 4:3 Ultra-wide optimal overscan
            3840 to 2160, // 16:9 4K Ultra-wide
            2560 to 1920,
            1920 to 1080
        )
        for ((sw, sh) in resolutions) {
            for (deg in 0..360 step 3) {
                val rad = Math.toRadians(deg.toDouble()).toFloat()
                val sol = HorizonCropSolver.solveZeroBorderCrop(
                    srcWidth = sw,
                    srcHeight = sh,
                    outWidth = 1920,
                    outHeight = 1080,
                    rollRad = rad,
                    extraSafetyMargin = 0.01f,
                    maxPitchYawReserve = 0.08f
                )
                assertTrue(
                    "Corner escaped source frame for ${sw}x${sh} at $deg deg",
                    HorizonCropSolver.allCornersInsideSource(sw, sh, sol)
                )
                assertTrue(
                    "Max pan corner escaped for ${sw}x${sh} at $deg deg",
                    HorizonCropSolver.allCornersInsideSource(sw, sh, sol, sol.maxPanMarginX * 0.99f, sol.maxPanMarginY * 0.99f)
                )
            }
        }
    }

    @Test
    fun gyroIntegrationMatchesExact90DegreeRoll() {
        val filter = ImuOrientationFilter()
        val omegaZ = (PI / 2.0).toFloat() // 90 deg/sec around Z
        var ts = 1_000_000_000L
        filter.onGyroscopeSample(0f, 0f, omegaZ, ts)
        repeat(100) {
            ts += 10_000_000L // 10ms steps = 1.0s total
            filter.onGyroscopeSample(0f, 0f, omegaZ, ts)
        }
        val rollDeg = filter.currentOrientation().toEulerRadians().rollDeg
        assertEquals(90f, rollDeg, 0.5f)
    }

    @Test
    fun linearAccelerationSpikeIsIgnoredByFilter() {
        val filter = ImuOrientationFilter()
        // Initialize level with 1g along +Y
        filter.onAccelerometerSample(0f, 9.80665f, 0f)
        val before = filter.currentOrientation()
        // Inject massive 3g sideways acceleration spike (walking/spinning)
        filter.onAccelerometerSample(25f, 9.8f, 0f)
        val after = filter.currentOrientation()
        assertTrue(abs(before.dot(after)) > 0.9999f)
    }

    @Test
    fun slerpFollowsShortestArcAcrossSignFlip() {
        val a = Quaternion.IDENTITY
        val b = Quaternion(-1f, 0f, 0f, 0f) // Same physical rotation, opposite sign
        val mid = Quaternion.slerp(a, b, 0.5f)
        assertEquals(1f, abs(mid.w), 1e-4f)
    }
}
