package app.trame.player

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

internal class LoadingSignal(context: Context, message: String) : LinearLayout(context) {
    private val caption = context.label(message, 14f).apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }
    private val progressFill = View(context).apply {
        background = context.shape(coral, 3)
    }
    private val progressRest = View(context)
    private val progressTrack = context.row().apply {
        weightSum = 1000f
        background = context.shape(0x28FFFFFF, 3)
        clipToOutline = true
        visibility = View.GONE
        addView(progressFill, LayoutParams(0, -1, 0f))
        addView(progressRest, LayoutParams(0, -1, 1000f))
    }
    private val percentLabel: TextView = context.label("", 13.5f, coral, bold = true).apply {
        isSingleLine = true
        fontFeatureSettings = "tnum"
        visibility = View.GONE
    }
    private var captionWeighted = false

    var message: CharSequence
        get() = caption.text
        set(value) { caption.text = value }

    fun setProgress(fraction: Float?) {
        if (fraction == null) {
            progressTrack.visibility = View.GONE
            percentLabel.visibility = View.GONE
            if (captionWeighted) {
                captionWeighted = false
                caption.layoutParams = LayoutParams(-2, -2).apply { marginStart = context.dp(9) }
            }
            return
        }
        val clamped = fraction.coerceIn(0f, 1f)
        val pct = (clamped * 100f).roundToInt().coerceIn(0, 100)
        if (!captionWeighted) {
            captionWeighted = true
            caption.layoutParams = LayoutParams(0, -2, 1f).apply { marginStart = context.dp(9) }
        }
        val permille = if (pct == 0) 0f else (clamped * 1000f).coerceIn(25f, 1000f)
        (progressFill.layoutParams as LayoutParams).weight = permille
        (progressRest.layoutParams as LayoutParams).weight = 1000f - permille
        progressTrack.requestLayout()
        progressTrack.visibility = View.VISIBLE
        percentLabel.text = tr("{0} %", pct)
        percentLabel.visibility = View.VISIBLE
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        val bars = object : View(context) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = coral }
            override fun onDraw(canvas: Canvas) {
                val moving = ValueAnimator.areAnimatorsEnabled()
                val phase = if (moving) (SystemClock.uptimeMillis() % 2000) * PI / 1000 else 0.0
                val unit = width / 34f
                for (index in 0 until 9) {
                    val wave = ((1 + cos(index * 0.64 - phase)) / 2).toFloat()
                    val h = 4 * unit + (height - 4 * unit) * wave
                    val x = index * 4 * unit
                    canvas.drawRoundRect(x, (height - h) / 2, x + 2 * unit, (height + h) / 2, unit, unit, paint)
                }
                if (moving && isShown) postInvalidateDelayed(42)
            }
        }
        addView(bars, context.dp(34), context.dp(18))
        addView(caption, LayoutParams(-2, -2).apply { marginStart = context.dp(9) })
        val barWidth = context.dp(if (context.isTv()) 148 else 96)
        addView(progressTrack, LayoutParams(barWidth, context.dp(5)).apply { marginStart = context.dp(12) })
        addView(percentLabel, LayoutParams(-2, -2).apply { marginStart = context.dp(10) })
    }
}
