package app.trame.player

/** A remote may send many repeats before the decoder reports even the first seek. */
internal class RemoteSeek {
    private var lastStepAt = 0L
    var pending: Int? = null
        private set

    fun stepMs(now: Long, downTime: Long, repeat: Boolean): Int {
        if (repeat && now - lastStepAt < 180L) return 0
        lastStepAt = now
        return if (repeat && now - downTime >= 1500L) 60_000 else 10_000
    }

    fun move(current: Int, delta: Int, duration: Int): Int {
        val start = pending ?: current
        val target = (start.toLong() + delta).coerceIn(0L, duration.toLong()).toInt()
        pending = target
        return target
    }

    fun take(): Int? = pending.also { pending = null }
}
