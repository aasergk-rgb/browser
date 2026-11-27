package com.kumo.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors

/** Favicon cache (memory + disk, keyed by host) and letter-icon fallback. */
object Favicons {
    private val mem = LruCache<String, Bitmap>(200)
    /** False in Super Private mode: icons are only kept in memory. */
    var diskEnabled = true
    private val io = Executors.newSingleThreadExecutor()

    private fun dir(c: Context) = File(c.cacheDir, "favicons").apply { mkdirs() }
    private fun key(url: String) = (Uri.parse(url).host ?: url).removePrefix("www.").removePrefix("m.")

    fun save(c: Context, url: String?, bmp: Bitmap?) {
        if (url == null || bmp == null || bmp.width < 8) return
        val k = key(url)
        val old = mem.get(k)
        if (old != null && old.width >= bmp.width) return
        mem.put(k, bmp)
        if (!diskEnabled) return
        val app = c.applicationContext
        io.execute {
            try { File(dir(app), "$k.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (_: Exception) {}
        }
    }

    fun get(c: Context, url: String): Bitmap? {
        val k = key(url)
        mem.get(k)?.let { return it }
        if (!diskEnabled) return null
        val f = File(dir(c), "$k.png")
        if (!f.exists()) return null
        return BitmapFactory.decodeFile(f.absolutePath)?.also { mem.put(k, it) }
    }

    fun clear(c: Context) { mem.evictAll(); dir(c).listFiles()?.forEach { it.delete() } }

    private val palette = intArrayOf(0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFE53935.toInt(), 0xFF8E24AA.toInt(),
        0xFFFB8C00.toInt(), 0xFF00897B.toInt(), 0xFF3949AB.toInt(), 0xFF6D4C41.toInt(), 0xFFD81B60.toInt(), 0xFF5E35B1.toInt())

    /** Round letter icon for sites without favicon. */
    fun letter(url: String, title: String?, sizePx: Int): Bitmap {
        val host = key(url)
        val ch = (host.firstOrNull { it.isLetterOrDigit() } ?: title?.firstOrNull() ?: '?').uppercaseChar()
        val b = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = palette[(host.hashCode() and 0x7fffffff) % palette.size]
        cv.drawOval(RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat()), p)
        p.color = 0xFFFFFFFF.toInt()
        p.textSize = sizePx * 0.46f
        p.typeface = Typeface.DEFAULT_BOLD
        p.textAlign = Paint.Align.CENTER
        val fm = p.fontMetrics
        cv.drawText(ch.toString(), sizePx / 2f, sizePx / 2f - (fm.ascent + fm.descent) / 2, p)
        return b
    }

    fun iconOrLetter(c: Context, url: String, title: String?, sizePx: Int): Bitmap =
        get(c, url) ?: letter(url, title, sizePx)
}
