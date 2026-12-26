package app.trame.player

fun main() {
    val lateSeekable = ResumeSeek(85_000)
    check(lateSeekable.takeIfReady(true, false, 0) == null)
    check(lateSeekable.takeIfReady(true, true, 250) == 85_000)
    check(lateSeekable.takeIfReady(true, true, 0) == null)

    val earlySeekable = ResumeSeek(85_000)
    check(earlySeekable.takeIfReady(false, true, 0) == null)
    check(earlySeekable.takeIfReady(true, true, 0) == 85_000)
    check(ResumeSeek(85_000).takeIfReady(true, true, 85_100) == null)
    check(ResumeSeek(0).takeIfReady(true, true, 0) == null)
}
