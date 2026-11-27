package com.kumo.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import org.json.JSONObject
import java.lang.ref.WeakReference

/** Media state reported by a page. */
data class MediaState(
    val playing: Boolean = false,
    val isVideo: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artwork: String = "",
    val duration: Double = 0.0,
    val position: Double = 0.0,
    val rate: Double = 1.0,
    val width: Int = 0,
    val height: Int = 0,
    val hasNext: Boolean = false,
    val hasPrev: Boolean = false,
    val page: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Process-wide hub that knows which WebView / frame is currently playing media and routes
 * commands (from the notification, lock screen, PiP buttons) back to it.
 */
object MediaHub {
    interface Listener {
        fun onMediaStateChanged(webView: WebView, state: MediaState) {}
        fun onPipReady(webView: WebView, width: Int, height: Int) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private var activeView: WeakReference<WebView>? = null
    private var activeProxy: JavaScriptReplyProxy? = null
    private var activeIsMainFrame = true
    private val mainFrameProxies = java.util.WeakHashMap<WebView, JavaScriptReplyProxy>()
    private val listeners = mutableSetOf<Listener>()
    private lateinit var appContext: Context

    var state: MediaState = MediaState()
        private set

    /** False in the private process: no media notification / lock screen controls. */
    var serviceEnabled = true

    /** Label of the owner of the playing web view (browser or a web app) for the notification. */
    var ownerLabel: String = ""
    var ownerIntentFactory: (() -> android.content.Intent)? = null

    fun init(c: Context) {
        appContext = c.applicationContext
    }

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)

    val activeWebView: WebView? get() = activeView?.get()

    fun onMessage(view: WebView, json: String, isMainFrame: Boolean, proxy: JavaScriptReplyProxy) {
        val o = try { JSONObject(json) } catch (e: Exception) { return }
        when (o.optString("type")) {
            "hello" -> if (isMainFrame) mainFrameProxies[view] = proxy
            "media" -> {
                val s = MediaState(
                    playing = o.optBoolean("playing"),
                    isVideo = o.optBoolean("isVideo"),
                    title = o.optString("title"),
                    artist = o.optString("artist"),
                    album = o.optString("album"),
                    artwork = o.optString("artwork"),
                    duration = o.optDouble("duration", 0.0).let { if (it.isNaN()) 0.0 else it },
                    position = o.optDouble("position", 0.0).let { if (it.isNaN()) 0.0 else it },
                    rate = o.optDouble("rate", 1.0),
                    width = o.optInt("width"),
                    height = o.optInt("height"),
                    hasNext = o.optBoolean("hasNext"),
                    hasPrev = o.optBoolean("hasPrev"),
                    page = o.optString("page"),
                )
                // A paused report from a non-active view must not steal the session
                if (!s.playing && activeView?.get() != null && activeView?.get() !== view) return
                if (s.playing) pauseOthers(view, proxy)
                activeView = WeakReference(view)
                activeProxy = proxy
                activeIsMainFrame = isMainFrame
                state = s
                listeners.toList().forEach { it.onMediaStateChanged(view, s) }
                MediaPlaybackService.update(appContext)
            }
            "pipReady" -> {
                val w = o.optInt("width", 16)
                val h = o.optInt("height", 9)
                listeners.toList().forEach { it.onPipReady(view, w, h) }
            }
        }
    }

    /** When something new starts playing, pause media in other web views (like a real player). */
    private fun pauseOthers(view: WebView, proxy: JavaScriptReplyProxy) {
        val prevView = activeView?.get()
        val prevProxy = activeProxy
        if (prevProxy != null && prevProxy !== proxy && state.playing && prevView !== view) {
            try { prevProxy.postMessage(cmdJson("pause")) } catch (_: Exception) {}
        }
    }

    private fun cmdJson(cmd: String, arg: Double = 0.0) =
        JSONObject().put("cmd", cmd).put("arg", arg).toString()

    fun command(cmd: String, arg: Double = 0.0) {
        main.post {
            val p = activeProxy ?: return@post
            try { p.postMessage(cmdJson(cmd, arg)) } catch (_: Exception) {}
        }
    }

    /** Ask the page to lay out its video for PiP. Returns false if no video known. */
    fun requestPipLayout(view: WebView): Boolean {
        val playingHere = activeView?.get() === view && state.isVideo
        val mainProxy = mainFrameProxies[view]
        if (playingHere) {
            val p = activeProxy
            if (!activeIsMainFrame) {
                // The video lives in an iframe – the top frame enlarges that iframe
                try { mainProxy?.postMessage(cmdJson("pipEnter", 1.0)) } catch (_: Exception) {}
            }
            try { p?.postMessage(cmdJson("pipEnter")) } catch (_: Exception) {}
            return true
        }
        try { mainProxy?.postMessage(cmdJson("pipEnter", 1.0)) } catch (_: Exception) {}
        return false
    }

    fun exitPipLayout(view: WebView) {
        val msg = cmdJson("pipExit")
        try { mainFrameProxies[view]?.postMessage(msg) } catch (_: Exception) {}
        if (activeView?.get() === view) try { activeProxy?.postMessage(msg) } catch (_: Exception) {}
    }

    fun isPlayingIn(view: WebView) = activeView?.get() === view && state.playing
    fun isVideoPlayingIn(view: WebView) = isPlayingIn(view) && state.isVideo

    /** Called when a WebView is destroyed or navigates away. */
    fun release(view: WebView) {
        mainFrameProxies.remove(view)
        if (activeView?.get() === view) {
            activeView = null
            activeProxy = null
            state = MediaState()
            MediaPlaybackService.update(appContext)
        }
    }

    fun clear() {
        activeView = null
        activeProxy = null
        state = MediaState()
    }
}
