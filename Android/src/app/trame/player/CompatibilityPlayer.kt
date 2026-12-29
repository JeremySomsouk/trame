package app.trame.player

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ScrollView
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
    private val onSeek: (Int) -> Unit,
    private val onCastChanged: () -> Unit = {},
    private var seriesAudioPref: String? = null,
    private var seriesSubPref: String? = null,
    private val onTrackChosen: ((Boolean, String) -> Unit)? = null
) : MediaController.MediaPlayerControl {
    private val engine = LibVLC(context, buildOptions(context))
    private val pendingChoices = Bundle(choices)
    private val player = MediaPlayer(engine)
    private var castManager: CastManager? = null
    private val surface = VLCVideoLayout(context)
    private var descriptor: AssetFileDescriptor? = null
    private var pendingOpen: CancellationSignal? = null
    private var closed = false
    private var stopping = false
    private var afterRelease: (() -> Unit)? = null
    private var pendingSwitch: ((Boolean) -> Unit)? = null
    private val unavailable get() = closed || stopping
    private var ended = false
    private var pendingSeek = false
    private var resumeSeek = ResumeSeek(0)
    private var started = false
    private var pausable = true
    private var displayMode = DisplayMode.FIT
    private var displayModePending = false
    private var preferredAppliedAudio = false
    private var preferredAppliedSub = false
    private var appliedFrameRate = 0f
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var resumeOnGain = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener { change ->
            if (!unavailable) when (change) {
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
            if (unavailable) return null
            val track = player.currentVideoTrack ?: return null
            if (track.width <= 0 || track.height <= 0) return null
            val pixels = if (track.sarNum > 0 && track.sarDen > 0) track.sarNum.toFloat() / track.sarDen else 1f
            val ratio = track.width.toFloat() / track.height * pixels
            return if (track.orientation in Orientation.LeftTop..Orientation.RightBottom) 1f / ratio else ratio
        }

    fun setDisplayMode(mode: DisplayMode) {
        displayMode = mode
        displayModePending = stopping
        if (unavailable) return
        player.videoScale = when (mode) {
            DisplayMode.FIT -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
            DisplayMode.STRETCH -> MediaPlayer.ScaleType.SURFACE_FILL
            DisplayMode.CROP -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
        }
        player.updateVideoSurfaces()
    }

    fun updateSurfaces() {
        if (!unavailable) {
            surface.post { if (!unavailable) player.updateVideoSurfaces() }
        }
    }

    fun setSpeed(rate: Float) {
        if (unavailable) return
        player.rate = rate.coerceIn(0.25f, 4f)
    }

    fun addSubtitle(uri: Uri) {
        if (!unavailable) {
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
        if (unavailable) return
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
            if (unavailable) return@setEventListener
            when (event.type) {
                MediaPlayer.Event.PausableChanged -> pausable = event.pausable
                MediaPlayer.Event.Playing -> {
                    ended = false
                    started = true
                    restorePosition()
                    surface.keepScreenOn = true
                    restoreTracks()
                    applyTvFrameRate()
                }
                MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped, MediaPlayer.Event.EncounteredError ->
                    surface.keepScreenOn = false
                MediaPlayer.Event.SeekableChanged -> restorePosition()
                MediaPlayer.Event.ESAdded -> {
                    restoreTracks()
                    applyTvFrameRate()
                }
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
                if (closed || pendingOpen !== signal || signal.isCanceled) {
                    file?.close()
                    return@post
                }
                pendingOpen = null
                if (file == null) {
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

    private fun restorePosition() {
        resumeSeek.takeIfReady(started, player.isSeekable, currentPosition)?.let { seekTo(it) }
    }

    private fun playMedia(media: Media, position: Int) {
        started = false
        resumeSeek = ResumeSeek(position)
        val prefs = context.getSharedPreferences("trame", Context.MODE_PRIVATE)
        val cacheMs = when (prefs.getString("networkBuffer", "balanced")) {
            "fast" -> 1000
            "stable" -> 4000
            else -> 2000
        }
        try {
            media.addOption(":network-caching=$cacheMs")
            when (prefs.getString("hwDecoder", "auto")) {
                "hw" -> media.setHWDecoderEnabled(true, true)
                "sw" -> media.setHWDecoderEnabled(false, true)
                else -> media.setHWDecoderEnabled(true, false)
            }
            if (position > 0) media.addOption(":start-time=" + position / 1000.0)
            player.media = media
        } finally {
            media.release()
        }
        start()
    }

    /**
     * Hot-swaps the active media on the existing LibVLC engine and attached surface
     * to avoid engine initialization on channel and episode changes.
     */
    fun switchMedia(
        uri: Uri,
        position: Int,
        seriesAudio: String? = seriesAudioPref,
        seriesSub: String? = seriesSubPref,
        onOpenFailure: () -> Unit
    ) {
        if (closed) return
        pendingOpen?.cancel()
        pendingOpen = null
        pendingSwitch = { stopped ->
            if (!stopped) onOpenFailure()
            else try {
                openAfterStop(uri, position, seriesAudio, seriesSub, onOpenFailure)
            } catch (_: Exception) { onOpenFailure() }
        }
        if (stopping) return
        stopping = true
        resumeOnGain = false
        // The worker exclusively owns the native player until the main-thread handoff.
        // Never start a second stream while the provider still has the previous one open.
        stopWorker.execute {
            val stopped = runCatching { player.stop() }.isSuccess
            main.post {
                stopping = false
                val next = pendingSwitch
                pendingSwitch = null
                if (closed) release(stopped) else next?.invoke(stopped)
            }
        }
    }

    private fun openAfterStop(
        uri: Uri, position: Int, seriesAudio: String?, seriesSub: String?, onOpenFailure: () -> Unit
    ) {
        descriptor?.close()
        descriptor = null
        ended = false
        pendingSeek = false
        preferredAppliedAudio = false
        preferredAppliedSub = false
        appliedFrameRate = 0f
        if (displayModePending) setDisplayMode(displayMode)
        choices.clear()
        pendingChoices.clear()
        seriesAudioPref = seriesAudio
        seriesSubPref = seriesSub
        when (uri.scheme) {
            "content", "android.resource" -> openDescriptor(uri, position, onOpenFailure)
            "file", "http", "https" -> playMedia(Media(engine, uri), position)
            else -> onOpenFailure()
        }
    }

    fun tracks(anchor: View, onPickSubtitle: () -> Unit) {
        if (unavailable) return
        val ctx = anchor.context
        ctx.trameDialog(tr("Audio et sous-titres"), maxWidthDp = if (ctx.isTv()) 520 else 400, fixedHeightRatio = 0.80f) { dialog ->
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
                    val list = (if (audio) player.audioTracks else player.spuTracks).orEmpty()
                    if (list.isEmpty()) {
                        choiceRow(tr("Aucune piste disponible"), false, enabled = false)
                    } else {
                        val selected = if (audio) player.audioTrack else player.spuTrack
                        for (track in list) {
                            choiceRow(if (track.id == -1) tr("Désactivé") else track.name, selected == track.id) {
                                if (!unavailable) {
                                    val key = if (audio) "audio" else "subtitles"
                                    pendingChoices.remove(key)
                                    if (audio) preferredAppliedAudio = true else preferredAppliedSub = true
                                    val applied = if (audio) player.setAudioTrack(track.id) else player.setSpuTrack(track.id)
                                    if (applied) {
                                        choices.putInt(key, track.id)
                                        onTrackChosen?.invoke(audio, if (track.id == -1) "off" else track.name)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val delays = listOf(-500, -100, 0, 100, 500)
            val currentAudioDelayMs = player.audioDelay / 1000L
            section(tr("Décalage audio")) {
                for (ms in delays) {
                    choiceRow(if (ms > 0) "+$ms ms" else "$ms ms", currentAudioDelayMs == ms.toLong()) {
                        if (!unavailable) player.setAudioDelay(ms * 1000L)
                    }
                }
            }
            val currentSubDelayMs = player.spuDelay / 1000L
            section(tr("Décalage sous-titres")) {
                for (ms in delays) {
                    choiceRow(if (ms > 0) "+$ms ms" else "$ms ms", currentSubDelayMs == ms.toLong()) {
                        if (!unavailable) player.setSpuDelay(ms * 1000L)
                    }
                }
            }

            val prefs = ctx.getSharedPreferences("trame", Context.MODE_PRIVATE)
            val currentSize = prefs.getString("subtitleSize", "normal")
            section(tr("Taille des sous-titres")) {
                for ((key, label) in listOf("small" to tr("Petite"), "normal" to tr("Normale"), "large" to tr("Grande"))) {
                    choiceRow(label, currentSize == key) {
                        prefs.edit().putString("subtitleSize", key).apply()
                    }
                }
            }

            body.addView(ctx.secondaryCta(tr("Charger un sous-titre…")) {
                dialog.dismiss()
                onPickSubtitle()
            }.apply { setTextColor(coral) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ctx.dp(16) })

            addView(ScrollView(ctx).apply {
                isVerticalScrollBarEnabled = false
                addView(body)
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }.show()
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
            val prefAudio = seriesAudioPref?.takeIf { it.isNotBlank() }
                ?: prefs.getString("preferredAudioLanguage", "").orEmpty()
            if (prefAudio.isNotEmpty()) {
                val tracks = player.audioTracks.orEmpty()
                val match = tracks.firstOrNull { it.id != -1 && it.name.equals(prefAudio, ignoreCase = true) }?.id
                    ?: matchTrackId(prefAudio, tracks)
                if (match != null) {
                    player.setAudioTrack(match)
                    preferredAppliedAudio = true
                }
            }
        }
        if (!preferredAppliedSub && !choices.containsKey("subtitles")) {
            val prefSub = seriesSubPref?.takeIf { it.isNotBlank() }
                ?: prefs.getString("preferredSubtitleLanguage", "").orEmpty()
            if (prefSub == "off") {
                player.setSpuTrack(-1)
                preferredAppliedSub = true
            } else if (prefSub.isNotEmpty()) {
                val tracks = player.spuTracks.orEmpty()
                val match = tracks.firstOrNull { it.id != -1 && it.name.equals(prefSub, ignoreCase = true) }?.id
                    ?: matchTrackId(prefSub, tracks)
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
        if (unavailable) return
        if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            surface.keepScreenOn = false
            surface.post { if (!unavailable) controls.show(0) }
            return
        }
        if (ended) player.stop()
        surface.keepScreenOn = true
        player.play()
    }
    override fun pause() {
        if (unavailable) return
        resumeOnGain = false
        surface.keepScreenOn = false
        player.pause()
    }
    override fun isPlaying(): Boolean = !unavailable && player.isPlaying
    override fun seekTo(pos: Int) {
        if (!unavailable && player.isSeekable) {
            onSeek(pos.coerceAtLeast(0))
            pendingSeek = true
            player.setTime(pos.toLong().coerceAtLeast(0L))
        }
    }
    override fun getDuration(): Int = if (unavailable) 0 else player.length.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    override fun getCurrentPosition(): Int = if (unavailable || ended) 0 else player.time.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    override fun getBufferPercentage(): Int = 0 // LibVLC reports startup buffering, not a fraction of the movie cached.
    override fun canPause(): Boolean = pausable
    override fun canSeekBackward(): Boolean = !unavailable && player.isSeekable
    override fun canSeekForward(): Boolean = !unavailable && player.isSeekable
    override fun getAudioSessionId(): Int = 0

    fun diagnostics(): String = buildList {
        add("VLC")
        if (unavailable) return@buildList
        player.currentVideoTrack?.let { v ->
            add("${v.width} × ${v.height}  ·  ${v.codec}")
            if (v.frameRateDen > 0 && v.frameRateNum > 0)
                add("%.3f fps".format(v.frameRateNum.toFloat() / v.frameRateDen))
            if (v.bitrate > 0) add("%.2f Mb/s".format(v.bitrate / 1e6))
        }
        player.media?.let { m ->
            try {
                for (i in 0 until m.trackCount) {
                    val audio = m.getTrack(i) as? IMedia.AudioTrack ?: continue
                    if (audio.id == player.audioTrack) add("${audio.codec}  ·  ${audio.channels} ch  ·  ${audio.rate} Hz")
                }
            } finally { m.release() }
        }
    }.joinToString("\n")

    private fun applyTvFrameRate() {
        if (closed || android.os.Build.VERSION.SDK_INT < 30 || !context.isTv()) return
        val vt = runCatching { player.currentVideoTrack }.getOrNull() ?: return
        val num = vt.frameRateNum
        val den = vt.frameRateDen
        if (num <= 0 || den <= 0) return
        val fps = num.toFloat() / den.toFloat()
        if (!fps.isFinite() || fps < 15f || fps > 120f) return
        if (kotlin.math.abs(fps - appliedFrameRate) < 0.05f) return
        val sv = findSurfaceView(surface) ?: return
        val s = sv.holder?.surface ?: return
        if (s.isValid) {
            runCatching {
                s.setFrameRate(fps, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                appliedFrameRate = fps
            }
        }
    }

    private fun findSurfaceView(group: android.view.ViewGroup): android.view.SurfaceView? {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is android.view.SurfaceView) return child
            if (child is android.view.ViewGroup) findSurfaceView(child)?.let { return it }
        }
        return null
    }

    fun close(onReleased: () -> Unit = {}) {
        if (closed) return
        closed = true
        afterRelease = onReleased
        surface.keepScreenOn = false
        pendingOpen?.cancel()
        controls.hide()
        audioManager.abandonAudioFocusRequest(focus)
        pendingSwitch = null
        if (!stopping) release(false)
    }

    private fun release(stopped: Boolean) {
        castManager?.close()
        player.setEventListener(null)
        player.setRenderer(null)
        if (!stopped) player.stop()
        player.detachViews()
        screen.removeView(surface)
        player.release()
        engine.release()
        descriptor?.close()
        afterRelease?.invoke()
        afterRelease = null
    }

    private companion object {
        val stopWorker = Executors.newSingleThreadExecutor()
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
