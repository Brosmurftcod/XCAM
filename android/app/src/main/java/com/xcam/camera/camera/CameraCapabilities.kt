package com.xcam.camera.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager as AndroidCameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.DynamicRangeProfiles
import android.os.Build
import android.util.Range
import android.util.Size
import android.util.SizeF
import kotlin.math.atan
import kotlin.math.hypot

enum class LensRole(val label: String, val nominalMultiplier: Float) {
    ULTRA_WIDE("Ultra-Wide", 0.6f),
    MAIN("Main", 1.0f),
    TELEPHOTO("Telephoto", 3.2f),
    SUPER_TELEPHOTO("Super-Tele", 5.0f),
    FRONT("Front", 1.0f),
    UNKNOWN("Aux", 1.0f)
}

enum class PhysicalAccessMode {
    STANDALONE_CAMERA_ID,
    LOGICAL_SUB_CAMERA,
    RESTRICTED_BY_HAL
}

data class CameraHardwareInfo(
    val cameraId: String,
    val parentLogicalId: String?,
    val accessMode: PhysicalAccessMode,
    val isLogicalMultiCamera: Boolean,
    val physicalCameraIds: Set<String>,
    val lensFacing: Int,
    val role: LensRole,
    val hardwareLevel: String,
    val focalLengthsMm: List<Float>,
    val primaryFocalLengthMm: Float,
    val sensorSizeMm: SizeF?,
    val focalLength35mmEq: Float,
    val horizontalFovDeg: Float,
    val apertures: List<Float>,
    val maxDigitalZoom: Float,
    val zoomRatioRange: Range<Float>,
    val supportsOis: Boolean,
    val availableOisModes: List<Int>,
    val supportsEis: Boolean,
    val supportsPreviewStabilization: Boolean,
    val availableVideoStabModes: List<Int>,
    val supportsRaw: Boolean,
    val supportsHeif: Boolean,
    val supportsTenBitHdr: Boolean,
    val supportedDynamicRanges: List<String>,
    val supportsUltraHighRes: Boolean,
    val supportsManualSensor: Boolean,
    val supportsManualPostProcessing: Boolean,
    val isoRange: Range<Int>?,
    val exposureTimeRangeNs: Range<Long>?,
    val minFocusDistanceDiopters: Float,
    val exposureCompRange: Range<Int>,
    val exposureCompStep: Float,
    val sensorOrientation: Int,
    val timestampSource: String,
    val jpegSizes: List<Size>,
    val yuvSizes: List<Size>,
    val rawSizes: List<Size>,
    val fpsRanges: List<Range<Int>>,
    val maxResolutionSizes: List<Size>,
    val readoutTimestampSupported: Boolean
) {
    val isRear: Boolean get() = lensFacing == CameraCharacteristics.LENS_FACING_BACK
    val isFixedFocus: Boolean get() = minFocusDistanceDiopters <= 0f
}

data class DeviceCameraReport(
    val deviceModel: String,
    val deviceBoard: String,
    val androidVersion: String,
    val apiLevel: Int,
    val topLevelCameraIds: List<String>,
    val allCameras: List<CameraHardwareInfo>,
    val concurrentCameraSets: List<Set<String>>,
    val resolvedUltraWide: CameraHardwareInfo?,
    val ultraWideRestrictionReason: String?,
    val resolvedMain: CameraHardwareInfo?,
    val resolvedTelephoto: CameraHardwareInfo?,
    val resolvedFront: CameraHardwareInfo?
) {
    fun toDiagnosticJson(): String = buildString {
        appendLine("{")
        appendLine("  \"model\": \"$deviceModel\",")
        appendLine("  \"board\": \"$deviceBoard\",")
        appendLine("  \"android\": \"$androidVersion\",")
        appendLine("  \"apiLevel\": $apiLevel,")
        appendLine("  \"topLevelIds\": ${topLevelCameraIds.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }},")
        appendLine("  \"ultraWideResolvedId\": ${resolvedUltraWide?.cameraId?.let { "\"$it\"" } ?: "null"},")
        appendLine("  \"ultraWideAccessMode\": ${resolvedUltraWide?.accessMode?.let { "\"$it\"" } ?: "null"},")
        appendLine("  \"ultraWideRestriction\": ${ultraWideRestrictionReason?.let { "\"${it.replace("\"", "\\\"")}\"" } ?: "null"},")
        appendLine("  \"cameras\": [")
        allCameras.forEachIndexed { idx, cam ->
            append("    {\"id\":\"${cam.cameraId}\",\"parent\":${cam.parentLogicalId?.let { "\"$it\"" } ?: "null"},")
            append("\"role\":\"${cam.role}\",\"access\":\"${cam.accessMode}\",\"level\":\"${cam.hardwareLevel}\",")
            append("\"flMm\":${cam.primaryFocalLengthMm},\"fl35Eq\":${"%.1f".format(cam.focalLength35mmEq)},")
            append("\"fovDeg\":${"%.1f".format(cam.horizontalFovDeg)},\"ois\":${cam.supportsOis},")
            append("\"eis\":${cam.supportsEis},\"raw\":${cam.supportsRaw},\"hdr10\":${cam.supportsTenBitHdr},")
            append("\"maxZoom\":${cam.maxDigitalZoom},\"ts\":\"${cam.timestampSource}\"}")
            appendLine(if (idx < allCameras.lastIndex) "," else "")
        }
        appendLine("  ]")
        appendLine("}")
    }
}

object CameraCapabilities {
    private const val FULL_FRAME_DIAGONAL_MM = 43.266615f

    fun inspectAll(context: Context): DeviceCameraReport {
        val sysManager = context.getSystemService(Context.CAMERA_SERVICE) as AndroidCameraManager
        val topIds = runCatching { sysManager.cameraIdList.toList() }.getOrDefault(emptyList())
        val discovered = mutableListOf<CameraHardwareInfo>()
        val seenKeys = mutableSetOf<String>()

        for (id in topIds) {
            val chars = runCatching { sysManager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val info = parseCharacteristics(id, null, PhysicalAccessMode.STANDALONE_CAMERA_ID, chars)
            if (seenKeys.add("standalone:$id")) {
                discovered += info
            }
            if (info.isLogicalMultiCamera) {
                for (physId in info.physicalCameraIds) {
                    if (physId == id) continue
                    val physChars = runCatching { sysManager.getCameraCharacteristics(physId) }.getOrNull() ?: continue
                    val mode = if (topIds.contains(physId)) {
                        PhysicalAccessMode.STANDALONE_CAMERA_ID
                    } else {
                        PhysicalAccessMode.LOGICAL_SUB_CAMERA
                    }
                    val key = "${if (mode == PhysicalAccessMode.STANDALONE_CAMERA_ID) "standalone" else "sub:$id"}:$physId"
                    if (seenKeys.add(key)) {
                        discovered += parseCharacteristics(
                            cameraId = physId,
                            parentLogicalId = if (mode == PhysicalAccessMode.LOGICAL_SUB_CAMERA) id else null,
                            accessMode = mode,
                            chars = physChars
                        )
                    }
                }
            }
        }

        val rearPhysical = discovered.filter { it.isRear && !it.isLogicalMultiCamera }
        val rearStandaloneLogical = discovered.filter { it.isRear && it.isLogicalMultiCamera }

        // Strict Ultra-wide selection: NEVER pick a Main (>= 19mm eq) or logical camera
        val ultraWideCandidates = rearPhysical
            .filter { it.focalLength35mmEq in 8f..18.5f || it.horizontalFovDeg >= 98f }
            .sortedWith(
                compareBy<CameraHardwareInfo> { it.accessMode != PhysicalAccessMode.STANDALONE_CAMERA_ID }
                    .thenBy { it.focalLength35mmEq }
            )
        val resolvedUw = ultraWideCandidates.firstOrNull()
        val uwRestriction = if (resolvedUw == null) {
            "No physical rear Ultra-wide sensor (<= 18.5mm eq. / >= 98° FOV) was exposed by Camera2. " +
                "HyperOS may restrict auxiliary physical camera IDs for third-party packages. " +
                "Found rear physical IDs: ${rearPhysical.joinToString { "${it.cameraId}(${"%.1f".format(it.focalLength35mmEq)}mm)" }.ifEmpty { "none" }}."
        } else null

        val resolvedMain = rearPhysical
            .filter { it.focalLength35mmEq in 19f..35f }
            .sortedBy { kotlin.math.abs(it.focalLength35mmEq - 23f) }
            .firstOrNull()
            ?: rearStandaloneLogical.firstOrNull()
            ?: discovered.firstOrNull { it.isRear }

        val resolvedTele = rearPhysical
            .filter { it.focalLength35mmEq > 45f }
            .sortedBy { kotlin.math.abs(it.focalLength35mmEq - 75f) }
            .firstOrNull()

        val resolvedFront = discovered.firstOrNull {
            it.lensFacing == CameraCharacteristics.LENS_FACING_FRONT
        }

        val concurrentSets = runCatching { sysManager.concurrentCameraIds.toList() }.getOrDefault(emptyList())

        return DeviceCameraReport(
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
            deviceBoard = Build.DEVICE,
            androidVersion = Build.VERSION.RELEASE,
            apiLevel = Build.VERSION.SDK_INT,
            topLevelCameraIds = topIds,
            allCameras = discovered,
            concurrentCameraSets = concurrentSets,
            resolvedUltraWide = resolvedUw,
            ultraWideRestrictionReason = uwRestriction,
            resolvedMain = resolvedMain,
            resolvedTelephoto = resolvedTele,
            resolvedFront = resolvedFront
        )
    }

    private fun parseCharacteristics(
        cameraId: String,
        parentLogicalId: String?,
        accessMode: PhysicalAccessMode,
        chars: CameraCharacteristics
    ): CameraHardwareInfo {
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet() ?: emptySet()
        val isLogical = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
        val physicalIds = runCatching { chars.physicalCameraIds }.getOrDefault(emptySet())
        val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_BACK
        val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList() ?: emptyList()
        val primaryFl = focalLengths.firstOrNull() ?: 0f
        val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)

        val eq35 = if (primaryFl > 0f && sensorSize != null && sensorSize.width > 0f && sensorSize.height > 0f) {
            val diag = hypot(sensorSize.width.toDouble(), sensorSize.height.toDouble()).toFloat()
            primaryFl * (FULL_FRAME_DIAGONAL_MM / diag)
        } else {
            24f
        }

        val hFov = if (primaryFl > 0f && sensorSize != null && sensorSize.width > 0f) {
            Math.toDegrees(2.0 * atan((sensorSize.width / (2.0 * primaryFl)))).toFloat()
        } else {
            0f
        }

        val role = classifyRole(facing, eq35, hFov)
        val hwLevel = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "UNKNOWN"
        }

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toList() ?: emptyList()
        val videoStabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList() ?: emptyList()
        val configMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val maxResMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)

        val supportsTenBit = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT)
        val drProfiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
        val drNames = drProfiles?.supportedProfiles?.map { profile ->
            when (profile) {
                DynamicRangeProfiles.STANDARD -> "SDR"
                DynamicRangeProfiles.HLG10 -> "HLG10"
                DynamicRangeProfiles.HDR10 -> "HDR10"
                DynamicRangeProfiles.HDR10_PLUS -> "HDR10+"
                DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF -> "DV10_REF"
                DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM -> "DV10_OEM"
                else -> "PROFILE_$profile"
            }
        } ?: listOf("SDR")

        val tsSource = when (chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)) {
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME -> "REALTIME"
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN -> "UNKNOWN"
            else -> "OTHER"
        }

        val readoutSupported = runCatching {
            chars.get(CameraCharacteristics.SENSOR_READOUT_TIMESTAMP) ==
                CameraMetadata.SENSOR_READOUT_TIMESTAMP_HARDWARE
        }.getOrDefault(false)

        val zoomRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            ?: Range(1f, chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f)

        return CameraHardwareInfo(
            cameraId = cameraId,
            parentLogicalId = parentLogicalId,
            accessMode = accessMode,
            isLogicalMultiCamera = isLogical,
            physicalCameraIds = physicalIds,
            lensFacing = facing,
            role = role,
            hardwareLevel = hwLevel,
            focalLengthsMm = focalLengths,
            primaryFocalLengthMm = primaryFl,
            sensorSizeMm = sensorSize,
            focalLength35mmEq = eq35,
            horizontalFovDeg = hFov,
            apertures = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList() ?: emptyList(),
            maxDigitalZoom = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f,
            zoomRatioRange = zoomRange,
            supportsOis = oisModes.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON),
            availableOisModes = oisModes,
            supportsEis = videoStabModes.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON),
            supportsPreviewStabilization = videoStabModes.contains(
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
            ),
            availableVideoStabModes = videoStabModes,
            supportsRaw = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW),
            supportsHeif = configMap?.outputFormats?.contains(ImageFormat.HEIC) == true,
            supportsTenBitHdr = supportsTenBit,
            supportedDynamicRanges = drNames,
            supportsUltraHighRes = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR),
            supportsManualSensor = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR),
            supportsManualPostProcessing = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING),
            isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE),
            exposureTimeRangeNs = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE),
            minFocusDistanceDiopters = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            exposureCompRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0),
            exposureCompStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f,
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            timestampSource = tsSource,
            jpegSizes = configMap?.getOutputSizes(ImageFormat.JPEG)?.sortedByDescending { it.width * it.height } ?: emptyList(),
            yuvSizes = configMap?.getOutputSizes(ImageFormat.YUV_420_888)?.sortedByDescending { it.width * it.height } ?: emptyList(),
            rawSizes = configMap?.getOutputSizes(ImageFormat.RAW_SENSOR)?.sortedByDescending { it.width * it.height } ?: emptyList(),
            fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList() ?: emptyList(),
            maxResolutionSizes = maxResMap?.getOutputSizes(ImageFormat.JPEG)?.sortedByDescending { it.width * it.height } ?: emptyList(),
            readoutTimestampSupported = readoutSupported
        )
    }

    private fun classifyRole(facing: Int, eq35mm: Float, hFovDeg: Float): LensRole {
        if (facing == CameraCharacteristics.LENS_FACING_FRONT) return LensRole.FRONT
        return when {
            eq35mm in 8f..18.5f || hFovDeg >= 98f -> LensRole.ULTRA_WIDE
            eq35mm in 19f..38f -> LensRole.MAIN
            eq35mm in 39f..105f -> LensRole.TELEPHOTO
            eq35mm > 105f -> LensRole.SUPER_TELEPHOTO
            else -> LensRole.UNKNOWN
        }
    }
}
