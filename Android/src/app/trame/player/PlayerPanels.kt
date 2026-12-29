package app.trame.player

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

internal fun Activity.playerPanel(title: String, build: LinearLayout.(Dialog) -> Unit): Dialog {
    val dialog = trameDialog(title, maxWidthDp = 420, fixedHeightRatio = .88f, buildBody = build)
    dialog.window?.apply {
        val width = resources.displayMetrics.widthPixels
        setLayout(minOf(dp(420), (width * if (isTv()) .45f else .94f).toInt()), attributes.height)
        setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
        setDimAmount(.18f)
        attributes = attributes.apply { x = dp(if (isTv()) 24 else 8) }
    }
    return dialog
}

// Keep descriptions and artwork out of the Binder transaction and saved instance state.
internal object EpisodeShelf {
    private var series = ""
    private var entries = emptyMap<String, Episode>()
    fun remember(key: String, episodes: List<Episode>, fallback: String?) {
        series = key
        entries = episodes.associate { it.url to it.copy(poster = it.poster ?: fallback) }
    }
    fun get(key: String, url: String) = if (key == series) entries[url] else null
}

internal fun Activity.episodePanel(
    episodes: List<Episode>, numbers: IntArray, current: Int,
    progress: Map<String, EpisodeProgress>, play: (Int, Int) -> Unit,
    mark: (Int, Boolean) -> Unit
): Dialog {
    val posters = Posters()
    val seasons = episodes.indices.groupBy { episodes[it].season }.toSortedMap()
    val keys = seasons.keys.toList()
    var season = keys.indexOf(episodes[current].season)
    var indices = seasons.getValue(keys[season])
    val watched = episodes.map { progress[it.url]?.watched == true }.toMutableList()
    val reset = mutableSetOf<Int>()
    val list = ListView(this).apply {
        divider = ColorDrawable(0x20ffffff)
        dividerHeight = dp(1)
        selector = shape(0x42ff967a, 12).apply { setStroke(dp(2), coral) }
        isVerticalScrollBarEnabled = true
    }
    val adapter = object : BaseAdapter() {
        override fun getCount() = indices.size
        override fun getItem(position: Int) = episodes[indices[position]]
        override fun getItemId(position: Int) = indices[position].toLong()
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val i = indices[position]
            val ep = episodes[i]
            val row = convert as? LinearLayout ?: row().apply {
                pad(10, 10)
                addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = shape(ink, 8)
                    clipToOutline = true
                }, dp(86), dp(62))
                addView(column().apply {
                    pad(10, 0)
                    addView(label("", 12f, coral, true))
                    addView(label("", 15f, paper, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                    addView(label("", 13f, muted).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
                }, weight())
            }
            val image = row.getChildAt(0) as ImageView
            posters.cancel(image)
            image.setImageDrawable(null)
            image.visibility = if (ep.poster == null) View.GONE else View.VISIBLE
            ep.poster?.let { posters.bind(image, it, 240) }
            val col = row.getChildAt(1) as LinearLayout
            val pct = if (i in reset) 0 else ((progress[ep.url]?.progress ?: 0f) * 100).toInt()
            (col.getChildAt(0) as TextView).text = listOfNotNull(
                (if (i == current) "▶  " else "") + tr("Épisode") + " " + (numbers.getOrNull(i) ?: position + 1),
                ep.duration, if (watched[i]) "✓ " + tr("Vu") else if (pct > 0) "$pct %" else null
            ).joinToString("  ·  ")
            (col.getChildAt(1) as TextView).text = ep.title
            (col.getChildAt(2) as TextView).apply {
                text = ep.plot
                visibility = if (ep.plot.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            return row
        }
    }
    list.adapter = adapter
    val dialog = playerPanel(tr("Épisodes")) { dlg ->
        val heading = label("", 16f, paper, true).apply { gravity = Gravity.CENTER }
        val prev = action("‹") {}.apply { textSize = 24f; contentDescription = tr("Saison précédente") }
        val next = action("›") {}.apply { textSize = 24f; contentDescription = tr("Saison suivante") }
        fun refresh() {
            indices = seasons.getValue(keys[season])
            heading.text = tr("Saison") + " " + keys[season]
            prev.isEnabled = season > 0
            next.isEnabled = season < keys.lastIndex
            for (b in listOf(prev, next)) b.alpha = if (b.isEnabled) 1f else .3f
            adapter.notifyDataSetChanged()
            list.setSelection(indices.indexOf(current).coerceAtLeast(0))
        }
        prev.setOnClickListener { if (season > 0) { season--; refresh() } }
        next.setOnClickListener { if (season < keys.lastIndex) { season++; refresh() } }
        addView(row().apply {
            pad(12, 4)
            addView(prev, dp(52), dp(48))
            addView(heading, weight())
            addView(next, dp(52), dp(48))
        })
        addView(list, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dp(10), 0, dp(10), 0) })
        addView(label(tr("Appui long pour modifier le statut"), 12f, muted).apply { pad(16, 10) })
        list.setOnItemClickListener { _, _, pos, _ ->
            val i = indices[pos]
            dlg.dismiss()
            if (i != current) play(i, if (i in reset || watched[i]) 0 else progress[episodes[i].url]?.positionMs?.toInt() ?: 0)
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            val i = indices[pos]
            watched[i] = !watched[i]
            reset += i
            mark(i, watched[i])
            adapter.notifyDataSetChanged()
            true
        }
        refresh()
    }
    dialog.setOnDismissListener { posters.close() }
    dialog.setOnShowListener { list.post { list.requestFocus(); list.setSelection(indices.indexOf(current).coerceAtLeast(0)) } }
    return dialog
}

internal fun systemDiagnostics(player: android.media.MediaPlayer?) = buildList {
    add(tr("Système"))
    if (player == null) return@buildList
    runCatching {
        if (player.videoWidth > 0) add("${player.videoWidth} × ${player.videoHeight}")
        player.metrics?.getString(android.media.MediaPlayer.MetricsConstants.CODEC_VIDEO)?.let { add(it) }
        val tracks = player.trackInfo
        for (type in listOf(android.media.MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO,
            android.media.MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)) {
            val f = tracks.getOrNull(player.getSelectedTrack(type))?.format ?: continue
            f.getString("mime")?.let { add(it) }
            for ((key, unit) in listOf("frame-rate" to "fps", "bitrate" to "b/s", "channel-count" to "ch", "sample-rate" to "Hz")) {
                if (f.containsKey(key)) runCatching { add("${f.getInteger(key)} $unit") }
            }
            if (f.containsKey("color-transfer")) when (f.getInteger("color-transfer")) {
                6 -> add("HDR · PQ")
                7 -> add("HDR · HLG")
            }
        }
    }
}.joinToString("\n")
