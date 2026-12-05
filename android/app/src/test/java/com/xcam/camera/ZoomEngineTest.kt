package com.xcam.camera

import com.xcam.camera.camera.LensRole
import com.xcam.camera.zoom.ZoomClassifier
import com.xcam.camera.zoom.ZoomQualityRating
import com.xcam.camera.zoom.ZoomRangeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomEngineTest {

    @Test
    fun opticalAndSensorCropClassifiedAccurately() {
        val uw = ZoomClassifier.evaluate(0.6f, LensRole.ULTRA_WIDE, "2", 8f, hasUltraWide = true, hasTelephoto = true)
        assertEquals(ZoomRangeType.OPTICAL, uw.rangeType)
        assertEquals(ZoomQualityRating.NATIVE_OPTICAL, uw.qualityRating)
        assertNull(uw.disclaimer)

        val main2x = ZoomClassifier.evaluate(2.0f, LensRole.MAIN, "0", 10f, hasUltraWide = true, hasTelephoto = true)
        assertEquals(ZoomRangeType.SENSOR_CROP, main2x.rangeType)
    }

    @Test
    fun extreme120xNeverClaimsOpticalQuality() {
        val z120 = ZoomClassifier.evaluate(120f, LensRole.TELEPHOTO, "3", 15f, hasUltraWide = true, hasTelephoto = true)
        assertEquals(ZoomRangeType.COMPUTATIONAL_EXTREME, z120.rangeType)
        assertEquals(ZoomQualityRating.DEGRADED_DIGITAL, z120.qualityRating)
        assertEquals(15f, z120.hardwareZoomRatio, 0.01f)
        assertTrue(z120.extraComputationalScale > 2.0f)
        assertTrue(z120.recommendedBurstFrames >= 8)
        assertNotNull(z120.disclaimer)
    }
}
