package com.xcam.camera.data

import android.content.Context
import android.os.Debug
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PerformanceSnapshot(
    val fps: Float = 0f,
    val frameLatencyMs: Float = 0f,
    val thermalStatus: Int = PowerManager.THERMAL_STATUS_NONE,
    val thermalLabel: String = "Nominal",
    val isThrottling: Boolean = false,
    val usedMemoryMb: Long = 0L
)

class PerformanceMonitor(context: Context) {
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var frameCount = 0
    private var windowStartNs = 0L
    private var lastFps = 0f

    private val _snapshot = MutableStateFlow(PerformanceSnapshot())
    val snapshot: StateFlow<PerformanceSnapshot> = _snapshot.asStateFlow()

    fun onFrameCompleted(latencyMs: Float = 0f) {
        val now = System.nanoTime()
        if (windowStartNs == 0L) windowStartNs = now
        frameCount++
        val elapsed = now - windowStartNs
        if (elapsed >= 1_000_000_000L) {
            lastFps = (frameCount * 1e9 / elapsed).toFloat()
            frameCount = 0
            windowStartNs = now
            refresh(latencyMs)
        }
    }

    fun refresh(latencyMs: Float = _snapshot.value.frameLatencyMs) {
        val status = runCatching { powerManager.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        val label = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "Nominal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Warm"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Emergency"
            else -> "Unknown"
        }
        val memInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memInfo)
        val pssMb = memInfo.totalPss / 1024L

        _snapshot.value = PerformanceSnapshot(
            fps = lastFps,
            frameLatencyMs = latencyMs,
            thermalStatus = status,
            thermalLabel = label,
            isThrottling = status >= PowerManager.THERMAL_STATUS_SEVERE,
            usedMemoryMb = pssMb
        )
    }
}
