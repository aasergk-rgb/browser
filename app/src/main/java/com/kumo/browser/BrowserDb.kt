package com.kumo.browser

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Site(val url: String, val title: String, val time: Long = 0, val visits: Int = 0)

/** History & bookmarks storage. */
class BrowserDb private constructor(c: Context) : SQLiteOpenHelper(c, "browser.db", null, 1) {

    companion object {
        @Volatile private var instance: BrowserDb? = null
        fun get(c: Context): BrowserDb =
            instance ?: synchronized(this) { instance ?: BrowserDb(c.applicationContext).also { instance = it } }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE history(url TEXT PRIMARY KEY, title TEXT, visits INTEGER, last_visit INTEGER)")
        db.execSQL("CREATE INDEX history_time ON history(last_visit)")
        db.execSQL("CREATE TABLE bookmarks(url TEXT PRIMARY KEY, title TEXT, created INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    // ---------------- History ----------------
    fun recordVisit(url: String, title: String?) {
        if (!url.startsWith("http")) return
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.execSQL(
            "INSERT INTO history(url,title,visits,last_visit) VALUES(?,?,1,?) " +
                    "ON CONFLICT(url) DO UPDATE SET visits=visits+1, last_visit=excluded.last_visit, " +
                    "title=CASE WHEN excluded.title<>'' THEN excluded.title ELSE title END",
            arrayOf(url, title ?: "", now)
        )
    }

    fun updateTitle(url: String, title: String) {
        if (title.isBlank()) return
        writableDatabase.update("history", ContentValues().apply { put("title", title) }, "url=?", arrayOf(url))
    }

    fun history(query: String = "", limit: Int = 300): List<Site> {
        val q = "%${query.replace("%", "")}%"
        return readableDatabase.rawQuery(
            "SELECT url,title,last_visit,visits FROM history WHERE url LIKE ? OR title LIKE ? ORDER BY last_visit DESC LIMIT $limit",
            arrayOf(q, q)
        ).use { c -> generateSequence { if (c.moveToNext()) Site(c.getString(0), c.getString(1), c.getLong(2), c.getInt(3)) else null }.toList() }
    }

    /** Most visited sites, one per host. */
    fun topSites(limit: Int = 8): List<Site> {
        val list = readableDatabase.rawQuery(
            "SELECT url,title,last_visit,visits FROM history WHERE last_visit > ? ORDER BY visits DESC, last_visit DESC LIMIT 200",
            arrayOf((System.currentTimeMillis() - 60L * 24 * 3600 * 1000).toString())
        ).use { c -> generateSequence { if (c.moveToNext()) Site(c.getString(0), c.getString(1), c.getLong(2), c.getInt(3)) else null }.toList() }
        val seen = HashSet<String>()
        return list.filter { seen.add(android.net.Uri.parse(it.url).host ?: it.url) }.take(limit)
    }

    fun deleteHistory(url: String) { writableDatabase.delete("history", "url=?", arrayOf(url)) }
    fun deleteHost(host: String) {
        writableDatabase.delete("history", "url LIKE ? OR url LIKE ?", arrayOf("http://$host/%", "https://$host/%"))
    }
    fun clearHistory() { writableDatabase.delete("history", null, null) }

    // ---------------- Bookmarks ----------------
    fun isBookmarked(url: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM bookmarks WHERE url=?", arrayOf(url)).use { it.moveToFirst() }

    fun addBookmark(url: String, title: String) {
        writableDatabase.insertWithOnConflict("bookmarks", null, ContentValues().apply {
            put("url", url); put("title", title); put("created", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun removeBookmark(url: String) { writableDatabase.delete("bookmarks", "url=?", arrayOf(url)) }

    fun bookmarks(query: String = ""): List<Site> {
        val q = "%${query.replace("%", "")}%"
        return readableDatabase.rawQuery(
            "SELECT url,title,created FROM bookmarks WHERE url LIKE ? OR title LIKE ? ORDER BY created DESC",
            arrayOf(q, q)
        ).use { c -> generateSequence { if (c.moveToNext()) Site(c.getString(0), c.getString(1), c.getLong(2)) else null }.toList() }
    }

    /** Suggestions for the address bar: bookmarks first, then history. */
    fun suggest(query: String, limit: Int = 6): List<Site> {
        if (query.isBlank()) return emptyList()
        val b = bookmarks(query).take(3)
        val h = history(query, 30).sortedByDescending { it.visits }
        return (b + h).distinctBy { it.url }.take(limit)
    }
}
