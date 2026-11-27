package com.kumo.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A website installed as a standalone app. */
data class WebApp(
    val id: String,
    val name: String,
    val startUrl: String,
    val scope: String,
    val themeColor: Int?,
    val showToolbar: Boolean,
    val desktopMode: Boolean = false,
    /** Package name of the generated launcher app (null = home screen shortcut). */
    val packageName: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("startUrl", startUrl).put("scope", scope)
        .put("themeColor", themeColor ?: JSONObject.NULL).put("showToolbar", showToolbar)
        .put("desktopMode", desktopMode).put("packageName", packageName ?: JSONObject.NULL)

    fun isInScope(url: Uri): Boolean {
        val s = Uri.parse(scope)
        if (url.scheme != "http" && url.scheme != "https") return true
        val host = url.host ?: return false
        val sh = s.host ?: return false
        // same site (allow subdomains, e.g. m.example.com <-> www.example.com)
        return host == sh || host.endsWith(".${baseDomain(sh)}") || host == baseDomain(sh)
    }

    companion object {
        fun fromJson(o: JSONObject) = WebApp(
            id = o.getString("id"),
            name = o.optString("name"),
            startUrl = o.optString("startUrl"),
            scope = o.optString("scope"),
            themeColor = if (o.isNull("themeColor")) null else o.optInt("themeColor"),
            showToolbar = o.optBoolean("showToolbar", false),
            desktopMode = o.optBoolean("desktopMode", false),
            packageName = if (o.isNull("packageName")) null else o.optString("packageName").ifBlank { null },
        )

        fun baseDomain(host: String): String {
            val parts = host.split('.')
            if (parts.size <= 2) return host
            // handle things like example.co.jp / example.com.au
            val sld = parts[parts.size - 2]
            return if (sld.length <= 3 && parts.last().length == 2 && parts.size >= 3 &&
                sld in setOf("co", "ne", "or", "ac", "go", "com", "net", "org", "gov", "edu")) {
                parts.takeLast(3).joinToString(".")
            } else parts.takeLast(2).joinToString(".")
        }
    }
}

object WebAppStore {
    private const val PREF = "webapps"
    private const val KEY = "apps"
    const val URI_SCHEME = "kumo-webapp"

    private fun sp(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun all(c: Context): List<WebApp> {
        val arr = try { JSONArray(sp(c).getString(KEY, "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull { i -> try { WebApp.fromJson(arr.getJSONObject(i)) } catch (e: Exception) { null } }
    }

    fun get(c: Context, id: String) = all(c).firstOrNull { it.id == id }
    fun byPackage(c: Context, pkg: String) = all(c).firstOrNull { it.packageName == pkg }

    /** Resolve kumo-webapp://app/<id> or kumo-webapp://pkg/<package>. */
    fun fromUri(c: Context, uri: Uri?): WebApp? {
        val seg = uri?.lastPathSegment ?: return null
        return if (uri.host == "pkg") byPackage(c, seg) else get(c, seg)
    }

    fun save(c: Context, app: WebApp) {
        val list = all(c).filter { it.id != app.id } + app
        sp(c).edit().putString(KEY, JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    fun delete(c: Context, id: String) {
        val list = all(c).filter { it.id != id }
        sp(c).edit().putString(KEY, JSONArray(list.map { it.toJson() }).toString()).apply()
        iconFile(c, id).delete()
        File(iconFile(c, id).parentFile, "$id.adaptive.png").delete()
    }

    fun iconFile(c: Context, id: String) = File(File(c.filesDir, "webapp_icons").apply { mkdirs() }, "$id.png")

    fun saveIcon(c: Context, id: String, bmp: Bitmap) {
        iconFile(c, id).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun saveAdaptiveIcon(c: Context, id: String, bmp: Bitmap) {
        File(iconFile(c, id).parentFile, "$id.adaptive.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun loadAdaptiveIcon(c: Context, id: String): Bitmap? =
        File(iconFile(c, id).parentFile, "$id.adaptive.png").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }

    fun loadIcon(c: Context, id: String): Bitmap? =
        iconFile(c, id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }

    fun launchIntent(c: Context, id: String): Intent {
        val pkg = get(c, id)?.packageName
        val uri = if (pkg != null) "$URI_SCHEME://pkg/$pkg" else "$URI_SCHEME://app/$id"
        return Intent(Intent.ACTION_VIEW, Uri.parse(uri), c, WebAppActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
    }
}
