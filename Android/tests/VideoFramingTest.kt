package app.trame.player

import kotlin.math.abs
import org.videolan.libvlc.MediaPlayer.ScaleType

fun main() {
    for (saved in listOf(null, "STRETCH", "CROP", "unknown")) {
        check(VideoFraming.restore(saved) == VideoFraming.CROP)
    }
    check(VideoFraming.restore("FIT") == VideoFraming.FIT)
    check(VideoFraming.CROP.vlcScale == ScaleType.SURFACE_FIT_SCREEN)
    check(VideoFraming.FIT.vlcScale == ScaleType.SURFACE_BEST_FIT)

    val screens = listOf(2400 to 1080, 1920 to 1080, 1200 to 1600, 1080 to 1080)
    val videos = listOf(1920 to 1080, 2520 to 1080, 640 to 480, 1080 to 1920)
    for ((width, height) in screens) {
        for ((videoWidth, videoHeight) in videos) {
            for (mode in VideoFraming.entries) {
                val (w, h) = mode.surfaceSize(width, height, videoWidth, videoHeight)
                check(w == width || h == height)
                if (mode == VideoFraming.CROP) check(w >= width && h >= height)
                else check(w <= width && h <= height)
                // Rounding the scaled edge to a whole pixel is the only allowed ratio error.
                check(abs(w.toLong() * videoHeight - h.toLong() * videoWidth) < maxOf(videoWidth, videoHeight))
            }
        }
    }
    check(VideoFraming.CROP.surfaceSize(2400, 1080, 1920, 1080) == 2400 to 1350)
}
