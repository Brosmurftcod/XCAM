package com.xcam.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcam.camera.data.SettingsManager
import com.xcam.camera.data.XcamSettings
import kotlinx.coroutines.launch

/**
 * Clean grouped AMOLED Settings screen.
 */
@Composable
fun SettingsScreen(
    settingsManager: SettingsManager,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val settings by settingsManager.settings.collectAsState(initial = XcamSettings())

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SurfaceBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LiquidGlassIconButton(onClick = onBack, size = 38.dp, subtle = true) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = TextPrimary)
            }
            Text("Settings", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }

        SettingsGroup(title = "CAPTURE & FORMAT") {
            SettingToggleRow(
                title = "HEIF High-Efficiency Stills",
                subtitle = "Smaller files with preserved quality where supported",
                checked = settings.preferHeif,
                onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(preferHeif = v) } } }
            )
            HorizontalDivider(color = HairlineSubtle, thickness = 0.6.dp)
            SettingToggleRow(
                title = "Smart Lens Switching",
                subtitle = "Automatically route between Ultra-Wide, Main, and Telephoto",
                checked = settings.smartLensSwitching,
                onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(smartLensSwitching = v) } } }
            )
        }

        SettingsGroup(title = "VIDEO & STABILIZATION") {
            SettingToggleRow(
                title = "Horizon Lock 60 FPS",
                subtitle = "Prefer 1080p60 stream on physical Ultra-Wide when supported",
                checked = settings.preferHorizonLock60Fps,
                onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(preferHorizonLock60Fps = v) } } }
            )
        }

        SettingsGroup(title = "PERFORMANCE & INTERFACE") {
            SettingToggleRow(
                title = "Optical Glass Shaders",
                subtitle = "GPU edge refraction effects on supported Android versions",
                checked = settings.enableLiquidGlassShader,
                onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(enableLiquidGlassShader = v) } } }
            )
            HorizontalDivider(color = HairlineSubtle, thickness = 0.6.dp)
            SettingToggleRow(
                title = "Thermal Protection",
                subtitle = "Adapt computational workload when device temperature rises",
                checked = settings.thermalProtection,
                onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(thermalProtection = v) } } }
            )
        }

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp,
            color = TextMuted,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(SurfaceElevated)
                .border(0.6.dp, HairlineSubtle, RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 14.dp)) {
            Text(title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, color = TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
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
