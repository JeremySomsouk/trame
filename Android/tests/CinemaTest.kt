package app.trame.player

fun main() {
    check(cinemaKey(Direction.CENTER, false, false, false) == CinemaKey.PLAY)
    check(cinemaKey(Direction.CENTER, false, true, false, true) == CinemaKey.OPTIONS)
    check(cinemaKey(Direction.CENTER, true, false, true, true) == CinemaKey.FAVORITE)
    check(cinemaKey(Direction.CENTER, true, false, true) == CinemaKey.INFO)
    check(cinemaKey(Direction.UP, false, true, false) == CinemaKey.EPISODES)
    check(cinemaKey(Direction.UP, true, false, true) == CinemaKey.GUIDE)
    check(cinemaKey(Direction.DOWN, true, false, true) == CinemaKey.CHANNELS)
    check(cinemaKey(Direction.DOWN, true, false, false) == CinemaKey.CONTROLS)
    check(cinemaKey(Direction.LEFT, true, false, true) == CinemaKey.PREVIOUS)
    check(cinemaKey(Direction.RIGHT, true, false, true) == CinemaKey.NEXT)
    check(cinemaKey(Direction.LEFT, false, true, false) == CinemaKey.SCRUB)
    check(nextUnseen(-1, 4) { false } == null)
    check(nextUnseen(1, 5) { it == 2 } == 3)
    check(nextUnseen(0, 3) { true } == null)
    check(nextUnseen(2, 3) { false } == null)
    check(endTimeMs(1_000L, 120_000, 1.5f) == 81_000L)
    check(endTimeMs(1_000L, -10, 1f) == 1_000L)
}
