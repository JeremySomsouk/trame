package app.trame.player

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.*

internal class FeaturePage(
    context: Context,
    private val watch: (Title) -> Unit,
    private val favorite: (Title) -> Unit,
    private val bindPoster: (ImageView, Title, Int) -> Unit,
    private val cancelPoster: (ImageView) -> Unit,
    private val explore: (String) -> Unit = {}
) : ScrollView(context) {
    private val sections = context.column()
    private val images = mutableListOf<ImageView>()
    private var shown: HomeFeed? = null

    init {
        isFillViewport = true
        val body = context.column().apply { pad(16, 12) }
        addView(body)
        body.addView(context.label(tr("À l’affiche"), 27f, bold = true).apply { setPadding(0, 0, 0, context.dp(14)) })
        body.addView(sections)
    }

    fun clear() {
        images.forEach(cancelPoster)
        images.clear()
        sections.removeAllViews()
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
        sections.addView(hero(lead, when {
            latest != null -> tr("Dernière lecture").uppercase(InterfaceLanguage.locale)
            demo -> tr("Éditions Trame").uppercase(InterfaceLanguage.locale)
            else -> tr("À découvrir").uppercase(InterfaceLanguage.locale)
        }))
        discoverRail(feed.discover)
        rail(tr("Autres lectures récentes"), feed.recent.drop(1))
        rail(if (demo) tr("Les études de mouvement") else tr("Recommandations"),
            if (latest == null) feed.recommendations.drop(1) else feed.recommendations)
    }

    private fun discoverRail(filters: List<QuickFilter>) {
        if (filters.isEmpty()) return
        sections.addView(context.label(tr("Explorer"), 18f, bold = true).apply {
            setPadding(0, context.dp(22), 0, context.dp(10))
        })
        val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val pills = context.row()
        for ((index, chip) in filters.withIndex()) {
            val caption = tr(chip.rawLabel) + if (chip.count > 0) " · ${chip.count}" else ""
            val button = context.action(caption) { explore(chip.path) }.apply {
                minHeight = context.dp(38)
                minimumHeight = context.dp(38)
                pad(13, 0)
                textSize = 13f
                surface(panel, 18)
            }
            pills.addView(button, LinearLayout.LayoutParams(-2, context.dp(38)).apply {
                if (index < filters.lastIndex) marginEnd = context.dp(8)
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
        }
        val caption = context.column().apply {
            id = View.generateViewId()
            gravity = Gravity.BOTTOM
            minimumHeight = context.dp(300)
            setPadding(context.dp(18), context.dp(96), context.dp(18), context.dp(18))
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
            setPadding(0, 0, 0, context.dp(12))
        })
        val controls = context.row()
        val playLabel = when {
            item.episodes -> tr("Épisodes")
            item.progress > 0f -> tr("Reprendre")
            else -> tr("Regarder")
        }
        val play = context.action(playLabel) { watch(item) }.apply {
            surface(coral, 6)
            setTextColor(ink)
            pad(15, 0)
            val icon = context.getDrawable(R.drawable.ic_play)!!.mutate().apply {
                setTint(ink)
                setBounds(0, 0, context.dp(15), context.dp(15))
            }
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = context.dp(8)
        }
        controls.addView(play)
        val heart = context.iconButton(if (item.favorite) R.drawable.ic_heart_on else R.drawable.ic_heart,
            item.favoriteAction) { favorite(item) }
        controls.addView(heart, LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply {
            marginStart = context.dp(8)
        })
        caption.addView(controls)
        return hero
    }

    private fun rail(heading: String, items: List<Title>) {
        if (items.isEmpty()) return
        sections.addView(context.label(heading, 18f, bold = true).apply {
            setPadding(0, context.dp(24), 0, context.dp(10))
        })
        val rail = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val cards = context.row().apply { gravity = Gravity.TOP }
        val personal = items.any { item -> editions.none { it.url == item.url } }
        val height = if (personal) 138 else 87
        for ((index, item) in items.withIndex()) {
            val portrait = personal && (item.category == Category.MOVIES || item.category == Category.SERIES)
            val width = if (portrait) height * 2 / 3 else height * 16 / 9
            val card = context.column().apply {
                surface(ink, 5)
                isFocusable = true
                contentDescription = if (item.episodes) tr("Épisodes de {0}", item.name) else tr("Lire") + " " + item.name
                setOnClickListener { watch(item) }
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
            card.addView(context.label(item.subtitle, 12f, muted).apply {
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
