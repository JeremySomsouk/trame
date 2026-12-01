package app.trame.player

import org.videolan.libvlc.MediaPlayer.ScaleType

internal enum class VideoFraming(val label: String, val vlcScale: ScaleType) {
    CROP("Zoomer et recadrer", ScaleType.SURFACE_FIT_SCREEN),
    FIT("Afficher l’image entière", ScaleType.SURFACE_BEST_FIT);

    companion object {
        // The retired STRETCH setting from 0.3.2 follows the full-screen default.
        fun restore(name: String?) = entries.find { it.name == name } ?: CROP
    }

    fun surfaceSize(width: Int, height: Int, videoWidth: Int, videoHeight: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || videoWidth <= 0 || videoHeight <= 0) {
            return width to height
        }
        val heightAtWidth = width.toLong() * videoHeight
        val widthAtHeight = height.toLong() * videoWidth
        val matchWidth = if (this == CROP) heightAtWidth >= widthAtHeight else heightAtWidth <= widthAtHeight
        return if (matchWidth) {
            width to ((heightAtWidth + videoWidth - 1) / videoWidth).toInt()
        } else {
            ((widthAtHeight + videoHeight - 1) / videoHeight).toInt() to height
        }
    }
}
