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

    check(DisplayMode.FIT.next() == DisplayMode.STRETCH)
    check(DisplayMode.STRETCH.next() == DisplayMode.CROP)
    check(DisplayMode.CROP.next() == DisplayMode.FIT)

    // 16:9 video in 20:9 landscape viewport
    check(VideoFraming.measure(1920, 1080, 2000, 900, DisplayMode.FIT) == (1600 to 900))
    check(VideoFraming.measure(1920, 1080, 2000, 900, DisplayMode.STRETCH) == (2000 to 900))
    check(VideoFraming.measure(1920, 1080, 2000, 900, DisplayMode.CROP) == (2000 to 1125))

    // 16:9 video in 9:20 portrait viewport
    check(VideoFraming.measure(1920, 1080, 1080, 2400, DisplayMode.FIT) == (1080 to 608))
    check(VideoFraming.measure(1920, 1080, 1080, 2400, DisplayMode.STRETCH) == (1080 to 2400))
    check(VideoFraming.measure(1920, 1080, 1080, 2400, DisplayMode.CROP) == (4267 to 2400))

    // 21:9 ultrawide video in 16:9 viewport
    check(VideoFraming.measure(2520, 1080, 1920, 1080, DisplayMode.FIT) == (1920 to 823))
    check(VideoFraming.measure(2520, 1080, 1920, 1080, DisplayMode.STRETCH) == (1920 to 1080))
    check(VideoFraming.measure(2520, 1080, 1920, 1080, DisplayMode.CROP) == (2520 to 1080))

    // Invalid dimensions fallback safely
    check(VideoFraming.measure(0, 1080, 1920, 1080, DisplayMode.FIT) == (1920 to 1080))
}
