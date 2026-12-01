package app.trame.player

import kotlin.math.abs

fun main() {
    val fit = VideoFraming()
    check(fit.scale == 1f && fit.offsetX == 0f && fit.offsetY == 0f)
    val zoom = fit.pinch(2f, 0.75f, 0.25f)
    check(zoom == VideoFraming(2f, -0.75f, -0.25f))
    check(zoom.pinch(0.5f, 0.1f, 0.9f) == fit)
    check(zoom.pinch(5f, 0.5f, 0.5f).scale == 4f)
    check(fit.pinch(0.5f, 0f, 1f) == fit)
    check(zoom.pinch(Float.NaN, 0.5f, 0.5f) == zoom)
    for (screen in listOf(20f / 9, 16f / 9, 1f, 9f / 16)) {
        for (video in listOf(21f / 9, 16f / 9, 4f / 3, 9f / 16)) {
            val fill = VideoFraming.fill(video, screen)
            check(abs(fill.scale - maxOf(screen / video, video / screen)) < 0.0001f)
            check(fill.pinch(0.1f, 0.8f, 0.3f) == fit)
            check(fill.offsetX == fill.offsetY)
        }
    }
}
