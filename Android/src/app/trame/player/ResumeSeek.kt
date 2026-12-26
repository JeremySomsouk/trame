package app.trame.player

/** VLC may announce seekability before or after playback starts. */
internal class ResumeSeek(private var targetMs: Int) {
    fun takeIfReady(started: Boolean, seekable: Boolean, currentMs: Int): Int? {
        if (targetMs <= 0 || !started || !seekable) return null
        val target = targetMs
        targetMs = 0
        // Avoid a second seek when VLC already honored :start-time.
        return target.takeIf { currentMs < it - 500 }
    }
}
