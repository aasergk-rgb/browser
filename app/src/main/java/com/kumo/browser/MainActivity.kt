package com.kumo.browser

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : BaseWebActivity() {

    class Tab(var webView: WebView, var pendingUrl: String? = null) {
        var title: String = ""
        var url: String = ""
        var icon: Bitmap? = null
    }

    private val tabs = ArrayList<Tab>()
    private var current = -1

    private lateinit var content: LinearLayout
    private lateinit var toolbar: View
    private lateinit var urlBar: EditText
    private lateinit var progress: ProgressBar
    private lateinit var webContainer: FrameLayout
    private lateinit var tabCount: TextView
    override lateinit var fullscreenContainer: FrameLayout

    override val currentWebView: WebView? get() = tabs.getOrNull(current)?.webView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        content = findViewById(R.id.content)
        toolbar = findViewById(R.id.toolbar)
        urlBar = findViewById(R.id.url_bar)
        progress = findViewById(R.id.progress)
        webContainer = findViewById(R.id.web_container)
        tabCount = findViewById(R.id.tab_count)
        fullscreenContainer = findViewById(R.id.fullscreen_container)

        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            if (inPip) v.updatePadding(0, 0, 0, 0)
            else v.updatePadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }

        urlBar.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                loadInput(urlBar.text.toString()); true
            } else false
        }
        urlBar.setOnFocusChangeListener { _, has ->
            if (!has) urlBar.setText(tabs.getOrNull(current)?.url ?: "")
        }
        findViewById<View>(R.id.tabs_button).setOnClickListener { showTabs() }
        findViewById<ImageButton>(R.id.menu_button).setOnClickListener { showMenu(it) }

        if (!restoreTabs()) newTab(Prefs.homePage(this))
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val url: String? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { txt ->
                Regex("https?://\\S+").find(txt)?.value ?: Prefs.resolveInput(this, txt)
            }
            Intent.ACTION_WEB_SEARCH, Intent.ACTION_SEARCH ->
                intent.getStringExtra("query")?.let { Prefs.resolveInput(this, it) }
            else -> null
        }
        if (!url.isNullOrBlank()) {
            newTab(url)
            setIntent(Intent())
        }
    }

    // ---------------- Tabs ----------------

    private fun createWebView(): WebView = WebViewSetup.create(this, this).apply {
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun newTab(url: String?, select: Boolean = true): Tab {
        val tab = Tab(createWebView(), url)
        tabs.add(tab)
        if (select) selectTab(tabs.size - 1)
        updateTabCount()
        return tab
    }

    private fun selectTab(index: Int) {
        if (index !in tabs.indices) return
        current = index
        val tab = tabs[index]
        webContainer.removeAllViews()
        webContainer.addView(tab.webView)
        tab.pendingUrl?.let { tab.webView.loadUrl(it); tab.url = it; tab.pendingUrl = null }
        urlBar.setText(tab.url)
        progress.isVisible = false
        tab.webView.requestFocus()
        updateTabCount()
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val tab = tabs.removeAt(index)
        if (tab.webView.parent != null) webContainer.removeView(tab.webView)
        destroyWebView(tab.webView)
        if (tabs.isEmpty()) {
            current = -1
            newTab(Prefs.homePage(this))
            return
        }
        if (current >= tabs.size) current = tabs.size - 1
        else if (index < current) current--
        selectTab(current)
    }

    private fun tabOf(view: WebView) = tabs.firstOrNull { it.webView === view }

    private fun updateTabCount() {
        tabCount.text = tabs.size.toString()
    }

    private fun saveTabs() {
        val arr = JSONArray()
        tabs.forEach { t ->
            val u = t.pendingUrl ?: t.webView.url ?: t.url
            if (!u.isNullOrBlank() && u != "about:blank") arr.put(JSONObject().put("url", u).put("title", t.title))
        }
        getSharedPreferences("session", MODE_PRIVATE).edit()
            .putString("tabs", arr.toString()).putInt("current", current).apply()
    }

    private fun restoreTabs(): Boolean {
        val sp = getSharedPreferences("session", MODE_PRIVATE)
        val arr = try { JSONArray(sp.getString("tabs", "[]")) } catch (e: Exception) { JSONArray() }
        if (arr.length() == 0) return false
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            newTab(o.optString("url"), select = false).apply {
                title = o.optString("title"); url = o.optString("url")
            }
        }
        selectTab(sp.getInt("current", 0).coerceIn(0, tabs.size - 1))
        return true
    }

    private fun showTabs() {
        val dialog = BottomSheetDialog(this)
        val v = LayoutInflater.from(this).inflate(R.layout.dialog_tabs, null)
        val list = v.findViewById<RecyclerView>(R.id.tab_list)
        list.layoutManager = LinearLayoutManager(this)
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_tab, parent, false)) {}

            override fun getItemCount() = tabs.size
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val t = tabs[position]
                val iv = holder.itemView
                iv.findViewById<TextView>(R.id.tab_title).text = t.title.ifBlank { t.url.ifBlank { getString(R.string.new_tab) } }
                iv.findViewById<TextView>(R.id.tab_url).text = t.url
                val icon = iv.findViewById<ImageView>(R.id.tab_icon)
                if (t.icon != null) icon.setImageBitmap(t.icon) else icon.setImageResource(R.drawable.ic_globe)
                iv.isSelected = position == current
                iv.setBackgroundResource(if (position == current) R.drawable.bg_tab_selected else 0)
                iv.findViewById<View>(R.id.tab_audio).isVisible = MediaHub.isPlayingIn(t.webView)
                iv.setOnClickListener {
                    selectTab(holder.bindingAdapterPosition); dialog.dismiss()
                }
                iv.findViewById<View>(R.id.tab_close).setOnClickListener {
                    val p = holder.bindingAdapterPosition
                    if (p == RecyclerView.NO_POSITION) return@setOnClickListener
                    val last = tabs.size == 1
                    closeTab(p)
                    if (last) dialog.dismiss() else notifyItemRemoved(p)
                    notifyItemRangeChanged(0, tabs.size)
                }
            }
        }
        list.adapter = adapter
        list.scrollToPosition(current.coerceAtLeast(0))
        v.findViewById<View>(R.id.tab_new).setOnClickListener {
            dialog.dismiss()
            newTab(Prefs.homePage(this))
            urlBar.requestFocus()
            urlBar.selectAll()
            getSystemService(InputMethodManager::class.java).showSoftInput(urlBar, 0)
        }
        v.findViewById<View>(R.id.tab_close_all).setOnClickListener {
            dialog.dismiss()
            while (tabs.size > 1) closeTab(0)
            closeTab(0)
        }
        dialog.setContentView(v)
        dialog.show()
    }

    // ---------------- Navigation ----------------

    private fun loadInput(text: String) {
        val url = Prefs.resolveInput(this, text)
        currentWebView?.loadUrl(url)
        urlBar.clearFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(urlBar.windowToken, 0)
        currentWebView?.requestFocus()
    }

    private fun showMenu(anchor: View) {
        val wv = currentWebView
        val pm = PopupMenu(this, anchor)
        pm.menuInflater.inflate(R.menu.main_menu, pm.menu)
        pm.menu.findItem(R.id.action_forward).isEnabled = wv?.canGoForward() == true
        pm.menu.findItem(R.id.action_back).isEnabled = wv?.canGoBack() == true
        pm.menu.findItem(R.id.action_adblock).apply {
            title = adblockMenuTitle(wv)
            isChecked = wv != null && AdBlocker.enabled && !AdBlocker.isAllowed(wv.url?.let { Uri.parse(it).host })
        }
        pm.menu.findItem(R.id.action_desktop).isChecked = wv?.let { WebViewSetup.isDesktop(it) } == true
        pm.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_back -> wv?.goBack()
                R.id.action_forward -> wv?.goForward()
                R.id.action_reload -> wv?.reload()
                R.id.action_new_tab -> newTab(Prefs.homePage(this))
                R.id.action_pip -> enterPip()
                R.id.action_adblock -> wv?.let { toggleAdblockForSite(it) }
                R.id.action_install -> wv?.let { WebAppInstaller.start(this, it) }
                R.id.action_webapps -> showWebApps()
                R.id.action_desktop -> wv?.let {
                    WebViewSetup.setDesktopMode(it, !WebViewSetup.isDesktop(it)); it.reload()
                }
                R.id.action_share -> wv?.url?.let { u ->
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, u).putExtra(Intent.EXTRA_SUBJECT, wv.title), null))
                }
                R.id.action_find -> showFind()
                R.id.action_settings -> startActivity(Intent(this, SettingsActivity::class.java))
                R.id.action_quit -> {
                    MediaHub.command("pause")
                    MediaPlaybackService.stop(this)
                    finishAndRemoveTask()
                }
            }
            true
        }
        pm.show()
    }

    private fun showFind() {
        val wv = currentWebView ?: return
        val edit = EditText(this).apply { hint = getString(R.string.find_in_page); setSingleLine() }
        val box = FrameLayout(this).apply {
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0); addView(edit)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.find_in_page)
            .setView(box)
            .setPositiveButton(R.string.find_next) { _, _ -> }
            .setNegativeButton(R.string.close) { _, _ -> wv.clearMatches() }
            .create().apply {
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val q = edit.text.toString()
                        if (q.isNotEmpty()) {
                            if (wv.getTag(R.id.tag_find) == q) wv.findNext(true)
                            else { wv.findAllAsync(q); wv.setTag(R.id.tag_find, q) }
                        }
                    }
                }
                show()
            }
    }

    private fun showWebApps() {
        val apps = WebAppStore.all(this)
        if (apps.isEmpty()) {
            AlertDialog.Builder(this).setTitle(R.string.installed_apps)
                .setMessage(R.string.no_installed_apps)
                .setPositiveButton(android.R.string.ok, null).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.installed_apps)
            .setItems(apps.map { "${it.name}\n${Uri.parse(it.startUrl).host}" }.toTypedArray()) { _, which ->
                val app = apps[which]
                AlertDialog.Builder(this)
                    .setTitle(app.name)
                    .setItems(arrayOf(getString(R.string.open), getString(R.string.add_shortcut_again), getString(R.string.uninstall))) { _, a ->
                        when (a) {
                            0 -> startActivity(WebAppStore.launchIntent(this, app.id))
                            1 -> {
                                val icon = WebAppStore.loadIcon(this, app.id)
                                WebAppInstaller.install(this, app, WebAppInstaller.makeAdaptiveIcon(icon, app.name, app.themeColor))
                            }
                            2 -> {
                                WebAppInstaller.uninstall(this, app)
                                Toast.makeText(this, getString(R.string.uninstalled, app.name), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }.show()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    override fun onBack(): Boolean {
        if (urlBar.hasFocus()) { urlBar.clearFocus(); currentWebView?.requestFocus(); return true }
        if (super.onBack()) return true
        // A tab opened from another app / window: close it and go back to the previous one
        if (tabs.size > 1 && current == tabs.size - 1 && currentWebView?.canGoBack() == false) {
            closeTab(current); return true
        }
        // Keep running in the background (like other browsers) instead of finishing
        moveTaskToBack(true)
        return true
    }

    // ---------------- WebHost ----------------

    override fun isOwnWebView(view: WebView) = tabOf(view) != null
    override fun allWebViews() = tabs.map { it.webView }
    override fun ownerIntent() = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    override fun ownerLabel() = getString(R.string.app_name)

    override fun setChromeVisible(visible: Boolean) {
        toolbar.isVisible = visible
        if (!visible) progress.isVisible = false
        ViewCompat.requestApplyInsets(content)
    }

    override fun onTitle(view: WebView, title: String?) {
        tabOf(view)?.title = title ?: ""
    }

    override fun onIcon(view: WebView, icon: Bitmap?) {
        tabOf(view)?.icon = icon
    }

    override fun onProgress(view: WebView, progress: Int) {
        if (view !== currentWebView) return
        this.progress.progress = progress
        this.progress.isVisible = progress < 100 && toolbar.isVisible
    }

    override fun onUrlChanged(view: WebView, url: String?) {
        val t = tabOf(view) ?: return
        if (url != null) t.url = url
        if (view === currentWebView && !urlBar.hasFocus()) urlBar.setText(t.url)
    }

    override fun onPageStarted(view: WebView, url: String?) {
        // page navigated – the old media session (if it belonged to this view) is gone
        if (MediaHub.activeWebView === view && !MediaHub.state.playing) MediaHub.release(view)
    }

    override fun onCreateWindow(view: WebView, resultMsg: Message, userGesture: Boolean): Boolean {
        if (!userGesture) return false // block pop-ups
        val tab = newTab(null)
        (resultMsg.obj as WebView.WebViewTransport).webView = tab.webView
        resultMsg.sendToTarget()
        return true
    }

    override fun onCloseWindow(view: WebView) {
        val i = tabs.indexOfFirst { it.webView === view }
        if (i >= 0) closeTab(i)
    }

    override fun onRendererGone(view: WebView) {
        val i = tabs.indexOfFirst { it.webView === view }
        if (i < 0) return
        val t = tabs[i]
        (view.parent as? ViewGroup)?.removeView(view)
        try { view.destroy() } catch (_: Exception) {}
        t.webView = createWebView()
        t.pendingUrl = t.url
        if (i == current) selectTab(i)
    }

    override fun onStop() {
        saveTabs()
        super.onStop()
    }

    override fun onDestroy() {
        tabs.forEach { destroyWebView(it.webView) }
        tabs.clear()
        super.onDestroy()
    }
}
