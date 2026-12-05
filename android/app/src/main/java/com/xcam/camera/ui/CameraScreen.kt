package com.xcam.camera.ui

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.HdrOn
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.xcam.camera.camera.CameraEngine
import com.xcam.camera.camera.FlashMode
import com.xcam.camera.data.PerformanceSnapshot
import com.xcam.camera.imaging.ShootingMode
import com.xcam.camera.stabilization.HorizonLockLevel
import com.xcam.camera.video.VideoQualityPreset
import com.xcam.camera.video.VideoRecordingEngine
import com.xcam.camera.zoom.ZoomClassifier
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun CameraScreen(
    cameraEngine: CameraEngine,
    videoEngine: VideoRecordingEngine,
    perfSnapshot: PerformanceSnapshot,
    freeStorageGb: Float,
    onOpenDiagnostics: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val mode by cameraEngine.mode.collectAsState()
    val flash by cameraEngine.flashMode.collectAsState()
    val hdr by cameraEngine.hdrEnabled.collectAsState()
    val ai by cameraEngine.aiEnabled.collectAsState()
    val zoom by cameraEngine.zoomState.collectAsState()
    val pro by cameraEngine.proState.collectAsState()
    val activeCam by cameraEngine.physicalCameraManager.activeCamera.collectAsState()
    val isLensLocked by cameraEngine.physicalCameraManager.isLensLocked.collectAsState()
    val horizonTelemetry by cameraEngine.horizonLockEngine.telemetry.collectAsState()
    val tracking by cameraEngine.trackingEngine.subject.collectAsState()
    val metrics by cameraEngine.frameMetrics.collectAsState()
    val recState by videoEngine.state.collectAsState()
    val statusMsg by cameraEngine.statusMessage.collectAsState()

    var activeSurface by remember { mutableStateOf<Surface?>(null) }
    var showHorizonPanel by remember { mutableStateOf(false) }

    LaunchedEffect(activeSurface, activeCam?.cameraId, mode) {
        val surface = activeSurface ?: return@LaunchedEffect
        cameraEngine.startPreview(surface)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Real Camera2 TextureView preview (no fake/static placeholder)
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                        if (tracking.isLocked) {
                            cameraEngine.trackingEngine.unlock()
                        } else {
                            cameraEngine.trackingEngine.lockAtNormalized(nx, ny)
                        }
                        cameraEngine.updateRepeatingRequest()
                    }
                },
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            activeSurface = Surface(st)
                        }
                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            activeSurface?.release()
                            activeSurface = null
                            return true
                        }
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            }
        )

        // Subject tracking reticle
        if (tracking.isLocked) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset {
                            IntOffset(
                                ((tracking.centerX - 0.08f) * 900).roundToInt(),
                                ((tracking.centerY - 0.08f) * 1600).roundToInt()
                            )
                        }
                        .size(72.dp)
                        .border(1.8.dp, XcamAmber, RoundedCornerShape(10.dp))
                )
            }
        }

        // Horizon Lock 360° artificial horizon overlay
        if (horizonTelemetry.level != HorizonLockLevel.OFF) {
            HorizonLevelReticle(
                deviceRollDeg = horizonTelemetry.deviceRollDeg,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // TOP LIQUID GLASS BAR: Flash, HDR, AI, Diagnostics, Settings, Storage
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LiquidGlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(26.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LiquidGlassIconButton(
                        onClick = { cameraEngine.cycleFlash() },
                        active = flash != FlashMode.OFF,
                        size = 36.dp
                    ) {
                        val icon = when (flash) {
                            FlashMode.OFF -> Icons.Rounded.FlashOff
                            FlashMode.AUTO -> Icons.Rounded.FlashAuto
                            FlashMode.ON -> Icons.Rounded.FlashOn
                            FlashMode.TORCH -> Icons.Rounded.Highlight
                        }
                        Icon(icon, contentDescription = "Flash ${flash.label}", tint = Color.White, modifier = Modifier.size(18.dp))
                    }

                    LiquidGlassIconButton(
                        onClick = { cameraEngine.toggleHdr() },
                        active = hdr,
                        size = 36.dp
                    ) {
                        Icon(Icons.Rounded.HdrOn, contentDescription = "HDR", tint = Color.White, modifier = Modifier.size(18.dp))
                    }

                    LiquidGlassIconButton(
                        onClick = { cameraEngine.toggleAi() },
                        active = ai,
                        activeColor = XcamCyan,
                        size = 36.dp
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = "AI Scene", tint = Color.White, modifier = Modifier.size(18.dp))
                    }

                    if (mode.supportsHorizonLock) {
                        LiquidGlassIconButton(
                            onClick = { showHorizonPanel = !showHorizonPanel },
                            active = horizonTelemetry.level != HorizonLockLevel.OFF,
                            activeColor = XcamCyan,
                            size = 36.dp
                        ) {
                            Icon(Icons.Rounded.ScreenRotation, contentDescription = "Horizon Lock 360", tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }

                    Text(
                        text = "${"%.1f".format(freeStorageGb)} GB",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.8f)
                    )

                    LiquidGlassIconButton(onClick = onOpenDiagnostics, size = 36.dp) {
                        Icon(Icons.Rounded.Info, contentDescription = "Diagnostics", tint = Color.White, modifier = Modifier.size(18.dp))
                    }

                    LiquidGlassIconButton(onClick = onOpenSettings, size = 36.dp) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
            }

            // Active lens + performance/scene strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LiquidGlassSurface(
                    shape = RoundedCornerShape(14.dp),
                    highlighted = isLensLocked,
                    accentColor = XcamCyan,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (isLensLocked) {
                            Icon(Icons.Rounded.Lock, contentDescription = "Locked", tint = XcamCyan, modifier = Modifier.size(12.dp))
                        }
                        Text(
                            text = "${activeCam?.role?.label ?: "No Sensor"} • ID ${activeCam?.cameraId ?: "—"} • ${zoom.rangeType.label}",
                            fontSize = 10.sp,
                            color = Color.White
                        )
                    }
                }

                if (pro.showHistogram && metrics != null) {
                    LiveHistogramView(
                        bins = metrics!!.histogramBins,
                        modifier = Modifier.width(104.dp)
                    )
                }
            }

            // Horizon Lock 360° telemetry & error banner
            if (horizonTelemetry.restrictionError != null) {
                LiquidGlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    highlighted = true,
                    accentColor = XcamRecordRed
                ) {
                    Text(
                        text = horizonTelemetry.restrictionError ?: "",
                        fontSize = 11.sp,
                        color = Color(0xFFFFD6D4)
                    )
                }
            } else if (horizonTelemetry.level != HorizonLockLevel.OFF) {
                LiquidGlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    highlighted = true,
                    accentColor = XcamCyan,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        GlassTelemetryChip("Lens", "UW #${horizonTelemetry.physicalCameraId}", XcamCyan)
                        GlassTelemetryChip("Mode", horizonTelemetry.level.label)
                        GlassTelemetryChip("Roll", "${horizonTelemetry.deviceRollDeg.roundToInt()}°", XcamAmber)
                        GlassTelemetryChip("Crop", "${horizonTelemetry.cropPercentage.roundToInt()}%")
                        GlassTelemetryChip("IMU", "${horizonTelemetry.imuSampleRateHz}Hz")
                    }
                }
            }

            // Expandable Horizon Lock level selector
            if (showHorizonPanel && mode.supportsHorizonLock) {
                LiquidGlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HorizonLockLevel.entries.forEach { lvl ->
                            val selected = horizonTelemetry.level == lvl
                            LiquidGlassSurface(
                                modifier = Modifier.clickable {
                                    cameraEngine.horizonLockEngine.setLevel(lvl, prefer60Fps = true)
                                    scope.launch { activeSurface?.let { cameraEngine.startPreview(it) } }
                                },
                                shape = RoundedCornerShape(12.dp),
                                highlighted = selected,
                                accentColor = XcamCyan,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(lvl.label, fontSize = 11.sp, color = Color.White, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                }
            }

            if (statusMsg != null) {
                LiquidGlassSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    highlighted = true,
                    accentColor = XcamAmber
                ) {
                    Text(statusMsg ?: "", fontSize = 11.sp, color = Color.White)
                }
            }

            if (recState.isRecording) {
                LiquidGlassSurface(
                    shape = RoundedCornerShape(12.dp),
                    highlighted = true,
                    accentColor = XcamRecordRed,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    val m = recState.elapsedSec / 60
                    val s = recState.elapsedSec % 60
                    Text(
                        text = "REC %02d:%02d  •  MIC %d dB  •  %s".format(m, s, recState.audioLevelDb.roundToInt(), perfSnapshot.thermalLabel),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }
            }
        }

        // BOTTOM LIQUID GLASS CONTROLS
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Pro mode sliders (only shown for capabilities supported by the active sensor)
            if (mode == ShootingMode.PRO && activeCam != null) {
                val cam = activeCam!!
                LiquidGlassSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("PRO • ${cam.role.label} (${"%.1f".format(cam.focalLength35mmEq)}mm)", fontSize = 11.sp, color = XcamAmber, fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (cam.supportsRaw) {
                                    Text(
                                        text = if (pro.captureRawDng) "RAW+JPG" else "JPG",
                                        fontSize = 10.sp,
                                        color = if (pro.captureRawDng) XcamAmber else Color.White.copy(alpha = 0.7f),
                                        modifier = Modifier.clickable {
                                            cameraEngine.updateProState { it.copy(captureRawDng = !it.captureRawDng) }
                                        }
                                    )
                                }
                                Text(
                                    text = if (pro.manualExposure) "AE:MAN" else "AE:AUTO",
                                    fontSize = 10.sp,
                                    color = if (pro.manualExposure) XcamAmber else Color.White.copy(alpha = 0.7f),
                                    modifier = Modifier.clickable {
                                        if (cam.supportsManualSensor) {
                                            cameraEngine.updateProState { it.copy(manualExposure = !it.manualExposure) }
                                        }
                                    }
                                )
                            }
                        }
                        cam.isoRange?.let { range ->
                            if (pro.manualExposure) {
                                Text("ISO ${pro.iso}", fontSize = 10.sp, color = Color.White)
                                Slider(
                                    value = pro.iso.toFloat(),
                                    onValueChange = { v -> cameraEngine.updateProState { it.copy(iso = v.roundToInt()) } },
                                    valueRange = range.lower.toFloat()..range.upper.toFloat(),
                                    colors = SliderDefaults.colors(thumbColor = XcamAmber, activeTrackColor = XcamAmber)
                                )
                            }
                        }
                        if (!cam.isFixedFocus) {
                            Text(
                                text = if (pro.manualFocus) "Focus ${"%.2f".format(pro.focusDistanceDiopters)} D" else "Focus Auto",
                                fontSize = 10.sp,
                                color = Color.White
                            )
                            Slider(
                                value = pro.focusDistanceDiopters,
                                onValueChange = { d ->
                                    cameraEngine.updateProState { it.copy(manualFocus = true, focusDistanceDiopters = d) }
                                },
                                valueRange = 0f..cam.minFocusDistanceDiopters,
                                colors = SliderDefaults.colors(thumbColor = XcamCyan, activeTrackColor = XcamCyan)
                            )
                        }
                    }
                }
            }

            // Extreme 120x zoom disclaimer when >= 20x
            zoom.disclaimer?.let { note ->
                Text(
                    text = note,
                    fontSize = 9.sp,
                    color = XcamAmber.copy(alpha = 0.9f),
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
            }

            // Dynamic Zoom Selector (disabled when Horizon Lock pins Ultra-Wide)
            if (!isLensLocked) {
                LiquidGlassSurface(
                    shape = RoundedCornerShape(22.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ZoomClassifier.ZOOM_STAGES.forEach { stage ->
                            val isSelected = kotlin.math.abs(zoom.requestedZoom - stage) < (if (stage < 2f) 0.15f else stage * 0.12f)
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (isSelected) XcamAmber.copy(alpha = 0.28f) else Color.Transparent)
                                    .clickable {
                                        val best = cameraEngine.physicalCameraManager.resolveBestLensForZoom(
                                            stage,
                                            metrics?.scene?.isLowLight == true
                                        )
                                        if (best != null && best.cameraId != activeCam?.cameraId) {
                                            cameraEngine.physicalCameraManager.selectLens(best)
                                        }
                                        cameraEngine.setZoom(stage)
                                    }
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = if (stage < 1f) "${stage}x" else "${stage.roundToInt()}x",
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) XcamAmber else Color.White.copy(alpha = 0.85f)
                                )
                            }
                        }
                    }
                }
            }

            // 14 Flagship Shooting Modes Selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ShootingMode.entries.forEach { m ->
                    val selected = mode == m
                    Text(
                        text = m.label.uppercase(),
                        fontSize = 11.sp,
                        letterSpacing = 0.8.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) XcamAmber else Color.White.copy(alpha = 0.6f),
                        modifier = Modifier
                            .clickable { cameraEngine.setMode(m) }
                            .padding(vertical = 4.dp)
                    )
                }
            }

            // Shutter Row: Gallery | Shutter | Front/Rear Switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LiquidGlassIconButton(onClick = onOpenGallery, size = 52.dp) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Gallery", tint = Color.White, modifier = Modifier.size(22.dp))
                }

                LiquidGlassShutterButton(
                    isVideo = mode.isVideo,
                    isRecording = recState.isRecording,
                    onClick = {
                        if (mode.isVideo) {
                            if (recState.isRecording) {
                                videoEngine.stop()
                                scope.launch { activeSurface?.let { cameraEngine.startPreview(it) } }
                            } else {
                                val preset = if (horizonTelemetry.level != HorizonLockLevel.OFF) {
                                    VideoQualityPreset.EXTREME_LOCK_1080P_60
                                } else {
                                    VideoQualityPreset.FHD_1080P_60
                                }
                                val surfaceRes = videoEngine.prepareRecordingSurface(preset, includeAudio = true)
                                surfaceRes.onSuccess { encSurface ->
                                    scope.launch {
                                        activeSurface?.let { prev ->
                                            cameraEngine.startPreview(prev, encoderSurface = encSurface)
                                            videoEngine.start(scope)
                                        }
                                    }
                                }
                            }
                        } else {
                            cameraEngine.captureStillPhoto()
                        }
                    }
                )

                LiquidGlassIconButton(
                    onClick = {
                        if (!isLensLocked) {
                            cameraEngine.physicalCameraManager.toggleFrontRear()
                        }
                    },
                    size = 52.dp
                ) {
                    Icon(
                        Icons.Rounded.Cameraswitch,
                        contentDescription = "Switch Camera",
                        tint = if (isLensLocked) Color.White.copy(alpha = 0.35f) else Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}
