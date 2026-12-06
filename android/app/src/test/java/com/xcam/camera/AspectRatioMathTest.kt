package com.xcam.camera

import com.xcam.camera.camera.AspectRatio
import com.xcam.camera.camera.AspectRatioMath
import com.xcam.camera.camera.SizeInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AspectRatioMathTest {

    private val xiaomi14SampleSizes = listOf(
        SizeInt(4096, 3072), // 4:3
        SizeInt(4096, 2304), // 16:9
        SizeInt(3840, 2160), // 16:9
        SizeInt(1920, 1440), // 4:3
        SizeInt(1920, 1080), // 16:9
        SizeInt(1280, 720)
    )

    @Test
    fun selectsExactStreamFor4x3And16x9AndLargest4x3For1x1() {
        val s43 = AspectRatioMath.selectBestStillSize(xiaomi14SampleSizes, AspectRatio.RATIO_4_3)
        assertEquals(SizeInt(4096, 3072), s43)

        val s169 = AspectRatioMath.selectBestStillSize(xiaomi14SampleSizes, AspectRatio.RATIO_16_9)
        assertEquals(SizeInt(4096, 2304), s169)

        // No native 1:1 -> picks largest 4:3 for maximum vertical density before center-crop
        val s11 = AspectRatioMath.selectBestStillSize(xiaomi14SampleSizes, AspectRatio.RATIO_1_1)
        assertEquals(SizeInt(4096, 3072), s11)
    }

    @Test
    fun centerCropTransformPreservesProportionsWithoutStretch() {
        // 4:3 portrait buffer inside 1:1 square view (1000x1000)
        val t = AspectRatioMath.computeCenterCropTransform(
            viewW = 1000f,
            viewH = 1000f,
            bufferW = 1920,
            bufferH = 1440,
            displayRotationDeg = 0
        )
        assertEquals(1.0f, t.scaleX, 0.001f)
        assertEquals(4f / 3f, t.scaleY, 0.01f)
    }

    @Test
    fun centerCropRectProducesExactSquareFrom4x3() {
        val rect = AspectRatioMath.computeCenterCropRect(4096, 3072, AspectRatio.RATIO_1_1)
        assertEquals(3072, rect.width)
        assertEquals(3072, rect.height)
        assertEquals(512, rect.left)
        assertEquals(0, rect.top)
    }

    @Test
    fun videoDimensionsAreMod16Aligned() {
        for (ratio in AspectRatio.entries) {
            val d = AspectRatioMath.selectVideoDimensions(ratio, horizonLockActive = true)
            assertTrue("Width not even for $ratio", d.width % 16 == 0)
            assertTrue("Height not mod-8 for $ratio", d.height % 8 == 0)
        }
    }
}
