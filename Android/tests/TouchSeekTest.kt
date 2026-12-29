package app.trame.player

fun main() {
    check(touchZone(0.25f) == TouchZone.LEFT)
    check(touchZone(0.5f) == TouchZone.CENTER)
    check(touchZone(0.75f) == TouchZone.RIGHT)
    val seek = TouchSeek()
    // Stale decoder position on the second tap, then a late update on the third.
    check(seek.step(TouchZone.RIGHT, 30_000, 90_000) == (40_000 to 10_000))
    check(seek.step(TouchZone.RIGHT, 30_000, 90_000) == (50_000 to 20_000))
    check(seek.step(TouchZone.RIGHT, 40_000, 90_000) == (60_000 to 30_000))
    check(seek.step(TouchZone.LEFT, 15_000, 90_000) == (5_000 to -10_000))
    check(seek.step(TouchZone.LEFT, 15_000, 90_000) == (0 to -15_000))
    seek.reset()
    check(seek.step(TouchZone.LEFT, 45_000, 90_000) == (35_000 to -10_000))
    check(seek.step(TouchZone.RIGHT, 89_000, 90_000) == (90_000 to 1_000))
    check(seek.scrub(100_000, 0.5f, 600_000) == 160_000)
    check(seek.scrub(100_000, -0.5f, 600_000) == 40_000)
    check(seek.scrub(5_000, 0.25f, 20_000) == 10_000)
    check(seek.scrub(1_000, -1f, 20_000) == 0)
    check(seek.scrub(17_000, 1f, 20_000) == 20_000)
    check(seek.scrub(Int.MAX_VALUE - 1, 1f, Int.MAX_VALUE) == Int.MAX_VALUE)
}
