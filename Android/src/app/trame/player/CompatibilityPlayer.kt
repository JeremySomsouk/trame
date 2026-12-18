package app.trame.player

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.PopupMenu
import java.util.Locale
import java.util.concurrent.Executors
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.RendererItem
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IMedia.VideoTrack.Orientation
import org.videolan.libvlc.util.VLCVideoLayout

internal class CompatibilityPlayer(
    private val context: Context,
    private val screen: FrameLayout,
    private val controls: SeekController,
    private val choices: Bundle,
    private val onCastChanged: () -> Unit = {}
) : MediaController.MediaPlayerControl {
    private val engine = LibVLC(context, buildOptions(context))
    private val pendingChoices = Bundle(choices)
    private val player = MediaPlayer(engine)
    private var castManager: CastManager? = null
    private val surface = VLCVideoLayout(context)
    private var descriptor: AssetFileDescriptor? = null
    private var pendingOpen: CancellationSignal? = null
    private var closed = false
    private var ended = false
    private var pendingSeek = false
    private var pausable = true
    private var displayMode = DisplayMode.FIT
    private var preferredAppliedAudio = false
    private var preferredAppliedSub = false
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var resumeOnGain = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener { change ->
            if (!closed) when (change) {
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    resumeOnGain = player.isPlaying
                    if (resumeOnGain) {
                        player.pause()
                        surface.keepScreenOn = false
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS -> pause()
                AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnGain) {
                    resumeOnGain = false
                    surface.keepScreenOn = true
                    player.play()
                }
            }
        }.build()

    val displayAspectRatio: Float?
        get() {
            val track = player.currentVideoTrack ?: return null
            if (track.width <= 0 || track.height <= 0) return null
            val pixels = if (track.sarNum > 0 && track.sarDen > 0) track.sarNum.toFloat() / track.sarDen else 1f
            val ratio = track.width.toFloat() / track.height * pixels
            return if (track.orientation in Orientation.LeftTop..Orientation.RightBottom) 1f / ratio else ratio
        }

    fun setDisplayMode(mode: DisplayMode) {
        displayMode = mode
        player.videoScale = when (mode) {
            DisplayMode.FIT -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
            DisplayMode.STRETCH -> MediaPlayer.ScaleType.SURFACE_FILL
            DisplayMode.CROP -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
        }
        player.updateVideoSurfaces()
    }

    fun updateSurfaces() {
        if (!closed) {
            surface.post { if (!closed) player.updateVideoSurfaces() }
        }
    }

    fun setSpeed(rate: Float) {
        player.rate = rate.coerceIn(0.25f, 4f)
    }

    fun addSubtitle(uri: Uri) {
        if (!closed) {
            player.addSlave(IMedia.Slave.Type.Subtitle, uri, true)
            preferredAppliedSub = true
        }
    }

    fun ensureCastDiscovery() {
        if (closed || castManager != null) return
        castManager = runCatching { CastManager(engine, onCastChanged) }.getOrNull()
    }

    fun castDevices(): List<RendererItem> = castManager?.devices.orEmpty()
    fun activeRenderer(): RendererItem? = castManager?.active
    fun setRenderer(item: RendererItem?) {
        if (closed) return
        castManager?.select(item)
        player.setRenderer(item)
    }

    fun open(uri: Uri, position: Int, onOpenFailure: () -> Unit, events: (MediaPlayer.Event) -> Unit) {
        screen.addView(surface, 0, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        player.setUseOrientationFromBounds(true)
        player.attachViews(surface, null, true, false)
        setDisplayMode(displayMode)
        controls.bind(this)
        player.setEventListener { event ->
            if (closed) return@setEventListener
            when (event.type) {
                MediaPlayer.Event.PausableChanged -> pausable = event.pausable
                MediaPlayer.Event.Playing -> {
                    ended = false
                    surface.keepScreenOn = true
                    restoreTracks()
                }
                MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped, MediaPlayer.Event.EncounteredError ->
                    surface.keepScreenOn = false
                MediaPlayer.Event.ESAdded -> restoreTracks()
                MediaPlayer.Event.TimeChanged -> if (pendingSeek) {
                    pendingSeek = false
                    controls.playbackChanged()
                }
                MediaPlayer.Event.EndReached -> {
                    ended = true
                    surface.keepScreenOn = false
                }
            }
            events(event)
        }
        when (uri.scheme) {
            "content", "android.resource" -> openDescriptor(uri, position, onOpenFailure)
            "file", "http", "https" -> playMedia(Media(engine, uri), position)
            else -> throw IllegalArgumentException(tr("Adresse média non prise en charge"))
        }
    }

    private fun openDescriptor(uri: Uri, position: Int, onFailure: () -> Unit) {
        val resolver = screen.context.applicationContext.contentResolver
        val signal = CancellationSignal()
        pendingOpen = signal
        descriptorWorkers.execute {
            if (signal.isCanceled) return@execute
            val file = try {
                resolver.openAssetFileDescriptor(uri, "r", signal)
            } catch (_: Exception) { null }
            main.post {
                pendingOpen = null
                if (closed) {
                    file?.close()
                } else if (file == null) {
                    onFailure()
                } else {
                    descriptor = file
                    try {
                        val media = if (file.declaredLength < 0) Media(engine, file.fileDescriptor) else Media(engine, file)
                        playMedia(media, position)
                    } catch (_: Exception) { onFailure() }
                }
            }
        }
    }

    private fun playMedia(media: Media, position: Int) {
        try {
            if (position > 0) media.addOption(":start-time=" + position / 1000.0)
            player.media = media
        } finally {
            media.release()
        }
        start()
    }

    fun tracks(anchor: View, onPickSubtitle: () -> Unit) {
        val menu = PopupMenu(anchor.context, anchor)
        for (audio in listOf(true, false)) {
            val sub = menu.menu.addSubMenu(if (audio) tr("Audio") else tr("Sous-titres"))
            val tracks = (if (audio) player.audioTracks else player.spuTracks).orEmpty()
            if (tracks.isEmpty()) sub.add(tr("Aucune piste disponible")).isEnabled = false
            val selected = if (audio) player.audioTrack else player.spuTrack
            for (track in tracks) {
                sub.add(if (track.id == -1) tr("Désactivé") else track.name).apply {
                    isCheckable = true
                    isChecked = selected == track.id
                    setOnMenuItemClickListener {
                        if (!closed) {
                            val key = if (audio) "audio" else "subtitles"
                            pendingChoices.remove(key)
                            if (audio) preferredAppliedAudio = true else preferredAppliedSub = true
                            val applied = if (audio) player.setAudioTrack(track.id) else player.setSpuTrack(track.id)
                            if (applied) choices.putInt(key, track.id)
                        }
                        true
                    }
                }
            }
        }
        val delays = listOf(-500, -100, 0, 100, 500)
        val audioDelaySub = menu.menu.addSubMenu(tr("Décalage audio"))
        val currentAudioDelayMs = player.audioDelay / 1000L
        for (ms in delays) {
            audioDelaySub.add(if (ms > 0) "+$ms ms" else "$ms ms").apply {
                isCheckable = true
                isChecked = currentAudioDelayMs == ms.toLong()
                setOnMenuItemClickListener {
                    if (!closed) player.setAudioDelay(ms * 1000L)
                    true
                }
            }
        }
        val subDelaySub = menu.menu.addSubMenu(tr("Décalage sous-titres"))
        val currentSubDelayMs = player.spuDelay / 1000L
        for (ms in delays) {
            subDelaySub.add(if (ms > 0) "+$ms ms" else "$ms ms").apply {
                isCheckable = true
                isChecked = currentSubDelayMs == ms.toLong()
                setOnMenuItemClickListener {
                    if (!closed) player.setSpuDelay(ms * 1000L)
                    true
                }
            }
        }
        val prefs = context.getSharedPreferences("trame", Context.MODE_PRIVATE)
        val currentSize = prefs.getString("subtitleSize", "normal")
        val sizeSub = menu.menu.addSubMenu(tr("Taille des sous-titres"))
        for ((key, label) in listOf("small" to tr("Petite"), "normal" to tr("Normale"), "large" to tr("Grande"))) {
            sizeSub.add(label).apply {
                isCheckable = true
                isChecked = currentSize == key
                setOnMenuItemClickListener {
                    prefs.edit().putString("subtitleSize", key).apply()
                    true
                }
            }
        }
        menu.menu.add(tr("Charger un sous-titre…")).setOnMenuItemClickListener {
            onPickSubtitle()
            true
        }
        menu.show()
    }

    private fun restoreTracks() {
        for (key in listOf("audio", "subtitles")) {
            if (!pendingChoices.containsKey(key)) continue
            val id = pendingChoices.getInt(key)
            val audio = key == "audio"
            val tracks = if (audio) player.audioTracks else player.spuTracks
            if (tracks.orEmpty().none { it.id == id }) continue
            val current = if (audio) player.audioTrack else player.spuTrack
            if (current == id || (if (audio) player.setAudioTrack(id) else player.setSpuTrack(id))) {
                pendingChoices.remove(key)
                if (audio) preferredAppliedAudio = true else preferredAppliedSub = true
            }
        }
        val prefs = context.getSharedPreferences("trame", Context.MODE_PRIVATE)
        if (!preferredAppliedAudio && !choices.containsKey("audio")) {
            val prefAudio = prefs.getString("preferredAudioLanguage", "").orEmpty()
            if (prefAudio.isNotEmpty()) {
                val match = matchTrackId(prefAudio, player.audioTracks.orEmpty())
                if (match != null) {
                    player.setAudioTrack(match)
                    preferredAppliedAudio = true
                }
            }
        }
        if (!preferredAppliedSub && !choices.containsKey("subtitles")) {
            val prefSub = prefs.getString("preferredSubtitleLanguage", "").orEmpty()
            if (prefSub == "off") {
                player.setSpuTrack(-1)
                preferredAppliedSub = true
            } else if (prefSub.isNotEmpty()) {
                val match = matchTrackId(prefSub, player.spuTracks.orEmpty())
                if (match != null) {
                    player.setSpuTrack(match)
                    preferredAppliedSub = true
                }
            }
        }
    }

    private fun matchTrackId(code: String, tracks: Array<out MediaPlayer.TrackDescription>): Int? {
        val target = code.lowercase(Locale.ROOT)
        val needles = listOfNotNull(
            target,
            Locale.forLanguageTag(target).getDisplayLanguage(InterfaceLanguage.locale).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() },
            Locale.forLanguageTag(target).getDisplayLanguage(Locale.forLanguageTag(target)).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() },
            Locale.forLanguageTag(target).getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
        )
        return tracks.firstOrNull { track ->
            track.id != -1 && needles.any { needle -> track.name.lowercase(Locale.ROOT).contains(needle) }
        }?.id
    }

    override fun start() {
        if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            surface.keepScreenOn = false
            surface.post { if (!closed) controls.show(0) }
            return
        }
        if (ended) player.stop()
        surface.keepScreenOn = true
        player.play()
    }
    override fun pause() {
        resumeOnGain = false
        surface.keepScreenOn = false
        player.pause()
    }
    override fun isPlaying(): Boolean = player.isPlaying
    override fun seekTo(pos: Int) {
        if (player.isSeekable) {
            pendingSeek = true
            player.setTime(pos.toLong().coerceAtLeast(0L))
        }
    }
    override fun getDuration(): Int = player.length.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    override fun getCurrentPosition(): Int = if (ended) 0 else player.time.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    override fun getBufferPercentage(): Int = 0 // LibVLC reports startup buffering, not a fraction of the movie cached.
    override fun canPause(): Boolean = pausable
    override fun canSeekBackward(): Boolean = player.isSeekable
    override fun canSeekForward(): Boolean = player.isSeekable
    override fun getAudioSessionId(): Int = 0

    fun close() {
        if (closed) return
        closed = true
        surface.keepScreenOn = false
        pendingOpen?.cancel()
        controls.hide()
        castManager?.close()
        audioManager.abandonAudioFocusRequest(focus)
        player.setEventListener(null)
        player.setRenderer(null)
        player.stop()
        player.detachViews()
        screen.removeView(surface)
        player.release()
        engine.release()
        descriptor?.close()
    }

    private companion object {
        val descriptorWorkers = Executors.newFixedThreadPool(2)
        val main = Handler(Looper.getMainLooper())

        fun buildOptions(context: Context): ArrayList<String> {
            val size = context.getSharedPreferences("trame", Context.MODE_PRIVATE)
                .getString("subtitleSize", "normal")
            val relSize = when (size) {
                "small" -> "20"
                "large" -> "12"
                else -> "16"
            }
            return arrayListOf(
                "--quiet",
                "--no-video-title-show",
                "--no-metadata-network-access",
                "--freetype-rel-fontsize=$relSize"
            )
        }
    }
}
