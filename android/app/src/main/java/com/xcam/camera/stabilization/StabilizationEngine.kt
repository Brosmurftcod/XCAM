package com.xcam.camera.stabilization

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import com.xcam.camera.camera.CameraHardwareInfo
import kotlin.math.abs
import kotlin.math.hypot

enum class HybridStabilizationMode(val label: String) {
    OFF("Off"),
    OIS_ONLY("Hardware OIS"),
    EIS_ONLY("Hardware EIS"),
    PREVIEW_STAB("Preview EIS"),
    HYBRID_OIS_IMU("Hybrid OIS + IMU"),
    HORIZON_LOCK_UW("Ultra-Wide Horizon Lock")
}

data class OpticalFlowEstimate(
    val dxNormalized: Float,
    val dyNormalized: Float,
    val shakeMagnitude: Float,
    val isShaky: Boolean
)

/**
 * Selects compatible Camera2 stabilization controls without assuming OIS and EIS
 * can be activated simultaneously on HyperOS / Qualcomm HAL.
 * Also provides lightweight luminance block-matching optical flow for frame-to-frame alignment.
 */
class StabilizationEngine {

    private var prevLuma: ByteArray? = null
    private var prevW = 0
    private var prevH = 0

    fun selectBestMode(
        info: CameraHardwareInfo,
        isHorizonLockActive: Boolean,
        isVideoMode: Boolean,
        userEnabled: Boolean
    ): HybridStabilizationMode {
        if (isHorizonLockActive) return HybridStabilizationMode.HORIZON_LOCK_UW
        if (!userEnabled) return HybridStabilizationMode.OFF
        return when {
            info.supportsOis && isVideoMode -> HybridStabilizationMode.HYBRID_OIS_IMU
            info.supportsOis -> HybridStabilizationMode.OIS_ONLY
            isVideoMode && info.supportsPreviewStabilization -> HybridStabilizationMode.PREVIEW_STAB
            isVideoMode && info.supportsEis -> HybridStabilizationMode.EIS_ONLY
            else -> HybridStabilizationMode.OFF
        }
    }

    fun applyToRequest(
        builder: CaptureRequest.Builder,
        info: CameraHardwareInfo,
        mode: HybridStabilizationMode
    ) {
        when (mode) {
            HybridStabilizationMode.OFF,
            HybridStabilizationMode.HORIZON_LOCK_UW -> {
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            }
            HybridStabilizationMode.OIS_ONLY,
            HybridStabilizationMode.HYBRID_OIS_IMU -> {
                if (info.supportsOis) {
                    builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
                }
                // Keep HAL EIS OFF when running OIS + custom IMU fusion to prevent HAL conflicts
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            }
            HybridStabilizationMode.PREVIEW_STAB -> {
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                builder.set(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                )
            }
            HybridStabilizationMode.EIS_ONLY -> {
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)
            }
        }
    }

    /**
     * Estimates global inter-frame translation from downsampled Y-plane luminance frames.
     */
    fun estimateOpticalFlow(luma: ByteArray, width: Int, height: Int, searchRadius: Int = 6): OpticalFlowEstimate {
        val previous = prevLuma
        if (previous == null || prevW != width || prevH != height || luma.size < width * height) {
            prevLuma = luma.copyOf()
            prevW = width
            prevH = height
            return OpticalFlowEstimate(0f, 0f, 0f, false)
        }

        val patchStep = (minOf(width, height) / 10).coerceAtLeast(4)
        var bestDx = 0
        var bestDy = 0
        var bestSad = Long.MAX_VALUE

        for (dy in -searchRadius..searchRadius step 2) {
            for (dx in -searchRadius..searchRadius step 2) {
                var sad = 0L
                var y = searchRadius
                while (y < height - searchRadius) {
                    var x = searchRadius
                    while (x < width - searchRadius) {
                        val a = previous[y * width + x].toInt() and 0xFF
                        val b = luma[(y + dy) * width + (x + dx)].toInt() and 0xFF
                        sad += abs(a - b)
                        x += patchStep
                    }
                    y += patchStep
                }
                if (sad < bestSad) {
                    bestSad = sad
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        prevLuma = luma.copyOf()
        val nx = bestDx.toFloat() / width.coerceAtLeast(1)
        val ny = bestDy.toFloat() / height.coerceAtLeast(1)
        val mag = hypot(nx.toDouble(), ny.toDouble()).toFloat()
        return OpticalFlowEstimate(
            dxNormalized = nx,
            dyNormalized = ny,
            shakeMagnitude = mag,
            isShaky = mag > 0.032f
        )
    }

    fun reset() {
        prevLuma = null
    }
}
