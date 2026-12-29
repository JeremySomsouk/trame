package app.trame.player

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.MediaController.MediaPlayerControl
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

internal val touchSettings = listOf(
    "tapCenter" to "Double tap au centre", "tapSide" to "Double tap latéral",
    "holdSpeed" to "Appui long 2×", "swipeTime" to "Glissement horizontal",
    "swipeLight" to "Luminosité", "swipeVolume" to "Volume", "pinchZoom" to "Zoom"
)

internal class PlayerTouch(
    private val host: Activity,
    private val surface: View,
    private val pinch: ScaleGestureDetector,
    private val player: () -> MediaPlayerControl?,
    private val boost: (Boolean) -> Unit,
    private val preview: (Int) -> Unit,
    private val hud: TextView,
    private val feedback: (String) -> Unit,
    private val dismiss: () -> Unit
) : View.OnTouchListener {
    private enum class Mode { IDLE, TAP, PINCH, SPEED, LIGHT, VOLUME, SEEK }
    private var mode = Mode.IDLE
    private val prefs = host.getSharedPreferences("trame", Activity.MODE_PRIVATE)
    private fun enabled(key: String) = prefs.getBoolean(key, true)
    private var queuedTap: Int? = null
    private val commitTap = Runnable {
        val ms = queuedTap
        queuedTap = null
        if (ms != null) player()?.seekTo(ms)
    }
    private val audio = host.getSystemService(AudioManager::class.java)
    private val slop = ViewConfiguration.get(host).scaledTouchSlop
    private val timeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val seek = TouchSeek()
    private var x = 0f
    private var y = 0f
    private var brightness = 0f
    private var volume = 0
    private var start = 0
    private var target: Int? = null
    private var previous: TouchZone? = null
    private val single = Runnable { clearTaps(); surface.performClick() }
    private val expire = Runnable { clearTaps() }
    private val hold = Runnable {
        if (mode == Mode.TAP && player()?.isPlaying == true) {
            clearTaps()
            mode = Mode.SPEED
            boost(true)
            feedback("2×")
        }
    }

    val gauge = LevelGauge(host)
    private val hideGauge = Runnable { gauge.visibility = View.GONE }

    private fun clearTaps() {
        surface.removeCallbacks(single)
        surface.removeCallbacks(expire)
        previous = null
        seek.reset()
    }

    fun cancel() {
        surface.removeCallbacks(hold)
        surface.removeCallbacks(commitTap)
        queuedTap = null
        clearTaps()
        if (mode == Mode.SPEED) boost(false)
        if (mode == Mode.SPEED || mode == Mode.SEEK) dismiss()
        mode = Mode.IDLE
        target = null
        surface.removeCallbacks(hideGauge)
        hideGauge.run()
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        if (enabled("pinchZoom")) pinch.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x = event.x
                y = event.y
                mode = Mode.TAP
                if (previous != touchZone(x / v.width)) clearTaps()
                surface.removeCallbacks(single)
                surface.removeCallbacks(expire)
                if (enabled("holdSpeed")) surface.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancel()
                mode = Mode.PINCH
            }
            MotionEvent.ACTION_CANCEL -> cancel()
            MotionEvent.ACTION_MOVE -> drag(event.x - x, event.y - y)
            MotionEvent.ACTION_UP -> {
                surface.removeCallbacks(hold)
                when (mode) {
                    Mode.TAP -> tap(touchZone(x / v.width))
                    Mode.SPEED -> { boost(false); dismiss() }
                    Mode.SEEK -> {
                        target?.let { player()?.seekTo(it) }
                        target = null
                        dismiss()
                    }
                    Mode.VOLUME, Mode.LIGHT -> surface.postDelayed(hideGauge, 800)
                    else -> Unit
                }
                mode = Mode.IDLE
            }
        }
        return true
    }

    private fun tap(zone: TouchZone) {
        val media = player()
        if (media == null) {
            clearTaps()
            surface.performClick()
            return
        }
        if (!enabled(if (zone == TouchZone.CENTER) "tapCenter" else "tapSide")) {
            surface.performClick()
            return
        }
        if (previous == null) {
            previous = zone
            surface.postDelayed(single, timeout)
            return
        }
        if (zone == TouchZone.CENTER) {
            clearTaps()
            if (!media.isPlaying) {
                media.start()
                flash(tr("Lecture"))
            } else if (media.canPause()) {
                media.pause()
                flash(tr("Pause"))
            }
            return
        }
        val duration = media.duration
        if (duration <= 0 || !canSeek(media, zone == TouchZone.RIGHT)) {
            clearTaps()
            return
        }
        val (position, delta) = seek.step(zone, media.currentPosition, duration)
        surface.removeCallbacks(commitTap)
        queuedTap = position
        surface.postDelayed(commitTap, 240)
        flash(signed(delta))
        surface.postDelayed(expire, 500)
    }

    private fun flash(text: String) {
        feedback(text)
        hud.scaleX = 0.84f
        hud.scaleY = 0.84f
        hud.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(150).start()
        dismiss()
    }

    private fun canSeek(media: MediaPlayerControl, forward: Boolean) =
        if (forward) media.canSeekForward() else media.canSeekBackward()

    private fun drag(dx: Float, dy: Float) {
        if (mode != Mode.TAP && mode != Mode.SEEK && mode != Mode.LIGHT && mode != Mode.VOLUME) return
        val media = player() ?: return
        if (mode == Mode.TAP) {
            if (maxOf(abs(dx), abs(dy)) <= slop) return
            surface.removeCallbacks(hold)
            clearTaps()
            if (abs(dx) > abs(dy)) {
                if (!enabled("swipeTime")) { mode = Mode.IDLE; return }
                mode = Mode.SEEK
                start = media.currentPosition
            } else if (x < surface.width / 2f) {
                if (!enabled("swipeLight")) { mode = Mode.IDLE; return }
                mode = Mode.LIGHT
                brightness = host.window.attributes.screenBrightness.takeIf { it >= 0f }
                    ?: (Settings.System.getInt(host.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
            } else {
                if (!enabled("swipeVolume")) { mode = Mode.IDLE; return }
                mode = Mode.VOLUME
                volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            }
        }
        val change = -dy / (surface.height * 0.65f)
        when (mode) {
            Mode.SEEK -> {
                val duration = media.duration
                if (duration <= 0 || !canSeek(media, dx > 0)) {
                    target = null
                    return
                }
                val next = seek.scrub(start, dx / surface.width, duration)
                target = next
                preview(next)
                feedback("${clock(next)}   ${signed(next - start)}")
            }
            Mode.LIGHT -> {
                val level = (brightness + change).coerceIn(0.05f, 1f)
                host.window.attributes = host.window.attributes.apply { screenBrightness = level }
                levelChanged(level)
            }
            Mode.VOLUME -> {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val next = (volume + (change * max).roundToInt()).coerceIn(0, max)
                if (next != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                }
                levelChanged(audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max)
            }
            else -> Unit
        }
    }

    private fun levelChanged(value: Float) {
        surface.removeCallbacks(hideGauge)
        gauge.show(value, mode == Mode.LIGHT)
    }

    private fun signed(ms: Int) = (if (ms < 0) "−" else "+") + (abs(ms) / 1000) + " s"
    private fun clock(ms: Int): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
            else "%d:%02d".format(s / 60, s % 60)
    }
}

internal class LevelGauge(host: Activity) : View(host) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private var level = 0f
    private var label = ""

    init {
        visibility = GONE
        background = host.shape(0xe5101113.toInt(), 22)
        elevation = host.dp(12).toFloat()
        layoutParams = FrameLayout.LayoutParams(host.dp(108), host.dp(184), Gravity.CENTER_VERTICAL)
    }

    fun show(value: Float, light: Boolean) {
        val lp = layoutParams as FrameLayout.LayoutParams
        val side = Gravity.CENTER_VERTICAL or (if (light) Gravity.LEFT else Gravity.RIGHT)
        if (lp.gravity != side) {
            lp.gravity = side
            lp.setMargins(context.dp(20), 0, context.dp(20), 0)
            layoutParams = lp
        }
        level = value
        label = tr(if (light) "Luminosité" else "Volume")
        contentDescription = "$label ${(level * 100).roundToInt()} %"
        visibility = VISIBLE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val unit = height / 184f
        paint.color = paper
        paint.textSize = 13 * unit
        paint.textSize *= minOf(1f, (width - 12 * unit) / paint.measureText(label))
        canvas.drawText(label, cx, 24 * unit, paint)
        paint.textSize = 17 * unit
        canvas.drawText("${(level * 100).roundToInt()} %", cx, 166 * unit, paint)
        val r = 6 * unit
        paint.color = 0x40ffffff
        canvas.drawRoundRect(cx - r, 38 * unit, cx + r, 142 * unit, r, r, paint)
        paint.color = coral
        canvas.drawRoundRect(cx - r, (142 - 104 * level) * unit, cx + r, 142 * unit, r, r, paint)
    }
}
