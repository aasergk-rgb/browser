package com.kumo.browser

import android.app.ActivityManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding

/**
 * Runs an installed website as a standalone app: its own task in Recents, no address bar,
 * its own icon, and the same PiP / background playback support as the browser.
 */
class WebAppActivity : BaseWebActivity() {

    private lateinit var app: WebApp
    private lateinit var webView: WebView
    private lateinit var content: LinearLayout
    private lateinit var bar: View
    private lateinit var barTitle: TextView
    private lateinit var barUrl: TextView
    private lateinit var barClose: ImageButton
    private lateinit var progress: ProgressBar
    private lateinit var statusScrim: View
    override lateinit var fullscreenContainer: FrameLayout
    override val currentWebView: WebView? get() = if (::webView.isInitialized) webView else null

    private var outOfScope = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.data?.lastPathSegment
        val found = id?.let { WebAppStore.get(this, it) }
        if (found == null) {
            Toast.makeText(this, R.string.app_removed, Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return
        }
        app = found
        setContentView(R.layout.activity_webapp)
        content = findViewById(R.id.content)
        bar = findViewById(R.id.webapp_bar)
        barTitle = findViewById(R.id.webapp_title)
        barUrl = findViewById(R.id.webapp_url)
        barClose = findViewById(R.id.webapp_close)
        progress = findViewById(R.id.progress)
        statusScrim = findViewById(R.id.status_scrim)
        fullscreenContainer = findViewById(R.id.fullscreen_container)

        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            if (inPip) {
                v.updatePadding(0, 0, 0, 0)
                statusScrim.layoutParams.height = 0
            } else {
                v.updatePadding(bars.left, 0, bars.right, maxOf(bars.bottom, ime.bottom))
                statusScrim.layoutParams.height = bars.top
            }
            statusScrim.requestLayout()
            insets
        }

        applyThemeColor(app.themeColor)
        updateTaskDescription()

        webView = WebViewSetup.create(this, this)
        if (app.desktopMode) WebViewSetup.setDesktopMode(webView, true)
        findViewById<FrameLayout>(R.id.web_container).addView(
            webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        barClose.setOnClickListener { returnToScope() }
        findViewById<ImageButton>(R.id.webapp_menu).setOnClickListener { showMenu(it) }
        updateBar()

        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.loadUrl(app.startUrl)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::webView.isInitialized) webView.saveState(outState)
    }

    private fun updateTaskDescription() {
        val icon = WebAppStore.loadIcon(this, app.id)
        val color = app.themeColor?.let { it or 0xFF000000.toInt() } ?: 0
        @Suppress("DEPRECATION")
        setTaskDescription(ActivityManager.TaskDescription(app.name, icon, color))
    }

    private fun applyThemeColor(color: Int?) {
        val c = color?.let { it or 0xFF000000.toInt() }
        val isLight = c?.let { ColorUtils.calculateLuminance(it) > 0.5 }
        val bg = c ?: if (isNightMode()) Color.BLACK else Color.WHITE
        statusScrim.setBackgroundColor(bg)
        bar.setBackgroundColor(bg)
        val light = isLight ?: !isNightMode()
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = light
        val fg = if (light) Color.BLACK else Color.WHITE
        barTitle.setTextColor(fg)
        barUrl.setTextColor(ColorUtils.setAlphaComponent(fg, 0xAA))
        barClose.setColorFilter(fg)
        findViewById<ImageButton>(R.id.webapp_menu).setColorFilter(fg)
    }

    private fun isNightMode() =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun updateBar() {
        val showBar = (app.showToolbar || outOfScope) && !inPip
        bar.isVisible = showBar
        barClose.isVisible = outOfScope
        barTitle.text = webView.title?.takeIf { it.isNotBlank() } ?: app.name
        barUrl.text = webView.url?.let { Uri.parse(it).host } ?: ""
    }

    private fun returnToScope() {
        // go back to the last in-scope page, else reload the start URL
        val list = webView.copyBackForwardList()
        for (i in list.currentIndex - 1 downTo 0) {
            val u = Uri.parse(list.getItemAtIndex(i).url)
            if (app.isInScope(u)) { webView.goBackOrForward(i - list.currentIndex); return }
        }
        webView.loadUrl(app.startUrl)
    }

    private fun showMenu(anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menuInflater.inflate(R.menu.webapp_menu, pm.menu)
        pm.menu.findItem(R.id.action_forward).isEnabled = webView.canGoForward()
        pm.menu.findItem(R.id.action_adblock).apply {
            title = adblockMenuTitle(webView)
            isChecked = AdBlocker.enabled && !AdBlocker.isAllowed(webView.url?.let { Uri.parse(it).host })
        }
        pm.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_reload -> webView.reload()
                R.id.action_forward -> webView.goForward()
                R.id.action_home -> webView.loadUrl(app.startUrl)
                R.id.action_pip -> enterPip()
                R.id.action_adblock -> toggleAdblockForSite(webView)
                R.id.action_open_browser -> openInBrowser(webView.url ?: app.startUrl)
                R.id.action_share -> webView.url?.let { u ->
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u), null))
                }
            }
            true
        }
        pm.show()
    }

    private fun openInBrowser(url: String) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url), this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---------------- WebHost ----------------

    override fun isOwnWebView(view: WebView) = ::webView.isInitialized && view === webView
    override fun allWebViews() = if (::webView.isInitialized) listOf(webView) else emptyList()
    override fun ownerIntent() = WebAppStore.launchIntent(this, app.id)
    override fun ownerLabel() = app.name

    override fun setChromeVisible(visible: Boolean) {
        updateBar()
        statusScrim.isVisible = visible
        ViewCompat.requestApplyInsets(content)
    }

    override fun onProgress(view: WebView, progress: Int) {
        this.progress.progress = progress
        this.progress.isVisible = progress < 100 && !inPip
    }

    override fun onTitle(view: WebView, title: String?) = updateBar()

    override fun onUrlChanged(view: WebView, url: String?) {
        outOfScope = url != null && !app.isInScope(Uri.parse(url))
        updateBar()
    }

    override fun onThemeColor(view: WebView, color: Int?) {
        if (!outOfScope) applyThemeColor(color ?: app.themeColor)
    }

    override fun onCreateWindow(view: WebView, resultMsg: Message, userGesture: Boolean): Boolean {
        if (!userGesture) return false
        // window.open / target=_blank: capture the URL and open it in the browser
        val tmp = WebView(this)
        tmp.webViewClient = object : android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: android.webkit.WebResourceRequest): Boolean {
                val u = r.url
                if (app.isInScope(u)) webView.loadUrl(u.toString()) else openInBrowser(u.toString())
                v.destroy()
                return true
            }
        }
        (resultMsg.obj as WebView.WebViewTransport).webView = tmp
        resultMsg.sendToTarget()
        return true
    }

    override fun onRendererGone(view: WebView) {
        Toast.makeText(this, R.string.renderer_crashed, Toast.LENGTH_SHORT).show()
        recreate()
    }

    override fun onBack(): Boolean {
        if (super.onBack()) return true
        moveTaskToBack(true)
        return true
    }

    override fun onDestroy() {
        if (::webView.isInitialized) destroyWebView(webView)
        super.onDestroy()
    }
}
