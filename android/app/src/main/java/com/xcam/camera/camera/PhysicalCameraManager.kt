package com.xcam.camera.camera

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * Dynamic Xiaomi 14 multi-camera lens manager (Stage 3 upgrade).
 *
 * - Never hardcodes camera IDs.
 * - Computes exact optical zoom transition thresholds from real focalLength35mmEq values.
 * - Applies hysteresis (±0.15x) so zooming near 3.2x does not bounce repeatedly between Main and Telephoto.
 * - Tracks live `CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` so UI always reflects
 *   the actual active physical sensor.
 * - Never silently falls back when physical lens lock (Horizon Lock) is active.
 */
data class LensThresholds(
    val ultraWideOptical: Float = 0.6f,
    val mainOptical: Float = 1.0f,
    val telephotoOptical: Float = 3.2f,
    val hysteresis: Float = 0.15f
)

data class ExposureContinuitySnapshot(
    val evCompensationSteps: Int = 0,
    val awbMode: Int = 1, // CONTROL_AWB_MODE_AUTO
    val lastIso: Int? = null,
    val lastExposureNs: Long? = null
)

class PhysicalCameraManager(private val context: Context) {

    private val _report = MutableStateFlow<DeviceCameraReport?>(null)
    val report: StateFlow<DeviceCameraReport?> = _report.asStateFlow()

    private val _activeCamera = MutableStateFlow<CameraHardwareInfo?>(null)
    val activeCamera: StateFlow<CameraHardwareInfo?> = _activeCamera.asStateFlow()

    private val _activePhysicalIdFromHal = MutableStateFlow<String?>(null)
    val activePhysicalIdFromHal: StateFlow<String?> = _activePhysicalIdFromHal.asStateFlow()

    private val _isLensLocked = MutableStateFlow(false)
    val isLensLocked: StateFlow<Boolean> = _isLensLocked.asStateFlow()

    private val _thresholds = MutableStateFlow(LensThresholds())
    val thresholds: StateFlow<LensThresholds> = _thresholds.asStateFlow()

    @Volatile
    var lastContinuitySnapshot: ExposureContinuitySnapshot = ExposureContinuitySnapshot()

    fun refreshCapabilities(): DeviceCameraReport {
        val inspected = CameraCapabilities.inspectAll(context)
        _report.value = inspected
        _thresholds.value = computeThresholds(inspected)
        if (_activeCamera.value == null) {
            _activeCamera.value = inspected.resolvedMain ?: inspected.allCameras.firstOrNull()
        }
        return inspected
    }

    fun updateActivePhysicalIdFromCaptureResult(physicalId: String?) {
        if (!physicalId.isNullOrBlank() && physicalId != _activePhysicalIdFromHal.value) {
            _activePhysicalIdFromHal.value = physicalId
        }
    }

    fun getAccessibleRearLenses(): List<CameraHardwareInfo> {
        val current = _report.value ?: refreshCapabilities()
        return listOfNotNull(
            current.resolvedUltraWide,
            current.resolvedMain,
            current.resolvedTelephoto
        ).distinctBy { "${it.parentLogicalId}:${it.cameraId}" }
    }

    /**
     * Compact zoom stops derived from the actual hardware on this device.
     * E.g. Xiaomi 14: [0.6x, 1x, 2x, 3.2x, 5x] (no 10-button clutter).
     */
    fun getCompactZoomStops(): List<Float> {
        val rep = _report.value
        val t = _thresholds.value
        return buildList {
            if (rep?.resolvedUltraWide != null) add(roundToOneDecimal(t.ultraWideOptical))
            add(1.0f)
            add(2.0f)
            if (rep?.resolvedTelephoto != null) {
                val tele = roundToOneDecimal(t.telephotoOptical)
                add(tele)
                if (tele < 4.5f) add(5.0f)
            } else {
                add(3.0f)
            }
        }
    }

    fun selectLens(target: CameraHardwareInfo, forceUnlock: Boolean = false): Result<CameraHardwareInfo> {
        if (_isLensLocked.value && !forceUnlock) {
            return Result.failure(
                IllegalStateException(
                    "Physical lens selection is locked (${_activeCamera.value?.role?.label}). " +
                        "Disable Horizon Lock before switching lenses."
                )
            )
        }
        _activeCamera.value = target
        _activePhysicalIdFromHal.value = target.cameraId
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
     * Hysteresis-aware rear lens resolver that forces the real physical telephoto camera
     * on Xiaomi 14 when zooming at/above its true optical ratio (~3.2x), rather than
     * letting the HAL stay stuck cropping the Main lens.
     */
    fun resolveBestLensForZoom(
        requestedZoom: Float,
        forceOpticalTelephoto: Boolean = true,
        lowLightFallbackAllowed: Boolean = false
    ): CameraHardwareInfo? {
        if (_isLensLocked.value) return _activeCamera.value
        val current = _activeCamera.value
        if (current != null && !current.isRear) return current

        val rep = _report.value ?: return current
        val t = _thresholds.value
        val role = LensSwitchPolicy.pickRole(
            requestedZoom = requestedZoom,
            currentRole = current?.role ?: LensRole.MAIN,
            thresholds = t,
            hasUltraWide = rep.resolvedUltraWide != null,
            hasTelephoto = rep.resolvedTelephoto != null && (forceOpticalTelephoto || !lowLightFallbackAllowed)
        )
        return when (role) {
            LensRole.ULTRA_WIDE -> rep.resolvedUltraWide
            LensRole.TELEPHOTO -> rep.resolvedTelephoto
            else -> rep.resolvedMain ?: rep.allCameras.firstOrNull { it.isRear }
        }
    }

    private fun computeThresholds(report: DeviceCameraReport): LensThresholds {
        val mainFl = report.resolvedMain?.focalLength35mmEq?.takeIf { it > 1f } ?: 23f
        val uwFl = report.resolvedUltraWide?.focalLength35mmEq?.takeIf { it > 1f }
        val teleFl = report.resolvedTelephoto?.focalLength35mmEq?.takeIf { it > 1f }

        val uwRatio = if (uwFl != null) (uwFl / mainFl).coerceIn(0.45f, 0.85f) else 0.6f
        val teleRatio = if (teleFl != null) (teleFl / mainFl).coerceIn(2.0f, 6.0f) else 3.2f
        return LensThresholds(
            ultraWideOptical = roundToOneDecimal(uwRatio),
            mainOptical = 1.0f,
            telephotoOptical = roundToOneDecimal(teleRatio),
            hysteresis = 0.15f
        )
    }

    private fun roundToOneDecimal(v: Float): Float = (kotlin.math.round(v * 10f) / 10f)
}

/**
 * Pure JVM-testable lens switching state machine with hysteresis.
 */
object LensSwitchPolicy {
    fun pickRole(
        requestedZoom: Float,
        currentRole: LensRole,
        thresholds: LensThresholds,
        hasUltraWide: Boolean,
        hasTelephoto: Boolean
    ): LensRole {
        val enterUw = 0.94f
        val exitUw = 0.99f
        val enterTele = thresholds.telephotoOptical - 0.05f
        val exitTele = (thresholds.telephotoOptical - thresholds.hysteresis - 0.05f).coerceAtLeast(1.8f)

        return when (currentRole) {
            LensRole.ULTRA_WIDE -> when {
                hasTelephoto && requestedZoom >= enterTele -> LensRole.TELEPHOTO
                hasUltraWide && requestedZoom < exitUw -> LensRole.ULTRA_WIDE
                else -> LensRole.MAIN
            }
            LensRole.TELEPHOTO -> when {
                hasUltraWide && requestedZoom <= enterUw -> LensRole.ULTRA_WIDE
                hasTelephoto && requestedZoom >= exitTele -> LensRole.TELEPHOTO
                else -> LensRole.MAIN
            }
            else -> when {
                hasUltraWide && requestedZoom <= enterUw -> LensRole.ULTRA_WIDE
                hasTelephoto && requestedZoom >= enterTele -> LensRole.TELEPHOTO
                else -> LensRole.MAIN
            }
        }
    }

    /** Computes relative digital zoom multiplier applied inside the selected physical camera. */
    fun relativeZoomForLens(requestedZoom: Float, role: LensRole, thresholds: LensThresholds): Float {
        val base = when (role) {
            LensRole.ULTRA_WIDE -> thresholds.ultraWideOptical
            LensRole.TELEPHOTO -> thresholds.telephotoOptical
            else -> 1.0f
        }.coerceAtLeast(0.1f)
        val ratio = requestedZoom / base
        return if (abs(ratio - 1f) < 0.03f) 1.0f else ratio.coerceAtLeast(1.0f)
    }
}
