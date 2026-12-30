package app.trame.player

import kotlin.math.roundToInt

internal data class SyncTargetCandidate(
    val id: Long,
    val uri: String,
    val kind: String,
    val refreshable: Boolean,
    val presentCategories: Set<Int> = emptySet()
)

internal object SyncPlanning {
    fun sourceSectionCode(uri: String, kind: String): Int? =
        XtreamUrl.sectionCategoryCode(uri)

    fun matchesCategory(candidate: SyncTargetCandidate, categoryCode: Int): Boolean {
        if (!candidate.refreshable) return false
        if (categoryCode == 0) return true
        val section = sourceSectionCode(candidate.uri, candidate.kind)
        if (section != null) return section == categoryCode
        return candidate.presentCategories.isEmpty() || categoryCode in candidate.presentCategories
    }

    fun remapSelectedSourceForCategory(
        candidates: List<SyncTargetCandidate>,
        currentSourceId: Long?,
        newCategoryCode: Int
    ): Long? {
        if (currentSourceId == null || newCategoryCode == 0) return currentSourceId
        val current = candidates.find { it.id == currentSourceId } ?: return null
        val section = sourceSectionCode(current.uri, current.kind)
        if (section == null) {
            return if (current.presentCategories.isEmpty() || newCategoryCode in current.presentCategories) {
                current.id
            } else null
        }
        if (section == newCategoryCode) return current.id
        val account = XtreamUrl.accountKey(current.uri) ?: return null
        return candidates.firstOrNull { other ->
            other.refreshable &&
                XtreamUrl.accountKey(other.uri) == account &&
                sourceSectionCode(other.uri, other.kind) == newCategoryCode
        }?.id
    }

    fun filterChoicesForCategory(
        candidates: List<SyncTargetCandidate>,
        categoryCode: Int
    ): List<Long> {
        if (categoryCode == 0) return candidates.map { it.id }
        val filtered = candidates.filter { candidate ->
            val section = sourceSectionCode(candidate.uri, candidate.kind)
            if (section != null) section == categoryCode
            else candidate.presentCategories.isEmpty() || categoryCode in candidate.presentCategories
        }
        return if (filtered.isNotEmpty()) filtered.map { it.id } else candidates.filter {
            sourceSectionCode(it.uri, it.kind) == null
        }.map { it.id }
    }

    fun selectRefreshIds(
        candidates: List<SyncTargetCandidate>,
        categoryCode: Int,
        selectedSourceId: Long?
    ): List<Long> {
        val refreshable = candidates.filter { it.refreshable }
        if (refreshable.isEmpty()) return emptyList()
        if (selectedSourceId != null) {
            val chosen = refreshable.find { it.id == selectedSourceId }
            if (chosen != null) {
                if (categoryCode == 0 || matchesCategory(chosen, categoryCode)) {
                    return listOf(chosen.id)
                }
                val remapped = remapSelectedSourceForCategory(refreshable, selectedSourceId, categoryCode)
                if (remapped != null) return listOf(remapped)
            }
        }
        if (categoryCode == 0) return refreshable.map { it.id }
        val matched = refreshable.filter { matchesCategory(it, categoryCode) }
        if (matched.isNotEmpty()) return matched.map { it.id }
        // Fallback only to untyped playlists (never refresh an Xtream Live URL when on Series/Movies).
        return refreshable.filter { sourceSectionCode(it.uri, it.kind) == null }.map { it.id }
    }
}

internal object SyncStages {
    const val DOWNLOAD_MAIN_WITH_GROUPS_END = 0.45f
    const val DOWNLOAD_ALL_END = 0.50f
    const val PARSE_END = 0.95f
    const val FINALIZE = 0.97f

    fun downloadFraction(bytesRead: Long, contentLength: Long): Float {
        if (bytesRead <= 0L) return 0f
        if (contentLength > 0L) {
            return (bytesRead.toDouble() / contentLength.toDouble()).toFloat().coerceIn(0f, 1f)
        }
        val halfLifeBytes = 2f * 1024f * 1024f
        val curve = 1f - (1f / (1f + bytesRead.toFloat() / halfLifeBytes))
        return (curve * 0.92f).coerceIn(0f, 0.92f)
    }

    fun mainDownloadProgress(bytesRead: Long, contentLength: Long, hasGroups: Boolean): Float {
        val span = if (hasGroups) DOWNLOAD_MAIN_WITH_GROUPS_END else DOWNLOAD_ALL_END
        return (downloadFraction(bytesRead, contentLength) * span).coerceIn(0f, span)
    }

    fun groupDownloadProgress(bytesRead: Long, contentLength: Long): Float {
        val span = DOWNLOAD_ALL_END - DOWNLOAD_MAIN_WITH_GROUPS_END
        return (DOWNLOAD_MAIN_WITH_GROUPS_END + downloadFraction(bytesRead, contentLength) * span)
            .coerceIn(DOWNLOAD_MAIN_WITH_GROUPS_END, DOWNLOAD_ALL_END)
    }

    fun parseProgress(bytesParsed: Long, totalBytes: Long): Float {
        if (totalBytes <= 0L || bytesParsed <= 0L) return DOWNLOAD_ALL_END
        val ratio = (bytesParsed.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        val span = PARSE_END - DOWNLOAD_ALL_END
        return (DOWNLOAD_ALL_END + ratio * span).coerceIn(DOWNLOAD_ALL_END, PARSE_END)
    }
}

internal class SyncProgressTracker(
    totalSources: Int,
    private val onUpdate: (activeIndex: Int, percent: Int, fraction: Float) -> Unit
) {
    private val count = totalSources.coerceAtLeast(1)
    private val slots = FloatArray(count)
    private val lock = Any()
    private var lastPercent = -1
    private var lastActiveIndex = -1

    fun startSource(index: Int) {
        updateSource(index, 0f, forceEmit = true)
    }

    fun completeSource(index: Int) {
        updateSource(index, 1f, forceEmit = true)
    }

    fun updateSource(index: Int, sourceFraction: Float, forceEmit: Boolean = false) {
        if (index !in 0 until count) return
        val emitPercent: Int
        val emitFraction: Float
        synchronized(lock) {
            val clamped = sourceFraction.coerceIn(0f, 1f)
            if (clamped > slots[index]) {
                slots[index] = clamped
            }
            var sum = 0f
            for (v in slots) sum += v
            val overall = (sum / count).coerceIn(0f, 1f)
            val pct = (overall * 100f).roundToInt().coerceIn(0, 100)
            val shouldEmit = forceEmit || pct != lastPercent || index != lastActiveIndex
            if (!shouldEmit) return
            lastPercent = pct
            lastActiveIndex = index
            emitPercent = pct
            emitFraction = overall
        }
        onUpdate(index, emitPercent, emitFraction)
    }
}
