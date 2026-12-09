package com.kumo.browser

import android.Manifest
import android.app.DownloadManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle

/**
 * Shared behaviour for the browser and the installed web apps:
 * fullscreen video, Picture-in-Picture, background playback, downloads and file uploads.
 */
abstract class BaseWebActivity : AppCompatActivity(), WebHost, MediaHub.Listener {

    companion object {
        private const val ACTION_PIP = "com.kumo.browser.PIP_CONTROL"
        private const val EXTRA_PIP_CMD = "cmd"
    }

    /** Super Private mode (isolated process, nothing persisted). */
    open val isPrivate: Boolean = false

    /** The WebView currently shown to the user. */
    abstract val currentWebView: WebView?

    /** Container (full-screen, on top of everything) that hosts HTML5 fullscreen views. */
    abstract val fullscreenContainer: FrameLayout

    /** Hide / show the browser chrome (toolbar etc.) */
    abstract fun setChromeVisible(visible: Boolean)

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pipReceiverRegistered = false
    protected var inPip = false
        private set

    private val fileChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val cb = fileCallback
        fileCallback = null
        cb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.getStringExtra(EXTRA_PIP_CMD)) {
                "play" -> MediaHub.command("play")
                "pause" -> MediaHub.command("pause")
                "next" -> MediaHub.command("next")
                "prev" -> MediaHub.command("prev")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MediaHub.init(this)
        MediaHub.addListener(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) { onHideCustomView(); return }
                if (!onBack()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        if (!isPrivate && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Return true if back was consumed (e.g. WebView went back). */
    protected open fun onBack(): Boolean {
        val wv = currentWebView ?: return false
        if (wv.canGoBack()) { wv.goBack(); return true }
        return false
    }

    /** Intent used by the media notification to come back here. */
    protected abstract fun ownerIntent(): Intent
    protected abstract fun ownerLabel(): String

    override fun onMediaStateChanged(webView: WebView, state: MediaState) {
        if (!isOwnWebView(webView)) return
        if (isPrivate) { updatePipParams(); return }
        MediaHub.ownerLabel = ownerLabel()
        val intent = ownerIntent()
        MediaHub.ownerIntentFactory = { intent }
        updatePipParams()
        if (state.playing && !isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            DeviceSupport.maybeShowHint(this)
        }
    }

    override fun onPipReady(webView: WebView, width: Int, height: Int) {
        if (webView === currentWebView && inPip) updatePipParams(width, height)
    }

    protected abstract fun isOwnWebView(view: WebView): Boolean

    // ---------------- Fullscreen video ----------------
    override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) { callback.onCustomViewHidden(); return }
        customView = view
        customViewCallback = callback
        fullscreenContainer.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fullscreenContainer.visibility = View.VISIBLE
        setFullscreenUi(true)
        val s = MediaHub.state
        if (s.width > 0 && s.height > 0 && s.width > s.height) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    override fun onHideCustomView() {
        val v = customView ?: return
        fullscreenContainer.removeView(v)
        fullscreenContainer.visibility = View.GONE
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        if (!inPip) setFullscreenUi(false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    protected open fun setFullscreenUi(on: Boolean) {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        if (on) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // ---------------- File upload ----------------
    override fun onFileChooser(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        return try {
            fileChooser.launch(Intent.createChooser(params.createIntent(), null))
            true
        } catch (e: Exception) {
            fileCallback = null
            false
        }
    }

    // ---------------- Downloads ----------------
    override fun onDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            Toast.makeText(this, R.string.download_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.download)
            .setMessage(name)
            .setPositiveButton(R.string.download) { _, _ ->
                try {
                    val req = DownloadManager.Request(Uri.parse(url))
                        .setMimeType(mimeType)
                        .addRequestHeader("User-Agent", userAgent)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                        .setTitle(name)
                    CookieManager.getInstance().getCookie(url)?.let { req.addRequestHeader("Cookie", it) }
                    getSystemService(DownloadManager::class.java).enqueue(req)
                    Toast.makeText(this, getString(R.string.download_started, name), Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, e.message ?: "error", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------------- Picture-in-Picture ----------------
    private fun pipSupported() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun buildPipParams(w: Int = MediaHub.state.width, h: Int = MediaHub.state.height): PictureInPictureParams {
        val b = PictureInPictureParams.Builder()
        var ratio = if (w > 0 && h > 0) Rational(w, h) else Rational(16, 9)
        val f = ratio.toFloat()
        if (f > 2.39f) ratio = Rational(239, 100)
        if (f < 1 / 2.39f) ratio = Rational(100, 239)
        b.setAspectRatio(ratio)
        val playing = MediaHub.state.playing
        val actions = ArrayList<RemoteAction>()
        actions += remoteAction(R.drawable.ic_skip_prev, R.string.prev, "prev", 11)
        actions += if (playing) remoteAction(R.drawable.ic_pause, R.string.pause, "pause", 12)
        else remoteAction(R.drawable.ic_play, R.string.play, "play", 13)
        actions += remoteAction(R.drawable.ic_skip_next, R.string.next, "next", 14)
        b.setActions(actions)
        if (Build.VERSION.SDK_INT >= 31) {
            b.setSeamlessResizeEnabled(false)
            // No setAutoEnterEnabled(): on some devices the system then also enters PiP when the screen turns
            // off, the PiP window is dismissed by the lock screen and playback stops. We enter from onUserLeaveHint.
            b.setAutoEnterEnabled(false)
        }
        return b.build()
    }

    private fun remoteAction(icon: Int, title: Int, cmd: String, req: Int): RemoteAction {
        val pi = PendingIntent.getBroadcast(
            this, req,
            Intent(ACTION_PIP).setPackage(packageName).putExtra(EXTRA_PIP_CMD, cmd),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return RemoteAction(Icon.createWithResource(this, icon), getString(title), getString(title), pi)
    }

    protected fun updatePipParams(w: Int = MediaHub.state.width, h: Int = MediaHub.state.height) {
        if (!pipSupported()) return
        try {
            setPictureInPictureParams(buildPipParams(w, h))
        } catch (_: Exception) {}
    }

    /** Enter PiP with the current video. Returns false if not possible. */
    fun enterPip(manual: Boolean = true): Boolean {
        if (!pipSupported()) {
            if (manual) Toast.makeText(this, R.string.pip_unsupported, Toast.LENGTH_SHORT).show()
            return false
        }
        if (!DeviceSupport.pipAllowed(this)) {
            if (manual) showPipBlocked()
            return false
        }
        val wv = currentWebView ?: return false
        val cv = customView
        if (cv != null) freezeForPip(cv, null) else {
            freezeForPip(wv, RectF(0f, 0f, wv.width.toFloat(), wv.width * 9f / 16f))
            locateVideo(wv)
        }
        val ok = try {
            enterPictureInPictureMode(buildPipParams())
        } catch (e: Exception) {
            false
        }
        if (!ok) {
            unfreezePip()
            if (manual) showPipBlocked()
        }
        return ok
    }

    // ---------------- PiP without touching the page ----------------
    // The page must not notice PiP: YouTube pauses its player as soon as the window shrinks / the layout
    // changes. So the web view keeps its full-screen size and is only *scaled* so that the video area
    // fills the small PiP window.

    private class Frozen(val view: View, val w: Int, val h: Int, val lpW: Int, val lpH: Int, var rect: RectF?)

    private var frozen: Frozen? = null

    private val pipLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyPipTransform() }

    private fun freezeForPip(v: View, rect: RectF?) {
        unfreezePip()
        if (v.width == 0 || v.height == 0) return
        val lp = v.layoutParams ?: return
        frozen = Frozen(v, v.width, v.height, lp.width, lp.height, rect)
        lp.width = v.width
        lp.height = v.height
        v.layoutParams = lp
        v.pivotX = 0f
        v.pivotY = 0f
        (v.parent as? View)?.addOnLayoutChangeListener(pipLayoutListener)
        MediaHub.log("pip freeze ${v.width}x${v.height}")
    }

    private fun applyPipTransform() {
        val f = frozen ?: return
        if (!inPip) return
        val parent = f.view.parent as? View ?: return
        val pw = parent.width.toFloat()
        val ph = parent.height.toFloat()
        if (pw <= 0 || ph <= 0) return
        val r = f.rect ?: RectF(0f, 0f, f.w.toFloat(), f.h.toFloat())
        if (r.width() <= 0 || r.height() <= 0) return
        val s = minOf(pw / r.width(), ph / r.height())
        f.view.scaleX = s
        f.view.scaleY = s
        f.view.translationX = (pw - r.width() * s) / 2 - r.left * s - f.view.left
        f.view.translationY = (ph - r.height() * s) / 2 - r.top * s - f.view.top
    }

    private fun unfreezePip() {
        val f = frozen ?: return
        frozen = null
        (f.view.parent as? View)?.removeOnLayoutChangeListener(pipLayoutListener)
        f.view.scaleX = 1f; f.view.scaleY = 1f
        f.view.translationX = 0f; f.view.translationY = 0f
        f.view.layoutParams?.let { it.width = f.lpW; it.height = f.lpH; f.view.layoutParams = it }
    }

    /** Find the playing video (or the biggest video iframe) in the page and zoom PiP onto it. */
    private fun locateVideo(wv: WebView) {
        val js = "(function(){var b=null,ba=0;var l=document.querySelectorAll('video');" +
                "for(var i=0;i<l.length;i++){var r=l[i].getBoundingClientRect(),a=r.width*r.height;if(!l[i].paused)a*=10;if(a>ba){ba=a;b=r;}}" +
                "if(!b){var f=document.querySelectorAll('iframe');for(var j=0;j<f.length;j++){var q=f[j].getBoundingClientRect(),c=q.width*q.height;if(c>ba){ba=c;b=q;}}}" +
                "if(!b||b.width<40||b.height<40)return null;return [b.left,b.top,b.width,b.height,window.innerWidth];})()"
        wv.evaluateJavascript(js) { res ->
            val f = frozen ?: return@evaluateJavascript
            if (f.view !== wv) return@evaluateJavascript
            val a = try { org.json.JSONArray(res) } catch (e: Exception) { null }
            if (a == null || a.length() < 5) {
                // Nothing visible to zoom onto (e.g. audio-only page): fall back to laying the video out in the page
                MediaHub.log("pip: no video rect, page layout fallback")
                unfreezePip()
                MediaHub.requestPipLayout(wv)
                return@evaluateJavascript
            }
            val k = f.w / a.getDouble(4).toFloat().coerceAtLeast(1f)
            val rect = RectF(
                (a.getDouble(0) * k).toFloat(), (a.getDouble(1) * k).toFloat(),
                ((a.getDouble(0) + a.getDouble(2)) * k).toFloat(), ((a.getDouble(1) + a.getDouble(3)) * k).toFloat()
            )
            rect.intersect(0f, 0f, f.w.toFloat(), f.h.toFloat())
            f.rect = rect
            MediaHub.log("pip zoom to ${rect.toShortString()}")
            applyPipTransform()
            if (rect.width() > 0 && rect.height() > 0) updatePipParams(rect.width().toInt(), rect.height().toInt())
        }
    }

    private fun showPipBlocked() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pip_blocked_title)
            .setMessage(if (DeviceSupport.isXiaomi) R.string.pip_blocked_xiaomi else R.string.pip_blocked_generic)
            .setPositiveButton(R.string.check_hint_open) { _, _ ->
                startActivity(Intent(this, PlaybackCheckActivity::class.java))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val wv = currentWebView ?: return
        if (isPrivate || !Prefs.autoPip(this) || inPip) return
        val reported = MediaHub.isVideoPlayingIn(wv)
        // The page script could not report (blocked / old WebView) but a fullscreen video is playing
        val unreported = !reported && MediaHub.activeWebView == null && customView != null && DeviceSupport.audioActive(this)
        if (!reported && !unreported) return
        enterPip(manual = false)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        MediaHub.log("pip " + (if (isInPictureInPictureMode) "enter" else "exit"))
        if (isInPictureInPictureMode) {
            setChromeVisible(false)
            applyPipTransform()
            if (!pipReceiverRegistered) {
                ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(ACTION_PIP), ContextCompat.RECEIVER_NOT_EXPORTED)
                pipReceiverRegistered = true
            }
        } else {
            if (pipReceiverRegistered) {
                unregisterReceiver(pipReceiver); pipReceiverRegistered = false
            }
            unfreezePip()
            currentWebView?.let { MediaHub.exitPipLayout(it) }
            if (customView == null) {
                setChromeVisible(true)
                setFullscreenUi(false)
            }
            val screenOn = getSystemService(android.os.PowerManager::class.java).isInteractive
            if (lifecycle.currentState == Lifecycle.State.CREATED && screenOn && !isFinishing) {
                // PiP window was dismissed by the user (not by the screen turning off) -> stop the video
                currentWebView?.let { if (MediaHub.isPlayingIn(it)) MediaHub.command("pause") }
            }
        }
    }

    // ---------------- Lifecycle / background play ----------------
    protected abstract fun allWebViews(): List<WebView>

    override fun onStart() {
        super.onStart()
        MediaHub.command("bg", 0.0)
    }

    override fun onResume() {
        super.onResume()
        MediaHub.log("${javaClass.simpleName} resume")
        allWebViews().forEach { it.onResume(); WebViewSetup.syncAdblock(it) }
        updatePipParams()
    }

    override fun onPause() {
        super.onPause()
        MediaHub.log("${javaClass.simpleName} pause" + (if (inPip) " (pip)" else ""))
        if (isPrivate || isChangingConfigurations || !Prefs.backgroundPlay(this)) return
        val wv = currentWebView ?: return
        // Make sure the foreground service runs *before* we lose the foreground: Android 12+ refuses to
        // start it from the background, and MIUI / HyperOS freeze apps without one.
        if (MediaHub.isPlayingIn(wv)) MediaPlaybackService.update(this)
        else if (MediaHub.activeWebView == null && DeviceSupport.audioActive(this)) {
            // Audio is playing somewhere: adopt the page only if it really has a playing <video>/<audio>
            wv.evaluateJavascript(
                "(function(){var l=document.querySelectorAll('video,audio');for(var i=0;i<l.length;i++)if(!l[i].paused)return true;return false;})()"
            ) { r -> if (r == "true" && MediaHub.activeWebView == null) MediaHub.adoptFallback(wv) }
        }
    }

    override fun onStop() {
        super.onStop()
        MediaHub.log("${javaClass.simpleName} stop")
        if (!isPrivate && Prefs.backgroundPlay(this) && !inPip) {
            currentWebView?.let { if (MediaHub.isPlayingIn(it)) MediaHub.command("bg", 1.0) }
        }
        if ((isPrivate || !Prefs.backgroundPlay(this)) && !inPip) {
            // Background playback disabled -> behave like a normal browser
            allWebViews().forEach { if (MediaHub.isPlayingIn(it)) MediaHub.command("pause") }
            allWebViews().forEach { it.onPause() }
        }
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        MediaHub.removeListener(this)
        if (pipReceiverRegistered) {
            try { unregisterReceiver(pipReceiver) } catch (_: Exception) {}
            pipReceiverRegistered = false
        }
        super.onDestroy()
    }

    /** Toggle ad blocking for the site shown in [wv] and reload. */
    protected fun toggleAdblockForSite(wv: WebView) {
        val host = wv.url?.let { Uri.parse(it).host } ?: return
        if (!AdBlocker.enabled) {
            AdBlocker.setEnabled(this, true)
            if (AdBlocker.isAllowed(host)) AdBlocker.setAllowed(this, host, false)
        } else {
            AdBlocker.setAllowed(this, host, !AdBlocker.isAllowed(host))
        }
        allWebViews().forEach { WebViewSetup.syncAdblock(it) }
        wv.reload()
        val on = AdBlocker.activeFor(wv) || (AdBlocker.enabled && !AdBlocker.isAllowed(host))
        Toast.makeText(this, getString(if (on) R.string.adblock_on_site else R.string.adblock_off_site, host), Toast.LENGTH_SHORT).show()
    }

    protected fun adblockMenuTitle(wv: WebView?): String {
        val host = wv?.url?.let { Uri.parse(it).host }
        val on = AdBlocker.enabled && !AdBlocker.isAllowed(host)
        val n = wv?.let { AdBlocker.blockedCount(it) } ?: 0
        return if (on) getString(R.string.adblock_menu_on, n) else getString(R.string.adblock_menu_off)
    }

    /** Destroy a web view safely. */
    protected fun destroyWebView(wv: WebView) {
        MediaHub.release(wv)
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.stopLoading()
        wv.loadUrl("about:blank")
        wv.destroy()
    }
}
