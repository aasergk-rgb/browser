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
    val muted: Boolean = false,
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

    /** Last time a page script reported media (shown in the playback check screen). */
    var lastReportAt = 0L
        private set
    var lastReportTitle = ""
        private set

    /** True while we track a page natively because its script never reported (see [adoptFallback]). */
    private var fallback = false

    /** False in the private process: no media notification / lock screen controls. */
    var serviceEnabled = true

    /** Label of the owner of the playing web view (browser or a web app) for the notification. */
    var ownerLabel: String = ""
    var ownerIntentFactory: (() -> android.content.Intent)? = null

    // ---------- Debug log (last 150 lines, shown in the playback check screen) ----------
    private val logLines = ArrayDeque<String>()
    private val timeFmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)

    fun log(msg: String) {
        synchronized(logLines) {
            logLines.addLast(timeFmt.format(java.util.Date()) + " " + msg)
            while (logLines.size > 150) logLines.removeFirst()
        }
    }

    fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }

    private fun hostOf(url: String) = try { android.net.Uri.parse(url).host ?: "" } catch (e: Exception) { "" }

    /** Which Kotlin code asked for a command (class.method), for the debug log. */
    private fun caller(): String = Throwable().stackTrace
        .drop(1).firstOrNull { !it.className.startsWith("com.kumo.browser.MediaHub") }
        ?.let { it.className.substringAfterLast('.') + "." + it.methodName } ?: "?"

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
                    muted = o.optBoolean("muted"),
                    page = o.optString("page"),
                )
                val other = activeView?.get() != null && activeProxy !== proxy
                // A paused report from another page / frame must not steal the session
                if (!s.playing && other && activeView?.get() !== view) return
                // Muted autoplay (YouTube feed previews, background videos) must not take over / pause real playback
                if (s.playing && s.muted && other && state.playing) {
                    log("ignore muted autoplay in ${hostOf(s.page)}")
                    return
                }
                lastReportAt = System.currentTimeMillis()
                lastReportTitle = s.title
                fallback = false
                if (s.playing) pauseOthers(view, proxy)
                activeView = WeakReference(view)
                activeProxy = proxy
                activeIsMainFrame = isMainFrame
                state = s
                listeners.toList().forEach { it.onMediaStateChanged(view, s) }
                MediaPlaybackService.update(appContext)
            }
            "log" -> log(hostOf(view.url ?: "") + ": " + o.optString("msg"))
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
            log("pause other page ${hostOf(state.page)} (new playback in ${hostOf(view.url ?: "")})")
            try { prevProxy.postMessage(cmdJson("pause")) } catch (_: Exception) {}
        }
    }

    private fun cmdJson(cmd: String, arg: Double = 0.0) =
        JSONObject().put("cmd", cmd).put("arg", arg).toString()

    fun command(cmd: String, arg: Double = 0.0) {
        if (cmd != "bg" || arg != 0.0) log("command $cmd" + (if (arg != 0.0) " $arg" else "") + " <- " + caller())
        main.post {
            val p = activeProxy
            if (p != null) {
                try { p.postMessage(cmdJson(cmd, arg)) } catch (_: Exception) {}
                return@post
            }
            if (fallback) fallbackCommand(cmd, arg)
        }
    }

    /**
     * Audio is playing in [view] but the page script never reported it (script blocked, old WebView…).
     * Track it natively so the media notification / foreground service still keep playback alive.
     */
    fun adoptFallback(view: WebView) {
        if (activeView?.get() != null && activeProxy != null) return
        activeView = WeakReference(view)
        activeProxy = null
        activeIsMainFrame = true
        fallback = true
        state = MediaState(playing = true, isVideo = true, title = view.title ?: "", page = view.url ?: "")
        listeners.toList().forEach { it.onMediaStateChanged(view, state) }
        MediaPlaybackService.update(appContext)
    }

    private fun fallbackCommand(cmd: String, arg: Double) {
        val v = activeView?.get() ?: return
        val js = "(function(c,a){var l=document.querySelectorAll('video,audio'),m=null;" +
                "for(var i=0;i<l.length;i++){if(!l[i].paused){m=l[i];break;}}m=m||l[0];if(!m)return;" +
                "if(c=='play')m.play();else if(c=='pause'||c=='stop')m.pause();" +
                "else if(c=='toggle'){m.paused?m.play():m.pause();}else if(c=='seek')m.currentTime=a;" +
                "else if(c=='next')m.currentTime=Math.min(m.duration||0,m.currentTime+10);" +
                "else if(c=='prev')m.currentTime=Math.max(0,m.currentTime-10);})('$cmd',$arg)"
        try { v.evaluateJavascript(js, null) } catch (_: Exception) {}
        val playing = when (cmd) { "play" -> true; "pause", "stop" -> false; "toggle" -> !state.playing; else -> state.playing }
        if (playing != state.playing) {
            state = state.copy(playing = playing)
            listeners.toList().forEach { it.onMediaStateChanged(v, state) }
            MediaPlaybackService.update(appContext)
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
            fallback = false
            state = MediaState()
            MediaPlaybackService.update(appContext)
        }
    }

    fun clear() {
        fallback = false
        activeView = null
        activeProxy = null
        state = MediaState()
    }
}
