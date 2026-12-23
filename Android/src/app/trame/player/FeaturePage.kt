package app.trame.player

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.*

internal class FeaturePage(
    context: Context,
    private val watch: (Title) -> Unit,
    private val favorite: (Title) -> Unit,
    private val bindPoster: (ImageView, Title, Int) -> Unit,
    private val cancelPoster: (ImageView) -> Unit,
    private val onAddSource: () -> Unit = {},
    private val onLongPress: (Title) -> Unit = {},
    private val onLoadDetails: (Title, (TitleDetails) -> Unit) -> Unit = { _, _ -> },
    private val explore: (String) -> Unit = {}
) : ScrollView(context) {
    private val sections = context.column()
    private val images = mutableListOf<ImageView>()
    private var shown: HomeFeed? = null
    private var heroPlayButton: View? = null
    private var heroHeartButton: View? = null
    private var heroPlotToken = 0

    init {
        isFillViewport = true
        clipChildren = false
        val body = context.column().apply {
            if (context.isTv()) {
                setPadding(context.dp(28), context.dp(22), context.dp(32), context.dp(28))
            } else {
                pad(Spacing.LG, Spacing.MD)
            }
            clipChildren = false
            clipToPadding = false
        }
        addView(body)
        body.addView(context.label(tr("À l’affiche"), if (context.isTv()) 24f else 27f, bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, context.dp(if (context.isTv()) 14 else Spacing.LG))
            markHeading()
        })
        sections.clipChildren = false
        sections.clipToPadding = false
        body.addView(sections)
    }

    fun clear() {
        heroPlotToken++
        images.forEach(cancelPoster)
        images.clear()
        sections.removeAllViews()
        heroPlayButton = null
        heroHeartButton = null
        shown = null
    }

    fun render(feed: HomeFeed?, errorDetail: String? = null) {
        if (feed != null && feed == shown) return
        val heartWasFocused = heroHeartButton?.hasFocus() == true
        val prevScrollY = scrollY
        clear()
        shown = feed
        val latest = feed?.recent?.firstOrNull()
        val lead = latest ?: feed?.recommendations?.firstOrNull()
        if (lead == null || feed == null) {
            val msg = if (feed == null) {
                if (!errorDetail.isNullOrBlank()) "${tr("Impossible de lire la bibliothèque.")}\n$errorDetail"
                else tr("Impossible de lire la bibliothèque.")
            } else tr("Aucun titre disponible.")
            sections.addView(context.label(msg, 15f, muted))
            return
        }

        val demo = editions.any { it.url == lead.url }
        if (demo) {
            val setupCard = context.row().apply {
                background = context.shape(panel, 12).apply {
                    setStroke(context.dp(1).coerceAtLeast(1), 0x40ff967a)
                }
                pad(Spacing.LG, Spacing.MD)
                isClickable = true
                tvFocusRing(12, 1.02f)
                setOnClickListener { onAddSource() }
                val textCol = context.column().apply {
                    addView(context.label(
                        if (context.isTv()) tr("Configurer depuis un téléphone") else tr("Ajouter une source"),
                        15f, coral, bold = true
                    ).apply {
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    addView(context.label(
                        tr("Scanner un QR code pour saisir Xtream ou M3U"),
                        12f, muted
                    ).apply {
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, context.dp(2), 0, 0)
                    })
                }
                addView(textCol, weight())
                addView(context.label("+ " + tr("Source"), 13f, paper, bold = true).apply {
                    isSingleLine = true
                    pad(12, 6)
                    pillSurface(0x28ff967a, 0x66ff967a, 16)
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(12) })
            }
            sections.addView(setupCard, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = context.dp(Spacing.MD)
            })
        }
        sections.addView(hero(lead, when {
            latest != null -> tr("Dernière lecture").uppercase(InterfaceLanguage.locale)
            demo -> tr("Éditions Trame").uppercase(InterfaceLanguage.locale)
            else -> tr("À découvrir").uppercase(InterfaceLanguage.locale)
        }))
        val continueList = feed.continueWatching.filter { it.url != lead.url }
        rail(tr("Reprendre la lecture"), continueList)
        discoverRail(feed.discover)
        rail(tr("Films ajoutés récemment"), feed.recentMovies)
        rail(tr("Séries ajoutées récemment"), feed.recentSeries)
        rail(tr("Favoris"), feed.favorites)
        rail(tr("Autres lectures récentes"), feed.recent.drop(1).filter { r -> continueList.none { it.url == r.url } })
        rail(if (demo) tr("Les études de mouvement") else tr("Recommandations"),
            if (latest == null) feed.recommendations.drop(1) else feed.recommendations)
        if (context.isTv() && !hasFocus()) {
            val restore = if (heartWasFocused) heroHeartButton else heroPlayButton
            restore?.post { if (isShown && !hasFocus()) restore.requestFocus() }
        }
        if (prevScrollY > 0) {
            post { if (isShown) scrollTo(0, prevScrollY) }
        }
    }

    fun focusPrimary() {
        val target = heroPlayButton ?: findFirstFocusable()
        target?.post { target.requestFocus() }
    }

    private fun discoverRail(filters: List<QuickFilter>) {
        if (filters.isEmpty()) return
        sections.addView(context.label(tr("Explorer"), 18f, bold = true).apply {
            setPadding(0, context.dp(22), 0, context.dp(10))
            markHeading()
        })
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            setPadding(0, context.dp(4), 0, context.dp(4))
        }
        val pills = context.row().apply { clipChildren = false }
        for ((index, chip) in filters.withIndex()) {
            val caption = tr(chip.rawLabel) + if (chip.count > 0) " · ${chip.count}" else ""
            val button = context.action(caption) { explore(chip.path) }.apply {
                minHeight = context.dp(48)
                minimumHeight = context.dp(48)
                pad(14, 0)
                textSize = 13f
                surface(panel, 24)
                tvFocusRing(24, 1.05f)
                if (context.isTv()) {
                    val prevFocus = onFocusChangeListener
                    onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                        prevFocus?.onFocusChange(v, hasFocus)
                        if (hasFocus) {
                            scroll.smoothScrollTo((v.left - (scroll.width - v.width) / 2).coerceAtLeast(0), 0)
                        }
                    }
                }
            }
            pills.addView(button, LinearLayout.LayoutParams(-2, context.dp(48)).apply {
                if (index < filters.lastIndex) marginEnd = context.dp(Spacing.SM)
            })
        }
        scroll.addView(pills)
        sections.addView(scroll)
    }

    private fun artwork(item: Title, pixels: Int) = ImageView(context).also { view ->
        images.add(view)
        bindPoster(view, item, pixels)
    }

    private fun hero(item: Title, eyebrow: String): View {
        if (context.isTv()) return tvHero(item, eyebrow)
        val hero = RelativeLayout(context).apply {
            background = context.shape(panel, 8)
            clipToOutline = true
            setOnLongClickListener { onLongPress(item); true }
        }
        val caption = context.column().apply {
            id = View.generateViewId()
            gravity = Gravity.BOTTOM
            minimumHeight = context.dp(if (context.isTv()) 236 else 300)
            setPadding(context.dp(18), context.dp(if (context.isTv()) 64 else 96), context.dp(18), context.dp(18))
        }
        fun backdrop() = RelativeLayout.LayoutParams(-1, -1).apply {
            addRule(RelativeLayout.ALIGN_TOP, caption.id)
            addRule(RelativeLayout.ALIGN_BOTTOM, caption.id)
        }
        hero.addView(artwork(item, 960), backdrop())
        hero.addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x08000000, 0x22000000, 0xef09090b.toInt()))
        }, backdrop())
        hero.addView(caption, RelativeLayout.LayoutParams(-1, -2))
        caption.addView(context.label(eyebrow, 11f, coral, true).apply { letterSpacing = 0.18f })
        caption.addView(context.label(item.name, 34f).apply {
            typeface = Typeface.SERIF
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        })
        caption.addView(context.label(item.subtitle, 14f).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, context.dp(6))
        })
        val heroMeta = context.label("", 12.5f, 0xE0FFB199.toInt(), bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, context.dp(6))
            visibility = View.GONE
        }
        caption.addView(heroMeta, LinearLayout.LayoutParams(-1, -2))
        val heroPlot = context.label(item.plot.orEmpty(), 13.5f, 0xDCF6F3F0.toInt()).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(context.dp(2).toFloat(), 1f)
            setPadding(0, 0, 0, context.dp(if (item.progress > 0f) 10 else 12))
            visibility = if (item.plot.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        caption.addView(heroPlot, LinearLayout.LayoutParams(-1, -2))
        val token = ++heroPlotToken
        onLoadDetails(item) { details ->
            if (token != heroPlotToken) return@onLoadDetails
            val metaParts = buildList {
                details.year?.let { add(it) }
                details.rating?.let { add("★ $it") }
                details.duration?.let { add(it) }
                details.genres?.let { add(it) }
            }
            if (metaParts.isNotEmpty()) {
                heroMeta.text = metaParts.joinToString(" · ")
                heroMeta.visibility = View.VISIBLE
            }
            val plot = details.plot ?: item.plot
            if (!plot.isNullOrBlank()) {
                heroPlot.text = plot
                heroPlot.visibility = View.VISIBLE
            }
        }
        if (item.progress > 0f) {
            val progressRow = context.row().apply {
                val track = context.row().apply {
                    weightSum = 1000f
                    background = context.shape(0x55FFFFFF, 3)
                    clipToOutline = true
                    val permille = (item.progress.coerceIn(0.03f, 1f) * 1000f)
                    addView(View(context).apply { setBackgroundColor(coral) }, LinearLayout.LayoutParams(0, -1, permille))
                    addView(View(context), LinearLayout.LayoutParams(0, -1, 1000f - permille))
                }
                addView(track, LinearLayout.LayoutParams(context.dp(132), context.dp(4)))
                val left = item.remainingLabel
                if (left.isNotEmpty()) {
                    addView(context.label(left, 12f, coral, bold = true).apply {
                        setPadding(context.dp(10), 0, 0, 0)
                        isSingleLine = true
                    })
                }
            }
            caption.addView(progressRow, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = context.dp(14)
            })
        }
        val controls = context.row().apply { clipChildren = false }
        val playLabel = when {
            item.episodes -> tr("Épisodes")
            item.progress > 0f -> tr("Reprendre")
            else -> tr("Regarder")
        }
        val play = context.action(playLabel) { watch(item) }.apply {
            surface(coral, 8)
            tvFocusRing(8, 1.05f, lightRing = true)
            setTextColor(ink)
            pad(16, 0)
            val icon = context.getDrawable(R.drawable.ic_play)!!.mutate().apply {
                setTint(ink)
                setBounds(0, 0, context.dp(15), context.dp(15))
            }
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = context.dp(Spacing.SM)
        }
        heroPlayButton = play
        controls.addView(play)
        val heart = context.iconButton(if (item.favorite) R.drawable.ic_heart_on else R.drawable.ic_heart,
            item.favoriteAction) { favorite(item) }
        heroHeartButton = heart
        controls.addView(heart, LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply {
            marginStart = context.dp(Spacing.MD)
        })
        caption.addView(controls)
        return hero
    }

    private fun tvHero(item: Title, eyebrow: String): View {
        val isEdition = editions.any { it.url == item.url }
        val portrait = !isEdition && (item.category == Category.MOVIES || item.category == Category.SERIES)
        val card = context.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF1F2129.toInt(), 0xFF15161B.toInt())
            ).apply {
                cornerRadius = context.dp(14).toFloat()
                setStroke(context.dp(1).coerceAtLeast(1), 0x24FFFFFF)
            }
            setPadding(context.dp(24), context.dp(20), context.dp(24), context.dp(20))
            clipChildren = false
            clipToPadding = false
        }
        val infoCol = context.column().apply {
            clipChildren = false
            clipToPadding = false
            setPadding(0, 0, context.dp(24), 0)
        }
        infoCol.addView(context.label(eyebrow, 11f, coral, true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            letterSpacing = 0.16f
        })
        infoCol.addView(context.label(item.name, 28f, paper).apply {
            typeface = Typeface.SERIF
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(4), 0, context.dp(4))
        })
        infoCol.addView(context.label(item.subtitle, 13.5f, muted).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, context.dp(6))
        })
        val heroMeta = context.label("", 12.5f, 0xE0FFB199.toInt(), bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, context.dp(6))
            visibility = View.GONE
        }
        infoCol.addView(heroMeta, LinearLayout.LayoutParams(-1, -2))
        val heroPlot = context.label(item.plot.orEmpty(), 13.5f, 0xDCF6F3F0.toInt()).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(context.dp(2).toFloat(), 1f)
            setPadding(0, 0, 0, context.dp(if (item.progress > 0f) 10 else 14))
            visibility = if (item.plot.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        infoCol.addView(heroPlot, LinearLayout.LayoutParams(-1, -2))
        onLoadDetails(item) { details ->
            val metaParts = buildList {
                details.year?.let { add(it) }
                details.rating?.let { add("★ $it") }
                details.duration?.let { add(it) }
                details.genres?.let { add(it) }
            }
            if (metaParts.isNotEmpty()) {
                heroMeta.text = metaParts.joinToString(" · ")
                heroMeta.visibility = View.VISIBLE
            }
            val plot = details.plot ?: item.plot
            if (!plot.isNullOrBlank()) {
                heroPlot.text = plot
                heroPlot.visibility = View.VISIBLE
            }
        }
        if (item.progress > 0f) {
            val progressRow = context.row().apply {
                val track = context.row().apply {
                    weightSum = 1000f
                    background = context.shape(0x44FFFFFF, 3)
                    clipToOutline = true
                    val permille = (item.progress.coerceIn(0.03f, 1f) * 1000f)
                    addView(View(context).apply { setBackgroundColor(coral) }, LinearLayout.LayoutParams(0, -1, permille))
                    addView(View(context), LinearLayout.LayoutParams(0, -1, 1000f - permille))
                }
                addView(track, LinearLayout.LayoutParams(context.dp(140), context.dp(4)))
                val left = item.remainingLabel
                if (left.isNotEmpty()) {
                    addView(context.label(left, 12f, coral, bold = true).apply {
                        setPadding(context.dp(10), 0, 0, 0)
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
            }
            infoCol.addView(progressRow, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = context.dp(14)
            })
        }
        val controls = context.row().apply { clipChildren = false }
        val playLabel = when {
            item.episodes -> tr("Épisodes")
            item.progress > 0f -> tr("Reprendre")
            else -> tr("Regarder")
        }
        val play = context.action(playLabel) { watch(item) }.apply {
            surface(coral, 10)
            tvFocusRing(10, 1.05f, lightRing = true)
            setTextColor(ink)
            pad(18, 0)
            val icon = context.getDrawable(R.drawable.ic_play)!!.mutate().apply {
                setTint(ink)
                setBounds(0, 0, context.dp(15), context.dp(15))
            }
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = context.dp(Spacing.SM)
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                    (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO)
                ) {
                    onLongPress(item)
                    true
                } else false
            }
            setOnLongClickListener { onLongPress(item); true }
        }
        heroPlayButton = play
        controls.addView(play, LinearLayout.LayoutParams(-2, context.dp(48)))
        val heart = context.iconButton(if (item.favorite) R.drawable.ic_heart_on else R.drawable.ic_heart,
            item.favoriteAction) { favorite(item) }
        heroHeartButton = heart
        controls.addView(heart, LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply {
            marginStart = context.dp(Spacing.MD)
        })
        infoCol.addView(controls)
        card.addView(infoCol, weight())

        val frameW = if (portrait) 112 else 256
        val frameH = if (portrait) 168 else 144
        val posterFrame = FrameLayout(context).apply {
            background = context.shape(ink, 10).apply {
                setStroke(context.dp(1).coerceAtLeast(1), 0x22FFFFFF)
            }
            clipToOutline = true
            addView(artwork(item, 640), FrameLayout.LayoutParams(-1, -1))
            if (item.progress > 0f) {
                val track = context.row().apply {
                    weightSum = 1000f
                    setBackgroundColor(0x73000000)
                    val permille = (item.progress.coerceIn(0.03f, 1f) * 1000f)
                    addView(View(context).apply { setBackgroundColor(coral) }, LinearLayout.LayoutParams(0, -1, permille))
                    addView(View(context), LinearLayout.LayoutParams(0, -1, 1000f - permille))
                }
                addView(track, FrameLayout.LayoutParams(-1, context.dp(3), Gravity.BOTTOM))
            }
        }
        card.addView(posterFrame, LinearLayout.LayoutParams(context.dp(frameW), context.dp(frameH)))
        return card
    }

    private fun rail(heading: String, items: List<Title>) {
        if (items.isEmpty()) return
        sections.addView(context.label(heading, 18f, bold = true).apply {
            setPadding(0, context.dp(24), 0, context.dp(10))
            markHeading()
        })
        val rail = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            setPadding(0, context.dp(4), 0, context.dp(6))
        }
        val cards = context.row().apply {
            gravity = Gravity.TOP
            clipChildren = false
        }
        val personal = items.any { item -> editions.none { it.url == item.url } }
        val tv = context.isTv()
        val cardPad = if (tv) 6 else 4
        val thumbHeight = if (personal) { if (tv) 162 else 138 } else { if (tv) 112 else 87 }
        for ((index, item) in items.withIndex()) {
            val portrait = personal && (item.category == Category.MOVIES || item.category == Category.SERIES)
            val thumbWidth = if (portrait) thumbHeight * 2 / 3 else thumbHeight * 16 / 9
            val cardWidth = thumbWidth + cardPad * 2
            val card = context.column().apply {
                if (tv) {
                    pillSurface(0xFF15161B.toInt(), 0x18FFFFFF, 10)
                } else {
                    surface(ink, 8)
                }
                pad(cardPad, cardPad)
                tvFocusRing(if (tv) 10 else 8, 1.04f)
                contentDescription = if (item.episodes) tr("Épisodes de {0}", item.name) else tr("Lire") + " " + item.name
                setOnClickListener { watch(item) }
                setOnLongClickListener { onLongPress(item); true }
                if (tv) {
                    val prevFocus = onFocusChangeListener
                    onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                        prevFocus?.onFocusChange(v, hasFocus)
                        if (hasFocus) {
                            rail.smoothScrollTo((v.left - (rail.width - v.width) / 2).coerceAtLeast(0), 0)
                        }
                    }
                    setOnKeyListener { _, keyCode, event ->
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                            (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_INFO)
                        ) {
                            onLongPress(item)
                            true
                        } else false
                    }
                }
            }
            val thumbBox = FrameLayout(context).apply {
                background = context.shape(panel, 6)
                clipToOutline = true
            }
            val image = artwork(item, 384)
            thumbBox.addView(image, -1, -1)
            if (item.progress > 0f) {
                val track = context.row().apply {
                    weightSum = 1000f
                    setBackgroundColor(0x73000000)
                    val permille = (item.progress.coerceIn(0.03f, 1f) * 1000f)
                    addView(View(context).apply { setBackgroundColor(coral) }, LinearLayout.LayoutParams(0, -1, permille))
                    addView(View(context), LinearLayout.LayoutParams(0, -1, 1000f - permille))
                }
                thumbBox.addView(track, FrameLayout.LayoutParams(-1, context.dp(3), Gravity.BOTTOM))
            }
            card.addView(thumbBox, -1, context.dp(thumbHeight))
            card.addView(context.label(item.name, if (tv) 14f else 15f, bold = true).apply {
                if (tv) isSingleLine = true else maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(context.dp(2), context.dp(7), context.dp(2), 0)
            })
            val meta = item.remainingLabel.ifEmpty {
                buildList {
                    if (item.year > 0) add(item.year.toString())
                    if (item.rating > 0f) add("★ ${String.format(java.util.Locale.US, "%.1f", item.rating)}")
                }.joinToString(" · ").ifEmpty { item.subtitle }
            }
            card.addView(context.label(meta, 12f, if (item.remainingLabel.isNotEmpty()) coral else muted).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(context.dp(2), context.dp(1), context.dp(2), context.dp(2))
            })
            cards.addView(card, LinearLayout.LayoutParams(context.dp(cardWidth), -2).apply {
                if (index < items.lastIndex) marginEnd = context.dp(if (tv) 14 else 12)
            })
        }
        rail.addView(cards)
        sections.addView(rail)
    }
}
