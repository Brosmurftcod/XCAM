package com.xcam.camera.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.xcamDataStore by preferencesDataStore(name = "xcam_settings")

data class XcamSettings(
    val preferHeif: Boolean = true,
    val enableLiquidGlassShader: Boolean = true,
    val preferHorizonLock60Fps: Boolean = true,
    val smartLensSwitching: Boolean = true,
    val showGridLines: Boolean = true,
    val thermalProtection: Boolean = true,
    val activePresetName: String = "Default"
)

class SettingsManager(private val context: Context) {

    private object Keys {
        val PREFER_HEIF = booleanPreferencesKey("prefer_heif")
        val LIQUID_GLASS = booleanPreferencesKey("liquid_glass_shader")
        val HL_60FPS = booleanPreferencesKey("horizon_lock_60fps")
        val SMART_LENS = booleanPreferencesKey("smart_lens_switching")
        val GRID_LINES = booleanPreferencesKey("grid_lines")
        val THERMAL_GUARD = booleanPreferencesKey("thermal_protection")
        val PRESET_NAME = stringPreferencesKey("active_preset_name")
    }

    val settings: Flow<XcamSettings> = context.xcamDataStore.data.map { prefs ->
        XcamSettings(
            preferHeif = prefs[Keys.PREFER_HEIF] ?: true,
            enableLiquidGlassShader = prefs[Keys.LIQUID_GLASS] ?: true,
            preferHorizonLock60Fps = prefs[Keys.HL_60FPS] ?: true,
            smartLensSwitching = prefs[Keys.SMART_LENS] ?: true,
            showGridLines = prefs[Keys.GRID_LINES] ?: true,
            thermalProtection = prefs[Keys.THERMAL_GUARD] ?: true,
            activePresetName = prefs[Keys.PRESET_NAME] ?: "Default"
        )
    }

    suspend fun update(transform: (XcamSettings) -> XcamSettings) {
        context.xcamDataStore.edit { prefs ->
            val current = XcamSettings(
                preferHeif = prefs[Keys.PREFER_HEIF] ?: true,
                enableLiquidGlassShader = prefs[Keys.LIQUID_GLASS] ?: true,
                preferHorizonLock60Fps = prefs[Keys.HL_60FPS] ?: true,
                smartLensSwitching = prefs[Keys.SMART_LENS] ?: true,
                showGridLines = prefs[Keys.GRID_LINES] ?: true,
                thermalProtection = prefs[Keys.THERMAL_GUARD] ?: true,
                activePresetName = prefs[Keys.PRESET_NAME] ?: "Default"
            )
            val next = transform(current)
            prefs[Keys.PREFER_HEIF] = next.preferHeif
            prefs[Keys.LIQUID_GLASS] = next.enableLiquidGlassShader
            prefs[Keys.HL_60FPS] = next.preferHorizonLock60Fps
            prefs[Keys.SMART_LENS] = next.smartLensSwitching
            prefs[Keys.GRID_LINES] = next.showGridLines
            prefs[Keys.THERMAL_GUARD] = next.thermalProtection
            prefs[Keys.PRESET_NAME] = next.activePresetName
        }
    }
}
