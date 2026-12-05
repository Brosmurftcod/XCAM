package com.xcam.camera

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.xcam.camera.camera.CameraEngine
import com.xcam.camera.camera.CameraManager
import com.xcam.camera.camera.PhysicalCameraManager
import com.xcam.camera.camera.UltraWideCameraController
import com.xcam.camera.data.GalleryManager
import com.xcam.camera.data.PerformanceMonitor
import com.xcam.camera.imaging.ComputationalPhotography
import com.xcam.camera.stabilization.HorizonLockEngine
import com.xcam.camera.stabilization.StabilizationEngine
import com.xcam.camera.tracking.SubjectTrackingEngine
import com.xcam.camera.ui.CameraScreen
import com.xcam.camera.ui.DiagnosticsScreen
import com.xcam.camera.ui.GalleryScreen
import com.xcam.camera.ui.LiquidGlassSurface
import com.xcam.camera.ui.SettingsScreen
import com.xcam.camera.ui.XcamAmber
import com.xcam.camera.video.VideoRecordingEngine
import com.xcam.camera.zoom.ZoomEngine

private enum class AppRoute { CAMERA, DIAGNOSTICS, GALLERY, SETTINGS }

class MainActivity : ComponentActivity() {

    private lateinit var physicalCameraManager: PhysicalCameraManager
    private lateinit var cameraManager: CameraManager
    private lateinit var ultraWideController: UltraWideCameraController
    private lateinit var horizonLockEngine: HorizonLockEngine
    private lateinit var cameraEngine: CameraEngine
    private lateinit var videoEngine: VideoRecordingEngine
    private lateinit var galleryManager: GalleryManager
    private lateinit var performanceMonitor: PerformanceMonitor

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        physicalCameraManager = PhysicalCameraManager(this)
        cameraManager = CameraManager(this)
        ultraWideController = UltraWideCameraController(physicalCameraManager)
        horizonLockEngine = HorizonLockEngine(this, ultraWideController)
        cameraEngine = CameraEngine(
            context = this,
            physicalCameraManager = physicalCameraManager,
            cameraManager = cameraManager,
            ultraWideController = ultraWideController,
            horizonLockEngine = horizonLockEngine,
            stabilizationEngine = StabilizationEngine(),
            zoomEngine = ZoomEngine(),
            trackingEngine = SubjectTrackingEngine(),
            computationalPhoto = ComputationalPhotography()
        )
        videoEngine = VideoRecordingEngine(this)
        galleryManager = GalleryManager(this)
        performanceMonitor = PerformanceMonitor(this)

        val settingsManager = (application as XcamApplication).settingsManager

        setContent {
            val requiredPerms = arrayOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO
            )
            var hasCameraPerm by remember {
                mutableStateOf(
                    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                )
            }
            val launcher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { result ->
                hasCameraPerm = result[Manifest.permission.CAMERA] == true
                if (hasCameraPerm) physicalCameraManager.refreshCapabilities()
            }

            LaunchedEffect(hasCameraPerm) {
                if (hasCameraPerm) {
                    physicalCameraManager.refreshCapabilities()
                    performanceMonitor.refresh()
                } else {
                    launcher.launch(requiredPerms)
                }
            }

            var route by remember { mutableStateOf(AppRoute.CAMERA) }
            val report by physicalCameraManager.report.collectAsState()
            val perf by performanceMonitor.snapshot.collectAsState()
            val freeGb = remember { queryFreeStorageGb() }

            if (!hasCameraPerm) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("XCAM", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = getString(R.string.permission_camera_rationale),
                        color = Color.White.copy(alpha = 0.72f),
                        textAlign = TextAlign.Center,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(20.dp))
                    LiquidGlassSurface(
                        modifier = Modifier.clickable { launcher.launch(requiredPerms) },
                        shape = RoundedCornerShape(20.dp),
                        highlighted = true,
                        accentColor = XcamAmber,
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)
                    ) {
                        Text("Grant Camera & Mic Permissions", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                when (route) {
                    AppRoute.CAMERA -> CameraScreen(
                        cameraEngine = cameraEngine,
                        videoEngine = videoEngine,
                        perfSnapshot = perf,
                        freeStorageGb = freeGb,
                        onOpenDiagnostics = {
                            performanceMonitor.refresh()
                            route = AppRoute.DIAGNOSTICS
                        },
                        onOpenGallery = { route = AppRoute.GALLERY },
                        onOpenSettings = { route = AppRoute.SETTINGS }
                    )
                    AppRoute.DIAGNOSTICS -> DiagnosticsScreen(
                        report = report,
                        perf = perf,
                        onSelectCamera = { info ->
                            physicalCameraManager.selectLens(info)
                            route = AppRoute.CAMERA
                        },
                        onRefresh = {
                            physicalCameraManager.refreshCapabilities()
                            performanceMonitor.refresh()
                        },
                        onBack = { route = AppRoute.CAMERA }
                    )
                    AppRoute.GALLERY -> GalleryScreen(
                        galleryManager = galleryManager,
                        onBack = { route = AppRoute.CAMERA }
                    )
                    AppRoute.SETTINGS -> SettingsScreen(
                        settingsManager = settingsManager,
                        onBack = { route = AppRoute.CAMERA }
                    )
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        horizonLockEngine.stop()
        cameraManager.closeCamera()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraEngine.release()
    }

    private fun queryFreeStorageGb(): Float {
        return runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            (stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)).toFloat()
        }.getOrDefault(0f)
    }
}
