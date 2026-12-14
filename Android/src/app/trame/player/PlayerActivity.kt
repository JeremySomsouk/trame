package app.trame.player

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import org.videolan.libvlc.MediaPlayer.Event

// Some Xtream panels accept surrounding whitespace in API logins but reject it in stream paths.
internal fun xtreamPlaybackFallback(uri: Uri): Uri? {
    if (!Catalog.web(uri)) return null
    val parts = uri.encodedPath?.split('/')?.toMutableList() ?: return null
    val route = parts.lastIndex - 3
    if (route < 0 || parts[route] !in listOf("live", "movie", "series")) return null
    var changed = false
    for (index in route + 1..route + 2) {
        val value = Uri.decode(parts[index])
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return null
        if (value != trimmed) {
            parts[index] = Uri.encode(trimmed)
            changed = true
        }
    }
    return if (changed) uri.buildUpon().encodedPath(parts.joinToString("/")).build() else null
}

class PlayerActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(InterfaceLanguage.context(base))

    private lateinit var screen: FrameLayout
    private lateinit var switchPlayer: Button
    private lateinit var trackButton: View
    private lateinit var controls: SeekController
    private var compatibility: CompatibilityPlayer? = null
    private var useVLC = true
    private var fullscreen = false
    private lateinit var picture: FrameLayout
    private var framing = VideoFraming()
    private lateinit var framingButton: Button
    private lateinit var fullscreenButton: ImageButton
    private var fullscreenBack: OnBackInvokedCallback? = null
    private var fallbackTried = false
    private lateinit var vlcChoices: Bundle
    private var errorDialog: AlertDialog? = null
    private lateinit var video: VideoView
    private var systemPlayer: MediaPlayer? = null
    private lateinit var tracks: PlaybackTracks
    private lateinit var progress: LoadingSignal
    private lateinit var uri: Uri
    private lateinit var playbackUri: Uri
    private var ready = false
    private var needsOpen = true
    private var active = false
    private var playing = true
    private var recorded = false
    private var position = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        uri = intent.getStringExtra("uri")?.let(Uri::parse) ?: run { finish(); return }
        playbackUri = state?.getString("playbackUri")?.let(Uri::parse) ?: uri
        useVLC = state?.getBoolean("useVLC", true) ?: true
        fallbackTried = state?.getBoolean("fallbackTried") ?: false
        if (state != null) {
            framing = VideoFraming(state.getFloat("pictureScale", 1f),
                state.getFloat("pictureX"), state.getFloat("pictureY"))
        }
        vlcChoices = state?.getBundle("vlcChoices") ?: Bundle()
        position = state?.getInt("position") ?: 0
        playing = state?.getBoolean("playing", true) ?: true
        recorded = state?.getBoolean("recorded") ?: false
        volumeControlStream = AudioManager.STREAM_MUSIC
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.BLACK)
        }
        val bar = row().apply {
            setBackgroundColor(panel)
            pad(12, 4)
        }
        bar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_play)
            setColorFilter(coral)
        }, dp(20), dp(20))
        val details = column().apply { pad(10, 0) }
        val title = label(intent.getStringExtra("title").orEmpty(), 16f, bold = true)
        val source = label(InterfaceLanguage.sourceName(intent.getStringExtra("source").orEmpty()), 12f, muted)
        for (line in listOf(title, source)) {
            if (line.text.isEmpty()) continue
            line.isSingleLine = true
            line.ellipsize = TextUtils.TruncateAt.END
            details.addView(line)
        }
        bar.addView(details, weight())
        tracks = PlaybackTracks(this, state)
        trackButton = iconButton(R.drawable.ic_tracks, tr("Audio et sous-titres")) {
            if (useVLC) compatibility?.tracks(trackButton) else tracks.showMenu(trackButton)
        }
        bar.addView(trackButton, dp(48), dp(48))
        fullscreenButton = iconButton(R.drawable.ic_fullscreen, tr("Plein écran")) {
            setFullscreen(!fullscreen)
            if (ready) {
                if (fullscreen) controls.hide() else controls.show()
            }
        }
        bar.addView(fullscreenButton, dp(48), dp(48))
        framingButton = action(tr("Format vidéo")) {
            val options = arrayOf(tr("Afficher l’image entière"), tr("Zoomer et recadrer"))
            AlertDialog.Builder(this).setTitle(tr("Format vidéo"))
                .setItems(options) { dialog, index ->
                    val aspect = if (useVLC) compatibility?.displayAspectRatio
                        else if (video.height > 0) video.width.toFloat() / video.height else null
                    framing = if (index == 1 && aspect != null && screen.height > 0) {
                        VideoFraming.fill(aspect, screen.width.toFloat() / screen.height)
                    } else VideoFraming()
                    applyFraming()
                    dialog.dismiss()
                }.show()
        }
        framingButton.visibility = View.GONE
        bar.addView(framingButton)
        switchPlayer = action("") {
            if (ready) {
                position = compatibility?.currentPosition ?: video.currentPosition.coerceAtLeast(0)
                playing = compatibility?.isPlaying ?: video.isPlaying
            }
            fallbackTried = false
            changePlayer()
        }
        bar.addView(switchPlayer)
        bar.addView(action(tr("Fermer")) { finish() }.apply { setTextColor(coral) })
        screen = FrameLayout(this)
        root.addView(screen, LinearLayout.LayoutParams(-1, 0, 1f))
        picture = FrameLayout(this)
        screen.addView(picture, FrameLayout.LayoutParams(-1, -1))
        picture.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyFraming() }
        video = object : VideoView(this) {
            override fun start() {
                super.start()
                controls.playbackChanged()
            }

            override fun pause() {
                super.pause()
                controls.playbackChanged()
            }

            override fun seekTo(msec: Int) {
                val player = systemPlayer
                if (player == null) super.seekTo(msec)
                else player.seekTo(msec.toLong().coerceAtLeast(0L), MediaPlayer.SEEK_CLOSEST)
            }
        }
        picture.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        controls = SeekController(this) { showing ->
            bar.visibility = if (!ready || showing) View.VISIBLE else View.GONE
        }
        screen.addView(View(this).apply {
            contentDescription = tr("Afficher ou masquer les commandes de lecture")
            isFocusable = true
            setOnClickListener {
                if (ready) {
                    if (controls.visibility == View.VISIBLE) controls.hide() else controls.show()
                }
            }
            val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(event: MotionEvent) = true

                override fun onSingleTapConfirmed(event: MotionEvent) = performClick()

                override fun onDoubleTapEvent(event: MotionEvent): Boolean {
                    if (ready && event.actionMasked == MotionEvent.ACTION_UP) {
                        controls.skip(if (event.x < width / 2f) -10_000 else 10_000)
                    }
                    return true
                }
            })
            val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                private var cropUnlocked = false
                private var cropOvershoot = 1f

                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    val limit = if (fullscreen) fillScale() else null
                    cropUnlocked = limit == null || limit <= 1f || framing.scale >= limit - 0.01f
                    cropOvershoot = 1f
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (ready && width > 0 && height > 0) {
                        val focusX = detector.focusX / width
                        val focusY = detector.focusY / height
                        val next = framing.pinch(detector.scaleFactor, focusX, focusY)
                        val limit = if (fullscreen) fillScale() else null
                        framing = if (limit != null && limit > 1f) {
                            when {
                                next.scale < limit - 0.01f -> {
                                    cropUnlocked = false
                                    cropOvershoot = 1f
                                    next
                                }
                                !cropUnlocked -> {
                                    cropOvershoot *= detector.scaleFactor
                                    if (cropOvershoot >= 1.25f) {
                                        cropUnlocked = true
                                        next
                                    } else {
                                        framing.pinch(limit / framing.scale, focusX, focusY)
                                    }
                                }
                                else -> next
                            }
                        } else next
                        applyFraming()
                    }
                    return true
                }
            }).apply {
                isQuickScaleEnabled = false
                isStylusScaleEnabled = false
            }
            var multiTouch = false
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) multiTouch = false
                if (!multiTouch && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                    multiTouch = true
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    gestures.onTouchEvent(cancel)
                    cancel.recycle()
                }
                pinch.onTouchEvent(event)
                if (!multiTouch) gestures.onTouchEvent(event)
                true
            }
        }, FrameLayout.LayoutParams(-1, -1))
        progress = LoadingSignal(this, tr("Ouverture…")).apply {
            pad(14, 9)
            background = shape(panel, 6)
        }
        screen.addView(progress, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        val footer = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(tracks.caption, LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(8), 0, dp(8), dp(8))
            })
            addView(controls)
        }
        screen.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        screen.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (fullscreen) {
                view.setPadding(0, 0, 0, 0)
                val cutout = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
                bar.setPadding(dp(12) + (cutout?.safeInsetLeft ?: 0), dp(4) + (cutout?.safeInsetTop ?: 0),
                    dp(12) + (cutout?.safeInsetRight ?: 0), dp(4))
                footer.setPadding(cutout?.safeInsetLeft ?: 0, 0, cutout?.safeInsetRight ?: 0, cutout?.safeInsetBottom ?: 0)
                insets
            } else {
                bar.pad(12, 4)
                footer.setPadding(0, 0, 0, 0)
                view.onApplyWindowInsets(insets)
            }
        }
        setContentView(root)
        if (state?.getBoolean("fullscreen") == true) setFullscreen(true)

        video.setOnPreparedListener { player ->
            if (useVLC) return@setOnPreparedListener
            systemPlayer = player
            player.setOnSeekCompleteListener { sender ->
                if (systemPlayer === sender) controls.playbackChanged()
            }
            tracks.attach(player)
            ready = true
            trackButton.isEnabled = true
            progress.visibility = View.GONE
            if (position > 0) video.seekTo(position)
            if (playing && active) video.start()
            recordPlayback()
            controls.bind(video)
            controls.show()
        }
        video.setOnInfoListener { _, what, _ ->
            if (useVLC) return@setOnInfoListener false
            if (ready && what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                progress.message = tr("Mise en mémoire tampon…")
                progress.visibility = View.VISIBLE
            } else if (ready && what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                progress.visibility = View.GONE
            }
            false
        }
        video.setOnCompletionListener {
            if (useVLC) return@setOnCompletionListener
            progress.visibility = View.GONE
            playing = false
            position = 0
            video.seekTo(0)
            controls.show(0)
        }
        video.setOnErrorListener { _, _, extra ->
            if (useVLC || isFinishing) return@setOnErrorListener true
            failed(retryXtream = extra == MediaPlayer.MEDIA_ERROR_IO)
            true
        }
    }

    @Suppress("DEPRECATION")
    private fun setFullscreen(enabled: Boolean) {
        fullscreen = enabled
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (enabled) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        screen.rootView.requestApplyInsets()
        framingButton.visibility = if (enabled) View.VISIBLE else View.GONE
        applyFraming()
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.apply {
                if (enabled) {
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsets.Type.systemBars())
                } else {
                    show(WindowInsets.Type.systemBars())
                }
            }
        } else {
            window.decorView.systemUiVisibility = if (enabled) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else View.SYSTEM_UI_FLAG_VISIBLE
        }
        requestedOrientation = if (enabled) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        fullscreenButton.setImageResource(if (enabled) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        fullscreenButton.contentDescription = tr(if (enabled) "Quitter le plein écran" else "Plein écran")
        fullscreenButton.tooltipText = fullscreenButton.contentDescription
        if (Build.VERSION.SDK_INT >= 33) {
            if (enabled) {
                fullscreenBack = OnBackInvokedCallback { leaveFullscreen() }.also {
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
                }
            } else {
                fullscreenBack?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
                fullscreenBack = null
            }
        }
    }

    private fun fillScale(): Float? {
        val aspect = if (useVLC) compatibility?.displayAspectRatio
            else if (video.height > 0) video.width.toFloat() / video.height else null
        if (aspect == null || screen.height <= 0) return null
        return VideoFraming.fill(aspect, screen.width.toFloat() / screen.height).scale
    }

    private fun applyFraming() {
        picture.pivotX = 0f
        picture.pivotY = 0f
        picture.scaleX = framing.scale
        picture.scaleY = framing.scale
        picture.translationX = framing.offsetX * picture.width
        picture.translationY = framing.offsetY * picture.height
    }

    private fun leaveFullscreen() {
        setFullscreen(false)
        if (ready) controls.show()
    }

    @Deprecated("Legacy Android back navigation")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (fullscreen) leaveFullscreen() else super.onBackPressed()
    }

    private fun changePlayer() {
        releasePlayer()
        useVLC = !useVLC
        open()
    }

    private fun releasePlayer() {
        ready = false
        systemPlayer = null
        tracks.attach(null)
        trackButton.isEnabled = false
        controls.bind(null)
        val old = compatibility
        compatibility = null
        old?.close()
        if (!useVLC) video.stopPlayback()
    }

    private fun recordPlayback() {
        if (recorded) return
        recorded = true
        val key = intent.getStringExtra("history") ?: uri.toString()
        Library.writes.execute { Library.open(applicationContext).played(key) }
    }

    private fun failed(retryXtream: Boolean) {
        if (isFinishing || errorDialog?.isShowing == true) return
        if (retryXtream && !ready && playbackUri == uri && intent.getBooleanExtra("xtream", false)) {
            xtreamPlaybackFallback(uri)?.let { trimmed ->
                releasePlayer()
                playbackUri = trimmed
                open()
                return
            }
        }
        if (!fallbackTried) {
            if (ready) {
                val current = compatibility?.currentPosition ?: video.currentPosition
                if (current > 0) position = current
            }
            fallbackTried = true
            changePlayer()
            return
        }
        releasePlayer()
        progress.visibility = View.GONE
        errorDialog = AlertDialog.Builder(this).setTitle(tr("Lecture indisponible"))
            .setMessage(tr("Ce média n’a pu être lu ni avec VLC ni avec le lecteur Android."))
            .setPositiveButton(tr("Réessayer")) { _, _ ->
                fallbackTried = false
                open()
            }
            .setNegativeButton(tr("Fermer")) { _, _ -> finish() }
            .setOnCancelListener { finish() }.show()
    }

    private fun open() {
        ready = false
        progress.message = tr("Ouverture…")
        progress.visibility = View.VISIBLE
        switchPlayer.text = if (useVLC) tr("Système") else "VLC"
        switchPlayer.contentDescription = if (useVLC) tr("Passer au lecteur Android") else tr("Passer au lecteur VLC")
        video.visibility = if (useVLC) View.GONE else View.VISIBLE
        trackButton.isEnabled = false
        if (!useVLC) {
            video.setVideoURI(playbackUri)
            return
        }
        progress.message = tr("Chargement avec VLC…")
        try {
            val next = CompatibilityPlayer(this, picture, controls, vlcChoices)
            compatibility = next
            next.open(playbackUri, position, onOpenFailure = {
                if (compatibility === next) failed(retryXtream = false)
            }) eventListener@{ event ->
                if (compatibility !== next) return@eventListener
                when (event.type) {
                    Event.Playing -> {
                        val first = !ready
                        ready = true
                        if (first && (!active || !playing)) next.pause()
                        progress.visibility = View.GONE
                        trackButton.isEnabled = true
                        recordPlayback()
                        if (first) controls.show() else controls.playbackChanged()
                    }
                    Event.Paused, Event.SeekableChanged, Event.PausableChanged, Event.LengthChanged ->
                        controls.playbackChanged()
                    Event.Buffering -> {
                        if (ready) progress.message = tr("Mise en mémoire tampon…")
                        progress.visibility = if (event.buffering < 100) View.VISIBLE else View.GONE
                    }
                    Event.EndReached -> {
                        position = 0
                        progress.visibility = View.GONE
                        controls.show(0)
                    }
                    Event.EncounteredError -> failed(retryXtream = true)
                }
            }
        } catch (_: Exception) { failed(retryXtream = false) }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ready && event.keyCode in mediaKeys) {
            val player: MediaController.MediaPlayerControl = compatibility ?: video
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY -> player.start()
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> if (player.canPause()) player.pause()
                    else -> if (!player.isPlaying) player.start() else if (player.canPause()) player.pause()
                }
                controls.show()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        val mediaKeys = setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)
    }

    override fun onResume() {
        super.onResume()
        if (active || isFinishing) return
        active = true
        if (needsOpen) {
            needsOpen = false
            open()
        } else if (ready && playing) compatibility?.start() ?: video.start()
    }
    override fun onPause() {
        if (!isInMultiWindowMode) pausePlayback()
        super.onPause()
    }
    private fun pausePlayback() {
        active = false
        compatibility?.let { player ->
            if (ready) {
                position = player.currentPosition
                playing = player.isPlaying
                if (playing) player.pause()
            }
            return
        }
        if (ready) {
            position = video.currentPosition.coerceAtLeast(0)
            playing = video.isPlaying
        }
        video.pause()
    }
    override fun onStop() {
        if (active) pausePlayback()
        errorDialog?.dismiss()
        errorDialog = null
        releasePlayer()
        needsOpen = true
        super.onStop()
    }
    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putBoolean("useVLC", useVLC)
        state.putBoolean("fullscreen", fullscreen)
        state.putFloat("pictureScale", framing.scale)
        state.putFloat("pictureX", framing.offsetX)
        state.putFloat("pictureY", framing.offsetY)
        state.putBoolean("fallbackTried", fallbackTried)
        state.putBundle("vlcChoices", vlcChoices)
        state.putString("playbackUri", playbackUri.toString())
        tracks.save(state)
        state.putInt("position", position)
        state.putBoolean("playing", playing)
        state.putBoolean("recorded", recorded)
    }
}
