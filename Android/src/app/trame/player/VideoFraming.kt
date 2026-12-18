package app.trame.player

import kotlin.math.roundToInt

internal enum class DisplayMode {
    FIT,
    STRETCH,
    CROP;

    fun next(): DisplayMode = when (this) {
        FIT -> CROP
        CROP -> STRETCH
        STRETCH -> FIT
    }
}

// Offsets are fractions of the viewport, so a resize also resizes the translation.
internal data class VideoFraming(val scale: Float = 1f, val offsetX: Float = 0f, val offsetY: Float = 0f) {
    fun pinch(factor: Float, focusX: Float, focusY: Float): VideoFraming {
        if (!factor.isFinite() || factor <= 0f) return this
        val next = (scale * factor).coerceIn(1f, maxOf(4f, scale))
        if (next == 1f) return VideoFraming()
        val change = next / scale
        fun anchored(offset: Float, focus: Float) = (focus + (offset - focus) * change).coerceIn(1f - next, 0f)
        return VideoFraming(next, anchored(offsetX, focusX), anchored(offsetY, focusY))
    }

    companion object {
        fun fill(videoAspect: Float, screenAspect: Float): VideoFraming {
            if (videoAspect <= 0f || screenAspect <= 0f) return VideoFraming()
            val scale = maxOf(videoAspect / screenAspect, screenAspect / videoAspect)
            val offset = (1f - scale) / 2f
            return VideoFraming(scale, offset, offset)
        }

        fun measure(
            videoWidth: Int,
            videoHeight: Int,
            viewportWidth: Int,
            viewportHeight: Int,
            mode: DisplayMode
        ): Pair<Int, Int> {
            if (videoWidth <= 0 || videoHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0) {
                return viewportWidth to viewportHeight
            }
            if (mode == DisplayMode.STRETCH) return viewportWidth to viewportHeight
            val videoAspect = videoWidth.toFloat() / videoHeight
            val screenAspect = viewportWidth.toFloat() / viewportHeight
            val fitWidth = (mode == DisplayMode.FIT && videoAspect > screenAspect) ||
                (mode == DisplayMode.CROP && videoAspect <= screenAspect)
            return if (fitWidth) {
                viewportWidth to (viewportWidth / videoAspect).roundToInt().coerceAtLeast(1)
            } else {
                (viewportHeight * videoAspect).roundToInt().coerceAtLeast(1) to viewportHeight
            }
        }
    }
}
