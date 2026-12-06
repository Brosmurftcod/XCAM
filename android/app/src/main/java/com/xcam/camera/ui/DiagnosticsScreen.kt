package com.xcam.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcam.camera.camera.CameraHardwareInfo
import com.xcam.camera.camera.DeviceCameraReport
import com.xcam.camera.data.PerformanceSnapshot

/**
 * Clean modern Camera2 Hardware Diagnostics & Performance screen.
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
            .background(SurfaceBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LiquidGlassIconButton(onClick = onBack, size = 38.dp, subtle = true) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                }
                Column {
                    Text("Hardware Info", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Text(
                        text = report?.let { "${it.deviceModel} · Android ${it.androidVersion} (API ${it.apiLevel})" } ?: "Inspecting…",
                        color = TextMuted,
                        fontSize = 11.sp
                    )
                }
            }
            LiquidGlassIconButton(onClick = onRefresh, size = 38.dp, subtle = true) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Re-probe", tint = TextPrimary, modifier = Modifier.size(19.dp))
            }
        }

        Spacer(Modifier.height(14.dp))

        // Clean metrics strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(SurfaceElevated)
                .border(0.6.dp, HairlineSubtle, RoundedCornerShape(18.dp))
                .padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            GlassTelemetryChip("FPS", "%.0f".format(perf.fps), XcamCyan)
            GlassTelemetryChip("Thermal", perf.thermalLabel, if (perf.isThrottling) XcamRecordRed else XcamGreen)
            GlassTelemetryChip("RAM", "${perf.usedMemoryMb} MB")
            GlassTelemetryChip("IDs", "${report?.topLevelCameraIds?.size ?: 0}")
        }

        Spacer(Modifier.height(10.dp))

        // Horizon Lock physical Ultra-Wide readiness card
        val uw = report?.resolvedUltraWide
        val statusColor = if (uw != null) XcamGreen else XcamRecordRed
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(statusColor.copy(alpha = 0.08f))
                .border(0.65.dp, statusColor.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = if (uw != null) "Horizon Lock Ready · Ultra-Wide #${uw.cameraId}" else "Ultra-Wide Restricted by HAL",
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
                Text(
                    text = uw?.let {
                        "${it.accessMode} · ${"%.1f".format(it.focalLength35mmEq)}mm eq · ${"%.0f".format(it.horizontalFovDeg)}° FOV"
                    } ?: (report?.ultraWideRestrictionReason ?: "Open on Xiaomi 14 to probe Camera2."),
                    color = TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "DETECTED SENSORS (TAP TO ACTIVATE)",
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp,
            color = TextMuted,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
        )

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(report?.allCameras.orEmpty()) { cam ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(SurfaceElevated)
                        .border(0.6.dp, HairlineSubtle, RoundedCornerShape(18.dp))
                        .clickable { onSelectCamera(cam) }
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${cam.role.label} · ID ${cam.cameraId}",
                            color = XcamAmber,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "${if (cam.isLogicalMultiCamera) "LOGICAL" else "PHYSICAL"} · ${cam.hardwareLevel}",
                            color = TextMuted,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Text(
                        text = "${cam.primaryFocalLengthMm}mm (${"%.1f".format(cam.focalLength35mmEq)}mm eq) · ${"%.0f".format(cam.horizontalFovDeg)}° FOV · Max ${"%.1f".format(cam.maxDigitalZoom)}×",
                        color = TextPrimary.copy(alpha = 0.88f),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    val badges = buildList {
                        if (cam.supportsOis) add("OIS")
                        if (cam.supportsEis) add("EIS")
                        if (cam.supportsRaw) add("RAW")
                        if (cam.supportsHeif) add("HEIF")
                        if (cam.supportsTenBitHdr) add("10-bit HDR")
                    }
                    if (badges.isNotEmpty()) {
                        Text(
                            text = badges.joinToString("  ·  "),
                            color = XcamCyan.copy(alpha = 0.9f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Text(
                        text = "Max Still: ${cam.jpegSizes.firstOrNull() ?: "—"} · ${cam.accessMode}${cam.parentLogicalId?.let { " (via #$it)" } ?: ""}",
                        color = TextMuted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}
