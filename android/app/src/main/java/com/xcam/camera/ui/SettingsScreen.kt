package com.xcam.camera.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcam.camera.data.SettingsManager
import com.xcam.camera.data.XcamSettings
import kotlinx.coroutines.launch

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
            .background(Color(0xFF07080B))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LiquidGlassIconButton(onClick = onBack, size = 38.dp) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text("XCAM Settings & Presets", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        }
        Spacer(Modifier.height(4.dp))

        SettingToggleRow(
            title = "HEIF High-Efficiency Stills",
            subtitle = "Use HEIC when supported by the active sensor",
            checked = settings.preferHeif,
            onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(preferHeif = v) } } }
        )
        SettingToggleRow(
            title = "Optical Liquid Glass AGSL Shaders",
            subtitle = "Real-time GPU edge refraction & specular highlights (disable under heavy thermal load)",
            checked = settings.enableLiquidGlassShader,
            onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(enableLiquidGlassShader = v) } } }
        )
        SettingToggleRow(
            title = "Horizon Lock 360° Prefer 60 FPS",
            subtitle = "Select 1080p60 Extreme Lock stream on Ultra-Wide when supported",
            checked = settings.preferHorizonLock60Fps,
            onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(preferHorizonLock60Fps = v) } } }
        )
        SettingToggleRow(
            title = "Smart Lens Switching",
            subtitle = "Automatically select best rear sensor by zoom/light (always disabled in Horizon Lock)",
            checked = settings.smartLensSwitching,
            onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(smartLensSwitching = v) } } }
        )
        SettingToggleRow(
            title = "Adaptive Thermal Protection",
            subtitle = "Reduce computational burst size when PowerManager reports SEVERE thermal status",
            checked = settings.thermalProtection,
            onCheckedChange = { v -> scope.launch { settingsManager.update { it.copy(thermalProtection = v) } } }
        )
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    LiquidGlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp)
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}
