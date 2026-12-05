package com.xcam.camera.di

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.xcam.camera.camera.CameraManager
import com.xcam.camera.data.PerformanceMonitor
import com.xcam.camera.stabilization.HorizonLockEngine
import com.xcam.camera.video.VideoRecordingEngine

/**
 * Lifecycle-aware observer that owns background thread startup,
 * safe Camera2 device release, IMU unregistration, and active video finalization
 * across Activity/Fragment lifecycle transitions.
 */
class CameraLifecycleObserver(
    private val cameraManager: CameraManager,
    private val horizonLockEngine: HorizonLockEngine,
    private val videoRecordingEngine: VideoRecordingEngine,
    private val performanceMonitor: PerformanceMonitor
) : DefaultLifecycleObserver {

    override fun onStart(owner: LifecycleOwner) {
        cameraManager.startBackgroundThread()
        performanceMonitor.refresh()
    }

    override fun onPause(owner: LifecycleOwner) {
        if (videoRecordingEngine.state.value.isRecording) {
            videoRecordingEngine.stop()
        }
        horizonLockEngine.stop()
        cameraManager.closeCamera()
    }

    override fun onStop(owner: LifecycleOwner) {
        cameraManager.stopBackgroundThread()
    }
}
