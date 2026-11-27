package com.kumo.browser

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** Callbacks from a WebView to the activity hosting it. */
interface WebHost {
    fun onTitle(view: WebView, title: String?) {}
    fun onIcon(view: WebView, icon: Bitmap?) {}
    fun onProgress(view: WebView, progress: Int) {}
    fun onPageStarted(view: WebView, url: String?) {}
    fun onPageFinished(view: WebView, url: String?) {}
    fun onUrlChanged(view: WebView, url: String?) {}
    fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback)
    fun onHideCustomView()
    fun onFileChooser(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean
    fun onDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?)
    /** Return true if the host handled the navigation itself. */
    fun shouldOverride(view: WebView, url: Uri, isMainFrame: Boolean, hasGesture: Boolean): Boolean = false
    fun onCreateWindow(view: WebView, resultMsg: Message, userGesture: Boolean): Boolean = false
    fun onCloseWindow(view: WebView) {}
    fun onRendererGone(view: WebView) {}
    fun onThemeColor(view: WebView, color: Int?) {}
}

object WebViewSetup {
    private var scriptCache: String? = null

    private fun bridgeScript(c: Context): String {
        val base = scriptCache ?: c.assets.open("media_bridge.js").bufferedReader().use { it.readText() }
            .also { scriptCache = it }
        val bg = Prefs.backgroundPlay(c)
        return "window.__KUMO_BG__=$bg;\n$base"
    }

    private var adblockCache: String? = null

    private fun adblockScript(c: Context): String {
        val base = adblockCache ?: c.assets.open("adblock.js").bufferedReader().use { it.readText() }
            .also { adblockCache = it }
        val allow = org.json.JSONArray(AdBlocker.allowList().toList()).toString()
        return "window.__KUMO_AB_ALLOW__=$allow;\n$base"
    }

    /** (Re)inject the ad blocking script if the ad block configuration changed. Applies from the next page load. */
    @SuppressLint("RequiresFeature")
    fun syncAdblock(wv: WebView) {
        AdBlocker.refresh(wv.context)
        val ver = AdBlocker.configVersion
        if (wv.getTag(R.id.tag_ab_version) == ver) return
        wv.setTag(R.id.tag_ab_version, ver)
        (wv.getTag(R.id.tag_ab_script) as? androidx.webkit.ScriptHandler)?.remove()
        wv.setTag(R.id.tag_ab_script, null)
        if (AdBlocker.enabled && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            wv.setTag(R.id.tag_ab_script, WebViewCompat.addDocumentStartJavaScript(wv, adblockScript(wv.context), setOf("*")))
        }
    }

    private const val THEME_JS = """(function(){var m=document.querySelector('meta[name="theme-color"]');return m?m.content:'';})()"""

    fun mobileUserAgent(c: Context): String = WebSettings.getDefaultUserAgent(c)

    fun desktopUserAgent(c: Context): String {
        val ua = WebSettings.getDefaultUserAgent(c)
        val chrome = Regex("Chrome/[\\d.]+").find(ua)?.value ?: "Chrome/130.0.0.0"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
    }

    fun setDesktopMode(view: WebView, desktop: Boolean) {
        val c = view.context
        view.settings.userAgentString = if (desktop) desktopUserAgent(c) else null
        view.settings.useWideViewPort = true
        view.settings.loadWithOverviewMode = desktop
        view.setTag(R.id.tag_desktop, desktop)
    }

    fun isDesktop(view: WebView) = view.getTag(R.id.tag_desktop) as? Boolean ?: false

    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context, host: WebHost, incognito: Boolean = false): WebView {
        val wv = KumoWebView(context)
        configure(wv, host)
        return wv
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun configure(wv: WebView, host: WebHost) {
        val c = wv.context
        wv.settings.apply {
            javaScriptEnabled = Prefs.javascript(c)
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            useWideViewPort = true
            loadWithOverviewMode = false
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, true)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, Prefs.thirdPartyCookies(c))
        setDesktopMode(wv, Prefs.desktopDefault(c))

        // Media bridge: message channel that works for every frame (incl. iframes)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(wv, "KumoBridge", setOf("*")) { view, message, _, isMainFrame, proxy ->
                message.data?.let { MediaHub.onMessage(view, it, isMainFrame, proxy) }
            }
        }
        val hasDocStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (hasDocStart) {
            WebViewCompat.addDocumentStartJavaScript(wv, bridgeScript(c), setOf("*"))
        }
        AdBlocker.init(c)
        syncAdblock(wv)

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                val scheme = url.scheme?.lowercase() ?: return false
                if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data" ||
                    scheme == "blob" || scheme == "javascript") {
                    return host.shouldOverride(view, url, request.isForMainFrame, request.hasGesture())
                }
                if (!request.isForMainFrame) return true
                return openExternal(view, url)
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? =
                AdBlocker.intercept(view, request.url, request.isForMainFrame)

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                AdBlocker.onPageStarted(view, url)
                if (!hasDocStart) {
                    view.evaluateJavascript(bridgeScript(view.context), null)
                    if (AdBlocker.activeFor(view)) view.evaluateJavascript(adblockScript(view.context), null)
                }
                host.onPageStarted(view, url)
                host.onUrlChanged(view, url)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                host.onPageFinished(view, url)
                host.onUrlChanged(view, url)
                view.evaluateJavascript(THEME_JS) { r ->
                    val s = r?.trim('"')?.trim()
                    host.onThemeColor(view, parseCssColor(s))
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                host.onUrlChanged(view, url)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
                MediaHub.release(view)
                host.onRendererGone(view)
                return true
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) = host.onProgress(view, newProgress)
            override fun onReceivedTitle(view: WebView, title: String?) = host.onTitle(view, title)
            override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
                view.setTag(R.id.tag_favicon, icon)
                host.onIcon(view, icon)
            }
            override fun onShowCustomView(view: View, callback: CustomViewCallback) = host.onShowCustomView(view, callback)
            override fun onHideCustomView() = host.onHideCustomView()
            override fun onShowFileChooser(
                webView: WebView, filePathCallback: ValueCallback<Array<Uri>>, fileChooserParams: FileChooserParams
            ): Boolean = host.onFileChooser(filePathCallback, fileChooserParams)
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean =
                host.onCreateWindow(view, resultMsg, isUserGesture)
            override fun onCloseWindow(window: WebView) = host.onCloseWindow(window)
            override fun getDefaultVideoPoster(): Bitmap? =
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }

        wv.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            host.onDownload(url, userAgent, contentDisposition, mimetype)
        }
    }

    fun openExternal(view: WebView, url: Uri): Boolean {
        val c = view.context
        try {
            val intent = if (url.scheme.equals("intent", true)) {
                val i = Intent.parseUri(url.toString(), Intent.URI_INTENT_SCHEME)
                i.addCategory(Intent.CATEGORY_BROWSABLE)
                i.component = null
                i.selector = null
                if (c.packageManager.resolveActivity(i, 0) == null) {
                    val fallback = i.getStringExtra("browser_fallback_url")
                    if (fallback != null) { view.loadUrl(fallback); return true }
                    val pkg = i.`package`
                    if (pkg != null) {
                        c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        return true
                    }
                }
                i
            } else {
                Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            c.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            android.widget.Toast.makeText(c, R.string.no_app_for_link, android.widget.Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
        }
        return true
    }

    fun parseCssColor(s: String?): Int? {
        if (s.isNullOrBlank() || s == "null") return null
        return try {
            val t = s.trim()
            if (t.startsWith("rgb")) {
                val n = Regex("[\\d.]+").findAll(t).map { it.value.toFloat() }.toList()
                if (n.size >= 3) android.graphics.Color.rgb(n[0].toInt(), n[1].toInt(), n[2].toInt()) else null
            } else if (t.startsWith("#") && t.length == 4) {
                val r = t[1]; val g = t[2]; val b = t[3]
                android.graphics.Color.parseColor("#$r$r$g$g$b$b")
            } else android.graphics.Color.parseColor(t)
        } catch (e: Exception) { null }
    }
}
