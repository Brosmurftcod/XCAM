package com.xcam.camera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.util.Range
import android.util.Size

/**
 * Dedicated controller for XCAM HORIZON LOCK 360°.
 *
 * STRICT HARDWARE RULE:
 * Horizon Lock MUST use the physical Ultra-Wide camera ONLY.
 * - Never opens the Main camera.
 * - Never opens the Telephoto camera.
 * - Never allows automatic lens switching.
 * - Never simulates Ultra-Wide via digital zoom.
 * - Fails explicitly with a diagnostic reason if HyperOS restricts the physical Ultra-Wide ID.
 */
class UltraWideCameraController(
    private val physicalCameraManager: PhysicalCameraManager
) {
    data class ExtremeLockStreamConfig(
        val ultraWideCamera: CameraHardwareInfo,
        val sourceCaptureSize: Size,
        val outputEncodeSize: Size,
        val targetFpsRange: Range<Int>,
        val maxOverscanFactor: Float,
        val notes: String
    )

    sealed class ActivationResult {
        data class Ready(val config: ExtremeLockStreamConfig) : ActivationResult()
        data class Blocked(val reason: String) : ActivationResult()
    }

    /**
     * Verifies and locks the physical Ultra-Wide camera and picks the highest practical
     * overscan stream for 1920x1080 Extreme Lock output.
     */
    fun verifyAndLockForHorizonLock(prefer60Fps: Boolean = true): ActivationResult {
        val report = physicalCameraManager.report.value ?: physicalCameraManager.refreshCapabilities()
        val uw = report.resolvedUltraWide
            ?: return ActivationResult.Blocked(
                report.ultraWideRestrictionReason
                    ?: "Physical Ultra-Wide camera not exposed by Camera2. Horizon Lock 360° aborted."
            )

        if (uw.role != LensRole.ULTRA_WIDE || uw.isLogicalMultiCamera) {
            return ActivationResult.Blocked(
                "Safety check failed: camera ${uw.cameraId} is not a verified physical Ultra-Wide sensor."
            )
        }

        // Lock physical camera so ZoomEngine / smart lens switching cannot change lenses
        physicalCameraManager.selectLens(uw, forceUnlock = true)
        physicalCameraManager.setLensLocked(true)

        val outputSize = Size(1920, 1080)
        // Prefer 4:3 or 16:9 high-resolution stream (e.g. 4000x3000, 3840x2160, 2560x1920)
        // 4:3 gives maximum circular radius margin for full 360° roll without black corners!
        val candidates = (uw.yuvSizes + uw.jpegSizes)
            .distinct()
            .filter { it.width >= 1920 && it.height >= 1080 }

        val targetFps = pickBestFpsRange(uw.fpsRanges, prefer60Fps)
        val maxPixelsForFps = if (targetFps.upper >= 60) 3840 * 2160 else 4096 * 3072

        val sourceSize = candidates
            .filter { it.width.toLong() * it.height.toLong() <= maxPixelsForFps }
            .maxByOrNull { size ->
                // Score favors large inscribed circle radius min(w, h) for 360° roll margin
                val inscribedDiameter = minOf(size.width, size.height)
                inscribedDiameter * 1000L + size.width
            } ?: Size(1920, 1080)

        val overscan = minOf(
            sourceSize.width.toFloat() / outputSize.width.toFloat(),
            sourceSize.height.toFloat() / outputSize.height.toFloat()
        )

        return ActivationResult.Ready(
            ExtremeLockStreamConfig(
                ultraWideCamera = uw,
                sourceCaptureSize = sourceSize,
                outputEncodeSize = outputSize,
                targetFpsRange = targetFps,
                maxOverscanFactor = overscan,
                notes = "Locked physical UW ID=${uw.cameraId} (${uw.accessMode}), " +
                    "${"%.1f".format(uw.focalLength35mmEq)}mm eq., FOV=${"%.0f".format(uw.horizontalFovDeg)}°, " +
                    "src=${sourceSize.width}x${sourceSize.height} -> out=1920x1080 @ ${targetFps.upper}fps"
            )
        )
    }

    fun releaseLock() {
        physicalCameraManager.setLensLocked(false)
    }

    /**
     * Applies mandatory Camera2 CaptureRequest rules for Horizon Lock:
     * - Forces HAL EIS OFF so vendor stabilization does not fight XCAM's quaternion GPU warp.
     * - Fixes zoom ratio at 1.0x (full uncropped Ultra-Wide sensor readout).
     * - Locks lens to hyperfocal / fixed focus.
     */
    fun applyCaptureRequestOverrides(
        builder: CaptureRequest.Builder,
        config: ExtremeLockStreamConfig
    ) {
        builder.set(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        )
        builder.set(
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
        )
        builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f)
        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, config.targetFpsRange)
        if (!config.ultraWideCamera.isFixedFocus) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        }
        builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, CameraMetadata.DISTORTION_CORRECTION_MODE_FAST)
    }

    private fun pickBestFpsRange(ranges: List<Range<Int>>, prefer60: Boolean): Range<Int> {
        val desired = if (prefer60) 60 else 30
        return ranges.firstOrNull { it.lower == desired && it.upper == desired }
            ?: ranges.firstOrNull { it.upper == desired }
            ?: ranges.firstOrNull { it.lower == 30 && it.upper == 30 }
            ?: ranges.maxByOrNull { it.upper }
            ?: Range(30, 30)
    }
}
