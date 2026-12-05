package com.xcam.camera.di

import android.content.Context
import com.xcam.camera.camera.CameraEngine
import com.xcam.camera.camera.CameraManager
import com.xcam.camera.camera.PhysicalCameraManager
import com.xcam.camera.camera.UltraWideCameraController
import com.xcam.camera.data.GalleryManager
import com.xcam.camera.data.PerformanceMonitor
import com.xcam.camera.data.SettingsManager
import com.xcam.camera.imaging.ComputationalPhotography
import com.xcam.camera.imaging.ImageProcessingEngine
import com.xcam.camera.stabilization.HorizonLockEngine
import com.xcam.camera.stabilization.StabilizationEngine
import com.xcam.camera.tracking.SubjectTrackingEngine
import com.xcam.camera.video.VideoRecordingEngine
import com.xcam.camera.zoom.ZoomEngine

/**
 * Manual, zero-reflection Dependency Injection container for XCAM (Phase 2 Foundation).
 *
 * Avoids KSP/Hilt cold-start overhead on camera launch so Snapdragon 8 Gen 3
 * can open Camera2 sessions with minimal latency while preserving strict
 * separation of concerns and testability across all 16 core modules.
 */
interface XcamAppContainer {
    val settingsManager: SettingsManager
    val galleryManager: GalleryManager
    val performanceMonitor: PerformanceMonitor
    val physicalCameraManager: PhysicalCameraManager
    val cameraManager: CameraManager
    val ultraWideController: UltraWideCameraController
    val horizonLockEngine: HorizonLockEngine
    val stabilizationEngine: StabilizationEngine
    val zoomEngine: ZoomEngine
    val trackingEngine: SubjectTrackingEngine
    val computationalPhotography: ComputationalPhotography
    val imageProcessingEngine: ImageProcessingEngine
    val videoRecordingEngine: VideoRecordingEngine
    val cameraEngine: CameraEngine
    val lifecycleObserver: CameraLifecycleObserver

    fun releaseAll()
}

class DefaultXcamContainer(context: Context) : XcamAppContainer {
    private val appContext = context.applicationContext

    override val settingsManager: SettingsManager by lazy { SettingsManager(appContext) }
    override val galleryManager: GalleryManager by lazy { GalleryManager(appContext) }
    override val performanceMonitor: PerformanceMonitor by lazy { PerformanceMonitor(appContext) }

    override val physicalCameraManager: PhysicalCameraManager by lazy {
        PhysicalCameraManager(appContext)
    }
    override val cameraManager: CameraManager by lazy {
        CameraManager(appContext)
    }
    override val ultraWideController: UltraWideCameraController by lazy {
        UltraWideCameraController(physicalCameraManager)
    }
    override val horizonLockEngine: HorizonLockEngine by lazy {
        HorizonLockEngine(appContext, ultraWideController)
    }
    override val stabilizationEngine: StabilizationEngine by lazy {
        StabilizationEngine()
    }
    override val zoomEngine: ZoomEngine by lazy {
        ZoomEngine()
    }
    override val trackingEngine: SubjectTrackingEngine by lazy {
        SubjectTrackingEngine()
    }
    override val computationalPhotography: ComputationalPhotography by lazy {
        ComputationalPhotography()
    }
    override val imageProcessingEngine: ImageProcessingEngine by lazy {
        ImageProcessingEngine()
    }
    override val videoRecordingEngine: VideoRecordingEngine by lazy {
        VideoRecordingEngine(appContext)
    }

    override val cameraEngine: CameraEngine by lazy {
        CameraEngine(
            context = appContext,
            physicalCameraManager = physicalCameraManager,
            cameraManager = cameraManager,
            ultraWideController = ultraWideController,
            horizonLockEngine = horizonLockEngine,
            stabilizationEngine = stabilizationEngine,
            zoomEngine = zoomEngine,
            trackingEngine = trackingEngine,
            computationalPhoto = computationalPhotography
        )
    }

    override val lifecycleObserver: CameraLifecycleObserver by lazy {
        CameraLifecycleObserver(
            cameraManager = cameraManager,
            horizonLockEngine = horizonLockEngine,
            videoRecordingEngine = videoRecordingEngine,
            performanceMonitor = performanceMonitor
        )
    }

    override fun releaseAll() {
        videoRecordingEngine.stop()
        cameraEngine.release()
    }
}
