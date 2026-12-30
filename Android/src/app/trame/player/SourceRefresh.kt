package app.trame.player

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

// Batches never occupy the database writer. A worker retains at most one source's
// unlinked files until its commit finishes, providing backpressure on slow devices.
internal class SourceRefresh {
    companion object {
        val batches = Executors.newSingleThreadExecutor()
        private val downloads = Executors.newFixedThreadPool(2)
    }

    private val active = ConcurrentHashMap.newKeySet<CancelToken>()
    @Volatile private var closed = false
    @Volatile private var skipMaintenance = false

    fun cancelBackground() {
        skipMaintenance = true
        active.forEach { it.cancel() }
    }

    fun cancel() {
        closed = true
        cancelBackground()
    }

    fun load(
        db: Library,
        source: Source,
        background: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): Long {
        val token = CancelToken()
        active.add(token)
        return try {
            if (closed || (background && skipMaintenance)) throw InterruptedException()
            db.load(source, token, onProgress)
        } finally {
            active.remove(token)
        }
    }

    fun run(
        db: Library,
        targets: List<Source>,
        background: Boolean = false,
        progress: (source: Source, sourceNumber: Int, percent: Int, fraction: Float) -> Unit = { _, _, _, _ -> }
    ): List<Pair<Source, Result<Long>>> {
        if (targets.isEmpty()) return emptyList()
        val current = db.sources().associateBy { it.id }
        val tracker = SyncProgressTracker(targets.size) { activeIdx, percent, fraction ->
            val target = targets[activeIdx]
            val latest = current[target.id] ?: target
            progress(latest, activeIdx + 1, percent, fraction)
        }
        // Serialize sections of one provider, even across different accounts and ports.
        val indexedTargets = targets.mapIndexed { idx, source -> idx to source }
        val providers = indexedTargets.groupBy { it.second.uri.host?.lowercase() }
        val jobs = providers.values.map { entries ->
            downloads.submit<List<Pair<Source, Result<Long>>>> {
                entries.map { (idx, source) ->
                    source to runCatching {
                        val latest = current[source.id]?.takeIf { it.uri == source.uri } ?: throw InterruptedException()
                        if (background && source.syncedAt != latest.syncedAt) throw InterruptedException()
                        tracker.startSource(idx)
                        try {
                            load(db, latest, background) { sourceFraction ->
                                tracker.updateSource(idx, sourceFraction)
                            }
                        } finally {
                            tracker.completeSource(idx)
                        }
                    }
                }
            }
        }
        return jobs.flatMap { it.get() }
    }
}
