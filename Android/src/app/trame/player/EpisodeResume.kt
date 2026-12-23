package app.trame.player

/** Prefer unfinished playback, then the next unseen episode, wrapping to fill gaps. */
internal fun resumeEpisodeIndex(size: Int, latest: Int, watched: (Int) -> Boolean): Int {
    if (latest !in 0 until size) return -1
    return (latest until size).firstOrNull { !watched(it) }
        ?: (0 until latest).firstOrNull { !watched(it) }
        ?: -1
}
