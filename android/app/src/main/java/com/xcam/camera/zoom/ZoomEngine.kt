package com.xcam.camera.zoom

import com.xcam.camera.camera.CameraHardwareInfo
import com.xcam.camera.camera.LensRole
import kotlin.math.roundToInt

enum class ZoomRangeType(val label: String) {
    OPTICAL("Optical"),
    SENSOR_CROP("In-Sensor Crop"),
    DIGITAL("Digital Zoom"),
    COMPUTATIONAL_EXTREME("Computational Super-Res")
}

enum class ZoomQualityRating(val label: String) {
    NATIVE_OPTICAL("Native Optical"),
    HIGH("High"),
    MODERATE("Moderate"),
    DEGRADED_DIGITAL("Digital (Detail Limited)")
}

data class ZoomState(
    val requestedZoom: Float = 1.0f,
    val activeLensRole: LensRole = LensRole.MAIN,
    val activeCameraId: String = "0",
    val hardwareZoomRatio: Float = 1.0f,
    val extraComputationalScale: Float = 1.0f,
    val rangeType: ZoomRangeType = ZoomRangeType.OPTICAL,
    val qualityRating: ZoomQualityRating = ZoomQualityRating.NATIVE_OPTICAL,
    val recommendedBurstFrames: Int = 1,
    val disclaimer: String? = null
)

/**
 * XCAM Extreme 120x Computational Zoom Engine.
 *
 * Strictly distinguishes native optical magnification, in-sensor crop,
 * hardware digital zoom, and multi-frame computational upscaling.
 * Never claims that 120x digital zoom provides optical 120x quality.
 */
object ZoomClassifier {
    val ZOOM_STAGES: List<Float> = listOf(0.6f, 1f, 2f, 3f, 5f, 10f, 20f, 30f, 60f, 120f)
    const val MIN_ZOOM = 0.6f
    const val MAX_ZOOM = 120f

    fun evaluate(
        requestedZoom: Float,
        activeLens: LensRole,
        activeCameraId: String,
        sensorMaxHardwareZoom: Float,
        hasUltraWide: Boolean,
        hasTelephoto: Boolean,
        ultraWideOptical: Float = 0.6f,
        telephotoOptical: Float = 3.2f
    ): ZoomState {
        val clamped = requestedZoom.coerceIn(if (hasUltraWide) ultraWideOptical else 1.0f, MAX_ZOOM)
        val baseOptical = when (activeLens) {
            LensRole.ULTRA_WIDE -> ultraWideOptical
            LensRole.MAIN -> 1.0f
            LensRole.TELEPHOTO -> if (hasTelephoto) telephotoOptical else 1.0f
            LensRole.SUPER_TELEPHOTO -> 5.0f
            else -> 1.0f
        }

        val relativeRatio = (clamped / baseOptical).coerceAtLeast(1.0f)
        val safeHwMax = sensorMaxHardwareZoom.coerceAtLeast(1.0f)
        val hwRatio = relativeRatio.coerceAtMost(safeHwMax)
        val extraScale = (relativeRatio / hwRatio).coerceAtLeast(1.0f)

        val rangeType = when {
            relativeRatio <= 1.08f -> ZoomRangeType.OPTICAL
            relativeRatio <= 2.15f -> ZoomRangeType.SENSOR_CROP
            clamped <= 15f -> ZoomRangeType.DIGITAL
            else -> ZoomRangeType.COMPUTATIONAL_EXTREME
        }

        val quality = when {
            relativeRatio <= 1.08f -> ZoomQualityRating.NATIVE_OPTICAL
            relativeRatio <= 2.5f -> ZoomQualityRating.HIGH
            relativeRatio <= 6.0f -> ZoomQualityRating.MODERATE
            else -> ZoomQualityRating.DEGRADED_DIGITAL
        }

        val burstFrames = when {
            clamped < 5f -> 1
            clamped < 15f -> 4
            clamped < 40f -> 6
            else -> 8
        }

        val disclaimer = if (clamped >= 20f) {
            "Digital + multi-frame fusion (${"%.1f".format(relativeRatio)}x relative to ${activeLens.label} lens). " +
                "No generative hallucination — detail is bounded by optical source."
        } else null

        return ZoomState(
            requestedZoom = clamped,
            activeLensRole = activeLens,
            activeCameraId = activeCameraId,
            hardwareZoomRatio = hwRatio,
            extraComputationalScale = extraScale,
            rangeType = rangeType,
            qualityRating = quality,
            recommendedBurstFrames = burstFrames,
            disclaimer = disclaimer
        )
    }
}

class ZoomEngine {
    fun computeZoomState(
        requestedZoom: Float,
        activeCamera: CameraHardwareInfo,
        hasUltraWide: Boolean,
        hasTelephoto: Boolean,
        ultraWideOptical: Float = 0.6f,
        telephotoOptical: Float = 3.2f
    ): ZoomState {
        return ZoomClassifier.evaluate(
            requestedZoom = requestedZoom,
            activeLens = activeCamera.role,
            activeCameraId = activeCamera.cameraId,
            sensorMaxHardwareZoom = activeCamera.zoomRatioRange.upper.coerceAtLeast(activeCamera.maxDigitalZoom),
            hasUltraWide = hasUltraWide,
            hasTelephoto = hasTelephoto,
            ultraWideOptical = ultraWideOptical,
            telephotoOptical = telephotoOptical
        )
    }

    /**
     * Motion-aware multi-frame luminance alignment & averaging (shift-and-add denoising)
     * operating on ARGB integer buffers from a Camera2 burst.
     * Avoids inventing details not present in source frames.
     */
    fun fuseAlignedBurst(
        frames: List<IntArray>,
        width: Int,
        height: Int,
        maxSearchShiftPx: Int = 6
    ): IntArray {
        if (frames.isEmpty()) return IntArray(0)
        if (frames.size == 1) return frames[0].copyOf()

        val ref = frames[0]
        val n = width * height
        val accR = IntArray(n)
        val accG = IntArray(n)
        val accB = IntArray(n)
        val weights = IntArray(n)

        for (i in 0 until n) {
            val px = ref[i]
            accR[i] = ((px ushr 16) and 0xFF) * 2
            accG[i] = ((px ushr 8) and 0xFF) * 2
            accB[i] = (px and 0xFF) * 2
            weights[i] = 2
        }

        val step = (minOf(width, height) / 32).coerceAtLeast(4)
        for (fIdx in 1 until frames.size) {
            val cur = frames[fIdx]
            var bestDx = 0
            var bestDy = 0
            var bestSad = Long.MAX_VALUE

            // Coarse integer translation alignment via Sum of Absolute Differences (SAD)
            for (dy in -maxSearchShiftPx..maxSearchShiftPx step 2) {
                for (dx in -maxSearchShiftPx..maxSearchShiftPx step 2) {
                    var sad = 0L
                    var y = maxSearchShiftPx
                    while (y < height - maxSearchShiftPx) {
                        var x = maxSearchShiftPx
                        while (x < width - maxSearchShiftPx) {
                            val pRef = ref[y * width + x]
                            val pCur = cur[(y + dy) * width + (x + dx)]
                            val lRef = ((pRef ushr 16) and 0xFF) + ((pRef ushr 8) and 0xFF) * 2 + (pRef and 0xFF)
                            val lCur = ((pCur ushr 16) and 0xFF) + ((pCur ushr 8) and 0xFF) * 2 + (pCur and 0xFF)
                            sad += kotlin.math.abs(lRef - lCur)
                            x += step
                        }
                        y += step
                    }
                    if (sad < bestSad) {
                        bestSad = sad
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }

            // Ghost-rejecting robust merge: reject pixels with strong motion difference
            for (y in 0 until height) {
                val sy = (y + bestDy).coerceIn(0, height - 1)
                val rowOff = y * width
                val sRowOff = sy * width
                for (x in 0 until width) {
                    val sx = (x + bestDx).coerceIn(0, width - 1)
                    val pRef = ref[rowOff + x]
                    val pCur = cur[sRowOff + sx]
                    val r0 = (pRef ushr 16) and 0xFF
                    val g0 = (pRef ushr 8) and 0xFF
                    val b0 = pRef and 0xFF
                    val r1 = (pCur ushr 16) and 0xFF
                    val g1 = (pCur ushr 8) and 0xFF
                    val b1 = pCur and 0xFF
                    val diff = kotlin.math.abs(r0 - r1) + kotlin.math.abs(g0 - g1) + kotlin.math.abs(b0 - b1)
                    if (diff < 68) {
                        accR[rowOff + x] += r1
                        accG[rowOff + x] += g1
                        accB[rowOff + x] += b1
                        weights[rowOff + x] += 1
                    }
                }
            }
        }

        val out = IntArray(n)
        for (i in 0 until n) {
            val w = weights[i].coerceAtLeast(1)
            val r = (accR[i].toFloat() / w).roundToInt().coerceIn(0, 255)
            val g = (accG[i].toFloat() / w).roundToInt().coerceIn(0, 255)
            val b = (accB[i].toFloat() / w).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }
}
