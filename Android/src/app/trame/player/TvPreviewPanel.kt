package app.trame.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView

internal class TvPreviewPanel(
    context: Context,
    private val bindPoster: (ImageView, Title, Int) -> Unit,
    private val cancelPoster: (ImageView) -> Unit
) : LinearLayout(context) {
    private val posterBox: FrameLayout
    private val posterView: ImageView
    private val progressTrack: LinearLayout
    private val progressFill: View
    private val progressRest: View
    private val badgeLabel: TextView
    private val metaLabel: TextView
    private val titleLabel: TextView
    private val subtitleLabel: TextView
    private val remainingLabel: TextView
    private val genresLabel: TextView
    private val recapEyebrow: TextView
    private val recapBody: TextView
    private val directorLabel: TextView
    private val castLabel: TextView
    private val epgBox: LinearLayout
    private val epgNowTitle: TextView
    private val epgProgressTrack: LinearLayout
    private val epgProgressFill: View
    private val epgProgressRest: View
    private val epgNextTitle: TextView
    private val hintLabel: TextView
    private val contentBox: LinearLayout
    private val emptyHint: TextView

    var currentUrl: String? = null
        private set

    init {
        orientation = VERTICAL
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF1D1F27.toInt(), 0xFF14151A.toInt())
        ).apply {
            cornerRadius = context.dp(16).toFloat()
            setStroke(context.dp(1).coerceAtLeast(1), 0x22FFFFFF)
        }
        setPadding(context.dp(20), context.dp(18), context.dp(20), context.dp(16))

        emptyHint = context.label(tr("Sélectionnez un titre pour voir son résumé."), 13.5f, muted).apply {
            gravity = Gravity.CENTER
            visibility = View.VISIBLE
        }
        addView(emptyHint, LayoutParams(-1, -1))

        contentBox = context.column().apply {
            visibility = View.GONE
        }
        addView(contentBox, LayoutParams(-1, -1))

        val headerRow = context.row().apply {
            gravity = Gravity.TOP
        }
        posterView = ImageView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        progressFill = View(context).apply { setBackgroundColor(coral) }
        progressRest = View(context)
        progressTrack = context.row().apply {
            weightSum = 1000f
            setBackgroundColor(0x73000000)
            visibility = View.GONE
            addView(progressFill, LayoutParams(0, -1, 0f))
            addView(progressRest, LayoutParams(0, -1, 1000f))
        }
        posterBox = FrameLayout(context).apply {
            background = context.shape(ink, 10).apply {
                setStroke(context.dp(1).coerceAtLeast(1), 0x22FFFFFF)
            }
            clipToOutline = true
            addView(posterView, FrameLayout.LayoutParams(-1, -1))
            addView(progressTrack, FrameLayout.LayoutParams(-1, context.dp(3), Gravity.BOTTOM))
        }
        headerRow.addView(posterBox, LayoutParams(context.dp(88), context.dp(132)).apply {
            marginEnd = context.dp(14)
        })

        val headerInfo = context.column()
        val topMetaRow = context.row()
        badgeLabel = context.label("", 10.5f, coral, bold = true).apply {
            isSingleLine = true
            setPadding(context.dp(7), context.dp(2), context.dp(7), context.dp(2))
            visibility = View.GONE
        }
        topMetaRow.addView(badgeLabel, LayoutParams(-2, -2).apply { marginEnd = context.dp(8) })
        metaLabel = context.label("", 12f, 0xD8F6F3F0.toInt(), bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        topMetaRow.addView(metaLabel, weight())
        headerInfo.addView(topMetaRow, LayoutParams(-1, -2))

        titleLabel = context.label("", 19f, paper, bold = true).apply {
            typeface = Typeface.SERIF
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(6), 0, context.dp(4))
        }
        headerInfo.addView(titleLabel, LayoutParams(-1, -2))

        subtitleLabel = context.label("", 12f, muted).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        headerInfo.addView(subtitleLabel, LayoutParams(-1, -2))

        remainingLabel = context.label("", 12f, coral, bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(6), 0, 0)
            visibility = View.GONE
        }
        headerInfo.addView(remainingLabel, LayoutParams(-1, -2))

        headerRow.addView(headerInfo, weight())
        contentBox.addView(headerRow, LayoutParams(-1, -2))

        contentBox.addView(View(context).apply { setBackgroundColor(0x18FFFFFF) },
            LayoutParams(-1, context.dp(1).coerceAtLeast(1)).apply {
                topMargin = context.dp(14)
                bottomMargin = context.dp(12)
            })

        genresLabel = context.label("", 12f, 0xE0FFB199.toInt(), bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, context.dp(8))
            visibility = View.GONE
        }
        contentBox.addView(genresLabel, LayoutParams(-1, -2))

        recapEyebrow = context.label(tr("Résumé").uppercase(InterfaceLanguage.locale), 10.5f, coral, bold = true).apply {
            letterSpacing = 0.12f
            setPadding(0, 0, 0, context.dp(4))
        }
        contentBox.addView(recapEyebrow, LayoutParams(-1, -2))

        recapBody = context.label("", 13.5f, 0xE6F6F3F0.toInt()).apply {
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(context.dp(3).toFloat(), 1f)
        }
        contentBox.addView(recapBody, LayoutParams(-1, -2))

        directorLabel = context.label("", 12f, muted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(10), 0, 0)
            visibility = View.GONE
        }
        contentBox.addView(directorLabel, LayoutParams(-1, -2))

        castLabel = context.label("", 12f, muted).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(4), 0, 0)
            visibility = View.GONE
        }
        contentBox.addView(castLabel, LayoutParams(-1, -2))

        epgProgressFill = View(context).apply { setBackgroundColor(coral) }
        epgProgressRest = View(context)
        epgProgressTrack = context.row().apply {
            weightSum = 1000f
            background = context.shape(0x33FFFFFF, 3)
            clipToOutline = true
            addView(epgProgressFill, LayoutParams(0, -1, 0f))
            addView(epgProgressRest, LayoutParams(0, -1, 1000f))
        }
        epgNowTitle = context.label("", 13.5f, paper, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        epgNextTitle = context.label("", 12f, muted).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(6), 0, 0)
            visibility = View.GONE
        }
        epgBox = context.column().apply {
            visibility = View.GONE
            setPadding(0, context.dp(6), 0, 0)
            addView(context.label(tr("En ce moment").uppercase(InterfaceLanguage.locale), 10.5f, coral, bold = true).apply {
                letterSpacing = 0.12f
                setPadding(0, 0, 0, context.dp(4))
            })
            addView(epgNowTitle, LayoutParams(-1, -2))
            addView(epgProgressTrack, LayoutParams(-1, context.dp(4)).apply { topMargin = context.dp(6) })
            addView(epgNextTitle, LayoutParams(-1, -2))
        }
        contentBox.addView(epgBox, LayoutParams(-1, -2))

        contentBox.addView(Space(context), LayoutParams(-1, 0, 1f))

        hintLabel = context.label("", 11.5f, 0x99B8B7BE.toInt()).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(10), 0, 0)
        }
        contentBox.addView(hintLabel, LayoutParams(-1, -2))
    }

    fun clear() {
        currentUrl = null
        cancelPoster(posterView)
        contentBox.visibility = View.GONE
        emptyHint.visibility = View.VISIBLE
    }

    fun show(
        item: Title,
        details: TitleDetails?,
        loading: Boolean,
        epg: EpgNowNext? = null,
        lastEpisode: EpisodeProgress? = null
    ) {
        val urlChanged = currentUrl != item.url
        currentUrl = item.url
        emptyHint.visibility = View.GONE
        contentBox.visibility = View.VISIBLE

        val isEdition = editions.any { it.url == item.url }
        val portrait = !isEdition && (item.category == Category.MOVIES || item.category == Category.SERIES)
        val targetW = context.dp(if (portrait) 84 else 124)
        val targetH = context.dp(if (portrait) 126 else 74)
        val lp = posterBox.layoutParams as LayoutParams
        if (lp.width != targetW || lp.height != targetH) {
            lp.width = targetW
            lp.height = targetH
            posterBox.layoutParams = lp
        }
        if (urlChanged) {
            bindPoster(posterView, item, 480)
        }

        if (item.progress > 0f) {
            progressTrack.visibility = View.VISIBLE
            val permille = (item.progress.coerceIn(0.03f, 1f) * 1000f)
            (progressFill.layoutParams as LayoutParams).weight = permille
            (progressRest.layoutParams as LayoutParams).weight = 1000f - permille
            progressTrack.requestLayout()
            remainingLabel.text = item.remainingLabel
            remainingLabel.visibility = if (item.remainingLabel.isNotEmpty()) View.VISIBLE else View.GONE
        } else if (lastEpisode != null && item.episodes) {
            progressTrack.visibility = if (lastEpisode.progress > 0f && !lastEpisode.watched) View.VISIBLE else View.GONE
            if (lastEpisode.progress > 0f) {
                val permille = (lastEpisode.progress.coerceIn(0.03f, 1f) * 1000f)
                (progressFill.layoutParams as LayoutParams).weight = permille
                (progressRest.layoutParams as LayoutParams).weight = 1000f - permille
                progressTrack.requestLayout()
            }
            val tag = if (lastEpisode.season > 0) "S${lastEpisode.season} · E${lastEpisode.episodeNum}" else "E${lastEpisode.episodeNum}"
            remainingLabel.text = "${tr("Reprendre")} · $tag"
            remainingLabel.visibility = View.VISIBLE
        } else {
            progressTrack.visibility = View.GONE
            remainingLabel.visibility = View.GONE
        }

        val badgeSpec = when {
            item.episodes || item.category == Category.SERIES -> Triple(tr("Série"), 0x247AA2FF, 0xFF9BB8FF.toInt())
            item.category == Category.LIVE -> Triple(tr("Direct"), 0x24FF6B6B, 0xFFFF8C8C.toInt())
            item.category == Category.MOVIES -> Triple(tr("Film"), 0x22FF967A, 0xFFFFB199.toInt())
            else -> null
        }
        if (badgeSpec != null) {
            badgeLabel.text = badgeSpec.first
            badgeLabel.setTextColor(badgeSpec.third)
            badgeLabel.background = context.shape(badgeSpec.second, 6)
            badgeLabel.visibility = View.VISIBLE
        } else {
            badgeLabel.visibility = View.GONE
        }

        val metaParts = buildList {
            details?.year?.let { add(it) }
            details?.rating?.let { add("★ $it") }
            details?.duration?.let { add(it) }
        }
        metaLabel.text = metaParts.joinToString(" · ")
        metaLabel.visibility = if (metaParts.isNotEmpty()) View.VISIBLE else View.GONE

        titleLabel.text = item.name
        subtitleLabel.text = item.subtitle

        val genres = details?.genres
        if (!genres.isNullOrBlank()) {
            genresLabel.text = genres
            genresLabel.visibility = View.VISIBLE
        } else {
            genresLabel.visibility = View.GONE
        }

        val plot = details?.plot ?: item.plot
        if (item.category == Category.LIVE && epg != null && epg.hasData) {
            epgBox.visibility = View.VISIBLE
            val nowProg = epg.now
            if (nowProg != null) {
                epgNowTitle.text = nowProg.title
                val p = nowProg.progressAt()
                if (p > 0f) {
                    epgProgressTrack.visibility = View.VISIBLE
                    val permille = (p.coerceIn(0.02f, 1f) * 1000f)
                    (epgProgressFill.layoutParams as LayoutParams).weight = permille
                    (epgProgressRest.layoutParams as LayoutParams).weight = 1000f - permille
                    epgProgressTrack.requestLayout()
                } else {
                    epgProgressTrack.visibility = View.GONE
                }
            } else {
                epgNowTitle.text = item.name
                epgProgressTrack.visibility = View.GONE
            }
            val nextProg = epg.next
            if (nextProg != null) {
                epgNextTitle.text = "${tr("À suivre")} : ${nextProg.title}"
                epgNextTitle.visibility = View.VISIBLE
            } else {
                epgNextTitle.visibility = View.GONE
            }
            if (!nowProg?.description.isNullOrBlank()) {
                recapEyebrow.visibility = View.GONE
                recapBody.text = nowProg?.description
                recapBody.setTextColor(0xD8F6F3F0.toInt())
                recapBody.typeface = Typeface.DEFAULT
            } else {
                recapEyebrow.visibility = View.GONE
                recapBody.text = ""
            }
        } else {
            epgBox.visibility = View.GONE
            when {
                !plot.isNullOrBlank() -> {
                    recapEyebrow.visibility = View.VISIBLE
                    recapBody.text = plot
                    recapBody.setTextColor(0xE6F6F3F0.toInt())
                    recapBody.typeface = Typeface.DEFAULT
                }
                loading -> {
                    recapEyebrow.visibility = View.VISIBLE
                    recapBody.text = tr("Chargement du résumé…")
                    recapBody.setTextColor(muted)
                    recapBody.setTypeface(null, Typeface.ITALIC)
                }
                item.category == Category.LIVE -> {
                    recapEyebrow.visibility = View.GONE
                    recapBody.text = tr("Chaîne en direct") + " · " + item.subtitle
                    recapBody.setTextColor(muted)
                    recapBody.typeface = Typeface.DEFAULT
                }
                else -> {
                    recapEyebrow.visibility = View.VISIBLE
                    recapBody.text = tr("Aucun résumé disponible.")
                    recapBody.setTextColor(muted)
                    recapBody.setTypeface(null, Typeface.ITALIC)
                }
            }
        }

        val director = details?.director
        if (!director.isNullOrBlank()) {
            directorLabel.text = "${tr("Réalisation")} : $director"
            directorLabel.visibility = View.VISIBLE
        } else {
            directorLabel.visibility = View.GONE
        }

        val cast = details?.cast
        if (!cast.isNullOrBlank()) {
            castLabel.text = "${tr("Avec")} : $cast"
            castLabel.visibility = View.VISIBLE
        } else {
            castLabel.visibility = View.GONE
        }

        hintLabel.text = when {
            item.episodes -> tr("OK pour voir les épisodes · Menu pour plus d’options")
            item.category == Category.MOVIES -> tr("OK pour voir la fiche · Menu pour plus d’options")
            else -> tr("OK pour regarder · Menu pour plus d’options")
        }
    }
}
