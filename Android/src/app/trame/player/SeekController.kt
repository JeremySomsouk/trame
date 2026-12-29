package app.trame.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.StateListDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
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
    private val tv = context.isTv()
    private var player: MediaPlayerControl? = null
    private var dragging = false
    private var cancelled = false
    private var duration = 0
    private val remote = RemoteSeek()
    private val applySeek = Runnable {
        remote.take()?.let { player?.seekTo(it) }
    }
    private var displayedSecond = -1
    var preview: (Int) -> Unit = {}
    private val prefs = context.getSharedPreferences("trame", Context.MODE_PRIVATE)
    private val endLabel = context.label("", 13f, paper).apply {
        isSingleLine = true
        gravity = Gravity.CENTER
    }
    private val clock = android.text.format.DateFormat.getTimeFormat(context)
    private var lastMinute = -1L
    private val elapsed = context.label("0:00", if (tv) 16f else 13f, paper, bold = true).apply {
        isSingleLine = true
        fontFeatureSettings = "tnum"
    }
    private val total = context.label("", if (tv) 16f else 13f, paper).apply {
        isSingleLine = true
        fontFeatureSettings = "tnum"
    }
    private val timeline = context.row()
    private val transport = context.row()
    private val bar = SeekBar(context)
    private val play = context.iconButton(R.drawable.ic_play, tr("Lecture")) {
        player?.let { if (it.isPlaying) it.pause() else it.start() }
        show()
    }.apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        pad(if (tv) 15 else 12, if (tv) 15 else 12)
        imageTintList = ColorStateList.valueOf(ink)
        transportSurface(coral)
    }
    private val backMinute = jumpButton("−1 min", tr("Reculer d’une minute"), -60_000)
    private val back = jumpButton("−10 s", tr("Reculer de 10 secondes"), -10_000)
    private val ahead = jumpButton("+10 s", tr("Avancer de 10 secondes"), 10_000)
    private val aheadMinute = jumpButton("+1 min", tr("Avancer d’une minute"), 60_000)
    private val jumps = listOf(backMinute, back, ahead, aheadMinute)

    private fun jumpButton(label: String, description: String, delta: Int) =
        context.action(label) { skip(delta) }.apply {
            contentDescription = description
            textSize = if (tv) 18f else 13f
            pad(0, 0)
            transportSurface(if (tv) 0x18ffffff else 0x30ffffff)
        }

    private fun View.transportSurface(fill: Int) {
        val focused = intArrayOf(android.R.attr.state_focused)
        val normal = intArrayOf()
        val shapes = StateListDrawable().apply {
            addState(focused, context.shape(paper, 40))
            addState(normal, context.shape(fill, 40))
        }
        background = RippleDrawable(ColorStateList.valueOf(0x44000000), shapes, null)
        if (this is Button) setTextColor(ColorStateList(arrayOf(focused, normal), intArrayOf(ink, paper)))
        tvFocusRing(40, 1.07f)
    }

    private var currentSpeed = 1f
    private val speedButton = context.action("1×") { showSpeedMenu() }
    private val utilityScrollRow = context.row()
    private val utilityScroller = HorizontalScrollView(context).apply {
        if (tv) {
            isFocusable = false
            isFillViewport = true
        }
        isHorizontalScrollBarEnabled = false
        clipChildren = false
        clipToPadding = false
        setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
    }
    private val trailingSlot = FrameLayout(context)
    private var menuOpen = false
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val fade = Runnable {
        val focusBlocking = if (tv) (menuOpen || !hasWindowFocus()) else hasFocus()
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
            intArrayOf(0x00101113, 0xbf090b10.toInt(), 0xe5090b10.toInt(), 0xfa090b10.toInt())
        )
        isClickable = true
        if (tv) {
            isFocusable = false
            setPadding(context.dp(36), context.dp(34), context.dp(36), context.dp(20))
        } else {
            setPadding(context.dp(10), context.dp(22), context.dp(10), context.dp(10))
        }

        timeline.addView(elapsed)
        timeline.addView(bar, LayoutParams(0, context.dp(if (tv) 44 else 48), 1f))
        total.apply {
            if (!tv) {
                minimumHeight = context.dp(48)
                minimumWidth = context.dp(48)
                gravity = Gravity.CENTER
                setOnClickListener {
                    prefs.edit().putBoolean("remaining", !prefs.getBoolean("remaining", false)).apply()
                    playbackChanged()
                    resetHideTimer()
                }
            }
        }
        timeline.addView(total)
        if (tv) timeline.addView(endLabel, LayoutParams(-2, -2).apply { marginStart = context.dp(12) })
        else addView(endLabel, LayoutParams(-1, -2))
        addView(timeline)
        bar.progressTintList = ColorStateList.valueOf(coral)
        bar.progressBackgroundTintList = ColorStateList.valueOf(0x60ffffff)
        bar.thumbTintList = ColorStateList.valueOf(coral)

        transport.gravity = Gravity.CENTER
        transport.clipChildren = false
        transport.clipToPadding = false
        val size = context.dp(if (tv) 64 else 54)
        val gap = context.dp(if (tv) 8 else 2)
        for (button in listOf(backMinute, back, play, ahead, aheadMinute)) {
            val params = when {
                button === play -> LayoutParams(size, size)
                tv -> LayoutParams(context.dp(94), context.dp(50))
                else -> LayoutParams(0, context.dp(48), 1f)
            }
            params.setMargins(gap, 0, gap, 0)
            transport.addView(button, params)
        }
        addView(transport, LayoutParams(-1, -2).apply { topMargin = context.dp(4) })

        speedButton.contentDescription = tr("Vitesse de lecture")
        speedButton.tooltipText = speedButton.contentDescription
        if (tv) utilityScrollRow.gravity = Gravity.CENTER
        utilityScrollRow.clipChildren = false
        utilityScrollRow.clipToPadding = false
        val utilityBar = context.row().apply {
            clipChildren = false
            clipToPadding = false
        }
        utilityScroller.addView(utilityScrollRow)
        utilityBar.addView(utilityScroller, LayoutParams(0, -2, 1f))
        utilityBar.addView(trailingSlot, LayoutParams(-2, -2).apply { marginStart = context.dp(8) })
        addView(utilityBar, LayoutParams(-1, -2).apply { topMargin = context.dp(if (tv) 10 else 4) })
        bar.contentDescription = tr("Position de lecture")
        bar.max = 10000
        bar.keyProgressIncrement = 100
        bar.tvFocusRing(12, 1.0f)
        if (tv) {
            bar.setOnKeyListener { _, key, event ->
                when (key) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (event.action == KeyEvent.ACTION_DOWN) seekWithRemote(event)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) focusPlay()
                        true
                    }
                    else -> false
                }
            }
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(view: SeekBar) {
                cancelSeek()
                dragging = true
                removeCallbacks(fade)
            }
            override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val target = target()
                showPosition(target)
                if (dragging) preview(target)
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
        scheduleHide()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (tv && hasWindowFocus && isShowing()) {
            resetHideTimer()
        }
    }

    // Keep vertical movement predictable even when the last row scrolls.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (tv && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> when {
                    utilityScrollRow.hasFocus() && transport.isShown -> {
                        focusPlay()
                        return true
                    }
                    transport.hasFocus() && bar.isEnabled -> return bar.requestFocus()
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> when {
                    bar.hasFocus() -> {
                        focusPlay()
                        return true
                    }
                    transport.hasFocus() -> return utilityScrollRow.findFirstFocusable()?.requestFocus() == true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    fun focusPlay() {
        post {
            if (!isShowing()) return@post
            if (play.isEnabled && play.requestFocus()) return@post
            if (transport.findFirstFocusable()?.requestFocus() == true) return@post
            findFirstFocusable()?.requestFocus()
        }
    }

    fun seekWithRemote(event: KeyEvent) {
        if (!isShowing()) show(focusTimeline = true)
        if (!bar.isEnabled) return
        val step = remote.stepMs(event.eventTime, event.downTime, event.repeatCount > 0)
        if (step == 0) return
        skip(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -step else step)
    }

    fun cancelSeek() {
        removeCallbacks(applySeek)
        remote.take()
    }

    private fun attachTvPillScroll(pill: View) {
        if (!tv) return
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
        val options = actions + speedButton
        options.forEachIndexed { index, view ->
            if (view is Button) {
                view.textSize = if (tv) 15f else 13f
                view.minimumWidth = context.dp(48)
                view.surface(0x18ffffff, 12)
                view.tvFocusRing(12, 1.03f)
            }
            attachTvPillScroll(view)
            utilityScrollRow.addView(view, LayoutParams(-2, context.dp(48)).apply {
                if (index < options.lastIndex) marginEnd = context.dp(8)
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
        if (tv) {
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
        val position = remote.move(current.currentPosition, delta, length)
        if (tv) {
            preview(position)
            // Coalesce remote repeats so VLC only buffers the final destination.
            removeCallbacks(applySeek)
            postDelayed(applySeek, 220L)
        } else {
            applySeek.run()
        }
        showPosition(position)
        bar.progress = (position.toLong() * bar.max / length).toInt()
        scheduleHide()
    }

    fun bind(next: MediaPlayerControl?) {
        cancelSeek()
        hide()
        player = next
    }

    fun show(timeout: Int = if (tv) 5000 else 3500, focusTimeline: Boolean = false) {
        if (player == null) return
        val opening = !isShowing()
        visibility = View.VISIBLE
        if (opening && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            alpha = 0f
            translationY = context.dp(10).toFloat()
            animate().alpha(1f).translationY(0f).setDuration(150).start()
        }
        onShown(true)
        playbackChanged()
        if (opening && tv) {
            if (focusTimeline && bar.isEnabled) {
                post { if (isShowing() && !bar.requestFocus()) focusPlay() }
            } else focusPlay()
        }
        scheduleHide(timeout)
    }

    private fun scheduleHide(timeout: Int = if (tv) 5000 else 3500) {
        removeCallbacks(fade)
        if (timeout > 0 && !accessibility.isTouchExplorationEnabled) postDelayed(fade, timeout.toLong())
    }

    fun hide() {
        removeCallbacks(applySeek)
        applySeek.run()
        animate().cancel()
        alpha = 1f
        translationY = 0f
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
        if (tv) {
            // Live channels without a DVR window have no usable timeline or skip buttons.
            timeline.visibility = if (seekable) VISIBLE else GONE
            for (btn in jumps) {
                btn.visibility = timeline.visibility
                btn.alpha = if (btn.isEnabled) 1f else 0.38f
            }
            play.visibility = if (play.isEnabled || seekable) VISIBLE else GONE
            transport.visibility = if (play.visibility == VISIBLE) VISIBLE else GONE
            play.alpha = if (play.isEnabled) 1f else 0.38f
        }
        endLabel.visibility = if (seekable) VISIBLE else GONE
        if (!dragging && remote.pending == null) {
            val position = current.currentPosition.coerceAtLeast(0)
            showPosition(position)
            bar.progress = if (duration > 0) (position.toLong() * bar.max / duration).toInt() else 0
        }
        return playing
    }

    private fun showPosition(position: Int) {
        val remaining = (duration - position).coerceAtLeast(0)
        val value = when {
            duration <= 0 -> "—"
            prefs.getBoolean("remaining", false) -> "−" + time(remaining)
            else -> time(duration)
        }
        if (total.text != value) total.text = value
        val end = endTimeMs(System.currentTimeMillis(), remaining, currentSpeed)
        if (lastMinute != end / 60_000L) {
            lastMinute = end / 60_000L
            endLabel.text = tr("Fin à {0}", clock.format(java.util.Date(end)))
        }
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
