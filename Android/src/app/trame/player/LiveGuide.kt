package app.trame.player

import java.util.Locale

private val spacing = Regex("""[\s\p{Z}]+""")

internal fun guideName(name: String) = name.trim().lowercase(Locale.ROOT).replace(spacing, " ")

// A shared alias cannot safely select either regional feed.
internal class GuideNames {
    private val aliases = mutableMapOf<String, String?>()

    fun add(id: String, name: String) {
        val key = guideName(name)
        if (key.isEmpty() || id.isEmpty()) return
        if (key !in aliases) aliases[key] = id
        else if (aliases[key] != id) aliases[key] = null
    }

    fun forEachAlias(emit: (String, String?) -> Unit) {
        aliases.forEach(emit)
    }
}

internal fun List<EpgProgram>.nowNext(time: Long = System.currentTimeMillis()): EpgNowNext? {
    val schedule = asSequence().filter { it.endMs > time }.take(48).toList()
    if (schedule.isEmpty()) return null
    return EpgNowNext(schedule.firstOrNull { it.startMs <= time },
        schedule.firstOrNull { it.startMs > time }, schedule)
}

internal const val GUIDE_SLOT = 30 * 60 * 1000L

/** Show a programme once if it spans both half-hour columns. */
internal fun List<EpgProgram>.guideSlots(start: Long): Pair<String, String> {
    fun titles(at: Long) = filter { it.startMs < at + GUIDE_SLOT && it.endMs > at }
    val first = titles(start)
    val second = titles(start + GUIDE_SLOT)
    fun summary(items: List<EpgProgram>) = items.joinToString(" · ") { it.title }.ifEmpty { "—" }
    return summary(first) to if (first.isNotEmpty() && first == second) "→" else summary(second)
}
