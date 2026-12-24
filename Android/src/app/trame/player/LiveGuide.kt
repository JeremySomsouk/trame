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
