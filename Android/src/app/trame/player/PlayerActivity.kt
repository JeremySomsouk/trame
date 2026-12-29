package app.trame.player

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.graphics.drawable.RippleDrawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Rational
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.util.concurrent.Executors
import kotlin.math.roundToInt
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

internal object PlaybackSessions {
    var visible = 0
}

class PlayerActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(InterfaceLanguage.context(base))

    private lateinit var screen: FrameLayout
    private lateinit var topOverlay: LinearLayout
    private lateinit var bar: LinearLayout
    private lateinit var titleLabel: TextView
    private lateinit var epgLabel: TextView
    private lateinit var switchPlayer: Button
    private lateinit var castButton: Button
    private lateinit var nextEpisodeButton: Button
    private lateinit var channelsButton: Button
    private lateinit var lockButton: ImageButton
    private lateinit var unlockButton: Button
    private lateinit var hudLabel: TextView
    private lateinit var upNextCard: LinearLayout
    private lateinit var upNextCaption: TextView
    private lateinit var upNextTitle: TextView
    private lateinit var upNextPlayButton: Button
    private var upNextDismissedFor = -1
    private lateinit var trackButton: View
    private lateinit var controls: SeekController
    private var compatibility: CompatibilityPlayer? = null
    private var releasingVlc = false
    private var openAfterRelease = false
    private var useVLC = true
    private var fullscreen = false
    private var locked = false
    private var touch: PlayerTouch? = null
    private var boosted = false
    private val effectiveSpeed get() = if (boosted) 2f else playbackSpeed
    private var playbackSpeed = 1f
    private lateinit var picture: FrameLayout
    private var framing = VideoFraming()
    private var displayMode = DisplayMode.FIT
    private var systemVideoWidth = 0
    private var systemVideoHeight = 0
    private lateinit var framingButton: Button
    private lateinit var fullscreenButton: ImageButton
    private var fullscreenBack: OnBackInvokedCallback? = null
    private var tvOverlayBack: OnBackInvokedCallback? = null
    private var backDownHandled = false
    private var lastBackHandledMs = 0L
    private lateinit var mediaSession: MediaSession
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastProgressWrite = -5000L
    private val progressTick = object : Runnable {
        override fun run() {
            if (ready && isCurrentlyPlaying()) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastProgressWrite >= 5000L) {
                    saveCurrentProgress()
                    lastProgressWrite = now
                }
                updateUpNext()
                mainHandler.postDelayed(this, if (hasNextEpisode()) 1000 else 5000)
            }
        }
    }
    private val hideHud = Runnable {
        hudLabel.animate().cancel()
        hudLabel.visibility = View.GONE
    }
    private var liveReconnectAttempts = 0
    private val resetReconnectCounter = Runnable { liveReconnectAttempts = 0 }
    private val reconnectRunnable = Runnable {
        if (isFinishing || isDestroyed || !active) return@Runnable
        val resolved = resolvePlaybackUri(uri)
        playbackUri = resolved
        ready = false
        val vlc = compatibility
        if (useVLC && vlc != null) {
            vlc.switchMedia(resolved, 0, seriesTrackPrefs?.audioLang, seriesTrackPrefs?.subtitleLang) {
                failed(retryXtream = false)
            }
        } else {
            open()
        }
    }
    private var episodeUrls = ArrayList<String>()
    private var episodeTitles = ArrayList<String>()
    private var episodeSeasons = LongArray(0)
    private var episodeNumbers = IntArray(0)
    private var episodeIndex = -1
    private var channelUrls = ArrayList<String>()
    private var channelTitles = ArrayList<String>()
    private var channelIndex = -1
    private var previousChannel = -1
    private lateinit var previousButton: Button
    private lateinit var liveBanner: LinearLayout
    private lateinit var nowTitle: TextView
    private lateinit var nextTitle: TextView
    private lateinit var liveProgress: ProgressBar
    private val hideBanner = Runnable {
        liveBanner.visibility = View.GONE
        if (epgLabel.text.isNotEmpty()) epgLabel.visibility = View.VISIBLE
    }
    private var isLiveStream = false
    private var seriesTrackPrefs: SeriesTrackPrefs? = null
    private var resumeLookupDone = false
    private val resumeReads = Executors.newSingleThreadExecutor()
    private var pipReceiverRegistered = false
    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_PIP_TOGGLE || !ready) return
            val player: MediaController.MediaPlayerControl = compatibility ?: video
            if (player.isPlaying) {
                if (player.canPause()) player.pause()
            } else {
                player.start()
            }
            updatePipParams()
        }
    }
    private var fallbackTried = false
    private lateinit var vlcChoices: Bundle
    private var errorDialog: Dialog? = null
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
            displayMode = state.getString("displayMode")?.let {
                runCatching { DisplayMode.valueOf(it) }.getOrNull()
            } ?: DisplayMode.FIT
        }
        vlcChoices = state?.getBundle("vlcChoices") ?: Bundle()
        position = state?.getInt("position") ?: 0
        playing = state?.getBoolean("playing", true) ?: true
        recorded = state?.getBoolean("recorded") ?: false
        playbackSpeed = state?.getFloat("playbackSpeed", 1f) ?: 1f
        episodeUrls = state?.getStringArrayList("episodeUrls")
            ?: intent.getStringArrayListExtra("episodeUrls") ?: ArrayList()
        episodeTitles = state?.getStringArrayList("episodeTitles")
            ?: intent.getStringArrayListExtra("episodeTitles") ?: ArrayList()
        episodeSeasons = state?.getLongArray("episodeSeasons")
            ?: intent.getLongArrayExtra("episodeSeasons") ?: LongArray(0)
        episodeNumbers = state?.getIntArray("episodeNumbers")
            ?: intent.getIntArrayExtra("episodeNumbers") ?: IntArray(0)
        episodeIndex = state?.getInt("episodeIndex", -1)
            ?: intent.getIntExtra("episodeIndex", -1)
        if (episodeIndex in episodeUrls.indices) {
            uri = Uri.parse(episodeUrls[episodeIndex])
            intent.putExtra("title", episodeTitles.getOrNull(episodeIndex))
            if (state == null) displayMode = runCatching {
                DisplayMode.valueOf(playerPrefs.getString("format.$seriesId", "FIT")!!)
            }.getOrDefault(DisplayMode.FIT)
            val key = historyKey()
            resumeReads.execute {
                val saved = runCatching { Library.open(applicationContext).episodeProgressForSeries(key) }.getOrDefault(emptyMap())
                runOnUiThread { for ((url, value) in saved) episodeState.putIfAbsent(url, value) }
            }
        }
        channelUrls = state?.getStringArrayList("channelUrls")
            ?: intent.getStringArrayListExtra("channelUrls") ?: ArrayList()
        channelTitles = state?.getStringArrayList("channelTitles")
            ?: intent.getStringArrayListExtra("channelTitles") ?: ArrayList()
        channelIndex = state?.getInt("channelIndex", -1)
            ?: intent.getIntExtra("channelIndex", -1)
        previousChannel = state?.getInt("previousChannel", -1) ?: -1
        if (channelIndex in channelUrls.indices) {
            uri = Uri.parse(channelUrls[channelIndex])
            intent.putExtra("history", uri.toString())
            intent.putExtra("title", channelTitles.getOrNull(channelIndex))
        }
        isLiveStream = state?.getBoolean("isLive", false)
            ?: intent.getBooleanExtra("isLive", false)
        resumeLookupDone = state != null || position > 0
        volumeControlStream = AudioManager.STREAM_MUSIC
        mediaSession = MediaSession(this, "Trame").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    val p: MediaController.MediaPlayerControl = compatibility ?: video
                    p.start()
                    updateMediaSession()
                    updatePipParams()
                }
                override fun onPause() {
                    touch?.cancel()
                    val p: MediaController.MediaPlayerControl = compatibility ?: video
                    if (p.canPause()) p.pause()
                    updateMediaSession()
                    updatePipParams()
                }
                override fun onSeekTo(pos: Long) {
                    if (::controls.isInitialized) controls.cancelSeek()
                    val p: MediaController.MediaPlayerControl = compatibility ?: video
                    p.seekTo(pos.toInt().coerceAtLeast(0))
                    updateMediaSession()
                }
            })
            isActive = true
        }
        configureEdgeToEdge()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = false
            setBackgroundColor(Color.BLACK)
        }
        topOverlay = column().apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xe8101113.toInt(), 0xa8101113.toInt(), 0x00101113)
            )
            setPadding(0, 0, 0, dp(12))
            clipChildren = false
            clipToPadding = false
        }
        bar = row().apply {
            if (isTv()) {
                setPadding(dp(36), dp(22), dp(36), dp(18))
            } else {
                pad(14, 6)
            }
            clipChildren = false
            clipToPadding = false
        }
        bar.addView(iconButton(R.drawable.ic_back, tr("Fermer")) { finish() }.apply {
            imageTintList = ColorStateList.valueOf(paper)
            glassSurface(22, 0x32ffffff)
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) })
        val details = column().apply { pad(4, 0) }
        titleLabel = label(intent.getStringExtra("title").orEmpty(), if (isTv()) 22f else 16f, bold = true)
        epgLabel = label("", 12.5f, coral, bold = true).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        val sourceName = InterfaceLanguage.sourceName(intent.getStringExtra("source").orEmpty())
        val subtitle = if (isLiveStream) listOf(tr("Direct"), sourceName).filter { it.isNotBlank() }.joinToString("  ·  ")
            else sourceName
        val source = label(subtitle, if (isTv()) 14f else 12f, if (isLiveStream) coral else muted)
        for (line in listOf(titleLabel, source)) {
            if (line.text.isEmpty()) continue
            line.isSingleLine = true
            line.ellipsize = TextUtils.TruncateAt.END
            details.addView(line)
        }
        details.addView(epgLabel)
        bar.addView(details, weight())
        castButton = pillAction(R.drawable.ic_cast, "") { showCastDialog() }.apply {
            contentDescription = tr("Diffuser")
            tooltipText = tr("Diffuser")
            minWidth = dp(40)
            pad(10, 0)
            compoundDrawablePadding = 0
        }
        bar.addView(castButton, LinearLayout.LayoutParams(-2, dp(40)).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        })
        lockButton = iconButton(R.drawable.ic_lock, tr("Verrouiller")) { setLocked(true) }.apply {
            imageTintList = ColorStateList.valueOf(paper)
            glassSurface(22, 0x32ffffff)
            if (isTv()) visibility = View.GONE
        }
        bar.addView(iconButton(R.drawable.ic_timer, tr("Minuterie")) {
            showSleepTimer()
        }.also { sleepButton = it }, dp(44), dp(44))
        setSleepTimer(state?.getLong("sleepDeadline") ?: 0L)
        bar.addView(lockButton, dp(44), dp(44))
        topOverlay.addView(bar)
        fun programmeLine(size: Float, color: Int) = label("", size, color, bold = true).apply {
            includeFontPadding = false
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        nowTitle = programmeLine(15f, paper)
        nextTitle = programmeLine(13f, coral)
        liveProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            progressTintList = ColorStateList.valueOf(coral)
            visibility = View.GONE
        }
        liveBanner = column().apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            background = GradientDrawable().apply {
                setColor(0xE6101113.toInt())
                cornerRadius = dp(8).toFloat()
            }
            minimumHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            pad(12, if (isTv()) 8 else 4)
            addView(nowTitle)
            addView(liveProgress, LinearLayout.LayoutParams(-1, dp(8)))
            addView(nextTitle)
        }
        topOverlay.addView(liveBanner, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = dp(if (isTv()) 28 else 14)
            marginEnd = marginStart
        })
        topOverlay.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val params = liveBanner.layoutParams as LinearLayout.LayoutParams
            val available = view.width - view.paddingLeft - view.paddingRight - params.marginStart - params.marginEnd
            val width = available.coerceIn(0, dp(420))
            if (width != params.width) {
                params.width = width
                liveBanner.layoutParams = params
            }
        }

        tracks = PlaybackTracks(this, state)
        trackButton = pillAction(R.drawable.ic_tracks, if (isTv()) tr("Audio et sous-titres") else tr("Audio / ST")) {
            if (useVLC) compatibility?.tracks(trackButton) { pickSubtitleFile() } else tracks.showMenu(trackButton)
        }.apply {
            contentDescription = tr("Audio et sous-titres")
            tooltipText = tr("Audio et sous-titres")
        }
        framingButton = pillAction(R.drawable.ic_aspect, "") {
            displayMode = displayMode.next()
            if (episodeIndex >= 0) playerPrefs.edit().putString("format.$seriesId", displayMode.name).apply()
            framing = VideoFraming()
            applyDisplayMode()
            applyFraming()
        }.apply {
            contentDescription = tr("Format vidéo")
            tooltipText = tr("Format vidéo")
        }
        nextEpisodeButton = pillAction(R.drawable.ic_skip_next, tr("Épisode suivant")) { playNextEpisode() }.apply {
            visibility = if (hasNextEpisode()) View.VISIBLE else View.GONE
        }
        previousButton = pillAction(R.drawable.ic_back, tr("Chaîne précédente")) {
            switchToChannel(previousChannel)
        }.apply { visibility = if (previousChannel in channelUrls.indices) View.VISIBLE else View.GONE }
        channelsButton = pillAction(R.drawable.ic_live, tr("Chaînes")) { showChannelSwitcher() }.apply {
            visibility = if (channelUrls.size > 1) View.VISIBLE else View.GONE
        }
        switchPlayer = action("") {
            if (ready) {
                playing = compatibility?.isPlaying ?: video.isPlaying
                saveCurrentProgress()
            }
            fallbackTried = false
            changePlayer()
        }.apply { styleActionPill() }
        fullscreenButton = iconButton(R.drawable.ic_fullscreen, tr("Plein écran")) {
            setFullscreen(!fullscreen)
            if (ready) {
                if (fullscreen) controls.hide() else controls.show()
            }
        }.apply {
            imageTintList = ColorStateList.valueOf(paper)
            glassSurface(22, 0x32ffffff)
            if (isTv()) visibility = View.GONE
        }
        screen = FrameLayout(this)
        root.addView(screen, LinearLayout.LayoutParams(-1, 0, 1f))
        picture = FrameLayout(this).apply {
            // The video surfaces sit behind the TV controls and must never take D-pad focus.
            if (isTv()) descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            clipChildren = true
            clipToPadding = true
        }
        screen.addView(picture, FrameLayout.LayoutParams(-1, -1))
        picture.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyFraming() }
        video = object : VideoView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = getDefaultSize(0, widthMeasureSpec)
                val h = getDefaultSize(0, heightMeasureSpec)
                if (systemVideoWidth > 0 && systemVideoHeight > 0 && w > 0 && h > 0) {
                    val (mw, mh) = VideoFraming.measure(
                        systemVideoWidth, systemVideoHeight, w, h, activeDisplayMode())
                    setMeasuredDimension(mw, mh)
                } else {
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                }
            }

            override fun start() {
                super.start()
                picture.keepScreenOn = true
                controls.playbackChanged()
                updatePipParams()
            }

            override fun pause() {
                super.pause()
                picture.keepScreenOn = false
                controls.playbackChanged()
                updatePipParams()
            }

            override fun seekTo(msec: Int) {
                this@PlayerActivity.position = msec.coerceAtLeast(0)
                val player = systemPlayer
                if (player == null) super.seekTo(msec)
                else player.seekTo(msec.toLong().coerceAtLeast(0L), MediaPlayer.SEEK_CLOSEST)
            }
        }
        picture.addView(
            video,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        applyDisplayMode()
        controls = SeekController(this, onSpeedChanged = { rate ->
            playbackSpeed = rate
            applySpeed()
        }) { showing ->
            topOverlay.visibility = if (!locked && (!ready || showing)) View.VISIBLE else View.GONE
            if (::upNextCard.isInitialized) {
                val lp = upNextCard.layoutParams as? FrameLayout.LayoutParams
                val targetBottom = dp(if (showing) (if (isTv()) 244 else 212) else (if (isTv()) 32 else 88))
                if (lp != null && lp.bottomMargin != targetBottom) {
                    lp.bottomMargin = targetBottom
                    upNextCard.layoutParams = lp
                }
            }
            syncTvOverlayBack()
        }
        controls.setSpeed(effectiveSpeed)
        val episodeButton = pillAction(R.drawable.ic_series, tr("Épisodes")) { showEpisodes() }.apply {
            if (episodeIndex < 0) visibility = View.GONE
        }
        introButton = action(tr("Passer le générique")) {
            controls.skip(playerPrefs.getInt("intro.$seriesId", 60) * 1000)
        }.apply {
            if (episodeIndex < 0 || playerPrefs.getInt("intro.$seriesId", 60) == 0) visibility = View.GONE
        }
        val options = pillAction(R.drawable.ic_settings, tr("Plus d’options")) { showOptions() }
        controls.preview = { previewFrame(it) }
        controls.setBottomActions(
            listOf(trackButton, episodeButton, channelsButton, options, introButton, previousButton, nextEpisodeButton, framingButton, switchPlayer),
            fullscreenButton
        )
        hudLabel = label("", 15f, paper, bold = true).apply {
            pad(18, 10)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xF020222A.toInt(), 0xF514151A.toInt())
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1).coerceAtLeast(1), 0x28FFFFFF)
            }
            elevation = dp(12).toFloat()
            visibility = View.GONE
        }
        screen.addView(View(this).apply {
            contentDescription = tr("Afficher ou masquer les commandes de lecture")
            isFocusable = !isTv()
            setOnClickListener {
                if (locked) {
                    unlockButton.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                if (ready) {
                    if (controls.visibility == View.VISIBLE) controls.hide() else controls.show()
                }
            }
            val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                private var cropUnlocked = false
                private var cropOvershoot = 1f

                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    if (locked) return false
                    val limit = if (fullscreen && activeDisplayMode() == DisplayMode.FIT) fillScale() else null
                    cropUnlocked = limit == null || limit <= 1f || framing.scale >= limit - 0.01f
                    cropOvershoot = 1f
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (!locked && ready && width > 0 && height > 0) {
                        val focusX = detector.focusX / width
                        val focusY = detector.focusY / height
                        val next = framing.pinch(detector.scaleFactor, focusX, focusY)
                        val limit = if (fullscreen && activeDisplayMode() == DisplayMode.FIT) fillScale() else null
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
            val listener = PlayerTouch(
                this@PlayerActivity, this, pinch,
                player = { if (ready && !locked) compatibility ?: video else null },
                boost = { enabled ->
                    boosted = enabled
                    applySpeed()
                    updateMediaSession()
                },
                preview = { previewFrame(it) },
                hud = hudLabel,
                feedback = ::showHud,
                dismiss = {
                    mainHandler.removeCallbacks(hideHud)
                    mainHandler.postDelayed(hideHud, 800)
                }
            )
            touch = listener
            setOnTouchListener(listener)
        }, FrameLayout.LayoutParams(-1, -1))
        touch?.let { screen.addView(it.gauge) }
        screen.addView(frames.image, FrameLayout.LayoutParams(dp(160), dp(90), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(if (isTv()) 110 else 72)
        })
        screen.addView(hudLabel, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        upNextCard = column().apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xF222242C.toInt(), 0xF615161B.toInt())
            ).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1).coerceAtLeast(1), 0x30FFFFFF)
            }
            elevation = dp(12).toFloat()
            pad(16, 14)
            visibility = View.GONE
            upNextCaption = label("", 11.5f, coral, bold = true).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(upNextCaption)
            upNextTitle = label("", 14.5f, paper, bold = true).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, dp(10))
            }
            addView(upNextTitle)
            val actions = row().apply {
                clipChildren = false
                clipToPadding = false
                upNextPlayButton = primaryCta(tr("Lancer")) {
                    upNextCard.visibility = View.GONE
                    saveCurrentProgress()
                    advanceOnEnd()
                }.apply { pad(14, 0) }
                addView(upNextPlayButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
                addView(secondaryCta(tr("Annuler")) {
                    upNextDismissedFor = episodeIndex
                    upNextCard.visibility = View.GONE
                    syncTvOverlayBack()
                }.apply { pad(14, 0) }, LinearLayout.LayoutParams(-2, dp(48)))
            }
            addView(actions)
        }
        screen.addView(upNextCard, FrameLayout.LayoutParams(dp(if (isTv()) 308 else 268), -2, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(if (isTv()) 28 else 20)
            bottomMargin = dp(if (isTv()) 32 else 88)
        })
        unlockButton = pillAction(R.drawable.ic_unlock, tr("Déverrouiller")) { setLocked(false) }.apply {
            coralGlowSurface(22)
            setTextColor(ink)
            compoundDrawables[0]?.mutate()?.setTint(ink)
            visibility = View.GONE
        }
        screen.addView(unlockButton, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(24)
        })
        progress = LoadingSignal(this, tr("Ouverture…")).apply {
            pad(14, 9)
            background = shape(panel, 6)
        }
        screen.addView(progress, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(20)
        })
        val footer = column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(tracks.caption, LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(8), 0, dp(8), dp(8))
            })
            addView(controls)
        }
        screen.addView(footer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        screen.addView(topOverlay, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        root.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, 0, 0, 0)
            if (isInPictureInPictureMode) {
                topOverlay.setPadding(0, 0, 0, 0)
                footer.setPadding(0, 0, 0, 0)
            } else if (Build.VERSION.SDK_INT >= 30) {
                val type = if (fullscreen) WindowInsets.Type.displayCutout()
                    else WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                val safe = insets.getInsets(type)
                topOverlay.setPadding(safe.left, safe.top, safe.right, dp(12))
                footer.setPadding(safe.left, 0, safe.right, safe.bottom)
            } else {
                @Suppress("DEPRECATION")
                val cutout = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
                @Suppress("DEPRECATION")
                val left = if (fullscreen) cutout?.safeInsetLeft ?: 0
                    else maxOf(insets.systemWindowInsetLeft, cutout?.safeInsetLeft ?: 0)
                @Suppress("DEPRECATION")
                val top = if (fullscreen) cutout?.safeInsetTop ?: 0
                    else maxOf(insets.systemWindowInsetTop, cutout?.safeInsetTop ?: 0)
                @Suppress("DEPRECATION")
                val right = if (fullscreen) cutout?.safeInsetRight ?: 0
                    else maxOf(insets.systemWindowInsetRight, cutout?.safeInsetRight ?: 0)
                @Suppress("DEPRECATION")
                val bottom = if (fullscreen) cutout?.safeInsetBottom ?: 0
                    else maxOf(insets.systemWindowInsetBottom, cutout?.safeInsetBottom ?: 0)
                topOverlay.setPadding(left, top, right, dp(12))
                footer.setPadding(left, 0, right, bottom)
            }
            insets
        }
        setContentView(root)
        if (isTv()) {
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.apply {
                    systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsets.Type.systemBars())
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    )
            }
        }
        if (state?.getBoolean("fullscreen") == true) setFullscreen(true)

        video.setOnPreparedListener { player ->
            if (useVLC) return@setOnPreparedListener
            reportReady("System")
            systemPlayer = player
            systemVideoWidth = player.videoWidth
            systemVideoHeight = player.videoHeight
            player.setOnVideoSizeChangedListener { _, w, h ->
                if (systemPlayer === player) {
                    systemVideoWidth = w
                    systemVideoHeight = h
                    video.requestLayout()
                    updatePipParams()
                }
            }
            video.requestLayout()
            player.setOnSeekCompleteListener { sender ->
                if (systemPlayer === sender) controls.playbackChanged()
            }
            tracks.attach(player)
            ready = true
            trackButton.isEnabled = true
            progress.visibility = View.GONE
            if (!isLiveStream && position > 0) video.seekTo(position)
            applySpeed()
            if (playing && active) {
                picture.keepScreenOn = true
                video.start()
            } else {
                picture.keepScreenOn = false
            }
            recordPlayback()
            controls.bind(video)
            showInitialControls()
            scheduleProgressUpdates()
            updateMediaSession()
            updatePipParams()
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
            picture.keepScreenOn = false
            progress.visibility = View.GONE
            playing = false
            position = 0
            saveProgressValue(video.duration, video.duration)
            if (sleepDeadline == -1L) { finish(); return@setOnCompletionListener }
            if (advanceOnEnd()) return@setOnCompletionListener
            video.seekTo(0)
            controls.show(0)
            updateMediaSession()
            updatePipParams()
        }
        video.setOnErrorListener { _, _, extra ->
            if (useVLC || isFinishing) return@setOnErrorListener true
            failed(retryXtream = extra == MediaPlayer.MEDIA_ERROR_IO)
            true
        }
    }

    @Suppress("DEPRECATION")
    private fun configureEdgeToEdge() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        }
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun setFullscreen(enabled: Boolean) {
        fullscreen = enabled
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        screen.rootView.requestApplyInsets()
        framing = VideoFraming()
        applyFraming()
        video.requestLayout()
        compatibility?.updateSurfaces()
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
            val layoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            window.decorView.systemUiVisibility = if (enabled) {
                layoutFlags or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else layoutFlags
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

    private fun activeDisplayMode(): DisplayMode =
        if (isInPictureInPictureMode) DisplayMode.FIT else displayMode

    private fun applyDisplayMode() {
        val label = when (displayMode) {
            DisplayMode.FIT -> tr("Image entière")
            DisplayMode.STRETCH -> tr("Tout l’écran")
            DisplayMode.CROP -> tr("Recadrer")
        }
        framingButton.text = label
        val active = displayMode != DisplayMode.FIT
        if (active) {
            framingButton.pillSurface(0x3aff967a, 0x80ff967a.toInt(), 12)
        } else {
            framingButton.surface(0x18ffffff, 12)
        }
        val tint = if (active) coral else paper
        framingButton.setTextColor(tint)
        framingButton.compoundDrawables[0]?.mutate()?.setTint(tint)
        compatibility?.setDisplayMode(activeDisplayMode())
        if (::video.isInitialized) video.requestLayout()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        touch?.cancel()
        framing = VideoFraming()
        applyFraming()
        video.requestLayout()
        compatibility?.updateSurfaces()
        screen.rootView.requestApplyInsets()
    }

    private fun fillScale(): Float? {
        val aspect = if (useVLC) compatibility?.displayAspectRatio
            else if (systemVideoHeight > 0) systemVideoWidth.toFloat() / systemVideoHeight else null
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
        if (locked) setLocked(false)
        setFullscreen(false)
        if (ready) controls.show()
    }

    @Deprecated("Legacy Android back navigation")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (isTv()) { handlePlayerBack(); return }
        when {
            locked -> setLocked(false)
            fullscreen -> leaveFullscreen()
            else -> super.onBackPressed()
        }
    }

    private fun syncTvOverlayBack() {
        if (Build.VERSION.SDK_INT < 33 || !isTv()) return
        val interceptBack = playerPrefs.getBoolean("confirmExit", true) || (::controls.isInitialized && controls.isShowing()) ||
            (::upNextCard.isInitialized && upNextCard.visibility == View.VISIBLE)
        if (interceptBack && tvOverlayBack == null) {
            tvOverlayBack = OnBackInvokedCallback {
                handlePlayerBack()
            }.also {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        } else if (!interceptBack && tvOverlayBack != null) {
            tvOverlayBack?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
            tvOverlayBack = null
        }
    }

    private fun handlePlayerBack() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastBackHandledMs < 80L) return
        lastBackHandledMs = now
        val tv = isTv()
        if (locked) {
            if (tv) setLocked(false)
            else unlockButton.visibility = View.VISIBLE
            return
        }
        if (tv && upNextCard.visibility == View.VISIBLE && !controls.isShowing()) {
            upNextDismissedFor = episodeIndex
            upNextCard.visibility = View.GONE
            syncTvOverlayBack()
            return
        }
        if (tv && ready && controls.isShowing()) {
            exitUntil = now + 2000L
            controls.hide()
            return
        }
        if (tv && playerPrefs.getBoolean("confirmExit", true) && now > exitUntil) {
            exitUntil = now + 2000
            flash(tr("Appuyez à nouveau pour quitter"))
            return
        }
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(resetReconnectCounter)
        finish()
    }

    private fun changePlayer() {
        releasePlayer()
        useVLC = !useVLC
        open()
    }

    private fun releasePlayer() {
        touch?.cancel()
        mainHandler.removeCallbacks(onDemandStartupTimeout)
        mainHandler.removeCallbacks(progressTick)
        if (::picture.isInitialized) picture.keepScreenOn = false
        ready = false
        systemPlayer = null
        systemVideoWidth = 0
        systemVideoHeight = 0
        tracks.attach(null)
        trackButton.isEnabled = false
        controls.bind(null)
        val old = compatibility
        compatibility = null
        openAfterRelease = false
        if (old != null) {
            releasingVlc = true
            old.close {
                releasingVlc = false
                if (openAfterRelease && !isFinishing && !isDestroyed) {
                    openAfterRelease = false
                    open()
                }
            }
        }
        if (!useVLC) video.stopPlayback()
        updateMediaSession()
        updatePipParams()
    }

    private val playerPrefs by lazy { getSharedPreferences("trame", MODE_PRIVATE) }
    private val seriesId by lazy { java.util.UUID.nameUUIDFromBytes(historyKey().toByteArray()).toString() }
    private val episodeState = mutableMapOf<String, EpisodeProgress>()
    private val marked = mutableMapOf<String, Boolean>()
    private var schedule = emptyList<EpgProgram>()
    private lateinit var introButton: Button
    private var sidePanel: Dialog? = null
    private val frames by lazy { FramePreview(this) }
    private var zapping = false
    private var exitUntil = 0L
    private fun showInitialControls() {
        if (zapping && isTv() && isLiveStream) {
            // Keep the next horizontal press available for channel changes.
            controls.hide()
            if (!locked && !isInPictureInPictureMode) flash(titleLabel.text.toString())
        } else if (!locked && !isInPictureInPictureMode) controls.show()
        zapping = false
    }

    private var centerDown = false
    private val centerHold = Runnable {
        if (centerDown && active && ready && !locked) {
            centerDown = false
            performCinemaKey(Direction.CENTER, true)
        }
    }

    private fun showPanel(dialog: Dialog) {
        sidePanel?.dismiss()
        sidePanel = dialog
        dialog.show()
    }

    private fun previewFrame(ms: Int) {
        if (!isLiveStream && !isInPictureInPictureMode && ready) frames.request(playbackUri, ms)
    }

    private fun flash(message: String) {
        showHud(message)
        mainHandler.postDelayed(hideHud, 1300)
    }

    private fun showEpisodes() {
        if (episodeIndex !in episodeUrls.indices) return
        val key = historyKey()
        val entries = episodeUrls.mapIndexed { i, url ->
            EpisodeShelf.get(key, url) ?: Episode(url, episodeTitles.getOrNull(i).orEmpty(), episodeSeasons.getOrNull(i) ?: 0L)
        }
        saveCurrentProgress()
        showPanel(episodePanel(entries, episodeNumbers, episodeIndex, episodeState,
            play = { i, resume ->
                saveCurrentProgress()
                playEpisodeAt(i, resume)
            },
            mark = { i, watched ->
                val ep = entries[i]
                val number = episodeNumbers.getOrNull(i) ?: i + 1
                marked[ep.url] = watched
                episodeState[ep.url] = EpisodeProgress(key, ep.url, ep.title, ep.season, number, 0, 0, watched)
                Library.writes.execute { Library.open(applicationContext).markEpisodes(key, listOf(number to ep), watched) }
            }
        ))
    }

    private fun showGuide() {
        val format = android.text.format.DateFormat.getTimeFormat(this)
        showPanel(playerPanel(tr("Guide TV")) { dialog ->
            val rows = column().apply { pad(14, 8) }
            rows.addView(label(titleLabel.text.toString(), 16f, coral, true).apply { pad(8, 8) })
            if (schedule.isEmpty()) rows.addView(label(tr("Programme indisponible"), 14f, muted).apply { pad(8, 10) })
            val now = System.currentTimeMillis()
            schedule.forEach { p ->
                val current = now in p.startMs until p.endMs
                rows.addView(column().apply {
                    pad(12, 10)
                    if (current) background = shape(0x20ff967a, 12)
                    tvFocusRing(12, 1f)
                    addView(label(format.format(java.util.Date(p.startMs)) + " – " + format.format(java.util.Date(p.endMs)),
                        13f, if (current) coral else muted))
                    addView(label(p.title, 15f, paper, true))
                    val info = label(p.description ?: tr("Aucun résumé disponible."), 14f, muted).apply { visibility = View.GONE }
                    addView(info)
                    setOnClickListener { info.visibility = if (info.isShown) View.GONE else View.VISIBLE }
                })
            }
            if (channelUrls.size > 1) rows.addView(action(tr("Chaînes")) { dialog.dismiss(); showChannelSwitcher() })
            addView(ScrollView(this@PlayerActivity).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    private fun toggleFavorite() {
        val key = historyKey()
        Library.writes.execute {
            val lib = Library.open(applicationContext)
            val state = runCatching { lib.toggle(key); lib.titleByUrl(key)?.favorite }.getOrNull()
            runOnUiThread {
                if (active && historyKey() == key) flash(tr(when (state) {
                    true -> "Ajouté aux favoris"
                    false -> "Retiré des favoris"
                    null -> "Favoris indisponibles"
                }))
            }
        }
    }

    private fun showOptions() {
        val media: MediaController.MediaPlayerControl = compatibility ?: video
        val series = episodeIndex in episodeUrls.indices
        showPanel(playerPanel(tr("Plus d’options")) { dialog ->
            val rows = column().apply { pad(14, 8) }
            fun option(name: String, select: () -> Unit) {
                rows.addView(action(name) { dialog.dismiss(); select() }.apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            }
            fun toggle(key: String, name: String, default: Boolean = true, change: () -> Unit = {}) {
                rows.addView(CheckBox(this@PlayerActivity).apply {
                    text = name
                    setTextColor(paper)
                    buttonTintList = ColorStateList.valueOf(coral)
                    minHeight = dp(48)
                    isChecked = playerPrefs.getBoolean(key, default)
                    tvFocusRing(10, 1f)
                    setOnCheckedChangeListener { _, value ->
                        playerPrefs.edit().putBoolean(key, value).apply()
                        change()
                    }
                }, LinearLayout.LayoutParams(-1, -2))
            }
            if (series) {
                option(tr("Épisodes")) { showEpisodes() }
                toggle("autoplay", tr("Lecture automatique")) { updateUpNext() }
                val seconds = playerPrefs.getInt("intro.$seriesId", 60)
                option(tr("Durée du générique") + " · $seconds s") {
                    val times = listOf(0, 15, 30, 45, 60, 75, 90, 120, 150, 180)
                    val labels = times.map { if (it == 0) tr("Désactivé") else "$it s" }
                    AlertDialog.Builder(this@PlayerActivity).setTitle(tr("Durée du générique"))
                        .setSingleChoiceItems(labels.toTypedArray(), times.indexOf(seconds)) { d, i ->
                            playerPrefs.edit().putInt("intro.$seriesId", times[i]).apply()
                            introButton.visibility = if (times[i] > 0) View.VISIBLE else View.GONE
                            d.dismiss()
                        }.show()
                }
            }
            if (isLiveStream) {
                option(tr("Guide TV")) { showGuide() }
                if (channelUrls.size > 1) option(tr("Chaînes")) { showChannelSwitcher() }
                option(tr("Favoris") + "  ±") { toggleFavorite() }
            }
            option(tr("Audio et sous-titres")) { trackButton.performClick() }
            option(tr("Minuterie")) { showSleepTimer() }
            if (!isLiveStream && media.duration > 0) {
                toggle("remaining", tr("Temps restant"), false) { controls.playbackChanged() }
            }
            if (isTv()) toggle("confirmExit", tr("Double retour pour quitter")) { syncTvOverlayBack() }
            else for ((key, name) in touchSettings) toggle(key, tr(name))
            rows.addView(label(tr("Informations vidéo"), 16f, coral, true).apply { pad(10, 10) })
            val details = runCatching { compatibility?.diagnostics() ?: systemDiagnostics(systemPlayer) }
                .getOrDefault(if (useVLC) "VLC" else tr("Système"))
            if (useVLC) {
                val preference = when (playerPrefs.getString("hwDecoder", "auto")) {
                    "hw" -> tr("Matériel")
                    "sw" -> tr("Logiciel")
                    else -> tr("Automatique")
                }
                rows.addView(label(tr("Décodage demandé") + " · " + preference, 13f, muted).apply { pad(10, 4) })
            }
            rows.addView(label(details, 14f, paper).apply { pad(10, 6); tvFocusRing(10, 1f) })
            addView(ScrollView(this@PlayerActivity).apply { addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    private fun performCinemaKey(key: Direction, hold: Boolean = false) {
        val media: MediaController.MediaPlayerControl = compatibility ?: video
        when (cinemaKey(key, isLiveStream, episodeIndex in episodeUrls.indices, channelUrls.size > 1, hold)) {
            CinemaKey.PLAY -> {
                if (!media.isPlaying) media.start() else if (media.canPause()) media.pause()
                controls.show()
            }
            CinemaKey.INFO, CinemaKey.CONTROLS -> controls.show()
            CinemaKey.EPISODES -> showEpisodes()
            CinemaKey.GUIDE -> showGuide()
            CinemaKey.CHANNELS -> showChannelSwitcher()
            CinemaKey.PREVIOUS -> switchChannel(-1)
            CinemaKey.NEXT -> switchChannel(1)
            CinemaKey.OPTIONS -> showOptions()
            CinemaKey.FAVORITE -> toggleFavorite()
            CinemaKey.SCRUB -> Unit // Handled on key down with repeat timing.
        }
    }

    private fun canAdvance() = playerPrefs.getBoolean("autoplay", true) &&
        sleepDeadline != -1L && hasNextEpisode() && upNextDismissedFor != episodeIndex && !locked &&
        active && sidePanel?.isShowing != true

    private fun advanceOnEnd(): Boolean {
        if (!canAdvance()) return false
        val i = upcomingEpisode()
            ?: return false
        playEpisodeAt(i, resumeAt(i))
        return true
    }

    private fun upcomingEpisode() = nextUnseen(episodeIndex, episodeUrls.size) {
        episodeState[episodeUrls[it]]?.watched == true
    }

    private fun resumeAt(i: Int) = episodeState[episodeUrls[i]]?.takeUnless { it.watched }?.positionMs?.toInt() ?: 0

    private fun historyKey(): String = intent.getStringExtra("history") ?: uri.toString()

    private fun progressKey(): String = uri.toString()

    private fun recordPlayback() {
        if (recorded) return
        recorded = true
        val key = historyKey()
        Library.writes.execute { Library.open(applicationContext).played(key) }
        updateMediaSessionMetadata()
    }

    private fun saveCurrentProgress() {
        if (!ready) return
        val player: MediaController.MediaPlayerControl = compatibility ?: video
        val current = player.currentPosition
        // Ignore zero during teardown. Explicit seeks and completion set position directly.
        if (current > 0) position = current
        saveProgressValue(position, player.duration)
    }

    private fun saveProgressValue(posMs: Int, durMs: Int) {
        if (durMs <= 0 || isLiveStream || intent.getBooleanExtra("replay", false)) return
        val key = progressKey()
        val seriesKey = historyKey()
        val epIdx = episodeIndex
        val isEpisode = epIdx in episodeUrls.indices
        val epTitle = episodeTitles.getOrNull(epIdx) ?: titleLabel.text.toString()
        val epSeason = episodeSeasons.getOrNull(epIdx) ?: 0L
        val epNum = episodeNumbers.getOrNull(epIdx) ?: (epIdx + 1)
        if (isEpisode) {
            if (key in marked) return
            val watched = posMs >= durMs * .92
            if (watched || posMs >= 10_000) episodeState[key] = EpisodeProgress(
                seriesKey, key, epTitle, epSeason, epNum, if (watched) 0L else posMs.toLong(), durMs.toLong(), watched)
        }
        Library.writes.execute {
            val lib = Library.open(applicationContext)
            if (isEpisode) {
                lib.saveEpisodeProgress(seriesKey, key, epTitle, epSeason, epNum, posMs.toLong(), durMs.toLong())
            } else lib.saveProgress(key, posMs, durMs)
        }
    }

    @Volatile private var epgGeneration = 0
    private var epgToken: CancelToken? = null
    private val guideReads = Executors.newSingleThreadExecutor()

    private var guideUrl: String? = null

    private fun refreshLiveEpg() {
        if (!isLiveStream) {
            epgLabel.visibility = View.GONE
            return
        }
        val currentUrl = uri.toString()
        if (guideUrl == currentUrl) return
        guideUrl = currentUrl
        schedule = emptyList()
        epgLabel.visibility = View.GONE
        mainHandler.removeCallbacks(hideBanner)
        liveBanner.visibility = View.GONE
        epgLabel.text = ""
        epgLabel.setOnClickListener(null)
        val name = titleLabel.text.toString()
        val request = ++epgGeneration
        epgToken?.cancel()
        val token = CancelToken()
        epgToken = token
        val started = android.os.SystemClock.elapsedRealtime()
        guideReads.execute {
            if (request != epgGeneration) return@execute
            val epg = runCatching {
                val login = Library.open(applicationContext).sourceLoginForUrl(currentUrl)
                val epgUrl = login?.let { TitleInfo.shortEpgUrl(it, currentUrl, limit = 48) }
                epgUrl?.let { Catalog.fetchShortEpg(applicationContext, Uri.parse(it), token) }
            }.getOrNull() ?: runCatching {
                if (token.cancelled) return@execute
                Library.open(applicationContext).xmlPrograms(currentUrl, name).nowNext()
            }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed || request != epgGeneration || uri.toString() != currentUrl) return@runOnUiThread
                if (epg == null) return@runOnUiThread
                if (android.util.Log.isLoggable("TrameTiming", android.util.Log.DEBUG)) {
                    android.util.Log.d("TrameTiming", "guide ready ${android.os.SystemClock.elapsedRealtime() - started}ms")
                }
                epgLabel.text = listOfNotNull(
                    epg.now?.let { tr("En ce moment") + " · " + it.title },
                    epg.next?.let { tr("À suivre") + " · " + it.title }
                ).joinToString("   ")
                epgLabel.isFocusable = true
                epgLabel.tooltipText = tr("Guide TV")
                schedule = epg.schedule
                epgLabel.setOnClickListener { showGuide() }
                nowTitle.text = epg.now?.let { tr("En ce moment") + " · " + it.title }
                nextTitle.text = epg.next?.let { tr("À suivre") + " · " + it.title }
                nowTitle.visibility = if (epg.now != null) View.VISIBLE else View.GONE
                nextTitle.visibility = if (epg.next != null) View.VISIBLE else View.GONE
                val current = epg.now
                if (current != null && current.startMs > 0 && current.endMs > current.startMs) {
                    liveProgress.progress = (current.progressAt() * 100).roundToInt()
                    liveProgress.visibility = View.VISIBLE
                } else liveProgress.visibility = View.GONE
                if (ready && !locked && !isInPictureInPictureMode && active && !isTv()) controls.show()
                liveBanner.visibility = View.VISIBLE
                liveBanner.tooltipText = tr("Guide TV")
                // Keep the full schedule accessible while the two-line banner is visible.
                liveBanner.setOnClickListener { epgLabel.performClick() }
                mainHandler.postDelayed(hideBanner, 5000)
            }
        }
    }

    private fun resolvePlaybackUri(logical: Uri): Uri =
        Uri.parse(Library.open(applicationContext).resolveUrl(logical.toString()))

    private fun switchChannel(delta: Int) {
        if (channelUrls.size <= 1 || channelIndex < 0) return
        val nextIdx = (channelIndex + delta + channelUrls.size) % channelUrls.size
        switchToChannel(nextIdx)
    }

    private fun switchToChannel(targetIndex: Int) {
        if (targetIndex !in channelUrls.indices || channelUrls[targetIndex] == uri.toString()) return
        openingAt = android.os.SystemClock.elapsedRealtime()
        controls.cancelSeek()
        touch?.cancel()
        zapping = isTv() && !controls.isShowing()
        previousChannel = channelIndex
        mainHandler.removeCallbacks(hideHud)
        hideHud.run()
        previousButton.visibility = View.VISIBLE
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(resetReconnectCounter)
        liveReconnectAttempts = 0
        channelIndex = targetIndex
        uri = Uri.parse(channelUrls[targetIndex])
        playbackUri = resolvePlaybackUri(uri)
        fallbackTried = false
        recorded = false
        position = 0
        val name = channelTitles.getOrNull(targetIndex).orEmpty()
        titleLabel.text = name
        intent.putExtra("uri", uri.toString())
        intent.putExtra("title", name)
        intent.putExtra("history", uri.toString())
        refreshLiveEpg()
        updateMediaSessionMetadata()
        val vlc = compatibility
        if (useVLC && vlc != null) {
            ready = false
            progress.message = tr("Ouverture…")
            progress.visibility = View.VISIBLE
            trackButton.isEnabled = false
            vlc.switchMedia(playbackUri, 0, null, null) { failed(retryXtream = false) }
        } else {
            releasePlayer()
            open()
        }
    }

    private fun showChannelSwitcher() {
        if (channelUrls.size <= 1) return
        showPanel(channelPanel(channelUrls, channelTitles, channelIndex, schedule, resumeReads, ::switchToChannel))
    }

    private fun scheduleProgressUpdates() {
        mainHandler.removeCallbacks(progressTick)
        mainHandler.postDelayed(progressTick, if (hasNextEpisode()) 1000 else 5000)
    }

    private lateinit var sleepButton: View
    private var sleepDeadline = 0L
    private val sleepAction = Runnable { finish() }

    private fun setSleepTimer(deadline: Long) {
        mainHandler.removeCallbacks(sleepAction)
        sleepDeadline = deadline
        if (deadline > 0) {
            mainHandler.postDelayed(sleepAction, (deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
        }
        sleepButton.alpha = if (deadline == 0L) 0.75f else 1f
        sleepButton.contentDescription = tr("Minuterie") + " · " + sleepStatus()
        if (::upNextCard.isInitialized && deadline == -1L) updateUpNext()
    }

    private fun sleepStatus(): String = when (sleepDeadline) {
        -1L -> tr("Fin du titre")
        0L -> tr("Désactivé")
        else -> "${((sleepDeadline - android.os.SystemClock.elapsedRealtime() + 59999) / 60000).coerceAtLeast(0)} min"
    }

    private fun showSleepTimer() {
        val choices = mutableListOf(tr("Désactivé"), "15 min", "30 min", "60 min")
        if (!isLiveStream) choices.add(tr("Fin du titre"))
        android.app.AlertDialog.Builder(this)
            .setTitle(tr("Minuterie") + " · " + sleepStatus())
            .setItems(choices.toTypedArray()) { _, index ->
                setSleepTimer(when (index) {
                    0 -> 0L
                    4 -> -1L
                    else -> android.os.SystemClock.elapsedRealtime() + listOf(15L, 30L, 60L)[index - 1] * 60000
                })
                showHud(tr("Minuterie") + " · " + sleepStatus())
            }.show()
    }

    private fun updateUpNext() {
        val upcoming = upcomingEpisode()
        if (!canAdvance() || upcoming == null || !ready) {
            if (upNextCard.visibility == View.VISIBLE) {
                upNextCard.visibility = View.GONE
                syncTvOverlayBack()
            }
            return
        }
        val player: MediaController.MediaPlayerControl = compatibility ?: video
        val dur = player.duration
        val pos = player.currentPosition
        if (dur <= 30_000 || pos <= 0) return
        val remainingMs = dur - pos
        if (remainingMs in 1..15_000) {
            val secs = ((remainingMs + 999) / 1000).coerceAtLeast(1)
            upNextCaption.text = tr("Épisode suivant dans {0} s", secs)
            upNextTitle.text = episodeTitles.getOrNull(upcoming).orEmpty()
            if (upNextCard.visibility != View.VISIBLE) {
                upNextCard.visibility = View.VISIBLE
                syncTvOverlayBack()
                if (isTv() && !controls.isShowing()) {
                    upNextPlayButton.post { upNextPlayButton.requestFocus() }
                }
            }
        } else if (upNextCard.visibility == View.VISIBLE) {
            upNextCard.visibility = View.GONE
            syncTvOverlayBack()
        }
    }

    private fun hasNextEpisode(): Boolean = episodeIndex >= 0 && episodeIndex + 1 < episodeUrls.size

    private fun playEpisodeAt(targetIndex: Int, resume: Int = 0) {
        frames.clear()
        mainHandler.removeCallbacks(progressTick)
        marked.remove(episodeUrls[targetIndex])
        framing = VideoFraming()
        applyFraming()
        touch?.cancel()
        controls.cancelSeek()
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(resetReconnectCounter)
        liveReconnectAttempts = 0
        upNextCard.visibility = View.GONE
        upNextDismissedFor = -1
        episodeIndex = targetIndex
        uri = Uri.parse(episodeUrls[episodeIndex])
        intent.putExtra("uri", uri.toString())
        playbackUri = resolvePlaybackUri(uri)
        val epTitle = episodeTitles.getOrNull(episodeIndex).orEmpty()
        titleLabel.text = epTitle
        intent.putExtra("title", epTitle)
        nextEpisodeButton.visibility = if (hasNextEpisode()) View.VISIBLE else View.GONE
        position = resume
        playing = true
        fallbackTried = false
        vlcChoices = Bundle()
        val vlc = compatibility
        if (useVLC && vlc != null) {
            ready = false
            progress.message = tr("Ouverture…")
            progress.visibility = View.VISIBLE
            trackButton.isEnabled = false
            scheduleOnDemandStartupTimeout()
            vlc.switchMedia(playbackUri, resume, seriesTrackPrefs?.audioLang, seriesTrackPrefs?.subtitleLang) {
                failed(retryXtream = false)
            }
        } else {
            releasePlayer()
            open()
        }
        updateMediaSessionMetadata()
    }

    private fun playPreviousEpisode() {
        controls.cancelSeek()
        val player: MediaController.MediaPlayerControl = compatibility ?: video
        if (ready && player.currentPosition > 5_000) {
            player.seekTo(0)
            controls.show()
            return
        }
        if (episodeIndex <= 0 || episodeIndex > episodeUrls.size) {
            if (ready) player.seekTo(0)
            return
        }
        saveCurrentProgress()
        playEpisodeAt(episodeIndex - 1)
    }

    private fun playNextEpisode() {
        if (!hasNextEpisode()) return
        saveCurrentProgress()
        playEpisodeAt(episodeIndex + 1, resumeAt(episodeIndex + 1))
    }

    private fun applySpeed() {
        controls.setSpeed(effectiveSpeed)
        if (useVLC) {
            compatibility?.setSpeed(effectiveSpeed)
        } else {
            val sp = systemPlayer ?: return
            runCatching {
                val wasPlaying = sp.isPlaying
                sp.playbackParams = sp.playbackParams.setSpeed(effectiveSpeed)
                if (!wasPlaying && sp.isPlaying) sp.pause()
            }
        }
    }

    private fun setLocked(lock: Boolean) {
        if (lock) touch?.cancel()
        locked = lock
        if (lock) {
            controls.hide()
            topOverlay.visibility = View.GONE
            unlockButton.visibility = View.VISIBLE
        } else {
            unlockButton.visibility = View.GONE
            if (ready) controls.show() else topOverlay.visibility = View.VISIBLE
        }
    }

    private fun showHud(text: String) {
        mainHandler.removeCallbacks(hideHud)
        hudLabel.text = text
        if (hudLabel.visibility != View.VISIBLE) {
            hudLabel.alpha = 0f
            hudLabel.visibility = View.VISIBLE
            hudLabel.animate().alpha(1f).setDuration(120).start()
        } else {
            hudLabel.alpha = 1f
        }
    }

    private fun Button.styleActionPill() {
        textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        minHeight = dp(48)
        minimumHeight = dp(48)
        pad(12, 0)
        glassSurface(24, 0x30ffffff)
        tvFocusRing(24, 1.05f)
    }

    private fun pillAction(iconRes: Int, label: String, onClick: () -> Unit): Button =
        action(label, onClick).apply {
            styleActionPill()
            val icon = getDrawable(iconRes)?.mutate()?.apply {
                setTint(paper)
                setBounds(0, 0, dp(18), dp(18))
            }
            setCompoundDrawables(icon, null, null, null)
            compoundDrawablePadding = dp(6)
        }

    private fun updateCastButton() {
        if (isFinishing || isDestroyed || !::castButton.isInitialized) return
        val vlc = compatibility
        if (!useVLC || vlc == null) {
            castButton.visibility = View.GONE
            return
        }
        castButton.visibility = View.VISIBLE
        val devices = vlc.castDevices()
        val active = vlc.activeRenderer()
        castButton.text = if (devices.isNotEmpty()) "${devices.size}" else ""
        castButton.compoundDrawablePadding = if (devices.isNotEmpty()) dp(4) else 0
        val tint = if (active != null) coral else paper
        if (active != null) {
            castButton.pillSurface(0x3aff967a, 0x80ff967a.toInt(), 18)
        } else {
            castButton.glassSurface(18, 0x30ffffff)
        }
        castButton.setTextColor(tint)
        castButton.compoundDrawables[0]?.mutate()?.setTint(tint)
    }

    private fun externalSender() {
        val media = playbackUri
        AlertDialog.Builder(this)
            .setTitle(tr("AirPlay via une app…"))
            .setMessage(tr("Choisissez une app AirPlay de confiance. Elle recevra le fichier ou l’adresse complète, qui peut contenir vos identifiants."))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (media != playbackUri) return@setPositiveButton
                val request = Intent(Intent.ACTION_VIEW).setDataAndType(media, "video/*")
                if (media.scheme == "content") request.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try {
                    startActivity(Intent.createChooser(request, tr("Diffuser")))
                } catch (_: android.content.ActivityNotFoundException) {
                    messageSheet(tr("Diffuser"), tr("Aucun appareil trouvé"))
                }
            }.show()
    }

    private fun showCastDialog() {
        val vlc = compatibility ?: return
        vlc.ensureCastDiscovery()
        val devices = vlc.castDevices()
        val active = vlc.activeRenderer()
        val labels = mutableListOf(tr("Cet appareil"))
        labels.addAll(devices.map { it.displayName })
        val selected = if (active == null) 0 else devices.indexOfFirst { it.name == active.name }.let { if (it >= 0) it + 1 else 0 }
        if (isTv()) {
            if (devices.isEmpty() && active == null) {
                messageSheet(tr("Diffuser"), tr("Aucun appareil trouvé"))
                return
            }
            var activeRow: View? = null
            val dialog = trameDialog(tr("Diffuser"), maxWidthDp = 500) { dlg ->
                val box = column().apply { pad(18, 14) }
                val listBox = column().apply {
                    background = GradientDrawable().apply {
                        setColor(0xFF111217.toInt())
                        cornerRadius = dp(16).toFloat()
                        setStroke(dp(1).coerceAtLeast(1), 0x1AFFFFFF)
                    }
                    clipToOutline = true
                }
                labels.forEachIndexed { idx, text ->
                    if (idx > 0) {
                        listBox.addView(View(this@PlayerActivity).apply { setBackgroundColor(0x14FFFFFF) },
                            LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)).apply { marginStart = dp(16) })
                    }
                    val isSelected = idx == selected
                    val item = row().apply {
                        minimumHeight = dp(50)
                        pad(16, 12)
                        isClickable = true
                        background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, shape(paper, 0))
                        tvFocusRing(10, 1.01f)
                        setOnClickListener {
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            vlc.setRenderer(if (idx == 0) null else devices[idx - 1])
                            updateCastButton()
                            dlg.dismiss()
                        }
                        addView(label(text, 14.5f, if (isSelected) coral else paper, bold = isSelected).apply {
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                        }, weight())
                        if (isSelected) {
                            addView(View(this@PlayerActivity).apply { background = shape(coral, 4) },
                                LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginStart = dp(10) })
                        }
                    }
                    if (isSelected) activeRow = item
                    listBox.addView(item, LinearLayout.LayoutParams(-1, -2))
                }
                box.addView(listBox)
                addView(ScrollView(this@PlayerActivity).apply { addView(box) })
            }
            dialog.setOnShowListener { activeRow?.post { activeRow?.requestFocus() } }
            dialog.show()
            return
        }
        val builder = AlertDialog.Builder(this).setTitle(tr("Diffuser")).setNegativeButton(tr("Fermer"), null)
        if (playbackUri.scheme in setOf("https", "http", "content")) {
            builder.setNeutralButton(tr("AirPlay via une app…")) { _, _ -> externalSender() }
        }
        if (devices.isEmpty() && active == null) {
            builder.setMessage(tr("Aucun appareil trouvé"))
        } else {
            builder.setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, which ->
                vlc.setRenderer(if (which == 0) null else devices[which - 1])
                updateCastButton()
                dialog.dismiss()
            }
        }
        builder.show()
    }

    @Suppress("DEPRECATION")
    private fun pickSubtitleFile() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try {
            startActivityForResult(picker, REQ_SUBTITLE)
        } catch (_: android.content.ActivityNotFoundException) {
            messageSheet(
                tr("Sous-titres"),
                tr("Aucun sélecteur de fichiers n’est disponible sur cet appareil. Utilisez une adresse ou le QR code.")
            )
        }
    }

    @Deprecated("Document picker callback")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == REQ_SUBTITLE && result == RESULT_OK) {
            data?.data?.let { compatibility?.addSubtitle(it) }
        }
    }

    private fun updateMediaSessionMetadata() {
        if (!::mediaSession.isInitialized) return
        val titleText = titleLabel.text?.toString().orEmpty()
        val sourceText = InterfaceLanguage.sourceName(intent.getStringExtra("source").orEmpty())
        mediaSession.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, titleText)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, sourceText)
                .build()
        )
    }

    private fun updateMediaSession() {
        if (!::mediaSession.isInitialized) return
        val player: MediaController.MediaPlayerControl = compatibility ?: video
        val stateCode = when {
            !ready -> PlaybackState.STATE_BUFFERING
            player.isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        val pos = if (ready) player.currentPosition.toLong().coerceAtLeast(0L) else position.toLong()
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO
        mediaSession.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(stateCode, pos, if (player.isPlaying) effectiveSpeed else 0f)
                .build()
        )
    }

    private fun failed(retryXtream: Boolean) {
        if (isFinishing || errorDialog?.isShowing == true) return
        if (retryXtream && !ready && intent.getBooleanExtra("xtream", false)) {
            xtreamPlaybackFallback(playbackUri)?.let { trimmed ->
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
        errorDialog = if (isTv()) {
            trameDialog(tr("Lecture indisponible"), maxWidthDp = 420, onCancel = { finish() }) { dialog ->
                val body = column().apply { pad(20, 16) }
                body.addView(label(tr("Ce média n’a pu être lu ni avec VLC ni avec le lecteur Android."), 14.5f, muted).apply {
                    setLineSpacing(dp(3).toFloat(), 1f)
                })
                body.addView(primaryCta(tr("Réessayer")) {
                    dialog.dismiss()
                    fallbackTried = false
                    open()
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
                body.addView(secondaryCta(tr("Fermer")) {
                    dialog.dismiss()
                    finish()
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
                addView(body)
            }.also { it.show() }
        } else {
            AlertDialog.Builder(this).setTitle(tr("Lecture indisponible"))
                .setMessage(tr("Ce média n’a pu être lu ni avec VLC ni avec le lecteur Android."))
                .setPositiveButton(tr("Réessayer")) { _, _ ->
                    fallbackTried = false
                    open()
                }
                .setNegativeButton(tr("Fermer")) { _, _ -> finish() }
                .setOnCancelListener { finish() }.show()
        }
    }

    private val onDemandStartupTimeout = Runnable {
        if (!ready && !isFinishing && !isDestroyed) failed(retryXtream = true)
    }

    private fun scheduleOnDemandStartupTimeout() {
        mainHandler.removeCallbacks(onDemandStartupTimeout)
        // Some stalled streams never deliver an error event from either player.
        val onDemand = !isLiveStream && (episodeIndex in episodeUrls.indices || intent.getBooleanExtra("xtream", false))
        if (onDemand && Catalog.web(playbackUri)) {
            mainHandler.postDelayed(onDemandStartupTimeout, 20_000L)
        }
    }

    private var openingAt = 0L

    private fun reportReady(engine: String) {
        mainHandler.removeCallbacks(onDemandStartupTimeout)
        if (openingAt == 0L) return
        if (android.util.Log.isLoggable("TrameTiming", android.util.Log.DEBUG)) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - openingAt
            android.util.Log.d("TrameTiming", "$engine ready ${elapsed}ms")
        }
        openingAt = 0L
    }

    private fun open() {
        // Engine changes and resume can race the stop from a previous channel switch.
        if (releasingVlc) {
            openAfterRelease = true
            return
        }
        openingAt = android.os.SystemClock.elapsedRealtime()
        ready = false
        picture.keepScreenOn = true
        framing = VideoFraming()
        applyFraming()
        playbackUri = resolvePlaybackUri(playbackUri)
        scheduleOnDemandStartupTimeout()
        progress.message = tr("Ouverture…")
        progress.visibility = View.VISIBLE
        switchPlayer.text = if (useVLC) tr("Système") else "VLC"
        switchPlayer.contentDescription = if (useVLC) tr("Passer au lecteur Android") else tr("Passer au lecteur VLC")
        castButton.visibility = if (useVLC) View.VISIBLE else View.GONE
        video.visibility = if (useVLC) View.GONE else View.VISIBLE
        refreshLiveEpg()
        if (episodeIndex >= 0 && seriesTrackPrefs == null) {
            val seriesKey = historyKey()
            resumeReads.execute {
                val loaded = runCatching { Library.open(applicationContext).seriesTracks(seriesKey) }.getOrNull()
                if (loaded != null) seriesTrackPrefs = loaded
            }
        }
        trackButton.isEnabled = false
        if (!useVLC) {
            video.setVideoURI(playbackUri)
            updatePipParams()
            return
        }
        progress.message = tr("Chargement avec VLC…")
        try {
            val seriesKey = if (episodeIndex >= 0) historyKey() else null
            val next = CompatibilityPlayer(
                this,
                picture,
                controls,
                vlcChoices,
                onSeek = { position = it },
                onCastChanged = { updateCastButton() },
                seriesAudioPref = seriesTrackPrefs?.audioLang,
                seriesSubPref = seriesTrackPrefs?.subtitleLang,
                onTrackChosen = if (seriesKey != null) { audio, choice ->
                    seriesTrackPrefs = SeriesTrackPrefs(
                        audioLang = if (audio) choice else seriesTrackPrefs?.audioLang,
                        subtitleLang = if (!audio) choice else seriesTrackPrefs?.subtitleLang
                    )
                    Library.writes.execute {
                        Library.open(applicationContext).saveSeriesTracks(
                            seriesKey,
                            audioLang = if (audio) choice else null,
                            subtitleLang = if (!audio) choice else null
                        )
                    }
                } else null
            )
            compatibility = next
            updateCastButton()
            next.setDisplayMode(activeDisplayMode())
            next.open(playbackUri, if (isLiveStream) 0 else position, onOpenFailure = {
                if (compatibility === next) failed(retryXtream = false)
            }) eventListener@{ event ->
                if (compatibility !== next) return@eventListener
                when (event.type) {
                    Event.Playing -> {
                        reportReady("VLC")
                        val first = !ready
                        ready = true
                        picture.keepScreenOn = true
                        applySpeed()
                        mainHandler.removeCallbacks(reconnectRunnable)
                        mainHandler.removeCallbacks(resetReconnectCounter)
                        mainHandler.postDelayed(resetReconnectCounter, 4000L)
                        if (first && (!active || !playing)) {
                            picture.keepScreenOn = false
                            next.pause()
                        }
                        progress.visibility = View.GONE
                        trackButton.isEnabled = true
                        recordPlayback()
                        if (first) {
                            showInitialControls()
                        } else {
                            controls.playbackChanged()
                        }
                        scheduleProgressUpdates()
                        updateMediaSession()
                        updatePipParams()
                        if (first) mainHandler.post { if (compatibility === next) next.ensureCastDiscovery() }
                    }
                    Event.Paused, Event.Stopped -> {
                        mainHandler.removeCallbacks(resetReconnectCounter)
                        picture.keepScreenOn = false
                        saveCurrentProgress()
                        controls.playbackChanged()
                        updateMediaSession()
                        updatePipParams()
                    }
                    Event.SeekableChanged, Event.PausableChanged, Event.LengthChanged ->
                        controls.playbackChanged()
                    Event.Buffering -> {
                        if (ready) progress.message = tr("Mise en mémoire tampon…")
                        progress.visibility = if (event.buffering < 100) View.VISIBLE else View.GONE
                    }
                    Event.EndReached -> {
                        mainHandler.removeCallbacks(resetReconnectCounter)
                        picture.keepScreenOn = false
                        if (isLiveStream && active && attemptLiveReconnect()) return@eventListener
                        position = 0
                        saveProgressValue(next.duration, next.duration)
                        if (sleepDeadline == -1L) { finish(); return@eventListener }
                        if (advanceOnEnd()) return@eventListener
                        progress.visibility = View.GONE
                        if (!locked) controls.show(0)
                        updateMediaSession()
                        updatePipParams()
                    }
                    Event.EncounteredError -> {
                        mainHandler.removeCallbacks(resetReconnectCounter)
                        updatePipParams()
                        if (isLiveStream && active && attemptLiveReconnect()) return@eventListener
                        failed(retryXtream = true)
                    }
                }
            }
        } catch (_: Exception) { failed(retryXtream = false) }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (centerDown && event.action == KeyEvent.ACTION_DOWN && event.keyCode !in centerKeys) {
            centerDown = false
            mainHandler.removeCallbacks(centerHold)
        }
        if (isLiveStream && !locked && previousChannel in channelUrls.indices &&
            (event.keyCode == KeyEvent.KEYCODE_LAST_CHANNEL || event.keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) switchToChannel(previousChannel)
            return true
        }
        if (isBackKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) backDownHandled = true
                return true
            } else if (event.action == KeyEvent.ACTION_UP) {
                if (backDownHandled && !event.isCanceled) {
                    backDownHandled = false
                    handlePlayerBack()
                }
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_UP && centerDown && event.keyCode in centerKeys) {
            centerDown = false
            mainHandler.removeCallbacks(centerHold)
            if (!event.isCanceled && ready && !locked) performCinemaKey(Direction.CENTER)
            return true
        }
        if (ready && event.keyCode in mediaKeys) {
            val player: MediaController.MediaPlayerControl = compatibility ?: video
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY -> player.start()
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> if (player.canPause()) player.pause()
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> controls.skip(10_000)
                    KeyEvent.KEYCODE_MEDIA_REWIND -> controls.skip(-10_000)
                    KeyEvent.KEYCODE_MEDIA_NEXT -> if (hasNextEpisode()) playNextEpisode()
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> playPreviousEpisode()
                    else -> if (!player.isPlaying) player.start() else if (player.canPause()) player.pause()
                }
                controls.show()
            }
            return true
        }
        if (ready && !locked && event.action == KeyEvent.ACTION_DOWN) {
            exitUntil = 0L
            val tv = isTv()
            if (tv && !controls.isShowing() && upNextCard.hasFocus() && event.keyCode in dpadKeys &&
                event.keyCode != KeyEvent.KEYCODE_DPAD_DOWN) return super.dispatchKeyEvent(event)
            if (tv && !controls.isShowing()) {
                when (event.keyCode) {
                    in centerKeys -> {
                        if (event.repeatCount == 0) {
                            centerDown = true
                            mainHandler.postDelayed(centerHold, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (event.repeatCount == 0) performCinemaKey(if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) Direction.UP else Direction.DOWN)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (isLiveStream && channelUrls.size > 1) {
                            if (event.repeatCount == 0) performCinemaKey(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) Direction.LEFT else Direction.RIGHT)
                        } else controls.seekWithRemote(event)
                        return true
                    }
                }
            }
            if (tv && controls.isShowing() && event.keyCode in dpadKeys) {
                controls.resetHideTimer()
                // Down returns from the header or Up Next. Preserve their other keys,
                // but recover any D-pad input if no interactive overlay owns focus.
                val down = event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                val otherOverlayFocused = topOverlay.hasFocus() || upNextCard.hasFocus()
                if (controls.findFocus()?.isEnabled != true && (down || !otherOverlayFocused)) {
                    controls.focusPlay()
                    return true
                }
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (!controls.isShowing()) {
                        controls.show()
                        if (!tv) controls.focusPlay()
                        return true
                    }
                }
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                    if (channelUrls.size > 1) {
                        switchChannel(-1)
                        return true
                    }
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    if (channelUrls.size > 1) {
                        switchChannel(1)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (!controls.isShowing()) {
                        controls.show()
                        controls.focusPlay()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!tv && !controls.hasFocus()) {
                        controls.skip(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -10_000 else 10_000)
                        controls.show()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private companion object {
        const val ACTION_PIP_TOGGLE = "app.trame.player.PIP_TOGGLE"
        const val REQ_SUBTITLE = 42
        val centerKeys = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
        val dpadKeys = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER
        )
        val mediaKeys = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS
        )
    }

    private fun supportsPip(): Boolean =
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun isCurrentlyPlaying(): Boolean {
        if (!::video.isInitialized) return compatibility?.isPlaying == true
        return compatibility?.isPlaying ?: video.isPlaying
    }

    private fun currentVideoAspect(): Rational? {
        val raw = if (useVLC) compatibility?.displayAspectRatio
            else if (systemVideoWidth > 0 && systemVideoHeight > 0) systemVideoWidth.toFloat() / systemVideoHeight
            else null
        if (raw == null || !raw.isFinite() || raw <= 0f) return null
        val clamped = raw.coerceIn(0.42f, 2.38f)
        return Rational((clamped * 1000).toInt(), 1000)
    }

    private fun buildPipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        currentVideoAspect()?.let { builder.setAspectRatio(it) }
        val playingNow = isCurrentlyPlaying()
        val icon = Icon.createWithResource(this, if (playingNow) R.drawable.ic_pause else R.drawable.ic_play)
        val title = tr(if (playingNow) "Pause" else "Lecture")
        val pending = PendingIntent.getBroadcast(
            this, 0, Intent(ACTION_PIP_TOGGLE).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.setActions(listOf(RemoteAction(icon, title, title, pending)))
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setAutoEnterEnabled(ready && playingNow)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        if (!supportsPip()) return
        try {
            setPictureInPictureParams(buildPipParams())
        } catch (_: Exception) {}
    }

    override fun onStart() {
        super.onStart()
        PlaybackSessions.visible++
        if (!pipReceiverRegistered) {
            val filter = IntentFilter(ACTION_PIP_TOGGLE)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(pipReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(pipReceiver, filter)
            }
            pipReceiverRegistered = true
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && !isInPictureInPictureMode && supportsPip() && ready && isCurrentlyPlaying()) {
            @Suppress("DEPRECATION")
            enterPictureInPictureMode(buildPipParams())
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        touch?.cancel()
        framing = VideoFraming()
        if (isInPictureInPictureMode) {
            sidePanel?.dismiss()
            frames.clear()
            controls.hide()
            topOverlay.visibility = View.GONE
            progress.visibility = View.GONE
            unlockButton.visibility = View.GONE
        } else {
            screen.rootView.requestApplyInsets()
            if (locked) unlockButton.visibility = View.VISIBLE
            else if (ready && !fullscreen) controls.show()
        }
        applyDisplayMode()
        applyFraming()
    }

    override fun onResume() {
        super.onResume()
        if (active || isFinishing) return
        active = true
        if (needsOpen) {
            needsOpen = false
            if (!resumeLookupDone && !isLiveStream) {
                resumeLookupDone = true
                val key = progressKey()
                resumeReads.execute {
                    val saved = runCatching { Library.open(applicationContext).savedPosition(key) }.getOrDefault(0)
                    runOnUiThread {
                        if (!active || isFinishing) return@runOnUiThread
                        if (saved > 0 && position == 0) position = saved
                        open()
                    }
                }
            } else {
                resumeLookupDone = true
                open()
            }
        } else if (ready && playing) {
            compatibility?.start() ?: video.start()
            scheduleProgressUpdates()
        }
        updatePipParams()
    }
    override fun onPause() {
        mainHandler.removeCallbacks(centerHold)
        centerDown = false
        touch?.cancel()
        if (!isInMultiWindowMode && !isInPictureInPictureMode) pausePlayback()
        super.onPause()
    }
    private fun pausePlayback() {
        active = false
        mainHandler.removeCallbacks(progressTick)
        compatibility?.let { player ->
            if (ready) {
                playing = player.isPlaying
                saveCurrentProgress()
                if (playing) player.pause()
            }
            updateMediaSession()
            return
        }
        if (ready) {
            playing = video.isPlaying
            saveCurrentProgress()
        }
        video.pause()
        updateMediaSession()
    }
    private fun attemptLiveReconnect(): Boolean {
        if (!ready && liveReconnectAttempts == 0 && intent.getBooleanExtra("xtream", false)) {
            xtreamPlaybackFallback(playbackUri)?.let { trimmed ->
                liveReconnectAttempts = 1
                playbackUri = trimmed
                compatibility?.switchMedia(trimmed, 0, null, null) { failed(retryXtream = false) }
                return true
            }
        }
        if (liveReconnectAttempts >= 3) return false
        liveReconnectAttempts++
        val delayMs = when (liveReconnectAttempts) {
            1 -> 600L
            2 -> 1500L
            else -> 3000L
        }
        val msg = "${tr("Reconnexion au direct…")} ($liveReconnectAttempts/3)"
        progress.message = msg
        progress.visibility = View.VISIBLE
        showHud(msg)
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.postDelayed(reconnectRunnable, delayMs)
        return true
    }

    override fun onStop() {
        PlaybackSessions.visible--
        epgGeneration++
        epgToken?.cancel()
        epgToken = null
        guideUrl = null
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(resetReconnectCounter)
        if (pipReceiverRegistered) {
            unregisterReceiver(pipReceiver)
            pipReceiverRegistered = false
        }
        sidePanel?.dismiss()
        if (active) pausePlayback()
        errorDialog?.dismiss()
        errorDialog = null
        releasePlayer()
        needsOpen = true
        if (isTv()) TvWatchNext.syncAsync(applicationContext)
        super.onStop()
    }
    override fun onDestroy() {
        mainHandler.removeCallbacks(centerHold)
        sidePanel?.dismiss()
        frames.close()
        touch?.cancel()
        mainHandler.removeCallbacks(hideBanner)
        mainHandler.removeCallbacks(sleepAction)
        mainHandler.removeCallbacks(progressTick)
        mainHandler.removeCallbacks(hideHud)
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(resetReconnectCounter)
        epgGeneration++
        epgToken?.cancel()
        guideReads.shutdownNow()
        resumeReads.shutdownNow()
        if (::mediaSession.isInitialized) mediaSession.release()
        super.onDestroy()
    }
    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putBoolean("useVLC", useVLC)
        state.putBoolean("fullscreen", fullscreen)
        state.putString("displayMode", displayMode.name)
        state.putLong("sleepDeadline", sleepDeadline)
        state.putFloat("playbackSpeed", playbackSpeed)
        state.putStringArrayList("episodeUrls", episodeUrls)
        state.putStringArrayList("episodeTitles", episodeTitles)
        state.putLongArray("episodeSeasons", episodeSeasons)
        state.putIntArray("episodeNumbers", episodeNumbers)
        state.putInt("episodeIndex", episodeIndex)
        state.putStringArrayList("channelUrls", channelUrls)
        state.putStringArrayList("channelTitles", channelTitles)
        state.putInt("channelIndex", channelIndex)
        state.putInt("previousChannel", previousChannel)
        state.putBoolean("isLive", isLiveStream)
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
