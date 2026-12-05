package com.xcam.camera.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager as AndroidCameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import com.xcam.camera.imaging.ComputationalPhotography
import com.xcam.camera.imaging.FrameMetrics
import com.xcam.camera.imaging.ShootingMode
import com.xcam.camera.stabilization.HorizonLockEngine
import com.xcam.camera.stabilization.HorizonLockLevel
import com.xcam.camera.stabilization.HybridStabilizationMode
import com.xcam.camera.stabilization.StabilizationEngine
import com.xcam.camera.tracking.SubjectTrackingEngine
import com.xcam.camera.zoom.ZoomEngine
import com.xcam.camera.zoom.ZoomState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FlashMode(val label: String) {
    OFF("Off"),
    AUTO("Auto"),
    ON("On"),
    TORCH("Torch")
}

data class ProControlsState(
    val manualExposure: Boolean = false,
    val iso: Int = 100,
    val shutterSpeedNs: Long = 10_000_000L, // 1/100s
    val manualFocus: Boolean = false,
    val focusDistanceDiopters: Float = 0f,
    val wbMode: Int = CameraMetadata.CONTROL_AWB_MODE_AUTO,
    val evCompensationSteps: Int = 0,
    val captureRawDng: Boolean = false,
    val showHistogram: Boolean = true,
    val showFocusPeaking: Boolean = false,
    val showZebra: Boolean = false
)

/**
 * Primary Camera2 orchestration engine uniting hardware access, Pro controls,
 * RAW DNG / JPEG / HEIF still capture, ZoomEngine, StabilizationEngine,
 * HorizonLockEngine, and live luma analysis.
 */
class CameraEngine(
    private val context: Context,
    val physicalCameraManager: PhysicalCameraManager,
    val cameraManager: CameraManager,
    val ultraWideController: UltraWideCameraController,
    val horizonLockEngine: HorizonLockEngine,
    val stabilizationEngine: StabilizationEngine,
    val zoomEngine: ZoomEngine,
    val trackingEngine: SubjectTrackingEngine,
    val computationalPhoto: ComputationalPhotography
) {
    private val sysCameraManager = context.getSystemService(Context.CAMERA_SERVICE) as AndroidCameraManager

    private var previewSurface: Surface? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var analysisReader: ImageReader? = null
    private var lastCaptureResult: TotalCaptureResult? = null
    private var lastAnalysisTimeMs = 0L

    private val _mode = MutableStateFlow(ShootingMode.PHOTO)
    val mode: StateFlow<ShootingMode> = _mode.asStateFlow()

    private val _flashMode = MutableStateFlow(FlashMode.OFF)
    val flashMode: StateFlow<FlashMode> = _flashMode.asStateFlow()

    private val _hdrEnabled = MutableStateFlow(true)
    val hdrEnabled: StateFlow<Boolean> = _hdrEnabled.asStateFlow()

    private val _aiEnabled = MutableStateFlow(true)
    val aiEnabled: StateFlow<Boolean> = _aiEnabled.asStateFlow()

    private val _proState = MutableStateFlow(ProControlsState())
    val proState: StateFlow<ProControlsState> = _proState.asStateFlow()

    private val _zoomState = MutableStateFlow(ZoomState())
    val zoomState: StateFlow<ZoomState> = _zoomState.asStateFlow()

    private val _frameMetrics = MutableStateFlow<FrameMetrics?>(null)
    val frameMetrics: StateFlow<FrameMetrics?> = _frameMetrics.asStateFlow()

    private val _activeStabMode = MutableStateFlow(HybridStabilizationMode.OFF)
    val activeStabMode: StateFlow<HybridStabilizationMode> = _activeStabMode.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _lastSavedPhotoUri = MutableStateFlow<Uri?>(null)
    val lastSavedPhotoUri: StateFlow<Uri?> = _lastSavedPhotoUri.asStateFlow()

    private var currentPreviewBuilder: CaptureRequest.Builder? = null

    fun setMode(newMode: ShootingMode) {
        _mode.value = newMode
        if (!newMode.supportsHorizonLock && horizonLockEngine.telemetry.value.level != HorizonLockLevel.OFF) {
            horizonLockEngine.setLevel(HorizonLockLevel.OFF)
        }
    }

    fun cycleFlash() {
        val values = FlashMode.entries
        _flashMode.value = values[(values.indexOf(_flashMode.value) + 1) % values.size]
        updateRepeatingRequest()
    }

    fun toggleHdr() {
        _hdrEnabled.value = !_hdrEnabled.value
        updateRepeatingRequest()
    }

    fun toggleAi() {
        _aiEnabled.value = !_aiEnabled.value
    }

    fun updateProState(transform: (ProControlsState) -> ProControlsState) {
        _proState.value = transform(_proState.value)
        updateRepeatingRequest()
    }

    fun setZoom(requestedZoom: Float) {
        val active = physicalCameraManager.activeCamera.value ?: return
        val rep = physicalCameraManager.report.value
        val state = zoomEngine.computeZoomState(
            requestedZoom = requestedZoom,
            activeCamera = active,
            hasUltraWide = rep?.resolvedUltraWide != null,
            hasTelephoto = rep?.resolvedTelephoto != null
        )
        _zoomState.value = state
        updateRepeatingRequest()
    }

    suspend fun startPreview(
        surface: Surface,
        encoderSurface: Surface? = null,
        onFrameTimestamp: ((Long) -> Unit)? = null
    ): Result<Unit> = runCatching {
        previewSurface = surface
        val info = physicalCameraManager.activeCamera.value
            ?: physicalCameraManager.refreshCapabilities().resolvedMain
            ?: error("No accessible Camera2 sensors found on this device.")

        releaseReaders()

        val captureSize = selectStillSize(info)
        val useHeif = info.supportsHeif && !_proState.value.captureRawDng
        val stillFormat = if (useHeif) ImageFormat.HEIC else ImageFormat.JPEG

        jpegReader = ImageReader.newInstance(captureSize.width, captureSize.height, stillFormat, 3).apply {
            setOnImageAvailableListener({ reader ->
                val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                val ext = if (stillFormat == ImageFormat.HEIC) "heic" else "jpg"
                val mime = if (stillFormat == ImageFormat.HEIC) "image/heic" else "image/jpeg"
                saveEncodedImage(img, ext, mime)
            }, cameraManager.handler)
        }

        if (info.supportsRaw && info.rawSizes.isNotEmpty()) {
            val rs = info.rawSizes.first()
            rawReader = ImageReader.newInstance(rs.width, rs.height, ImageFormat.RAW_SENSOR, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                    saveRawDng(img, info)
                }, cameraManager.handler)
            }
        }

        // Low-overhead YUV analysis stream for histogram, zebra, focus peaking, optical flow & tracking
        analysisReader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                processAnalysisImage(img)
                img.close()
            }, cameraManager.handler)
        }

        val device = cameraManager.openCamera(
            info = info,
            onDisconnected = { _statusMessage.value = "Camera ${info.cameraId} disconnected" },
            onError = { code -> _statusMessage.value = "Camera2 error $code on sensor ${info.cameraId}" }
        )

        val surfaces = buildList {
            add(surface)
            encoderSurface?.let { add(it) }
            jpegReader?.surface?.let { add(it) }
            if (_mode.value == ShootingMode.PRO && _proState.value.captureRawDng) {
                rawReader?.surface?.let { add(it) }
            }
            analysisReader?.surface?.let { add(it) }
        }

        cameraManager.createSession(device, info, surfaces)

        val template = if (_mode.value.isVideo) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
        val builder = device.createCaptureRequest(template).apply {
            addTarget(surface)
            encoderSurface?.let { addTarget(it) }
            analysisReader?.surface?.let { addTarget(it) }
        }
        currentPreviewBuilder = builder

        applyControlsToBuilder(builder, info)

        cameraManager.setRepeatingRequest(
            builder.build(),
            object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    lastCaptureResult = result
                    result.get(CaptureResult.SENSOR_TIMESTAMP)?.let { ts ->
                        onFrameTimestamp?.invoke(ts)
                    }
                }
            }
        )
        _statusMessage.value = null
    }.onFailure { err ->
        _statusMessage.value = err.message ?: "Failed to start Camera2 preview"
    }

    fun updateRepeatingRequest() {
        val builder = currentPreviewBuilder ?: return
        val info = cameraManager.activeHardwareInfo ?: return
        applyControlsToBuilder(builder, info)
        runCatching {
            cameraManager.setRepeatingRequest(builder.build(), null)
        }
    }

    fun captureStillPhoto() {
        val device = cameraManager.currentDevice ?: return
        val info = cameraManager.activeHardwareInfo ?: return
        val stillSurface = jpegReader?.surface ?: return

        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(stillSurface)
            if (_mode.value == ShootingMode.PRO && _proState.value.captureRawDng && info.supportsRaw) {
                rawReader?.surface?.let { addTarget(it) }
            }
            set(CaptureRequest.JPEG_QUALITY, 96.toByte())
            set(CaptureRequest.JPEG_ORIENTATION, info.sensorOrientation)
        }
        applyControlsToBuilder(builder, info)

        runCatching {
            cameraManager.capture(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        lastCaptureResult = result
                    }
                }
            )
        }.onFailure { _statusMessage.value = "Capture failed: ${it.message}" }
    }

    private fun applyControlsToBuilder(builder: CaptureRequest.Builder, info: CameraHardwareInfo) {
        val hlConfig = horizonLockEngine.getActiveStreamConfig()
        val isHorizonActive = horizonLockEngine.telemetry.value.level != HorizonLockLevel.OFF && hlConfig != null

        if (isHorizonActive && hlConfig != null) {
            ultraWideController.applyCaptureRequestOverrides(builder, hlConfig)
            _activeStabMode.value = HybridStabilizationMode.HORIZON_LOCK_UW
        } else {
            val stab = stabilizationEngine.selectBestMode(
                info = info,
                isHorizonLockActive = false,
                isVideoMode = _mode.value.isVideo,
                userEnabled = true
            )
            _activeStabMode.value = stab
            stabilizationEngine.applyToRequest(builder, info, stab)

            val hwZoom = _zoomState.value.hardwareZoomRatio.coerceIn(
                info.zoomRatioRange.lower,
                info.zoomRatioRange.upper
            )
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, hwZoom)
        }

        val pro = _proState.value
        if (_mode.value == ShootingMode.PRO && pro.manualExposure && info.supportsManualSensor) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            info.isoRange?.let { r ->
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, pro.iso.coerceIn(r.lower, r.upper))
            }
            info.exposureTimeRangeNs?.let { r ->
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, pro.shutterSpeedNs.coerceIn(r.lower, r.upper))
            }
        } else {
            val aeMode = when (_flashMode.value) {
                FlashMode.OFF, FlashMode.TORCH -> CameraMetadata.CONTROL_AE_MODE_ON
                FlashMode.AUTO -> CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH
                FlashMode.ON -> CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (_flashMode.value == FlashMode.TORCH) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF
            )
            val ev = pro.evCompensationSteps.coerceIn(info.exposureCompRange.lower, info.exposureCompRange.upper)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
        }

        if (_mode.value == ShootingMode.PRO && pro.manualFocus && !info.isFixedFocus) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            builder.set(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                pro.focusDistanceDiopters.coerceIn(0f, info.minFocusDistanceDiopters)
            )
        } else if (!info.isFixedFocus) {
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                if (_mode.value.isVideo) CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
        }

        builder.set(CaptureRequest.CONTROL_AWB_MODE, pro.wbMode)

        // Apply subject tracking AF/AE region if locked
        runCatching {
            val chars = sysCameraManager.getCameraCharacteristics(info.cameraId)
            val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            if (activeArray != null) {
                trackingEngine.toMeteringRectangle(activeArray)?.let { rect ->
                    builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(rect))
                    builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(rect))
                }
            }
        }
    }

    private fun processAnalysisImage(img: Image) {
        val now = System.currentTimeMillis()
        if (now - lastAnalysisTimeMs < 66L) return // ~15 Hz lightweight analysis
        lastAnalysisTimeMs = now

        val yPlane = img.planes[0]
        val buf = yPlane.buffer
        val w = img.width
        val h = img.height
        val rowStride = yPlane.rowStride
        val luma = ByteArray(w * h)
        if (rowStride == w) {
            buf.get(luma)
        } else {
            for (r in 0 until h) {
                buf.position(r * rowStride)
                buf.get(luma, r * w, w)
            }
        }

        if (_aiEnabled.value || _proState.value.showHistogram || _proState.value.showZebra || _proState.value.showFocusPeaking) {
            _frameMetrics.value = computationalPhoto.analyzeLumaFrame(luma, w, h)
        }
        if (trackingEngine.subject.value.isLocked) {
            trackingEngine.updateFromLumaFrame(luma, w, h)
        }
    }

    private fun selectStillSize(info: CameraHardwareInfo): Size {
        if (_mode.value == ShootingMode.HIGH_RES && info.maxResolutionSizes.isNotEmpty()) {
            return info.maxResolutionSizes.first()
        }
        return info.jpegSizes.firstOrNull() ?: Size(4000, 3000)
    }

    private fun saveEncodedImage(image: Image, ext: String, mime: String) {
        try {
            val buf = image.planes[0].buffer
            val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "XCAM_$stamp.$ext")
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/XCAM")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                _lastSavedPhotoUri.value = uri
            }
        } finally {
            image.close()
        }
    }

    private fun saveRawDng(image: Image, info: CameraHardwareInfo) {
        try {
            val result = lastCaptureResult ?: return
            val chars = sysCameraManager.getCameraCharacteristics(info.cameraId)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "XCAM_RAW_$stamp.dng")
                put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/XCAM")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            context.contentResolver.openOutputStream(uri)?.use { out ->
                DngCreator(chars, result).use { creator ->
                    creator.writeImage(out, image)
                }
            }
            _lastSavedPhotoUri.value = uri
        } finally {
            image.close()
        }
    }

    private fun releaseReaders() {
        runCatching { jpegReader?.close() }
        runCatching { rawReader?.close() }
        runCatching { analysisReader?.close() }
        jpegReader = null
        rawReader = null
        analysisReader = null
    }

    fun release() {
        horizonLockEngine.stop()
        cameraManager.closeCamera()
        releaseReaders()
        cameraManager.stopBackgroundThread()
    }
}
