package com.kumo.browser

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Installs any website as a home-screen app – no PWA manifest required.
 * If the site has a manifest we use its name / icons / colours, otherwise we fall back to
 * apple-touch-icon, favicons, or a generated letter icon.
 */
object WebAppInstaller {

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private const val COLLECT_JS = """(function(){
      function q(s){var e=document.querySelector(s);return e?e.getAttribute('content'):'';}
      var icons=[];
      document.querySelectorAll('link[rel~="icon"],link[rel="shortcut icon"],link[rel~="apple-touch-icon"],link[rel~="apple-touch-icon-precomposed"],link[rel="mask-icon"]').forEach(function(l){
        try{icons.push({src:new URL(l.getAttribute('href'),location.href).href,sizes:l.getAttribute('sizes')||'',rel:l.getAttribute('rel')||'',type:l.getAttribute('type')||''});}catch(e){}
      });
      var m=document.querySelector('link[rel="manifest"]');
      return JSON.stringify({
        title:document.title||'',
        appName:q('meta[name="application-name"]')||q('meta[name="apple-mobile-web-app-title"]')||q('meta[property="og:site_name"]')||'',
        theme:q('meta[name="theme-color"]')||'',
        manifest:m?new URL(m.getAttribute('href'),location.href).href:'',
        icons:icons,
        url:location.href
      });
    })()"""

    private data class Candidate(val url: String, val size: Int, val score: Int)

    private class Info(
        var name: String,
        var startUrl: String,
        var scope: String,
        var theme: Int?,
        var icon: Bitmap?,
    )

    fun start(activity: Activity, webView: WebView) {
        val pageUrl = webView.url
        if (pageUrl.isNullOrBlank() || !(pageUrl.startsWith("http://") || pageUrl.startsWith("https://"))) {
            Toast.makeText(activity, R.string.install_not_possible, Toast.LENGTH_SHORT).show()
            return
        }
        val favicon = webView.getTag(R.id.tag_favicon) as? Bitmap
        val fallbackTitle = webView.title ?: ""
        val progress = AlertDialog.Builder(activity)
            .setMessage(R.string.install_collecting)
            .setCancelable(true)
            .show()

        webView.evaluateJavascript(COLLECT_JS) { raw ->
            val json = try {
                // evaluateJavascript returns a JSON-encoded string literal
                JSONObject(JSONArray("[$raw]").getString(0))
            } catch (e: Exception) { JSONObject() }
            io.execute {
                val info = collect(json, pageUrl, fallbackTitle, favicon)
                main.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    progress.dismiss()
                    showDialog(activity, info, webView)
                }
            }
        }
    }

    private fun collect(page: JSONObject, pageUrl: String, fallbackTitle: String, favicon: Bitmap?): Info {
        val origin = Uri.parse(pageUrl).let { "${it.scheme}://${it.host}${if (it.port > 0) ":" + it.port else ""}/" }
        var name = page.optString("appName").ifBlank { cleanTitle(page.optString("title").ifBlank { fallbackTitle }) }
        if (name.isBlank()) name = Uri.parse(pageUrl).host ?: "Web App"
        var theme = WebViewSetup.parseCssColor(page.optString("theme"))
        val candidates = ArrayList<Candidate>()

        // 1. Web app manifest (if any)
        val manifestUrl = page.optString("manifest")
        if (manifestUrl.isNotBlank()) {
            fetchText(manifestUrl)?.let { txt ->
                try {
                    val m = JSONObject(txt)
                    val mn = m.optString("short_name").ifBlank { m.optString("name") }
                    if (mn.isNotBlank()) name = mn
                    WebViewSetup.parseCssColor(m.optString("theme_color"))?.let { theme = it }
                    val icons = m.optJSONArray("icons")
                    if (icons != null) for (i in 0 until icons.length()) {
                        val ic = icons.getJSONObject(i)
                        val src = resolve(manifestUrl, ic.optString("src")) ?: continue
                        if (ic.optString("type").contains("svg") || src.endsWith(".svg")) continue
                        val size = parseSize(ic.optString("sizes"))
                        val maskable = ic.optString("purpose").contains("maskable")
                        candidates += Candidate(src, size, size + (if (maskable) 0 else 50) + 1000)
                    }
                } catch (_: Exception) {}
            }
        }
        // 2. <link> icons in the page
        val links = page.optJSONArray("icons")
        if (links != null) for (i in 0 until links.length()) {
            val l = links.getJSONObject(i)
            val src = l.optString("src")
            if (src.isBlank() || l.optString("type").contains("svg") || src.endsWith(".svg") || l.optString("rel") == "mask-icon") continue
            val apple = l.optString("rel").contains("apple-touch-icon")
            val size = parseSize(l.optString("sizes")).let { if (it == 0 && apple) 180 else it }
            candidates += Candidate(src, size, size + if (apple) 500 else 0)
        }
        // 3. Conventional locations
        candidates += Candidate(origin + "apple-touch-icon.png", 180, 100)
        candidates += Candidate(origin + "favicon.ico", 32, 1)

        var icon: Bitmap? = null
        for (c in candidates.sortedByDescending { it.score }.distinctBy { it.url }.take(6)) {
            val bmp = fetchBitmap(c.url) ?: continue
            if (icon == null || bmp.width > icon.width) icon = bmp
            if (icon.width >= 144) break
        }
        if ((icon == null || icon.width < 48) && favicon != null && favicon.width > (icon?.width ?: 0)) icon = favicon
        return Info(name.take(40), pageUrl, origin, theme, icon)
    }

    private fun cleanTitle(t: String): String {
        // "Video title - YouTube" -> prefer the site name part when the title is long
        val parts = t.split(" - ", " | ", " – ", " — ", "｜").map { it.trim() }.filter { it.isNotEmpty() }
        return if (parts.size > 1 && t.length > 24) parts.last() else t.trim()
    }

    private fun parseSize(s: String): Int =
        s.split(' ').mapNotNull { it.lowercase().split('x').firstOrNull()?.toIntOrNull() }.maxOrNull() ?: 0

    private fun resolve(base: String, rel: String): String? =
        try { URL(URL(base), rel).toString() } catch (e: Exception) { null }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36")
        CookieManager.getInstance().getCookie(url)?.let { c.setRequestProperty("Cookie", it) }
        return c
    }

    private fun fetchText(url: String): String? = try {
        open(url).let { c -> if (c.responseCode in 200..299) c.inputStream.bufferedReader().use { it.readText() } else null }
    } catch (e: Exception) { null }

    private fun fetchBitmap(url: String): Bitmap? = try {
        open(url).let { c ->
            if (c.responseCode !in 200..299) null
            else c.inputStream.use { BitmapFactory.decodeStream(it) }
        }
    } catch (e: Exception) { null }

    // ---------------- Icon composition ----------------

    /** Adaptive icon bitmap (108dp canvas, content in the 66dp safe zone). */
    fun makeAdaptiveIcon(src: Bitmap?, name: String, theme: Int?): Bitmap {
        val size = 432
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (src == null || src.width < 24) {
            val bg = theme ?: letterColor(name)
            canvas.drawColor(bg)
            paint.color = if (isDark(bg)) Color.WHITE else Color.BLACK
            paint.textSize = size * 0.38f
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textAlign = Paint.Align.CENTER
            val letter = name.trim().firstOrNull()?.uppercase() ?: "W"
            val fm = paint.fontMetrics
            canvas.drawText(letter, size / 2f, size / 2f - (fm.ascent + fm.descent) / 2, paint)
            return out
        }
        val opaque = isOpaqueSquare(src)
        val bg = if (opaque) src.getPixel(1, 1) else Color.WHITE
        canvas.drawColor(bg or 0xFF000000.toInt())
        // Opaque icons (apple-touch-icon style) fill more of the canvas
        val frac = if (opaque) 0.70f else 0.58f
        val target = size * frac
        val scale = target / max(src.width, src.height)
        val w = src.width * scale
        val h = src.height * scale
        val dst = RectF((size - w) / 2, (size - h) / 2, (size + w) / 2, (size + h) / 2)
        canvas.drawBitmap(src, Rect(0, 0, src.width, src.height), dst, paint)
        return out
    }

    /** Plain square icon for lists / task description. */
    fun makeSquareIcon(adaptive: Bitmap): Bitmap {
        val size = 192
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val inset = adaptive.width * (18f / 108f)
        val r = RectF(0f, 0f, size.toFloat(), size.toFloat())
        val path = android.graphics.Path().apply { addRoundRect(r, size * 0.22f, size * 0.22f, android.graphics.Path.Direction.CW) }
        c.clipPath(path)
        c.drawBitmap(adaptive, Rect(inset.toInt(), inset.toInt(), (adaptive.width - inset).toInt(), (adaptive.height - inset).toInt()), r, paint)
        return out
    }

    private fun isOpaqueSquare(b: Bitmap): Boolean {
        val pts = listOf(1 to 1, b.width - 2 to 1, 1 to b.height - 2, b.width - 2 to b.height - 2)
        return pts.all { (x, y) -> Color.alpha(b.getPixel(x.coerceAtLeast(0), y.coerceAtLeast(0))) > 250 }
    }

    private fun isDark(c: Int): Boolean =
        (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) < 160

    private fun letterColor(name: String): Int {
        val palette = intArrayOf(0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFE53935.toInt(), 0xFF8E24AA.toInt(),
            0xFFFB8C00.toInt(), 0xFF00897B.toInt(), 0xFF3949AB.toInt(), 0xFF6D4C41.toInt())
        return palette[(name.hashCode() and 0x7fffffff) % palette.size]
    }

    // ---------------- Dialog & shortcut ----------------

    private fun showDialog(activity: Activity, info: Info, webView: WebView) {
        val v = LayoutInflater.from(activity).inflate(R.layout.dialog_install, null)
        val nameEdit = v.findViewById<EditText>(R.id.install_name)
        val iconView = v.findViewById<ImageView>(R.id.install_icon)
        val toolbarCheck = v.findViewById<CheckBox>(R.id.install_toolbar)
        val topCheck = v.findViewById<CheckBox>(R.id.install_from_top)
        val desktopCheck = v.findViewById<CheckBox>(R.id.install_desktop)
        val asApk = v.findViewById<android.widget.RadioButton>(R.id.install_method_apk)
        nameEdit.setText(info.name)
        desktopCheck.isChecked = WebViewSetup.isDesktop(webView)
        val adaptive = makeAdaptiveIcon(info.icon, info.name, info.theme)
        iconView.setImageBitmap(makeSquareIcon(adaptive))

        AlertDialog.Builder(activity)
            .setTitle(R.string.install_title)
            .setView(v)
            .setPositiveButton(R.string.install) { _, _ ->
                val name = nameEdit.text.toString().trim().ifBlank { info.name }
                val finalIcon = if (info.icon == null) makeAdaptiveIcon(null, name, info.theme) else adaptive
                val id = UUID.randomUUID().toString().replace("-", "").take(12)
                val app = WebApp(
                    id = id,
                    name = name,
                    startUrl = if (topCheck.isChecked) info.scope else info.startUrl,
                    scope = info.scope,
                    themeColor = info.theme,
                    showToolbar = toolbarCheck.isChecked,
                    desktopMode = desktopCheck.isChecked,
                    packageName = if (asApk.isChecked) com.kumo.browser.webapk.WebApkInstaller.packageNameFor(id) else null,
                )
                install(activity, app, finalIcon)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun install(activity: Activity, app: WebApp, adaptiveIcon: Bitmap) {
        WebAppStore.save(activity, app)
        WebAppStore.saveIcon(activity, app.id, makeSquareIcon(adaptiveIcon))
        WebAppStore.saveAdaptiveIcon(activity, app.id, adaptiveIcon)
        if (app.packageName != null) {
            com.kumo.browser.webapk.WebApkInstaller.install(activity, app, adaptiveIcon)
            return
        }
        val shortcut = ShortcutInfoCompat.Builder(activity, "webapp_${app.id}")
            .setShortLabel(app.name)
            .setLongLabel(app.name)
            .setIcon(IconCompat.createWithAdaptiveBitmap(adaptiveIcon))
            .setIntent(WebAppStore.launchIntent(activity, app.id))
            .build()
        if (ShortcutManagerCompat.isRequestPinShortcutSupported(activity)) {
            ShortcutManagerCompat.requestPinShortcut(activity, shortcut, null)
            Toast.makeText(activity, activity.getString(R.string.install_done, app.name), Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(activity, R.string.pin_unsupported, Toast.LENGTH_LONG).show()
        }
    }

    fun uninstall(activity: Activity, app: WebApp) {
        com.kumo.browser.webapk.WebApkInstaller.uninstall(activity, app)
        WebAppStore.delete(activity, app.id)
        try {
            ShortcutManagerCompat.disableShortcuts(activity, listOf("webapp_${app.id}"), activity.getString(R.string.app_removed))
        } catch (_: Exception) {}
    }
}
