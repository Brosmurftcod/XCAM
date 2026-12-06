package com.xcam.camera

import com.xcam.camera.camera.LensRole
import com.xcam.camera.camera.LensSwitchPolicy
import com.xcam.camera.camera.LensThresholds
import org.junit.Assert.assertEquals
import org.junit.Test

class LensSwitchPolicyTest {

    private val xiaomi14Thresholds = LensThresholds(
        ultraWideOptical = 0.6f,
        mainOptical = 1.0f,
        telephotoOptical = 3.2f,
        hysteresis = 0.15f
    )

    @Test
    fun switchesToPhysicalTelephotoAt3Point2x() {
        val role = LensSwitchPolicy.pickRole(
            requestedZoom = 3.2f,
            currentRole = LensRole.MAIN,
            thresholds = xiaomi14Thresholds,
            hasUltraWide = true,
            hasTelephoto = true
        )
        assertEquals(LensRole.TELEPHOTO, role)
        assertEquals(1.0f, LensSwitchPolicy.relativeZoomForLens(3.2f, LensRole.TELEPHOTO, xiaomi14Thresholds), 0.01f)
    }

    @Test
    fun hysteresisPreventsBouncingNearTelephotoBoundary() {
        // Already on telephoto at 3.2x -> slight dip to 3.05x stays on telephoto
        val stayed = LensSwitchPolicy.pickRole(
            requestedZoom = 3.05f,
            currentRole = LensRole.TELEPHOTO,
            thresholds = xiaomi14Thresholds,
            hasUltraWide = true,
            hasTelephoto = true
        )
        assertEquals(LensRole.TELEPHOTO, stayed)

        // Dropping clearly below exit threshold (2.9x) returns to main
        val exited = LensSwitchPolicy.pickRole(
            requestedZoom = 2.9f,
            currentRole = LensRole.TELEPHOTO,
            thresholds = xiaomi14Thresholds,
            hasUltraWide = true,
            hasTelephoto = true
        )
        assertEquals(LensRole.MAIN, exited)
    }

    @Test
    fun switchesToUltraWideAt0Point6x() {
        val uw = LensSwitchPolicy.pickRole(
            requestedZoom = 0.6f,
            currentRole = LensRole.MAIN,
            thresholds = xiaomi14Thresholds,
            hasUltraWide = true,
            hasTelephoto = true
        )
        assertEquals(LensRole.ULTRA_WIDE, uw)
    }
}
