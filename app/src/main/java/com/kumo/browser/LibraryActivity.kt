package com.kumo.browser

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.kumo.browser.webapk.WebApkInstaller

/** Bookmarks, history and installed web apps. */
class LibraryActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_PAGE = "page"
        const val PAGE_BOOKMARKS = 0
        const val PAGE_HISTORY = 1
        const val PAGE_APPS = 2
    }

    private sealed class Row {
        data class Header(val text: String) : Row()
        data class Item(val title: String, val sub: String, val icon: Bitmap?, val url: String? = null, val app: WebApp? = null) : Row()
    }

    private val db by lazy { BrowserDb.get(this) }
    private var page = PAGE_BOOKMARKS
    private val rows = ArrayList<Row>()
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var search: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_library)
        val root = findViewById<View>(R.id.library_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, i ->
            val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.updatePadding(b.left, b.top, b.right, b.bottom); i
        }
        list = findViewById(R.id.library_list)
        empty = findViewById(R.id.library_empty)
        search = findViewById(R.id.library_search)
        findViewById<View>(R.id.library_back).setOnClickListener { finish() }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        val tabs = findViewById<TabLayout>(R.id.library_tabs)
        listOf(R.string.bookmarks, R.string.history, R.string.webapps).forEach { tabs.addTab(tabs.newTab().setText(it)) }
        page = intent.getIntExtra(EXTRA_PAGE, PAGE_BOOKMARKS)
        tabs.getTabAt(page)?.select()
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { page = tab.position; reload() }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = reload()
        })
        findViewById<View>(R.id.library_clear).setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage(R.string.clear_history_confirm)
                .setPositiveButton(R.string.delete) { _, _ -> db.clearHistory(); reload() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        val q = search.text.toString().trim()
        rows.clear()
        val iconSize = dp(24)
        when (page) {
            PAGE_BOOKMARKS -> db.bookmarks(q).forEach {
                rows += Row.Item(it.title.ifBlank { it.url }, it.url, Favicons.iconOrLetter(this, it.url, it.title, iconSize), url = it.url)
            }
            PAGE_HISTORY -> {
                var lastDay = ""
                db.history(q, 500).forEach {
                    val day = DateUtils.formatDateTime(this, it.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY)
                    if (day != lastDay) { rows += Row.Header(day); lastDay = day }
                    rows += Row.Item(it.title.ifBlank { it.url }, it.url, Favicons.iconOrLetter(this, it.url, it.title, iconSize), url = it.url)
                }
            }
            PAGE_APPS -> WebAppStore.all(this).filter { q.isEmpty() || it.name.contains(q, true) || it.startUrl.contains(q, true) }.forEach {
                val state = when {
                    it.packageName == null -> getString(R.string.app_kind_shortcut)
                    WebApkInstaller.isInstalled(this, it.packageName) -> getString(R.string.app_kind_installed)
                    else -> getString(R.string.app_kind_missing)
                }
                rows += Row.Item(it.name, "${Uri.parse(it.startUrl).host} · $state", WebAppStore.loadIcon(this, it.id), app = it)
            }
        }
        findViewById<View>(R.id.library_clear).isVisible = page == PAGE_HISTORY && rows.isNotEmpty()
        empty.isVisible = rows.isEmpty()
        empty.setText(when (page) {
            PAGE_BOOKMARKS -> R.string.empty_bookmarks
            PAGE_HISTORY -> R.string.empty_history
            else -> R.string.no_installed_apps
        })
        adapter.notifyDataSetChanged()
    }

    private fun open(url: String, newTab: Boolean) {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url), this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_CURRENT_TAB, !newTab)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun onItemClick(r: Row.Item) {
        val app = r.app
        if (app != null) {
            if (app.packageName != null && !WebApkInstaller.isInstalled(this, app.packageName)) appMenu(app)
            else startActivity(WebAppStore.launchIntent(this, app.id))
        } else r.url?.let { open(it, false) }
    }

    private fun onItemLongClick(r: Row.Item) {
        val app = r.app
        if (app != null) { appMenu(app); return }
        val url = r.url ?: return
        val sheet = ActionSheet(this, url)
            .add(R.drawable.ic_open_new, R.string.open_in_new_tab) { open(url, true) }
            .add(R.drawable.ic_copy, R.string.copy_link) { copyText(url) }
        if (page == PAGE_BOOKMARKS) sheet.add(R.drawable.ic_delete, R.string.remove_bookmark) { db.removeBookmark(url); reload() }
        else sheet.add(R.drawable.ic_delete, R.string.delete) { db.deleteHistory(url); reload() }
        sheet.show()
    }

    private fun appMenu(app: WebApp) {
        val installed = app.packageName == null || WebApkInstaller.isInstalled(this, app.packageName)
        val sheet = ActionSheet(this, app.name)
        if (installed) sheet.add(R.drawable.ic_open_new, R.string.open) { startActivity(WebAppStore.launchIntent(this, app.id)) }
        sheet.add(R.drawable.ic_install, if (installed) R.string.add_shortcut_again else R.string.reinstall) {
            val icon = WebAppStore.loadAdaptiveIcon(this, app.id)
                ?: WebAppInstaller.makeAdaptiveIcon(WebAppStore.loadIcon(this, app.id), app.name, app.themeColor)
            WebAppInstaller.install(this, app, icon)
        }
        sheet.add(R.drawable.ic_delete, R.string.uninstall) {
            WebAppInstaller.uninstall(this, app)
            reload()
        }
        sheet.show()
    }

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val layout = if (viewType == 0) R.layout.item_library_header else R.layout.item_suggestion
            return object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(layout, parent, false)) {}
        }
        override fun getItemCount() = rows.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.Header -> (h.itemView as TextView).text = r.text
                is Row.Item -> {
                    val v = h.itemView
                    v.findViewById<ImageView>(R.id.sugg_icon).apply { imageTintList = null; setImageBitmap(r.icon) }
                    v.findViewById<TextView>(R.id.sugg_title).text = r.title
                    v.findViewById<TextView>(R.id.sugg_sub).text = r.sub
                    v.findViewById<View>(R.id.sugg_fill).isVisible = false
                    v.setOnClickListener { onItemClick(r) }
                    v.setOnLongClickListener { onItemLongClick(r); true }
                }
            }
        }
    }
}
