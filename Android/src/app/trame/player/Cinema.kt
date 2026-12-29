package app.trame.player

internal enum class CinemaKey { PLAY, INFO, EPISODES, GUIDE, CHANNELS, CONTROLS, PREVIOUS, NEXT, SCRUB, OPTIONS, FAVORITE }
internal enum class Direction { CENTER, UP, DOWN, LEFT, RIGHT }

internal fun cinemaKey(key: Direction, live: Boolean, series: Boolean, channels: Boolean, longPress: Boolean = false) =
    when (key) {
        Direction.CENTER -> when {
            longPress -> if (live) CinemaKey.FAVORITE else CinemaKey.OPTIONS
            live -> CinemaKey.INFO
            else -> CinemaKey.PLAY
        }
        Direction.UP -> when {
            live -> CinemaKey.GUIDE
            series -> CinemaKey.EPISODES
            else -> CinemaKey.OPTIONS
        }
        Direction.DOWN -> if (live && channels) CinemaKey.CHANNELS else CinemaKey.CONTROLS
        Direction.LEFT -> if (live && channels) CinemaKey.PREVIOUS else CinemaKey.SCRUB
        Direction.RIGHT -> if (live && channels) CinemaKey.NEXT else CinemaKey.SCRUB
    }

internal fun nextUnseen(current: Int, size: Int, watched: (Int) -> Boolean): Int? =
    if (current !in 0 until size) null else (current + 1 until size).firstOrNull { !watched(it) }

internal fun endTimeMs(now: Long, remainingMs: Int, speed: Float) =
    now + (remainingMs.coerceAtLeast(0) / speed.coerceIn(.25f, 4f)).toLong()
