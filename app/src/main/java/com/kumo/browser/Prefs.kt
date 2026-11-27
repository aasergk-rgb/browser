package com.kumo.browser

import android.content.Context
import androidx.preference.PreferenceManager

object Prefs {
    const val KEY_BG_PLAY = "background_play"
    const val KEY_AUTO_PIP = "auto_pip"
    const val KEY_SEARCH = "search_engine"
    const val KEY_HOME = "home_page"
    const val KEY_DESKTOP = "desktop_default"
    const val KEY_JS = "javascript"
    const val KEY_THIRD_PARTY_COOKIES = "third_party_cookies"

    private fun sp(c: Context) = PreferenceManager.getDefaultSharedPreferences(c)

    fun backgroundPlay(c: Context) = sp(c).getBoolean(KEY_BG_PLAY, true)
    fun autoPip(c: Context) = sp(c).getBoolean(KEY_AUTO_PIP, true)
    fun desktopDefault(c: Context) = sp(c).getBoolean(KEY_DESKTOP, false)
    fun javascript(c: Context) = sp(c).getBoolean(KEY_JS, true)
    fun thirdPartyCookies(c: Context) = sp(c).getBoolean(KEY_THIRD_PARTY_COOKIES, true)
    /** Custom home page URL, or null for the built-in start page. */
    fun customHomePage(c: Context): String? =
        sp(c).getString(KEY_HOME, null)?.trim()?.takeIf { it.isNotBlank() }?.let { resolveInput(c, it) }
    fun homePage(c: Context): String = customHomePage(c) ?: "https://www.google.com/"
    fun barOnTop(c: Context) = sp(c).getString("bar_position", "bottom") == "top"
    fun pullToRefresh(c: Context) = sp(c).getBoolean("pull_to_refresh", true)
    fun searchSuggestions(c: Context) = sp(c).getBoolean("search_suggestions", true)
    // Super Private mode
    fun privateLock(c: Context) = sp(c).getBoolean("private_lock", true)
    fun privateAutoWipeMinutes(c: Context) = sp(c).getString("private_autowipe", "5")?.toIntOrNull() ?: 5
    fun privateHttpsOnly(c: Context) = sp(c).getBoolean("private_https_only", true)
    fun privateJavascript(c: Context) = sp(c).getBoolean("private_js", true)
    fun privateAntiFingerprint(c: Context) = sp(c).getBoolean("private_antifp", true)
    fun searchEngine(c: Context) = sp(c).getString(KEY_SEARCH, "google") ?: "google"

    fun searchUrl(c: Context, query: String): String {
        val q = android.net.Uri.encode(query)
        return when (sp(c).getString(KEY_SEARCH, "google")) {
            "duckduckgo" -> "https://duckduckgo.com/?q=$q"
            "bing" -> "https://www.bing.com/search?q=$q"
            "yahoo" -> "https://search.yahoo.co.jp/search?p=$q"
            "brave" -> "https://search.brave.com/search?q=$q"
            else -> "https://www.google.com/search?q=$q"
        }
    }

    /** Turns user input into a URL (direct URL or search). */
    fun resolveInput(c: Context, input: String): String {
        val t = input.trim()
        if (t.isEmpty()) return "about:blank"
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*").matches(t) || t.startsWith("about:") ||
            t.startsWith("data:") || t.startsWith("javascript:")) return t
        if (!t.contains(' ') && (Regex("^[^\\s/]+\\.[a-zA-Z]{2,}(:\\d+)?(/.*)?$").matches(t) ||
                    Regex("^(localhost|\\d{1,3}(\\.\\d{1,3}){3})(:\\d+)?(/.*)?$").matches(t))) {
            return "https://$t"
        }
        return searchUrl(c, t)
    }
}
