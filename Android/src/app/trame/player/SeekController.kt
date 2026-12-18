package app.trame.player

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import android.widget.MediaController.MediaPlayerControl
import android.widget.PopupMenu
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
    private val elapsed = context.label("0:00", 14f)
    private val total = context.label("", 14f, muted)
    private val bar = SeekBar(context)
    private val play = context.iconButton(R.drawable.ic_play, tr("Lecture")) {
        player?.let { if (it.isPlaying) it.pause() else it.start() }
        show()
    }
    private val backMinute = context.action("−1 min") { skip(-60_000) }
    private val back = context.iconButton(R.drawable.ic_replay_10, tr("Reculer de 10 secondes")) { skip(-10_000) }.apply {
        imageTintList = ColorStateList.valueOf(paper)
        surface(0, 24)
    }
    private val ahead = context.iconButton(R.drawable.ic_forward_10, tr("Avancer de 10 secondes")) { skip(10_000) }.apply {
        imageTintList = ColorStateList.valueOf(paper)
        surface(0, 24)
    }
    private val aheadMinute = context.action("+1 min") { skip(60_000) }
    private var currentSpeed = 1f
    private val speedButton = context.action("1×") { showSpeedMenu() }
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private val fade = Runnable { if (!dragging && player?.isPlaying == true && !hasFocus()) hide() }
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
        setBackgroundColor(0xeb17181a.toInt())
        isClickable = true
        pad(12, 0)
        val timeline = context.row()
        timeline.addView(elapsed)
        timeline.addView(bar, LayoutParams(0, context.dp(48), 1f))
        timeline.addView(total)
        addView(timeline)
        val transport = context.row().apply { gravity = Gravity.CENTER }
        backMinute.contentDescription = tr("Reculer d’une minute")
        aheadMinute.contentDescription = tr("Avancer d’une minute")
        speedButton.contentDescription = tr("Vitesse de lecture")
        speedButton.tooltipText = tr("Vitesse de lecture")
        for (button in listOf(backMinute, back, play, ahead, aheadMinute, speedButton)) transport.addView(button)
        addView(transport)
        bar.contentDescription = tr("Position de lecture")
        bar.max = 10000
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

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
        return super.dispatchTouchEvent(event)
    }

    private fun showSpeedMenu() {
        removeCallbacks(fade)
        val rates = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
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

    fun show(timeout: Int = 3500) {
        if (player == null) return
        visibility = View.VISIBLE
        onShown(true)
        playbackChanged()
        scheduleHide(timeout)
    }

    private fun scheduleHide(timeout: Int = 3500) {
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
