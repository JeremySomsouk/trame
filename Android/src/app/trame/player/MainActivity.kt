package app.trame.player

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Rect
import android.graphics.Typeface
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
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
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
        val header = row().apply { pad(16, 4) }
        header.addView(ImageView(this).apply { setImageResource(R.drawable.trame) }, dp(32), dp(32))
        header.addView(label("Trame", 25f, bold = true).apply {
            letterSpacing = -0.055f
            setPadding(dp(8), 0, 0, 0)
        }, weight())
        settingsButton = iconButton(R.drawable.ic_settings, tr("Paramètres")) { settingsMenu() }
        header.addView(settingsButton, dp(48), dp(48))
        root.addView(header)
        loadingSignal = LoadingSignal(this, tr("Import en cours…")).apply {
            pad(16, 6)
            visibility = View.GONE
        }
        root.addView(loadingSignal)
        val body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        home = FeaturePage(this, ::open, { item -> mutate { db.toggle(item.url) } }, ::bindPoster, posters::cancel) { path ->
            sourceId = null
            category = Category.ALL
            group = path
            navigate(Page.LIBRARY)
        }
        body.addView(home)
        list = ListView(this).apply {
            divider = null
            itemsCanFocus = true
            isVerticalScrollBarEnabled = false
        }
        list.addHeaderView(browserHeader(state?.getString("search").orEmpty()), null, false)
        films = FilmAdapter()
        list.adapter = films
        list.setRecyclerListener { view -> (view as? FilmRow)?.let { posters.cancel(it.poster) } }
        body.addView(list)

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
            setPadding(dp(10), dp(6), dp(10), dp(10))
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
                    (if (wide) nav else header).addView(settingsButton, dp(48), dp(48))
                }
                typing = editing
                landscape = wide
                header.visibility = if (editing || wide) View.GONE else View.VISIBLE
                nav.visibility = if (editing) View.GONE else View.VISIBLE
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
        val header = column().apply { pad(16, 8) }
        heading = label("", 27f, bold = true)
        clearHistory = action(tr("Effacer tout l’historique")) { mutate { db.clearHistory() } }.apply { setTextColor(coral) }
        val titleRow = row().apply {
            addView(heading, weight())
            addView(clearHistory, LinearLayout.LayoutParams(-2, -2))
        }
        header.addView(titleRow)
        selector = row().apply { setPadding(0, dp(8), 0, 0) }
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
        selector.addView(sync, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) })
        header.addView(selector)
        val searchBar = row().apply { pillSurface(0xff1e2026.toInt(), 0x26ffffff, 16) }
        val glass = ImageView(this).apply { setImageResource(R.drawable.ic_search); setColorFilter(muted); pad(8, 0) }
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
            pad(2, 0)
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
        header.addView(searchBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        quickFilterRow = row()
        quickFilterScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(quickFilterRow)
        }
        header.addView(quickFilterScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        categoryRow = row()
        categories = Category.entries.map { item ->
            action(item.label) {
                if (category != item) {
                    category = item
                    group = ""
                    showPage()
                    refresh()
                }
            }.apply { pad(2, 0); categoryRow.addView(this, weight()) }
        }
        header.addView(categoryRow, header.indexOfChild(searchBar), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        groupButton = action(tr("Catégories")) { chooseGroup() }.apply {
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_filter, 0, R.drawable.ic_chevron, 0)
            compoundDrawablePadding = dp(8)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(groupButton, -1, -2)
        val info = row()
        resultCount = label("", 13f, muted).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        info.addView(resultCount)
        info.addView(View(this), weight())
        val posterSwitch = Switch(this).apply {
            text = tr("Affiches")
            textSize = 13f
            contentDescription = tr("Charger les affiches")
            minHeight = dp(48)
            switchPadding = dp(6)
            isChecked = loadPosters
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
        header.addView(info)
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
        heading.text = page.label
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
        reads.execute {
            val index = runCatching { CategoryIndex(db.groups(id, type)) }.getOrNull()
            runOnUiThread {
                if (!available || page != Page.LIBRARY || id != sourceId || type != category) return@runOnUiThread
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
        reads.execute {
            if (section == Page.HOME) {
                val feed = runCatching { db.home() }.getOrNull()
                runOnUiThread {
                    if (available && token == generation) home.render(feed)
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
        val subtitle = context.label("", 13f, muted)
        val heart = iconButton(R.drawable.ic_heart, tr("Favori")) {}
        init {
            gravity = Gravity.CENTER_VERTICAL
            pad(16, 6)
            minimumHeight = dp(68)
            isFocusable = true
            surface(ink)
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
            for (label in listOf(title, subtitle)) {
                label.isSingleLine = true
                label.ellipsize = TextUtils.TruncateAt.END
                words.addView(label)
            }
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
                minHeight = dp(36)
                minimumHeight = dp(36)
                pad(12, 0)
                textSize = 13f
                setTextColor(if (chip.active) coral else paper)
                if (chip.active) setTypeface(null, Typeface.BOLD)
                surface(if (chip.active) 0xff372825.toInt() else panel, 18)
                if (isLeafActive) contentDescription = tr("Effacer le filtre") + " " + tr(chip.rawLabel)
            }
            quickFilterRow.addView(pill, LinearLayout.LayoutParams(-2, dp(36)).apply {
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

    private fun settingsMenu() {
        val body = column().apply { pad(16, 8) }
        lateinit var dialog: AlertDialog

        fun sectionTitle(text: String) {
            body.addView(label(text, 12f, coral, bold = true).apply {
                setPadding(dp(4), dp(12), dp(4), dp(6))
            })
        }

        fun cardItem(title: String, subtitle: String? = null, onClick: () -> Unit) {
            val item = column().apply {
                background = shape(panel, 10)
                pad(14, 12)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog.dismiss()
                    onClick()
                }
                addView(label(title, 15f, bold = true))
                if (subtitle != null) {
                    addView(label(subtitle, 12f, muted).apply { setPadding(0, dp(2), 0, 0) })
                }
            }
            val lp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
            body.addView(item, lp)
        }

        fun openPicker(mediaOnly: Boolean) {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            if (mediaOnly) picker.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "audio/*"))
            startActivityForResult(picker, if (mediaOnly) 10 else 11)
        }

        sectionTitle(tr("Ajouter une source"))
        cardItem(tr("Playlist M3U"), tr("Importer depuis un fichier ou une adresse")) {
            val opts = arrayOf(tr("Fichier"), tr("Adresse"))
            AlertDialog.Builder(this).setTitle(tr("Playlist M3U")).setItems(opts) { _, i ->
                if (i == 0) openPicker(false) else address("playlist")
            }.show()
        }
        cardItem(tr("Compte Xtream"), tr("Serveur, identifiant et mot de passe")) {
            address("xtream")
        }
        cardItem(tr("Vidéo ou audio"), tr("Ouvrir un fichier local ou une adresse")) {
            val opts = arrayOf(tr("Fichier"), tr("Adresse"))
            AlertDialog.Builder(this).setTitle(tr("Vidéo ou audio")).setItems(opts) { _, i ->
                if (i == 0) openPicker(true) else address("media")
            }.show()
        }

        sectionTitle(tr("Bibliothèque"))
        cardItem(tr("Gérer les sources"), tr("Actualiser ou retirer des sources")) {
            manage()
        }

        sectionTitle(tr("Préférences"))
        cardItem(tr("Langue"), InterfaceLanguage.options[InterfaceLanguage.tag]) {
            val languages = InterfaceLanguage.options
            AlertDialog.Builder(this).setTitle(tr("Langue")).setSingleChoiceItems(
                languages.values.toTypedArray(), languages.keys.indexOf(InterfaceLanguage.tag)
            ) { d, index ->
                d.dismiss()
                InterfaceLanguage.choose(this, languages.keys.elementAt(index))
                recreate()
            }.show()
        }
        val playerPrefs = getSharedPreferences("trame", Context.MODE_PRIVATE)
        val audioOpts = listOf("" to tr("Automatique"), "fr" to "Français", "en" to "English",
            "es" to "Español", "it" to "Italiano", "de" to "Deutsch", "nl" to "Nederlands")
        val currentAudio = playerPrefs.getString("preferredAudioLanguage", "").orEmpty()
        cardItem(tr("Langue audio par défaut"), audioOpts.find { it.first == currentAudio }?.second ?: tr("Automatique")) {
            val selected = audioOpts.indexOfFirst { it.first == currentAudio }.coerceAtLeast(0)
            AlertDialog.Builder(this).setTitle(tr("Langue audio par défaut"))
                .setSingleChoiceItems(audioOpts.map { it.second }.toTypedArray(), selected) { d, idx ->
                    playerPrefs.edit().putString("preferredAudioLanguage", audioOpts[idx].first).apply()
                    d.dismiss()
                }.show()
        }
        val subOpts = listOf("" to tr("Automatique"), "off" to tr("Désactivés"), "fr" to "Français",
            "en" to "English", "es" to "Español", "it" to "Italiano", "de" to "Deutsch", "nl" to "Nederlands")
        val currentSub = playerPrefs.getString("preferredSubtitleLanguage", "").orEmpty()
        cardItem(tr("Sous-titres par défaut"), subOpts.find { it.first == currentSub }?.second ?: tr("Automatique")) {
            val selected = subOpts.indexOfFirst { it.first == currentSub }.coerceAtLeast(0)
            AlertDialog.Builder(this).setTitle(tr("Sous-titres par défaut"))
                .setSingleChoiceItems(subOpts.map { it.second }.toTypedArray(), selected) { d, idx ->
                    playerPrefs.edit().putString("preferredSubtitleLanguage", subOpts[idx].first).apply()
                    d.dismiss()
                }.show()
        }
        val sizeOpts = listOf("small" to tr("Petite"), "normal" to tr("Normale"), "large" to tr("Grande"))
        val currentSize = playerPrefs.getString("subtitleSize", "normal")
        cardItem(tr("Taille des sous-titres"), sizeOpts.find { it.first == currentSize }?.second ?: tr("Normale")) {
            val selected = sizeOpts.indexOfFirst { it.first == currentSize }.coerceAtLeast(1)
            AlertDialog.Builder(this).setTitle(tr("Taille des sous-titres"))
                .setSingleChoiceItems(sizeOpts.map { it.second }.toTypedArray(), selected) { d, idx ->
                    playerPrefs.edit().putString("subtitleSize", sizeOpts[idx].first).apply()
                    d.dismiss()
                }.show()
        }

        sectionTitle(tr("Sauvegarde"))
        cardItem(tr("Exporter une sauvegarde chiffrée…")) {
            val create = Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, "trame-backup.tramebackup")
            startActivityForResult(create, 12)
        }
        cardItem(tr("Importer une sauvegarde chiffrée…")) {
            val openDoc = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
            startActivityForResult(openDoc, 13)
        }

        dialog = AlertDialog.Builder(this)
            .setTitle(tr("Paramètres"))
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton(tr("Fermer"), null)
            .create()
        dialog.show()
    }

    private fun address(kind: String) {
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        fun field(label: String, type: Int) = EditText(this).apply {
            hint = label
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or type
            form.addView(this)
        }
        val url = field("https://…", InputType.TYPE_TEXT_VARIATION_URI)
        val playlistName = if (kind == "playlist") field(tr("Nom de la playlist (facultatif)"), InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) else null
        val user = if (kind == "xtream") field(tr("Identifiant"), InputType.TYPE_TEXT_VARIATION_NORMAL) else null
        val pass = if (kind == "xtream") field(tr("Mot de passe"), InputType.TYPE_TEXT_VARIATION_PASSWORD) else null
        val sections = listOf("live", "movies", "series")
        val labels = listOf("Direct", "Films", "Séries")
        val picker = if (kind == "xtream") Spinner(this).also {
            it.contentDescription = tr("Catalogue")
            it.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf(tr("Tout le catalogue")) + labels.map { tr(it) })
            form.addView(it)
        } else null
        form.addView(TextView(this).apply {
            text = tr("Les adresses et identifiants sont conservés dans la bibliothèque de cet appareil. En HTTP, ils circulent en clair.")
            setTextColor(muted)
            setPadding(0, dp(8), 0, 0)
        })
        val dialog = AlertDialog.Builder(this).setTitle(when (kind) {
            "xtream" -> tr("Serveur Xtream"); "playlist" -> tr("Adresse de la playlist"); else -> tr("Adresse du média")
        }).setView(ScrollView(this).apply { addView(form) }).setNegativeButton(tr("Annuler"), null).setPositiveButton(tr("Ajouter"), null).create()
        dialog.show()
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
        val input = EditText(this).apply {
            hint = tr("Mot de passe de chiffrement")
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = column().apply { pad(20, 8); addView(input) }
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
