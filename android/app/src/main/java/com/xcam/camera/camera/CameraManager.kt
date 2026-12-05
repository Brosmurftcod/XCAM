package com.xcam.camera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager as AndroidCameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface CameraLifecycleState {
    data object Closed : CameraLifecycleState
    data class Opening(val cameraId: String) : CameraLifecycleState
    data class Open(val cameraId: String) : CameraLifecycleState
    data class SessionActive(val cameraId: String) : CameraLifecycleState
    data class Error(val cameraId: String, val message: String) : CameraLifecycleState
}

/**
 * Low-level Camera2 lifecycle and session manager.
 * Manages dedicated camera background thread, open/close lock semaphore,
 * reactive [lifecycleState], and logical-to-physical OutputConfiguration routing.
 */
class CameraManager(context: Context) {

    private val systemManager = context.getSystemService(Context.CAMERA_SERVICE) as AndroidCameraManager
    private val openCloseLock = Semaphore(1)

    private val _lifecycleState = MutableStateFlow<CameraLifecycleState>(CameraLifecycleState.Closed)
    val lifecycleState: StateFlow<CameraLifecycleState> = _lifecycleState.asStateFlow()

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null

    @Volatile
    var currentDevice: CameraDevice? = null
        private set

    @Volatile
    var currentSession: CameraCaptureSession? = null
        private set

    @Volatile
    var activeHardwareInfo: CameraHardwareInfo? = null
        private set

    val handler: Handler
        get() = cameraHandler ?: startBackgroundThread()

    val executor: Executor
        get() = Executor { command -> handler.post(command) }

    fun startBackgroundThread(): Handler {
        val existing = cameraHandler
        if (existing != null && cameraThread?.isAlive == true) return existing
        val thread = HandlerThread("XCAM-Camera2Thread").apply { start() }
        cameraThread = thread
        return Handler(thread.looper).also { cameraHandler = it }
    }

    fun stopBackgroundThread() {
        cameraThread?.quitSafely()
        runCatching { cameraThread?.join(1500) }
        cameraThread = null
        cameraHandler = null
    }

    @SuppressLint("MissingPermission")
    suspend fun openCamera(
        info: CameraHardwareInfo,
        onDisconnected: () -> Unit = {},
        onError: (Int) -> Unit = {}
    ): CameraDevice {
        startBackgroundThread()
        closeCamera()

        val idToOpen = info.parentLogicalId ?: info.cameraId
        if (!openCloseLock.tryAcquire(2500, TimeUnit.MILLISECONDS)) {
            throw IllegalStateException("Timed out waiting to acquire Camera2 open lock.")
        }

        _lifecycleState.value = CameraLifecycleState.Opening(info.cameraId)
        return suspendCancellableCoroutine { cont: CancellableContinuation<CameraDevice> ->
            try {
                systemManager.openCamera(
                    idToOpen,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(device: CameraDevice) {
                            openCloseLock.release()
                            currentDevice = device
                            activeHardwareInfo = info
                            _lifecycleState.value = CameraLifecycleState.Open(info.cameraId)
                            if (cont.isActive) cont.resume(device)
                        }

                        override fun onDisconnected(device: CameraDevice) {
                            openCloseLock.release()
                            device.close()
                            if (currentDevice == device) currentDevice = null
                            _lifecycleState.value = CameraLifecycleState.Closed
                            onDisconnected()
                            if (cont.isActive) {
                                cont.resumeWithException(IllegalStateException("Camera $idToOpen disconnected."))
                            }
                        }

                        override fun onError(device: CameraDevice, error: Int) {
                            openCloseLock.release()
                            device.close()
                            if (currentDevice == device) currentDevice = null
                            _lifecycleState.value = CameraLifecycleState.Error(info.cameraId, "Camera2 error $error")
                            onError(error)
                            if (cont.isActive) {
                                cont.resumeWithException(IllegalStateException("Camera $idToOpen error code $error."))
                            }
                        }
                    },
                    handler
                )
            } catch (e: Exception) {
                openCloseLock.release()
                _lifecycleState.value = CameraLifecycleState.Error(info.cameraId, e.message ?: "Open failed")
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    }

    /**
     * Creates a CameraCaptureSession. If [info] is a logical sub-camera, every OutputConfiguration
     * is explicitly bound via setPhysicalCameraId() so the HAL routes directly to that sensor.
     */
    suspend fun createSession(
        device: CameraDevice,
        info: CameraHardwareInfo,
        surfaces: List<Surface>,
        dynamicRangeProfile: Long? = null
    ): CameraCaptureSession {
        closeSession()
        val outputConfigs = surfaces.map { surface ->
            OutputConfiguration(surface).apply {
                if (info.accessMode == PhysicalAccessMode.LOGICAL_SUB_CAMERA) {
                    setPhysicalCameraId(info.cameraId)
                }
                if (dynamicRangeProfile != null && info.supportsTenBitHdr) {
                    this.dynamicRangeProfile = dynamicRangeProfile
                }
            }
        }

        return suspendCancellableCoroutine { cont ->
            val sessionConfig = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputConfigs,
                executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        currentSession = session
                        _lifecycleState.value = CameraLifecycleState.SessionActive(info.cameraId)
                        if (cont.isActive) cont.resume(session)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        _lifecycleState.value = CameraLifecycleState.Error(info.cameraId, "Session configuration failed")
                        if (cont.isActive) {
                            cont.resumeWithException(
                                IllegalStateException(
                                    "Failed to configure Camera2 session for sensor ${info.cameraId} (${info.accessMode})."
                                )
                            )
                        }
                    }
                }
            )
            device.createCaptureSession(sessionConfig)
        }
    }

    fun setRepeatingRequest(
        request: CaptureRequest,
        callback: CameraCaptureSession.CaptureCallback?
    ) {
        currentSession?.setRepeatingRequest(request, callback, handler)
    }

    fun capture(
        request: CaptureRequest,
        callback: CameraCaptureSession.CaptureCallback?
    ) {
        currentSession?.capture(request, callback, handler)
    }

    fun captureBurst(
        requests: List<CaptureRequest>,
        callback: CameraCaptureSession.CaptureCallback?
    ) {
        currentSession?.captureBurst(requests, callback, handler)
    }

    fun closeSession() {
        runCatching { currentSession?.stopRepeating() }
        runCatching { currentSession?.close() }
        currentSession = null
    }

    fun closeCamera() {
        val acquired = openCloseLock.tryAcquire(2000, TimeUnit.MILLISECONDS)
        try {
            closeSession()
            runCatching { currentDevice?.close() }
            currentDevice = null
            activeHardwareInfo = null
            _lifecycleState.value = CameraLifecycleState.Closed
        } finally {
            if (acquired) openCloseLock.release()
        }
    }
}
