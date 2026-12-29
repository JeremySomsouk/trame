package app.trame.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.MediaController.MediaPlayerControl
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import java.util.Locale

internal class SeekController(
    context: Context,
    private val onSpeedChanged: (Float) -> Unit = {},
    private val onShown: (Boolean) -> Unit
) : LinearLayout(context) {
    private var player: MediaPlayerControl? = null
    private var dragging = false
    private var cancelled = false
    private var duration = 0
    private var displayedSecond = -1
    private var displayedDuration = -1
    private val elapsed = context.label("0:00", 14f).apply {
        isSingleLine = true
        fontFeatureSettings = "tnum"
    }
    private val total = context.label("", 14f, muted).apply {
        isSingleLine = true
        fontFeatureSettings = "tnum"
    }
    private val bar = SeekBar(context)
    private val play = context.iconButton(R.drawable.ic_play, tr("Lecture")) {
        player?.let { if (it.isPlaying) it.pause() else it.start() }
        show()
    }.apply {
        imageTintList = ColorStateList.valueOf(ink)
        coralGlowSurface(30)
        tvFocusRing(30, 1.08f, lightRing = true)
    }
    private val backMinute = context.action("−1m") { skip(-60_000) }
    private val back = context.iconButton(R.drawable.ic_replay_10, tr("Reculer de 10 secondes")) { skip(-10_000) }.apply {
        imageTintList = ColorStateList.valueOf(paper)
        glassSurface(23, 0x26ffffff)
    }
    private val ahead = context.iconButton(R.drawable.ic_forward_10, tr("Avancer de 10 secondes")) { skip(10_000) }.apply {
        imageTintList = ColorStateList.valueOf(paper)
        glassSurface(23, 0x26ffffff)
    }
    private val aheadMinute = context.action("+1m") { skip(60_000) }
    private var currentSpeed = 1f
    private val speedButton = context.action("1×") { showSpeedMenu() }
    private val utilityScrollRow = context.row()
    private val utilityScroller = HorizontalScrollView(context).apply {
        if (context.isTv()) isFocusable = false
        isHorizontalScrollBarEnabled = false
        clipChildren = false
        clipToPadding = false
        setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
    }
    private val trailingSlot = FrameLayout(context)
    private var menuOpen = false
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val fade = Runnable {
        val focusBlocking = if (context.isTv()) (menuOpen || !hasWindowFocus()) else hasFocus()
        if (!dragging && player?.isPlaying == true && !focusBlocking) hide()
    }
    private val tick = object : Runnable {
        override fun run() {
            if (visibility == View.VISIBLE && player != null) {
                if (refresh()) postDelayed(this, 500)
            }
        }
    }

    init {
        orientation = VERTICAL
        visibility = View.GONE
        clipChildren = false
        clipToPadding = false
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x00101113, 0xcc101113.toInt(), 0xf0101113.toInt())
        )
        isClickable = true
        if (context.isTv()) {
            isFocusable = false
            setPadding(context.dp(28), context.dp(18), context.dp(28), context.dp(22))
        } else {
            setPadding(context.dp(14), context.dp(16), context.dp(14), context.dp(12))
        }
        val transport = context.row().apply {
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }
        backMinute.contentDescription = tr("Reculer d’une minute")
        aheadMinute.contentDescription = tr("Avancer d’une minute")
        speedButton.contentDescription = tr("Vitesse de lecture")
        speedButton.tooltipText = tr("Vitesse de lecture")
        for (pill in listOf(backMinute, aheadMinute, speedButton)) {
            pill.textSize = 13f
            pill.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            pill.minHeight = context.dp(48)
            pill.minimumHeight = context.dp(48)
            pill.pad(if (pill === speedButton) 12 else 10, 0)
            pill.glassSurface(24, 0x2effffff)
        }
        val island = context.row().apply {
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            pad(8, 5)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xd824262e.toInt(), 0xd816181e.toInt())
            ).apply {
                cornerRadius = context.dp(35).toFloat()
                setStroke(context.dp(1), 0x34ffffff)
            }
            elevation = context.dp(6).toFloat()
        }
        island.addView(back, LayoutParams(context.dp(46), context.dp(46)))
        island.addView(play, LayoutParams(context.dp(60), context.dp(60)).apply {
            marginStart = context.dp(8)
            marginEnd = context.dp(8)
        })
        island.addView(ahead, LayoutParams(context.dp(46), context.dp(46)))
        transport.addView(backMinute, LayoutParams(-2, context.dp(48)).apply { marginEnd = context.dp(6) })
        transport.addView(island, LayoutParams(-2, -2))
        transport.addView(aheadMinute, LayoutParams(-2, context.dp(48)).apply { marginStart = context.dp(6) })
        addView(transport, LayoutParams(-1, -2).apply { bottomMargin = context.dp(6) })

        val timeline = context.row()
        timeline.addView(elapsed, LayoutParams(-2, -2).apply { marginEnd = context.dp(8) })
        timeline.addView(bar, LayoutParams(0, context.dp(40), 1f))
        timeline.addView(total, LayoutParams(-2, -2).apply { marginStart = context.dp(8) })
        addView(timeline)
        bar.progressTintList = ColorStateList.valueOf(coral)
        bar.thumbTintList = ColorStateList.valueOf(coral)

        utilityScrollRow.clipChildren = false
        utilityScrollRow.clipToPadding = false
        utilityScrollRow.addView(speedButton, LayoutParams(-2, context.dp(48)).apply { marginEnd = context.dp(8) })
        val utilityBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        utilityScroller.addView(utilityScrollRow)
        utilityBar.addView(utilityScroller, LayoutParams(0, -2, 1f))
        utilityBar.addView(trailingSlot, LayoutParams(-2, -2).apply { marginStart = context.dp(8) })
        addView(utilityBar, LayoutParams(-1, -2).apply { topMargin = context.dp(4) })
        bar.contentDescription = tr("Position de lecture")
        bar.max = 10000
        bar.keyProgressIncrement = 100
        bar.tvFocusRing(10, 1.0f)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(view: SeekBar) {
                dragging = true
                removeCallbacks(fade)
            }
            override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val target = target()
                showPosition(target)
                if (!dragging) player?.seekTo(target) // Keyboard and accessibility actions.
            }
            override fun onStopTrackingTouch(view: SeekBar) {
                dragging = false
                if (!cancelled && bar.isEnabled) player?.seekTo(target())
                if (cancelled) playbackChanged()
                scheduleHide()
            }
        })
    }

    fun isShowing(): Boolean = visibility == View.VISIBLE

    fun resetHideTimer() {
        scheduleHide(if (context.isTv()) 5000 else 3500)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (context.isTv() && hasWindowFocus && isShowing()) {
            resetHideTimer()
        }
    }

    fun focusPlay() {
        post {
            if (!isShowing()) return@post
            if (play.isEnabled && play.requestFocus()) return@post
            findFirstFocusable()?.requestFocus()
        }
    }

    fun skipBy(deltaMs: Int) {
        skip(deltaMs)
    }

    private fun attachTvPillScroll(pill: View) {
        if (!context.isTv()) return
        val prevFocus = pill.onFocusChangeListener
        pill.onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
            prevFocus?.onFocusChange(v, hasFocus)
            if (hasFocus) {
                utilityScroller.smoothScrollTo(
                    (v.left - (utilityScroller.width - v.width) / 2).coerceAtLeast(0), 0
                )
            }
        }
    }

    fun setBottomActions(actions: List<View>, trailing: View) {
        utilityScrollRow.removeAllViews()
        attachTvPillScroll(speedButton)
        utilityScrollRow.addView(speedButton, LayoutParams(-2, context.dp(48)).apply { marginEnd = context.dp(8) })
        actions.forEachIndexed { index, view ->
            attachTvPillScroll(view)
            utilityScrollRow.addView(view, LayoutParams(-2, context.dp(48)).apply {
                if (index < actions.lastIndex) marginEnd = context.dp(8)
            })
        }
        trailingSlot.removeAllViews()
        trailingSlot.addView(trailing, FrameLayout.LayoutParams(context.dp(48), context.dp(48)))
        trailingSlot.visibility = trailing.visibility
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
        return super.dispatchTouchEvent(event)
    }

    private fun showSpeedMenu() {
        removeCallbacks(fade)
        val rates = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        if (context.isTv()) {
            menuOpen = true
            var activeRow: View? = null
            val dialog = context.trameDialog(tr("Vitesse de lecture"), maxWidthDp = 360) { dlg ->
                val box = context.column().apply { pad(18, 14) }
                val listBox = context.column().apply {
                    background = GradientDrawable().apply {
                        setColor(0xFF111217.toInt())
                        cornerRadius = context.dp(16).toFloat()
                        setStroke(context.dp(1).coerceAtLeast(1), 0x1AFFFFFF)
                    }
                    clipToOutline = true
                }
                rates.forEachIndexed { idx, rate ->
                    if (idx > 0) {
                        listBox.addView(View(context).apply { setBackgroundColor(0x14FFFFFF) },
                            LayoutParams(-1, context.dp(1).coerceAtLeast(1)).apply { marginStart = context.dp(16) })
                    }
                    val active = rate == currentSpeed
                    val item = context.row().apply {
                        minimumHeight = context.dp(50)
                        pad(16, 12)
                        isClickable = true
                        background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, context.shape(paper, 0))
                        tvFocusRing(10, 1.01f)
                        setOnClickListener {
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            setSpeed(rate)
                            onSpeedChanged(rate)
                            dlg.dismiss()
                        }
                        addView(context.label(formatRate(rate), 15f, if (active) coral else paper, bold = active), weight())
                        if (active) {
                            addView(View(context).apply { background = context.shape(coral, 4) },
                                LayoutParams(context.dp(8), context.dp(8)))
                        }
                    }
                    if (active) activeRow = item
                    listBox.addView(item, LayoutParams(-1, -2))
                }
                box.addView(listBox)
                addView(ScrollView(context).apply { addView(box) })
            }
            dialog.setOnDismissListener {
                menuOpen = false
                resetHideTimer()
            }
            dialog.setOnShowListener {
                activeRow?.post { activeRow?.requestFocus() }
            }
            dialog.show()
            return
        }
        val menu = PopupMenu(context, speedButton)
        for (rate in rates) {
            val label = formatRate(rate)
            menu.menu.add(label).apply {
                isCheckable = true
                isChecked = rate == currentSpeed
                setOnMenuItemClickListener {
                    setSpeed(rate)
                    onSpeedChanged(rate)
                    scheduleHide()
                    true
                }
            }
        }
        menu.setOnDismissListener { scheduleHide() }
        menu.show()
    }

    fun setSpeed(rate: Float) {
        currentSpeed = rate
        speedButton.text = formatRate(rate)
    }

    private fun formatRate(rate: Float): String =
        if (rate == rate.toInt().toFloat()) "${rate.toInt()}×" else "${rate}×"

    private fun target() = (duration.toLong() * bar.progress / bar.max).toInt()

    fun skip(delta: Int) {
        val current = player ?: return
        val length = current.duration
        val canSkip = if (delta < 0) current.canSeekBackward() else current.canSeekForward()
        if (length <= 0 || !canSkip) return
        if (visibility != View.VISIBLE) show()
        val position = (current.currentPosition.toLong() + delta).coerceIn(0L, length.toLong()).toInt()
        current.seekTo(position)
        showPosition(position)
        bar.progress = (position.toLong() * bar.max / length).toInt()
        scheduleHide()
    }

    fun bind(next: MediaPlayerControl?) {
        hide()
        player = next
    }

    fun show(timeout: Int = if (context.isTv()) 5000 else 3500) {
        if (player == null) return
        val opening = !isShowing()
        visibility = View.VISIBLE
        onShown(true)
        playbackChanged()
        if (opening && context.isTv()) focusPlay()
        scheduleHide(timeout)
    }

    private fun scheduleHide(timeout: Int = if (context.isTv()) 5000 else 3500) {
        removeCallbacks(fade)
        if (timeout > 0 && !accessibility.isTouchExplorationEnabled) postDelayed(fade, timeout.toLong())
    }

    fun hide() {
        onShown(false)
        visibility = View.GONE
        dragging = false
        removeCallbacks(tick)
        removeCallbacks(fade)
    }

    fun playbackChanged() {
        removeCallbacks(tick)
        tick.run()
    }

    private fun refresh(): Boolean {
        val current = player ?: return false
        val playing = current.isPlaying
        val description = tr(if (playing) "Pause" else "Lecture")
        if (play.contentDescription != description) {
            play.contentDescription = description
            play.tooltipText = description
            play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        }
        play.isEnabled = !playing || current.canPause()
        duration = current.duration.coerceAtLeast(0)
        val seekable = duration > 0 && (current.canSeekForward() || current.canSeekBackward())
        bar.isEnabled = seekable
        ahead.isEnabled = seekable && current.canSeekForward()
        back.isEnabled = seekable && current.canSeekBackward()
        backMinute.isEnabled = back.isEnabled
        aheadMinute.isEnabled = ahead.isEnabled
        if (context.isTv()) {
            for (btn in listOf(play, back, ahead, backMinute, aheadMinute, bar)) {
                btn.alpha = if (btn.isEnabled) 1f else 0.38f
            }
        }
        if (duration != displayedDuration) {
            total.text = if (duration > 0) time(duration) else "—"
            displayedDuration = duration
        }
        if (!dragging) {
            val position = current.currentPosition.coerceAtLeast(0)
            showPosition(position)
            bar.progress = if (duration > 0) (position.toLong() * bar.max / duration).toInt() else 0
        }
        return playing
    }

    private fun showPosition(position: Int) {
        val second = position / 1000
        if (displayedSecond != second) {
            elapsed.text = time(position)
            displayedSecond = second
        }
    }

    private fun time(ms: Int): String {
        val sec = ms / 1000
        return if (sec >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
        else String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60)
    }
}
