package com.kumo.browser

import android.app.Application
import com.google.android.material.color.DynamicColors

class KumoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val isPrivate = PrivateMode.supported() &&
                PrivateMode.currentProcessName(this).endsWith(PrivateMode.PROCESS_SUFFIX)
        if (isPrivate) {
            // Isolated process: own WebView profile (cookies, storage, cache), wiped on exit
            PrivateMode.initPrivateProcess(this)
            MediaHub.serviceEnabled = false
            Favicons.diskEnabled = false
            AdBlocker.strict = true
        } else {
            // Material You: use the wallpaper colours on Android 12+
            DynamicColors.applyToActivitiesIfAvailable(this)
            if (PrivateMode.supported() && !PrivateMode.privateProcessRunning(this)) PrivateMode.wipe(this)
        }
        MediaHub.init(this)
        AdBlocker.init(this)
    }
}
