package com.example

import android.app.Application
import com.example.usb.AppExitTracker

class UsbSwitcherApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppExitTracker.install(this)
    }
}
