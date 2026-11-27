package com.kumo.browser

import android.app.Application
import com.google.android.material.color.DynamicColors

class KumoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Material You: use the wallpaper colours on Android 12+
        DynamicColors.applyToActivitiesIfAvailable(this)
        MediaHub.init(this)
        AdBlocker.init(this)
    }
}
