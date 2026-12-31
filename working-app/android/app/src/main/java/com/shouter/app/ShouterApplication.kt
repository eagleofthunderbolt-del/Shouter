package com.shouter.app

import android.app.Application
import android.util.Log

class ShouterApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (!ProfileDeletionCleanup.onProcessStart(this)) {
            Log.w("Shouter", "One or more deleted browser profile cleanup operations remain pending for a future process start.")
        }
    }
}
