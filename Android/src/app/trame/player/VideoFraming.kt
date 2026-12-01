package app.trame.player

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
    }
}
