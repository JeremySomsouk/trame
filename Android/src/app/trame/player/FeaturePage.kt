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
    private val explore: (String) -> Unit = {}
) : ScrollView(context) {
    private val sections = context.column()
    private val images = mutableListOf<ImageView>()
    private var shown: HomeFeed? = null
    private var heroPlayButton: View? = null

    init {
        isFillViewport = true
        clipChildren = false
        val body = context.column().apply {
            if (context.isTv()) {
                setPadding(context.dp(24), context.dp(18), context.dp(24), context.dp(24))
            } else {
                pad(Spacing.LG, Spacing.MD)
            }
            clipChildren = false
            clipToPadding = false
        }
        addView(body)
        body.addView(context.label(tr("À l’affiche"), 27f, bold = true).apply {
            setPadding(0, 0, 0, context.dp(Spacing.LG))
            markHeading()
        })
        sections.clipChildren = false
        sections.clipToPadding = false
        body.addView(sections)
    }

    fun clear() {
        images.forEach(cancelPoster)
        images.clear()
        sections.removeAllViews()
        heroPlayButton = null
        shown = null
    }

    fun render(feed: HomeFeed?) {
        if (feed != null && feed == shown) return
        clear()
        shown = feed
        val latest = feed?.recent?.firstOrNull()
        val lead = latest ?: feed?.recommendations?.firstOrNull()
        if (lead == null || feed == null) {
            sections.addView(context.label(if (feed == null) tr("Impossible de lire la bibliothèque.") else tr("Aucun titre disponible."), 15f, muted))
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
                    ))
                    addView(context.label(
                        tr("Scanner un QR code pour saisir Xtream ou M3U"),
                        12f, muted
                    ).apply { setPadding(0, context.dp(2), 0, 0) })
                }
                addView(textCol, weight())
                addView(context.label("+ " + tr("Source"), 13f, paper, bold = true).apply {
                    pad(12, 6)
                    pillSurface(0x28ff967a, 0x66ff967a, 16)
                })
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
        discoverRail(feed.discover)
        rail(tr("Autres lectures récentes"), feed.recent.drop(1))
        rail(if (demo) tr("Les études de mouvement") else tr("Recommandations"),
            if (latest == null) feed.recommendations.drop(1) else feed.recommendations)
        if (context.isTv() && !hasFocus()) {
            heroPlayButton?.post { if (isShown && !hasFocus()) heroPlayButton?.requestFocus() }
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
            setPadding(0, 0, 0, context.dp(if (item.progress > 0f) 10 else 12))
        })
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
        controls.addView(heart, LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply {
            marginStart = context.dp(Spacing.MD)
        })
        caption.addView(controls)
        return hero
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
        val height = if (personal) { if (tv) 150 else 138 } else { if (tv) 104 else 87 }
        for ((index, item) in items.withIndex()) {
            val portrait = personal && (item.category == Category.MOVIES || item.category == Category.SERIES)
            val width = if (portrait) height * 2 / 3 else height * 16 / 9
            val card = context.column().apply {
                surface(ink, 8)
                pad(4, 4)
                tvFocusRing(8, 1.04f)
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
                background = context.shape(panel, 5)
                clipToOutline = true
            }
            val image = artwork(item, 384)
            thumbBox.addView(image, -1, -1)
            if (item.progress > 0f) {
                val track = FrameLayout(context).apply { setBackgroundColor(0x73000000) }
                val fill = View(context).apply { setBackgroundColor(coral) }
                track.addView(fill, FrameLayout.LayoutParams(
                    (context.dp(width) * item.progress.coerceIn(0f, 1f)).toInt().coerceAtLeast(context.dp(4)),
                    -1
                ))
                thumbBox.addView(track, FrameLayout.LayoutParams(-1, context.dp(3), Gravity.BOTTOM))
            }
            card.addView(thumbBox, -1, context.dp(height))
            card.addView(context.label(item.name, 15f, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, context.dp(6), 0, 0)
            })
            val meta = item.remainingLabel.ifEmpty { item.subtitle }
            card.addView(context.label(meta, 12f, if (item.remainingLabel.isNotEmpty()) coral else muted).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            })
            cards.addView(card, LinearLayout.LayoutParams(context.dp(width), -2).apply {
                if (index < items.lastIndex) marginEnd = context.dp(12)
            })
        }
        rail.addView(cards)
        sections.addView(rail)
    }
}
