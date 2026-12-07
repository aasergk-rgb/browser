package com.kumo.browser

import android.animation.ValueAnimator
import android.app.DownloadManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.abs

open class MainActivity : BaseWebActivity() {

    companion object {
        const val HOME = "kumo:home"
        const val EXTRA_CURRENT_TAB = "kumo_current_tab"
    }

    class Tab(var webView: WebView, var pendingUrl: String? = null) {
        var isHome = false
        var title: String = ""
        var url: String = ""
        var icon: Bitmap? = null
        var thumb: Bitmap? = null
        /** The tab was opened from the start page: going "back" from its first page returns there. */
        var fromHome = false
        /** Tab opened by another tab (link with target=_blank): back closes it and returns to the parent. */
        var parent: Tab? = null
        var loading = false
    }

    private val tabs = ArrayList<Tab>()
    private var current = -1
    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val db by lazy { BrowserDb.get(this) }

    // views
    private lateinit var root: FrameLayout
    private lateinit var content: LinearLayout
    private lateinit var addressBar: View
    private lateinit var progress: LinearProgressIndicator
    private lateinit var btnBack: ImageButton
    private lateinit var pill: View
    private lateinit var siteIcon: ImageView
    private lateinit var addressText: TextView
    private lateinit var adBadge: TextView
    private lateinit var btnReload: ImageButton
    private lateinit var tabCount: TextView
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var webContainer: FrameLayout
    private lateinit var pageArea: FrameLayout
    private lateinit var homeView: NestedScrollView
    private lateinit var searchOverlay: View
    private lateinit var searchInput: EditText
    private lateinit var searchList: RecyclerView
    private lateinit var tabSwitcher: View
    private lateinit var tabsGrid: RecyclerView
    private lateinit var findBar: View
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView
    override lateinit var fullscreenContainer: FrameLayout

    override val currentWebView: WebView? get() = tabs.getOrNull(current)?.webView
    private val currentTab: Tab? get() = tabs.getOrNull(current)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isPrivate) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_main)
        bindViews()
        if (isPrivate) setupPrivateUi()
        setupInsets()
        setupAddressBar()
        setupSearch()
        setupTabSwitcher()
        setupFindBar()
        setupHome()
        applyBarPosition()

        swipe.setOnRefreshListener { currentWebView?.reload() }
        swipe.setOnChildScrollUpCallback { _, _ -> (currentWebView?.scrollY ?: 0) > 0 || currentTab?.isHome == true }

        if (isPrivate || !restoreTabs()) newTab(null)
        handleIntent(intent)
    }

    private fun setupPrivateUi() {
        // incognito keyboard for every text field we own
        val noLearn = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        searchInput.imeOptions = searchInput.imeOptions or noLearn
        findInput.imeOptions = findInput.imeOptions or noLearn
        addressText.hint = getString(R.string.private_search_hint)
        homeView.findViewById<ImageView>(R.id.home_logo).setImageResource(R.drawable.ic_incognito_logo)
        homeView.findViewById<TextView>(R.id.home_title).setText(R.string.private_mode)
        homeView.findViewById<View>(R.id.home_private).isVisible = true
        homeView.findViewById<TextView>(R.id.home_search_hint).setText(R.string.private_search_hint)
        homeView.findViewById<View>(R.id.home_private_close).setOnClickListener { exitPrivate() }
        val proto = buildString {
            append(getString(R.string.private_feat_isolated)).append('\n')
            append(getString(R.string.private_feat_wipe, Prefs.privateAutoWipeMinutes(this@MainActivity).let {
                if (it <= 0) getString(R.string.private_wipe_on_close) else getString(R.string.private_wipe_after, it) })).append('\n')
            append(getString(R.string.private_feat_blocker)).append('\n')
            if (Prefs.privateAntiFingerprint(this@MainActivity)) append(getString(R.string.private_feat_fp)).append('\n')
            if (Prefs.privateHttpsOnly(this@MainActivity)) append(getString(R.string.private_feat_https)).append('\n')
            append(getString(R.string.private_feat_misc))
        }
        homeView.findViewById<TextView>(R.id.home_private_text).text = proto
    }

    /** Close every private tab, wipe all data and kill the isolated process. Overridden in PrivateActivity. */
    protected open fun exitPrivate() {}

    private fun bindViews() {
        root = findViewById(R.id.root)
        content = findViewById(R.id.content)
        addressBar = findViewById(R.id.address_bar)
        progress = findViewById(R.id.progress)
        btnBack = findViewById(R.id.btn_back)
        pill = findViewById(R.id.address_pill)
        siteIcon = findViewById(R.id.site_icon)
        addressText = findViewById(R.id.address_text)
        adBadge = findViewById(R.id.adblock_badge)
        btnReload = findViewById(R.id.btn_reload)
        tabCount = findViewById(R.id.tab_count)
        swipe = findViewById(R.id.swipe_refresh)
        webContainer = findViewById(R.id.web_container)
        pageArea = findViewById(R.id.page_area)
        homeView = findViewById(R.id.home_view)
        searchOverlay = findViewById(R.id.search_overlay)
        searchInput = findViewById(R.id.search_input)
        searchList = findViewById(R.id.search_list)
        tabSwitcher = findViewById(R.id.tab_switcher)
        tabsGrid = findViewById(R.id.tabs_grid)
        findBar = findViewById(R.id.find_bar)
        findInput = findViewById(R.id.find_input)
        findCount = findViewById(R.id.find_count)
        fullscreenContainer = findViewById(R.id.fullscreen_container)
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottom = maxOf(bars.bottom, ime.bottom)
            if (inPip) content.updatePadding(0, 0, 0, 0)
            else content.updatePadding(bars.left, bars.top, bars.right, bottom)
            searchOverlay.updatePadding(bars.left, bars.top, bars.right, bottom)
            tabSwitcher.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        applyBarPosition()
        swipe.isEnabled = Prefs.pullToRefresh(this)
        if (!isPrivate) com.kumo.browser.webapk.WebApkInstaller.resumePending(this)
        if (currentTab?.isHome == true) refreshHome()
    }

    private fun applyBarPosition() {
        val top = Prefs.barOnTop(this)
        content.removeView(addressBar)
        content.removeView(findBar)
        if (top) {
            content.addView(addressBar, 0)
            content.addView(findBar, 1)
        } else {
            content.addView(findBar, 0)
            content.addView(addressBar)
        }
        // progress line sits on the edge touching the page
        val bar = addressBar as LinearLayout
        bar.removeView(progress)
        bar.addView(progress, if (top) bar.childCount else 0)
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
            closeOverlays()
            val tab = currentTab
            if (intent.getBooleanExtra(EXTRA_CURRENT_TAB, false) && tab != null) loadUrl(tab, url)
            else newTab(url)
            setIntent(Intent())
        }
    }

    // =====================================================================================
    // Tabs
    // =====================================================================================

    private fun createWebView(): WebView = WebViewSetup.create(this, this).apply {
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setOnLongClickListener { onWebLongPress(this) }
        setFindListener { active, count, done ->
            if (this === currentWebView && done) findCount.text = if (count == 0) "0/0" else "${active + 1}/$count"
        }
    }

    /** [url] null = start page (or the configured home page). */
    private fun newTab(url: String?, select: Boolean = true, parent: Tab? = null): Tab {
        val target = url ?: Prefs.customHomePage(this)
        val tab = Tab(createWebView(), target)
        tab.parent = parent
        if (target == null || target == HOME) { tab.isHome = true; tab.pendingUrl = null }
        val insertAt = if (parent != null) (tabs.indexOf(parent) + 1).coerceAtMost(tabs.size) else tabs.size
        tabs.add(insertAt, tab)
        if (select) selectTab(insertAt)
        updateTabCount()
        return tab
    }

    private fun selectTab(index: Int) {
        if (index !in tabs.indices) return
        currentTab?.let { if (it !== tabs[index]) captureThumb(it) }
        current = index
        val tab = tabs[index]
        webContainer.removeAllViews()
        (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
        webContainer.addView(tab.webView)
        tab.pendingUrl?.let { tab.webView.loadUrl(it); tab.url = it; tab.pendingUrl = null }
        showHome(tab.isHome)
        updateAddressBar()
        updateTabCount()
        if (findBar.isVisible) hideFind()
        updatePipParams()
    }

    private fun showHome(home: Boolean) {
        homeView.isVisible = home
        swipe.visibility = if (home) View.INVISIBLE else View.VISIBLE
        if (home) { refreshHome(); homeView.scrollTo(0, 0) }
    }

    private fun loadUrl(tab: Tab, url: String) {
        if (tab.isHome) {
            tab.isHome = false
            tab.fromHome = !tab.webView.canGoBack()
            if (tab === currentTab) showHome(false)
        }
        tab.webView.loadUrl(url)
        tab.url = url
        if (tab === currentTab) updateAddressBar()
    }

    private var lastClosed: Pair<Int, Tab>? = null

    private fun closeTab(index: Int, undoable: Boolean = true) {
        if (index !in tabs.indices) return
        val tab = tabs.removeAt(index)
        if (tab.webView.parent != null) (tab.webView.parent as ViewGroup).removeView(tab.webView)
        lastClosed?.second?.let { destroyWebView(it.webView) }
        lastClosed = null
        if (undoable && !tab.isHome) {
            lastClosed = index to tab
            if (MediaHub.isPlayingIn(tab.webView)) MediaHub.command("pause")
            Snackbar.make(root, R.string.tab_closed, Snackbar.LENGTH_LONG)
                .setAnchorView(if (tabSwitcher.isVisible) null else addressBar)
                .setAction(R.string.undo) { undoClose() }
                .show()
        } else destroyWebView(tab.webView)

        tabs.forEach { if (it.parent === tab) it.parent = null }
        if (tabs.isEmpty()) {
            current = -1
            newTab(null)
            return
        }
        val parentIdx = tab.parent?.let { tabs.indexOf(it) } ?: -1
        current = when {
            index == current && parentIdx >= 0 -> parentIdx
            index < current -> current - 1
            current >= tabs.size -> tabs.size - 1
            else -> current
        }.coerceIn(0, tabs.size - 1)
        selectTab(current)
        tabsAdapter.notifyDataSetChanged()
        updateTabCount()
    }

    private fun undoClose() {
        val (idx, tab) = lastClosed ?: return
        lastClosed = null
        val i = idx.coerceAtMost(tabs.size)
        tabs.add(i, tab)
        if (tabSwitcher.isVisible) { tabsAdapter.notifyDataSetChanged(); current = i; updateTabCount() }
        else selectTab(i)
    }

    private fun tabOf(view: WebView) = tabs.firstOrNull { it.webView === view }

    private fun updateTabCount() {
        tabCount.text = if (tabs.size > 99) ":D" else tabs.size.toString()
        tabSwitcher.findViewById<TextView>(R.id.tabs_title).text = getString(R.string.tabs_count, tabs.size)
    }

    private fun captureThumb(tab: Tab) {
        if (tab.isHome) { tab.thumb = null; return }
        val wv = tab.webView
        if (wv.width == 0 || wv.height == 0 || wv.parent == null) return
        try {
            val scale = 0.4f
            val bmp = Bitmap.createBitmap((wv.width * scale).toInt(), (wv.height * scale).toInt(), Bitmap.Config.RGB_565)
            val c = Canvas(bmp)
            c.scale(scale, scale)
            c.translate(-wv.scrollX.toFloat(), -wv.scrollY.toFloat())
            wv.draw(c)
            tab.thumb = bmp
        } catch (_: Throwable) {}
    }

    private fun saveTabs() {
        if (isPrivate) return
        val arr = JSONArray()
        tabs.forEach { t ->
            val u = if (t.isHome) HOME else (t.pendingUrl ?: t.webView.url ?: t.url)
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
            val u = o.optString("url")
            newTab(u, select = false).apply {
                title = o.optString("title")
                if (!isHome) url = u
                icon = if (!isHome) Favicons.get(this@MainActivity, u) else null
            }
        }
        selectTab(sp.getInt("current", 0).coerceIn(0, tabs.size - 1))
        return true
    }

    // =====================================================================================
    // Address bar
    // =====================================================================================

    private fun setupAddressBar() {
        btnBack.setOnClickListener { onBack() }
        btnBack.setOnLongClickListener { showBackHistory(); true }
        btnReload.setOnClickListener {
            val t = currentTab ?: return@setOnClickListener
            if (t.loading) t.webView.stopLoading() else t.webView.reload()
        }
        findViewById<View>(R.id.btn_tabs).setOnClickListener { openTabSwitcher() }
        findViewById<View>(R.id.btn_tabs).setOnLongClickListener {
            ActionSheet(this, null)
                .add(R.drawable.ic_add, R.string.new_tab) { newTab(null); openSearch(null) }
                .add(R.drawable.ic_close, R.string.close_tab) { closeTab(current) }
                .show()
            true
        }
        findViewById<View>(R.id.btn_menu).setOnClickListener { showMenu() }

        // Gestures on the address pill: tap = search, swipe sideways = switch tab,
        // swipe towards the page = tab overview, long press = copy URL
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { openSearch(currentTab?.takeIf { !it.isHome }?.url); return true }
            override fun onLongPress(e: MotionEvent) {
                val u = currentTab?.takeIf { !it.isHome }?.url ?: return
                pill.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                copyText(u)
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val start = e1 ?: return false
                val dx = e2.x - start.x
                val dy = e2.y - start.y
                if (abs(dx) > abs(dy) && abs(dx) > dp(40)) {
                    switchTabBySwipe(if (dx < 0) 1 else -1); return true
                }
                val towardsPage = if (Prefs.barOnTop(this@MainActivity)) dy > 0 else dy < 0
                if (abs(dy) > abs(dx) && abs(dy) > dp(30) && towardsPage) { openTabSwitcher(); return true }
                return false
            }
        })
        pill.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) v.isPressed = true
            if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) v.isPressed = false
            detector.onTouchEvent(e)
        }
    }

    private fun switchTabBySwipe(dir: Int) {
        val target = current + dir
        if (target !in tabs.indices) {
            pageArea.animate().translationX(-dir * dp(24).toFloat()).setDuration(90).withEndAction {
                pageArea.animate().translationX(0f).setDuration(120).start()
            }.start()
            return
        }
        val w = pageArea.width.toFloat()
        pageArea.animate().translationX(-dir * w * 0.25f).alpha(0f).setDuration(110).withEndAction {
            selectTab(target)
            pageArea.translationX = dir * w * 0.25f
            pageArea.animate().translationX(0f).alpha(1f).setDuration(160).start()
        }.start()
    }

    private fun showBackHistory() {
        val wv = currentWebView ?: return
        val list = wv.copyBackForwardList()
        if (list.size <= 1) return
        val sheet = ActionSheet(this, getString(R.string.history))
        for (i in list.currentIndex - 1 downTo maxOf(0, list.currentIndex - 10)) {
            val item = list.getItemAtIndex(i)
            val steps = i - list.currentIndex
            sheet.add(R.drawable.ic_history, item.title?.ifBlank { item.url } ?: item.url) { wv.goBackOrForward(steps) }
        }
        sheet.show()
    }

    private fun updateAddressBar() {
        val tab = currentTab ?: return
        val wv = tab.webView
        if (tab.isHome) {
            addressText.text = ""
            siteIcon.setImageResource(R.drawable.ic_search)
            btnReload.isVisible = false
            adBadge.isVisible = false
        } else {
            val uri = Uri.parse(tab.url)
            addressText.text = displayUrl(tab.url)
            siteIcon.setImageResource(if (uri.scheme == "https") R.drawable.ic_lock else R.drawable.ic_info)
            btnReload.isVisible = true
            btnReload.setImageResource(if (tab.loading) R.drawable.ic_close else R.drawable.ic_refresh)
            updateAdBadge()
        }
        btnBack.isEnabled = wv.canGoBack() || tab.fromHome || tab.parent != null
        btnBack.alpha = if (btnBack.isEnabled) 1f else 0.38f
    }

    private fun updateAdBadge() {
        val wv = currentWebView ?: return
        val n = AdBlocker.blockedCount(wv)
        adBadge.isVisible = n > 0 && AdBlocker.activeFor(wv) && currentTab?.isHome == false
        adBadge.text = if (n > 999) "999+" else n.toString()
    }

    private fun displayUrl(url: String): String {
        val u = Uri.parse(url)
        if (u.scheme == "http" || u.scheme == "https") {
            return (u.host ?: url).removePrefix("www.")
        }
        return url
    }

    // =====================================================================================
    // Search overlay
    // =====================================================================================

    private sealed class Suggestion {
        data class Go(val url: String) : Suggestion()
        data class Search(val query: String) : Suggestion()
        data class Page(val site: Site, val bookmark: Boolean) : Suggestion()
    }

    private val suggestions = ArrayList<Suggestion>()
    private var suggestToken = 0
    private val suggestAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_suggestion, parent, false)) {}
        override fun getItemCount() = suggestions.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val s = suggestions[position]
            val v = h.itemView
            val icon = v.findViewById<ImageView>(R.id.sugg_icon)
            val title = v.findViewById<TextView>(R.id.sugg_title)
            val sub = v.findViewById<TextView>(R.id.sugg_sub)
            val fill = v.findViewById<View>(R.id.sugg_fill)
            icon.imageTintList = null
            when (s) {
                is Suggestion.Go -> {
                    icon.setImageResource(R.drawable.ic_open_new); tint(icon)
                    title.text = s.url; sub.text = getString(R.string.open_url); sub.isVisible = true
                    fill.isVisible = false
                    v.setOnClickListener { go(s.url) }
                }
                is Suggestion.Search -> {
                    icon.setImageResource(R.drawable.ic_search); tint(icon)
                    title.text = s.query; sub.isVisible = false
                    fill.isVisible = true
                    fill.setOnClickListener { searchInput.setText(s.query); searchInput.setSelection(s.query.length) }
                    v.setOnClickListener { go(Prefs.searchUrl(this@MainActivity, s.query)) }
                }
                is Suggestion.Page -> {
                    val fav = Favicons.get(this@MainActivity, s.site.url)
                    if (fav != null) icon.setImageBitmap(fav)
                    else { icon.setImageResource(if (s.bookmark) R.drawable.ic_star else R.drawable.ic_history); tint(icon) }
                    title.text = s.site.title.ifBlank { s.site.url }
                    sub.text = s.site.url; sub.isVisible = true
                    fill.isVisible = true
                    fill.setOnClickListener { searchInput.setText(s.site.url); searchInput.setSelection(s.site.url.length) }
                    v.setOnClickListener { go(s.site.url) }
                }
            }
        }
        private fun tint(iv: ImageView) {
            iv.imageTintList = android.content.res.ColorStateList.valueOf(
                com.google.android.material.color.MaterialColors.getColor(iv, com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
    }

    private fun setupSearch() {
        searchList.layoutManager = LinearLayoutManager(this)
        searchList.adapter = suggestAdapter
        searchList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) hideKeyboard(searchInput)
            }
        })
        findViewById<View>(R.id.search_back).setOnClickListener { closeSearch() }
        findViewById<View>(R.id.search_clear).setOnClickListener { searchInput.setText(""); showKeyboard(searchInput) }
        searchInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                val t = searchInput.text.toString()
                if (t.isNotBlank()) go(Prefs.resolveInput(this, t))
                true
            } else false
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { updateSuggestions(s?.toString() ?: "") }
        })
        findViewById<View>(R.id.search_current_copy).setOnClickListener {
            currentTab?.url?.let { copyText(it) }
        }
        findViewById<View>(R.id.search_current_share).setOnClickListener { shareCurrent() }
        findViewById<View>(R.id.search_current).setOnClickListener {
            val u = currentTab?.url ?: return@setOnClickListener
            searchInput.setText(u); searchInput.setSelection(u.length)
        }
    }

    private fun openSearch(prefill: String?) {
        val tab = currentTab
        val card = findViewById<View>(R.id.search_current)
        if (tab != null && !tab.isHome && tab.url.isNotBlank()) {
            card.isVisible = true
            findViewById<TextView>(R.id.search_current_title).text = tab.title.ifBlank { displayUrl(tab.url) }
            findViewById<TextView>(R.id.search_current_url).text = tab.url
            findViewById<ImageView>(R.id.search_current_icon).setImageBitmap(Favicons.iconOrLetter(this, tab.url, tab.title, dp(24)))
        } else card.isVisible = false
        searchInput.setText(prefill ?: "")
        searchOverlay.alpha = 0f
        searchOverlay.isVisible = true
        searchOverlay.animate().alpha(1f).setDuration(120).start()
        searchInput.requestFocus()
        searchInput.selectAll()
        showKeyboard(searchInput)
        updateSuggestions(if (prefill != null) "" else searchInput.text.toString())
    }

    private fun closeSearch() {
        hideKeyboard(searchInput)
        searchOverlay.isVisible = false
        suggestToken++
    }

    private fun go(raw: String) {
        val url = if (isPrivate) secureUrl(raw) else raw
        closeSearch()
        val tab = currentTab ?: newTab(null)
        loadUrl(tab, url)
        tab.webView.requestFocus()
    }

    private fun updateSuggestions(raw: String) {
        val token = ++suggestToken
        val q = raw.trim()
        val tabUrl = currentTab?.url
        // when the field still contains the current URL, show recent history instead
        val query = if (q == tabUrl) "" else q
        io.execute {
            val local = if (query.isEmpty()) db.history("", 12).map { Suggestion.Page(it, false) }
            else {
                val marks = db.bookmarks(query).take(3).map { Suggestion.Page(it, true) }
                val hist = db.history(query, 30).sortedByDescending { it.visits }.map { Suggestion.Page(it, false) }
                (marks + hist).distinctBy { (it as Suggestion.Page).site.url }.take(5)
            }
            val head = ArrayList<Suggestion>()
            if (query.isNotEmpty()) {
                val resolved = Prefs.resolveInput(this, query)
                if (resolved != Prefs.searchUrl(this, query)) head += Suggestion.Go(resolved)
                head += Suggestion.Search(query)
            }
            main.post {
                if (token != suggestToken) return@post
                suggestions.clear(); suggestions += head; suggestions += local
                suggestAdapter.notifyDataSetChanged()
            }
            if (query.isNotEmpty() && Prefs.searchSuggestions(this) && !isPrivate) {
                Thread.sleep(120)
                if (token != suggestToken) return@execute
                val remote = fetchSuggestions(query).filter { !it.equals(query, true) }.take(6)
                main.post {
                    if (token != suggestToken) return@post
                    suggestions.clear()
                    suggestions += head
                    suggestions += local.take(3)
                    suggestions += remote.map { Suggestion.Search(it) }
                    suggestions += local.drop(3)
                    suggestAdapter.notifyDataSetChanged()
                }
            }
        }
    }

    private fun fetchSuggestions(q: String): List<String> = try {
        val e = Uri.encode(q)
        val url = when (Prefs.searchEngine(this)) {
            "duckduckgo" -> "https://duckduckgo.com/ac/?q=$e&type=list"
            "bing" -> "https://api.bing.com/osjson.aspx?query=$e"
            "brave" -> "https://search.brave.com/api/suggest?q=$e"
            else -> "https://suggestqueries.google.com/complete/search?client=firefox&hl=ja&q=$e"
        }
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 3000; c.readTimeout = 3000
        val txt = c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        val arr = JSONArray(txt).getJSONArray(1)
        (0 until arr.length()).map { arr.getString(it) }
    } catch (e: Exception) { emptyList() }

    private fun showKeyboard(v: View) {
        v.post { getSystemService(InputMethodManager::class.java).showSoftInput(v, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun hideKeyboard(v: View) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)
    }

    // =====================================================================================
    // Tab switcher
    // =====================================================================================

    private val tabsAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_tab_card, parent, false)) {}
        override fun getItemCount() = tabs.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val t = tabs[position]
            val v = h.itemView as MaterialCardView
            v.strokeWidth = if (position == current) dp(3) else 0
            v.findViewById<TextView>(R.id.tab_title).text =
                if (t.isHome) getString(R.string.new_tab) else t.title.ifBlank { displayUrl(t.url) }
            val icon = v.findViewById<ImageView>(R.id.tab_icon)
            if (t.isHome) icon.setImageResource(R.drawable.ic_prism_logo)
            else icon.setImageBitmap(t.icon ?: Favicons.iconOrLetter(this@MainActivity, t.url, t.title, dp(16)))
            val thumb = v.findViewById<ImageView>(R.id.tab_thumb)
            if (t.thumb != null) thumb.setImageBitmap(t.thumb) else thumb.setImageDrawable(null)
            v.findViewById<View>(R.id.tab_audio).isVisible = MediaHub.isPlayingIn(t.webView)
            v.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) { selectTab(p); closeTabSwitcher() }
            }
            v.findViewById<View>(R.id.tab_close).setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) closeTab(p)
            }
        }
    }

    private fun setupTabSwitcher() {
        tabsGrid.layoutManager = GridLayoutManager(this, if (resources.configuration.screenWidthDp > 600) 3 else 2)
        tabsGrid.adapter = tabsAdapter
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val a = from.bindingAdapterPosition; val b = to.bindingAdapterPosition
                val cur = currentTab
                Collections.swap(tabs, a, b)
                current = tabs.indexOf(cur)
                tabsAdapter.notifyItemMoved(a, b)
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                closeTab(vh.bindingAdapterPosition)
            }
            override fun onChildDraw(c: Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder, dX: Float, dY: Float, state: Int, active: Boolean) {
                if (state == ItemTouchHelper.ACTION_STATE_SWIPE) vh.itemView.alpha = 1f - abs(dX) / vh.itemView.width
                super.onChildDraw(c, rv, vh, dX, dY, state, active)
            }
            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh); vh.itemView.alpha = 1f
            }
        }).attachToRecyclerView(tabsGrid)
        findViewById<View>(R.id.tabs_new).setOnClickListener {
            closeTabSwitcher()
            newTab(null)
            if (currentTab?.isHome == true) openSearch(null)
        }
        findViewById<View>(R.id.tabs_close_all).setOnClickListener {
            lastClosed?.second?.let { destroyWebView(it.webView) }; lastClosed = null
            tabs.toList().forEach { destroyWebView(it.webView) }
            tabs.clear(); current = -1
            newTab(null)
            closeTabSwitcher()
        }
    }

    private fun openTabSwitcher() {
        currentTab?.let { captureThumb(it) }
        tabsAdapter.notifyDataSetChanged()
        updateTabCount()
        tabSwitcher.alpha = 0f
        tabSwitcher.scaleX = 1.04f; tabSwitcher.scaleY = 1.04f
        tabSwitcher.isVisible = true
        tabSwitcher.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start()
        tabsGrid.scrollToPosition(current.coerceAtLeast(0))
    }

    private fun closeTabSwitcher() {
        tabSwitcher.animate().alpha(0f).setDuration(120).withEndAction { tabSwitcher.isVisible = false }.start()
    }

    // =====================================================================================
    // Start page
    // =====================================================================================

    private class Shortcut(val label: String, val icon: Bitmap?, val onClick: () -> Unit, val onLong: (() -> Unit)? = null)

    private inner class ShortcutAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var items: List<Shortcut> = emptyList()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_shortcut, parent, false)) {}
        override fun getItemCount() = items.size
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val s = items[position]
            h.itemView.findViewById<ImageView>(R.id.shortcut_icon).setImageBitmap(s.icon)
            h.itemView.findViewById<TextView>(R.id.shortcut_label).text = s.label
            h.itemView.setOnClickListener { s.onClick() }
            h.itemView.setOnLongClickListener { s.onLong?.invoke(); s.onLong != null }
        }
    }

    private val appsAdapter = ShortcutAdapter()
    private val favsAdapter = ShortcutAdapter()
    private val topAdapter = ShortcutAdapter()

    private fun setupHome() {
        homeView.findViewById<View>(R.id.home_search).setOnClickListener { openSearch(null) }
        val cols = if (resources.configuration.screenWidthDp > 600) 6 else 4
        for ((id, ad) in listOf(R.id.home_apps to appsAdapter, R.id.home_favs to favsAdapter, R.id.home_top to topAdapter)) {
            homeView.findViewById<RecyclerView>(id).apply { layoutManager = GridLayoutManager(this@MainActivity, cols); adapter = ad }
        }
    }

    private fun refreshHome() {
        val size = dp(32)
        val apps = if (isPrivate) emptyList() else WebAppStore.all(this)
        appsAdapter.items = apps.map { app ->
            Shortcut(app.name, WebAppStore.loadIcon(this, app.id), { startActivity(WebAppStore.launchIntent(this, app.id)) })
        }
        val marks = db.bookmarks().take(8)
        favsAdapter.items = marks.map { s ->
            Shortcut(s.title.ifBlank { displayUrl(s.url) }, Favicons.iconOrLetter(this, s.url, s.title, size), { openFromHome(s.url) }) {
                ActionSheet(this, s.url)
                    .add(R.drawable.ic_open_new, R.string.open_in_new_tab) { newTab(s.url) }
                    .add(R.drawable.ic_delete, R.string.remove_bookmark) { db.removeBookmark(s.url); refreshHome() }
                    .show()
            }
        }
        val markHosts = marks.mapNotNull { Uri.parse(it.url).host }.toSet()
        val top = if (isPrivate) emptyList() else db.topSites(12).filter { Uri.parse(it.url).host !in markHosts }.take(8)
        topAdapter.items = top.map { s ->
            Shortcut(s.title.ifBlank { displayUrl(s.url) }.take(20), Favicons.iconOrLetter(this, s.url, s.title, size), { openFromHome(s.url) }) {
                ActionSheet(this, s.url)
                    .add(R.drawable.ic_open_new, R.string.open_in_new_tab) { newTab(s.url) }
                    .add(R.drawable.ic_delete, R.string.remove_from_history) { Uri.parse(s.url).host?.let { db.deleteHost(it) }; refreshHome() }
                    .show()
            }
        }
        for ((title, list, ad) in listOf(
            Triple(R.id.home_apps_title, R.id.home_apps, appsAdapter),
            Triple(R.id.home_favs_title, R.id.home_favs, favsAdapter),
            Triple(R.id.home_top_title, R.id.home_top, topAdapter))) {
            homeView.findViewById<View>(title).isVisible = ad.items.isNotEmpty()
            homeView.findViewById<View>(list).isVisible = ad.items.isNotEmpty()
            ad.notifyDataSetChanged()
        }
    }

    private fun openFromHome(url: String) {
        val tab = currentTab ?: return
        loadUrl(tab, url)
    }

    // =====================================================================================
    // Menu
    // =====================================================================================

    private class Tile(val icon: Int, val label: String, val active: Boolean = false, val action: () -> Unit)

    private fun showMenu() {
        val tab = currentTab ?: return
        val wv = tab.webView
        val onPage = !tab.isHome && tab.url.startsWith("http")
        val dialog = BottomSheetDialog(this)
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_menu, null)

        // header
        val title = v.findViewById<TextView>(R.id.menu_site_title)
        val host = v.findViewById<TextView>(R.id.menu_site_host)
        val icon = v.findViewById<ImageView>(R.id.menu_site_icon)
        val star = v.findViewById<ImageButton>(R.id.menu_bookmark)
        if (onPage) {
            title.text = tab.title.ifBlank { displayUrl(tab.url) }
            host.text = displayUrl(tab.url)
            icon.setImageBitmap(tab.icon ?: Favicons.iconOrLetter(this, tab.url, tab.title, dp(28)))
            fun updateStar() = star.setImageResource(if (db.isBookmarked(tab.url)) R.drawable.ic_star else R.drawable.ic_star_border)
            updateStar()
            star.setOnClickListener {
                if (db.isBookmarked(tab.url)) { db.removeBookmark(tab.url); toast(R.string.bookmark_removed) }
                else { db.addBookmark(tab.url, tab.title); toast(R.string.bookmark_added) }
                updateStar()
            }
        } else {
            title.text = getString(R.string.app_name)
            host.text = getString(R.string.start_page)
            icon.setImageResource(R.drawable.ic_prism_logo)
            star.isVisible = false
        }

        // navigation row
        val nav = v.findViewById<LinearLayout>(R.id.menu_nav_row)
        fun navButton(res: Int, desc: Int, enabled: Boolean, action: () -> Unit) {
            val b = ImageButton(this)
            b.setImageResource(res)
            b.contentDescription = getString(desc)
            b.setBackgroundResource(android.R.color.transparent)
            b.foreground = getDrawable(android.R.drawable.list_selector_background)
            b.isEnabled = enabled
            b.alpha = if (enabled) 1f else 0.35f
            b.imageTintList = android.content.res.ColorStateList.valueOf(
                com.google.android.material.color.MaterialColors.getColor(b, com.google.android.material.R.attr.colorOnSurface))
            b.setOnClickListener { dialog.dismiss(); action() }
            nav.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        navButton(R.drawable.ic_arrow_back, R.string.back, wv.canGoBack() || tab.fromHome) { onBack() }
        navButton(R.drawable.ic_arrow_forward, R.string.forward, wv.canGoForward()) { wv.goForward() }
        navButton(R.drawable.ic_refresh, R.string.reload, onPage) { wv.reload() }
        navButton(R.drawable.ic_share, R.string.share, onPage) { shareCurrent() }

        // feature tiles
        val pageHost = Uri.parse(tab.url).host
        val adOn = AdBlocker.enabled && !AdBlocker.isAllowed(pageHost)
        val blocked = AdBlocker.blockedCount(wv)
        if (isPrivate) { showPrivateTiles(v, dialog, tab, wv, onPage); return }
        val tiles = mutableListOf(
            Tile(R.drawable.ic_add, getString(R.string.new_tab)) { newTab(null); openSearch(null) },
            Tile(R.drawable.ic_incognito, getString(R.string.private_tab)) { openPrivate(null) },
            Tile(R.drawable.ic_pip, getString(R.string.pip_short)) { enterPip() },
            Tile(R.drawable.ic_install, getString(R.string.install_short)) {
                if (onPage) WebAppInstaller.start(this, wv) else toast(R.string.install_not_possible)
            },
            Tile(R.drawable.ic_shield, if (adOn && onPage) getString(R.string.adblock_tile_on, blocked) else getString(R.string.adblock), adOn) {
                if (onPage) toggleAdblockForSite(wv) else startActivity(Intent(this, SettingsActivity::class.java))
            },
            Tile(R.drawable.ic_desktop, getString(R.string.desktop_site), WebViewSetup.isDesktop(wv)) {
                WebViewSetup.setDesktopMode(wv, !WebViewSetup.isDesktop(wv)); if (onPage) wv.reload()
            },
            Tile(R.drawable.ic_search, getString(R.string.find_in_page)) { if (onPage) showFind() },
            Tile(R.drawable.ic_bookmark, getString(R.string.bookmarks)) { openLibrary(LibraryActivity.PAGE_BOOKMARKS) },
            Tile(R.drawable.ic_history, getString(R.string.history)) { openLibrary(LibraryActivity.PAGE_HISTORY) },
            Tile(R.drawable.ic_download, getString(R.string.downloads)) {
                try { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) } catch (_: Exception) {}
            },
            Tile(R.drawable.ic_apps, getString(R.string.webapps)) { openLibrary(LibraryActivity.PAGE_APPS) },
            Tile(R.drawable.ic_settings, getString(R.string.settings)) { startActivity(Intent(this, SettingsActivity::class.java)) },
            Tile(R.drawable.ic_power, getString(R.string.quit)) {
                MediaHub.command("pause")
                MediaPlaybackService.stop(this)
                saveTabs()
                finishAndRemoveTask()
            },
        )
        fillTiles(v, dialog, tiles)
    }

    private fun fillTiles(v: View, dialog: BottomSheetDialog, tiles: List<Tile>) {
        val grid = v.findViewById<GridLayout>(R.id.menu_grid)
        for (t in tiles) {
            val tv = LayoutInflater.from(this).inflate(R.layout.item_menu_tile, grid, false)
            tv.findViewById<ImageView>(R.id.tile_icon).setImageResource(t.icon)
            tv.findViewById<TextView>(R.id.tile_label).text = t.label
            tv.findViewById<View>(R.id.tile_bg).setBackgroundResource(if (t.active) R.drawable.bg_round_tile_active else R.drawable.bg_round_tile)
            tv.setOnClickListener { dialog.dismiss(); t.action() }
            grid.addView(tv, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0 })
        }
        dialog.setContentView(v)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private fun showPrivateTiles(v: View, dialog: BottomSheetDialog, tab: Tab, wv: WebView, onPage: Boolean) {
        val blocked = AdBlocker.blockedCount(wv)
        val adOn = AdBlocker.activeFor(wv)
        val tiles = listOf(
            Tile(R.drawable.ic_add, getString(R.string.new_private_tab)) { newTab(null); openSearch(null) },
            Tile(R.drawable.ic_pip, getString(R.string.pip_short)) { enterPip() },
            Tile(R.drawable.ic_shield, if (adOn && onPage) getString(R.string.adblock_tile_strong, blocked) else getString(R.string.adblock_strong), adOn) {
                if (onPage) toggleAdblockForSite(wv)
            },
            Tile(R.drawable.ic_desktop, getString(R.string.desktop_site), WebViewSetup.isDesktop(wv)) {
                WebViewSetup.setDesktopMode(wv, !WebViewSetup.isDesktop(wv)); if (onPage) wv.reload()
            },
            Tile(R.drawable.ic_code, getString(R.string.javascript), wv.settings.javaScriptEnabled) {
                val on = !wv.settings.javaScriptEnabled
                tabs.forEach { it.webView.settings.javaScriptEnabled = on }
                toast(if (on) R.string.js_on else R.string.js_off)
                if (onPage) wv.reload()
            },
            Tile(R.drawable.ic_search, getString(R.string.find_in_page)) { if (onPage) showFind() },
            Tile(R.drawable.ic_download, getString(R.string.downloads)) {
                try { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) } catch (_: Exception) {}
            },
            Tile(R.drawable.ic_cloud_small, getString(R.string.normal_mode)) {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            Tile(R.drawable.ic_fire, getString(R.string.private_close_all), true) { exitPrivate() },
        )
        fillTiles(v, dialog, tiles)
    }

    private fun openPrivate(url: String?) {
        if (!PrivateMode.supported()) { toast(R.string.private_unsupported); return }
        val i = Intent(this, PrivateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (url != null) i.action = Intent.ACTION_VIEW
        if (url != null) i.data = Uri.parse(url)
        startActivity(i)
    }

    // ---------------- Private mode: HTTPS-only & tracking parameter removal ----------------
    private val httpAllowed = HashSet<String>()
    private val upgraded = HashSet<String>()

    private fun secureUrl(url: String): String {
        var u = UrlCleaner.clean(url)
        val p = Uri.parse(u)
        if (p.scheme == "http" && Prefs.privateHttpsOnly(this) && p.host != null && p.host !in httpAllowed) {
            upgraded += p.host!!
            u = "https" + u.removePrefix("http")
        }
        return u
    }

    override fun shouldOverride(view: WebView, url: Uri, isMainFrame: Boolean, hasGesture: Boolean): Boolean {
        if (!isPrivate || !isMainFrame) return false
        val s = url.toString()
        val secured = secureUrl(s)
        if (secured != s) { view.loadUrl(secured); return true }
        return false
    }

    override fun onMainFrameError(view: WebView, url: Uri, errorCode: Int) {
        if (!isPrivate || url.scheme != "https") return
        val host = url.host ?: return
        if (host !in upgraded || host in httpAllowed) return
        Snackbar.make(root, getString(R.string.https_failed, host), Snackbar.LENGTH_INDEFINITE)
            .setAnchorView(addressBar)
            .setAction(R.string.open_http) {
                httpAllowed += host
                view.loadUrl("http" + url.toString().removePrefix("https"))
            }.show()
    }

    private fun openLibrary(page: Int) {
        startActivity(Intent(this, LibraryActivity::class.java).putExtra(LibraryActivity.EXTRA_PAGE, page))
    }

    private fun shareCurrent() {
        val t = currentTab ?: return
        if (t.isHome) return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, t.url).putExtra(Intent.EXTRA_SUBJECT, t.title), null))
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    // =====================================================================================
    // Find in page
    // =====================================================================================

    private fun setupFindBar() {
        findInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString() ?: ""
                if (q.isEmpty()) { currentWebView?.clearMatches(); findCount.text = "" }
                else currentWebView?.findAllAsync(q)
            }
        })
        findInput.setOnEditorActionListener { _, _, _ -> currentWebView?.findNext(true); true }
        findViewById<View>(R.id.find_prev).setOnClickListener { currentWebView?.findNext(false) }
        findViewById<View>(R.id.find_next).setOnClickListener { currentWebView?.findNext(true) }
        findViewById<View>(R.id.find_close).setOnClickListener { hideFind() }
    }

    private fun showFind() {
        findBar.isVisible = true
        findInput.setText("")
        findCount.text = ""
        findInput.requestFocus()
        showKeyboard(findInput)
    }

    private fun hideFind() {
        currentWebView?.clearMatches()
        hideKeyboard(findInput)
        findBar.isVisible = false
    }

    // =====================================================================================
    // Long press on links / images
    // =====================================================================================

    private fun onWebLongPress(wv: WebView): Boolean {
        val r = wv.hitTestResult
        when (r.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> { showLinkMenu(r.extra ?: return false, null); return true }
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                val img = r.extra
                val h = Handler(Looper.getMainLooper()) { m ->
                    showLinkMenu(m.data.getString("url") ?: img ?: "", img); true
                }
                wv.requestFocusNodeHref(h.obtainMessage())
                return true
            }
            WebView.HitTestResult.IMAGE_TYPE -> { showLinkMenu(null, r.extra ?: return false); return true }
        }
        return false
    }

    private fun showLinkMenu(link: String?, image: String?) {
        val sheet = ActionSheet(this, link ?: image)
        val parent = currentTab
        if (!link.isNullOrBlank() && !link.startsWith("javascript:")) {
            sheet.add(R.drawable.ic_open_new, if (isPrivate) R.string.open_in_new_private_tab else R.string.open_in_new_tab) { newTab(link, parent = parent) }
            if (!isPrivate) sheet.add(R.drawable.ic_incognito, R.string.open_in_private) { openPrivate(link) }
            sheet.add(R.drawable.ic_tab_bg, R.string.open_in_background) {
                val t = newTab(link, select = false, parent = parent)
                t.url = link
                Snackbar.make(root, R.string.opened_in_background, Snackbar.LENGTH_LONG)
                    .setAnchorView(addressBar)
                    .setAction(R.string.switch_to) { val i = tabs.indexOf(t); if (i >= 0) selectTab(i) }.show()
            }
            sheet.add(R.drawable.ic_copy, R.string.copy_link) { copyText(link) }
            sheet.add(R.drawable.ic_share, R.string.share_link) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null))
            }
        }
        if (!image.isNullOrBlank() && !image.startsWith("data:")) {
            sheet.add(R.drawable.ic_image, R.string.open_image) { newTab(image, parent = parent) }
            sheet.add(R.drawable.ic_download, R.string.save_image) { onDownload(image, currentWebView?.settings?.userAgentString, null, null) }
            sheet.add(R.drawable.ic_copy, R.string.copy_image_url) { copyText(image) }
        }
        sheet.show()
    }

    // =====================================================================================
    // Back handling
    // =====================================================================================

    private fun closeOverlays(): Boolean {
        if (searchOverlay.isVisible) { closeSearch(); return true }
        if (tabSwitcher.isVisible) { closeTabSwitcher(); return true }
        if (findBar.isVisible) { hideFind(); return true }
        return false
    }

    override fun onBack(): Boolean {
        if (closeOverlays()) return true
        val tab = currentTab ?: return false
        if (!tab.isHome && tab.webView.canGoBack()) { tab.webView.goBack(); return true }
        if (!tab.isHome && tab.fromHome) {
            tab.isHome = true; tab.fromHome = false; tab.title = ""
            tab.webView.loadUrl("about:blank")
            tab.webView.clearHistory()
            showHome(true); updateAddressBar()
            return true
        }
        tab.parent?.let { p ->
            val pi = tabs.indexOf(p)
            if (pi >= 0) { closeTab(current, undoable = false); selectTab(tabs.indexOf(p)); return true }
        }
        moveTaskToBack(true)
        return true
    }

    // =====================================================================================
    // WebHost
    // =====================================================================================

    override fun isOwnWebView(view: WebView) = tabOf(view) != null
    override fun allWebViews() = tabs.map { it.webView }
    override fun ownerIntent() = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    override fun ownerLabel() = getString(R.string.app_name)

    override fun setChromeVisible(visible: Boolean) {
        addressBar.isVisible = visible
        if (!visible) { findBar.isVisible = false; searchOverlay.isVisible = false; tabSwitcher.isVisible = false }
        ViewCompat.requestApplyInsets(root)
    }

    override fun onTitle(view: WebView, title: String?) {
        val t = tabOf(view) ?: return
        if (t.isHome) return
        t.title = title ?: ""
        val u = view.url
        if (!isPrivate && u != null && !title.isNullOrBlank()) io.execute { db.updateTitle(u, title) }
    }

    override fun onIcon(view: WebView, icon: Bitmap?) {
        val t = tabOf(view) ?: return
        t.icon = icon
        Favicons.save(this, view.url, icon)
    }

    override fun onProgress(view: WebView, progress: Int) {
        val t = tabOf(view) ?: return
        t.loading = progress < 100
        if (view !== currentWebView) return
        if (progress < 100 && !t.isHome) {
            this.progress.isVisible = true
            this.progress.setProgressCompat(progress, true)
        } else {
            this.progress.visibility = View.INVISIBLE
            swipe.isRefreshing = false
        }
        btnReload.setImageResource(if (t.loading) R.drawable.ic_close else R.drawable.ic_refresh)
        updateAdBadge()
    }

    override fun onUrlChanged(view: WebView, url: String?) {
        val t = tabOf(view) ?: return
        if (t.isHome || url == null || url == "about:blank") return
        t.url = url
        if (view === currentWebView) updateAddressBar()
    }

    override fun onPageStarted(view: WebView, url: String?) {
        if (MediaHub.activeWebView === view && !MediaHub.state.playing) MediaHub.release(view)
        tabOf(view)?.let { it.loading = true; it.icon = Favicons.get(this, url ?: "") }
    }

    override fun onPageFinished(view: WebView, url: String?) {
        val t = tabOf(view) ?: return
        t.loading = false
        if (view === currentWebView) { swipe.isRefreshing = false; updateAddressBar() }
        if (!isPrivate && url != null && url.startsWith("http") && !t.isHome) {
            val title = view.title
            io.execute { db.recordVisit(url, title) }
        }
    }

    override fun onCreateWindow(view: WebView, resultMsg: Message, userGesture: Boolean): Boolean {
        if (!userGesture) return false // block pop-ups
        val tab = newTab("about:blank", parent = tabOf(view))
        tab.pendingUrl = null
        (resultMsg.obj as WebView.WebViewTransport).webView = tab.webView
        resultMsg.sendToTarget()
        return true
    }

    override fun onCloseWindow(view: WebView) {
        val i = tabs.indexOfFirst { it.webView === view }
        if (i >= 0) closeTab(i, undoable = false)
    }

    override fun onRendererGone(view: WebView) {
        val i = tabs.indexOfFirst { it.webView === view }
        if (i < 0) return
        val t = tabs[i]
        (view.parent as? ViewGroup)?.removeView(view)
        try { view.destroy() } catch (_: Exception) {}
        t.webView = createWebView()
        t.pendingUrl = t.url.takeIf { !t.isHome }
        if (i == current) selectTab(i)
    }

    override fun onStop() {
        saveTabs()
        super.onStop()
    }

    override fun onDestroy() {
        lastClosed?.second?.let { destroyWebView(it.webView) }
        tabs.forEach { destroyWebView(it.webView) }
        tabs.clear()
        io.shutdown()
        super.onDestroy()
    }
}
