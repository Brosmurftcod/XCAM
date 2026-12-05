package com.xcam.camera.imaging

enum class ShootingMode(
    val label: String,
    val isVideo: Boolean = false,
    val supportsHorizonLock: Boolean = false,
    val description: String
) {
    PHOTO("Photo", false, false, "Standard high-DR computational capture"),
    VIDEO("Video", true, true, "1080p/4K video with Hybrid Stab & Horizon Lock 360°"),
    PRO("Pro", false, false, "Manual ISO, shutter, focus, WB, RAW DNG, histogram"),
    NIGHT("Night", false, false, "Multi-frame low-light alignment & noise reduction"),
    PORTRAIT("Portrait", false, false, "Subject-focused metering with edge-aware depth blur"),
    LONG_EXPOSURE("Long Exp", false, false, "Multi-frame temporal light averaging"),
    PANORAMA("Panorama", false, false, "Guided horizontal frame capture sequence"),
    MACRO("Macro", false, false, "Minimum focus distance close-up capture"),
    SLOW_MOTION("Slow-Mo", true, false, "High FPS recording where supported by HAL"),
    TIME_LAPSE("Time-Lapse", true, false, "Interval frame recording"),
    ASTRO("Astro", false, false, "Tripod multi-exposure starfield stacking"),
    DOCUMENT("Document", false, false, "High-contrast flat-field page capture"),
    HIGH_RES("High Res", false, false, "Maximum resolution remosaic stream if exposed"),
    AI_ZOOM("AI Zoom", false, false, "Up to 120x computational burst zoom")
}

data class SceneAnalysis(
    val detectedScene: String = "Auto",
    val meanLuminance: Float = 0.5f,
    val clippedHighlightsPct: Float = 0f,
    val crushedShadowsPct: Float = 0f,
    val isLowLight: Boolean = false,
    val isHighDynamicRange: Boolean = false,
    val qualityAdvice: String = "Balanced exposure"
)

data class FrameMetrics(
    val histogramBins: FloatArray, // 32 normalized luminance bins
    val zebraHighlightRatio: Float,
    val focusPeakingScore: Float,
    val scene: SceneAnalysis
)

/**
 * Local computational photography scene analyzer and multi-frame exposure bracket planner.
 * Reflection reduction uses temporal multi-frame min-difference weighting when enabled
 * (note: physical specular glass reflections cannot be fully eliminated without a polarizer).
 */
class ComputationalPhotography {

    fun analyzeLumaFrame(luma: ByteArray, width: Int, height: Int): FrameMetrics {
        val bins = IntArray(32)
        val total = (width * height).coerceAtLeast(1)
        var sum = 0L
        var clipped = 0
        var crushed = 0
        var edgeEnergy = 0L

        val stride = 4
        var samples = 0
        var y = 1
        while (y < height - 1) {
            val row = y * width
            var x = 1
            while (x < width - 1) {
                val v = luma[row + x].toInt() and 0xFF
                bins[v ushr 3]++
                sum += v
                if (v >= 242) clipped++
                if (v <= 14) crushed++
                val gx = (luma[row + x + 1].toInt() and 0xFF) - (luma[row + x - 1].toInt() and 0xFF)
                val gy = (luma[row + width + x].toInt() and 0xFF) - (luma[row - width + x].toInt() and 0xFF)
                edgeEnergy += kotlin.math.abs(gx) + kotlin.math.abs(gy)
                samples++
                x += stride
            }
            y += stride
        }

        val safeSamples = samples.coerceAtLeast(1)
        val maxBin = bins.maxOrNull()?.coerceAtLeast(1) ?: 1
        val normBins = FloatArray(32) { i -> bins[i].toFloat() / maxBin }
        val meanLuma = (sum.toFloat() / safeSamples) / 255f
        val clipPct = (clipped.toFloat() / safeSamples) * 100f
        val crushPct = (crushed.toFloat() / safeSamples) * 100f
        val focusScore = (edgeEnergy.toFloat() / (safeSamples * 40f)).coerceIn(0f, 1f)

        val isLowLight = meanLuma < 0.20f
        val isHdr = clipPct > 5f && crushPct > 12f
        val sceneName = when {
            isLowLight -> "Low Light"
            isHdr -> "High Contrast HDR"
            meanLuma > 0.78f -> "Bright Daylight"
            focusScore > 0.55f -> "High Detail"
            else -> "Balanced"
        }
        val advice = when {
            clipPct > 12f -> "Highlights clipping — lower EV or enable HDR"
            isLowLight -> "Low light — hold steady or switch to Night mode"
            focusScore < 0.12f -> "Low edge contrast — tap to lock focus"
            else -> "Good exposure & focus"
        }

        return FrameMetrics(
            histogramBins = normBins,
            zebraHighlightRatio = clipped.toFloat() / safeSamples,
            focusPeakingScore = focusScore,
            scene = SceneAnalysis(
                detectedScene = sceneName,
                meanLuminance = meanLuma,
                clippedHighlightsPct = clipPct,
                crushedShadowsPct = crushPct,
                isLowLight = isLowLight,
                isHighDynamicRange = isHdr,
                qualityAdvice = advice
            )
        )
    }

    /**
     * Returns EV compensation bracket offsets for multi-frame HDR capture.
     */
    fun hdrEvBracketSteps(stepSizeEv: Float): List<Int> {
        if (stepSizeEv <= 0f) return listOf(0)
        val minus2 = (-2.0f / stepSizeEv).toInt()
        val plus1 = (1.0f / stepSizeEv).toInt()
        return listOf(minus2, 0, plus1)
    }
}
