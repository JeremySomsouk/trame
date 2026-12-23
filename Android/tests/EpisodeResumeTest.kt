package app.trame.player

fun main() {
    check(resumeEpisodeIndex(0, -1) { false } == -1)
    check(resumeEpisodeIndex(4, 1) { it == 0 } == 1)
    check(resumeEpisodeIndex(4, 1) { it < 3 } == 3)
    check(resumeEpisodeIndex(4, 3) { it != 1 } == 1)
    check(resumeEpisodeIndex(4, 3) { true } == -1)
}
