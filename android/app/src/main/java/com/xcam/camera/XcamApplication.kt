package com.xcam.camera

import android.app.Application
import com.xcam.camera.data.SettingsManager

class XcamApplication : Application() {
    lateinit var settingsManager: SettingsManager
        private set

    override fun onCreate() {
        super.onCreate()
        settingsManager = SettingsManager(this)
    }
}
