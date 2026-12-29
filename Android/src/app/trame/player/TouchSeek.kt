package app.trame.player

import kotlin.math.roundToLong

internal enum class TouchZone { LEFT, CENTER, RIGHT }

internal fun touchZone(fraction: Float) = when {
    fraction < 1f / 3 -> TouchZone.LEFT
    fraction > 2f / 3 -> TouchZone.RIGHT
    else -> TouchZone.CENTER
}

// Anchor a burst to one position, even when VLC hasn't reported the previous seek yet.
internal class TouchSeek {
    private var side: TouchZone? = null
    private var anchor = 0
    private var target = 0

    fun reset() { side = null }

    fun step(zone: TouchZone, current: Int, duration: Int): Pair<Int, Int> {
        require(zone != TouchZone.CENTER)
        if (side != zone) {
            side = zone
            anchor = current
            target = current
        }
        val step = if (zone == TouchZone.LEFT) -10_000L else 10_000L
        target = (target + step).coerceIn(0L, duration.toLong()).toInt()
        return target to target - anchor
    }

    // A full swipe scans at most two minutes, with finer control on short clips.
    fun scrub(start: Int, fraction: Float, duration: Int): Int {
        val delta = (fraction * minOf(duration, 120_000)).roundToLong()
        return (start + delta).coerceIn(0L, duration.toLong()).toInt()
    }
}
