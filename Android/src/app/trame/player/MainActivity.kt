package app.trame.player

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.util.concurrent.Executors

class MainActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(InterfaceLanguage.context(base))

    private val db by lazy { Library.open(this) }
    private val posters = Posters()
    private val posterRecovery = Executors.newSingleThreadExecutor()
    private var recovering: java.util.concurrent.Future<*>? = null
    private val preferences by lazy { getSharedPreferences("display", MODE_PRIVATE) }
    private var loadPosters = true
    private val reads = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val delayed = Runnable { refresh() }
    private lateinit var films: FilmAdapter
    private lateinit var search: EditText
    private lateinit var resultCount: TextView
    private lateinit var loadingSignal: LoadingSignal
    private lateinit var contentLoader: LoadingSignal
    private val showLoader = Runnable {
        if (available) contentLoader.visibility = View.VISIBLE
    }
    private var setupServer: RemoteSetupServer? = null
    private lateinit var settingsButton: ImageButton
    private lateinit var clearSearch: Button
    private lateinit var quickFilterScroll: HorizontalScrollView
    private lateinit var quickFilterRow: LinearLayout
    private lateinit var playlist: Button
    private lateinit var sync: ImageButton
    private lateinit var groupButton: Button
    private lateinit var clearHistory: Button
    private lateinit var categoryRow: LinearLayout
    private lateinit var selector: LinearLayout
    private lateinit var heading: TextView
    private lateinit var home: FeaturePage
    private lateinit var list: ListView
    private lateinit var navigation: NavigationBar
    private lateinit var categories: List<Button>
    private var page = Page.HOME
    private var category = Category.ALL
    private var sourceId: Long? = null
    private var group = ""
    private var sources = emptyList<Source>()
    private val selected get() = sources.find { it.id == sourceId }
    private var typing = false
    private var landscape = false
    private var busy = false
    private var syncing: Long? = null
    private var backCallback: OnBackInvokedCallback? = null
    private var generation = 0
    private var fadeInList = false
    private val quickFilterCache = java.util.concurrent.ConcurrentHashMap<String, List<QuickFilter>>()
    private val available get() = !isFinishing && !isDestroyed

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = Page.entries.find { it.name == state?.getString("destination") } ?: Page.HOME
        category = Category.entries.find { it.code == state?.getInt("category") } ?: Category.ALL
        sourceId = state?.getLong("source")?.takeIf { it > 0 }
        group = state?.getString("group").orEmpty()

        loadPosters = preferences.getBoolean("loadPosters", true)
        val root = column().apply {
            fitsSystemWindows = true
            isFocusableInTouchMode = true
            setBackgroundColor(ink)
        }
        val header = row().apply { setPadding(dp(16), dp(10), dp(16), dp(6)) }
        val brandMark = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(panel)
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1).coerceAtLeast(1), 0x26FFFFFF)
            }
            clipToOutline = true
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.trame)
                scaleType = ImageView.ScaleType.CENTER_CROP
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(-1, -1))
        }
        header.addView(brandMark, dp(34), dp(34))
        header.addView(label("Trame", 22f, paper, bold = true).apply {
            letterSpacing = -0.04f
            setPadding(dp(10), 0, 0, 0)
        }, weight())
        settingsButton = ImageButton(this).apply {
            setImageResource(R.drawable.ic_settings)
            contentDescription = tr("Paramètres")
            tooltipText = tr("Paramètres")
            imageTintList = ColorStateList.valueOf(0xE6F6F3F0.toInt())
            scaleType = ImageView.ScaleType.CENTER
            background = InsetDrawable(
                RippleDrawable(
                    ColorStateList.valueOf(0x30FFFFFF),
                    GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(0xF020222A.toInt(), 0xF514151A.toInt())
                    ).apply {
                        cornerRadius = dp(21).toFloat()
                        setStroke(dp(1).coerceAtLeast(1), 0x28FFFFFF)
                    },
                    null
                ),
                dp(3)
            )
            tvFocusRing(24, 1.08f)
            tactilePress()
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                settingsMenu()
            }
        }
        header.addView(settingsButton, dp(48), dp(48))
        root.addView(header)
        loadingSignal = LoadingSignal(this, tr("Import en cours…")).apply {
            pad(16, 6)
            visibility = View.GONE
        }
        root.addView(loadingSignal)
        val body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        home = FeaturePage(
            this,
            ::open,
            { item -> mutate { db.toggle(item.url) } },
            ::bindPoster,
            posters::cancel,
            onAddSource = { if (isTv()) showPhoneSetup() else settingsMenu() }
        ) { path ->
            sourceId = null
            category = Category.ALL
            group = path
            navigate(Page.LIBRARY)
        }
        body.addView(home)
        list = ListView(this).apply {
            divider = null
            selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            itemsCanFocus = true
            isVerticalScrollBarEnabled = false
        }
        list.addHeaderView(browserHeader(state?.getString("search").orEmpty()), null, false)
        films = FilmAdapter()
        list.adapter = films
        list.setRecyclerListener { view -> (view as? FilmRow)?.let { posters.cancel(it.poster) } }
        body.addView(list)
        contentLoader = LoadingSignal(this, tr("Chargement…")).apply {
            pillSurface(panel, 0x34ffffff, 18)
            pad(Spacing.XL, Spacing.MD)
            elevation = dp(8).toFloat()
            visibility = View.GONE
        }
        body.addView(contentLoader, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        navigation = NavigationBar(
            this,
            onSelect = ::navigate,
            onSelectCategory = { item ->
                category = item
                group = ""
                showPage()
                list.setSelection(0)
                refresh()
            },
            onExitCategory = { navigate(Page.HOME) }
        )
        val nav = row().apply {
            setPadding(dp(16), dp(6), dp(16), dp(14))
            clipToPadding = false
            clipChildren = false
        }
        val holder = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(navigation, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
        nav.addView(holder, weight())
        body.addView(nav, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        home.clipToPadding = false
        list.clipToPadding = false
        val collapseThreshold = dp(28)
        val expandThreshold = dp(20)
        var homeScrollAccum = 0
        home.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            if (page != Page.HOME) return@setOnScrollChangeListener
            if (scrollY <= dp(8)) {
                homeScrollAccum = 0
                navigation.setCollapsed(false)
                return@setOnScrollChangeListener
            }
            val dy = scrollY - oldScrollY
            if (dy == 0) return@setOnScrollChangeListener
            if ((dy > 0 && homeScrollAccum < 0) || (dy < 0 && homeScrollAccum > 0)) {
                homeScrollAccum = 0
            }
            homeScrollAccum += dy
            if (homeScrollAccum > collapseThreshold && scrollY > dp(32)) {
                homeScrollAccum = 0
                navigation.setCollapsed(true)
            } else if (homeScrollAccum < -expandThreshold) {
                homeScrollAccum = 0
                navigation.setCollapsed(false)
            }
        }
        var listScrollState = AbsListView.OnScrollListener.SCROLL_STATE_IDLE
        var listScrollAccum = 0
        var lastFirstItem = 0
        var lastFirstTop = 0
        var lastFirstHeight = 0
        var listTracking = false
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, scrollState: Int) {
                val wasIdle = listScrollState == AbsListView.OnScrollListener.SCROLL_STATE_IDLE
                listScrollState = scrollState
                if (scrollState == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                    listScrollAccum = 0
                    listTracking = false
                } else if (wasIdle) {
                    val child = view.getChildAt(0)
                    lastFirstItem = view.firstVisiblePosition
                    lastFirstTop = child?.top ?: 0
                    lastFirstHeight = child?.height ?: 0
                    listScrollAccum = 0
                    listTracking = child != null
                }
            }
            override fun onScroll(
                view: AbsListView,
                firstVisibleItem: Int,
                visibleItemCount: Int,
                totalItemCount: Int
            ) {
                if (page == Page.HOME || visibleItemCount == 0) return
                val child = view.getChildAt(0) ?: return
                val top = child.top
                val height = child.height
                if (firstVisibleItem == 0 && top >= view.paddingTop - dp(8)) {
                    listScrollAccum = 0
                    lastFirstItem = 0
                    lastFirstTop = top
                    lastFirstHeight = height
                    listTracking = true
                    navigation.setCollapsed(false)
                    return
                }
                if (listScrollState == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                    listTracking = false
                    return
                }
                if (!listTracking) {
                    lastFirstItem = firstVisibleItem
                    lastFirstTop = top
                    lastFirstHeight = height
                    listTracking = true
                    return
                }
                val dy = when {
                    firstVisibleItem == lastFirstItem -> lastFirstTop - top
                    firstVisibleItem == lastFirstItem + 1 -> (lastFirstHeight + lastFirstTop) - top
                    firstVisibleItem == lastFirstItem - 1 -> lastFirstTop - (height + top)
                    firstVisibleItem > lastFirstItem -> collapseThreshold + 1
                    else -> -(expandThreshold + 1)
                }
                lastFirstItem = firstVisibleItem
                lastFirstTop = top
                lastFirstHeight = height
                if (dy == 0) return
                if ((dy > 0 && listScrollAccum < 0) || (dy < 0 && listScrollAccum > 0)) {
                    listScrollAccum = 0
                }
                listScrollAccum += dy
                if (listScrollAccum > collapseThreshold && view.canScrollVertically(-1)) {
                    listScrollAccum = 0
                    navigation.setCollapsed(true)
                } else if (listScrollAccum < -expandThreshold) {
                    listScrollAccum = 0
                    navigation.setCollapsed(false)
                }
            }
        })
        fun updateScrollInsets() {
            val bottom = if (nav.visibility == View.VISIBLE) nav.height else 0
            if (home.paddingBottom != bottom) home.setPadding(0, 0, 0, bottom)
            if (list.paddingBottom != bottom) list.setPadding(0, 0, 0, bottom)
        }
        nav.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateScrollInsets() }
        val visible = Rect()
        root.viewTreeObserver.addOnGlobalLayoutListener {
            root.getWindowVisibleDisplayFrame(visible)
            val ime = (Build.VERSION.SDK_INT >= 30 && root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true)
                || root.rootView.height - visible.bottom > dp(100)
            val editing = search.hasFocus() && ime
            val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            if (typing != editing || landscape != wide) {
                if (landscape != wide) {
                    (settingsButton.parent as? ViewGroup)?.removeView(settingsButton)
                    val lp = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                        if (wide) marginStart = dp(Spacing.SM)
                    }
                    (if (wide) nav else header).addView(settingsButton, lp)
                }
                typing = editing
                landscape = wide
                header.visibility = if (editing || wide) View.GONE else View.VISIBLE
                nav.visibility = if (editing) View.GONE else View.VISIBLE
                if (!editing) navigation.setCollapsed(false, animate = false)
                updateScrollInsets()
                showPage()
            }
        }
        setContentView(root)
        showPage()
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clearSearch.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                generation++
                handler.removeCallbacks(delayed)
                handler.postDelayed(delayed, 150)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        if (loadPosters) recoverPosterMetadata()
        AppUpdater.checkForUpdates(this, manual = false)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MENU -> {
                    settingsMenu()
                    return true
                }
                KeyEvent.KEYCODE_SEARCH -> {
                    if (page == Page.HOME) navigate(Page.LIBRARY)
                    search.requestFocus()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun recoverPosterMetadata() {
        recovering = posterRecovery.submit {
            val pending = try { db.pendingPosters() } catch (_: Exception) { return@submit }
            for (source in pending) {
                if (Thread.currentThread().isInterrupted || !preferences.getBoolean("loadPosters", true)) break
                try {
                    db.recoverPosters(source)
                    runOnUiThread { if (available && loadPosters) refresh() }
                } catch (_: Exception) {
                    // Keep the saved catalogue; retry on next launch or a manual refresh.
                }
            }
        }
    }

    private fun browserHeader(term: String): View {
        val header = column().apply {
            pad(Spacing.LG, Spacing.MD)
            clipChildren = false
            clipToPadding = false
        }
        heading = label("", 27f, bold = true).apply { markHeading() }
        clearHistory = action(tr("Effacer tout l’historique")) { mutate { db.clearHistory() } }.apply { setTextColor(coral) }
        val titleRow = row().apply {
            addView(heading, weight())
            addView(clearHistory, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(Spacing.SM) })
        }
        header.addView(titleRow)
        selector = row().apply {
            clipChildren = false
        }
        playlist = action(tr("Toutes les sources")) { chooseSource() }.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setCompoundDrawablesWithIntrinsicBounds(0, 0, R.drawable.ic_chevron, 0)
        }
        selector.addView(playlist, weight())
        sync = iconButton(R.drawable.ic_refresh, tr("Actualiser la playlist")) {
            val target = selected
            if (target != null) syncSource(target) else syncAllSources()
        }
        selector.addView(sync, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(Spacing.SM) })
        header.addView(selector, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(Spacing.MD) })
        val searchBar = row().apply {
            pillSurface(0xff1e2026.toInt(), 0x26ffffff, 16)
            tvFocusRing(16, 1.0f)
        }
        val glass = ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            setColorFilter(muted)
            pad(8, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        searchBar.addView(glass, dp(36), dp(48))
        search = EditText(this).apply {
            hint = tr("Rechercher un titre, genre, acteur, 4K…")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            textSize = 15f
            setTextColor(paper)
            setHintTextColor(muted)
            background = null
            pad(4, 0)
            minHeight = dp(48)
            setText(term)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        searchBar.addView(search, weight())
        clearSearch = action("✕") {
            search.setText("")
            search.requestFocus()
        }.apply {
            setTextColor(muted)
            pad(12, 0)
            surface(0x00000000, 16)
            contentDescription = tr("Effacer la recherche")
            visibility = if (term.isEmpty()) View.GONE else View.VISIBLE
        }
        searchBar.addView(clearSearch, LinearLayout.LayoutParams(-2, dp(48)))
        header.addView(searchBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(Spacing.MD) })
        quickFilterRow = row().apply { clipChildren = false }
        quickFilterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(2), 0, dp(2))
            visibility = View.GONE
            addView(quickFilterRow)
        }
        header.addView(quickFilterScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(Spacing.MD) })
        categoryRow = row()
        categories = Category.entries.map { item ->
            action(item.label) {
                if (category != item) {
                    category = item
                    group = ""
                    showPage()
                    refresh()
                }
            }.apply { pad(4, 0); categoryRow.addView(this, weight()) }
        }
        header.addView(categoryRow, header.indexOfChild(searchBar), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(Spacing.MD) })
        groupButton = action(tr("Catégories")) { chooseGroup() }.apply {
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_filter, 0, R.drawable.ic_chevron, 0)
            compoundDrawablePadding = dp(Spacing.SM)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(groupButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(Spacing.MD) })
        val info = row()
        resultCount = label("", 13f, muted).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        info.addView(resultCount)
        info.addView(View(this), weight())
        val posterSwitch = Switch(this).apply {
            text = tr("Affiches")
            textSize = 13f
            contentDescription = tr("Charger les affiches")
            minHeight = dp(48)
            switchPadding = dp(Spacing.SM)
            isChecked = loadPosters
            tvFocusRing(10, 1.02f)
            setOnCheckedChangeListener { _, enabled ->
                loadPosters = enabled
                preferences.edit().putBoolean("loadPosters", enabled).apply()
                if (enabled) recoverPosterMetadata() else {
                    posters.cancelAll()
                    recovering?.cancel(true)
                }
                films.notifyDataSetChanged()
            }
        }
        info.addView(posterSwitch)
        header.addView(info, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(Spacing.SM) })
        return header
    }

    private fun openLibrary(id: Long?) {
        sourceId = id
        category = Category.ALL
        group = ""
        navigate(Page.LIBRARY)
    }

    private fun navigate(destination: Page) {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
        val leavingHome = page == Page.HOME && destination != Page.HOME
        page = destination
        if (search.text.isNotEmpty()) search.setText("")
        handler.removeCallbacks(delayed)
        fadeInList = leavingHome
        list.setSelection(0)
        showPage()
        refresh()
    }

    private fun stepBack() {
        if (page == Page.LIBRARY && group.isNotEmpty()) selectGroup(group.substringBeforeLast(" › ", ""))
        else if (page == Page.LIBRARY && sourceId != null) openLibrary(null) else navigate(Page.HOME)
    }

    @Suppress("DEPRECATION")
    @Deprecated("Legacy Android back navigation")
    override fun onBackPressed() {
        if (page == Page.HOME) super.onBackPressed() else stepBack()
    }

    private fun showPage() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (page != Page.HOME && backCallback == null) {
                backCallback = OnBackInvokedCallback { stepBack() }.also {
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
                }
            } else if (page == Page.HOME) {
                backCallback?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
                backCallback = null
            }
        }
        home.visibility = if (page == Page.HOME) View.VISIBLE else View.GONE
        if (page == Page.HOME) {
            list.animate().cancel()
            list.alpha = 1f
            list.visibility = View.GONE
        } else {
            list.visibility = View.VISIBLE
            if (fadeInList) {
                list.animate().cancel()
                list.alpha = 0f
            } else if (list.alpha < 1f) {
                list.alpha = 1f
            }
        }
        heading.text = if (page == Page.LIBRARY && category != Category.ALL) category.label else page.label
        heading.visibility = if (typing || landscape) View.GONE else View.VISIBLE
        val library = page == Page.LIBRARY
        selector.visibility = if (library && !typing && sources.isNotEmpty()) View.VISIBLE else View.GONE
        groupButton.visibility = if (library && !typing) View.VISIBLE else View.GONE
        if (!library || typing) quickFilterScroll.visibility = View.GONE
        groupButton.text = InterfaceLanguage.path(group).ifEmpty { tr("Catégories") }
        clearHistory.visibility = if (page == Page.RECENT && !typing) View.VISIBLE else View.GONE
        playlist.text = selected?.let { InterfaceLanguage.sourceName(it.name) } ?: tr("Toutes les sources")
        sync.visibility = if (library && (selected?.refreshable == true || (selected == null && sources.any { it.refreshable }))) View.VISIBLE else View.GONE
        sync.isEnabled = !busy
        sync.alpha = if (busy) 0.5f else 1f
        val updating = syncing != null && syncing == sourceId
        if (updating) playlist.text = tr("Actualisation…")
        sync.contentDescription = if (updating) tr("Actualisation en cours") else tr("Actualiser") + " " + playlist.text
        sync.tooltipText = sync.contentDescription
        categoryRow.visibility = View.GONE
        categories.forEachIndexed { i, tab ->
            tab.isSelected = Category.entries[i] == category
            tab.setTextColor(if (tab.isSelected) coral else muted)
            tab.surface(if (tab.isSelected) 0xff372825.toInt() else ink, 5)
            tab.setTypeface(null, if (tab.isSelected) Typeface.BOLD else Typeface.NORMAL)
        }
        if (library) navigation.selectCategory(category) else navigation.select(page)
    }

    private fun chooseSource() {
        val choices = sources
        val options = listOf(tr("Toutes les sources")) + choices.map { InterfaceLanguage.sourceName(it.name) }
        AlertDialog.Builder(this).setTitle(tr("Source")).setSingleChoiceItems(options.toTypedArray(),
            choices.indexOfFirst { it.id == sourceId } + 1) { dialog, i ->
            dialog.dismiss()
            openLibrary(choices.getOrNull(i - 1)?.id)
        }.setNegativeButton(tr("Annuler"), null).show()
    }

    private fun selectGroup(path: String) {
        group = path
        showPage()
        list.setSelection(0)
        refresh()
    }

    private fun chooseGroup() {
        val id = sourceId
        val type = category
        val loading = AlertDialog.Builder(this)
            .setTitle(tr("Catégories"))
            .setView(LoadingSignal(this, tr("Chargement des catégories…")).apply { pad(Spacing.XL, Spacing.LG) })
            .setNegativeButton(tr("Fermer"), null)
            .show()
        reads.execute {
            val index = runCatching { CategoryIndex(db.groups(id, type)) }.getOrNull()
            runOnUiThread {
                if (!available || !loading.isShowing) return@runOnUiThread
                loading.dismiss()
                if (page != Page.LIBRARY || id != sourceId || type != category) return@runOnUiThread
                if (index == null) showError(tr("Impossible de lire les catégories."))
                else showCategoryPicker(index, group, ::selectGroup)
            }
        }
    }

    override fun onResume() { super.onResume(); reloadSources() }

    private fun reloadSources() {
        val previousSource = sourceId
        val previousCategory = category
        val previousGroup = group
        reads.execute {
            val loaded = runCatching { db.sources() }.getOrNull()
            val groupMissing = previousGroup.isNotEmpty() && runCatching {
                db.groups(previousSource, previousCategory).none { it == previousGroup || it.startsWith("$previousGroup › ") }
            }.getOrDefault(false)
            runOnUiThread {
                if (!available) return@runOnUiThread
                if (loaded != null) {
                    if (loaded != sources) quickFilterCache.clear()
                    sources = loaded
                    if (groupMissing && sourceId == previousSource && category == previousCategory && group == previousGroup) group = ""
                    if (sourceId != null && selected == null) { sourceId = null; group = "" }
                }
                showPage()
                refresh()
            }
        }
    }

    override fun onDestroy() {
        generation++
        handler.removeCallbacks(delayed)
        handler.removeCallbacks(showLoader)
        setupServer?.stop()
        setupServer = null
        posters.close()
        posterRecovery.shutdownNow()
        reads.shutdown()
        films.changeCursor(null)
        super.onDestroy()
    }
    override fun onSaveInstanceState(state: Bundle) {
        state.putString("destination", page.name)
        state.putInt("category", category.code)
        state.putLong("source", sourceId ?: 0)
        state.putString("group", group)
        state.putString("search", search.text.toString())
        super.onSaveInstanceState(state)
    }

    private fun open(item: Title) {
        if (item.episodes) chooseEpisode(Uri.parse(item.url), item.name)
        else play(item.url, item.name, item.url, item.xtream, item.source)
    }

    private fun refresh() {
        val token = ++generation
        val section = page
        val term = search.text.toString()
        val library = section == Page.LIBRARY
        val type = if (library) category else Category.ALL
        val id = if (library) sourceId else null
        val genre = if (library) group else ""
        handler.removeCallbacks(showLoader)
        handler.postDelayed(showLoader, 120)
        reads.execute {
            if (section == Page.HOME) {
                val feed = runCatching { db.home() }.getOrNull()
                runOnUiThread {
                    if (available && token == generation) {
                        handler.removeCallbacks(showLoader)
                        contentLoader.visibility = View.GONE
                        home.render(feed)
                    }
                }
                return@execute
            }
            val cursor = try {
                db.list(section, term, id, type, genre).also { c ->
                    try { c.count } catch (e: Exception) { c.close(); throw e }
                }
            } catch (_: Exception) { null }
            val chips = if (library) {
                val cacheKey = "${id ?: -1}:${type.code}:$genre"
                quickFilterCache[cacheKey] ?: runCatching { db.quickFilters(id, type, genre, limit = 10) }
                    .getOrDefault(emptyList())
                    .also { quickFilterCache[cacheKey] = it }
            } else emptyList()
            runOnUiThread {
                if (!available || token != generation) { cursor?.close(); return@runOnUiThread }
                handler.removeCallbacks(showLoader)
                contentLoader.visibility = View.GONE
                renderQuickFilters(if (library && !typing) chips else emptyList())
                val count = cursor?.count ?: 0
                resultCount.text = when {
                    cursor == null -> tr("Impossible de lire la bibliothèque.")
                    count > 0 -> "$count " + if (count == 1) tr("titre") else tr("titres")
                    term.isNotBlank() || genre.isNotEmpty() || type != Category.ALL -> tr("Aucun résultat")
                    section == Page.FAVORITES -> tr("Aucun favori")
                    section == Page.RECENT -> tr("Aucune lecture récente")
                    else -> tr("Aucun titre")
                }
                films.changeCursor(cursor)
                if (fadeInList) {
                    fadeInList = false
                    list.animate().cancel()
                    list.animate().alpha(1f).setDuration(150).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                }
            }
        }
    }

    private inner class FilmRow : LinearLayout(this@MainActivity) {
        val posterBox = FrameLayout(context)
        val poster = ImageView(context)
        val progressTrack = FrameLayout(context)
        val progressFill = View(context)
        val title = context.label("", 16f, bold = true)
        val typeBadge = context.label("", 10.5f, coral, bold = true).apply {
            isSingleLine = true
            setPadding(dp(6), dp(1), dp(6), dp(1))
            visibility = View.GONE
        }
        val subtitle = context.label("", 13f, muted)
        val heart = iconButton(R.drawable.ic_heart, tr("Favori")) {}
        init {
            gravity = Gravity.CENTER_VERTICAL
            pad(Spacing.LG, Spacing.SM)
            minimumHeight = dp(68)
            isFocusable = true
            surface(ink, 10)
            tvFocusRing(10, 1.01f)
            posterBox.background = shape(panel, 4)
            posterBox.clipToOutline = true
            posterBox.addView(poster, FrameLayout.LayoutParams(-1, -1))
            progressTrack.setBackgroundColor(0x73000000)
            progressFill.setBackgroundColor(coral)
            progressTrack.addView(progressFill, FrameLayout.LayoutParams(0, -1))
            progressTrack.visibility = View.GONE
            posterBox.addView(progressTrack, FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM))
            addView(posterBox, dp(64), dp(40))
            val words = context.column().apply { pad(10, 0) }
            title.isSingleLine = true
            title.ellipsize = TextUtils.TruncateAt.END
            words.addView(title)
            val metaRow = context.row().apply {
                setPadding(0, dp(2), 0, 0)
                addView(typeBadge, LayoutParams(-2, -2).apply { marginEnd = dp(6) })
                subtitle.isSingleLine = true
                subtitle.ellipsize = TextUtils.TruncateAt.END
                addView(subtitle, weight())
            }
            words.addView(metaRow, LayoutParams(-1, -2))
            addView(words, weight())
            heart.surface(ink, 5)
            addView(heart, dp(48), dp(48))
        }
    }

    private inner class FilmAdapter : CursorAdapter(this@MainActivity, null, 0) {
        override fun newView(context: Context, cursor: Cursor, parent: ViewGroup): View = FilmRow()
        override fun bindView(view: View, context: Context, c: Cursor) = with(view as FilmRow) {
            val item = Title.read(c)
            title.text = item.name
            subtitle.text = item.subtitle
            val showBadge = page != Page.LIBRARY || category == Category.ALL
            val badgeSpec = if (!showBadge) null else when {
                item.episodes || item.category == Category.SERIES -> Triple(tr("Série"), 0x247AA2FF, 0xFF9BB8FF.toInt())
                item.category == Category.LIVE -> Triple(tr("Direct"), 0x24FF6B6B, 0xFFFF8C8C.toInt())
                item.category == Category.MOVIES -> Triple(tr("Film"), 0x22FF967A, 0xFFFFB199.toInt())
                else -> null
            }
            if (badgeSpec != null) {
                typeBadge.text = badgeSpec.first
                typeBadge.setTextColor(badgeSpec.third)
                typeBadge.background = shape(badgeSpec.second, 6)
                typeBadge.visibility = View.VISIBLE
            } else {
                typeBadge.visibility = View.GONE
            }
            bindPoster(poster, item, 384)
            if (item.progress > 0f) {
                progressTrack.visibility = View.VISIBLE
                progressFill.layoutParams = (progressFill.layoutParams as FrameLayout.LayoutParams).apply {
                    width = (dp(64) * item.progress.coerceIn(0f, 1f)).toInt().coerceAtLeast(dp(4))
                }
            } else {
                progressTrack.visibility = View.GONE
            }
            heart.setImageResource(if (item.favorite) R.drawable.ic_heart_on else R.drawable.ic_heart)
            heart.imageTintList = ColorStateList.valueOf(if (item.favorite) coral else muted)
            heart.contentDescription = item.favoriteAction
            heart.tooltipText = heart.contentDescription
            heart.setOnClickListener { mutate { db.toggle(item.url) } }
            setOnClickListener { open(item) }
            setOnLongClickListener { exploreTitle(item); true }
        }
    }

    private fun renderQuickFilters(chips: List<QuickFilter>) {
        quickFilterRow.removeAllViews()
        if (chips.isEmpty()) {
            quickFilterScroll.visibility = View.GONE
            return
        }
        quickFilterScroll.visibility = View.VISIBLE
        for ((index, chip) in chips.withIndex()) {
            val isLeafActive = chip.active && chip.path == group
            val text = when {
                isLeafActive -> "✕ " + tr(chip.rawLabel)
                chip.active -> tr(chip.rawLabel) + " ›"
                chip.count > 0 -> tr(chip.rawLabel) + " · ${chip.count}"
                else -> tr(chip.rawLabel)
            }
            val pill = action(text) {
                selectGroup(if (chip.active) (chip.clearsTo ?: "") else chip.path)
            }.apply {
                minHeight = dp(48)
                minimumHeight = dp(48)
                pad(14, 0)
                textSize = 13f
                setTextColor(if (chip.active) coral else paper)
                if (chip.active) setTypeface(null, Typeface.BOLD)
                surface(if (chip.active) 0xff372825.toInt() else panel, 24)
                if (isLeafActive) contentDescription = tr("Effacer le filtre") + " " + tr(chip.rawLabel)
            }
            quickFilterRow.addView(pill, LinearLayout.LayoutParams(-2, dp(48)).apply {
                if (index < chips.lastIndex) marginEnd = dp(8)
            })
        }
    }

    private fun exploreTitle(item: Title) {
        reads.execute {
            val facets = runCatching { db.facetsForTitle(item.url, if (page == Page.LIBRARY) sourceId else null) }
                .getOrDefault(emptyList())
            runOnUiThread {
                if (!available) return@runOnUiThread
                val labels = mutableListOf<String>()
                val handlers = mutableListOf<() -> Unit>()
                labels.add(if (item.episodes) tr("Voir les épisodes") else tr("Regarder"))
                handlers.add { open(item) }
                labels.add(if (item.favorite) tr("Retirer des favoris") else tr("Ajouter aux favoris"))
                handlers.add { mutate { db.toggle(item.url) } }
                for (path in facets) {
                    labels.add(tr("Explorer") + " · " + InterfaceLanguage.path(path))
                    handlers.add {
                        if (page != Page.LIBRARY) {
                            sourceId = null
                            category = Category.ALL
                            group = path
                            navigate(Page.LIBRARY)
                        } else {
                            selectGroup(path)
                        }
                    }
                }
                AlertDialog.Builder(this)
                    .setTitle(item.name)
                    .setItems(labels.toTypedArray()) { _, which -> handlers[which]() }
                    .setNegativeButton(tr("Fermer"), null)
                    .show()
            }
        }
    }

    private fun bindPoster(view: ImageView, item: Title, pixels: Int) {
        val edition = editions.find { it.url == item.url }
        view.scaleType = if (edition == null) ImageView.ScaleType.CENTER else ImageView.ScaleType.CENTER_CROP
        view.imageTintList = if (edition == null) ColorStateList.valueOf(coral) else null
        view.setImageResource(edition?.poster ?: item.category.icon)
        posters.bind(view, if (loadPosters && edition == null) item.poster else null, pixels)
    }

    private fun play(
        url: String,
        title: String,
        history: String,
        xtream: Boolean,
        source: String,
        episodeUrls: ArrayList<String>? = null,
        episodeTitles: ArrayList<String>? = null,
        episodeIndex: Int = -1
    ) {
        val intent = Intent(this, PlayerActivity::class.java)
            .putExtra("uri", url).putExtra("title", title).putExtra("source", source)
            .putExtra("history", history).putExtra("xtream", xtream)
        if (episodeUrls != null && episodeTitles != null && episodeIndex >= 0) {
            intent.putStringArrayListExtra("episodeUrls", episodeUrls)
            intent.putStringArrayListExtra("episodeTitles", episodeTitles)
            intent.putExtra("episodeIndex", episodeIndex)
        }
        startActivity(intent)
    }

    private fun chooseEpisode(uri: Uri, title: String) {
        val loading = AlertDialog.Builder(this).setTitle(title)
            .setView(LoadingSignal(this, tr("Chargement des épisodes…")).apply { pad(24, 14) })
            .setNegativeButton(tr("Fermer"), null).show()
        reads.execute {
            val result = runCatching { Catalog.episodes(applicationContext, uri) }
            runOnUiThread {
                if (!available || !loading.isShowing) return@runOnUiThread
                loading.dismiss()
                val dialog = AlertDialog.Builder(this).setTitle(title).setNegativeButton(tr("Fermer"), null)
                val episodes = result.getOrNull()
                if (episodes == null) dialog.setMessage((result.exceptionOrNull() as? SourceError)?.message
                    ?: tr("Impossible de charger les épisodes."))
                else if (episodes.isEmpty()) dialog.setMessage(tr("Aucun épisode disponible."))
                else dialog.setItems(episodes.map { if (it.season > 0) tr("Saison") + " ${it.season} · ${it.title}" else it.title }
                    .toTypedArray()) { _, index ->
                    val episode = episodes[index]
                    play(
                        episode.url, episode.title, uri.toString(), xtream = true, source = title,
                        episodeUrls = ArrayList(episodes.map { it.url }),
                        episodeTitles = ArrayList(episodes.map { it.title }),
                        episodeIndex = index
                    )
                }
                dialog.show()
            }
        }
    }

    private fun syncSource(source: Source) {
        if (busy) return
        syncing = source.id
        mutate(true, done = {
            Toast.makeText(this, tr("« {0} » actualisée", source.name), Toast.LENGTH_SHORT).show()
        }) { db.load(source) }
    }

    private fun syncAllSources() {
        if (busy) return
        val targets = sources.filter { it.refreshable }
        if (targets.isEmpty()) return
        val failures = mutableListOf<String>()
        var updated = 0
        mutate(true, done = {
            if (updated > 0) Toast.makeText(this, tr("Toutes les sources actualisées"), Toast.LENGTH_SHORT).show()
            if (failures.isNotEmpty()) showError(tr("Certaines sources n’ont pas pu être actualisées.") + "\n" + failures.joinToString("\n"))
        }) {
            for ((index, source) in targets.withIndex()) {
                runOnUiThread {
                    if (available) loadingSignal.message = if (targets.size > 1)
                        "${source.name} · ${index + 1} ${tr("sur")} ${targets.size}" else tr("Actualisation…")
                }
                try {
                    db.load(source)
                    updated++
                } catch (e: Exception) {
                    val detail = (e as? SourceError)?.message ?: tr("Vérifiez le fichier, la connexion et l’espace disponible.")
                    failures.add("${source.name} — $detail")
                }
            }
            if (updated == 0) throw SourceError(failures.joinToString("\n"))
        }
    }

    private fun importSources(resolve: () -> List<Source>) {
        val imported = mutableListOf<Long>()
        val failures = mutableListOf<String>()
        mutate(true, done = {
            openLibrary(imported.singleOrNull())
            if (failures.isNotEmpty()) showError(tr("Certaines rubriques n’ont pas pu être importées.") + "\n" + failures.joinToString("\n"))
        }) {
            val pending = resolve()
            for ((index, source) in pending.withIndex()) {
                runOnUiThread {
                    if (available) loadingSignal.message = if (pending.size > 1)
                        "${source.name} · ${index + 1} ${tr("sur")} ${pending.size}" else tr("Import en cours…")
                }
                try {
                    imported.add(db.load(source))
                } catch (e: Exception) {
                    val detail = (e as? SourceError)?.message ?: tr("Vérifiez le fichier, la connexion et l’espace disponible.")
                    failures.add(if (pending.size > 1) "${source.name} — $detail" else detail)
                }
            }
            if (imported.isEmpty()) throw SourceError(failures.joinToString("\n"))
        }
    }

    private fun mutate(sourceChange: Boolean = false, done: () -> Unit = {}, action: () -> Unit) {
        if (sourceChange) {
            if (busy) return
            busy = true
            settingsButton.isEnabled = false
            loadingSignal.message = if (syncing == null) tr("Mise à jour…") else tr("Actualisation…")
            loadingSignal.visibility = View.VISIBLE
            showPage()
        }
        Library.writes.execute {
            val error = try { action(); null } catch (e: SourceError) { e.message }
            catch (_: Exception) { tr("Vérifiez le fichier, la connexion ou les identifiants.") }
            runOnUiThread {
                if (!available) return@runOnUiThread
                if (sourceChange) {
                    quickFilterCache.clear()
                    val wasSyncing = syncing != null
                    busy = false
                    syncing = null
                    settingsButton.isEnabled = true
                    loadingSignal.visibility = View.GONE
                    if (error != null && wasSyncing) {
                        AlertDialog.Builder(this).setTitle(tr("Actualisation impossible"))
                            .setMessage(error + "\n" + tr("Le dernier catalogue a été conservé."))
                            .setPositiveButton(tr("Fermer"), null).show()
                    } else if (error != null) showError(error)
                    if (error == null) done()
                    reloadSources()
                } else {
                    if (error != null) showError(error)
                    refresh()
                }
            }
        }
    }

    private fun showError(message: String) {
        AlertDialog.Builder(this).setMessage(message).setPositiveButton(tr("Fermer"), null).show()
    }

    @Suppress("DEPRECATION")
    private fun safeStartPicker(intent: Intent, requestCode: Int) {
        try {
            startActivityForResult(intent, requestCode)
        } catch (_: android.content.ActivityNotFoundException) {
            showError(tr("Aucun sélecteur de fichiers n’est disponible sur cet appareil. Utilisez une adresse ou le QR code."))
        }
    }

    private fun showOptionSheet(
        title: String,
        options: List<String>,
        selectedIndex: Int = -1,
        onSelect: (Int) -> Unit
    ) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = column().apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF22242C.toInt(), 0xFF15161B.toInt())
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1).coerceAtLeast(1), 0x28FFFFFF)
            }
            elevation = dp(16).toFloat()
            pad(18, 18)
        }

        val headerRow = row().apply {
            setPadding(dp(4), 0, 0, dp(12))
            addView(label(title, 17f, paper, bold = true).apply {
                letterSpacing = -0.02f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                markHeading()
            }, weight())
            addView(ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_close)
                contentDescription = tr("Fermer")
                tooltipText = tr("Fermer")
                imageTintList = ColorStateList.valueOf(0xCCF6F3F0.toInt())
                scaleType = ImageView.ScaleType.CENTER
                background = InsetDrawable(
                    RippleDrawable(
                        ColorStateList.valueOf(0x38FFFFFF),
                        shape(0x14FFFFFF, 18).apply { setStroke(dp(1).coerceAtLeast(1), 0x22FFFFFF) },
                        null
                    ),
                    dp(6)
                )
                tvFocusRing(24, 1.06f)
                tactilePress()
                setOnClickListener { dialog.dismiss() }
            }, dp(48), dp(48))
        }
        card.addView(headerRow)

        val listBox = column().apply {
            background = GradientDrawable().apply {
                setColor(0xFF111217.toInt())
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1).coerceAtLeast(1), 0x1AFFFFFF)
            }
            clipToOutline = true
        }
        options.forEachIndexed { idx, text ->
            if (idx > 0) {
                listBox.addView(View(this).apply { setBackgroundColor(0x14FFFFFF) },
                    LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)).apply { marginStart = dp(16) })
            }
            val active = idx == selectedIndex
            val item = row().apply {
                minimumHeight = dp(50)
                pad(16, 12)
                isClickable = true
                background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, shape(paper, 0))
                tvFocusRing(10, 1.01f)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    dialog.dismiss()
                    onSelect(idx)
                }
                addView(label(text, 14.5f, if (active) coral else paper, bold = active), weight())
                if (active) {
                    addView(View(this@MainActivity).apply {
                        background = shape(coral, 4)
                    }, LinearLayout.LayoutParams(dp(8), dp(8)))
                }
            }
            listBox.addView(item, LinearLayout.LayoutParams(-1, -2))
        }
        card.addView(ScrollView(this).apply { addView(listBox) })

        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.68f)
            val dm = resources.displayMetrics
            setLayout(minOf(dm.widthPixels - dp(40), dp(360)), WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        dialog.show()
    }

    private fun settingsMenu() {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = column().apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF22242C.toInt(), 0xFF15161B.toInt())
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1).coerceAtLeast(1), 0x28FFFFFF)
            }
            elevation = dp(16).toFloat()
            clipChildren = false
            clipToPadding = false
        }

        val headerRow = row().apply {
            setPadding(dp(20), dp(18), dp(16), dp(14))
            val badge = FrameLayout(this@MainActivity).apply {
                background = GradientDrawable().apply {
                    setColor(0x1EFF967A)
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1).coerceAtLeast(1), 0x42FF967A)
                }
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_settings)
                    imageTintList = ColorStateList.valueOf(coral)
                    scaleType = ImageView.ScaleType.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(-1, -1))
            }
            addView(badge, dp(36), dp(36))
            val titleCol = column().apply {
                setPadding(dp(12), 0, dp(8), 0)
                addView(label(tr("Paramètres"), 19f, paper, bold = true).apply {
                    letterSpacing = -0.02f
                    markHeading()
                })
                addView(label("Trame v${AppUpdater.currentVersion(this@MainActivity)}", 12f, muted))
            }
            addView(titleCol, weight())
            addView(ImageButton(this@MainActivity).apply {
                setImageResource(R.drawable.ic_close)
                contentDescription = tr("Fermer")
                tooltipText = tr("Fermer")
                imageTintList = ColorStateList.valueOf(0xCCF6F3F0.toInt())
                scaleType = ImageView.ScaleType.CENTER
                background = InsetDrawable(
                    RippleDrawable(
                        ColorStateList.valueOf(0x38FFFFFF),
                        shape(0x14FFFFFF, 18).apply { setStroke(dp(1).coerceAtLeast(1), 0x22FFFFFF) },
                        null
                    ),
                    dp(6)
                )
                tvFocusRing(24, 1.06f)
                tactilePress()
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    dialog.dismiss()
                }
            }, dp(48), dp(48))
        }
        card.addView(headerRow, LinearLayout.LayoutParams(-1, -2))
        card.addView(View(this).apply { setBackgroundColor(0x18FFFFFF) },
            LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)))

        val body = column().apply {
            setPadding(dp(18), dp(6), dp(18), dp(20))
            clipChildren = false
            clipToPadding = false
        }

        fun section(title: String, block: LinearLayout.() -> Unit) {
            body.addView(label(title.uppercase(InterfaceLanguage.locale), 11f, 0xD8FF967A.toInt(), bold = true).apply {
                letterSpacing = 0.08f
                setPadding(dp(6), dp(16), dp(6), dp(8))
                markHeading()
            })
            val groupCard = column().apply {
                background = GradientDrawable().apply {
                    setColor(0xFF111217.toInt())
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1).coerceAtLeast(1), 0x1AFFFFFF)
                }
                clipToOutline = true
            }
            groupCard.block()
            body.addView(groupCard, LinearLayout.LayoutParams(-1, -2))
        }

        fun LinearLayout.rowItem(
            title: String,
            subtitle: String? = null,
            value: String? = null,
            onClick: () -> Unit
        ) {
            if (childCount > 0) {
                addView(View(this@MainActivity).apply { setBackgroundColor(0x14FFFFFF) },
                    LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)).apply { marginStart = dp(16) })
            }
            val item = row().apply {
                minimumHeight = dp(52)
                setPadding(dp(16), dp(11), dp(12), dp(11))
                isClickable = true
                background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, shape(paper, 0))
                tvFocusRing(10, 1.01f)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    dialog.dismiss()
                    onClick()
                }
                val textCol = column().apply {
                    addView(label(title, 14.5f, paper, bold = true).apply {
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    if (subtitle != null) {
                        addView(label(subtitle, 12f, muted).apply {
                            setPadding(0, dp(2), 0, 0)
                        })
                    }
                }
                addView(textCol, weight())
                if (value != null) {
                    addView(label(value, 12.5f, coral, bold = true).apply {
                        isSingleLine = true
                        setPadding(dp(8), 0, dp(4), 0)
                    })
                }
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_chevron)
                    imageTintList = ColorStateList.valueOf(0x66F6F3F0)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(4) })
            }
            addView(item, LinearLayout.LayoutParams(-1, -2))
        }

        fun openPicker(mediaOnly: Boolean) {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            if (mediaOnly) picker.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "audio/*"))
            safeStartPicker(picker, if (mediaOnly) 10 else 11)
        }

        section(tr("Ajouter une source")) {
            rowItem(tr("Configurer depuis un téléphone"), tr("Scanner un QR code pour saisir Xtream ou M3U")) {
                showPhoneSetup()
            }
            rowItem(tr("Compte Xtream"), tr("Serveur, identifiant et mot de passe")) {
                address("xtream")
            }
            rowItem(tr("Playlist M3U"), tr("Importer depuis un fichier ou une adresse")) {
                showOptionSheet(tr("Playlist M3U"), listOf(tr("Fichier"), tr("Adresse"))) { i ->
                    if (i == 0) openPicker(false) else address("playlist")
                }
            }
            rowItem(tr("Vidéo ou audio"), tr("Ouvrir un fichier local ou une adresse")) {
                showOptionSheet(tr("Vidéo ou audio"), listOf(tr("Fichier"), tr("Adresse"))) { i ->
                    if (i == 0) openPicker(true) else address("media")
                }
            }
        }

        section(tr("Bibliothèque")) {
            rowItem(tr("Gérer les sources"), tr("Actualiser ou retirer des sources")) {
                manage()
            }
        }

        val playerPrefs = getSharedPreferences("trame", Context.MODE_PRIVATE)
        val audioOpts = listOf("" to tr("Automatique"), "fr" to "Français", "en" to "English",
            "es" to "Español", "it" to "Italiano", "de" to "Deutsch", "nl" to "Nederlands")
        val currentAudio = playerPrefs.getString("preferredAudioLanguage", "").orEmpty()
        val subOpts = listOf("" to tr("Automatique"), "off" to tr("Désactivés"), "fr" to "Français",
            "en" to "English", "es" to "Español", "it" to "Italiano", "de" to "Deutsch", "nl" to "Nederlands")
        val currentSub = playerPrefs.getString("preferredSubtitleLanguage", "").orEmpty()
        val sizeOpts = listOf("small" to tr("Petite"), "normal" to tr("Normale"), "large" to tr("Grande"))
        val currentSize = playerPrefs.getString("subtitleSize", "normal")

        section(tr("Préférences")) {
            rowItem(tr("Langue"), value = InterfaceLanguage.options[InterfaceLanguage.tag]) {
                val languages = InterfaceLanguage.options
                showOptionSheet(
                    tr("Langue"),
                    languages.values.toList(),
                    languages.keys.indexOf(InterfaceLanguage.tag)
                ) { index ->
                    InterfaceLanguage.choose(this@MainActivity, languages.keys.elementAt(index))
                    recreate()
                }
            }
            rowItem(tr("Langue audio par défaut"), value = audioOpts.find { it.first == currentAudio }?.second ?: tr("Automatique")) {
                val selected = audioOpts.indexOfFirst { it.first == currentAudio }.coerceAtLeast(0)
                showOptionSheet(tr("Langue audio par défaut"), audioOpts.map { it.second }, selected) { idx ->
                    playerPrefs.edit().putString("preferredAudioLanguage", audioOpts[idx].first).apply()
                }
            }
            rowItem(tr("Sous-titres par défaut"), value = subOpts.find { it.first == currentSub }?.second ?: tr("Automatique")) {
                val selected = subOpts.indexOfFirst { it.first == currentSub }.coerceAtLeast(0)
                showOptionSheet(tr("Sous-titres par défaut"), subOpts.map { it.second }, selected) { idx ->
                    playerPrefs.edit().putString("preferredSubtitleLanguage", subOpts[idx].first).apply()
                }
            }
            rowItem(tr("Taille des sous-titres"), value = sizeOpts.find { it.first == currentSize }?.second ?: tr("Normale")) {
                val selected = sizeOpts.indexOfFirst { it.first == currentSize }.coerceAtLeast(1)
                showOptionSheet(tr("Taille des sous-titres"), sizeOpts.map { it.second }, selected) { idx ->
                    playerPrefs.edit().putString("subtitleSize", sizeOpts[idx].first).apply()
                }
            }
        }

        section(tr("Sauvegarde")) {
            rowItem(tr("Exporter une sauvegarde chiffrée…")) {
                val create = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_TITLE, "trame-backup.tramebackup")
                safeStartPicker(create, 12)
            }
            rowItem(tr("Importer une sauvegarde chiffrée…")) {
                val openDoc = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*")
                safeStartPicker(openDoc, 13)
            }
        }

        section(tr("Mises à jour")) {
            rowItem(tr("Vérifier les mises à jour"), value = "v${AppUpdater.currentVersion(this@MainActivity)}") {
                AppUpdater.checkForUpdates(this@MainActivity, manual = true)
            }
        }

        val scroller = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            addView(body)
        }
        card.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))

        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.68f)
            val dm = resources.displayMetrics
            val w = minOf(dm.widthPixels - dp(32), dp(420))
            val h = minOf((dm.heightPixels * 0.84f).toInt(), dp(680))
            setLayout(w, h)
            setGravity(Gravity.CENTER)
        }
        dialog.show()
    }

    private fun showPhoneSetup() {
        setupServer?.stop()
        lateinit var dialog: AlertDialog
        val server = RemoteSetupServer { payload ->
            runOnUiThread {
                if (!available) return@runOnUiThread
                setupServer?.stop()
                setupServer = null
                if (dialog.isShowing) dialog.dismiss()
                Toast.makeText(this, tr("Configuration reçue depuis votre téléphone."), Toast.LENGTH_SHORT).show()
                when (payload) {
                    is RemoteSetupPayload.Xtream -> {
                        val base = Uri.parse(payload.serverUrl)
                        val sections = listOf("live", "movies", "series")
                        val labels = listOf("Direct", "Films", "Séries")
                        val indices = when (payload.section) {
                            "live" -> 0..0
                            "movies" -> 1..1
                            "series" -> 2..2
                            else -> sections.indices
                        }
                        val pending = try {
                            indices.map { i ->
                                val uri = NativeCore.login(base.toString(), payload.username, payload.password, sections[i])
                                Source(Uri.parse(uri), "${base.host} · ${labels[i]}", "xtream")
                            }
                        } catch (e: SourceError) {
                            showError(e.message ?: tr("Vérifiez le fichier, la connexion ou les identifiants."))
                            return@runOnUiThread
                        }
                        importSources { pending }
                    }
                    is RemoteSetupPayload.Playlist -> {
                        val base = Uri.parse(payload.url)
                        val name = payload.name.ifEmpty { base.host.orEmpty() }
                        importSources { listOf(Source(base, name, "playlist")) }
                    }
                }
            }
        }
        val url = try {
            server.start()
        } catch (_: Exception) {
            null
        }
        if (url == null) {
            server.stop()
            showError(tr("Connectez cet appareil au Wi-Fi ou à Ethernet pour utiliser la configuration par QR code."))
            return
        }
        setupServer = server
        val qrBitmap = runCatching { QrCode.toBitmap(url, dp(220)) }.getOrNull()
        val body = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            pad(Spacing.XL, Spacing.LG)
        }
        body.addView(label(tr("Scannez ce QR code avec votre téléphone sur le même réseau Wi-Fi."), 14f, muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(Spacing.LG))
        })
        if (qrBitmap != null) {
            val qrCard = FrameLayout(this).apply {
                background = shape(android.graphics.Color.WHITE, 14)
                pad(Spacing.MD, Spacing.MD)
                addView(ImageView(this@MainActivity).apply {
                    setImageBitmap(qrBitmap)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, FrameLayout.LayoutParams(dp(210), dp(210), Gravity.CENTER))
            }
            body.addView(qrCard, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(Spacing.LG) })
        }
        body.addView(label(tr("Ou ouvrez cette adresse dans un navigateur :"), 12f, muted).apply {
            gravity = Gravity.CENTER
        })
        body.addView(label(url, 14f, coral, bold = true).apply {
            gravity = Gravity.CENTER
            setTextIsSelectable(true)
            setPadding(0, dp(Spacing.XS), 0, dp(Spacing.LG))
        })
        body.addView(LoadingSignal(this, tr("En attente de votre téléphone…")).apply {
            gravity = Gravity.CENTER
        })

        dialog = AlertDialog.Builder(this)
            .setTitle(tr("Configurer depuis un téléphone"))
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton(tr("Fermer"), null)
            .create()
        dialog.setOnDismissListener {
            if (setupServer === server) {
                server.stop()
                setupServer = null
            }
        }
        dialog.show()
    }

    private fun address(kind: String) {
        val form = column().apply {
            pad(Spacing.XL, Spacing.LG)
            clipChildren = false
            clipToPadding = false
        }
        fun field(placeholder: String, type: Int) = inputField(placeholder, type).also {
            form.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(Spacing.MD) })
        }
        val url = field("https://…", InputType.TYPE_TEXT_VARIATION_URI)
        val playlistName = if (kind == "playlist") field(tr("Nom de la playlist (facultatif)"), InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) else null
        val user = if (kind == "xtream") field(tr("Identifiant"), InputType.TYPE_TEXT_VARIATION_NORMAL) else null
        val pass = if (kind == "xtream") field(tr("Mot de passe"), InputType.TYPE_TEXT_VARIATION_PASSWORD) else null
        val sections = listOf("live", "movies", "series")
        val labels = listOf("Direct", "Films", "Séries")
        val picker = if (kind == "xtream") styledSpinner().also {
            it.contentDescription = tr("Catalogue")
            it.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf(tr("Tout le catalogue")) + labels.map { tr(it) })
            form.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(Spacing.MD) })
        } else null
        form.addView(label(
            tr("Les adresses et identifiants sont conservés dans la bibliothèque de cet appareil. En HTTP, ils circulent en clair."),
            12f,
            muted
        ).apply {
            setPadding(0, dp(Spacing.XS), 0, 0)
        })
        val builder = AlertDialog.Builder(this).setTitle(when (kind) {
            "xtream" -> tr("Serveur Xtream"); "playlist" -> tr("Adresse de la playlist"); else -> tr("Adresse du média")
        }).setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton(tr("Annuler"), null)
            .setPositiveButton(tr("Ajouter"), null)
        if (kind == "xtream" || kind == "playlist") {
            builder.setNeutralButton(tr("Configurer par QR code"), null)
        }
        val dialog = builder.create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            dialog.dismiss()
            showPhoneSetup()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val base = Uri.parse(url.text.toString().trim())
            if (!Catalog.web(base)) { url.error = tr("Adresse HTTP ou HTTPS requise"); return@setOnClickListener }
            if (user != null && user.text.isBlank()) { user.error = tr("Identifiant requis"); return@setOnClickListener }
            if (pass != null && pass.text.isEmpty()) { pass.error = tr("Mot de passe requis"); return@setOnClickListener }
            val pending = if (user != null && pass != null && picker != null) try {
                val selection = picker.selectedItemPosition
                val indices = if (selection == 0) sections.indices else (selection - 1)..(selection - 1)
                indices.map { i ->
                    val uri = NativeCore.login(base.toString(), user.text.toString(), pass.text.toString(), sections[i])
                    Source(Uri.parse(uri), "${base.host} · ${labels[i]}", kind)
                }
            } catch (e: SourceError) {
                url.error = e.message
                return@setOnClickListener
            } else {
                val name = if (kind == "media") base.lastPathSegment?.takeIf { it.isNotBlank() } else playlistName?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                listOf(Source(base, name ?: base.host.orEmpty(), kind))
            }
            dialog.dismiss()
            importSources { pending }
        }
    }

    @Deprecated("Document picker callback")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        when (request) {
            10, 11 -> importSources {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: tr("Fichier")
                listOf(Source(uri, name, if (request == 10) "media" else "playlist"))
            }
            12 -> promptPassphrase(tr("Exporter une sauvegarde chiffrée…"), tr("Enregistrer")) { pass ->
                exportBackupTo(uri, pass)
            }
            13 -> promptPassphrase(tr("Importer une sauvegarde chiffrée…"), tr("Importer")) { pass ->
                importBackupFrom(uri, pass)
            }
        }
    }

    private fun promptPassphrase(title: String, positiveLabel: String, onSubmit: (String) -> Unit) {
        val input = inputField(tr("Mot de passe de chiffrement"), InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val box = column().apply {
            pad(Spacing.XL, Spacing.LG)
            addView(input, LinearLayout.LayoutParams(-1, -2))
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setNegativeButton(tr("Annuler"), null)
            .setPositiveButton(positiveLabel) { _, _ ->
                val pass = input.text.toString()
                if (pass.isNotEmpty()) onSubmit(pass)
            }.show()
    }

    private fun exportBackupTo(uri: Uri, passphrase: String) {
        val playerPrefs = getSharedPreferences("trame", Context.MODE_PRIVATE)
        val prefs = BackupPreferences(
            language = InterfaceLanguage.tag,
            preferredAudio = playerPrefs.getString("preferredAudioLanguage", ""),
            preferredSubtitle = playerPrefs.getString("preferredSubtitleLanguage", ""),
            subtitleSize = playerPrefs.getString("subtitleSize", "normal")
        )
        mutate(true, done = {
            Toast.makeText(this, tr("Sauvegarde exportée."), Toast.LENGTH_SHORT).show()
        }) {
            val bytes = db.exportBackup(passphrase, prefs)
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw SourceError(tr("L’enregistrement a échoué. Vérifiez l’espace disque et les permissions."))
        }
    }

    private fun importBackupFrom(uri: Uri, passphrase: String) {
        mutate(true, done = {
            Toast.makeText(this, tr("Sauvegarde importée."), Toast.LENGTH_SHORT).show()
        }) {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw SourceError(tr("Mot de passe incorrect ou fichier invalide."))
            val payload = try {
                Vault.decryptBackup(bytes, passphrase)
            } catch (_: Exception) {
                throw SourceError(tr("Mot de passe incorrect ou fichier invalide."))
            }
            val playerPrefs = getSharedPreferences("trame", Context.MODE_PRIVATE).edit()
            payload.preferences.preferredAudio?.let { playerPrefs.putString("preferredAudioLanguage", it) }
            payload.preferences.preferredSubtitle?.let { playerPrefs.putString("preferredSubtitleLanguage", it) }
            payload.preferences.subtitleSize?.let { playerPrefs.putString("subtitleSize", it) }
            playerPrefs.apply()
            payload.preferences.language?.takeIf { it in InterfaceLanguage.options }?.let { lang ->
                runOnUiThread { InterfaceLanguage.choose(this, lang) }
            }
            val existing = db.sources().map { it.uri.toString() }.toSet()
            for (src in payload.sources) {
                val parsed = Uri.parse(src.uri)
                if (Catalog.web(parsed) && src.uri !in existing) {
                    runCatching { db.load(Source(parsed, src.name, src.kind)) }
                }
            }
            db.restoreActivityFromBackup(payload)
        }
    }

    private fun manage() {
        reads.execute {
            val sources = db.sources()
            runOnUiThread {
                if (!available) return@runOnUiThread
                val dialog = AlertDialog.Builder(this).setTitle(tr("Mes sources")).setNegativeButton(tr("Fermer"), null)
                if (sources.any { it.refreshable }) {
                    dialog.setPositiveButton(tr("Tout actualiser")) { _, _ -> syncAllSources() }
                }
                if (sources.isEmpty()) dialog.setMessage(tr("Aucune source ajoutée."))
                else dialog.setItems(sources.map { InterfaceLanguage.sourceName(it.name) }.toTypedArray()) { _, i ->
                    val source = sources[i]
                    val actions = if (source.kind == "media") arrayOf(tr("Retirer")) else arrayOf(tr("Actualiser"), tr("Retirer"))
                    AlertDialog.Builder(this).setTitle(InterfaceLanguage.sourceName(source.name)).setItems(actions) { _, j ->
                        if (actions[j] == tr("Actualiser")) syncSource(source) else {
                            AlertDialog.Builder(this).setMessage(tr("Retirer « {0} » de la bibliothèque ?", source.name))
                                .setNegativeButton(tr("Annuler"), null).setPositiveButton(tr("Retirer")) { _, _ ->
                                    mutate(true) {
                                        db.remove(source)
                                        if (source.uri.scheme == "content") contentResolver.releasePersistableUriPermission(
                                            source.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                }.show()
                        }
                    }.show()
                }
                dialog.show()
            }
        }
    }
}
