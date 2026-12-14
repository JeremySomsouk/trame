package app.trame.player

import java.text.Normalizer
import java.util.Locale

internal data class QuickFilter(
    val path: String,
    val rawLabel: String,
    val count: Int = 0,
    val active: Boolean = false,
    val clearsTo: String? = null
)

internal object SearchEngine {
    private val marks = Regex("\\p{M}+")
    private val nonWord = Regex("[^\\p{L}\\p{N}+]+")
    private val spaces = Regex("\\s+")
    private val hiddenRoots = setOf("Genres", "Années", "Éditions annoncées", "Distribution", "Réalisation", "Pays")
    private val editionOrder = listOf("4K", "HDR", "VOSTFR", "Dolby Audio", "HEVC")

    fun fold(text: String): String {
        if (text.isEmpty()) return ""
        val expanded = text
            .replace("œ", "oe").replace("Œ", "oe")
            .replace("æ", "ae").replace("Æ", "ae")
            .replace("ß", "ss")
        val normalized = Normalizer.normalize(expanded, Normalizer.Form.NFD).replace(marks, "")
        return normalized.lowercase(Locale.ROOT).replace(nonWord, " ").trim().replace(spaces, " ")
    }

    fun tokens(query: String, maxTokens: Int = 10): List<String> {
        val folded = fold(query)
        if (folded.isEmpty()) return emptyList()
        return folded.split(' ').filter { it.isNotEmpty() }.distinct().take(maxTokens)
    }

    fun ftsQuery(query: String, aliases: Map<String, List<String>> = emptyMap()): String? {
        val terms = tokens(query)
        if (terms.isEmpty()) return null
        return terms.joinToString(" AND ") { term ->
            val safe = term.replace("\"", "")
            val variants = (listOf(safe) + aliases[safe].orEmpty().map { fold(it).replace("\"", "") })
                .flatMap { it.split(' ') }
                .filter { it.isNotEmpty() }
                .distinct()
            if (variants.size == 1) "\"${variants[0]}\"*"
            else "(" + variants.joinToString(" OR ") { "\"$it\"*" } + ")"
        }
    }

    fun matchesAll(terms: List<String>, vararg fields: String): Boolean {
        if (terms.isEmpty()) return true
        val combined = fields.joinToString(" ") { fold(it) }
        return terms.all { combined.contains(it) }
    }

    fun discoverFilters(
        groupCounts: Map<String, Int>,
        currentGroup: String,
        limit: Int = 10
    ): List<QuickFilter> {
        if (groupCounts.isEmpty() && currentGroup.isEmpty()) return emptyList()

        // Aggregate roll-up counts for every ancestor node in the hierarchy.
        val rolledUp = linkedMapOf<String, Int>()
        val children = linkedMapOf<String, MutableSet<String>>()
        for ((rawPath, count) in groupCounts) {
            if (rawPath.isBlank() || count <= 0) continue
            val parts = rawPath.split(" › ").filter { it.isNotBlank() }
            var parent = ""
            for (part in parts) {
                val node = if (parent.isEmpty()) part else "$parent › $part"
                children.getOrPut(parent) { linkedSetOf() }.add(node)
                rolledUp[node] = (rolledUp[node] ?: 0) + count
                parent = node
            }
        }

        if (currentGroup.isNotEmpty()) {
            val result = mutableListOf<QuickFilter>()
            val parts = currentGroup.split(" › ").filter { it.isNotBlank() }
            var ancestor = ""
            for ((index, part) in parts.withIndex()) {
                val previous = ancestor
                val node = if (ancestor.isEmpty()) part else "$ancestor › $part"
                val isLast = index == parts.lastIndex
                result.add(
                    QuickFilter(
                        path = node,
                        rawLabel = part,
                        count = rolledUp[node] ?: 0,
                        active = true,
                        clearsTo = if (isLast) previous else node
                    )
                )
                ancestor = node
            }
            val subNodes = children[currentGroup].orEmpty()
                .sortedWith(compareByDescending<String> { rolledUp[it] ?: 0 }.thenBy { it })
                .take(limit)
            for (child in subNodes) {
                result.add(
                    QuickFilter(
                        path = child,
                        rawLabel = child.substringAfterLast(" › "),
                        count = rolledUp[child] ?: 0
                    )
                )
            }
            return result
        }

        val picked = mutableListOf<QuickFilter>()
        val seenPaths = hashSetOf<String>()
        val seenLabels = hashSetOf<String>()

        fun tryAdd(path: String, maxTotal: Int = limit): Boolean {
            if (picked.size >= maxTotal) return false
            val count = rolledUp[path] ?: return false
            if (count <= 0 || !seenPaths.add(path)) return false
            val label = path.substringAfterLast(" › ")
            if (!seenLabels.add(fold(label))) return false
            picked.add(QuickFilter(path = path, rawLabel = label, count = count))
            return true
        }

        // 1. High-signal advertised formats (4K, HDR, VOSTFR, Dolby Audio, HEVC).
        for (edition in editionOrder) {
            tryAdd("Éditions annoncées › $edition", maxTotal = 3.coerceAtMost(limit))
        }

        // 2. Top genres & editorial themes.
        val genreCandidates = children["Genres"].orEmpty() +
            children[""].orEmpty().filter { it in setOf("Sport", "Documentaires", "Jeunesse et animation", "Plateformes") }
        for (genre in genreCandidates.sortedByDescending { rolledUp[it] ?: 0 }) {
            if (picked.size >= (limit * 6 / 10).coerceAtLeast(4)) break
            tryAdd(genre)
        }

        // 3. Top recent decade if available.
        val decades = children["Années"].orEmpty().sortedByDescending { it }
        if (decades.isNotEmpty()) {
            tryAdd(decades.first())
        }

        // 4. Top countries or root groups to fill remaining slots.
        val roots = (children["Pays"].orEmpty() + children[""].orEmpty().filter { it !in hiddenRoots })
            .sortedByDescending { rolledUp[it] ?: 0 }
        for (root in roots) {
            if (picked.size >= limit) break
            tryAdd(root)
        }

        return picked
    }
}
