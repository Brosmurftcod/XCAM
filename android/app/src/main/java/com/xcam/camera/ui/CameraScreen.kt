package com.xcam.camera.ui

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.HdrOn
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RawOn
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.rememberAsyncImagePainter
import com.xcam.camera.camera.AspectRatio
import com.xcam.camera.camera.AspectRatioMath
import com.xcam.camera.camera.CameraEngine
import com.xcam.camera.camera.FlashMode
import com.xcam.camera.imaging.ShootingMode
import com.xcam.camera.stabilization.HorizonLockLevel
import com.xcam.camera.video.VideoQualityPreset
import com.xcam.camera.video.VideoRecordingEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Modern Flagship Camera Screen for XCAM (Xiaomi 14).
 *
 * Highlights:
 * - True AMOLED pitch-black minimalism; viewfinder is the undisputed hero.
 * - Zero-stretch centered camera preview (4:3, 16:9, 1:1) with exact Matrix center-crop.
 * - Only TWO modes: PHOTO and VIDEO via animated segmented capsule.
 * - Tap-to-focus reticle animates at exact tapped coordinates; 90ms shutter blink feedback.
 * - Live latest-capture thumbnail inside Gallery shortcut button.
 * - Scrim-backed modern bottom control sheet (Aspect Ratio, Horizon Lock, HDR, Grid, RAW).
 * - Full predictive-back / BackHandler support and edge-gesture exclusion on zoom bar.
 */
@Composable
fun CameraScreen(
    cameraEngine: CameraEngine,
    videoEngine: VideoRecordingEngine,
    onOpenDiagnostics: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current

    val mode by cameraEngine.mode.collectAsState()
    val aspectRatio by cameraEngine.aspectRatio.collectAsState()
    val bufferSize by cameraEngine.previewBufferSize.collectAsState()
    val flash by cameraEngine.flashMode.collectAsState()
    val hdr by cameraEngine.hdrEnabled.collectAsState()
    val options by cameraEngine.options.collectAsState()
    val zoom by cameraEngine.zoomState.collectAsState()
    val activeCam by cameraEngine.physicalCameraManager.activeCamera.collectAsState()
    val activePhysicalId by cameraEngine.physicalCameraManager.activePhysicalIdFromHal.collectAsState()
    val isLensLocked by cameraEngine.physicalCameraManager.isLensLocked.collectAsState()
    val horizonTelemetry by cameraEngine.horizonLockEngine.telemetry.collectAsState()
    val recState by videoEngine.state.collectAsState()
    val statusMsg by cameraEngine.statusMessage.collectAsState()
    val lastPhotoUri by cameraEngine.lastSavedPhotoUri.collectAsState()

    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var activeSurface by remember { mutableStateOf<Surface?>(null) }
    var previewW by remember { mutableIntStateOf(1080) }
    var previewH by remember { mutableIntStateOf(1440) }
    var showControlSheet by remember { mutableStateOf(false) }
    var showGrid by remember { mutableStateOf(false) }
    var sessionNonce by remember { mutableIntStateOf(0) }

    // Exact tap-to-focus coordinates
    var focusTapVisible by remember { mutableStateOf(false) }
    var focusTapX by remember { mutableFloatStateOf(0f) }
    var focusTapY by remember { mutableFloatStateOf(0f) }
    var shutterFlash by remember { mutableStateOf(false) }

    val focusScale by animateFloatAsState(
        targetValue = if (focusTapVisible) 1f else 1.28f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "focusReticleScale"
    )

    // Proper Android Back Navigation: dismiss sheet first, safely stop recording before exit
    BackHandler(enabled = showControlSheet || recState.isRecording) {
        when {
            showControlSheet -> showControlSheet = false
            recState.isRecording -> {
                videoEngine.stop()
                if (!cameraEngine.attachLiveEncoderSurface(null, 1920, 1080)) {
                    sessionNonce++
                }
            }
        }
    }

    // Apply zero-stretch center-crop Matrix transform whenever buffer/view changes
    LaunchedEffect(textureViewRef, previewW, previewH, bufferSize, horizonTelemetry.level, mode) {
        val tv = textureViewRef ?: return@LaunchedEffect
        if (previewW <= 0 || previewH <= 0) return@LaunchedEffect
        val displayRotDeg = when (runCatching { context.display?.rotation }.getOrNull()) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        cameraEngine.setDisplayRotationDegrees(displayRotDeg)

        if (horizonTelemetry.level != HorizonLockLevel.OFF && mode.isVideo) {
            tv.setTransform(Matrix())
            cameraEngine.updateWarpViewport(previewW, previewH)
        } else {
            val params = AspectRatioMath.computeCenterCropTransform(
                viewW = previewW.toFloat(),
                viewH = previewH.toFloat(),
                bufferW = bufferSize.width,
                bufferH = bufferSize.height,
                displayRotationDeg = displayRotDeg
            )
            val matrix = Matrix().apply {
                setScale(params.scaleX, params.scaleY, params.pivotX, params.pivotY)
                if (params.rotationDeg != 0f) {
                    postRotate(params.rotationDeg, params.pivotX, params.pivotY)
                }
            }
            tv.setTransform(matrix)
        }
    }

    // Deduplicated Camera2 session lifecycle trigger
    LaunchedEffect(activeSurface, activeCam?.cameraId, activeCam?.parentLogicalId, mode, aspectRatio, horizonTelemetry.level, sessionNonce) {
        val surface = activeSurface ?: return@LaunchedEffect
        cameraEngine.startPreview(
            surface = surface,
            previewViewW = previewW,
            previewViewH = previewH
        )
    }

    LaunchedEffect(focusTapVisible, focusTapX, focusTapY) {
        if (focusTapVisible) {
            delay(1100)
            focusTapVisible = false
        }
    }

    LaunchedEffect(shutterFlash) {
        if (shutterFlash) {
            delay(85)
            shutterFlash = false
        }
    }

    val zoomStops = remember(activeCam?.isRear, cameraEngine.physicalCameraManager.report.value) {
        if (activeCam?.isRear == false) listOf(1.0f) else cameraEngine.physicalCameraManager.getCompactZoomStops()
    }

    val latestThumbUri = recState.lastSavedUri ?: lastPhotoUri

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SurfaceBlack)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1. ULTRA-CLEAN TOP ACTION BAR
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Flash (Photo) / Torch (Video)
                LiquidGlassIconButton(
                    onClick = { cameraEngine.cycleFlash() },
                    active = flash != FlashMode.OFF,
                    subtle = true,
                    size = 38.dp
                ) {
                    val icon = when (flash) {
                        FlashMode.OFF -> Icons.Rounded.FlashOff
                        FlashMode.AUTO -> Icons.Rounded.FlashAuto
                        FlashMode.ON -> Icons.Rounded.FlashOn
                        FlashMode.TORCH -> Icons.Rounded.Highlight
                    }
                    Icon(
                        icon,
                        contentDescription = "Flash ${flash.label}",
                        tint = if (flash != FlashMode.OFF) XcamAmber else TextPrimary.copy(alpha = 0.88f),
                        modifier = Modifier.size(20.dp)
                    )
                }

                // Center: Aspect Ratio pill + (Video-only) Horizon Lock quick cycle
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFF14151A))
                            .border(0.6.dp, HairlineSubtle, CircleShape)
                            .clickable(enabled = !recState.isRecording) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                cameraEngine.cycleAspectRatio()
                            }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = aspectRatio.label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                            color = if (recState.isRecording) TextMuted else TextPrimary
                        )
                    }

                    if (mode.isVideo) {
                        val hlActive = horizonTelemetry.level != HorizonLockLevel.OFF
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (hlActive) XcamCyan.copy(alpha = 0.16f) else Color(0xFF14151A))
                                .border(
                                    0.65.dp,
                                    if (hlActive) XcamCyan.copy(alpha = 0.6f) else HairlineSubtle,
                                    CircleShape
                                )
                                .clickable(enabled = !recState.isRecording) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val next = horizonTelemetry.level.next()
                                    cameraEngine.horizonLockEngine.setLevel(next, prefer60Fps = true, aspectRatio = aspectRatio)
                                }
                                .padding(horizontal = 11.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.ScreenRotation,
                                    contentDescription = "Horizon Lock",
                                    tint = if (hlActive) XcamCyan else TextPrimary.copy(alpha = 0.8f),
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (hlActive) horizonTelemetry.level.shortLabel else "Level",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (hlActive) XcamCyan else TextPrimary.copy(alpha = 0.85f)
                                )
                            }
                        }
                    }
                }

                // Quick Control Drawer Toggle
                LiquidGlassIconButton(
                    onClick = { showControlSheet = !showControlSheet },
                    active = showControlSheet,
                    subtle = true,
                    size = 38.dp
                ) {
                    Icon(
                        Icons.Rounded.Tune,
                        contentDescription = "Controls",
                        tint = if (showControlSheet) XcamAmber else TextPrimary.copy(alpha = 0.88f),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // 2. HERO VIEWFINDER (ZERO-STRETCH, CENTERED, ROUNDED CORNERS)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspectRatio.portraitWidthOverHeight, matchHeightConstraintsFirst = false)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF0A0B0E))
                        .pointerInput(isLensLocked) {
                            detectTransformGestures { _, _, zoomChange, _ ->
                                if (!isLensLocked && abs(zoomChange - 1f) > 0.005f) {
                                    val next = (zoom.requestedZoom * zoomChange).coerceIn(0.6f, 30f)
                                    cameraEngine.applyZoom(next)
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                if (showControlSheet) {
                                    showControlSheet = false
                                    return@detectTapGestures
                                }
                                focusTapX = offset.x
                                focusTapY = offset.y
                                focusTapVisible = true
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                cameraEngine.trackingEngine.lockAtNormalized(nx, ny)
                                cameraEngine.updateRepeatingRequest()
                            }
                        }
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                textureViewRef = this
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                        previewW = w
                                        previewH = h
                                        st.setDefaultBufferSize(bufferSize.width, bufferSize.height)
                                        activeSurface = Surface(st)
                                    }
                                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                                        previewW = w
                                        previewH = h
                                    }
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

                    // Optional rule-of-thirds composition grid
                    if (showGrid) {
                        RuleOfThirdsGrid(modifier = Modifier.fillMaxSize())
                    }

                    // Shutter capture blink feedback
                    OverlayFadeVisibility(
                        visible = shutterFlash,
                        enterDurationMs = 30,
                        exitDurationMs = 110
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.72f))
                        )
                    }

                    // Tap-to-focus reticle anchored at the ACTUAL tapped coordinate
                    OverlayFadeVisibility(
                        visible = focusTapVisible,
                        enterDurationMs = 120,
                        exitDurationMs = 260
                    ) {
                        val halfPx = with(density) { 32.dp.toPx() }
                        FocusReticle(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        (focusTapX - halfPx).roundToInt(),
                                        (focusTapY - halfPx).roundToInt()
                                    )
                                }
                                .scale(focusScale)
                        )
                    }

                    // Razor-thin Leica-style horizon level bar (Video + Horizon Lock only)
                    if (mode.isVideo && horizonTelemetry.level != HorizonLockLevel.OFF) {
                        HorizonLevelReticle(
                            deviceRollDeg = horizonTelemetry.deviceRollDeg,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    // Clean recording timer pill
                    if (recState.isRecording) {
                        val m = recState.elapsedSec / 60
                        val s = recState.elapsedSec % 60
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 14.dp)
                                .clip(CircleShape)
                                .background(Color(0xCC121216))
                                .border(0.6.dp, XcamRecordRed.copy(alpha = 0.55f), CircleShape)
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(XcamRecordRed)
                            )
                            Text(
                                text = "%02d:%02d".format(m, s),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                letterSpacing = 0.6.sp
                            )
                        }
                    }

                    // Only show alert banner when hardware reports a real error/restriction
                    val alertText = horizonTelemetry.restrictionError ?: statusMsg
                    if (alertText != null) {
                        LiquidGlassSurface(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            shape = RoundedCornerShape(14.dp),
                            highlighted = true,
                            accentColor = XcamAmber,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(alertText, fontSize = 11.sp, color = TextPrimary, lineHeight = 15.sp)
                        }
                    }

                    // Compact floating zoom selector at bottom edge of preview
                    if (!isLensLocked && zoomStops.size > 1) {
                        LiquidGlassSurface(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 14.dp)
                                .systemGestureExclusion(),
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 5.dp, vertical = 4.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                zoomStops.forEach { stop ->
                                    val selected = abs(zoom.requestedZoom - stop) < (if (stop < 2f) 0.18f else 0.35f)
                                    val displayTxt = when {
                                        selected && abs(zoom.requestedZoom - stop) > 0.08f -> "%.1fx".format(zoom.requestedZoom)
                                        selected -> if (stop % 1f == 0f) "${stop.roundToInt()}×" else "%.1f×".format(stop)
                                        stop % 1f == 0f -> "${stop.roundToInt()}"
                                        else -> "%.1f".format(stop)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(width = if (selected) 44.dp else 32.dp, height = 28.dp)
                                            .clip(CircleShape)
                                            .background(if (selected) Color(0x38FFFFFF) else Color.Transparent)
                                            .clickable {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                cameraEngine.applyZoom(stop)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = displayTxt,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) XcamAmber else TextPrimary.copy(alpha = 0.85f)
                                        )
                                    }
                                }
                            }
                        }
                    } else if (isLensLocked) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 14.dp)
                                .clip(CircleShape)
                                .background(Color(0x990C0E12))
                                .border(0.6.dp, XcamCyan.copy(alpha = 0.45f), CircleShape)
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = "Ultra-Wide #${activePhysicalId ?: activeCam?.cameraId ?: "—"} · Locked",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = XcamCyan
                            )
                        }
                    }
                }
            }

            // 3. REFINED BOTTOM DECK (2-MODE CAPSULE + SHUTTER ROW)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                ModernModePill(
                    labels = ShootingMode.entries.map { it.label.uppercase() },
                    selectedIndex = ShootingMode.entries.indexOf(mode),
                    enabled = !recState.isRecording,
                    onSelect = { idx ->
                        cameraEngine.setMode(ShootingMode.entries[idx])
                    }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 40.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Gallery button showing live thumbnail of latest capture
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(SurfaceElevated)
                            .border(1.dp, HairlineLight, CircleShape)
                            .clickable(enabled = !recState.isRecording) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenGallery()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (latestThumbUri != null) {
                            Image(
                                painter = rememberAsyncImagePainter(latestThumbUri),
                                contentDescription = "Open Gallery",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                Icons.Rounded.PhotoLibrary,
                                contentDescription = "Open Gallery",
                                tint = TextPrimary.copy(alpha = 0.85f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // Primary Precision Shutter
                    LiquidGlassShutterButton(
                        isVideo = mode.isVideo,
                        isRecording = recState.isRecording,
                        onClick = {
                            if (mode.isVideo) {
                                if (recState.isRecording) {
                                    videoEngine.stop()
                                    if (!cameraEngine.attachLiveEncoderSurface(null, 1920, 1080)) {
                                        sessionNonce++
                                    }
                                } else {
                                    val hlActive = horizonTelemetry.level != HorizonLockLevel.OFF
                                    val dim = AspectRatioMath.selectVideoDimensions(
                                        target = aspectRatio,
                                        prefer4K = false,
                                        horizonLockActive = hlActive
                                    )
                                    val preset = if (hlActive) VideoQualityPreset.EXTREME_LOCK_1080P_60 else VideoQualityPreset.FHD_1080P_60
                                    videoEngine.prepareRecordingSurface(
                                        preset = preset,
                                        includeAudio = true,
                                        customSize = Size(dim.width, dim.height)
                                    ).onSuccess { encSurface ->
                                        if (cameraEngine.attachLiveEncoderSurface(encSurface, dim.width, dim.height)) {
                                            videoEngine.start(scope)
                                        } else {
                                            scope.launch {
                                                activeSurface?.let { prev ->
                                                    cameraEngine.startPreview(
                                                        surface = prev,
                                                        previewViewW = previewW,
                                                        previewViewH = previewH,
                                                        encoderSurface = encSurface,
                                                        encW = dim.width,
                                                        encH = dim.height
                                                    )
                                                    videoEngine.start(scope)
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                shutterFlash = true
                                cameraEngine.captureStillPhoto()
                            }
                        }
                    )

                    // Switch Front / Rear Camera
                    LiquidGlassIconButton(
                        onClick = { cameraEngine.physicalCameraManager.toggleFrontRear() },
                        enabled = !isLensLocked && !recState.isRecording,
                        size = 48.dp
                    ) {
                        Icon(
                            Icons.Rounded.Cameraswitch,
                            contentDescription = "Switch Camera",
                            tint = if (isLensLocked || recState.isRecording) TextMuted else TextPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }

        // 4. MODERN SCRIM-BACKED BOTTOM CONTROL SHEET
        AnimatedVisibility(
            visible = showControlSheet,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.52f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { showControlSheet = false }
            )
        }

        AnimatedVisibility(
            visible = showControlSheet,
            enter = slideInVertically(
                initialOffsetY = { it / 2 },
                animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
            ) + fadeIn(tween(180)),
            exit = slideOutVertically(
                targetOffsetY = { it / 2 },
                animationSpec = tween(160)
            ) + fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(SurfaceSheet)
                    .border(0.65.dp, HairlineLight, RoundedCornerShape(28.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Drag handle
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color(0x33FFFFFF))
                )

                // Aspect Ratio Segmented Selector
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("ASPECT RATIO", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, color = TextMuted)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AspectRatio.entries.forEach { ratio ->
                            val selected = aspectRatio == ratio
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (selected) XcamAmber.copy(alpha = 0.16f) else Color(0xFF1A1C22))
                                    .border(0.7.dp, if (selected) XcamAmber.copy(alpha = 0.6f) else HairlineSubtle, RoundedCornerShape(14.dp))
                                    .clickable(enabled = !recState.isRecording) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        cameraEngine.setAspectRatio(ratio)
                                    }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = ratio.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) XcamAmber else TextPrimary
                                )
                            }
                        }
                    }
                }

                // Video-only Horizon Lock Segmented Selector
                if (mode.isVideo) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("HORIZON LOCK · ULTRA-WIDE", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, color = TextMuted)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            HorizonLockLevel.entries.forEach { lvl ->
                                val selected = horizonTelemetry.level == lvl
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (selected) XcamCyan.copy(alpha = 0.16f) else Color(0xFF1A1C22))
                                        .border(0.7.dp, if (selected) XcamCyan.copy(alpha = 0.6f) else HairlineSubtle, RoundedCornerShape(14.dp))
                                        .clickable(enabled = !recState.isRecording) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            cameraEngine.horizonLockEngine.setLevel(lvl, prefer60Fps = true, aspectRatio = aspectRatio)
                                        }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = lvl.label,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) XcamCyan else TextPrimary
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HairlineSubtle, thickness = 0.6.dp)

                SheetToggleRow(
                    icon = Icons.Rounded.HdrOn,
                    label = "HDR",
                    checked = hdr,
                    onCheckedChange = { cameraEngine.toggleHdr() }
                )
                SheetToggleRow(
                    icon = Icons.Rounded.GridOn,
                    label = "Composition Grid",
                    checked = showGrid,
                    onCheckedChange = { showGrid = it }
                )
                if (activeCam?.supportsRaw == true && !mode.isVideo) {
                    SheetToggleRow(
                        icon = Icons.Rounded.RawOn,
                        label = "RAW Capture (DNG + JPG)",
                        checked = options.captureRawDng,
                        onCheckedChange = { v ->
                            cameraEngine.updateOptions { it.copy(captureRawDng = v) }
                            sessionNonce++
                        }
                    )
                }

                HorizontalDivider(color = HairlineSubtle, thickness = 0.6.dp)

                SheetActionRow(
                    icon = Icons.Rounded.Memory,
                    label = "Camera2 Hardware Info",
                    trailing = activeCam?.let { "${it.role.label} #${activePhysicalId ?: it.cameraId}" } ?: "",
                    onClick = {
                        showControlSheet = false
                        onOpenDiagnostics()
                    }
                )
                SheetActionRow(
                    icon = Icons.Rounded.Tune,
                    label = "All Settings",
                    trailing = "",
                    onClick = {
                        showControlSheet = false
                        onOpenSettings()
                    }
                )
            }
        }
    }
}

@Composable
private fun OverlayFadeVisibility(
    visible: Boolean,
    enterDurationMs: Int,
    exitDurationMs: Int,
    content: @Composable () -> Unit
) {
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(enterDurationMs)),
        exit = fadeOut(tween(exitDurationMs))
    ) {
        content()
    }
}

@Composable
private fun SheetToggleRow(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(19.dp))
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = SurfaceBlack,
                checkedTrackColor = XcamAmber,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = Color(0xFF23252C),
                uncheckedBorderColor = Color.Transparent
            )
        )
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    trailing: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(19.dp))
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (trailing.isNotEmpty()) {
                Text(trailing, fontSize = 11.sp, color = TextMuted)
            }
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
