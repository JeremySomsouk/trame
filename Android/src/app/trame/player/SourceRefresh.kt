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

    fun load(db: Library, source: Source, background: Boolean = false): Long {
        val token = CancelToken()
        active.add(token)
        return try {
            if (closed || (background && skipMaintenance)) throw InterruptedException()
            db.load(source, token)
        } finally {
            active.remove(token)
        }
    }

    fun run(
        db: Library,
        targets: List<Source>,
        background: Boolean = false,
        progress: (Source, Int) -> Unit = { _, _ -> }
    ): List<Pair<Source, Result<Long>>> {
        val current = db.sources().associateBy { it.id }
        val started = AtomicInteger()
        // Serialize sections of one provider, even across different accounts and ports.
        val providers = targets.groupBy { it.uri.host?.lowercase() }
        val jobs = providers.values.map { sources ->
            downloads.submit<List<Pair<Source, Result<Long>>>> {
                sources.map { source ->
                    source to runCatching {
                        val latest = current[source.id]?.takeIf { it.uri == source.uri } ?: throw InterruptedException()
                        if (background && source.syncedAt != latest.syncedAt) throw InterruptedException()
                        progress(latest, started.incrementAndGet())
                        load(db, latest, background)
                    }
                }
            }
        }
        return jobs.flatMap { it.get() }
    }
}
