package com.xcam.camera.stabilization

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import com.xcam.camera.camera.UltraWideCameraController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentSkipListMap
import kotlin.math.abs

enum class HorizonLockLevel(
    val label: String,
    val description: String,
    val maxRollCorrectionDeg: Float,
    val smoothingAlpha: Float,
    val pitchYawReserve: Float,
    val rollingShutterComp: Float
) {
    OFF("Off", "Horizon Lock disabled", 0f, 1f, 0f, 0f),
    STANDARD_LOCK(
        "Standard Lock",
        "±45° horizon leveling with minimal crop",
        45f,
        0.18f,
        0.04f,
        0.5f
    ),
    ADVANCED_LOCK(
        "Advanced Lock",
        "±120° 3-axis roll/pitch/yaw stabilization",
        120f,
        0.12f,
        0.08f,
        0.75f
    ),
    EXTREME_360_LOCK(
        "Extreme 360° Lock",
        "Full 360° continuous roll lock (1080p Extreme Lock)",
        360f,
        0.09f,
        0.10f,
        1.0f
    ),
    MIRROR_LOCK(
        "Mirror Lock",
        "Orientation + framing lock for recording in front of a mirror (rotational EIS; cannot remove physical translation)",
        360f,
        0.06f,
        0.12f,
        0.85f
    )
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
    val horizonDeviationDeg: Float = 0f,
    val stabilizationMarginPct: Float = 0f,
    val cropPercentage: Float = 0f,
    val imuSampleRateHz: Int = 0,
    val processingLatencyMs: Float = 0f,
    val restrictionError: String? = null,
    val mirrorModeActive: Boolean = false
)

/**
 * XCAM HORIZON LOCK 360° Engine.
 *
 * Modular 11-stage pipeline:
 * 1. Ultra-wide sensor capture (strictly via [UltraWideCameraController])
 * 2. IMU acquisition (Gyroscope uncalibrated + Accelerometer at SENSOR_DELAY_FASTEST)
 * 3. Sensor timestamp synchronization (elapsedRealtimeNanos ring buffer)
 * 4. Quaternion orientation estimation ([ImuOrientationFilter])
 * 5. Motion prediction (lead-time forward integration)
 * 6. Virtual camera orientation (SLERP-damped target orientation)
 * 7. Frame alignment (optional optical-flow offset fused from [StabilizationEngine])
 * 8. Rolling shutter compensation (per-row angular velocity skew)
 * 9. Adaptive image warping (fed to [com.xcam.camera.gpu.HorizonWarpRenderer])
 * 10. Dynamic crop calculation ([HorizonCropSolver.solveZeroBorderCrop])
 * 11. Final 1080P encoding surface output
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

    private var imuThread: HandlerThread? = null
    private var imuHandler: Handler? = null

    private val imuFilter = ImuOrientationFilter()
    private val poseHistory = ConcurrentSkipListMap<Long, Quaternion>()
    private var virtualOrientation: Quaternion = Quaternion.IDENTITY
    private var lastFrameRollRad: Float = 0f
    private var gyroSamplesInWindow: Int = 0
    private var rateWindowStartNs: Long = 0L
    @Volatile
    private var measuredImuHz: Int = 0

    private var activeConfig: UltraWideCameraController.ExtremeLockStreamConfig? = null
    private var level: HorizonLockLevel = HorizonLockLevel.OFF
    private var gyroBias = floatArrayOf(0f, 0f, 0f)
    private var isSensorRunning = false

    // Reference rolling shutter readout time for Ultra-wide sensor (~11 ms typical, adjustable)
    private val estimatedReadoutTimeSec = 0.011f
    private val predictionLeadSec = 0.008f

    private val _telemetry = MutableStateFlow(HorizonTelemetry())
    val telemetry: StateFlow<HorizonTelemetry> = _telemetry.asStateFlow()

    @Volatile
    var latestWarp: WarpParameters = WarpParameters()
        private set

    /**
     * Activates Horizon Lock at [requestedLevel].
     * Enforces physical Ultra-Wide camera lock and NEVER silently falls back to Main/Telephoto.
     */
    fun setLevel(
        requestedLevel: HorizonLockLevel,
        prefer60Fps: Boolean = true
    ): UltraWideCameraController.ActivationResult? {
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
                startImu()
                _telemetry.value = HorizonTelemetry(
                    level = requestedLevel,
                    isUltraWideLocked = true,
                    physicalCameraId = activation.config.ultraWideCamera.cameraId,
                    sourceResolution = "${activation.config.sourceCaptureSize.width}×${activation.config.sourceCaptureSize.height}",
                    outputResolution = "${activation.config.outputEncodeSize.width}×${activation.config.outputEncodeSize.height}",
                    mirrorModeActive = requestedLevel == HorizonLockLevel.MIRROR_LOCK,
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
        // Keep a 400 ms sliding window for Camera2 frame timestamp interpolation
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
     * Stage 3–10: Computes exact GPU warp parameters synchronized to a Camera2 frame timestamp.
     */
    fun computeWarpForFrame(
        frameTimestampNs: Long,
        opticalFlowOffsetX: Float = 0f,
        opticalFlowOffsetY: Float = 0f,
        subjectCenterOffsetX: Float = 0f,
        subjectCenterOffsetY: Float = 0f
    ): WarpParameters {
        val currentLevel = level
        val cfg = activeConfig
        if (currentLevel == HorizonLockLevel.OFF || cfg == null) {
            return WarpParameters().also { latestWarp = it }
        }

        val startNs = System.nanoTime()

        // Stage 3: Timestamp-synchronized quaternion lookup with SLERP
        val syncedQ = lookupSynchronizedPose(frameTimestampNs)

        // Stage 5: Short-horizon predictive forward compensation
        val predictedQ = if (currentLevel == HorizonLockLevel.EXTREME_360_LOCK || currentLevel == HorizonLockLevel.MIRROR_LOCK) {
            val omega = imuFilter.currentAngularVelocity()
            (syncedQ * Quaternion.fromAngularVelocity(omega[0], omega[1], omega[2], predictionLeadSec)).normalized()
        } else {
            syncedQ
        }

        // Stage 6: Virtual camera smoothing for pitch & yaw (roll is locked directly to gravity!)
        virtualOrientation = Quaternion.slerp(virtualOrientation, predictedQ, currentLevel.smoothingAlpha)

        val euler = predictedQ.toEulerRadians()
        val deltaQ = virtualOrientation.conjugate() * predictedQ
        val deltaEuler = deltaQ.toEulerRadians()

        val maxRollRad = Math.toRadians(currentLevel.maxRollCorrectionDeg.toDouble()).toFloat()
        val desiredRollRad = if (currentLevel.maxRollCorrectionDeg >= 360f) {
            -euler.rollRad
        } else {
            (-euler.rollRad).coerceIn(-maxRollRad, maxRollRad)
        }

        // Smooth wrap-around check to prevent sudden 180°/360° discontinuities
        val appliedRollRad = smoothAngle(lastFrameRollRad, desiredRollRad, if (currentLevel == HorizonLockLevel.MIRROR_LOCK) 0.35f else 0.72f)
        lastFrameRollRad = appliedRollRad

        // Stage 10: Dynamic zero-black-border inscribed rectangle crop
        val crop = HorizonCropSolver.solveZeroBorderCrop(
            srcWidth = cfg.sourceCaptureSize.width,
            srcHeight = cfg.sourceCaptureSize.height,
            outWidth = cfg.outputEncodeSize.width,
            outHeight = cfg.outputEncodeSize.height,
            rollRad = appliedRollRad,
            extraSafetyMargin = 0.015f,
            maxPitchYawReserve = currentLevel.pitchYawReserve
        )

        // Stage 7: Combine high-pass pitch/yaw delta + optical flow + Mirror Lock subject centering
        val rawPanX = (deltaEuler.yawRad * 0.25f) + opticalFlowOffsetX + (subjectCenterOffsetX * 0.15f)
        val rawPanY = (deltaEuler.pitchRad * 0.25f) + opticalFlowOffsetY + (subjectCenterOffsetY * 0.15f)
        val safePanX = rawPanX.coerceIn(-crop.maxPanMarginX, crop.maxPanMarginX)
        val safePanY = rawPanY.coerceIn(-crop.maxPanMarginY, crop.maxPanMarginY)

        // Stage 8: Rolling shutter per-row skew compensation
        val omega = imuFilter.currentAngularVelocity()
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
            cropPercentage = crop.cropPercentage,
            mirrorHorizontal = currentLevel == HorizonLockLevel.MIRROR_LOCK
        )
        latestWarp = warp

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000f
        val devDeg = abs(Math.toDegrees((euler.rollRad + appliedRollRad).toDouble()).toFloat())
        val marginPct = ((minOf(crop.maxPanMarginX, crop.maxPanMarginY) * 200f)).coerceIn(0f, 100f)

        _telemetry.value = HorizonTelemetry(
            level = currentLevel,
            isUltraWideLocked = true,
            physicalCameraId = cfg.ultraWideCamera.cameraId,
            sourceResolution = "${cfg.sourceCaptureSize.width}×${cfg.sourceCaptureSize.height}",
            outputResolution = "${cfg.outputEncodeSize.width}×${cfg.outputEncodeSize.height}",
            deviceRollDeg = euler.rollDeg,
            appliedRollDeg = Math.toDegrees(appliedRollRad.toDouble()).toFloat(),
            horizonDeviationDeg = devDeg,
            stabilizationMarginPct = marginPct,
            cropPercentage = crop.cropPercentage,
            imuSampleRateHz = measuredImuHz,
            processingLatencyMs = elapsedMs,
            restrictionError = null,
            mirrorModeActive = currentLevel == HorizonLockLevel.MIRROR_LOCK
        )
        return warp
    }

    private fun lookupSynchronizedPose(targetTsNs: Long): Quaternion {
        if (poseHistory.isEmpty()) return imuFilter.currentOrientation()
        val floor = poseHistory.floorEntry(targetTsNs)
        val ceil = poseHistory.ceilingEntry(targetTsNs)
        return when {
            floor == null -> ceil.value
            ceil == null -> floor.value
            floor.key == ceil.key -> floor.value
            else -> {
                val t = ((targetTsNs - floor.key).toDouble() / (ceil.key - floor.key).toDouble()).toFloat()
                Quaternion.slerp(floor.value, ceil.value, t)
            }
        }
    }

    private fun smoothAngle(prev: Float, target: Float, alpha: Float): Float {
        var diff = target - prev
        val twoPi = (Math.PI * 2.0).toFloat()
        while (diff > Math.PI) diff -= twoPi
        while (diff < -Math.PI) diff += twoPi
        return prev + diff * alpha
    }
}
