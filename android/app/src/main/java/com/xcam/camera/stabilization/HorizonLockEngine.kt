package com.xcam.camera.stabilization

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import com.xcam.camera.camera.AspectRatio
import com.xcam.camera.camera.AspectRatioMath
import com.xcam.camera.camera.UltraWideCameraController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentSkipListMap
import kotlin.math.abs

enum class HorizonLockLevel(
    val label: String,
    val shortLabel: String,
    val description: String,
    val maxRollCorrectionDeg: Float,
    val smoothingAlpha: Float,
    val pitchYawReserve: Float,
    val rollingShutterComp: Float
) {
    OFF("Off", "Off", "Horizon Lock disabled", 0f, 1f, 0f, 0f),
    STANDARD_LOCK(
        "Level (±45°)",
        "45°",
        "±45° soft-clamped horizon leveling with minimal crop",
        45f,
        0.18f,
        0.04f,
        0.5f
    ),
    EXTREME_360_LOCK(
        "Horizon 360°",
        "360°",
        "Full continuous roll lock on physical Ultra-Wide sensor (1080p)",
        360f,
        0.10f,
        0.08f,
        0.95f
    );

    fun next(): HorizonLockLevel {
        val list = entries
        return list[(list.indexOf(this) + 1) % list.size]
    }
}

data class WarpParameters(
    val rollRad: Float = 0f,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val uvScaleX: Float = 1f,
    val uvScaleY: Float = 1f,
    val rollingShutterSkewX: Float = 0f,
    val rollingShutterSkewY: Float = 0f,
    val cropPercentage: Float = 0f,
    val mirrorHorizontal: Boolean = false
)

data class HorizonTelemetry(
    val level: HorizonLockLevel = HorizonLockLevel.OFF,
    val isUltraWideLocked: Boolean = false,
    val physicalCameraId: String? = null,
    val sourceResolution: String = "—",
    val outputResolution: String = "1920×1080",
    val deviceRollDeg: Float = 0f,
    val appliedRollDeg: Float = 0f,
    val horizonConfidence: Float = 1f,
    val horizonDeviationDeg: Float = 0f,
    val stabilizationMarginPct: Float = 0f,
    val cropPercentage: Float = 0f,
    val imuSampleRateHz: Int = 0,
    val processingLatencyMs: Float = 0f,
    val restrictionError: String? = null
)

/**
 * Rebuilt XCAM Horizon Lock Engine (Stage 4).
 *
 * Key upgrades:
 * - Uses gimbal-lock-free gravity-plane projection ([HorizonGeometry.estimateCameraRoll])
 *   with smooth nadir/zenith attenuation when pitching straight up/down (|pitch| > 65°).
 * - Accounts for active display rotation (portrait & landscape) and target [AspectRatio].
 * - Initializes rapidly from `TYPE_GAME_ROTATION_VECTOR` (magnetometer-free) and fuses
 *   `TYPE_GYROSCOPE_UNCALIBRATED` + linear-accel-gated `TYPE_ACCELEROMETER` at fastest rate.
 * - Soft-clamps roll approaching ±45° limit in Level mode using smooth tanh saturation.
 * - Strictly locks physical Ultra-Wide camera — NEVER silently falls back to Main/Telephoto.
 */
class HorizonLockEngine(
    context: Context,
    private val ultraWideController: UltraWideCameraController
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gameRotSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private var imuThread: HandlerThread? = null
    private var imuHandler: Handler? = null

    private val imuFilter = ImuOrientationFilter()
    private val poseHistory = ConcurrentSkipListMap<Long, Quaternion>()
    private var virtualOrientation: Quaternion = Quaternion.IDENTITY
    private var lastFrameRollRad: Float = 0f
    private var gyroSamplesInWindow: Int = 0
    private var rateWindowStartNs: Long = 0L
    private var gameRotInitialized = false

    @Volatile
    private var measuredImuHz: Int = 0

    @Volatile
    var displayRotationDeg: Int = 0

    @Volatile
    var targetAspectRatio: AspectRatio = AspectRatio.RATIO_16_9

    private var activeConfig: UltraWideCameraController.ExtremeLockStreamConfig? = null
    private var level: HorizonLockLevel = HorizonLockLevel.OFF
    private var gyroBias = floatArrayOf(0f, 0f, 0f)
    private var isSensorRunning = false

    private val estimatedReadoutTimeSec = 0.011f
    private val predictionLeadSec = 0.008f
    private val gameRotQuatBuf = FloatArray(4)

    private val _telemetry = MutableStateFlow(HorizonTelemetry())
    val telemetry: StateFlow<HorizonTelemetry> = _telemetry.asStateFlow()

    @Volatile
    var latestWarp: WarpParameters = WarpParameters()
        private set

    fun setLevel(
        requestedLevel: HorizonLockLevel,
        prefer60Fps: Boolean = true,
        aspectRatio: AspectRatio = targetAspectRatio
    ): UltraWideCameraController.ActivationResult? {
        targetAspectRatio = aspectRatio
        if (requestedLevel == HorizonLockLevel.OFF) {
            stop()
            level = HorizonLockLevel.OFF
            activeConfig = null
            latestWarp = WarpParameters()
            ultraWideController.releaseLock()
            _telemetry.value = HorizonTelemetry(level = HorizonLockLevel.OFF)
            return null
        }

        val activation = ultraWideController.verifyAndLockForHorizonLock(prefer60Fps)
        when (activation) {
            is UltraWideCameraController.ActivationResult.Blocked -> {
                level = HorizonLockLevel.OFF
                activeConfig = null
                _telemetry.value = HorizonTelemetry(
                    level = HorizonLockLevel.OFF,
                    isUltraWideLocked = false,
                    restrictionError = activation.reason
                )
            }
            is UltraWideCameraController.ActivationResult.Ready -> {
                level = requestedLevel
                activeConfig = activation.config
                imuFilter.reset()
                poseHistory.clear()
                virtualOrientation = Quaternion.IDENTITY
                lastFrameRollRad = 0f
                gameRotInitialized = false
                startImu()
                val outDim = AspectRatioMath.selectVideoDimensions(aspectRatio, horizonLockActive = true)
                _telemetry.value = HorizonTelemetry(
                    level = requestedLevel,
                    isUltraWideLocked = true,
                    physicalCameraId = activation.config.ultraWideCamera.cameraId,
                    sourceResolution = "${activation.config.sourceCaptureSize.width}×${activation.config.sourceCaptureSize.height}",
                    outputResolution = "${outDim.width}×${outDim.height}",
                    restrictionError = null
                )
            }
        }
        return activation
    }

    fun getActiveStreamConfig(): UltraWideCameraController.ExtremeLockStreamConfig? = activeConfig

    private fun startImu() {
        if (isSensorRunning) return
        val thread = HandlerThread("XCAM-IMUThread", Thread.MAX_PRIORITY).apply { start() }
        val handler = Handler(thread.looper)
        imuThread = thread
        imuHandler = handler
        gyroSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, handler)
        }
        accelSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, handler)
        }
        gameRotSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, handler)
        }
        isSensorRunning = true
    }

    fun stop() {
        if (isSensorRunning) {
            sensorManager.unregisterListener(this)
            isSensorRunning = false
        }
        imuThread?.quitSafely()
        runCatching { imuThread?.join(1000) }
        imuThread = null
        imuHandler = null
        poseHistory.clear()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                SensorManager.getQuaternionFromVector(gameRotQuatBuf, event.values)
                val qGame = Quaternion(
                    w = gameRotQuatBuf[0],
                    x = gameRotQuatBuf[1],
                    y = gameRotQuatBuf[2],
                    z = gameRotQuatBuf[3]
                ).normalized()
                if (!gameRotInitialized) {
                    gameRotInitialized = true
                    recordPose(event.timestamp, qGame)
                } else if (gyroSensor == null) {
                    // Fallback when raw gyroscope is unavailable
                    recordPose(event.timestamp, qGame)
                }
            }
            Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> {
                if (event.values.size >= 6) {
                    gyroBias[0] = event.values[3]
                    gyroBias[1] = event.values[4]
                    gyroBias[2] = event.values[5]
                }
                val wx = event.values[0] - gyroBias[0]
                val wy = event.values[1] - gyroBias[1]
                val wz = event.values[2] - gyroBias[2]
                val q = imuFilter.onGyroscopeSample(wx, wy, wz, event.timestamp)
                recordPose(event.timestamp, q)
                updateImuRate(event.timestamp)
            }
            Sensor.TYPE_GYROSCOPE -> {
                val q = imuFilter.onGyroscopeSample(event.values[0], event.values[1], event.values[2], event.timestamp)
                recordPose(event.timestamp, q)
                updateImuRate(event.timestamp)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                imuFilter.onAccelerometerSample(event.values[0], event.values[1], event.values[2])
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun recordPose(timestampNs: Long, q: Quaternion) {
        poseHistory[timestampNs] = q
        val cutoff = timestampNs - 400_000_000L
        while (poseHistory.isNotEmpty() && poseHistory.firstKey() < cutoff) {
            poseHistory.pollFirstEntry()
        }
    }

    private fun updateImuRate(tsNs: Long) {
        if (rateWindowStartNs == 0L) rateWindowStartNs = tsNs
        gyroSamplesInWindow++
        val elapsed = tsNs - rateWindowStartNs
        if (elapsed >= 1_000_000_000L) {
            measuredImuHz = ((gyroSamplesInWindow * 1_000_000_000L) / elapsed).toInt()
            gyroSamplesInWindow = 0
            rateWindowStartNs = tsNs
        }
    }

    /**
     * Computes exact GPU warp parameters synchronized to a Camera2 SurfaceTexture timestamp.
     * Called directly from [com.xcam.camera.gpu.HorizonWarpPipeline] on every video frame.
     */
    fun computeWarpForFrame(
        frameTimestampNs: Long,
        opticalFlowOffsetX: Float = 0f,
        opticalFlowOffsetY: Float = 0f
    ): WarpParameters {
        val currentLevel = level
        val cfg = activeConfig
        if (currentLevel == HorizonLockLevel.OFF || cfg == null) {
            return WarpParameters().also { latestWarp = it }
        }

        val startNs = System.nanoTime()
        val syncedQ = lookupSynchronizedPose(frameTimestampNs)

        val omega = imuFilter.currentAngularVelocity()
        val predictedQ = if (currentLevel == HorizonLockLevel.EXTREME_360_LOCK) {
            (syncedQ * Quaternion.fromAngularVelocity(omega[0], omega[1], omega[2], predictionLeadSec)).normalized()
        } else {
            syncedQ
        }

        // Virtual smoothed camera for pitch/yaw damping
        virtualOrientation = Quaternion.slerp(virtualOrientation, predictedQ, currentLevel.smoothingAlpha)

        // Gimbal-lock-free camera-plane roll via gravity projection
        val estimate = HorizonGeometry.estimateCameraRoll(
            deviceOrientation = predictedQ,
            displayRotationDeg = displayRotationDeg,
            isFrontCamera = !cfg.ultraWideCamera.isRear
        )

        val maxRollRad = Math.toRadians(currentLevel.maxRollCorrectionDeg.toDouble()).toFloat()
        val clampedRoll = HorizonGeometry.softClampRoll(-estimate.rollRad, maxRollRad)

        // Smooth pole attenuation near nadir/zenith (|pitch| > ~65°)
        val targetRoll = clampedRoll * estimate.horizonConfidence + lastFrameRollRad * (1f - estimate.horizonConfidence)
        val appliedRollRad = smoothAngle(lastFrameRollRad, targetRoll, 0.72f)
        lastFrameRollRad = appliedRollRad

        // Respect selected AspectRatio (16:9, 4:3, 1:1) for dynamic zero-border crop
        val outDim = AspectRatioMath.selectVideoDimensions(targetAspectRatio, horizonLockActive = true)
        val crop = HorizonCropSolver.solveZeroBorderCrop(
            srcWidth = cfg.sourceCaptureSize.width,
            srcHeight = cfg.sourceCaptureSize.height,
            outWidth = outDim.width,
            outHeight = outDim.height,
            rollRad = appliedRollRad,
            extraSafetyMargin = 0.015f,
            maxPitchYawReserve = currentLevel.pitchYawReserve
        )

        val deltaEuler = (virtualOrientation.conjugate() * predictedQ).toEulerRadians()
        val safePanX = (deltaEuler.yawRad * 0.22f + opticalFlowOffsetX).coerceIn(-crop.maxPanMarginX, crop.maxPanMarginX)
        val safePanY = (deltaEuler.pitchRad * 0.22f + opticalFlowOffsetY).coerceIn(-crop.maxPanMarginY, crop.maxPanMarginY)

        val rsGain = currentLevel.rollingShutterComp * estimatedReadoutTimeSec
        val skewX = (omega[1] * rsGain).coerceIn(-0.025f, 0.025f)
        val skewY = (omega[0] * rsGain).coerceIn(-0.025f, 0.025f)

        val warp = WarpParameters(
            rollRad = appliedRollRad,
            panX = safePanX,
            panY = safePanY,
            uvScaleX = crop.uvScaleX,
            uvScaleY = crop.uvScaleY,
            rollingShutterSkewX = skewX,
            rollingShutterSkewY = skewY,
            cropPercentage = crop.cropPercentage
        )
        latestWarp = warp

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000f
        val rawRollDeg = Math.toDegrees(estimate.rollRad.toDouble()).toFloat()
        val appliedDeg = Math.toDegrees(appliedRollRad.toDouble()).toFloat()
        val devDeg = abs(Math.toDegrees(HorizonGeometry.wrapPi(estimate.rollRad + appliedRollRad).toDouble()).toFloat())
        val marginPct = (minOf(crop.maxPanMarginX, crop.maxPanMarginY) * 200f).coerceIn(0f, 100f)

        _telemetry.value = HorizonTelemetry(
            level = currentLevel,
            isUltraWideLocked = true,
            physicalCameraId = cfg.ultraWideCamera.cameraId,
            sourceResolution = "${cfg.sourceCaptureSize.width}×${cfg.sourceCaptureSize.height}",
            outputResolution = "${outDim.width}×${outDim.height}",
            deviceRollDeg = rawRollDeg,
            appliedRollDeg = appliedDeg,
            horizonConfidence = estimate.horizonConfidence,
            horizonDeviationDeg = devDeg,
            stabilizationMarginPct = marginPct,
            cropPercentage = crop.cropPercentage,
            imuSampleRateHz = measuredImuHz,
            processingLatencyMs = elapsedMs,
            restrictionError = null
        )
        return warp
    }

    private fun lookupSynchronizedPose(targetTsNs: Long): Quaternion {
        if (poseHistory.isEmpty()) return imuFilter.currentOrientation()
        val floor = poseHistory.floorEntry(targetTsNs)
        val ceil = poseHistory.ceilingEntry(targetTsNs)
        return when {
            floor == null && ceil == null -> imuFilter.currentOrientation()
            floor == null -> ceil!!.value
            ceil == null -> floor.value
            floor.key == ceil.key -> floor.value
            else -> {
                val t = ((targetTsNs - floor.key).toDouble() / (ceil.key - floor.key).toDouble()).toFloat()
                Quaternion.slerp(floor.value, ceil.value, t)
            }
        }
    }

    private fun smoothAngle(prev: Float, target: Float, alpha: Float): Float {
        val diff = HorizonGeometry.wrapPi(target - prev)
        return HorizonGeometry.wrapPi(prev + diff * alpha)
    }
}
