package com.kumo.browser

import android.content.Context
import android.os.Build
import android.view.View
import android.webkit.WebView

/**
 * WebView that keeps believing it is visible when the app goes to the background
 * (Home button / screen off). Without this, Chromium marks the page hidden and pauses
 * every <video> element itself - YouTube / YouTube Music play audio through <video>,
 * so they would stop no matter what the page's JavaScript sees.
 */
class KumoWebView(context: Context) : WebView(context) {

    init {
        if (Build.VERSION.SDK_INT >= 26) {
            // Keep the renderer process at high priority even when not visible,
            // so it is not frozen / killed while playing in the background.
            setRendererPriorityPolicy(RENDERER_PRIORITY_IMPORTANT, false)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if (visibility != View.VISIBLE && Prefs.backgroundPlay(context)) {
            // Ignore GONE / INVISIBLE: the window goes away only because the activity stopped.
            super.onWindowVisibilityChanged(View.VISIBLE)
            return
        }
        super.onWindowVisibilityChanged(visibility)
    }
}
