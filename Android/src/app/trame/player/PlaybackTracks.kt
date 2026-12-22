package app.trame.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaPlayer
import android.media.MediaPlayer.TrackInfo
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.util.Locale

internal class PlaybackTracks(private val context: Context, state: Bundle?) {
    private var player: MediaPlayer? = null
    private var audioChoice = state?.getString("audioChoice")
    private var subtitleChoice = state?.getString("subtitleChoice")
    val caption = context.label("", captionSp()).apply {
        gravity = Gravity.CENTER
        setTextColor(android.graphics.Color.WHITE)
        setBackgroundColor(0xc0000000.toInt())
        pad(8, 3)
        visibility = View.GONE
    }

    private fun captionSp(): Float = when (context.getSharedPreferences("trame", Context.MODE_PRIVATE).getString("subtitleSize", "normal")) {
        "small" -> 13f
        "large" -> 21f
        else -> 16f
    }

    fun refreshCaptionSize() {
        caption.textSize = captionSp()
    }

    fun attach(next: MediaPlayer?) {
        player = next
        refreshCaptionSize()
        caption.visibility = View.GONE
        if (next == null) return
        next.setOnTimedTextListener { sender, cue ->
            if (sender === player) {
                caption.text = cue?.text
                caption.visibility = if (caption.text.isNullOrBlank()) View.GONE else View.VISIBLE
            }
        }
        runCatching {
            val tracks = next.trackInfo
            if (audioChoice != null || subtitleChoice != null) {
                tracks.forEachIndexed { i, info ->
                    if (key(i, info) == audioChoice || key(i, info) == subtitleChoice) next.selectTrack(i)
                }
                if (subtitleChoice == "off") disableSubtitles(next)
            } else {
                val prefs = context.getSharedPreferences("trame", Context.MODE_PRIVATE)
                val prefAudio = prefs.getString("preferredAudioLanguage", "").orEmpty()
                val prefSub = prefs.getString("preferredSubtitleLanguage", "").orEmpty()
                if (prefAudio.isNotEmpty()) {
                    val idx = tracks.indices.firstOrNull {
                        tracks[it].trackType == TrackInfo.MEDIA_TRACK_TYPE_AUDIO &&
                            tracks[it].language.equals(prefAudio, ignoreCase = true)
                    }
                    if (idx != null) {
                        next.selectTrack(idx)
                        audioChoice = key(idx, tracks[idx])
                    }
                }
                if (prefSub == "off") {
                    disableSubtitles(next)
                    subtitleChoice = "off"
                } else if (prefSub.isNotEmpty()) {
                    val idx = tracks.indices.firstOrNull {
                        isSubtitle(tracks[it].trackType) &&
                            tracks[it].language.equals(prefSub, ignoreCase = true)
                    }
                    if (idx != null) {
                        next.selectTrack(idx)
                        subtitleChoice = key(idx, tracks[idx])
                    }
                }
            }
        }
    }

    fun save(state: Bundle) {
        state.putString("audioChoice", audioChoice)
        state.putString("subtitleChoice", subtitleChoice)
    }

    private fun key(index: Int, info: TrackInfo) = "${info.trackType}/${info.language}/$index"
    private fun isSubtitle(type: Int) = type == TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE || type == TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT

    private fun disableSubtitles(current: MediaPlayer, exceptType: Int? = null) {
        for (type in listOf(TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE, TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT)) {
            if (type == exceptType) continue
            val index = current.getSelectedTrack(type)
            if (index >= 0) current.deselectTrack(index)
        }
        caption.visibility = View.GONE
    }

    fun showMenu(anchor: View) {
        val current = player ?: return
        val ctx = anchor.context
        try {
            val tracks = current.trackInfo
            ctx.trameDialog(tr("Audio et sous-titres"), maxWidthDp = if (ctx.isTv()) 520 else 400, fixedHeightRatio = 0.78f) { dialog ->
                val body = ctx.column().apply { setPadding(ctx.dp(18), ctx.dp(6), ctx.dp(18), ctx.dp(20)) }

                fun section(title: String, block: LinearLayout.() -> Unit) {
                    body.addView(ctx.label(title.uppercase(InterfaceLanguage.locale), 11f, 0xD8FF967A.toInt(), bold = true).apply {
                        letterSpacing = 0.08f
                        setPadding(ctx.dp(6), ctx.dp(14), ctx.dp(6), ctx.dp(8))
                        markHeading()
                    })
                    val card = ctx.column().apply {
                        background = GradientDrawable().apply {
                            setColor(0xFF111217.toInt())
                            cornerRadius = ctx.dp(16).toFloat()
                            setStroke(ctx.dp(1).coerceAtLeast(1), 0x1AFFFFFF)
                        }
                        clipToOutline = true
                    }
                    card.block()
                    body.addView(card, LinearLayout.LayoutParams(-1, -2))
                }

                fun LinearLayout.choiceRow(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit = {}) {
                    if (childCount > 0) {
                        addView(View(ctx).apply { setBackgroundColor(0x14FFFFFF) },
                            LinearLayout.LayoutParams(-1, ctx.dp(1).coerceAtLeast(1)).apply { marginStart = ctx.dp(16) })
                    }
                    val item = ctx.row().apply {
                        minimumHeight = ctx.dp(48)
                        pad(16, 11)
                        isClickable = enabled
                        isEnabled = enabled
                        if (enabled) {
                            background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, ctx.shape(paper, 0))
                            tvFocusRing(10, 1.01f)
                            setOnClickListener {
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                dialog.dismiss()
                                onClick()
                            }
                        }
                        addView(ctx.label(label.replace('\n', ' ').replace('\r', ' ').trim(), 14.5f, when {
                            !enabled -> muted
                            selected -> coral
                            else -> paper
                        }, bold = selected).apply {
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                        }, weight())
                        if (selected) {
                            addView(View(ctx).apply { background = ctx.shape(coral, 4) },
                                LinearLayout.LayoutParams(ctx.dp(8), ctx.dp(8)).apply { marginStart = ctx.dp(10) })
                        }
                    }
                    addView(item, LinearLayout.LayoutParams(-1, -2))
                }

                for (audio in listOf(true, false)) {
                    section(if (audio) tr("Audio") else tr("Sous-titres")) {
                        val indices = tracks.indices.filter {
                            if (audio) tracks[it].trackType == TrackInfo.MEDIA_TRACK_TYPE_AUDIO else isSubtitle(tracks[it].trackType)
                        }
                        if (indices.isEmpty()) {
                            choiceRow(if (audio) tr("Aucune piste audio détectée") else tr("Aucune piste de sous-titres détectée"), false, enabled = false)
                        } else {
                            val names = indices.map { i ->
                                val lang = tracks[i].language
                                if (lang.isNullOrBlank() || lang == "und") "" else Locale.forLanguageTag(lang).getDisplayLanguage(InterfaceLanguage.locale)
                            }
                            val selected = indices.filter { current.getSelectedTrack(tracks[it].trackType) == it }
                            if (!audio) {
                                choiceRow(tr("Désactivés"), selected.isEmpty()) {
                                    applyChoice(current) { disableSubtitles(current); subtitleChoice = "off" }
                                }
                            }
                            indices.forEachIndexed { pos, index ->
                                val info = tracks[index]
                                val name = names[pos]
                                val label = when {
                                    name.isBlank() -> tr("Piste") + " ${pos + 1}"
                                    names.count { it == name } > 1 -> "$name · ${pos + 1}"
                                    else -> name.replaceFirstChar { it.titlecase(InterfaceLanguage.locale) }
                                }
                                choiceRow(label, index in selected) {
                                    applyChoice(current) {
                                        current.selectTrack(index)
                                        if (audio) audioChoice = key(index, info) else {
                                            disableSubtitles(current, exceptType = info.trackType)
                                            subtitleChoice = key(index, info)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                val prefs = ctx.getSharedPreferences("trame", Context.MODE_PRIVATE)
                val currentSize = prefs.getString("subtitleSize", "normal")
                section(tr("Taille des sous-titres")) {
                    for ((key, label) in listOf("small" to tr("Petite"), "normal" to tr("Normale"), "large" to tr("Grande"))) {
                        choiceRow(label, currentSize == key) {
                            prefs.edit().putString("subtitleSize", key).apply()
                            refreshCaptionSize()
                        }
                    }
                }

                addView(ScrollView(ctx).apply {
                    isVerticalScrollBarEnabled = false
                    addView(body)
                }, LinearLayout.LayoutParams(-1, 0, 1f))
            }.show()
        } catch (_: RuntimeException) { unavailable() }
    }

    private fun applyChoice(current: MediaPlayer, action: () -> Unit): Boolean {
        if (player === current) try { action() } catch (_: RuntimeException) { unavailable() }
        return true
    }

    private fun unavailable() {
        Toast.makeText(context, tr("Cette piste n’est pas disponible dans le lecteur."), Toast.LENGTH_SHORT).show()
    }
}
