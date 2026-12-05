package com.xcam.camera.camera

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Discovers and manages all physical and logical cameras exposed by the device.
 * Never fakes physical lens switching or silently substitutes a different sensor.
 */
class PhysicalCameraManager(private val context: Context) {

    private val _report = MutableStateFlow<DeviceCameraReport?>(null)
    val report: StateFlow<DeviceCameraReport?> = _report.asStateFlow()

    private val _activeCamera = MutableStateFlow<CameraHardwareInfo?>(null)
    val activeCamera: StateFlow<CameraHardwareInfo?> = _activeCamera.asStateFlow()

    private val _isLensLocked = MutableStateFlow(false)
    val isLensLocked: StateFlow<Boolean> = _isLensLocked.asStateFlow()

    fun refreshCapabilities(): DeviceCameraReport {
        val inspected = CameraCapabilities.inspectAll(context)
        _report.value = inspected
        if (_activeCamera.value == null) {
            _activeCamera.value = inspected.resolvedMain ?: inspected.allCameras.firstOrNull()
        }
        return inspected
    }

    fun getAccessibleRearLenses(): List<CameraHardwareInfo> {
        val current = _report.value ?: refreshCapabilities()
        return listOfNotNull(
            current.resolvedUltraWide,
            current.resolvedMain,
            current.resolvedTelephoto
        ).distinctBy { "${it.parentLogicalId}:${it.cameraId}" }
    }

    fun selectLens(target: CameraHardwareInfo, forceUnlock: Boolean = false): Result<CameraHardwareInfo> {
        if (_isLensLocked.value && !forceUnlock) {
            return Result.failure(
                IllegalStateException(
                    "Physical lens selection is locked (active: ${_activeCamera.value?.role?.label}). " +
                        "Disable Horizon Lock 360° before switching lenses."
                )
            )
        }
        _activeCamera.value = target
        return Result.success(target)
    }

    fun selectByRole(role: LensRole): Result<CameraHardwareInfo> {
        val current = _report.value ?: refreshCapabilities()
        val match = when (role) {
            LensRole.ULTRA_WIDE -> current.resolvedUltraWide
            LensRole.MAIN -> current.resolvedMain
            LensRole.TELEPHOTO -> current.resolvedTelephoto
            LensRole.FRONT -> current.resolvedFront
            else -> null
        } ?: return Result.failure(
            UnsupportedOperationException(
                if (role == LensRole.ULTRA_WIDE && current.ultraWideRestrictionReason != null) {
                    current.ultraWideRestrictionReason
                } else {
                    "Physical ${role.label} camera is not exposed by Camera2 on this device."
                }
            )
        )
        return selectLens(match)
    }

    fun toggleFrontRear(): Result<CameraHardwareInfo> {
        val current = _activeCamera.value
        val nextRole = if (current?.isRear == true) LensRole.FRONT else LensRole.MAIN
        return selectByRole(nextRole)
    }

    fun setLensLocked(locked: Boolean) {
        _isLensLocked.value = locked
    }

    /**
     * Smart lens recommendation based on requested magnification.
     * Always disabled while lens lock (Horizon Lock 360°) is active.
     */
    fun resolveBestLensForZoom(requestedZoom: Float, lowLightLuxWarning: Boolean = false): CameraHardwareInfo? {
        if (_isLensLocked.value) return _activeCamera.value
        val rep = _report.value ?: return null
        return when {
            requestedZoom < 0.99f && rep.resolvedUltraWide != null -> rep.resolvedUltraWide
            requestedZoom >= 3.0f && rep.resolvedTelephoto != null && !lowLightLuxWarning -> rep.resolvedTelephoto
            else -> rep.resolvedMain ?: rep.allCameras.firstOrNull { it.isRear }
        }
    }
}
