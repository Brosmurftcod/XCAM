package com.xcam.camera.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import android.view.Surface
import com.xcam.camera.gpu.HorizonWarpPipeline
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
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FlashMode(val label: String) {
    OFF("Off"),
    AUTO("Auto"),
    ON("On"),
    TORCH("Torch")
}

data class CaptureOptionsState(
    val captureRawDng: Boolean = false,
    val preferHeif: Boolean = false,
    val evCompensationSteps: Int = 0,
    val wbMode: Int = CameraMetadata.CONTROL_AWB_MODE_AUTO
)

/**
 * Refactored Camera2 orchestration engine (Stages 2–8).
 *
 * - Consistent 4:3 / 16:9 / 1:1 aspect ratio for preview, stills (exact center-crop when needed),
 *   and video dimensions.
 * - Routes Ultra-Wide frames through threaded OpenGL ES 3.0 [HorizonWarpPipeline] whenever
 *   Horizon Lock is enabled so BOTH live preview and recorded MP4 video are horizon-leveled.
 * - Tracks `LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID` and dynamic Xiaomi 14 focal-length thresholds
 *   with hysteresis and AE/AWB continuity across lens transitions.
 * - Pre-allocates reusable luma buffer to avoid per-frame GC churn.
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
    private val warpPipeline = HorizonWarpPipeline(horizonLockEngine)

    private var previewSurface: Surface? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var analysisReader: ImageReader? = null
    private var lastCaptureResult: TotalCaptureResult? = null
    private var lastAnalysisTimeMs = 0L
    private var reusableLumaBuffer = ByteArray(320 * 240)
    private var isUsingWarpPipeline = false

    private val _mode = MutableStateFlow(ShootingMode.PHOTO)
    val mode: StateFlow<ShootingMode> = _mode.asStateFlow()

    private val _aspectRatio = MutableStateFlow(AspectRatio.RATIO_4_3)
    val aspectRatio: StateFlow<AspectRatio> = _aspectRatio.asStateFlow()

    private val _previewBufferSize = MutableStateFlow(SizeInt(1920, 1440))
    val previewBufferSize: StateFlow<SizeInt> = _previewBufferSize.asStateFlow()

    private val _flashMode = MutableStateFlow(FlashMode.OFF)
    val flashMode: StateFlow<FlashMode> = _flashMode.asStateFlow()

    private val _hdrEnabled = MutableStateFlow(true)
    val hdrEnabled: StateFlow<Boolean> = _hdrEnabled.asStateFlow()

    private val _options = MutableStateFlow(CaptureOptionsState())
    val options: StateFlow<CaptureOptionsState> = _options.asStateFlow()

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
        if (_mode.value == newMode) return
        _mode.value = newMode
        if (newMode == ShootingMode.VIDEO && _aspectRatio.value == AspectRatio.RATIO_4_3) {
            _aspectRatio.value = AspectRatio.RATIO_16_9
            horizonLockEngine.targetAspectRatio = AspectRatio.RATIO_16_9
        }
        if (!newMode.supportsHorizonLock && horizonLockEngine.telemetry.value.level != HorizonLockLevel.OFF) {
            horizonLockEngine.setLevel(HorizonLockLevel.OFF)
        }
        if (newMode == ShootingMode.VIDEO && (_flashMode.value == FlashMode.AUTO || _flashMode.value == FlashMode.ON)) {
            _flashMode.value = FlashMode.OFF
        }
    }

    fun setAspectRatio(ratio: AspectRatio) {
        if (_aspectRatio.value == ratio) return
        _aspectRatio.value = ratio
        horizonLockEngine.targetAspectRatio = ratio
    }

    fun cycleAspectRatio() {
        setAspectRatio(_aspectRatio.value.next())
    }

    fun cycleFlash() {
        _flashMode.value = if (_mode.value.isVideo) {
            if (_flashMode.value == FlashMode.TORCH) FlashMode.OFF else FlashMode.TORCH
        } else {
            when (_flashMode.value) {
                FlashMode.OFF -> FlashMode.AUTO
                FlashMode.AUTO -> FlashMode.ON
                FlashMode.ON, FlashMode.TORCH -> FlashMode.OFF
            }
        }
        updateRepeatingRequest()
    }

    fun toggleHdr() {
        _hdrEnabled.value = !_hdrEnabled.value
        updateRepeatingRequest()
    }

    fun updateOptions(transform: (CaptureOptionsState) -> CaptureOptionsState) {
        _options.value = transform(_options.value)
        updateRepeatingRequest()
    }

    fun setDisplayRotationDegrees(rotationDeg: Int) {
        horizonLockEngine.displayRotationDeg = rotationDeg
    }

    /**
     * Adjusts zoom with dynamic Xiaomi 14 optical lens thresholds and hysteresis.
     * Returns true if the physical camera changed and a session transition is required.
     */
    fun applyZoom(requestedZoom: Float): Boolean {
        val currentCam = physicalCameraManager.activeCamera.value ?: return false
        val rep = physicalCameraManager.report.value
        val thresholds = physicalCameraManager.thresholds.value

        val targetCam = physicalCameraManager.resolveBestLensForZoom(
            requestedZoom = requestedZoom,
            forceOpticalTelephoto = true
        ) ?: currentCam

        val lensChanged = targetCam.cameraId != currentCam.cameraId ||
            targetCam.parentLogicalId != currentCam.parentLogicalId

        if (lensChanged) {
            // Snapshot AE/AWB continuity before switching physical camera
            physicalCameraManager.lastContinuitySnapshot = ExposureContinuitySnapshot(
                evCompensationSteps = _options.value.evCompensationSteps,
                awbMode = _options.value.wbMode,
                lastIso = lastCaptureResult?.get(CaptureResult.SENSOR_SENSITIVITY),
                lastExposureNs = lastCaptureResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            )
            physicalCameraManager.selectLens(targetCam)
        }

        val state = zoomEngine.computeZoomState(
            requestedZoom = requestedZoom,
            activeCamera = targetCam,
            hasUltraWide = rep?.resolvedUltraWide != null,
            hasTelephoto = rep?.resolvedTelephoto != null,
            ultraWideOptical = thresholds.ultraWideOptical,
            telephotoOptical = thresholds.telephotoOptical
        )
        _zoomState.value = state
        if (!lensChanged) {
            updateRepeatingRequest()
        }
        return lensChanged
    }

    fun updateWarpViewport(width: Int, height: Int) {
        if (isUsingWarpPipeline) {
            warpPipeline.updatePreviewViewport(width, height)
        }
    }

    fun attachLiveEncoderSurface(encoderSurface: Surface?, encW: Int, encH: Int): Boolean {
        if (isUsingWarpPipeline) {
            warpPipeline.setEncoderSurface(encoderSurface, encW, encH)
            return true
        }
        return false
    }

    suspend fun startPreview(
        surface: Surface,
        previewViewW: Int = 1080,
        previewViewH: Int = 1440,
        encoderSurface: Surface? = null,
        encW: Int = 1920,
        encH: Int = 1080
    ): Result<Unit> = runCatching {
        previewSurface = surface
        val info = physicalCameraManager.activeCamera.value
            ?: physicalCameraManager.refreshCapabilities().resolvedMain
            ?: error("No accessible Camera2 sensors found on this device.")

        releaseReaders()
        warpPipeline.stop()
        isUsingWarpPipeline = false

        val hlConfig = horizonLockEngine.getActiveStreamConfig()
        val horizonActive = _mode.value.isVideo &&
            horizonLockEngine.telemetry.value.level != HorizonLockLevel.OFF &&
            hlConfig != null

        val availablePreview = info.yuvSizes.map { SizeInt(it.width, it.height) }
            .ifEmpty { info.jpegSizes.map { SizeInt(it.width, it.height) } }
        val chosenPreview = if (horizonActive && hlConfig != null) {
            SizeInt(hlConfig.sourceCaptureSize.width, hlConfig.sourceCaptureSize.height)
        } else {
            AspectRatioMath.selectBestPreviewSize(availablePreview, _aspectRatio.value, maxLongEdge = 1920)
        }
        _previewBufferSize.value = chosenPreview

        // If Horizon Lock is active, route Camera2 into the OpenGL ES 3.0 warp pipeline!
        val cameraTargetSurface: Surface = if (horizonActive && hlConfig != null) {
            isUsingWarpPipeline = true
            warpPipeline.start(
                previewSurface = surface,
                sourceWidth = hlConfig.sourceCaptureSize.width,
                sourceHeight = hlConfig.sourceCaptureSize.height,
                previewW = previewViewW,
                previewH = previewViewH,
                encoderSurface = encoderSurface,
                encW = encW,
                encH = encH
            )
        } else {
            surface
        }

        if (!_mode.value.isVideo) {
            val availableStill = info.jpegSizes.map { SizeInt(it.width, it.height) }
            val stillSize = AspectRatioMath.selectBestStillSize(availableStill, _aspectRatio.value)
            val useHeif = _options.value.preferHeif && info.supportsHeif && !_options.value.captureRawDng
            val stillFormat = if (useHeif) ImageFormat.HEIC else ImageFormat.JPEG

            jpegReader = ImageReader.newInstance(stillSize.width, stillSize.height, stillFormat, 3).apply {
                setOnImageAvailableListener({ reader ->
                    val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                    val ext = if (stillFormat == ImageFormat.HEIC) "heic" else "jpg"
                    val mime = if (stillFormat == ImageFormat.HEIC) "image/heic" else "image/jpeg"
                    saveEncodedImage(img, ext, mime, _aspectRatio.value)
                }, cameraManager.handler)
            }

            if (info.supportsRaw && _options.value.captureRawDng && info.rawSizes.isNotEmpty()) {
                val rs = info.rawSizes.first()
                rawReader = ImageReader.newInstance(rs.width, rs.height, ImageFormat.RAW_SENSOR, 2).apply {
                    setOnImageAvailableListener({ reader ->
                        val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                        saveRawDng(img, info)
                    }, cameraManager.handler)
                }
            }
        }

        // Attach lightweight YUV analysis stream only when subject tracking is active
        if (trackingEngine.subject.value.isLocked) {
            analysisReader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                    processAnalysisImage(img)
                    img.close()
                }, cameraManager.handler)
            }
        }

        val device = cameraManager.openCamera(
            info = info,
            onDisconnected = { _statusMessage.value = "Camera ${info.cameraId} disconnected" },
            onError = { code -> _statusMessage.value = "Camera error $code on sensor ${info.cameraId}" }
        )

        val surfaces = buildList {
            add(cameraTargetSurface)
            if (!isUsingWarpPipeline && encoderSurface != null) {
                add(encoderSurface)
            }
            jpegReader?.surface?.let { add(it) }
            rawReader?.surface?.let { add(it) }
            analysisReader?.surface?.let { add(it) }
        }

        cameraManager.createSession(device, info, surfaces)

        val template = if (_mode.value.isVideo) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
        val builder = device.createCaptureRequest(template).apply {
            addTarget(cameraTargetSurface)
            if (!isUsingWarpPipeline && encoderSurface != null) {
                addTarget(encoderSurface)
            }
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
                    val activePhys = runCatching {
                        result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                    }.getOrNull()
                    physicalCameraManager.updateActivePhysicalIdFromCaptureResult(activePhys ?: info.cameraId)
                }
            }
        )
        _statusMessage.value = null
    }.onFailure { err ->
        warpPipeline.stop()
        isUsingWarpPipeline = false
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
            if (_options.value.captureRawDng && info.supportsRaw) {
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
        val isHorizonActive = _mode.value.isVideo &&
            horizonLockEngine.telemetry.value.level != HorizonLockLevel.OFF &&
            hlConfig != null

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

        val continuity = physicalCameraManager.lastContinuitySnapshot
        val ev = continuity.evCompensationSteps.coerceIn(info.exposureCompRange.lower, info.exposureCompRange.upper)
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, continuity.awbMode)

        if (!info.isFixedFocus) {
            builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                if (_mode.value.isVideo) CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                else CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
        }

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
        if (now - lastAnalysisTimeMs < 66L) return
        lastAnalysisTimeMs = now

        val yPlane = img.planes[0]
        val buf = yPlane.buffer
        val w = img.width
        val h = img.height
        val needed = w * h
        if (reusableLumaBuffer.size < needed) {
            reusableLumaBuffer = ByteArray(needed)
        }
        val rowStride = yPlane.rowStride
        if (rowStride == w) {
            buf.get(reusableLumaBuffer, 0, needed)
        } else {
            for (r in 0 until h) {
                buf.position(r * rowStride)
                buf.get(reusableLumaBuffer, r * w, w)
            }
        }
        if (trackingEngine.subject.value.isLocked) {
            trackingEngine.updateFromLumaFrame(reusableLumaBuffer, w, h)
        }
    }

    /**
     * Saves captured still to MediaStore. When sensor output ratio differs from requested
     * [targetRatio] (e.g. 1:1 cropped from 4:3 sensor), performs an exact center-crop so
     * captured photo framing matches the preview with zero stretching.
     */
    private fun saveEncodedImage(image: Image, ext: String, mime: String, targetRatio: AspectRatio) {
        try {
            val buf = image.planes[0].buffer
            val rawBytes = ByteArray(buf.remaining()).also { buf.get(it) }
            val finalBytes = if (ext == "jpg" && needsAspectCrop(image.width, image.height, targetRatio)) {
                cropJpegToAspect(rawBytes, targetRatio) ?: rawBytes
            } else {
                rawBytes
            }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "XCAM_$stamp.$ext")
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/XCAM")
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { it.write(finalBytes) }
                _lastSavedPhotoUri.value = uri
            }
        } finally {
            image.close()
        }
    }

    private fun needsAspectCrop(w: Int, h: Int, target: AspectRatio): Boolean {
        val current = SizeInt(w, h).landscapeRatio
        return kotlin.math.abs(current - target.landscapeRatio) > 0.03f
    }

    private fun cropJpegToAspect(jpegBytes: ByteArray, target: AspectRatio): ByteArray? {
        val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: return null
        return try {
            val rect = AspectRatioMath.computeCenterCropRect(bmp.width, bmp.height, target)
            if (rect.width == bmp.width && rect.height == bmp.height) return jpegBytes
            val cropped = Bitmap.createBitmap(bmp, rect.left, rect.top, rect.width, rect.height)
            try {
                ByteArrayOutputStream().use { out ->
                    cropped.compress(Bitmap.CompressFormat.JPEG, 96, out)
                    out.toByteArray()
                }
            } finally {
                cropped.recycle()
            }
        } finally {
            bmp.recycle()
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
        warpPipeline.stop()
        isUsingWarpPipeline = false
        horizonLockEngine.stop()
        cameraManager.closeCamera()
        releaseReaders()
        cameraManager.stopBackgroundThread()
    }
}
