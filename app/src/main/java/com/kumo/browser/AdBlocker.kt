package com.kumo.browser

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.preference.PreferenceManager
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Domain based ad blocker + per-site allow list.
 * - Built-in list (assets/adblock_hosts.txt)
 * - Optional downloadable hosts list (Peter Lowe / StevenBlack / AdAway), updated weekly
 * - YouTube specific blocking is done in assets/adblock.js
 */
object AdBlocker {
    const val KEY_ENABLED = "adblock"
    const val KEY_LIST = "adblock_list"
    private const val KEY_ALLOW = "adblock_allow"
    private const val KEY_UPDATED = "adblock_updated"
    private const val FILE = "adblock_hosts_dl.txt"  // legacy single-list file
    private fun listFile(c: Context, key: String) = File(c.filesDir, "adblock_list_$key.txt")

    /** Super Private mode: merge every list, extra tracker list, in-memory allow list only. */
    @Volatile var strict = false
    private const val WEEK = 7L * 24 * 60 * 60 * 1000

    val LISTS = mapOf(
        "pgl" to "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext",
        "stevenblack" to "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
        "adaway" to "https://adaway.org/hosts.txt",
    )

    /** Never block these (needed for YouTube / Google services to work). */
    private val NEVER = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtubei.googleapis.com",
        "googlevideo.com", "ytimg.com", "i.ytimg.com", "s.ytimg.com", "ggpht.com", "yt3.ggpht.com",
        "google.com", "www.google.com", "google.co.jp", "www.google.co.jp", "gstatic.com", "www.gstatic.com",
        "googleapis.com", "fonts.googleapis.com", "accounts.google.com", "play.google.com",
        "localhost", "localhost.localdomain", "local", "broadcasthost", "0.0.0.0",
    )

    /** Path patterns blocked on YouTube hosts (ad beacons / ad config). */
    private val YT_PATHS = listOf(
        "/pagead/", "/api/stats/ads", "/ptracking", "/get_midroll_info", "/api/stats/qoe?adformat",
        "/youtubei/v1/player/ad_break", "/generate_204?ad", "/ad_data_204",
    )

    @Volatile private var domains: Set<String> = emptySet()
    @Volatile private var allow: Set<String> = emptySet()
    @Volatile var enabled = true
        private set
    /** Bumped whenever the allow list / enabled state changes (scripts must be re-injected). */
    @Volatile var configVersion = 0
        private set

    private val pageHosts = Collections.synchronizedMap(WeakHashMap<WebView, String>())
    private val counters = Collections.synchronizedMap(WeakHashMap<WebView, AtomicInteger>())
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var loaded = false
    private val EMPTY = ByteArray(0)

    private fun sp(c: Context) = PreferenceManager.getDefaultSharedPreferences(c)

    fun init(c: Context) {
        if (loaded) return
        loaded = true
        val app = c.applicationContext
        enabled = strict || sp(app).getBoolean(KEY_ENABLED, true)
        allow = if (strict) emptySet() else sp(app).getStringSet(KEY_ALLOW, emptySet())!!.toSet()
        io.execute {
            reload(app)
            if (strict) {
                // strongest mode: make sure every list is present and fresh
                if (LISTS.keys.any { !listFile(app, it).exists() || System.currentTimeMillis() - listFile(app, it).lastModified() > WEEK }) {
                    updateAll(app)
                }
            } else {
                val last = sp(app).getLong(KEY_UPDATED, 0)
                if (enabled && System.currentTimeMillis() - last > WEEK) update(app, null)
            }
        }
    }

    private fun reload(c: Context) {
        val set = HashSet<String>(8192)
        try { c.assets.open("adblock_hosts.txt").bufferedReader().useLines { parse(it, set) } } catch (_: Exception) {}
        val files = if (strict) LISTS.keys.map { listFile(c, it) } + File(c.filesDir, FILE)
        else listOf(listFile(c, sp(c).getString(KEY_LIST, "pgl") ?: "pgl")).let { l -> if (l[0].exists()) l else listOf(File(c.filesDir, FILE)) }
        for (f in files) if (f.exists()) try { f.bufferedReader().useLines { parse(it, set) } } catch (_: Exception) {}
        if (strict) try { c.assets.open("adblock_strict_hosts.txt").bufferedReader().useLines { parse(it, set) } } catch (_: Exception) {}
        set.removeAll(NEVER)
        domains = set
    }

    private fun parse(lines: Sequence<String>, out: MutableSet<String>) {
        for (raw in lines) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            val host = (if (parts.size >= 2 && (parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1" || parts[0] == "::1" || parts[0] == "::")) parts[1] else parts[0])
                .lowercase().trimEnd('.')
            if (host.contains('.') && !host.contains('/')) out.add(host)
        }
    }

    fun domainCount() = domains.size
    fun lastUpdated(c: Context) = sp(c).getLong(KEY_UPDATED, 0)

    /** Download the selected hosts list. callback(success, domainCount) is called on the main thread. */
    fun update(c: Context, callback: ((Boolean, Int) -> Unit)?) {
        val app = c.applicationContext
        io.execute {
            var ok = false
            val key = sp(app).getString(KEY_LIST, "pgl") ?: "pgl"
            ok = download(app, key)
            if (ok) {
                if (!strict) sp(app).edit().putLong(KEY_UPDATED, System.currentTimeMillis()).apply()
                reload(app)
            }
            val n = domains.size
            callback?.let { cb -> main.post { cb(ok, n) } }
        }
    }

    private fun download(c: Context, key: String): Boolean = try {
        val conn = URL(LISTS[key] ?: LISTS.getValue("pgl")).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        if (conn.responseCode in 200..299) {
            val tmp = File(c.filesDir, "adblock_$key.${android.os.Process.myPid()}.tmp")
            conn.inputStream.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            if (tmp.length() > 1000) tmp.renameTo(listFile(c, key)) else { tmp.delete(); false }
        } else false
    } catch (_: Exception) { false }

    /** Download every list (used by the strongest / private mode). */
    fun updateAll(c: Context, callback: ((Boolean, Int) -> Unit)? = null) {
        val app = c.applicationContext
        io.execute {
            val ok = LISTS.keys.map { download(app, it) }.any { it }
            reload(app)
            val n = domains.size
            callback?.let { cb -> main.post { cb(ok, n) } }
        }
    }

    fun setEnabled(c: Context, on: Boolean) {
        enabled = on
        if (!strict) sp(c).edit().putBoolean(KEY_ENABLED, on).apply()
        configVersion++
    }

    /** Refresh from preferences (after the settings screen changed something). */
    fun refresh(c: Context) {
        if (strict) return
        val on = sp(c).getBoolean(KEY_ENABLED, true)
        if (on != enabled) { enabled = on; configVersion++ }
    }

    fun allowList(): Set<String> = allow

    fun isAllowed(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val a = allow
        var h: String = host
        while (true) {
            if (h in a) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
        }
    }

    fun setAllowed(c: Context, host: String, allowed: Boolean) {
        val h = host.removePrefix("www.")
        val s = allow.toMutableSet()
        if (allowed) { s.add(h); s.add(host) } else { s.remove(h); s.remove(host) }
        allow = s
        // private mode: never persist which sites were visited
        if (!strict) sp(c).edit().putStringSet(KEY_ALLOW, s).apply()
        configVersion++
    }

    /** Is blocking active for the page currently shown in [view]? */
    fun activeFor(view: WebView): Boolean = enabled && !isAllowed(pageHosts[view])

    fun onPageStarted(view: WebView, url: String?) {
        pageHosts[view] = url?.let { Uri.parse(it).host }
        counters[view] = AtomicInteger(0)
    }

    fun blockedCount(view: WebView) = counters[view]?.get() ?: 0

    private fun hostBlocked(host: String): Boolean {
        val d = domains
        var h = host
        while (true) {
            if (h in d) return true
            val i = h.indexOf('.')
            if (i < 0 || h.indexOf('.', i + 1) < 0) return false // stop at the registrable domain
            h = h.substring(i + 1)
        }
    }

    /** Called from WebViewClient.shouldInterceptRequest (background thread). */
    fun intercept(view: WebView, url: Uri, isMainFrame: Boolean): WebResourceResponse? {
        if (!enabled || isMainFrame) return null
        val pageHost = pageHosts[view]
        if (isAllowed(pageHost)) return null
        val host = url.host?.lowercase() ?: return null
        var block = hostBlocked(host)
        if (!block && (host == "youtube.com" || host.endsWith(".youtube.com"))) {
            val p = url.encodedPath ?: ""
            val full = if (url.encodedQuery != null) "$p?${url.encodedQuery}" else p
            block = YT_PATHS.any { full.startsWith(it) }
        }
        if (!block) return null
        counters[view]?.incrementAndGet()
        return WebResourceResponse("text/plain", "utf-8", 200, "OK",
            mapOf("Access-Control-Allow-Origin" to "*"), ByteArrayInputStream(EMPTY))
    }
}
