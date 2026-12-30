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
import android.view.inputmethod.EditorInfo
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.util.concurrent.Executors

class MainActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(InterfaceLanguage.context(base))

    private val db by lazy { Library.open(this) }
    private val posters = Posters()
    private val refreshes = SourceRefresh()
    private var posterToken: CancelToken? = null
    private var recovering: java.util.concurrent.Future<*>? = null
    private val preferences by lazy { getSharedPreferences("display", MODE_PRIVATE) }
    private var loadPosters = true
    private val dbReads = Executors.newFixedThreadPool(2)
    private val netReads = Executors.newCachedThreadPool()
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
    private lateinit var emptyState: LinearLayout
    private lateinit var emptyIcon: ImageView
    private lateinit var emptyTitle: TextView
    private lateinit var emptyHint: TextView
    private lateinit var emptyAction: Button
    private lateinit var navigation: NavigationBar
    private lateinit var categories: List<Button>
    private var tvRail: TvNavRail? = null
    private var tvLibraryPane: LinearLayout? = null
    private var tvSearchBar: LinearLayout? = null
    private var tvPreview: TvPreviewPanel? = null
    private var tvGrid: GridView? = null
    private var tvGridAdapter: FilmGridAdapter? = null
    private var sortButton: Button? = null
    private var viewModeButton: Button? = null
    private var tvGridMode = false
    private var mobileGridMode = false
    private var sortOrder = SortOrder.DEFAULT
    private var tvMode = false
    private val infoLoader = Executors.newSingleThreadExecutor()
    private val infoCache = java.util.concurrent.ConcurrentHashMap<String, TitleDetails>()
    private val epgCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, EpgNowNext>>()
    private var previewGeneration = 0
    private var pendingPreview: Runnable? = null
    private var page = Page.HOME
    private var category = Category.ALL
    private var sourceId: Long? = null
    private var group = ""
    private var sources = emptyList<Source>()
    private var sourceCategories: Map<Long, Set<Int>> = emptyMap()
    private val selected get() = sources.find { it.id == sourceId }
    private var typing = false
    private var landscape = false
    @Volatile private var busy = false
    private var syncing: Long? = null
    @Volatile private var syncActive = false
    @Volatile private var syncPercent: Int? = null
    private var backCallback: OnBackInvokedCallback? = null
    private var backDownHandled = false
    private var lastBackHandledMs = 0L
    @Volatile private var generation = 0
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
        tvGridMode = preferences.getBoolean("tvGridMode", false)
        mobileGridMode = preferences.getBoolean("mobileGridMode", false)
        sortOrder = SortOrder.entries.find { it.name == preferences.getString("sortOrder", null) } ?: SortOrder.DEFAULT
        tvMode = isTv()
        if (tvMode) {
            onCreateTv(state)
            return
        }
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
            onAddSource = { if (isTv()) showPhoneSetup() else settingsMenu() },
            onLongPress = ::exploreTitle,
            onLoadDetails = { item, cb -> loadTitleDetails(item, allowNetwork = true) { d, _ -> cb(d) } }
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
        list.setRecyclerListener { view ->
            when (view) {
                is FilmRow -> posters.cancel(view.poster)
                is ViewGroup -> for (i in 0 until view.childCount) {
                    (view.getChildAt(i) as? FilmGridCell)?.let { posters.cancel(it.poster) }
                }
            }
        }
        body.addView(list)
        emptyState = column().apply {
            gravity = Gravity.CENTER
            pad(32, 24)
            visibility = View.GONE
            val iconFrame = FrameLayout(this@MainActivity).apply {
                background = GradientDrawable().apply {
                    setColor(0x16FFFFFF)
                    cornerRadius = dp(28).toFloat()
                    setStroke(dp(1).coerceAtLeast(1), 0x22FFFFFF)
                }
                emptyIcon = ImageView(this@MainActivity).apply {
                    imageTintList = ColorStateList.valueOf(coral)
                    scaleType = ImageView.ScaleType.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(emptyIcon, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
            }
            addView(iconFrame, LinearLayout.LayoutParams(dp(56), dp(56)).apply { bottomMargin = dp(14) })
            emptyTitle = label("", 17f, paper, bold = true).apply { gravity = Gravity.CENTER }
            addView(emptyTitle, LinearLayout.LayoutParams(-2, -2))
            emptyHint = label("", 13.5f, muted).apply {
                gravity = Gravity.CENTER
                setLineSpacing(dp(2).toFloat(), 1f)
            }
            addView(emptyHint, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
            emptyAction = primaryCta(tr("Ajouter une source")) {
                if (isTv()) showPhoneSetup() else settingsMenu()
            }.apply { visibility = View.GONE }
            addView(emptyAction, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18) })
        }
        body.addView(emptyState, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            topMargin = dp(64)
        })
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
                sourceId = SyncPlanning.remapSelectedSourceForCategory(syncCandidates(), sourceId, item.code)
                category = item
                group = ""
                showPage()
                list.setSelection(0)
                refresh()
            },
            onExitCategory = { navigate(Page.HOME) },
            onReselect = {
                if (page == Page.HOME) home.smoothScrollTo(0, 0)
                else list.smoothScrollToPosition(0)
            }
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
        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, _ ->
            syncBackCallback()
        }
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
        runBackgroundMaintenance()
        AppUpdater.checkForUpdates(this, manual = false)
        handleWatchNextIntent(intent)
    }

    private fun onCreateTv(state: Bundle?) {
        @Suppress("DEPRECATION")
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        )
        val root = row().apply {
            fitsSystemWindows = false
            setBackgroundColor(ink)
            clipChildren = false
            clipToPadding = false
        }
        val rail = TvNavRail(
            this,
            onSearch = {
                if (page == Page.HOME) {
                    category = Category.ALL
                    group = ""
                    navigate(Page.LIBRARY)
                }
                search.post { search.showTvKeyboard() }
            },
            onSelectPage = { destination ->
                if (destination == page && page != Page.HOME) {
                    scrollTvListToTop(focusSearch = true)
                } else {
                    navigate(destination)
                }
            },
            onSelectCategory = { cat ->
                if (page == Page.LIBRARY && category == cat) {
                    if (isTvListScrolled()) {
                        scrollTvListToTop(focusSearch = true)
                    } else if (group.isNotEmpty()) {
                        group = ""
                        showPage()
                        list.setSelection(0)
                        tvGrid?.setSelection(0)
                        refresh()
                        search.post { search.requestFocus() }
                    } else {
                        scrollTvListToTop(focusSearch = true)
                    }
                } else {
                    sourceId = SyncPlanning.remapSelectedSourceForCategory(syncCandidates(), sourceId, cat.code)
                    category = cat
                    group = ""
                    if (page != Page.LIBRARY) {
                        navigate(Page.LIBRARY)
                    } else {
                        showPage()
                        list.setSelection(0)
                        tvGrid?.setSelection(0)
                        refresh()
                    }
                }
            },
            onSettings = ::settingsMenu,
            onNavigateRight = { key ->
                if (key == "SEARCH") {
                    if (page == Page.HOME) {
                        category = Category.ALL
                        group = ""
                        navigate(Page.LIBRARY)
                    }
                    search.post { search.requestFocus() }
                    true
                } else {
                    focusContentFromRail()
                }
            }
        )
        tvRail = rail
        root.addView(rail, LinearLayout.LayoutParams(dp(224), -1))

        val rightPane = column().apply {
            clipChildren = false
            clipToPadding = false
        }
        root.addView(rightPane, LinearLayout.LayoutParams(0, -1, 1f))

        settingsButton = ImageButton(this).apply { visibility = View.GONE }
        navigation = NavigationBar(this, onSelect = ::navigate).apply { visibility = View.GONE }

        loadingSignal = LoadingSignal(this, tr("Import en cours…")).apply {
            setPadding(dp(28), dp(12), dp(32), dp(6))
            visibility = View.GONE
        }
        rightPane.addView(loadingSignal)

        val body = FrameLayout(this).apply {
            outlineProvider = android.view.ViewOutlineProvider.BOUNDS
            clipToOutline = true
        }
        rightPane.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        home = FeaturePage(
            this,
            ::open,
            { item -> mutate { db.toggle(item.url) } },
            ::bindPoster,
            posters::cancel,
            onAddSource = { showPhoneSetup() },
            onLongPress = ::exploreTitle,
            onLoadDetails = { item, cb ->
                loadTitleDetails(item, allowNetwork = true) { details, _ -> cb(details) }
            }
        ) { path ->
            sourceId = null
            category = Category.ALL
            group = path
            navigate(Page.LIBRARY)
        }
        home.clipToPadding = false
        body.addView(home)

        list = ListView(this).apply {
            divider = null
            selector = ColorDrawable(Color.TRANSPARENT)
            itemsCanFocus = true
            isVerticalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(8), 0, dp(28))
        }
        films = FilmAdapter()
        list.adapter = films
        list.setRecyclerListener { view ->
            when (view) {
                is FilmRow -> posters.cancel(view.poster)
                is ViewGroup -> for (i in 0 until view.childCount) {
                    (view.getChildAt(i) as? FilmGridCell)?.let { posters.cancel(it.poster) }
                }
            }
        }

        val libPane = column().apply {
            clipChildren = false
            clipToPadding = false
        }
        libPane.addView(tvBrowserToolbar(state?.getString("search").orEmpty()), LinearLayout.LayoutParams(-1, -2))
        val splitRow = row().apply {
            gravity = Gravity.TOP
            clipChildren = false
            clipToPadding = false
        }
        val listHolder = FrameLayout(this).apply {
            outlineProvider = android.view.ViewOutlineProvider.BOUNDS
            clipToOutline = true
        }
        listHolder.addView(list, FrameLayout.LayoutParams(-1, -1))
        val gridView = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = dp(10)
            verticalSpacing = dp(12)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = ColorDrawable(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            setPadding(dp(28), dp(10), dp(14), dp(28))
            visibility = if (tvGridMode) View.VISIBLE else View.GONE
            setRecyclerListener { view -> (view as? FilmGridCell)?.let { posters.cancel(it.poster) } }
        }
        val gridAdapter = FilmGridAdapter()
        gridView.adapter = gridAdapter
        tvGrid = gridView
        tvGridAdapter = gridAdapter
        listHolder.addView(gridView, FrameLayout.LayoutParams(-1, -1))
        splitRow.addView(listHolder, LinearLayout.LayoutParams(0, -1, 1.15f))
        val previewPanel = TvPreviewPanel(this, ::bindPoster, posters::cancel)
        tvPreview = previewPanel
        splitRow.addView(previewPanel, LinearLayout.LayoutParams(0, -1, 0.85f).apply {
            marginStart = dp(4)
            marginEnd = dp(28)
            topMargin = dp(6)
            bottomMargin = dp(24)
        })
        libPane.addView(splitRow, LinearLayout.LayoutParams(-1, 0, 1f))
        tvLibraryPane = libPane
        body.addView(libPane)

        emptyState = column().apply {
            gravity = Gravity.CENTER
            pad(32, 24)
            visibility = View.GONE
            val iconFrame = FrameLayout(this@MainActivity).apply {
                background = GradientDrawable().apply {
                    setColor(0x16FFFFFF)
                    cornerRadius = dp(28).toFloat()
                    setStroke(dp(1).coerceAtLeast(1), 0x22FFFFFF)
                }
                emptyIcon = ImageView(this@MainActivity).apply {
                    imageTintList = ColorStateList.valueOf(coral)
                    scaleType = ImageView.ScaleType.CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(emptyIcon, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
            }
            addView(iconFrame, LinearLayout.LayoutParams(dp(56), dp(56)).apply { bottomMargin = dp(14) })
            emptyTitle = label("", 18f, paper, bold = true).apply { gravity = Gravity.CENTER }
            addView(emptyTitle, LinearLayout.LayoutParams(-2, -2))
            emptyHint = label("", 14f, muted).apply {
                gravity = Gravity.CENTER
                setLineSpacing(dp(2).toFloat(), 1f)
            }
            addView(emptyHint, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
            emptyAction = primaryCta(tr("Configurer depuis un téléphone")) {
                showPhoneSetup()
            }.apply { visibility = View.GONE }
            addView(emptyAction, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18) })
        }
        body.addView(emptyState, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply {
            topMargin = dp(64)
        })

        contentLoader = LoadingSignal(this, tr("Chargement…")).apply {
            pillSurface(panel, 0x34ffffff, 18)
            pad(Spacing.XL, Spacing.MD)
            elevation = dp(8).toFloat()
            visibility = View.GONE
        }
        body.addView(contentLoader, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        setContentView(root)
        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, _ ->
            syncBackCallback()
        }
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
        runBackgroundMaintenance()
        AppUpdater.checkForUpdates(this, manual = false)
        handleWatchNextIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWatchNextIntent(intent)
    }

    private fun handleWatchNextIntent(incoming: Intent?) {
        if (incoming?.action != TvWatchNext.ACTION_WATCH_NEXT) return
        val watchUrl = incoming.getStringExtra(TvWatchNext.EXTRA_WATCH_URL) ?: return
        incoming.action = null
        dbReads.execute {
            val item = runCatching { db.titleByUrl(watchUrl) }.getOrNull() ?: return@execute
            runOnUiThread {
                if (available) open(item)
            }
        }
    }

    private fun runBackgroundMaintenance() {
        dbReads.execute {
            runCatching { db.pruneStaleCaches() }
            val stale = runCatching { db.staleSources() }.getOrDefault(emptyList())
            if (stale.isEmpty()) return@execute
            SourceRefresh.batches.execute {
                if (!busy) {
                    val revision = db.revision
                    runOnUiThread {
                        if (available && !busy) {
                            loadingSignal.message = tr("Actualisation…")
                            loadingSignal.setProgress(0f)
                            loadingSignal.visibility = View.VISIBLE
                        }
                    }
                    val results = try {
                        runCatching {
                            refreshes.run(db, stale, background = true) { source, number, _, fraction ->
                                runOnUiThread {
                                    if (available && !busy) {
                                        val name = InterfaceLanguage.sourceName(source.name)
                                        loadingSignal.message = if (stale.size > 1)
                                            "$name · $number ${tr("sur")} ${stale.size}"
                                        else "${tr("Actualisation")} · $name"
                                        loadingSignal.setProgress(fraction)
                                        loadingSignal.visibility = View.VISIBLE
                                    }
                                }
                            }
                        }.getOrNull().orEmpty()
                    } finally {
                        runOnUiThread {
                            if (available && !busy) {
                                loadingSignal.setProgress(null)
                                loadingSignal.visibility = View.GONE
                            }
                        }
                    }
                    if (results.any { it.second.isSuccess }) {
                        runOnUiThread { if (available) reloadSources(revision == db.revision) }
                    }
                }
            }
        }
    }

    private fun tvBrowserToolbar(term: String): View {
        val toolbar = column().apply {
            setPadding(dp(28), dp(22), dp(32), dp(10))
            clipChildren = false
            clipToPadding = false
        }
        heading = label("", 24f, bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(240)
            markHeading()
        }
        clearHistory = action(tr("Effacer tout l’historique")) { mutate { db.clearHistory() } }.apply {
            setTextColor(coral)
            maxWidth = dp(240)
        }

        val searchBar = row().apply {
            isFocusable = false
            background = shape(0xff1e2026.toInt(), 14).apply {
                setStroke(dp(1).coerceAtLeast(1), 0x26ffffff)
            }
        }
        tvSearchBar = searchBar
        val glass = ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            setColorFilter(muted)
            pad(10, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        searchBar.addView(glass, dp(40), dp(48))
        search = EditText(this).apply {
            hint = tr("Rechercher un titre, genre, acteur, 4K…")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 15.5f
            setTextColor(paper)
            setHintTextColor(muted)
            background = null
            pad(4, 0)
            minHeight = dp(48)
            setText(term)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            enableTvKeyboard(imeAction = EditorInfo.IME_ACTION_SEARCH, onAction = { focusFirstListItem() })
            onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
                searchBar.background = shape(if (hasFocus) 0xFF23252D.toInt() else 0xff1e2026.toInt(), 14).apply {
                    setStroke(if (hasFocus) dp(3).coerceAtLeast(3) else dp(1).coerceAtLeast(1), if (hasFocus) coral else 0x26ffffff)
                }
            }
            val prevKey = { view: View, keyCode: Int, event: KeyEvent ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    val target = when {
                        selector.visibility == View.VISIBLE -> playlist
                        groupButton.visibility == View.VISIBLE -> groupButton
                        quickFilterScroll.visibility == View.VISIBLE -> quickFilterRow.findFirstFocusable()
                        else -> null
                    }
                    if (target != null && target.visibility == View.VISIBLE) {
                        target.requestFocus()
                        true
                    } else {
                        focusFirstListItem()
                        true
                    }
                } else false
            }
            setOnKeyListener { v, keyCode, event ->
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (event.action == KeyEvent.ACTION_DOWN) event.repeatCount == 0
                        else if (event.action == KeyEvent.ACTION_UP) { v.showTvKeyboard(); true }
                        else false
                    }
                    else -> prevKey(v, keyCode, event)
                }
            }
        }
        searchBar.addView(search, weight())
        clearSearch = action("✕") {
            search.setText("")
            search.requestFocus()
        }.apply {
            setTextColor(muted)
            pad(12, 0)
            surface(0x00000000, 14)
            contentDescription = tr("Effacer la recherche")
            visibility = if (term.isEmpty()) View.GONE else View.VISIBLE
        }
        searchBar.addView(clearSearch, LinearLayout.LayoutParams(-2, dp(48)))
        val speechIntent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        if (speechIntent.resolveActivity(packageManager) != null) {
            val voiceBtn = action("🎙") { startVoiceSearch() }.apply {
                setTextColor(coral)
                pad(12, 0)
                surface(0x00000000, 14)
                contentDescription = tr("Recherche vocale")
                tooltipText = tr("Recherche vocale")
            }
            searchBar.addView(voiceBtn, LinearLayout.LayoutParams(-2, dp(48)))
        }

        val topRow = row().apply {
            clipChildren = false
            clipToPadding = false
            addView(heading, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(18) })
            addView(searchBar, weight())
            addView(clearHistory, LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(12) })
        }
        toolbar.addView(topRow, LinearLayout.LayoutParams(-1, -2))

        categoryRow = row().apply { visibility = View.GONE }
        categories = Category.entries.map { item ->
            action(item.label) {}.apply { visibility = View.GONE; categoryRow.addView(this) }
        }

        selector = row().apply { clipChildren = false }
        playlist = action(tr("Toutes les sources")) { chooseSource() }.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            maxWidth = dp(196)
            ellipsize = TextUtils.TruncateAt.END
            setCompoundDrawablesWithIntrinsicBounds(0, 0, R.drawable.ic_chevron, 0)
            compoundDrawablePadding = dp(6)
        }
        selector.addView(playlist, LinearLayout.LayoutParams(-2, dp(48)))
        sync = iconButton(R.drawable.ic_refresh, tr("Actualiser la playlist")) {
            syncActiveTabSources()
        }
        selector.addView(sync, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(Spacing.SM) })

        groupButton = action(tr("Catégories")) { chooseGroup() }.apply {
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_filter, 0, R.drawable.ic_chevron, 0)
            compoundDrawablePadding = dp(Spacing.SM)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            maxWidth = dp(216)
            ellipsize = TextUtils.TruncateAt.END
        }

        val sortBtn = action(sortOrder.label) { chooseSort() }.apply {
            isSingleLine = true
            maxWidth = dp(170)
            ellipsize = TextUtils.TruncateAt.END
            setCompoundDrawablesWithIntrinsicBounds(0, 0, R.drawable.ic_chevron, 0)
            compoundDrawablePadding = dp(6)
        }
        sortButton = sortBtn

        val viewBtn = action(if (tvGridMode) tr("Liste") else tr("Grille")) {
            tvGridMode = !tvGridMode
            preferences.edit().putBoolean("tvGridMode", tvGridMode).apply()
            syncTvListViewMode()
            refresh()
        }.apply {
            isSingleLine = true
            pad(12, 0)
        }
        viewModeButton = viewBtn

        val infoRow = row().apply {
            clipChildren = false
            clipToPadding = false
            minimumHeight = dp(48)
            addView(selector, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            addView(groupButton, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) })
            addView(sortBtn, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) })
            addView(viewBtn, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(10) })
            resultCount = label("", 13f, muted).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                fontFeatureSettings = "tnum"
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                setPadding(dp(4), 0, dp(12), 0)
            }
            addView(resultCount, LinearLayout.LayoutParams(0, -2, 1f))
            val posterSwitch = Switch(this@MainActivity).apply {
                text = tr("Affiches")
                textSize = 13f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                contentDescription = tr("Charger les affiches")
                minHeight = dp(48)
                switchPadding = dp(Spacing.SM)
                isChecked = loadPosters
                tvFocusRing(10, 1.03f)
                setOnCheckedChangeListener { _, enabled ->
                    loadPosters = enabled
                    preferences.edit().putBoolean("loadPosters", enabled).apply()
                    if (enabled) recoverPosterMetadata() else {
                        posters.cancelAll()
                        posterToken?.cancel()
                        recovering?.cancel(true)
                    }
                    films.notifyDataSetChanged()
                    tvGridAdapter?.notifyDataSetChanged()
                }
            }
            addView(posterSwitch)
        }
        toolbar.addView(infoRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        quickFilterRow = row().apply { clipChildren = false }
        quickFilterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(4))
            visibility = View.GONE
            addView(quickFilterRow)
        }
        toolbar.addView(quickFilterScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        return toolbar
    }

    private fun focusContentFromRail(): Boolean {
        if (page == Page.HOME) {
            home.focusPrimary()
            return true
        }
        val activeCount = if (tvMode && tvGridMode) tvGridAdapter?.count ?: 0 else films.count
        when {
            activeCount > 0 -> focusFirstListItem()
            emptyState.visibility == View.VISIBLE && emptyAction.visibility == View.VISIBLE ->
                emptyAction.post { emptyAction.requestFocus() }
            else -> search.post { search.requestFocus() }
        }
        return true
    }

    private fun firstFullyVisibleChild(container: ViewGroup): View? {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child != null && child.visibility == View.VISIBLE && child.top >= 0) return child
        }
        return container.getChildAt(0)
    }

    private fun focusFirstListItem() {
        search.hideTvKeyboard()
        val activeCount = if (tvMode && tvGridMode) tvGridAdapter?.count ?: 0 else films.count
        if (activeCount > 0) {
            if (tvMode && tvGridMode && tvGrid != null) {
                val g = tvGrid!!
                g.post {
                    if (g.childCount == 0 && activeCount > 0) g.setSelection(0)
                    g.post {
                        val first = firstFullyVisibleChild(g)
                        val target = if (first is ViewGroup) first.findFirstFocusable() else first
                        (target ?: g).requestFocus()
                    }
                }
            } else {
                list.post {
                    if (list.childCount == 0 && films.count > 0) list.setSelection(0)
                    list.post {
                        val first = firstFullyVisibleChild(list)
                        val target = if (first is ViewGroup) first.findFirstFocusable() else first
                        (target ?: list).requestFocus()
                    }
                }
            }
        } else if (emptyState.visibility == View.VISIBLE && emptyAction.visibility == View.VISIBLE) {
            emptyAction.post { emptyAction.requestFocus() }
        }
    }

    private fun isTvListScrolled(): Boolean {
        if (!tvMode || page == Page.HOME) return false
        val activeView: AbsListView = if (tvGridMode) (tvGrid ?: return false) else list
        return activeView.visibility == View.VISIBLE &&
            activeView.childCount > 0 &&
            activeView.firstVisiblePosition > 0
    }

    private fun tvContentListHasFocus(): Boolean =
        tvMode && page != Page.HOME && (list.hasFocus() || tvGrid?.hasFocus() == true)

    private fun scrollTvListToTop(focusSearch: Boolean) {
        search.hideTvKeyboard()
        list.setSelection(0)
        tvGrid?.setSelection(0)
        if (focusSearch) {
            search.post { search.requestFocus() }
        } else {
            focusFirstListItem()
        }
    }

    private fun focusTvListPosition(view: AbsListView, targetPos: Int) {
        view.setSelection(targetPos)
        view.post {
            val first = view.firstVisiblePosition
            val idx = targetPos - first
            val child = if (idx in 0 until view.childCount) view.getChildAt(idx) else firstFullyVisibleChild(view)
            val focusTarget = (child as? FilmRow)?.mainArea ?: (child as? ViewGroup)?.findFirstFocusable() ?: child
            (focusTarget ?: view).requestFocus()
        }
    }

    private fun handleTvListFastNavigation(event: KeyEvent): Boolean {
        if (!tvContentListHasFocus() || event.action != KeyEvent.ACTION_DOWN) return false
        val activeView: AbsListView = if (tvGridMode) (tvGrid ?: return false) else list
        val total = activeView.count
        if (total <= 0) return false
        var focusedIdx = -1
        for (i in 0 until activeView.childCount) {
            if (activeView.getChildAt(i)?.hasFocus() == true) {
                focusedIdx = i
                break
            }
        }
        if (focusedIdx < 0) return false
        val currentPos = activeView.firstVisiblePosition + focusedIdx
        val cols = if (tvGridMode) (tvGrid?.numColumns ?: 3).coerceAtLeast(1) else 1

        when (event.keyCode) {
            KeyEvent.KEYCODE_MOVE_HOME -> {
                scrollTvListToTop(focusSearch = true)
                return true
            }
            KeyEvent.KEYCODE_MOVE_END -> {
                focusTvListPosition(activeView, total - 1)
                return true
            }
            KeyEvent.KEYCODE_PAGE_UP -> {
                if (currentPos < cols) {
                    search.requestFocus()
                } else {
                    val targetPos = (currentPos - 8 * cols).coerceAtLeast(currentPos % cols)
                    focusTvListPosition(activeView, targetPos)
                }
                return true
            }
            KeyEvent.KEYCODE_PAGE_DOWN -> {
                if (currentPos < total - 1) {
                    val targetPos = (currentPos + 8 * cols).coerceAtMost(total - 1)
                    focusTvListPosition(activeView, targetPos)
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (event.repeatCount < 6 || currentPos < cols) return false
                val rowStride = when {
                    event.repeatCount >= 24 -> 25
                    event.repeatCount >= 14 -> 10
                    else -> 4
                }
                val targetPos = (currentPos - rowStride * cols).coerceAtLeast(currentPos % cols)
                focusTvListPosition(activeView, targetPos)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.repeatCount < 6 || currentPos >= total - 1) return false
                val rowStride = when {
                    event.repeatCount >= 24 -> 25
                    event.repeatCount >= 14 -> 10
                    else -> 4
                }
                val targetPos = (currentPos + rowStride * cols).coerceAtMost(total - 1)
                focusTvListPosition(activeView, targetPos)
                return true
            }
            else -> return false
        }
    }

    private fun syncTvListViewMode() {
        if (!tvMode) return
        val useGrid = tvGridMode && page != Page.HOME
        list.visibility = if (page == Page.HOME || useGrid) View.GONE else View.VISIBLE
        tvGrid?.visibility = if (useGrid) View.VISIBLE else View.GONE
        viewModeButton?.text = if (tvGridMode) tr("Liste") else tr("Grille")
    }

    private fun chooseSort() {
        val opts = SortOrder.entries
        showOptionSheet(tr("Trier par"), opts.map { it.label }, opts.indexOf(sortOrder)) { idx ->
            sortOrder = opts[idx]
            preferences.edit().putString("sortOrder", sortOrder.name).apply()
            sortButton?.text = sortOrder.label
            list.setSelection(0)
            tvGrid?.setSelection(0)
            refresh()
        }
    }

    @Suppress("DEPRECATION")
    private fun startVoiceSearch() {
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, tr("Rechercher un titre, genre, acteur, 4K…"))
        }
        try {
            startActivityForResult(intent, 14)
        } catch (_: Exception) {
            search.showTvKeyboard()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isBackKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0 && (shouldInterceptBack() || event.keyCode != KeyEvent.KEYCODE_BACK)) {
                    backDownHandled = true
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_UP && backDownHandled) {
                backDownHandled = false
                if (!event.isCanceled) {
                    handleBackNavigation()
                }
                return true
            }
        }
        if (handleTvListFastNavigation(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MENU -> {
                    if (tvMode && super.dispatchKeyEvent(event)) return true
                    settingsMenu()
                    return true
                }
                KeyEvent.KEYCODE_SEARCH -> {
                    if (page == Page.HOME) navigate(Page.LIBRARY)
                    if (tvMode) search.post { search.showTvKeyboard() } else search.requestFocus()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun recoverPosterMetadata() {
        posterToken?.cancel()
        val token = CancelToken()
        posterToken = token
        recovering = SourceRefresh.batches.submit {
            val pending = try { db.pendingPosters() } catch (_: Exception) { return@submit }
            for (source in pending) {
                if (token.cancelled || Thread.currentThread().isInterrupted || !preferences.getBoolean("loadPosters", true)) break
                try {
                    db.recoverPosters(source, token)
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
            syncActiveTabSources()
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
                    sourceId = SyncPlanning.remapSelectedSourceForCategory(syncCandidates(), sourceId, item.code)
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
        val controlsRow = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(Spacing.SM), 0, 0)
        }
        sortButton = action(sortOrder.label) { chooseSort() }.apply {
            setCompoundDrawablesWithIntrinsicBounds(0, 0, R.drawable.ic_chevron, 0)
            compoundDrawablePadding = dp(4)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            textSize = 13f
            pad(12, 0)
            minHeight = dp(40)
            minimumHeight = dp(40)
            pillSurface(panel, 0x22FFFFFF, 12)
        }
        controlsRow.addView(sortButton, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) })
        viewModeButton = action(if (mobileGridMode) tr("Liste") else tr("Grille")) {
            mobileGridMode = !mobileGridMode
            preferences.edit().putBoolean("mobileGridMode", mobileGridMode).apply()
            viewModeButton?.text = if (mobileGridMode) tr("Liste") else tr("Grille")
            list.setSelection(0)
            films.notifyDataSetChanged()
        }.apply {
            isSingleLine = true
            textSize = 13f
            pad(14, 0)
            minHeight = dp(40)
            minimumHeight = dp(40)
            pillSurface(panel, 0x22FFFFFF, 12)
        }
        controlsRow.addView(viewModeButton, LinearLayout.LayoutParams(-2, dp(40)))
        header.addView(controlsRow, LinearLayout.LayoutParams(-1, -2))
        val info = row()
        resultCount = label("", 13f, muted).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        info.addView(resultCount)
        info.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))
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
                    posterToken?.cancel()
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
        if (tvMode) search.hideTvKeyboard()
        else (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
        val leavingHome = page == Page.HOME && destination != Page.HOME
        page = destination
        if (search.text.isNotEmpty()) search.setText("")
        handler.removeCallbacks(delayed)
        fadeInList = leavingHome
        list.setSelection(0)
        showPage()
        refresh()
        if (tvMode && destination == Page.HOME && tvRail?.hasFocus() != true) {
            home.post { home.focusPrimary() }
        }
    }

    private fun shouldInterceptBack(): Boolean =
        page != Page.HOME ||
            (tvMode && tvRail?.hasFocus() != true) ||
            search.text.isNotEmpty()

    private fun handleBackNavigation() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastBackHandledMs < 120L) return
        lastBackHandledMs = now
        if (!shouldInterceptBack()) {
            finish()
            return
        }
        stepBack()
    }

    private fun stepBack() {
        if (tvContentListHasFocus() && isTvListScrolled()) {
            scrollTvListToTop(focusSearch = true)
            syncBackCallback()
            return
        }
        if (page != Page.HOME && search.text.isNotEmpty()) {
            search.setText("")
            if (tvMode) search.hideTvKeyboard()
            syncBackCallback()
            return
        }
        if (page == Page.LIBRARY && group.isNotEmpty()) {
            selectGroup(group.substringBeforeLast(" › ", ""))
            return
        }
        if (page == Page.LIBRARY && sourceId != null) {
            openLibrary(null)
            return
        }
        if (tvMode && tvRail?.hasFocus() != true) {
            search.hideTvKeyboard()
            tvRail?.focusSelected()
            syncBackCallback()
            return
        }
        if (page != Page.HOME) {
            val railHadFocus = tvMode && tvRail?.hasFocus() == true
            navigate(Page.HOME)
            if (railHadFocus) tvRail?.focusSelected()
        }
    }

    @Suppress("DEPRECATION")
    @Deprecated("Legacy Android back navigation")
    override fun onBackPressed() {
        if (!shouldInterceptBack()) {
            super.onBackPressed()
        } else {
            handleBackNavigation()
        }
    }

    private fun syncBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return
        val shouldIntercept = shouldInterceptBack()
        if (shouldIntercept && backCallback == null) {
            backCallback = OnBackInvokedCallback { handleBackNavigation() }.also {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        } else if (!shouldIntercept && backCallback != null) {
            backCallback?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
            backCallback = null
        }
    }

    private fun showPage() {
        syncBackCallback()
        home.visibility = if (page == Page.HOME) View.VISIBLE else View.GONE
        val pane = tvLibraryPane
        if (page == Page.HOME) {
            if (pane != null) {
                pane.animate().cancel()
                pane.alpha = 1f
                pane.visibility = View.GONE
            }
            list.animate().cancel()
            list.alpha = 1f
            list.visibility = View.GONE
            tvGrid?.visibility = View.GONE
            emptyState.visibility = View.GONE
        } else {
            if (pane != null) pane.visibility = View.VISIBLE
            if (tvMode) {
                syncTvListViewMode()
            } else {
                list.visibility = View.VISIBLE
            }
            if (fadeInList) {
                list.animate().cancel()
                list.alpha = 0f
            } else if (list.alpha < 1f) {
                list.alpha = 1f
            }
        }
        heading.text = if (page == Page.LIBRARY && category != Category.ALL) category.label else page.label
        heading.visibility = if (tvMode) View.VISIBLE else if (typing || landscape) View.GONE else View.VISIBLE
        val library = page == Page.LIBRARY
        selector.visibility = if (library && (tvMode || !typing) && sources.isNotEmpty()) View.VISIBLE else View.GONE
        groupButton.visibility = if (library && (tvMode || !typing)) View.VISIBLE else View.GONE
        if (!library || (!tvMode && typing)) quickFilterScroll.visibility = View.GONE
        groupButton.text = InterfaceLanguage.path(group).ifEmpty { tr("Catégories") }
        clearHistory.visibility = if (page == Page.RECENT && (tvMode || !typing)) View.VISIBLE else View.GONE
        val baseSourceLabel = selected?.let { InterfaceLanguage.sourceName(it.name) } ?: tr("Toutes les sources")
        val activeTargets = refreshTargetsForActiveTab()
        sync.visibility = if (library && activeTargets.isNotEmpty()) View.VISIBLE else View.GONE
        sync.isEnabled = !busy
        sync.alpha = if (busy) 0.5f else 1f
        val updating = syncActive && (syncing == null || syncing == sourceId)
        playlist.text = if (updating) {
            syncPercent?.let { "${tr("Actualisation…")} ${tr("{0} %", it)}" } ?: tr("Actualisation…")
        } else {
            baseSourceLabel
        }
        val refreshContextLabel = when {
            selected != null -> baseSourceLabel
            category != Category.ALL -> category.label
            else -> baseSourceLabel
        }
        sync.contentDescription = if (updating) tr("Actualisation en cours") else "${tr("Actualiser")} · $refreshContextLabel"
        sync.tooltipText = sync.contentDescription
        categoryRow.visibility = View.GONE
        categories.forEachIndexed { i, tab ->
            tab.isSelected = Category.entries[i] == category
            tab.setTextColor(if (tab.isSelected) coral else muted)
            tab.surface(if (tab.isSelected) 0xff372825.toInt() else ink, 5)
            tab.setTypeface(null, if (tab.isSelected) Typeface.BOLD else Typeface.NORMAL)
        }
        if (tvMode) {
            tvRail?.updateSelection(page, category)
        } else {
            if (library) navigation.selectCategory(category) else navigation.select(page)
        }
    }

    private fun syncCandidates(): List<SyncTargetCandidate> =
        sources.map { src ->
            SyncTargetCandidate(
                id = src.id,
                uri = src.uri.toString(),
                kind = src.kind,
                refreshable = src.refreshable,
                presentCategories = sourceCategories[src.id].orEmpty()
            )
        }

    private fun refreshTargetsForActiveTab(): List<Source> {
        val activeCategoryCode = if (page == Page.LIBRARY) category.code else 0
        val activeSourceId = if (page == Page.LIBRARY) sourceId else null
        val ids = SyncPlanning.selectRefreshIds(syncCandidates(), activeCategoryCode, activeSourceId)
        if (ids.isEmpty()) return emptyList()
        val byId = sources.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    private fun chooseSource() {
        val visibleIds = SyncPlanning.filterChoicesForCategory(syncCandidates(), category.code).toSet()
        val choices = sources.filter { it.id in visibleIds }
        val options = listOf(tr("Toutes les sources")) + choices.map { InterfaceLanguage.sourceName(it.name) }
        showOptionSheet(tr("Source"), options, choices.indexOfFirst { it.id == sourceId } + 1) { i ->
            sourceId = choices.getOrNull(i - 1)?.id
            group = ""
            list.setSelection(0)
            tvGrid?.setSelection(0)
            showPage()
            refresh()
        }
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
        val loading = loadingSheet(tr("Catégories"), tr("Chargement des catégories…"))
        dbReads.execute {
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

    private fun reloadSources(metadataOnly: Boolean = false) {
        val previousSource = sourceId
        val previousCategory = category
        val previousGroup = group
        dbReads.execute {
            val loaded = runCatching { db.sources() }.getOrNull()
            val loadedCategories = runCatching { db.sourceCategories() }.getOrNull()
            val groupMissing = !metadataOnly && previousGroup.isNotEmpty() && runCatching {
                db.groups(previousSource, previousCategory).none { it == previousGroup || it.startsWith("$previousGroup › ") }
            }.getOrDefault(false)
            runOnUiThread {
                if (!available) return@runOnUiThread
                if (loaded != null) {
                    if (!metadataOnly && loaded != sources) quickFilterCache.clear()
                    sources = loaded
                    if (loadedCategories != null) sourceCategories = loadedCategories
                    if (groupMissing && sourceId == previousSource && category == previousCategory && group == previousGroup) group = ""
                    if (sourceId != null && selected == null) { sourceId = null; group = "" }
                    if (page == Page.LIBRARY && sourceId != null && category != Category.ALL) {
                        sourceId = SyncPlanning.remapSelectedSourceForCategory(syncCandidates(), sourceId, category.code)
                    }
                }
                showPage()
                if (!metadataOnly) refresh()
            }
        }
    }

    override fun onDestroy() {
        generation++
        previewGeneration++
        pendingPreview?.let(handler::removeCallbacks)
        handler.removeCallbacks(delayed)
        handler.removeCallbacks(showLoader)
        setupServer?.stop()
        setupServer = null
        posters.close()
        posterToken?.cancel()
        refreshes.cancel()
        infoLoader.shutdownNow()
        dbReads.shutdown()
        netReads.shutdownNow()
        films.changeCursor(null)
        tvGridAdapter?.changeCursor(null)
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
        when {
            item.episodes -> chooseEpisode(item)
            item.category == Category.MOVIES -> showMovieDetail(item)
            item.category == Category.LIVE -> openLiveChannel(item)
            else -> play(item.url, item.name, item.url, item.xtream, item.source)
        }
    }

    private fun openLiveChannel(item: Title) {
        val favoritesOnly = page == Page.FAVORITES
        dbReads.execute {
            val channels = runCatching { db.liveChannelsFor(item, limit = 120, favoritesOnly = favoritesOnly) }.getOrDefault(emptyList())
            val idx = channels.indexOfFirst { it.url == item.url }
            runOnUiThread {
                if (!available) return@runOnUiThread
                if (idx >= 0 && channels.size > 1) {
                    play(
                        url = item.url,
                        title = item.name,
                        history = item.url,
                        xtream = item.xtream,
                        source = item.source,
                        channelUrls = ArrayList(channels.map { it.url }),
                        channelTitles = ArrayList(channels.map { it.name }),
                        channelIndex = idx,
                        isLive = true
                    )
                } else {
                    play(item.url, item.name, item.url, item.xtream, item.source, isLive = true)
                }
            }
        }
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
        val order = sortOrder
        dbReads.execute {
            if (generation != token) return@execute
            val start = android.os.SystemClock.elapsedRealtime()
            if (section == Page.HOME) {
                var homeError: String? = null
                val feed = try {
                    db.home()
                } catch (e: Exception) {
                    homeError = e.javaClass.simpleName
                    null
                }
                if (android.util.Log.isLoggable("TrameTiming", android.util.Log.DEBUG)) {
                    android.util.Log.d("TrameTiming", "Home ${android.os.SystemClock.elapsedRealtime() - start}ms")
                }
                if (tvMode && feed != null) {
                    TvWatchNext.syncAsync(applicationContext)
                }
                runOnUiThread {
                    if (available && token == generation) {
                        handler.removeCallbacks(showLoader)
                        contentLoader.visibility = View.GONE
                        home.render(feed, homeError)
                    }
                }
                return@execute
            }
            var listError: String? = null
            val cursor = try {
                db.list(section, term, id, type, genre, order).also { c ->
                    try { c.count } catch (e: Exception) { c.close(); throw e }
                }
            } catch (e: Exception) {
                listError = e.javaClass.simpleName
                null
            }
            if (android.util.Log.isLoggable("TrameTiming", android.util.Log.DEBUG)) {
                android.util.Log.d("TrameTiming", "List ${cursor?.count} rows ${android.os.SystemClock.elapsedRealtime() - start}ms")
            }
            if (generation != token) { cursor?.close(); return@execute }
            val chips = if (library && cursor != null) {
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
                    cursor == null -> if (!listError.isNullOrBlank()) "${tr("Impossible de lire la bibliothèque.")} ($listError)" else tr("Impossible de lire la bibliothèque.")
                    count > 0 -> "$count " + if (count == 1) tr("titre") else tr("titres")
                    term.isNotBlank() || genre.isNotEmpty() || type != Category.ALL -> tr("Aucun résultat")
                    section == Page.FAVORITES -> tr("Aucun favori")
                    section == Page.RECENT -> tr("Aucune lecture récente")
                    else -> tr("Aucun titre")
                }
                var savedFocusPos = -1
                var savedFocusTop = 0
                var savedHeartFocused = false
                if (tvMode && list.hasFocus()) {
                    for (i in 0 until list.childCount) {
                        val child = list.getChildAt(i)
                        if (child != null && child.hasFocus()) {
                            savedFocusPos = list.firstVisiblePosition + i
                            savedFocusTop = child.top
                            savedHeartFocused = (child as? FilmRow)?.heart?.hasFocus() == true
                            break
                        }
                    }
                }
                if (tvMode && tvGridMode) {
                    films.changeCursor(null)
                    tvGridAdapter?.changeCursor(cursor)
                } else {
                    tvGridAdapter?.changeCursor(null)
                    films.changeCursor(cursor)
                }
                val showEmpty = cursor != null && count == 0 && term.isBlank() && genre.isEmpty() && type == Category.ALL && !typing
                if (showEmpty) {
                    when (section) {
                        Page.FAVORITES -> {
                            emptyIcon.setImageResource(R.drawable.ic_heart)
                            emptyTitle.text = tr("Aucun favori")
                            emptyHint.text = tr("Appuyez sur le cœur d’un titre pour le retrouver ici.")
                            emptyAction.visibility = View.GONE
                        }
                        Page.RECENT -> {
                            emptyIcon.setImageResource(R.drawable.ic_history)
                            emptyTitle.text = tr("Aucune lecture récente")
                            emptyHint.text = tr("Vos films, séries et chaînes regardés apparaîtront ici.")
                            emptyAction.visibility = View.GONE
                        }
                        else -> {
                            emptyIcon.setImageResource(R.drawable.ic_library)
                            emptyTitle.text = tr("Aucun titre")
                            emptyHint.text = tr("Scanner un QR code pour saisir Xtream ou M3U")
                            emptyAction.visibility = View.VISIBLE
                        }
                    }
                    emptyState.visibility = View.VISIBLE
                    tvPreview?.apply {
                        clear()
                        visibility = View.GONE
                    }
                } else {
                    emptyState.visibility = View.GONE
                    if (tvMode) {
                        tvPreview?.visibility = if (count > 0) View.VISIBLE else View.GONE
                        if (count == 0) {
                            tvPreview?.clear()
                        } else if (cursor != null) {
                            val previewIndex = if (savedFocusPos >= 0) savedFocusPos.coerceIn(0, count - 1) else 0
                            if (cursor.moveToPosition(previewIndex)) {
                                updateTvPreview(Title.read(cursor))
                            }
                        }
                    }
                }
                if (savedFocusPos >= 0) {
                    if (count > 0) {
                        val targetPos = savedFocusPos.coerceIn(0, count - 1)
                        list.setSelectionFromTop(targetPos, savedFocusTop)
                        list.post {
                            val first = list.firstVisiblePosition
                            val row = list.getChildAt((targetPos - first).coerceIn(0, (list.childCount - 1).coerceAtLeast(0))) as? FilmRow
                            val targetView = if (savedHeartFocused) row?.heart else row?.mainArea
                            (targetView ?: row?.mainArea ?: list).requestFocus()
                        }
                    } else if (showEmpty && emptyAction.visibility == View.VISIBLE) {
                        emptyAction.post { emptyAction.requestFocus() }
                    } else {
                        tvRail?.focusSelected()
                    }
                }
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
        val mainArea: LinearLayout? = if (tvMode) context.row() else null
        var boundItem: Title? = null
        init {
            gravity = Gravity.CENTER_VERTICAL
            posterBox.background = shape(panel, 4)
            posterBox.clipToOutline = true
            posterBox.addView(poster, FrameLayout.LayoutParams(-1, -1))
            progressTrack.setBackgroundColor(0x73000000)
            progressFill.setBackgroundColor(coral)
            progressTrack.addView(progressFill, FrameLayout.LayoutParams(0, -1))
            progressTrack.visibility = View.GONE
            posterBox.addView(progressTrack, FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM))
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
            if (tvMode && mainArea != null) {
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                setPadding(dp(28), dp(5), dp(14), dp(5))
                clipChildren = false
                clipToPadding = false
                mainArea.id = View.generateViewId()
                mainArea.minimumHeight = dp(68)
                mainArea.pad(12, 10)
                mainArea.isFocusable = true
                mainArea.isClickable = true
                mainArea.pillSurface(0xFF15161B.toInt(), 0x16FFFFFF, 12)
                mainArea.tvFocusRing(12, 1.015f)
                val prevMainFocus = mainArea.onFocusChangeListener
                mainArea.onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                    prevMainFocus?.onFocusChange(v, hasFocus)
                    if (hasFocus) boundItem?.let { updateTvPreview(it) }
                }
                mainArea.addView(posterBox, dp(86), dp(48))
                mainArea.addView(words, weight())
                addView(mainArea, weight())
                heart.id = View.generateViewId()
                heart.pillSurface(0xFF15161B.toInt(), 0x16FFFFFF, 12)
                heart.tvFocusRing(12, 1.06f)
                val prevHeartFocus = heart.onFocusChangeListener
                heart.onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                    prevHeartFocus?.onFocusChange(v, hasFocus)
                    if (hasFocus) boundItem?.let { updateTvPreview(it) }
                }
                mainArea.nextFocusRightId = heart.id
                heart.nextFocusLeftId = mainArea.id
                addView(heart, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(10) })
            } else {
                pad(Spacing.LG, Spacing.SM)
                minimumHeight = dp(68)
                isFocusable = true
                surface(ink, 10)
                tvFocusRing(10, 1.01f)
                addView(posterBox, dp(64), dp(40))
                addView(words, weight())
                heart.surface(ink, 5)
                addView(heart, dp(48), dp(48))
            }
        }
    }

    private inner class FilmAdapter : CursorAdapter(this@MainActivity, null, 0) {
        private val useMobileGrid get() = !tvMode && mobileGridMode
        private val gridCols get() = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 4 else 3

        override fun getViewTypeCount(): Int = 2
        override fun getItemViewType(position: Int): Int = if (useMobileGrid) 1 else 0

        override fun getCount(): Int {
            val total = super.getCount()
            if (!useMobileGrid) return total
            val cols = gridCols
            return if (total == 0) 0 else (total + cols - 1) / cols
        }

        override fun getItemId(position: Int): Long =
            if (useMobileGrid) position.toLong() else super.getItemId(position)

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            if (!useMobileGrid) return super.getView(position, convertView, parent)
            val cols = gridCols
            val rowView = (convertView as? LinearLayout)?.takeIf { it.tag == "grid-row-$cols" }
                ?: LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    tag = "grid-row-$cols"
                    setPadding(dp(Spacing.LG), dp(5), dp(Spacing.LG), dp(5))
                    clipChildren = false
                    clipToPadding = false
                    repeat(cols) { idx ->
                        val cell = FilmGridCell()
                        addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply {
                            if (idx < cols - 1) marginEnd = dp(10)
                        })
                    }
                }
            val cur = cursor ?: return rowView
            val total = cur.count
            for (slot in 0 until cols) {
                val cell = rowView.getChildAt(slot) as FilmGridCell
                val itemIndex = position * cols + slot
                if (itemIndex < total && cur.moveToPosition(itemIndex)) {
                    cell.visibility = View.VISIBLE
                    bindGridCell(cell, Title.read(cur))
                } else {
                    posters.cancel(cell.poster)
                    cell.boundItem = null
                    cell.setOnClickListener(null)
                    cell.setOnLongClickListener(null)
                    cell.visibility = View.INVISIBLE
                }
            }
            return rowView
        }

        override fun newView(context: Context, cursor: Cursor, parent: ViewGroup): View = FilmRow()
        override fun bindView(view: View, context: Context, c: Cursor) = with(view as FilmRow) {
            val item = Title.read(c)
            boundItem = item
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
                val trackW = if (tvMode) dp(86) else dp(64)
                progressTrack.visibility = View.VISIBLE
                progressFill.layoutParams = (progressFill.layoutParams as FrameLayout.LayoutParams).apply {
                    width = (trackW * item.progress.coerceIn(0f, 1f)).toInt().coerceAtLeast(dp(4))
                }
            } else {
                progressTrack.visibility = View.GONE
            }
            heart.setImageResource(if (item.favorite) R.drawable.ic_heart_on else R.drawable.ic_heart)
            heart.imageTintList = ColorStateList.valueOf(if (item.favorite) coral else muted)
            heart.contentDescription = item.favoriteAction
            heart.tooltipText = heart.contentDescription
            heart.setOnClickListener { mutate { db.toggle(item.url) } }
            val clickTarget: View = mainArea ?: this
            clickTarget.setOnClickListener { open(item) }
            clickTarget.setOnLongClickListener { exploreTitle(item); true }
            if (tvMode) {
                clickTarget.setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                        (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO)
                    ) {
                        exploreTitle(item)
                        true
                    } else false
                }
            }
        }
    }

    private inner class FilmGridCell : LinearLayout(this@MainActivity) {
        val posterBox = FrameLayout(context)
        val poster = ImageView(context)
        val progressTrack = FrameLayout(context)
        val progressFill = View(context)
        val title = context.label("", 13f, paper, bold = true)
        val meta = context.label("", 11f, muted)
        var boundItem: Title? = null

        init {
            orientation = VERTICAL
            isFocusable = true
            isClickable = true
            pillSurface(0xFF15161B.toInt(), 0x16FFFFFF, 10)
            tvFocusRing(10, 1.03f)
            pad(6, 6)
            val prevFocus = onFocusChangeListener
            onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                prevFocus?.onFocusChange(v, hasFocus)
                if (hasFocus) boundItem?.let { updateTvPreview(it) }
            }
            posterBox.background = shape(panel, 6)
            posterBox.clipToOutline = true
            posterBox.addView(poster, FrameLayout.LayoutParams(-1, -1))
            progressTrack.setBackgroundColor(0x73000000)
            progressFill.setBackgroundColor(coral)
            progressTrack.addView(progressFill, FrameLayout.LayoutParams(0, -1))
            progressTrack.visibility = View.GONE
            posterBox.addView(progressTrack, FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM))
            addView(posterBox, LayoutParams(-1, dp(164)))
            title.isSingleLine = true
            title.ellipsize = TextUtils.TruncateAt.END
            title.setPadding(dp(2), dp(6), dp(2), 0)
            addView(title, LayoutParams(-1, -2))
            meta.isSingleLine = true
            meta.ellipsize = TextUtils.TruncateAt.END
            meta.setPadding(dp(2), dp(1), dp(2), dp(2))
            addView(meta, LayoutParams(-1, -2))
        }
    }

    private fun bindGridCell(cell: FilmGridCell, item: Title) = with(cell) {
        boundItem = item
        val isLive = item.category == Category.LIVE
        val targetH = dp(if (isLive) (if (tvMode) 92 else 68) else (if (tvMode) 164 else 146))
        val lp = posterBox.layoutParams as LinearLayout.LayoutParams
        if (lp.height != targetH) {
            lp.height = targetH
            posterBox.layoutParams = lp
        }
        title.text = item.name
        meta.text = buildList {
            if (item.year > 0) add(item.year.toString())
            if (item.rating > 0f) add("★ ${String.format(java.util.Locale.US, "%.1f", item.rating)}")
        }.joinToString(" · ").ifEmpty { item.subtitle }
        bindPoster(poster, item, 384)
        if (item.progress > 0f) {
            progressTrack.visibility = View.VISIBLE
            progressFill.layoutParams = (progressFill.layoutParams as FrameLayout.LayoutParams).apply {
                val widthBasis = if (tvMode) dp(120) else dp(96)
                width = (widthBasis * item.progress.coerceIn(0f, 1f)).toInt().coerceAtLeast(dp(4))
            }
        } else {
            progressTrack.visibility = View.GONE
        }
        setOnClickListener { open(item) }
        setOnLongClickListener { exploreTitle(item); true }
        setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO)
            ) {
                exploreTitle(item)
                true
            } else false
        }
    }

    private inner class FilmGridAdapter : CursorAdapter(this@MainActivity, null, 0) {
        override fun newView(context: Context, cursor: Cursor, parent: ViewGroup): View = FilmGridCell()
        override fun bindView(view: View, context: Context, c: Cursor) {
            bindGridCell(view as FilmGridCell, Title.read(c))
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
                if (tvMode) {
                    val prevFocus = onFocusChangeListener
                    onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                        prevFocus?.onFocusChange(v, hasFocus)
                        if (hasFocus) {
                            quickFilterScroll.smoothScrollTo(
                                (v.left - (quickFilterScroll.width - v.width) / 2).coerceAtLeast(0), 0
                            )
                        }
                    }
                }
            }
            quickFilterRow.addView(pill, LinearLayout.LayoutParams(-2, dp(48)).apply {
                if (index < chips.lastIndex) marginEnd = dp(8)
            })
        }
    }

    private fun loadTitleDetails(
        item: Title,
        allowNetwork: Boolean,
        onResult: (TitleDetails, Boolean) -> Unit
    ) {
        val mem = infoCache[item.url]
        val canFetchRemote = allowNetwork && item.xtream &&
            (item.category == Category.MOVIES || item.category == Category.SERIES || item.episodes)
        if (mem != null && (mem.remoteLoaded || !canFetchRemote)) {
            onResult(mem, false)
            return
        }
        infoLoader.execute {
            val facets = runCatching { db.facetsForTitle(item.url, null) }.getOrDefault(emptyList())
            val local = TitleInfo.fromLocal(item, facets)
            val cached = runCatching { db.cachedInfo(item.url) }.getOrNull()
            val initial = TitleInfo.merge(cached ?: mem, local)
            infoCache[item.url] = initial
            val shouldFetch = canFetchRemote && !initial.remoteLoaded
            runOnUiThread {
                if (available) onResult(initial, shouldFetch)
            }
            if (!shouldFetch) return@execute

            val remote = runCatching {
                if (item.episodes) {
                    val resolved = db.resolveUrl(item.url)
                    Catalog.fetchSeriesInfoOnly(applicationContext, Uri.parse(resolved))
                } else {
                    val login = db.sourceLoginForUrl(item.url)
                    val vodUrl = login?.let { TitleInfo.vodInfoUrl(it, item.url) }
                    vodUrl?.let { Catalog.fetchVodInfo(applicationContext, Uri.parse(it)) }
                }
            }.getOrNull()

            val merged = TitleInfo.merge(remote ?: TitleDetails(remoteLoaded = true), initial)
            infoCache[item.url] = merged
            runCatching { db.saveInfo(item.url, merged) }
            runOnUiThread {
                if (available) onResult(merged, false)
            }
        }
    }

    private fun updateTvPreview(item: Title) {
        val panel = tvPreview ?: return
        val token = ++previewGeneration
        pendingPreview?.let(handler::removeCallbacks)
        pendingPreview = null

        val cached = infoCache[item.url]
        val nowMs = System.currentTimeMillis()
        val cachedEpg = epgCache[item.url]?.takeIf { nowMs - it.first < 120_000L }?.second
        val canFetchRemote = item.xtream &&
            (item.category == Category.MOVIES || item.category == Category.SERIES || item.episodes)
        val canFetchEpg = item.xtream && item.category == Category.LIVE && cachedEpg == null

        if (cached != null) {
            panel.show(item, cached, loading = !cached.remoteLoaded && canFetchRemote, epg = cachedEpg)
            if ((cached.remoteLoaded || !canFetchRemote) && !canFetchEpg && !item.episodes) return
        } else {
            panel.show(item, TitleInfo.fromLocal(item, emptyList()), loading = canFetchRemote, epg = cachedEpg)
        }

        val task = Runnable {
            if (!available || token != previewGeneration) return@Runnable
            if (item.category == Category.LIVE && canFetchEpg) {
                infoLoader.execute {
                    val epg = runCatching {
                        val login = db.sourceLoginForUrl(item.url)
                        val epgUrl = login?.let { TitleInfo.shortEpgUrl(it, item.url) }
                        epgUrl?.let { Catalog.fetchShortEpg(applicationContext, Uri.parse(it)) }
                    }.getOrNull()
                    if (epg != null) epgCache[item.url] = System.currentTimeMillis() to epg
                    runOnUiThread {
                        if (available && token == previewGeneration) {
                            panel.show(item, infoCache[item.url] ?: TitleInfo.fromLocal(item, emptyList()), loading = false, epg = epg)
                        }
                    }
                }
                return@Runnable
            }
            var lastEp: EpisodeProgress? = null
            if (item.episodes) {
                infoLoader.execute {
                    lastEp = runCatching { db.lastEpisodeForSeries(item.url) }.getOrNull()
                    runOnUiThread {
                        if (available && token == previewGeneration && lastEp != null) {
                            panel.show(item, infoCache[item.url] ?: TitleInfo.fromLocal(item, emptyList()), loading = !((infoCache[item.url]?.remoteLoaded) == true) && canFetchRemote, lastEpisode = lastEp)
                        }
                    }
                }
            }
            loadTitleDetails(item, allowNetwork = true) { details, stillLoading ->
                if (available && token == previewGeneration) {
                    panel.show(item, details, loading = stillLoading, epg = cachedEpg, lastEpisode = lastEp)
                }
            }
        }
        pendingPreview = task
        handler.postDelayed(task, 220)
    }

    private fun openTrailer(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, tr("Impossible d’ouvrir la bande-annonce."), Toast.LENGTH_SHORT).show()
        }
    }

    private fun addSimilarRail(container: LinearLayout, dialog: Dialog, sourceItem: Title, similar: List<Title>) {
        if (similar.isEmpty()) return
        container.addView(label(tr("Titres similaires").uppercase(InterfaceLanguage.locale), 10.5f, coral, bold = true).apply {
            letterSpacing = 0.12f
            setPadding(dp(20), dp(14), dp(20), dp(8))
        })
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
        }
        val strip = row().apply {
            setPadding(dp(20), dp(2), dp(20), dp(14))
            clipChildren = false
        }
        for ((idx, sim) in similar.withIndex()) {
            val card = column().apply {
                pillSurface(0xFF111217.toInt(), 0x1AFFFFFF, 10)
                tvFocusRing(10, 1.04f)
                pad(6, 6)
                isClickable = true
                setOnClickListener {
                    dialog.dismiss()
                    open(sim)
                }
            }
            val img = ImageView(this)
            bindPoster(img, sim, 256)
            val frame = FrameLayout(this).apply {
                background = shape(panel, 6)
                clipToOutline = true
                addView(img, FrameLayout.LayoutParams(-1, -1))
            }
            card.addView(frame, LinearLayout.LayoutParams(dp(84), dp(120)))
            card.addView(label(sim.name, 11.5f, paper, bold = true).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(2), dp(5), dp(2), 0)
            }, LinearLayout.LayoutParams(dp(84), -2))
            strip.addView(card, LinearLayout.LayoutParams(-2, -2).apply {
                if (idx < similar.lastIndex) marginEnd = dp(10)
            })
        }
        scroller.addView(strip)
        container.addView(scroller, LinearLayout.LayoutParams(-1, -2))
    }

    private fun showMovieDetail(item: Title) {
        var favoriteState = item.favorite
        trameDialog(
            title = item.name,
            subtitle = item.subtitle,
            maxWidthDp = if (tvMode) 700 else 420,
            fixedHeightRatio = 0f
        ) { dialog ->
            val outer = if (tvMode) {
                row().apply {
                    gravity = Gravity.TOP
                    setPadding(dp(22), dp(18), dp(22), dp(22))
                    clipChildren = false
                    clipToPadding = false
                }
            } else {
                column().apply {
                    setPadding(dp(20), dp(16), dp(20), dp(20))
                    clipChildren = false
                    clipToPadding = false
                }
            }

            val isEdition = editions.any { it.url == item.url }
            val posterW = if (tvMode) (if (isEdition) 204 else 148) else (if (isEdition) 220 else 120)
            val posterH = if (tvMode) (if (isEdition) 118 else 222) else (if (isEdition) 124 else 180)
            val posterImg = ImageView(this@MainActivity).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            bindPoster(posterImg, item, 640)
            val posterFrame = FrameLayout(this@MainActivity).apply {
                background = shape(ink, 12).apply {
                    setStroke(dp(1).coerceAtLeast(1), 0x22FFFFFF)
                }
                clipToOutline = true
                addView(posterImg, FrameLayout.LayoutParams(-1, -1))
                if (item.progress > 0f) {
                    val track = row().apply {
                        weightSum = 1000f
                        setBackgroundColor(0x73000000)
                        val permille = (item.progress.coerceIn(0.03f, 1f) * 1000f)
                        addView(View(this@MainActivity).apply { setBackgroundColor(coral) }, LinearLayout.LayoutParams(0, -1, permille))
                        addView(View(this@MainActivity), LinearLayout.LayoutParams(0, -1, 1000f - permille))
                    }
                    addView(track, FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM))
                }
            }
            if (tvMode) {
                outer.addView(posterFrame, LinearLayout.LayoutParams(dp(posterW), dp(posterH)).apply {
                    marginEnd = dp(22)
                })
            } else {
                outer.addView(posterFrame, LinearLayout.LayoutParams(dp(posterW), dp(posterH)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(14)
                })
            }

            val infoCol = column().apply {
                clipChildren = false
                clipToPadding = false
            }

            val metaLine = label("", 12.5f, 0xE0FFB199.toInt(), bold = true).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(6))
                visibility = View.GONE
            }
            infoCol.addView(metaLine, LinearLayout.LayoutParams(-1, -2))

            val genresLine = label("", 12.5f, muted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(10))
                visibility = View.GONE
            }
            infoCol.addView(genresLine, LinearLayout.LayoutParams(-1, -2))

            if (item.progress > 0f && item.remainingLabel.isNotEmpty()) {
                infoCol.addView(label(item.remainingLabel, 12.5f, coral, bold = true).apply {
                    setPadding(0, 0, 0, dp(10))
                })
            }

            infoCol.addView(label(tr("Résumé").uppercase(InterfaceLanguage.locale), 10.5f, coral, bold = true).apply {
                letterSpacing = 0.12f
                setPadding(0, 0, 0, dp(4))
            })

            val plotText = label(item.plot ?: tr("Chargement du résumé…"), 14f, if (item.plot != null) 0xECF6F3F0.toInt() else muted).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                maxLines = if (tvMode) 6 else 8
                ellipsize = TextUtils.TruncateAt.END
                if (item.plot == null) setTypeface(null, Typeface.ITALIC)
            }
            infoCol.addView(plotText, LinearLayout.LayoutParams(-1, -2))

            val directorLine = label("", 12.5f, muted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(10), 0, 0)
                visibility = View.GONE
            }
            infoCol.addView(directorLine, LinearLayout.LayoutParams(-1, -2))

            val castLine = label("", 12.5f, muted).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
                visibility = View.GONE
            }
            infoCol.addView(castLine, LinearLayout.LayoutParams(-1, -2))

            val actionsRow = row().apply {
                clipChildren = false
                clipToPadding = false
                setPadding(0, dp(18), 0, 0)
            }
            val playLabel = if (item.progress > 0f) tr("Reprendre") else tr("Regarder")
            val playBtn = primaryCta(playLabel) {
                dialog.dismiss()
                play(item.url, item.name, item.url, item.xtream, item.source)
            }.apply {
                val icon = context.getDrawable(R.drawable.ic_play)!!.mutate().apply {
                    setTint(ink)
                    setBounds(0, 0, dp(15), dp(15))
                }
                setCompoundDrawables(icon, null, null, null)
                compoundDrawablePadding = dp(Spacing.SM)
            }
            actionsRow.addView(playBtn, LinearLayout.LayoutParams(-2, dp(48)))

            val favBtn = iconButton(
                if (favoriteState) R.drawable.ic_heart_on else R.drawable.ic_heart,
                item.favoriteAction
            ) {}
            favBtn.setOnClickListener {
                favoriteState = !favoriteState
                favBtn.setImageResource(if (favoriteState) R.drawable.ic_heart_on else R.drawable.ic_heart)
                favBtn.imageTintList = ColorStateList.valueOf(if (favoriteState) coral else muted)
                mutate { db.toggle(item.url) }
            }
            actionsRow.addView(favBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                marginStart = dp(10)
            })

            val moreBtn = secondaryCta(tr("Plus d’options")) {
                dialog.dismiss()
                exploreTitle(item)
            }
            actionsRow.addView(moreBtn, LinearLayout.LayoutParams(-2, dp(48)).apply {
                marginStart = dp(10)
            })

            var trailerUrl: String? = null
            val trailerBtn = secondaryCta(tr("Bande-annonce")) {
                trailerUrl?.let { openTrailer(it) }
            }.apply {
                setTextColor(coral)
                visibility = View.GONE
            }
            actionsRow.addView(trailerBtn, LinearLayout.LayoutParams(-2, dp(48)).apply {
                marginStart = dp(10)
            })

            infoCol.addView(actionsRow, LinearLayout.LayoutParams(-1, -2))
            val detailScrollContent = column().apply {
                clipChildren = false
                clipToPadding = false
            }
            if (tvMode) {
                outer.addView(infoCol, weight())
                detailScrollContent.addView(outer, LinearLayout.LayoutParams(-1, -2))
            } else {
                outer.addView(infoCol, LinearLayout.LayoutParams(-1, -2))
                detailScrollContent.addView(outer, LinearLayout.LayoutParams(-1, -2))
            }
            val similarContainer = column().apply {
                clipChildren = false
                clipToPadding = false
            }
            detailScrollContent.addView(similarContainer, LinearLayout.LayoutParams(-1, -2))
            addView(ScrollView(this@MainActivity).apply {
                isVerticalScrollBarEnabled = false
                clipChildren = false
                clipToPadding = false
                addView(detailScrollContent)
            }, LinearLayout.LayoutParams(-1, -2))

            dialog.setOnDismissListener { posters.cancel(posterImg) }

            dbReads.execute {
                val similar = runCatching { db.similarTitles(item, limit = 6) }.getOrDefault(emptyList())
                runOnUiThread {
                    if (available && dialog.isShowing && similar.isNotEmpty()) {
                        addSimilarRail(similarContainer, dialog, item, similar)
                    }
                }
            }

            loadTitleDetails(item, allowNetwork = true) { details, stillLoading ->
                if (!dialog.isShowing) return@loadTitleDetails
                if (!details.trailer.isNullOrBlank()) {
                    trailerUrl = details.trailer
                    trailerBtn.visibility = View.VISIBLE
                }
                val parts = buildList {
                    details.year?.let { add(it) }
                    details.rating?.let { add("★ $it") }
                    details.duration?.let { add(it) }
                }
                if (parts.isNotEmpty()) {
                    metaLine.text = parts.joinToString(" · ")
                    metaLine.visibility = View.VISIBLE
                }
                if (!details.genres.isNullOrBlank()) {
                    genresLine.text = details.genres
                    genresLine.visibility = View.VISIBLE
                }
                val plot = details.plot ?: item.plot
                when {
                    !plot.isNullOrBlank() -> {
                        plotText.text = plot
                        plotText.setTextColor(0xECF6F3F0.toInt())
                        plotText.typeface = Typeface.DEFAULT
                    }
                    stillLoading -> {
                        plotText.text = tr("Chargement du résumé…")
                        plotText.setTextColor(muted)
                        plotText.setTypeface(null, Typeface.ITALIC)
                    }
                    else -> {
                        plotText.text = tr("Aucun résumé disponible.")
                        plotText.setTextColor(muted)
                        plotText.setTypeface(null, Typeface.ITALIC)
                    }
                }
                if (!details.director.isNullOrBlank()) {
                    directorLine.text = "${tr("Réalisation")} : ${details.director}"
                    directorLine.visibility = View.VISIBLE
                }
                if (!details.cast.isNullOrBlank()) {
                    castLine.text = "${tr("Avec")} : ${details.cast}"
                    castLine.visibility = View.VISIBLE
                }
            }
        }.show()
    }

    private fun discoverEpisodes() {
        val cancel = CancelToken()
        val wait = loadingSheet(tr("Nouveaux épisodes"), tr("À voir")) { cancel.cancel() }
        netReads.execute {
            var failures = 0
            val series = runCatching { db.members("Watchlist").filter { it.episodes } }.getOrElse {
                failures++
                emptyList()
            }
            val fresh = series.filter { item ->
                if (cancel.cancelled) return@execute
                runCatching {
                    val episodes = Catalog.seriesBundle(applicationContext, Uri.parse(db.resolveUrl(item.url)), cancel).episodes
                    val progress = db.episodeProgressForSeries(item.url)
                    episodes.indexOfLast { XtreamUrl.redact(it.url) in progress } < episodes.lastIndex
                }.getOrElse { failures++; false }
            }
            runOnUiThread {
                if (!available || !wait.isShowing) return@runOnUiThread
                wait.dismiss()
                val status = if (failures > 0) tr("Connexion impossible") + " · $failures" else tr("Nouveaux épisodes")
                if (fresh.isEmpty()) messageSheet(tr("Nouveaux épisodes"), if (failures > 0) status else tr("Aucun résultat"))
                else showOptionSheet(status, fresh.map { it.name }) { chooseEpisode(fresh[it]) }
            }
        }
    }

    private fun guide() {
        showGuide(db, netReads, {
            safeStartPicker(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 15)
        }) { channel, replay ->
            if (replay == null) openLiveChannel(channel)
            else play(replay, channel.name, channel.url, false, channel.source, replay = true)
        }
    }

    private fun promptValue(title: String, pin: Boolean = false, accept: (String) -> Unit) {
        val input = EditText(this).apply {
            isSingleLine = true
            filters = arrayOf(android.text.InputFilter.LengthFilter(if (pin) 8 else 48))
            if (pin) {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
        }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = input.text.toString().trim()
                if (pin && !value.matches(Regex("[0-9]{4,8}"))) showError(tr("PIN incorrect"))
                else if (value.isNotEmpty() && !value.startsWith("#")) accept(value)
            }.show()
    }

    private fun <T> readFamily(read: () -> T, show: (T) -> Unit) {
        dbReads.execute {
            val result = runCatching(read)
            runOnUiThread {
                if (available) result.fold(show) { showError(tr("Impossible de lire la bibliothèque.")) }
            }
        }
    }

    private fun changeViewer(action: () -> Unit) {
        if (PlaybackSessions.visible > 0) {
            showError(tr("Fermez le lecteur avant de changer de profil ou de restrictions."))
            return
        }
        generation++
        mutate(sourceChange = true, done = {
            TvWatchNext.syncAsync(applicationContext)
            recreate()
        }, action = action)
    }

    private fun profiles() = readFamily({ db.viewers() }) { names ->
        showOptionSheet(tr("Profils"), names + tr("Nouveau profil"), 0) { i ->
            if (i == names.size) promptValue(tr("Nouveau profil")) { name ->
                changeViewer { db.switchViewer(name) }
            } else if (i != 0) changeViewer { db.switchViewer(names[i]) }
        }
    }

    private fun restriction(group: String?, hide: Boolean) = readFamily({ db.familyPin() != null }) { exists ->
        promptValue(if (exists) "PIN" else tr("Créer un PIN (4–8 chiffres)"), true) { pin ->
            changeViewer { db.setRestriction(group, hide, pin) }
        }
    }

    private fun parentalControls() = readFamily({ db.hidesAdult() to db.hidden(true) }) { (adult, groups) ->
        val labels = listOf((if (adult) "✓ " else "") + tr("Masquer le contenu adulte")) +
            groups.map { tr("Déverrouiller") + " · " + it }
        showOptionSheet(tr("Contrôle parental"), labels) { i ->
            if (i == 0) restriction(null, !adult) else restriction(groups[i - 1], false)
        }
    }

    private fun collections(item: Title? = null) = readFamily({ db.lists() }) { names ->
        val labels = names.map { if (it == "Watchlist") tr("À voir") else it }.toMutableList()
        if (item != null) labels.add(tr("Nouvelle collection"))
        showOptionSheet(tr("Collections"), labels) { i ->
            if (item == null) openCollection(names[i])
            else if (i == names.size) promptValue(tr("Nouvelle collection")) { name ->
                mutate { db.changeList(name, item.url) }
            } else mutate { db.changeList(names[i], item.url) }
        }
    }

    private fun openCollection(name: String): Unit = readFamily({ db.members(name) }) { titles ->
        if (titles.isEmpty()) messageSheet(tr("Collections"), tr("Aucun titre"))
        else showOptionSheet(if (name == "Watchlist") tr("À voir") else name, titles.map { it.name }) { index ->
            val item = titles[index]
            showOptionSheet(item.name, listOf(tr("Regarder"), tr("Placer en tête"), tr("Retirer"))) { action ->
                if (action == 0) {
                    when {
                        item.episodes -> chooseEpisode(item)
                        item.category == Category.LIVE -> {
                            val channels = titles.filter { it.category == Category.LIVE }
                            val start = (channels.indexOf(item) - 60).coerceAtLeast(0)
                            val pool = channels.drop(start).take(120)
                            play(item.url, item.name, item.url, item.xtream, item.source,
                                channelUrls = ArrayList(pool.map { it.url }), channelTitles = ArrayList(pool.map { it.name }),
                                channelIndex = pool.indexOf(item), isLive = true)
                        }
                        else -> play(item.url, item.name, item.url, item.xtream, item.source)
                    }
                } else mutate(sourceChange = true, done = { openCollection(name) }) {
                    db.changeList(name, item.url, moveFirst = action == 1)
                }
            }
        }
    }

    private fun exploreTitle(item: Title) {
        dbReads.execute {
            val facets = runCatching { db.facetsForTitle(item.url, if (page == Page.LIBRARY) sourceId else null) }
                .getOrDefault(emptyList())
            runOnUiThread {
                if (!available) return@runOnUiThread
                val labels = mutableListOf<String>()
                val handlers = mutableListOf<() -> Unit>()
                labels.add(if (item.episodes) tr("Voir les épisodes") else tr("Regarder"))
                handlers.add {
                    if (item.episodes) chooseEpisode(item)
                    else if (item.category == Category.LIVE) openLiveChannel(item)
                    else play(item.url, item.name, item.url, item.xtream, item.source)
                }
                if (!item.episodes && item.category == Category.MOVIES) {
                    labels.add(tr("Voir la fiche"))
                    handlers.add { showMovieDetail(item) }
                    labels.add(tr("Autres versions"))
                    handlers.add {
                        readFamily({ db.editionsFor(item) }) { versions ->
                            if (versions.isEmpty()) messageSheet(tr("Autres versions"), tr("Aucun résultat"))
                            else showOptionSheet(tr("Autres versions"), versions.map { it.name + " · " + it.subtitle }) {
                                showMovieDetail(versions[it])
                            }
                        }
                    }
                }
                labels.add(if (item.favorite) tr("Retirer des favoris") else tr("Ajouter aux favoris"))
                handlers.add { mutate { db.toggle(item.url) } }
                if (item.category == Category.LIVE) {
                    labels.add(tr("Guide TV"))
                    handlers.add { guide() }
                }
                if (item.favorite) {
                    labels.add(tr("Placer en tête") + " · " + tr("Favoris"))
                    handlers.add { mutate { db.changeList("#pins", item.url, moveFirst = true) } }
                }
                labels.add(tr("Collections"))
                handlers.add { collections(item) }
                if (item.group.isNotBlank()) {
                    labels.add(tr("Masquer la catégorie") + " · " + item.group)
                    handlers.add { changeViewer { db.setRestriction(item.group, true, null) } }
                    labels.add(tr("Verrouiller la catégorie") + " · " + item.group)
                    handlers.add { restriction(item.group, true) }
                }
                if (item.progress > 0f) {
                    labels.add(tr("Réinitialiser la progression"))
                    handlers.add { mutate { db.resetProgress(item.url) } }
                }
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
                showOptionSheet(item.name, labels) { which -> handlers[which]() }
            }
        }
    }

    private fun bindPoster(view: ImageView, item: Title, pixels: Int) {
        val edition = editions.find { it.url == item.url }
        view.setPadding(0, 0, 0, 0)
        view.scaleType = if (edition == null) ImageView.ScaleType.CENTER else ImageView.ScaleType.CENTER_CROP
        view.imageTintList = if (edition == null) ColorStateList.valueOf(coral) else null
        view.setImageResource(edition?.poster ?: item.category.icon)
        posters.bind(
            view,
            if (loadPosters && edition == null) item.poster else null,
            pixels,
            fit = edition == null && item.category == Category.LIVE
        )
    }

    private fun play(
        url: String,
        title: String,
        history: String,
        xtream: Boolean,
        source: String,
        episodeUrls: ArrayList<String>? = null,
        episodeTitles: ArrayList<String>? = null,
        episodeSeasons: LongArray? = null,
        episodeNumbers: IntArray? = null,
        episodeIndex: Int = -1,
        channelUrls: ArrayList<String>? = null,
        channelTitles: ArrayList<String>? = null,
        channelIndex: Int = -1,
        isLive: Boolean = false,
        replay: Boolean = false
    ) {
        val intent = Intent(this, PlayerActivity::class.java)
            .putExtra("uri", url).putExtra("title", title).putExtra("source", source)
            .putExtra("history", history).putExtra("xtream", xtream)
            .putExtra("isLive", isLive).putExtra("replay", replay)
        if (episodeUrls != null && episodeTitles != null && episodeIndex >= 0) {
            intent.putStringArrayListExtra("episodeUrls", episodeUrls)
            intent.putStringArrayListExtra("episodeTitles", episodeTitles)
            if (episodeSeasons != null) intent.putExtra("episodeSeasons", episodeSeasons)
            if (episodeNumbers != null) intent.putExtra("episodeNumbers", episodeNumbers)
            intent.putExtra("episodeIndex", episodeIndex)
        }
        if (channelUrls != null && channelTitles != null && channelIndex >= 0) {
            intent.putStringArrayListExtra("channelUrls", channelUrls)
            intent.putStringArrayListExtra("channelTitles", channelTitles)
            intent.putExtra("channelIndex", channelIndex)
        }
        startActivity(intent)
    }

    private fun chooseEpisode(item: Title) {
        val logicalSeriesUrl = XtreamUrl.redact(item.url)
        val title = item.name
        val cancelToken = CancelToken()
        var fetchFuture: java.util.concurrent.Future<*>? = null
        val loading = loadingSheet(title, tr("Chargement des épisodes…")) {
            cancelToken.cancel()
            fetchFuture?.cancel(true)
        }
        fetchFuture = netReads.submit {
            val resolvedUri = Uri.parse(db.resolveUrl(item.url))
            val result = runCatching { Catalog.seriesBundle(applicationContext, resolvedUri, cancelToken) }
            if (cancelToken.cancelled || Thread.currentThread().isInterrupted) return@submit
            val facets = runCatching { db.facetsForTitle(logicalSeriesUrl, null) }.getOrDefault(emptyList())
            val local = TitleInfo.fromLocal(item, facets)
            val bundle = result.getOrNull()
            val mergedDetails = if (bundle != null) {
                TitleInfo.merge(bundle.details, local).also { merged ->
                    infoCache[item.url] = merged
                    runCatching { db.saveInfo(logicalSeriesUrl, merged) }
                }
            } else local
            val epProgress = runCatching { db.episodeProgressForSeries(logicalSeriesUrl) }.getOrDefault(emptyMap())
            val keys = bundle?.episodes.orEmpty().map { XtreamUrl.redact(it.url) }
            val indices = keys.withIndex().associate { it.value to it.index }
            // Progress is returned in unfinished-first, most recent order.
            val latest = epProgress.keys.firstNotNullOfOrNull { indices[it] } ?: -1
            val resumeIdx = resumeEpisodeIndex(keys.size, latest) { epProgress[keys[it]]?.watched == true }
            val similar = runCatching { db.similarTitles(item, limit = 6) }.getOrDefault(emptyList())
            runOnUiThread {
                if (cancelToken.cancelled || !available || !loading.isShowing) return@runOnUiThread
                loading.dismiss()
                val episodes = bundle?.episodes
                if (episodes == null) {
                    messageSheet(title, (result.exceptionOrNull() as? SourceError)?.message
                        ?: tr("Impossible de charger les épisodes."))
                    return@runOnUiThread
                }
                if (episodes.isEmpty()) {
                    messageSheet(title, tr("Aucun épisode disponible."))
                    return@runOnUiThread
                }
                val indexed = episodes.mapIndexed { idx, ep -> idx to ep }
                val seasons = indexed.groupBy { it.second.season }
                val seasonKeys = seasons.keys.sorted()
                val epSeasonsArr = episodes.map { it.season }.toLongArray()
                val epNumbersArr = IntArray(episodes.size)
                for (season in seasons.values) {
                    season.forEachIndexed { number, entry -> epNumbersArr[entry.first] = number + 1 }
                }
                var activeSeason = if (resumeIdx >= 0) episodes[resumeIdx].season else seasonKeys.first()

                val subtitleParts = buildList {
                    add("${episodes.size} " + tr("Épisodes").lowercase(InterfaceLanguage.locale))
                    mergedDetails.year?.let { add(it) }
                    mergedDetails.rating?.let { add("★ $it") }
                    mergedDetails.duration?.let { add(it) }
                }

                trameDialog(
                    title = title,
                    subtitle = subtitleParts.joinToString(" · "),
                    maxWidthDp = if (tvMode) 680 else 420,
                    fixedHeightRatio = 0.84f
                ) { dialog ->
                    fun launchEpisode(globalIndex: Int) {
                        val ep = episodes[globalIndex]
                        EpisodeShelf.remember(logicalSeriesUrl, episodes, item.poster)
                        dialog.dismiss()
                        play(
                            url = ep.url,
                            title = ep.title,
                            history = logicalSeriesUrl,
                            xtream = true,
                            source = title,
                            episodeUrls = ArrayList(episodes.map { it.url }),
                            episodeTitles = ArrayList(episodes.map { it.title }),
                            episodeSeasons = epSeasonsArr,
                            episodeNumbers = epNumbersArr,
                            episodeIndex = globalIndex
                        )
                    }

                    val seriesPosterImg = ImageView(this@MainActivity).apply {
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    if (mergedDetails.hasAnyMetadata || resumeIdx >= 0) {
                        val recapRow = row().apply {
                            gravity = Gravity.TOP
                            setPadding(dp(18), dp(12), dp(18), dp(10))
                            clipChildren = false
                            clipToPadding = false
                        }
                        if (tvMode) {
                            bindPoster(seriesPosterImg, item, 384)
                            val posterFrame = FrameLayout(this@MainActivity).apply {
                                background = shape(ink, 8).apply {
                                    setStroke(dp(1).coerceAtLeast(1), 0x22FFFFFF)
                                }
                                clipToOutline = true
                                addView(seriesPosterImg, FrameLayout.LayoutParams(-1, -1))
                            }
                            recapRow.addView(posterFrame, LinearLayout.LayoutParams(dp(64), dp(96)).apply {
                                marginEnd = dp(14)
                            })
                        }
                        val recapCol = column().apply {
                            clipChildren = false
                            clipToPadding = false
                        }
                        if (!mergedDetails.genres.isNullOrBlank()) {
                            recapCol.addView(label(mergedDetails.genres, 12f, 0xE0FFB199.toInt(), bold = true).apply {
                                isSingleLine = true
                                ellipsize = TextUtils.TruncateAt.END
                                setPadding(0, 0, 0, dp(4))
                            })
                        }
                        if (!mergedDetails.plot.isNullOrBlank()) {
                            recapCol.addView(label(mergedDetails.plot, 13f, 0xE6F6F3F0.toInt()).apply {
                                maxLines = if (tvMode) 3 else 4
                                ellipsize = TextUtils.TruncateAt.END
                                setLineSpacing(dp(2).toFloat(), 1f)
                            })
                        }
                        val creditParts = buildList {
                            mergedDetails.director?.let { add("${tr("Réalisation")} : $it") }
                            mergedDetails.cast?.let { add("${tr("Avec")} : $it") }
                        }
                        if (creditParts.isNotEmpty()) {
                            recapCol.addView(label(creditParts.joinToString(" · "), 11.5f, muted).apply {
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                                setPadding(0, dp(4), 0, 0)
                            })
                        }
                        if (resumeIdx >= 0 || !mergedDetails.trailer.isNullOrBlank()) {
                            val ctaRow = row().apply {
                                clipChildren = false
                                clipToPadding = false
                                setPadding(0, dp(10), 0, 0)
                            }
                            if (resumeIdx >= 0) {
                                val rSeason = epSeasonsArr[resumeIdx]
                                val rNum = epNumbersArr[resumeIdx]
                                val tag = if (rSeason > 0) "S$rSeason · E$rNum" else "E$rNum"
                                ctaRow.addView(primaryCta("${tr("Reprendre")} $tag") {
                                    launchEpisode(resumeIdx)
                                }, LinearLayout.LayoutParams(-2, dp(44)).apply { marginEnd = dp(10) })
                            }
                            if (!mergedDetails.trailer.isNullOrBlank()) {
                                ctaRow.addView(secondaryCta(tr("Bande-annonce")) {
                                    openTrailer(mergedDetails.trailer)
                                }.apply { setTextColor(coral) }, LinearLayout.LayoutParams(-2, dp(44)))
                            }
                            recapCol.addView(ctaRow, LinearLayout.LayoutParams(-1, -2))
                        }
                        recapRow.addView(recapCol, weight())
                        addView(recapRow, LinearLayout.LayoutParams(-1, -2))
                        addView(View(this@MainActivity).apply { setBackgroundColor(0x16FFFFFF) },
                            LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)))
                        dialog.setOnDismissListener { posters.cancel(seriesPosterImg) }
                    }

                    var currentSeasonItems: List<Pair<Int, Episode>> = emptyList()
                    class EpisodeRowHolder(val root: LinearLayout) {
                        val numBadge: TextView = label("", 12f, coral, bold = true).apply {
                            gravity = Gravity.CENTER
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }
                        val titleView: TextView = label("", 14.5f, paper, bold = true).apply {
                            if (tvMode) isSingleLine = true else maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        val metaView: TextView = label("", 11.5f, muted).apply {
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(0, dp(2), 0, 0)
                        }
                        val plotView: TextView = label("", 12f, 0xC8F6F3F0.toInt()).apply {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(0, dp(3), 0, 0)
                        }
                        val progressFill: View = View(this@MainActivity).apply { setBackgroundColor(coral) }
                        val progressRest: View = View(this@MainActivity)
                        val progressTrack: LinearLayout = row().apply {
                            weightSum = 1000f
                            background = shape(0x33FFFFFF, 2)
                            clipToOutline = true
                            addView(progressFill, LinearLayout.LayoutParams(0, -1, 0f))
                            addView(progressRest, LinearLayout.LayoutParams(0, -1, 1000f))
                        }

                        init {
                            root.minimumHeight = dp(56)
                            root.setPadding(dp(14), dp(10), dp(12), dp(10))
                            root.isClickable = true
                            root.background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, shape(paper, 0))
                            root.tvFocusRing(10, 1.01f)
                            root.addView(numBadge, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(12) })
                            val textCol = column().apply {
                                addView(titleView)
                                addView(metaView)
                                addView(plotView)
                                addView(progressTrack, LinearLayout.LayoutParams(dp(120), dp(3)).apply { topMargin = dp(5) })
                            }
                            root.addView(textCol, weight())
                            root.addView(ImageView(this@MainActivity).apply {
                                setImageResource(R.drawable.ic_play)
                                imageTintList = ColorStateList.valueOf(0x88F6F3F0.toInt())
                                scaleType = ImageView.ScaleType.CENTER_INSIDE
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(8) })
                        }
                    }

                    val episodeAdapter = object : BaseAdapter() {
                        override fun getCount(): Int = currentSeasonItems.size
                        override fun getItem(position: Int): Pair<Int, Episode> = currentSeasonItems[position]
                        override fun getItemId(position: Int): Long = currentSeasonItems[position].first.toLong()
                        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                            val holder = (convertView?.tag as? EpisodeRowHolder) ?: EpisodeRowHolder(row()).also {
                                it.root.tag = it
                            }
                            val (globalIndex, ep) = currentSeasonItems[position]
                            val prog = epProgress[keys[globalIndex]]
                            val watched = prog?.watched == true
                            holder.numBadge.text = if (watched) "✓" else "${position + 1}"
                            holder.numBadge.setTextColor(if (watched) 0xFF7BE495.toInt() else coral)
                            holder.numBadge.background = GradientDrawable().apply {
                                setColor(if (watched) 0x207BE495 else 0x1EFF967A)
                                cornerRadius = dp(14).toFloat()
                                setStroke(dp(1).coerceAtLeast(1), if (watched) 0x487BE495 else 0x38FF967A)
                            }
                            holder.titleView.text = ep.title.replace('\n', ' ').replace('\r', ' ').trim()
                            val epMeta = buildList {
                                if (ep.season > 0) add("${tr("Saison")} ${ep.season}")
                                ep.duration?.let { add(it) }
                                if (watched) add(tr("Vu"))
                            }.joinToString(" · ")
                            holder.metaView.text = epMeta
                            holder.metaView.visibility = if (epMeta.isNotEmpty()) View.VISIBLE else View.GONE
                            if (!ep.plot.isNullOrBlank()) {
                                holder.plotView.text = ep.plot
                                holder.plotView.visibility = View.VISIBLE
                            } else {
                                holder.plotView.visibility = View.GONE
                            }
                            if (prog != null && !watched && prog.progress > 0f) {
                                holder.progressTrack.visibility = View.VISIBLE
                                val permille = (prog.progress.coerceIn(0.03f, 1f) * 1000f)
                                (holder.progressFill.layoutParams as LinearLayout.LayoutParams).weight = permille
                                (holder.progressRest.layoutParams as LinearLayout.LayoutParams).weight = 1000f - permille
                                holder.progressTrack.requestLayout()
                            } else {
                                holder.progressTrack.visibility = View.GONE
                            }
                            holder.root.setOnClickListener {
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                launchEpisode(globalIndex)
                            }
                            holder.root.setOnLongClickListener {
                                showOptionSheet(ep.title, listOf(
                                    tr(if (watched) "Marquer comme non vu" else "Marquer comme vu"), tr("Saison vue")
                                )) { action ->
                                    val selected = if (action == 1) seasons[ep.season].orEmpty() else listOf(globalIndex to ep)
                                    dialog.dismiss()
                                    mutate(sourceChange = true, done = { chooseEpisode(item) }) {
                                        db.markEpisodes(logicalSeriesUrl, selected.map { epNumbersArr[it.first] to it.second },
                                            action == 1 || !watched)
                                    }
                                }
                                true
                            }
                            return holder.root
                        }
                    }

                    val episodeListView = ListView(this@MainActivity).apply {
                        divider = ColorDrawable(0x14FFFFFF)
                        dividerHeight = dp(1).coerceAtLeast(1)
                        selector = ColorDrawable(Color.TRANSPARENT)
                        itemsCanFocus = true
                        isVerticalScrollBarEnabled = false
                        setBackgroundColor(0xFF111217.toInt())
                    }
                    if (similar.isNotEmpty()) {
                        val similarWrapper = column().apply {
                            setBackgroundColor(0xFF15161B.toInt())
                            clipChildren = false
                            clipToPadding = false
                        }
                        addSimilarRail(similarWrapper, dialog, item, similar)
                        episodeListView.addFooterView(similarWrapper, null, false)
                    }
                    episodeListView.adapter = episodeAdapter

                    val seasonButtons = mutableListOf<Pair<Long, Button>>()

                    fun renderSeason(season: Long) {
                        activeSeason = season
                        seasonButtons.forEach { (s, btn) ->
                            val selected = s == activeSeason
                            btn.isSelected = selected
                            btn.setTextColor(if (selected) coral else muted)
                            btn.typeface = Typeface.create("sans-serif-medium", if (selected) Typeface.BOLD else Typeface.NORMAL)
                            btn.pillSurface(if (selected) 0x28FF967A else 0x12FFFFFF, if (selected) 0x48FF967A else 0x1EFFFFFF, 24)
                        }
                        currentSeasonItems = seasons[season].orEmpty()
                        episodeAdapter.notifyDataSetChanged()
                        val localResumeIdx = if (resumeIdx >= 0 && episodes[resumeIdx].season == season) {
                            currentSeasonItems.indexOfFirst { it.first == resumeIdx }.coerceAtLeast(0)
                        } else 0
                        episodeListView.setSelection(localResumeIdx)
                        if (tvMode) {
                            episodeListView.post {
                                val first = episodeListView.getChildAt((localResumeIdx - episodeListView.firstVisiblePosition).coerceIn(0, (episodeListView.childCount - 1).coerceAtLeast(0)))
                                (first ?: episodeListView).requestFocus()
                            }
                        }
                    }

                    if (seasonKeys.size > 1) {
                        val seasonScroller = HorizontalScrollView(this@MainActivity).apply {
                            isHorizontalScrollBarEnabled = false
                            clipChildren = false
                            clipToPadding = false
                        }
                        val tabRow = row().apply {
                            setPadding(dp(18), dp(10), dp(18), dp(6))
                            clipChildren = false
                            clipToPadding = false
                        }
                        seasonKeys.forEachIndexed { idx, s ->
                            val lbl = if (s > 0) "${tr("Saison")} $s" else tr("Épisodes")
                            val btn = Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply {
                                text = lbl
                                textSize = 13f
                                isAllCaps = false
                                isSingleLine = true
                                ellipsize = TextUtils.TruncateAt.END
                                letterSpacing = 0f
                                minWidth = 0
                                minimumWidth = 0
                                minHeight = dp(48)
                                minimumHeight = dp(48)
                                pad(14, 0)
                                tvFocusRing(24, 1.04f)
                                tactilePress()
                                if (tvMode) {
                                    val prevFocus = onFocusChangeListener
                                    onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                                        prevFocus?.onFocusChange(v, hasFocus)
                                        if (hasFocus) {
                                            seasonScroller.smoothScrollTo(
                                                (v.left - (seasonScroller.width - v.width) / 2).coerceAtLeast(0), 0
                                            )
                                        }
                                    }
                                }
                                setOnClickListener {
                                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    renderSeason(s)
                                }
                            }
                            seasonButtons.add(s to btn)
                            tabRow.addView(btn, LinearLayout.LayoutParams(-2, dp(48)).apply {
                                if (idx < seasonKeys.lastIndex) marginEnd = dp(8)
                            })
                        }
                        seasonScroller.addView(tabRow)
                        addView(seasonScroller, LinearLayout.LayoutParams(-1, -2))
                    }
                    // The dialog allows focus rings to overflow. Keep scrolling rows inside the list.
                    val episodeViewport = FrameLayout(this@MainActivity).apply {
                        addView(episodeListView, FrameLayout.LayoutParams(-1, -1))
                    }
                    addView(episodeViewport, LinearLayout.LayoutParams(-1, 0, 1f))
                    renderSeason(activeSeason)
                }.show()
            }
        }
    }

    private fun updateSyncProgressUi(label: String, percent: Int, fraction: Float) {
        syncPercent = percent
        runOnUiThread {
            if (!available) return@runOnUiThread
            loadingSignal.message = label
            loadingSignal.setProgress(fraction)
            if (syncActive && page == Page.LIBRARY && (syncing == null || syncing == sourceId)) {
                playlist.text = "${tr("Actualisation…")} ${tr("{0} %", percent)}"
            }
        }
    }

    private fun syncSource(source: Source) {
        syncTargets(listOf(source), allCatalog = false)
    }

    private fun syncActiveTabSources() {
        if (busy) return
        val targets = refreshTargetsForActiveTab()
        if (targets.isEmpty()) return
        val allCatalog = page == Page.LIBRARY && category == Category.ALL && sourceId == null
        syncTargets(targets, allCatalog = allCatalog)
    }

    private fun syncAllSources() {
        if (busy) return
        val targets = sources.filter { it.refreshable }
        if (targets.isEmpty()) return
        syncTargets(targets, allCatalog = true)
    }

    private fun syncTargets(targets: List<Source>, allCatalog: Boolean) {
        if (busy || targets.isEmpty()) return
        syncing = targets.singleOrNull()?.id
        syncActive = true
        syncPercent = 0
        val failures = mutableListOf<String>()
        var updated = 0
        mutate(true, SourceWork.REFRESH, done = {
            if (updated > 0 && failures.isEmpty()) {
                val toastMessage = when {
                    targets.size == 1 -> tr("« {0} » actualisée", InterfaceLanguage.sourceName(targets.single().name))
                    allCatalog -> tr("Toutes les sources actualisées")
                    else -> tr("Catalogue actualisé")
                }
                Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show()
            }
            if (failures.isNotEmpty()) {
                showError(tr("Certaines sources n’ont pas pu être actualisées.") + "\n" + failures.joinToString("\n"))
            }
        }) {
            val results = refreshes.run(db, targets) { source, number, percent, fraction ->
                val name = InterfaceLanguage.sourceName(source.name)
                val label = if (targets.size > 1) {
                    "$name · $number ${tr("sur")} ${targets.size}"
                } else {
                    "${tr("Actualisation")} · $name"
                }
                updateSyncProgressUi(label, percent, fraction)
            }
            for ((source, result) in results) {
                val e = result.exceptionOrNull()
                if (e == null) updated++ else {
                    val detail = (e as? SourceError)?.message ?: tr("Vérifiez le fichier, la connexion et l’espace disponible.")
                    val name = InterfaceLanguage.sourceName(source.name)
                    failures.add(if (targets.size > 1) "$name — $detail" else detail)
                }
            }
            if (updated == 0) throw SourceError(failures.joinToString("\n"))
        }
    }

    private fun importSources(resolve: () -> List<Source>) {
        val imported = mutableListOf<Long>()
        val failures = mutableListOf<String>()
        syncPercent = 0
        mutate(true, SourceWork.IMPORT, done = {
            openLibrary(imported.singleOrNull())
            if (failures.isNotEmpty()) showError(tr("Certaines rubriques n’ont pas pu être importées.") + "\n" + failures.joinToString("\n"))
        }) {
            val pending = resolve()
            val tracker = SyncProgressTracker(pending.size) { activeIdx, percent, fraction ->
                val src = pending[activeIdx]
                val name = InterfaceLanguage.sourceName(src.name)
                val label = if (pending.size > 1) {
                    "$name · ${activeIdx + 1} ${tr("sur")} ${pending.size}"
                } else {
                    "${tr("Import en cours…")} · $name"
                }
                updateSyncProgressUi(label, percent, fraction)
            }
            for ((index, source) in pending.withIndex()) {
                tracker.startSource(index)
                try {
                    imported.add(refreshes.load(db, source) { sourceFraction ->
                        tracker.updateSource(index, sourceFraction)
                    })
                } catch (e: Exception) {
                    val detail = (e as? SourceError)?.message ?: tr("Vérifiez le fichier, la connexion et l’espace disponible.")
                    failures.add(if (pending.size > 1) "${InterfaceLanguage.sourceName(source.name)} — $detail" else detail)
                } finally {
                    tracker.completeSource(index)
                }
            }
            if (imported.isEmpty()) throw SourceError(failures.joinToString("\n"))
        }
    }

    private enum class SourceWork { LOCAL, REFRESH, IMPORT }

    private fun mutate(
        sourceChange: Boolean = false,
        work: SourceWork = SourceWork.LOCAL,
        done: () -> Unit = {},
        action: () -> Unit
    ) {
        if (sourceChange) {
            if (busy) return
            busy = true
            settingsButton.isEnabled = false
            tvRail?.setSettingsEnabled(false)
            loadingSignal.message = when {
                syncActive -> tr("Actualisation…")
                work == SourceWork.IMPORT -> tr("Import en cours…")
                else -> tr("Mise à jour…")
            }
            loadingSignal.setProgress(if (work != SourceWork.LOCAL) 0f else null)
            loadingSignal.visibility = View.VISIBLE
            showPage()
        }
        val fetch = work != SourceWork.LOCAL
        if (fetch) {
            posterToken?.cancel()
            refreshes.cancelBackground()
        }
        val revision = if (work == SourceWork.REFRESH) db.revision else null
        val executor = if (fetch) SourceRefresh.batches else Library.writes
        executor.execute {
            val error = try { action(); null } catch (e: SourceError) { e.message }
            catch (_: Exception) { tr("Vérifiez le fichier, la connexion ou les identifiants.") }
            runOnUiThread {
                if (!available) return@runOnUiThread
                if (sourceChange) {
                    val metadataOnly = revision == db.revision
                    if (!metadataOnly) quickFilterCache.clear()
                    val wasSyncing = syncActive
                    busy = false
                    syncing = null
                    syncActive = false
                    syncPercent = null
                    settingsButton.isEnabled = true
                    tvRail?.setSettingsEnabled(true)
                    loadingSignal.setProgress(null)
                    loadingSignal.visibility = View.GONE
                    if (error != null && wasSyncing) {
                        messageSheet(tr("Actualisation impossible"), error + "\n" + tr("Le dernier catalogue a été conservé."))
                    } else if (error != null) showError(error)
                    if (error == null) done()
                    reloadSources(metadataOnly)
                } else {
                    if (error != null) showError(error)
                    refresh()
                }
            }
        }
    }

    private fun showError(message: String) {
        messageSheet("Trame", message)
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
        dialog.enableTvBackDismiss()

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
            if (!tvMode) {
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
        var firstFocus: View? = null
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
                addView(label(text, 14.5f, if (active) coral else paper, bold = active).apply {
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                }, weight())
                if (active) {
                    addView(View(this@MainActivity).apply {
                        background = shape(coral, 4)
                    }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginStart = dp(10) })
                }
            }
            if (idx == 0 || active) firstFocus = item
            listBox.addView(item, LinearLayout.LayoutParams(-1, -2))
        }
        card.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(listBox)
        })

        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.68f)
            val dm = resources.displayMetrics
            val w = if (tvMode) minOf(dm.widthPixels - dp(80), dp(520)) else minOf(dm.widthPixels - dp(40), dp(360))
            val maxTvH = (dm.heightPixels * 0.84f).toInt()
            setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
            if (tvMode) {
                card.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    if (v.height > maxTvH) setLayout(w, maxTvH)
                }
            }
        }
        if (tvMode) {
            dialog.setOnShowListener {
                firstFocus?.post { firstFocus?.requestFocus() }
            }
        }
        dialog.show()
    }

    private fun settingsMenu() {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.enableTvBackDismiss()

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
            if (!tvMode) {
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
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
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

        section(tr("Bibliothèque")) {
            rowItem(tr("Nouveaux épisodes"), tr("À voir")) { discoverEpisodes() }
            rowItem(tr("Guide TV")) { guide() }
            rowItem(tr("Profils")) { profiles() }
            rowItem(tr("Collections")) { collections() }
            rowItem(tr("Contrôle parental")) { parentalControls() }
            rowItem(tr("Catégories masquées")) {
                readFamily({ db.hidden(false) }) { groups ->
                    if (groups.isEmpty()) messageSheet(tr("Catégories masquées"), tr("Aucun résultat"))
                    else showOptionSheet(tr("Catégories masquées"), groups) { i ->
                        changeViewer { db.setRestriction(groups[i], false, null) }
                    }
                }
            }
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
            val bufferOpts = listOf(
                "fast" to tr("Faible latence (Direct)"),
                "balanced" to tr("Équilibrée"),
                "stable" to tr("Stable (Wi-Fi / 4K)")
            )
            val currentBuffer = playerPrefs.getString("networkBuffer", "balanced")
            rowItem(tr("Mémoire tampon réseau"), value = bufferOpts.find { it.first == currentBuffer }?.second ?: tr("Équilibrée")) {
                val selected = bufferOpts.indexOfFirst { it.first == currentBuffer }.coerceAtLeast(1)
                showOptionSheet(tr("Mémoire tampon réseau"), bufferOpts.map { it.second }, selected) { idx ->
                    playerPrefs.edit().putString("networkBuffer", bufferOpts[idx].first).apply()
                }
            }
            val hwOpts = listOf(
                "auto" to tr("Automatique"),
                "hw" to tr("Matériel"),
                "sw" to tr("Logiciel")
            )
            val currentHw = playerPrefs.getString("hwDecoder", "auto")
            rowItem(tr("Décodage vidéo"), value = hwOpts.find { it.first == currentHw }?.second ?: tr("Automatique")) {
                val selected = hwOpts.indexOfFirst { it.first == currentHw }.coerceAtLeast(0)
                showOptionSheet(tr("Décodage vidéo"), hwOpts.map { it.second }, selected) { idx ->
                    playerPrefs.edit().putString("hwDecoder", hwOpts[idx].first).apply()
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
            val w = if (tvMode) minOf(dm.widthPixels - dp(64), dp(540)) else minOf(dm.widthPixels - dp(32), dp(420))
            val h = minOf((dm.heightPixels * 0.84f).toInt(), dp(680))
            setLayout(w, h)
            setGravity(Gravity.CENTER)
        }
        if (tvMode) {
            dialog.setOnShowListener {
                body.post { body.findFirstFocusable()?.requestFocus() }
            }
        }
        dialog.show()
    }

    private fun showPhoneSetup() {
        setupServer?.stop()
        lateinit var dialog: Dialog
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
        val qrSize = if (tvMode) 180 else 200
        val qrBitmap = runCatching { QrCode.toBitmap(url, dp(qrSize + 20)) }.getOrNull()
        dialog = trameDialog(tr("Configurer depuis un téléphone"), maxWidthDp = if (tvMode) 640 else 380) { dlg ->
            if (tvMode) {
                val rowBody = row().apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(24), dp(18), dp(24), dp(22))
                    clipChildren = false
                    clipToPadding = false
                }
                if (qrBitmap != null) {
                    val qrCard = FrameLayout(this@MainActivity).apply {
                        background = shape(Color.WHITE, 16)
                        pad(Spacing.MD, Spacing.MD)
                        addView(ImageView(this@MainActivity).apply {
                            setImageBitmap(qrBitmap)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            contentDescription = url
                        }, FrameLayout.LayoutParams(dp(qrSize), dp(qrSize), Gravity.CENTER))
                    }
                    rowBody.addView(qrCard, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(24) })
                }
                val infoCol = column().apply {
                    clipChildren = false
                    clipToPadding = false
                }
                infoCol.addView(label(tr("Scannez ce QR code avec votre téléphone sur le même réseau Wi-Fi."), 14f, muted).apply {
                    setLineSpacing(dp(2).toFloat(), 1f)
                    setPadding(0, 0, 0, dp(10))
                })
                infoCol.addView(label(tr("Ou ouvrez cette adresse dans un navigateur :"), 12f, muted))
                infoCol.addView(label(url, 14.5f, coral, bold = true).apply {
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(4), 0, dp(12))
                })
                infoCol.addView(LoadingSignal(this@MainActivity, tr("En attente de votre téléphone…")).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                })
                val btnRow = row().apply {
                    clipChildren = false
                    clipToPadding = false
                    addView(secondaryCta(tr("Ajouter une source")) {
                        dlg.dismiss()
                        showOptionSheet(
                            tr("Ajouter une source"),
                            listOf(tr("Compte Xtream"), tr("Playlist M3U"), tr("Vidéo ou audio"))
                        ) { choice ->
                            when (choice) {
                                0 -> address("xtream")
                                1 -> address("playlist")
                                else -> address("media")
                            }
                        }
                    }.apply { setTextColor(coral) }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(10) })
                    addView(secondaryCta(tr("Fermer")) { dlg.dismiss() }, LinearLayout.LayoutParams(-2, dp(48)))
                }
                infoCol.addView(btnRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
                rowBody.addView(infoCol, weight())
                addView(rowBody, LinearLayout.LayoutParams(-1, -2))
            } else {
                val body = column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    pad(Spacing.XL, Spacing.LG)
                }
                body.addView(label(tr("Scannez ce QR code avec votre téléphone sur le même réseau Wi-Fi."), 14f, muted).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, dp(Spacing.LG))
                })
                if (qrBitmap != null) {
                    val qrCard = FrameLayout(this@MainActivity).apply {
                        background = shape(Color.WHITE, 16)
                        pad(Spacing.MD, Spacing.MD)
                        addView(ImageView(this@MainActivity).apply {
                            setImageBitmap(qrBitmap)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            contentDescription = url
                        }, FrameLayout.LayoutParams(dp(qrSize), dp(qrSize), Gravity.CENTER))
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
                body.addView(LoadingSignal(this@MainActivity, tr("En attente de votre téléphone…")).apply {
                    gravity = Gravity.CENTER
                })
                body.addView(secondaryCta(tr("Fermer")) { dlg.dismiss() },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
                addView(ScrollView(this@MainActivity).apply { addView(body) })
            }
        }
        dialog.setOnDismissListener {
            if (setupServer === server) {
                server.stop()
                setupServer = null
            }
        }
        dialog.show()
    }

    private fun address(kind: String) {
        val title = when (kind) {
            "xtream" -> tr("Serveur Xtream")
            "playlist" -> tr("Adresse de la playlist")
            else -> tr("Adresse du média")
        }
        trameDialog(title, maxWidthDp = if (tvMode) 520 else 400) { dialog ->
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
            val sectionOptions = listOf(tr("Tout le catalogue")) + labels.map { tr(it) }
            var selectedSection = 0
            val picker = if (kind == "xtream" && !tvMode) styledSpinner().also {
                it.contentDescription = tr("Catalogue")
                it.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, sectionOptions)
                form.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(Spacing.MD) })
            } else null
            val tvSectionButton = if (kind == "xtream" && tvMode) {
                action("${tr("Catalogue")} : ${sectionOptions[0]}") {}.apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    setCompoundDrawablesWithIntrinsicBounds(0, 0, R.drawable.ic_chevron, 0)
                    compoundDrawablePadding = dp(Spacing.SM)
                    setOnClickListener {
                        showOptionSheet(tr("Catalogue"), sectionOptions, selectedSection) { idx ->
                            selectedSection = idx
                            text = "${tr("Catalogue")} : ${sectionOptions[idx]}"
                        }
                    }
                    form.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(Spacing.MD) })
                }
            } else null
            form.addView(label(
                tr("Les adresses et identifiants sont conservés dans la bibliothèque de cet appareil. En HTTP, ils circulent en clair."),
                12f,
                muted
            ).apply {
                setPadding(0, dp(Spacing.XS), 0, 0)
            })
            val submitButton = primaryCta(tr("Ajouter")) {
                val base = Uri.parse(url.text.toString().trim())
                if (!Catalog.web(base)) { url.error = tr("Adresse HTTP ou HTTPS requise"); return@primaryCta }
                if (user != null && user.text.isBlank()) { user.error = tr("Identifiant requis"); return@primaryCta }
                if (pass != null && pass.text.isEmpty()) { pass.error = tr("Mot de passe requis"); return@primaryCta }
                val pending = if (user != null && pass != null && (picker != null || tvSectionButton != null)) try {
                    val selection = picker?.selectedItemPosition ?: selectedSection
                    val indices = if (selection == 0) sections.indices else (selection - 1)..(selection - 1)
                    indices.map { i ->
                        val uri = NativeCore.login(base.toString(), user.text.toString(), pass.text.toString(), sections[i])
                        Source(Uri.parse(uri), "${base.host} · ${labels[i]}", kind)
                    }
                } catch (e: SourceError) {
                    url.error = e.message
                    return@primaryCta
                } else {
                    val name = if (kind == "media") base.lastPathSegment?.takeIf { it.isNotBlank() } else playlistName?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    listOf(Source(base, name ?: base.host.orEmpty(), kind))
                }
                dialog.dismiss()
                importSources { pending }
            }
            if (tvMode) {
                val fields = listOfNotNull(url, playlistName, user, pass)
                fields.forEachIndexed { idx, edit ->
                    val next = fields.getOrNull(idx + 1) ?: tvSectionButton ?: submitButton
                    val ime = if (idx < fields.lastIndex) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE
                    edit.enableTvKeyboard(imeAction = ime, nextFocus = next)
                }
            }
            form.addView(submitButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
            if (kind == "xtream" || kind == "playlist") {
                form.addView(secondaryCta(tr("Configurer par QR code")) {
                    dialog.dismiss()
                    showPhoneSetup()
                }.apply { setTextColor(coral) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            }
            form.addView(secondaryCta(tr("Annuler")) { dialog.dismiss() },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            addView(ScrollView(this@MainActivity).apply { addView(form) })
        }.show()
    }

    @Deprecated("Document picker callback")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (result != RESULT_OK) return
        if (request == 14) {
            val spoken = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (!spoken.isNullOrEmpty()) {
                if (page == Page.HOME) navigate(Page.LIBRARY)
                search.setText(spoken)
                search.setSelection(spoken.length)
                focusFirstListItem()
            }
            return
        }
        val uri = data?.data ?: return
        when (request) {
            15 -> mutate(sourceChange = true, done = { guide() }) {
                try { db.importGuide(uri) } catch (e: Exception) {
                    throw SourceError("XMLTV · " + tr("Fichier inaccessible."))
                }
            }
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
        trameDialog(title, maxWidthDp = 380) { dialog ->
            val input = inputField(tr("Mot de passe de chiffrement"), InputType.TYPE_TEXT_VARIATION_PASSWORD)
            val submit = {
                val pass = input.text.toString()
                if (pass.isNotEmpty()) {
                    dialog.dismiss()
                    onSubmit(pass)
                }
            }
            if (tvMode) {
                input.enableTvKeyboard(imeAction = EditorInfo.IME_ACTION_DONE) { submit() }
            }
            val box = column().apply {
                pad(Spacing.XL, Spacing.LG)
                addView(input, LinearLayout.LayoutParams(-1, -2))
                addView(primaryCta(positiveLabel) { submit() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
                addView(secondaryCta(tr("Annuler")) { dialog.dismiss() },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            }
            addView(box)
        }.show()
    }

    private fun exportBackupTo(uri: Uri, passphrase: String) {
        val playerPrefs = getSharedPreferences("trame", Context.MODE_PRIVATE)
        val prefs = BackupPreferences(
            language = InterfaceLanguage.tag,
            preferredAudio = playerPrefs.getString("preferredAudioLanguage", ""),
            preferredSubtitle = playerPrefs.getString("preferredSubtitleLanguage", ""),
            subtitleSize = playerPrefs.getString("subtitleSize", "normal"),
            networkBuffer = playerPrefs.getString("networkBuffer", "balanced"),
            hwDecoder = playerPrefs.getString("hwDecoder", "auto"),
            sortOrder = sortOrder.name,
            tvGridMode = tvGridMode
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
        mutate(true, SourceWork.IMPORT, done = {
            Toast.makeText(this, tr("Sauvegarde importée."), Toast.LENGTH_SHORT).show()
        }) {
            val viewer = db.viewers().first()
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
            payload.preferences.networkBuffer?.let { playerPrefs.putString("networkBuffer", it) }
            payload.preferences.hwDecoder?.let { playerPrefs.putString("hwDecoder", it) }
            playerPrefs.apply()
            payload.preferences.sortOrder?.let { raw ->
                SortOrder.entries.find { it.name == raw }?.let { restored ->
                    sortOrder = restored
                    preferences.edit().putString("sortOrder", restored.name).apply()
                }
            }
            payload.preferences.tvGridMode?.let { restored ->
                tvGridMode = restored
                preferences.edit().putBoolean("tvGridMode", restored).apply()
            }
            payload.preferences.language?.takeIf { it in InterfaceLanguage.options }?.let { lang ->
                runOnUiThread { InterfaceLanguage.choose(this, lang) }
            }
            val existing = db.sources().map { it.uri.toString() }.toSet()
            val toImport = payload.sources.mapNotNull { src ->
                val parsed = Uri.parse(src.uri)
                if (Catalog.web(parsed) && src.uri !in existing) Source(parsed, src.name, src.kind) else null
            }
            if (toImport.isNotEmpty()) {
                val tracker = SyncProgressTracker(toImport.size) { activeIdx, percent, fraction ->
                    val src = toImport[activeIdx]
                    val name = InterfaceLanguage.sourceName(src.name)
                    val label = if (toImport.size > 1) {
                        "$name · ${activeIdx + 1} ${tr("sur")} ${toImport.size}"
                    } else {
                        "${tr("Import en cours…")} · $name"
                    }
                    updateSyncProgressUi(label, percent, fraction)
                }
                for ((index, src) in toImport.withIndex()) {
                    tracker.startSource(index)
                    runCatching {
                        refreshes.load(db, src) { sourceFraction ->
                            tracker.updateSource(index, sourceFraction)
                        }
                    }
                    tracker.completeSource(index)
                }
            }
            Library.writes.submit {
                check(db.viewers().first() == viewer)
                db.restoreActivityFromBackup(payload)
            }.get()
        }
    }

    private fun manage() {
        dbReads.execute {
            val (loaded, counts) = try {
                db.sources() to db.sourceCounts()
            } catch (e: Exception) {
                val detail = e.javaClass.simpleName
                runOnUiThread {
                    if (available) showError("${tr("Impossible de lire la bibliothèque.")}\n$detail")
                }
                return@execute
            }
            runOnUiThread {
                if (!available) return@runOnUiThread
                trameDialog(tr("Mes sources"), maxWidthDp = 400) { dialog ->
                    val box = column().apply { setPadding(dp(18), dp(14), dp(18), dp(20)) }
                    if (loaded.isEmpty()) {
                        box.addView(label(tr("Aucune source ajoutée."), 14.5f, muted).apply {
                            setPadding(dp(4), dp(8), dp(4), dp(8))
                        })
                    } else {
                        if (loaded.any { it.refreshable }) {
                            box.addView(primaryCta(tr("Tout actualiser")) {
                                dialog.dismiss()
                                syncAllSources()
                            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
                        }
                        val groupCard = column().apply {
                            background = GradientDrawable().apply {
                                setColor(0xFF111217.toInt())
                                cornerRadius = dp(16).toFloat()
                                setStroke(dp(1).coerceAtLeast(1), 0x1AFFFFFF)
                            }
                            clipToOutline = true
                        }
                        loaded.forEachIndexed { idx, source ->
                            if (idx > 0) {
                                groupCard.addView(View(this@MainActivity).apply { setBackgroundColor(0x14FFFFFF) },
                                    LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)).apply { marginStart = dp(16) })
                            }
                            val item = row().apply {
                                minimumHeight = dp(52)
                                setPadding(dp(16), dp(12), dp(12), dp(12))
                                isClickable = true
                                background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, shape(paper, 0))
                                tvFocusRing(10, 1.01f)
                                setOnClickListener {
                                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    dialog.dismiss()
                                    val actions = if (source.kind == "media") listOf(tr("Retirer")) else listOf(tr("Actualiser"), tr("Retirer"))
                                    showOptionSheet(InterfaceLanguage.sourceName(source.name), actions + tr("Tester la connexion")) { j ->
                                        if (j == actions.size) {
                                            val wait = loadingSheet(tr("Tester la connexion"), source.name) {}
                                            netReads.execute {
                                                val result = runCatching { Catalog.diagnose(applicationContext, source) }
                                                    .getOrElse { (it as? SourceError)?.message ?: tr("Connexion impossible") }
                                                runOnUiThread {
                                                    if (available && wait.isShowing) {
                                                        wait.dismiss()
                                                        messageSheet(source.name, result)
                                                    }
                                                }
                                            }
                                        } else if (actions[j] == tr("Actualiser")) syncSource(source) else {
                                            confirmSheet(
                                                InterfaceLanguage.sourceName(source.name),
                                                tr("Retirer « {0} » de la bibliothèque ?", source.name),
                                                tr("Retirer")
                                            ) {
                                                mutate(true) {
                                                    db.remove(source)
                                                    if (source.uri.scheme == "content") contentResolver.releasePersistableUriPermission(
                                                        source.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                            }
                                        }
                                    }
                                }
                                val details = column()
                                details.addView(label(InterfaceLanguage.sourceName(source.name), 14.5f, paper, bold = true).apply {
                                    isSingleLine = true
                                    ellipsize = TextUtils.TruncateAt.END
                                })
                                val count = counts[source.id] ?: 0L
                                details.addView(label("$count " + tr(if (count == 1L) "titre" else "titres"), 13f, muted))
                                if (source.refreshable) {
                                    val date = if (source.syncedAt > 0) {
                                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                                            java.text.DateFormat.SHORT).format(java.util.Date(source.syncedAt))
                                    } else "—"
                                    details.addView(label(tr("Dernière actualisation") + " · " + date, 13f, muted))
                                }
                                addView(details, weight())
                                addView(ImageView(this@MainActivity).apply {
                                    setImageResource(R.drawable.ic_chevron)
                                    imageTintList = ColorStateList.valueOf(0x66F6F3F0)
                                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(6) })
                            }
                            groupCard.addView(item, LinearLayout.LayoutParams(-1, -2))
                        }
                        box.addView(groupCard, LinearLayout.LayoutParams(-1, -2))
                    }
                    addView(ScrollView(this@MainActivity).apply { addView(box) })
                }.show()
            }
        }
    }
}
