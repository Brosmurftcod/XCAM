package com.xcam.camera

import android.app.Application
import com.xcam.camera.di.DefaultXcamContainer
import com.xcam.camera.di.XcamAppContainer

class XcamApplication : Application() {
    lateinit var container: XcamAppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = DefaultXcamContainer(this)
    }
}
