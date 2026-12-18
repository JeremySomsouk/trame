package app.trame.player

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaPlayer.TrackInfo
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.PopupMenu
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
        try {
            val tracks = current.trackInfo
            val menu = PopupMenu(context, anchor)
            for (audio in listOf(true, false)) {
                val submenu = menu.menu.addSubMenu(if (audio) tr("Audio") else tr("Sous-titres"))
                val indices = tracks.indices.filter {
                    if (audio) tracks[it].trackType == TrackInfo.MEDIA_TRACK_TYPE_AUDIO else isSubtitle(tracks[it].trackType)
                }
                if (indices.isEmpty()) {
                    submenu.add(if (audio) tr("Aucune piste audio détectée") else tr("Aucune piste de sous-titres détectée")).isEnabled = false
                    continue
                }
                val names = indices.map { i ->
                    val lang = tracks[i].language
                    if (lang.isNullOrBlank() || lang == "und") "" else Locale.forLanguageTag(lang).getDisplayLanguage(InterfaceLanguage.locale)
                }
                val selected = indices.filter { current.getSelectedTrack(tracks[it].trackType) == it }
                if (!audio) {
                    submenu.add(tr("Désactivés")).apply {
                        isCheckable = true
                        isChecked = selected.isEmpty()
                        setOnMenuItemClickListener { applyChoice(current) { disableSubtitles(current); subtitleChoice = "off" } }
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
                    submenu.add(label).apply {
                        isCheckable = true
                        isChecked = index in selected
                        setOnMenuItemClickListener {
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
            val sizeSub = menu.menu.addSubMenu(tr("Taille des sous-titres"))
            val prefs = context.getSharedPreferences("trame", Context.MODE_PRIVATE)
            val currentSize = prefs.getString("subtitleSize", "normal")
            for ((key, label) in listOf("small" to tr("Petite"), "normal" to tr("Normale"), "large" to tr("Grande"))) {
                sizeSub.add(label).apply {
                    isCheckable = true
                    isChecked = currentSize == key
                    setOnMenuItemClickListener {
                        prefs.edit().putString("subtitleSize", key).apply()
                        refreshCaptionSize()
                        true
                    }
                }
            }
            menu.show()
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
