package com.xcam.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcam.camera.camera.CameraHardwareInfo
import com.xcam.camera.camera.DeviceCameraReport
import com.xcam.camera.data.PerformanceSnapshot

/**
 * Hardware Diagnostics & Performance Dashboard (Phases 1, 3, 12).
 * Displays actual Camera2 capabilities probed on the physical device.
 */
@Composable
fun DiagnosticsScreen(
    report: DeviceCameraReport?,
    perf: PerformanceSnapshot,
    onSelectCamera: (CameraHardwareInfo) -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF07080B))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiquidGlassIconButton(onClick = onBack, size = 38.dp) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Column {
                    Text("Camera2 Diagnostics", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(
                        text = report?.let { "${it.deviceModel} • Android ${it.androidVersion} (API ${it.apiLevel})" } ?: "Inspecting…",
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 11.sp
                    )
                }
            }
            LiquidGlassSurface(
                modifier = Modifier.clickable(onClick = onRefresh),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Re-Probe", color = XcamCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(Modifier.height(12.dp))

        // Live Performance & Thermal Dashboard
        LiquidGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                GlassTelemetryChip("FPS", "%.1f".format(perf.fps), XcamCyan)
                GlassTelemetryChip("Thermal", perf.thermalLabel, if (perf.isThrottling) XcamRecordRed else Color(0xFF4ADE80))
                GlassTelemetryChip("RAM", "${perf.usedMemoryMb} MB")
                GlassTelemetryChip("Top IDs", "${report?.topLevelCameraIds?.size ?: 0}")
            }
        }

        Spacer(Modifier.height(10.dp))

        // Horizon Lock 360° Ultra-Wide Verification Banner
        val uw = report?.resolvedUltraWide
        LiquidGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            highlighted = true,
            accentColor = if (uw != null) Color(0xFF22C55E) else XcamRecordRed,
            contentPadding = PaddingValues(12.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = if (uw != null) "HORIZON LOCK 360° READY — Physical Ultra-Wide ID ${uw.cameraId}"
                    else "HORIZON LOCK 360° BLOCKED — Physical Ultra-Wide Not Exposed",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
                Text(
                    text = uw?.let {
                        "Access: ${it.accessMode} • ${"%.1f".format(it.focalLength35mmEq)}mm eq. • FOV ${"%.0f".format(it.horizontalFovDeg)}° • TS=${it.timestampSource}"
                    } ?: (report?.ultraWideRestrictionReason ?: "Run probe on physical Xiaomi 14."),
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 11.sp
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(report?.allCameras.orEmpty()) { cam ->
                LiquidGlassSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectCamera(cam) },
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                text = "ID ${cam.cameraId} — ${cam.role.label} ${if (cam.isLogicalMultiCamera) "(Logical)" else "(Physical)"}",
                                color = XcamAmber,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                            Text(cam.hardwareLevel, color = XcamCyan, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                        Text(
                            text = "Access: ${cam.accessMode}${cam.parentLogicalId?.let { " via logical #$it" } ?: ""}",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 11.sp
                        )
                        Text(
                            text = "Focal: ${cam.primaryFocalLengthMm}mm (${"%.1f".format(cam.focalLength35mmEq)}mm eq.) • FOV: ${"%.1f".format(cam.horizontalFovDeg)}° • MaxZoom: ${"%.1f".format(cam.maxDigitalZoom)}x",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "OIS:${cam.supportsOis}  EIS:${cam.supportsEis}  RAW:${cam.supportsRaw}  HEIF:${cam.supportsHeif}  HDR10:${cam.supportsTenBitHdr}  MaxRes:${cam.supportsUltraHighRes}",
                            color = Color.White.copy(alpha = 0.75f),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "Max JPEG: ${cam.jpegSizes.firstOrNull() ?: "—"} • FPS: ${cam.fpsRanges.joinToString { "[${it.lower}-${it.upper}]" }}",
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}
