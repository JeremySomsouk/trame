package app.trame.player

fun main() {
    val remote = RemoteSeek()
    check(remote.stepMs(1000, 1000, false) == 10_000)
    check(remote.stepMs(1050, 1000, true) == 0)
    check(remote.stepMs(1180, 1000, true) == 10_000)
    check(remote.stepMs(2500, 1000, true) == 60_000)
    check(remote.stepMs(2510, 2510, false) == 10_000)

    // The decoder still reports 30 seconds while the viewer taps Right, Right, Left.
    check(remote.move(30_000, 10_000, 90_000) == 40_000)
    check(remote.move(30_000, 10_000, 90_000) == 50_000)
    check(remote.move(30_000, -10_000, 90_000) == 40_000)
    check(remote.take() == 40_000)
    check(remote.take() == null)
    check(remote.move(5_000, -60_000, 90_000) == 0)
    check(remote.move(5_000, 60_000, 45_000) == 45_000)
    remote.take()
    check(remote.move(Int.MAX_VALUE - 5, 10_000, Int.MAX_VALUE) == Int.MAX_VALUE)
}
