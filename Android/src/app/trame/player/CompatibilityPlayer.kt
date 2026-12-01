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
import java.util.concurrent.Executors
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import org.videolan.libvlc.interfaces.IMedia.VideoTrack.Orientation

internal class CompatibilityPlayer(
    context: Context,
    private val screen: FrameLayout,
    private val controls: SeekController,
    private val choices: Bundle
) : MediaController.MediaPlayerControl {
    private val engine = LibVLC(context, arrayListOf("--quiet", "--no-video-title-show", "--no-metadata-network-access"))
    private val pendingChoices = Bundle(choices)
    private val player = MediaPlayer(engine)
    private val surface = VLCVideoLayout(context)
    private var descriptor: AssetFileDescriptor? = null
    private var pendingOpen: CancellationSignal? = null
    private var closed = false
    private var ended = false
    private var pendingSeek = false
    private var pausable = true
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var resumeOnGain = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener { change ->
            if (!closed) when (change) {
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    resumeOnGain = player.isPlaying
                    if (resumeOnGain) player.pause()
                }
                AudioManager.AUDIOFOCUS_LOSS -> pause()
                AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnGain) {
                    resumeOnGain = false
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

    fun open(uri: Uri, position: Int, onOpenFailure: () -> Unit, events: (MediaPlayer.Event) -> Unit) {
        screen.addView(surface, 0, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        player.attachViews(surface, null, true, false)
        player.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
        controls.bind(this)
        player.setEventListener { event ->
            if (closed) return@setEventListener
            when (event.type) {
                MediaPlayer.Event.PausableChanged -> pausable = event.pausable
                MediaPlayer.Event.Playing -> {
                    ended = false
                    restoreTracks()
                }
                MediaPlayer.Event.ESAdded -> restoreTracks()
                MediaPlayer.Event.TimeChanged -> if (pendingSeek) {
                    pendingSeek = false
                    controls.playbackChanged()
                }
                MediaPlayer.Event.EndReached -> ended = true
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

    fun tracks(anchor: View) {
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
                            val selected = if (audio) player.setAudioTrack(track.id) else player.setSpuTrack(track.id)
                            if (selected) choices.putInt(key, track.id)
                        }
                        true
                    }
                }
            }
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
            }
        }
    }

    override fun start() {
        if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            surface.post { if (!closed) controls.show(0) }
            return
        }
        if (ended) player.stop()
        player.play()
    }
    override fun pause() {
        resumeOnGain = false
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
        pendingOpen?.cancel()
        controls.hide()
        audioManager.abandonAudioFocusRequest(focus)
        player.setEventListener(null)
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
    }
}
