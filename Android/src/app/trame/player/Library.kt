package app.trame.player

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal data class Source(
    val uri: Uri,
    val name: String,
    val kind: String,
    val id: Long = 0,
    val etag: String? = null,
    val lastModified: String? = null,
    val syncedAt: Long = 0L
) {
    val refreshable get() = kind == "playlist" || kind == "xtream"
}

internal enum class SortOrder(private val key: String) {
    DEFAULT("Par défaut"),
    RECENTLY_ADDED("Ajouts récents"),
    TOP_RATED("Mieux notés"),
    NEWEST_YEAR("Plus récents"),
    ALPHA("A–Z");
    val label get() = tr(key)
}

internal data class EpisodeProgress(
    val seriesUrl: String,
    val episodeUrl: String,
    val episodeTitle: String,
    val season: Long,
    val episodeNum: Int,
    val positionMs: Long,
    val durationMs: Long,
    val watched: Boolean
) {
    val progress: Float
        get() = if (watched) 1f
        else if (durationMs > 0L && positionMs >= 10_000L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        else 0f
}

internal data class SeriesTrackPrefs(val audioLang: String?, val subtitleLang: String?)

internal data class Title(
    val url: String, val name: String, val group: String, val source: String, val favorite: Boolean,
    val episodes: Boolean, val xtream: Boolean, val category: Category, val poster: String?,
    val progress: Float = 0f,
    val remainingMs: Long = 0L,
    val plot: String? = null,
    val added: Long = 0L,
    val rating: Float = 0f,
    val year: Int = 0
) {
    val subtitle: String get() = if (group.isBlank()) InterfaceLanguage.sourceName(source) else InterfaceLanguage.path(group) + " · " + InterfaceLanguage.sourceName(source)
    val favoriteAction: String get() = if (favorite) tr("Retirer {0} des favoris", name) else tr("Ajouter {0} aux favoris", name)
    val remainingLabel: String get() {
        if (remainingMs <= 0L) return ""
        val mins = ((remainingMs + 30_000L) / 60_000L).toInt()
        return when {
            mins < 1 -> tr("Moins d’une minute restante")
            mins < 60 -> tr("{0} min restantes", mins)
            else -> tr("{0} h {1} min restantes", mins / 60, mins % 60)
        }
    }

    companion object {
        const val directColumns = """f._id, f.url, f.title, f.genre, s.name, coalesce(a.favorite,0),
            f.episodes, (s.kind='xtream'), f.category, f.poster,
            coalesce(a.position_ms,0), coalesce(a.duration_ms,0), f.plot,
            f.added, f.rating, f.year"""

        const val columns = """min(f._id) AS _id, f.url, f.title, f.genre, s.name, coalesce(a.favorite,0),
            max(f.episodes), max(s.kind='xtream'), f.category, max(f.poster),
            coalesce(a.position_ms,0), coalesce(a.duration_ms,0), max(f.plot),
            max(f.added), max(f.rating), max(f.year)"""

        fun read(c: Cursor): Title {
            val posMs = c.getLong(10)
            val durMs = c.getLong(11)
            val progress = if (durMs > 0 && posMs >= 10_000 && posMs < durMs * 0.92) {
                (posMs.toFloat() / durMs).coerceIn(0f, 1f)
            } else 0f
            val leftMs = if (progress > 0f && durMs > posMs) durMs - posMs else 0L
            val cleanTitle = c.getString(2).replace('\n', ' ').replace('\r', ' ').trim()
            val cleanGroup = c.getString(3).replace('\n', ' ').replace('\r', ' ').trim()
            val rawPlot = if (c.isNull(12)) null else c.getString(12)
            return Title(
                c.getString(1), cleanTitle, cleanGroup, c.getString(4), c.getInt(5) != 0,
                c.getInt(6) != 0, c.getInt(7) != 0,
                Category.entries.find { it.code == c.getInt(8) } ?: Category.ALL, c.getString(9),
                progress, leftMs, TitleInfo.cleanText(rawPlot),
                c.getLong(13), c.getFloat(14), c.getInt(15)
            )
        }
    }
}

internal data class HomeFeed(
    val recent: List<Title>,
    val recommendations: List<Title>,
    val discover: List<QuickFilter> = emptyList(),
    val continueWatching: List<Title> = emptyList(),
    val recentMovies: List<Title> = emptyList(),
    val recentSeries: List<Title> = emptyList(),
    val favorites: List<Title> = emptyList()
)

internal class Library private constructor(private val app: Context) :
    SQLiteOpenHelper(app, "library.db", null, 14) {
    companion object {
        val writes = Executors.newSingleThreadExecutor()
        private var instance: Library? = null
        @Synchronized fun open(context: Context): Library =
            instance ?: Library(context.applicationContext).also { instance = it }
    }

    private val catalogVersion = AtomicInteger(0)
    val revision get() = catalogVersion.get()
    @Volatile private var scopeLogins: Map<String, String> = emptyMap()
    @Volatile private var scopeLoginsLoaded = false
    private data class HomeCacheKey(val version: Int, val playedCount: Long, val favCount: Long)
    private data class HomeCacheValue(val key: HomeCacheKey, val recommendations: List<Title>, val discover: List<QuickFilter>)
    @Volatile private var homeCache: HomeCacheValue? = null

    init { setWriteAheadLoggingEnabled(true) }
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 5) db.execSQL("""UPDATE film SET genre = replace(replace(replace(genre, ' | ', ' › '), ' / ', ' › '), ' > ', ' › ')
            WHERE instr(genre, ' | ') > 0 OR instr(genre, ' / ') > 0 OR instr(genre, ' > ') > 0""")
        if (old < 4) db.execSQL("ALTER TABLE film ADD COLUMN poster TEXT")
        if (old < 6) {
            db.execSQL("ALTER TABLE source ADD COLUMN poster_pending INTEGER NOT NULL DEFAULT 0")
            db.execSQL("""UPDATE source SET poster_pending=1 WHERE kind IN ('playlist','xtream')
                AND NOT EXISTS (SELECT 1 FROM film f WHERE f.source=source.id AND f.poster IS NOT NULL)""")
        }
        if (old < 7) {
            createFacets(db)
            val xtream = "source IN (SELECT id FROM source WHERE kind='xtream' OR lower(uri) LIKE '%/player_api.php?%')"
            val labels = db.rawQuery("SELECT DISTINCT genre FROM film WHERE $xtream", null).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getString(0)) }
            }
            db.execSQL("CREATE INDEX film_group_migration ON film(genre)")
            for (label in labels) {
                val path = NativeCore.catalogGroup(label)
                for (facet in NativeCore.catalogFormats(label).lineSequence().filter { it.isNotEmpty() }) {
                    db.execSQL("INSERT OR IGNORE INTO facet(film_id,path) SELECT _id,? FROM film WHERE genre=? AND $xtream",
                        arrayOf(facet, label))
                }
                if (path != label) db.execSQL("UPDATE film SET genre=? WHERE genre=? AND $xtream", arrayOf(path, label))
            }
            db.execSQL("DROP INDEX film_group_migration")
        }
        if (old < 2) db.execSQL("ALTER TABLE film ADD COLUMN episodes INTEGER NOT NULL DEFAULT 0")
        if (old < 3) {
            db.execSQL("ALTER TABLE film ADD COLUMN category INTEGER NOT NULL DEFAULT 0")
            // Earlier imports kept the episode flag and URL, but discarded explicit M3U types.
            db.rawQuery("""SELECT f._id,f.url,f.episodes,s.kind FROM film f
                JOIN source s ON s.id=f.source ORDER BY f._id""", null).use { rows ->
                db.compileStatement("UPDATE film SET category=? WHERE _id=?").use { update ->
                    while (rows.moveToNext()) {
                        val category = when {
                            rows.getInt(2) != 0 -> Category.SERIES.code
                            rows.getString(3) == "edition" -> Category.MOVIES.code
                            rows.getString(3) == "media" -> mediaCategory(Uri.parse(rows.getString(1)))
                            else -> NativeCore.legacyCategory(rows.getString(1))
                        }
                        update.bindLong(1, category.toLong())
                        update.bindLong(2, rows.getLong(0))
                        update.executeUpdateDelete()
                    }
                }
            }
        }
        if (old < 7) {
            val yearPattern = Regex("""\(([0-9]{4})\)""")
            db.rawQuery("""SELECT f._id,f.title FROM film f JOIN source s ON s.id=f.source
                WHERE (s.kind='xtream' OR lower(s.uri) LIKE '%/player_api.php?%') AND f.category IN (2,3)
                AND f.title LIKE '%(____)%'""", null).use { rows ->
                db.compileStatement("INSERT OR IGNORE INTO facet(film_id,path) VALUES(?,?)").use { insert ->
                    while (rows.moveToNext()) {
                        val year = yearPattern.find(rows.getString(1))?.groupValues?.get(1)?.toInt() ?: continue
                        if (year !in 1880..2100) continue
                        insert.bindLong(1, rows.getLong(0))
                        insert.bindString(2, "Années › ${year / 10 * 10} › $year")
                        insert.executeInsert()
                    }
                }
            }
        }
        if (old < 8) {
            createIndexesAndSearch(db)
            rebuildSearchIndex(db)
        }
        if (old < 9) {
            db.execSQL("ALTER TABLE activity ADD COLUMN position_ms INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE activity ADD COLUMN duration_ms INTEGER NOT NULL DEFAULT 0")
            db.rawQuery("SELECT id, uri FROM source WHERE kind IN ('playlist','xtream')", null).use { rows ->
                while (rows.moveToNext()) {
                    val sid = rows.getLong(0)
                    val rawUri = rows.getString(1)
                    val protected = Vault.protectLocal(rawUri)
                    if (protected != rawUri) {
                        db.execSQL("UPDATE source SET uri=? WHERE id=?", arrayOf<Any>(protected, sid))
                    }
                }
            }
        }
        if (old < 10) {
            addColumnIfMissing(db, "film", "plot", "TEXT")
            createTitleInfo(db)
            for (edition in editions) {
                db.execSQL("UPDATE film SET plot=? WHERE source=1 AND url=?", arrayOf<Any>(edition.plot.orEmpty(), edition.url))
            }
        }
        if (old < 11) {
            addColumnIfMissing(db, "film", "added", "INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "film", "rating", "REAL NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "film", "year", "INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "title_info", "trailer", "TEXT")
            createEpisodeAndTrackTables(db)
        }
        if (old < 12) {
            addColumnIfMissing(db, "source", "etag", "TEXT")
            addColumnIfMissing(db, "source", "last_modified", "TEXT")
            addColumnIfMissing(db, "source", "synced_at", "INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "film", "is_primary", "INTEGER NOT NULL DEFAULT 1")
            migrateCredentialFreeUrls(db)
            recomputePrimaryFlags(db)
            createPrimaryIndexes(db)
        }
        if (old < 13) {
            addColumnIfMissing(db, "film", "tvg_id", "TEXT")
            // Fetch IDs even if the provider would otherwise return HTTP 304.
            db.execSQL("UPDATE source SET etag=NULL,last_modified=NULL WHERE kind IN ('playlist','xtream')")
        }
        if (old < 14) {
            for (column in listOf("identity_key", "digest", "origin_key", "group_etag", "group_modified",
                "group_digest", "group_origin")) addColumnIfMissing(db, "source", column, "TEXT")
        }
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, definition: String) {
        val exists = db.rawQuery("PRAGMA table_info($table)", null).use { rows ->
            var found = false
            while (rows.moveToNext()) {
                if (rows.getString(1).equals(column, ignoreCase = true)) {
                    found = true
                    break
                }
            }
            found
        }
        if (!exists) db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE source (id INTEGER PRIMARY KEY, uri TEXT UNIQUE, name TEXT NOT NULL,
            kind TEXT NOT NULL, poster_pending INTEGER NOT NULL DEFAULT 0,
            identity_key TEXT, digest TEXT, origin_key TEXT, group_etag TEXT, group_modified TEXT,
            group_digest TEXT, group_origin TEXT, etag TEXT, last_modified TEXT, synced_at INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE film (_id INTEGER PRIMARY KEY, source INTEGER NOT NULL REFERENCES source(id) ON DELETE CASCADE,
            url TEXT NOT NULL, title TEXT NOT NULL, genre TEXT NOT NULL, episodes INTEGER NOT NULL DEFAULT 0,
            category INTEGER NOT NULL DEFAULT 0, poster TEXT, plot TEXT, tvg_id TEXT,
            added INTEGER NOT NULL DEFAULT 0, rating REAL NOT NULL DEFAULT 0, year INTEGER NOT NULL DEFAULT 0,
            is_primary INTEGER NOT NULL DEFAULT 1,
            UNIQUE(source,url))""")
        createFacets(db)
        createTitleInfo(db)
        createEpisodeAndTrackTables(db)
        db.execSQL("CREATE INDEX film_url ON film(url)")
        db.execSQL("CREATE TABLE activity (url TEXT PRIMARY KEY, favorite INTEGER DEFAULT 0, played INTEGER DEFAULT 0, position_ms INTEGER NOT NULL DEFAULT 0, duration_ms INTEGER NOT NULL DEFAULT 0)")
        createIndexesAndSearch(db)
        createPrimaryIndexes(db)
        db.execSQL("INSERT INTO source(id,uri,name,kind) VALUES(1,'editions','Éditions Trame','edition')")
        for (edition in editions) {
            db.execSQL("INSERT INTO film(source,url,title,genre,category,plot) VALUES(1,?,?,'Études de mouvement',?,?)",
                arrayOf<Any>(edition.url, edition.title, Category.MOVIES.code, edition.plot))
        }
        rebuildSearchIndex(db)
    }

    private fun migrateCredentialFreeUrls(db: SQLiteDatabase) {
        // 1. film(url) with UNIQUE(source, url) — only for Xtream sources, batched by _id
        //    so we never mutate `film` while an open SQLiteCursor is paginating over it.
        db.execSQL("DROP INDEX IF EXISTS film_url")
        try {
            db.compileStatement("UPDATE OR IGNORE film SET url=? WHERE _id=?").use { update ->
                val collisions = mutableListOf<Long>()
                var lastId = 0L
                while (true) {
                    val batch = mutableListOf<Pair<Long, String>>()
                    var batchMaxId = lastId
                    var rowCount = 0
                    db.rawQuery(
                        """SELECT f._id, f.url FROM film f
                           JOIN source s ON s.id=f.source
                           WHERE f._id > ?
                           AND (s.kind='xtream' OR lower(s.uri) LIKE '%/player_api.php?%')
                           AND f.url LIKE 'http%'
                           ORDER BY f._id LIMIT 4000""",
                        arrayOf(lastId.toString())
                    ).use { rows ->
                        while (rows.moveToNext()) {
                            rowCount++
                            val id = rows.getLong(0)
                            if (id > batchMaxId) batchMaxId = id
                            val raw = rows.getString(1)
                            val redacted = XtreamUrl.redact(raw)
                            if (redacted != raw) batch.add(id to redacted)
                        }
                    }
                    for ((id, redacted) in batch) {
                        update.bindString(1, redacted)
                        update.bindLong(2, id)
                        if (update.executeUpdateDelete() == 0) collisions.add(id)
                    }
                    if (rowCount < 4000) break
                    lastId = batchMaxId
                }
                if (collisions.isNotEmpty()) {
                    db.compileStatement("DELETE FROM film WHERE _id=?").use { del ->
                        for (id in collisions) {
                            del.bindLong(1, id)
                            del.executeUpdateDelete()
                        }
                    }
                }
            }
        } finally {
            db.execSQL("CREATE INDEX IF NOT EXISTS film_url ON film(url)")
        }
        // 2. Single-column PRIMARY KEY tables: activity, title_info, series_tracks
        for ((table, col) in listOf("activity" to "url", "title_info" to "url", "series_tracks" to "series_url")) {
            val updates = mutableListOf<Pair<String, String>>()
            db.rawQuery("SELECT $col FROM $table WHERE $col LIKE 'http%'", null).use { rows ->
                while (rows.moveToNext()) {
                    val raw = rows.getString(0)
                    val redacted = XtreamUrl.redact(raw)
                    if (redacted != raw) updates.add(raw to redacted)
                }
            }
            if (updates.isEmpty()) continue
            val dupes = mutableListOf<String>()
            db.compileStatement("UPDATE OR IGNORE $table SET $col=? WHERE $col=?").use { update ->
                for ((raw, redacted) in updates) {
                    update.bindString(1, redacted)
                    update.bindString(2, raw)
                    if (update.executeUpdateDelete() == 0) dupes.add(raw)
                }
            }
            if (dupes.isNotEmpty()) {
                db.compileStatement("DELETE FROM $table WHERE $col=?").use { del ->
                    for (raw in dupes) {
                        del.bindString(1, raw)
                        del.executeUpdateDelete()
                    }
                }
            }
        }
        // 3. episode_progress(series_url, episode_url)
        val epUpdates = mutableListOf<Array<String>>()
        db.rawQuery(
            "SELECT series_url, episode_url FROM episode_progress WHERE series_url LIKE 'http%' OR episode_url LIKE 'http%'",
            null
        ).use { rows ->
            while (rows.moveToNext()) {
                val sRaw = rows.getString(0)
                val eRaw = rows.getString(1)
                val sNew = XtreamUrl.redact(sRaw)
                val eNew = XtreamUrl.redact(eRaw)
                if (sNew != sRaw || eNew != eRaw) epUpdates.add(arrayOf(sNew, eNew, sRaw, eRaw))
            }
        }
        if (epUpdates.isNotEmpty()) {
            val epDupes = mutableListOf<Pair<String, String>>()
            db.compileStatement("UPDATE OR IGNORE episode_progress SET series_url=?, episode_url=? WHERE series_url=? AND episode_url=?").use { update ->
                for (u in epUpdates) {
                    update.bindString(1, u[0])
                    update.bindString(2, u[1])
                    update.bindString(3, u[2])
                    update.bindString(4, u[3])
                    if (update.executeUpdateDelete() == 0) epDupes.add(u[2] to u[3])
                }
            }
            if (epDupes.isNotEmpty()) {
                db.compileStatement("DELETE FROM episode_progress WHERE series_url=? AND episode_url=?").use { del ->
                    for ((sRaw, eRaw) in epDupes) {
                        del.bindString(1, sRaw)
                        del.bindString(2, eRaw)
                        del.executeUpdateDelete()
                    }
                }
            }
        }
    }

    private fun recomputePrimaryFlags(db: SQLiteDatabase) {
        db.execSQL(
            """UPDATE film SET is_primary = CASE
                WHEN _id = (SELECT f2._id FROM film f2 WHERE f2.url = film.url ORDER BY f2.source DESC, f2._id ASC LIMIT 1)
                THEN 1 ELSE 0 END
               WHERE url IN (SELECT url FROM film GROUP BY url HAVING count(*) > 1)
                  OR (is_primary = 0 AND NOT EXISTS (SELECT 1 FROM film f2 WHERE f2.url = film.url AND f2.is_primary = 1))"""
        )
    }

    private fun createPrimaryIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS film_primary_added ON film(is_primary, category, added DESC, _id DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS film_primary_rating ON film(is_primary, category, rating DESC, year DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS film_primary_year ON film(is_primary, category, year DESC, added DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS film_primary_title ON film(is_primary, category, title COLLATE NOCASE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS film_primary_source ON film(is_primary, source, _id)")
    }

    private fun createTitleInfo(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS title_info (
            url TEXT PRIMARY KEY,
            plot TEXT,
            genres TEXT,
            director TEXT,
            cast_names TEXT,
            year TEXT,
            rating TEXT,
            duration TEXT,
            trailer TEXT,
            updated_at INTEGER NOT NULL DEFAULT 0
        )""")
    }

    private fun createEpisodeAndTrackTables(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS episode_progress (
            series_url TEXT NOT NULL,
            episode_url TEXT NOT NULL,
            episode_title TEXT NOT NULL,
            season INTEGER NOT NULL DEFAULT 0,
            episode_num INTEGER NOT NULL DEFAULT 0,
            position_ms INTEGER NOT NULL DEFAULT 0,
            duration_ms INTEGER NOT NULL DEFAULT 0,
            watched INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(series_url, episode_url)
        )""")
        db.execSQL("CREATE INDEX IF NOT EXISTS episode_progress_series ON episode_progress(series_url, updated_at DESC)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS series_tracks (
            series_url TEXT PRIMARY KEY,
            audio_lang TEXT,
            subtitle_lang TEXT
        )""")
    }

    private fun createIndexesAndSearch(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS film_source_cat_genre ON film(source, category, genre)")
        db.execSQL("CREATE INDEX IF NOT EXISTS film_cat_genre ON film(category, genre)")
        // A failed CREATE VIRTUAL TABLE can leave a sqlite_master entry visible
        // inside SQLiteOpenHelper's transaction. Skip the DDL entirely without FTS5.
        if (!supportsFts(db)) return
        db.execSQL("DROP TRIGGER IF EXISTS film_fts_delete")
        db.execSQL("DROP TABLE IF EXISTS film_fts")
        db.execSQL("CREATE VIRTUAL TABLE film_fts USING fts5(title, taxonomy, facets, tokenize='unicode61 remove_diacritics 2')")
        db.execSQL("CREATE TRIGGER film_fts_delete AFTER DELETE ON film BEGIN DELETE FROM film_fts WHERE rowid=old._id; END")
    }

    private fun supportsFts(db: SQLiteDatabase): Boolean =
        db.rawQuery("PRAGMA module_list", null).use { rows ->
            // Older SQLite versions return no rows for an unknown pragma.
            while (rows.moveToNext()) if (rows.getString(0) == "fts5") return@use true
            false
        }

    private fun hasFts(db: SQLiteDatabase): Boolean =
        supportsFts(db) && db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='film_fts'", null
        ).use { it.moveToFirst() }

    private fun rebuildSearchIndex(db: SQLiteDatabase) {
        if (!hasFts(db)) return
        db.execSQL("DELETE FROM film_fts")
        db.execSQL("""INSERT INTO film_fts(rowid, title, taxonomy, facets)
            SELECT f._id, f.title, f.genre || ' ' || s.name,
                coalesce((SELECT group_concat(path, ' ') FROM facet WHERE film_id=f._id), '')
            FROM film f JOIN source s ON s.id=f.source""")
    }

    private fun createFacets(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE facet (film_id INTEGER NOT NULL REFERENCES film(_id) ON DELETE CASCADE,
            path TEXT NOT NULL, PRIMARY KEY(film_id,path))""")
        db.execSQL("CREATE INDEX facet_path ON facet(path,film_id)")
    }

    private fun mediaCategory(uri: Uri): Int {
        if (uri.scheme == "content") {
            val type = try { app.contentResolver.getType(uri) } catch (_: RuntimeException) { null }
            if (type?.startsWith("video/") == true) return Category.MOVIES.code
        }
        // A standalone audio file or an untyped address remains available under Tous.
        return NativeCore.legacyCategory(uri.toString()).takeIf { it == Category.MOVIES.code } ?: 0
    }

    private fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        return try { block(db).also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    private fun refreshScopeLogins(db: SQLiteDatabase = readableDatabase) {
        val map = linkedMapOf<String, String>()
        db.rawQuery(
            "SELECT uri FROM source WHERE kind='xtream' OR lower(uri) LIKE '%/player_api.php?%' ORDER BY id DESC",
            null
        ).use { rows ->
            while (rows.moveToNext()) {
                val plain = Vault.unprotectLocal(rows.getString(0))
                val scope = XtreamUrl.scopeKey(plain)
                if (scope != null && scope !in map) {
                    map[scope] = plain
                }
            }
        }
        scopeLogins = map
        scopeLoginsLoaded = true
    }

    private fun Source.identity() = catalogDigest(uri.toString(), name, kind).finishKey()

    private fun previous(source: Source): CatalogMeta? {
        if (source.id == 0L) return null
        return readableDatabase.rawQuery(
            """SELECT etag,last_modified,digest,origin_key,group_etag,group_modified,group_digest,group_origin
               FROM source WHERE id=? AND identity_key=? AND poster_pending=0 AND digest IS NOT NULL""",
            arrayOf(source.id.toString(), source.identity())
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            fun endpoint(i: Int) = SyncMeta(c.getString(i), c.getString(i + 1), c.getString(i + 2), c.getString(i + 3))
            CatalogMeta(endpoint(0), if (c.isNull(6)) null else endpoint(4))
        }
    }

    // Called from staging workers only. A join keeps descriptors alive even if the
    // caller is interrupted while the writer is reading native batches.
    private fun <T> commitCatalog(block: () -> T): T =
        java.util.concurrent.CompletableFuture.supplyAsync({ runCatching(block) }, writes).join().getOrThrow()

    fun load(
        source: Source,
        token: CancelToken = CancelToken(),
        onProgress: (Float) -> Unit = {}
    ): Long {
        if (source.kind == "media") return commitCatalog {
            onProgress(0f)
            replace(source, { sink ->
                sink.item(source.uri.toString(), source.name, "", mediaCategory(source.uri), false, null, "")
            }, token = token, onProgress = onProgress)
        }
        // Re-importing the same address can use the existing snapshot too.
        val target = if (source.id != 0L) source else readableDatabase.rawQuery(
            "SELECT id,synced_at FROM source WHERE identity_key=?", arrayOf(source.identity())
        ).use { c ->
            if (c.moveToFirst()) source.copy(id = c.getLong(0), syncedAt = c.getLong(1)) else source
        }
        return Catalog.withRows(app, target, previous(target), token, onProgress) { rows, meta ->
            commitCatalog { replace(target, rows, meta, token, onProgress) }
        }
    }

    private fun saveSync(db: SQLiteDatabase, id: Long, source: Source, meta: CatalogMeta) {
        db.execSQL("""UPDATE source SET kind=?,name=?,poster_pending=0,etag=?,last_modified=?,synced_at=?,
            identity_key=?,digest=?,origin_key=?,group_etag=?,group_modified=?,group_digest=?,group_origin=?
            WHERE id=?""", arrayOf<Any?>(source.kind, source.name, meta.list.etag, meta.list.lastModified,
            System.currentTimeMillis(), source.identity(), meta.list.digest, meta.list.originKey,
            meta.groups?.etag, meta.groups?.lastModified, meta.groups?.digest, meta.groups?.originKey, id))
    }

    private fun findSourceId(db: SQLiteDatabase, plainUri: String): Long? =
        db.rawQuery("SELECT id, uri FROM source", null).use { rows ->
            while (rows.moveToNext()) {
                if (Vault.unprotectLocal(rows.getString(1)) == plainUri) return@use rows.getLong(0)
            }
            null
        }

    private fun replace(
        source: Source,
        rows: MediaRows?,
        meta: CatalogMeta = CatalogMeta(SyncMeta()),
        token: CancelToken,
        onProgress: (Float) -> Unit = {}
    ) = transaction { db ->
        if (token.cancelled) throw InterruptedException()
        val plainUri = source.uri.toString()
        val isXtream = source.kind == "xtream" || source.uri.lastPathSegment.equals("player_api.php", true)
        val existingId = if (source.id == 0L) findSourceId(db, plainUri) else {
            val current = db.rawQuery(
                "SELECT identity_key,uri FROM source WHERE id=? AND synced_at=?",
                arrayOf(source.id.toString(), source.syncedAt.toString())
            ).use { c ->
                c.moveToFirst() && (c.getString(0) == source.identity() || Vault.unprotectLocal(c.getString(1)) == plainUri)
            }
            if (!current) throw InterruptedException()
            source.id
        }
        if (rows == null) {
            saveSync(db, checkNotNull(existingId), source, meta)
            onProgress(1f)
            return@transaction existingId
        }
        val id = existingId ?: run {
            val storedUri = if (source.kind == "playlist" || source.kind == "xtream") {
                Vault.protectLocal(plainUri)
            } else plainUri
            db.compileStatement("INSERT INTO source(uri,name,kind) VALUES(?,?,?)").use { stmt ->
                stmt.bindString(1, storedUri)
                stmt.bindString(2, source.name)
                stmt.bindString(3, source.kind)
                stmt.executeInsert()
            }
        }
        val ftsAvailable = hasFts(db)
        if (ftsAvailable) {
            db.execSQL("DROP TRIGGER IF EXISTS film_fts_delete")
            db.execSQL("DELETE FROM film_fts WHERE rowid IN (SELECT _id FROM film WHERE source=?)", arrayOf(id))
        }
        db.execSQL("DELETE FROM film WHERE source=?", arrayOf(id))
        val ftsInsert = if (ftsAvailable) {
            db.compileStatement("INSERT OR REPLACE INTO film_fts(rowid,title,taxonomy,facets) VALUES(?,?,?,?)")
        } else null
        val facetInsert = db.compileStatement("INSERT OR IGNORE INTO facet(film_id,path) VALUES(?,?)")
        try {
            db.compileStatement("INSERT OR IGNORE INTO film(source,url,title,genre,episodes,category,poster,plot,added,rating,year,tvg_id,is_primary) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,1)").use { insert ->
                insert.bindLong(1, id)
                var any = false
                val add = object : MediaSink {
                    override fun reset() {
                        if (ftsAvailable) {
                            db.execSQL("DELETE FROM film_fts WHERE rowid IN (SELECT _id FROM film WHERE source=?)", arrayOf(id))
                        }
                        db.execSQL("DELETE FROM film WHERE source=?", arrayOf(id))
                        any = false
                    }
                    override fun item(
                        url: String, title: String, group: String, category: Int, opensEpisodes: Boolean,
                        poster: String?, facets: String, plot: String?, added: Long, rating: Float, year: Int, tvgId: String?
                    ) {
                        if (token.cancelled) throw InterruptedException()
                        val storedUrl = if (isXtream) XtreamUrl.redact(url) else url
                        insert.bindString(2, storedUrl)
                        insert.bindString(3, title)
                        insert.bindString(4, group)
                        insert.bindLong(5, if (opensEpisodes) 1 else 0)
                        insert.bindLong(6, category.toLong())
                        if (poster == null) insert.bindNull(7) else insert.bindString(7, poster)
                        if (plot.isNullOrBlank()) insert.bindNull(8) else insert.bindString(8, plot)
                        insert.bindLong(9, added)
                        insert.bindDouble(10, rating.toDouble())
                        insert.bindLong(11, year.toLong())
                        if (tvgId == null) insert.bindNull(12) else insert.bindString(12, tvgId)
                        val filmId = insert.executeInsert()
                        if (filmId >= 0) {
                            if (facets.isNotEmpty()) {
                                facetInsert.bindLong(1, filmId)
                                var start = 0
                                val len = facets.length
                                while (start < len) {
                                    val nl = facets.indexOf('\n', start).let { if (it < 0) len else it }
                                    if (nl > start) {
                                        val path = facets.substring(start, nl)
                                        if (path.isNotBlank()) {
                                            facetInsert.bindString(2, path)
                                            facetInsert.executeInsert()
                                        }
                                    }
                                    start = nl + 1
                                }
                            }
                            if (ftsInsert != null) {
                                ftsInsert.bindLong(1, filmId)
                                ftsInsert.bindString(2, title)
                                ftsInsert.bindString(3, if (group.isEmpty()) source.name else "$group ${source.name}")
                                ftsInsert.bindString(4, facets.replace('\n', ' '))
                                ftsInsert.executeInsert()
                            }
                        }
                        any = true
                    }
                }
                rows(add)
                if (!any) throw SourceError(tr("Aucun titre lisible dans cette source."))
            }
        } finally {
            facetInsert.close()
            ftsInsert?.close()
            if (ftsAvailable) {
                db.execSQL("CREATE TRIGGER IF NOT EXISTS film_fts_delete AFTER DELETE ON film BEGIN DELETE FROM film_fts WHERE rowid=old._id; END")
            }
        }
        onProgress(SyncStages.FINALIZE)
        recomputePrimaryFlags(db)
        rebuildVisibility(db, id)
        db.execSQL("DELETE FROM activity WHERE NOT EXISTS (SELECT 1 FROM film WHERE film.url=activity.url)")
        if (token.cancelled) throw InterruptedException()
        saveSync(db, id, source, meta)
        catalogVersion.incrementAndGet()
        refreshScopeLogins(db)
        onProgress(1f)
        id
    }

    fun pendingPosters(): List<Source> = readableDatabase.rawQuery(
        "SELECT uri,name,kind,id,etag,last_modified,synced_at FROM source WHERE poster_pending=1 ORDER BY id DESC", null
    ).use { rows -> buildList {
        while (rows.moveToNext()) {
            add(
                Source(
                    Uri.parse(Vault.unprotectLocal(rows.getString(0))),
                    rows.getString(1),
                    rows.getString(2),
                    rows.getLong(3),
                    if (rows.isNull(4)) null else rows.getString(4),
                    if (rows.isNull(5)) null else rows.getString(5),
                    rows.getLong(6)
                )
            )
        }
    } }

    fun recoverPosters(source: Source, token: CancelToken) = Catalog.withRows(app, source, token = token) { rows, _ ->
        checkNotNull(rows)
        commitCatalog { updatePosters(source, token, rows) }
    }

    private fun updatePosters(source: Source, token: CancelToken, rows: MediaRows) {
        transaction { db ->
            if (token.cancelled) throw InterruptedException()
            // A refresh or removal can finish while the catalogue is downloading.
            val args = arrayOf(source.id.toString())
            val pending = db.rawQuery("SELECT uri FROM source WHERE id=? AND poster_pending=1", args)
                .use { it.moveToFirst() && Vault.unprotectLocal(it.getString(0)) == source.uri.toString() }
            if (!pending) return@transaction
            val isXtream = source.kind == "xtream" || source.uri.lastPathSegment.equals("player_api.php", true)
            db.compileStatement("UPDATE film SET poster=? WHERE source=? AND url=?").use { update ->
                update.bindLong(2, source.id)
                rows(object : MediaSink {
                    override fun reset() {
                        db.execSQL("UPDATE film SET poster=NULL WHERE source=?", arrayOf(source.id))
                    }
                    override fun item(
                        url: String, title: String, group: String, category: Int, opensEpisodes: Boolean,
                        poster: String?, facets: String, plot: String?, added: Long, rating: Float, year: Int, tvgId: String?
                    ) {
                        if (token.cancelled) throw InterruptedException()
                        if (poster == null) return
                        update.bindString(1, poster)
                        update.bindString(3, if (isXtream) XtreamUrl.redact(url) else url)
                        update.executeUpdateDelete()
                    }
                })
            }
            db.execSQL("UPDATE source SET poster_pending=0 WHERE id=?", arrayOf(source.id))
        }
    }

    private val viewerTables = mapOf(
        "activity" to "url,favorite,played,position_ms,duration_ms",
        "episode_progress" to "series_url,episode_url,episode_title,season,episode_num,position_ms,duration_ms,watched,updated_at",
        "series_tracks" to "series_url,audio_lang,subtitle_lang",
        "collection_item" to "name,url,rank",
        "hidden_group" to "name"
    )

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        db.execSQL("CREATE TABLE IF NOT EXISTS programme(channel TEXT,start INTEGER,stop INTEGER,title TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS guide_alias(name TEXT PRIMARY KEY,channel TEXT)")
        db.execSQL("CREATE INDEX IF NOT EXISTS guide_index ON programme(channel,start)")
        db.execSQL("CREATE TABLE IF NOT EXISTS viewer(name TEXT PRIMARY KEY, active INTEGER NOT NULL)")
        db.execSQL("INSERT INTO viewer SELECT 'Default',1 WHERE NOT EXISTS (SELECT 1 FROM viewer)")
        db.execSQL("CREATE TABLE IF NOT EXISTS collection_item(name TEXT,url TEXT,rank INTEGER,PRIMARY KEY(name,url))")
        db.execSQL("CREATE TABLE IF NOT EXISTS hidden_group(name TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE IF NOT EXISTS locked_group(name TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE IF NOT EXISTS family(key TEXT PRIMARY KEY,value TEXT NOT NULL)")
        for ((table, columns) in viewerTables) {
            db.execSQL("CREATE TABLE IF NOT EXISTS parked_$table AS SELECT '' AS viewer,$columns FROM $table WHERE 0")
        }
        db.execSQL("CREATE TABLE IF NOT EXISTS blocked_film(id INTEGER PRIMARY KEY REFERENCES film(_id) ON DELETE CASCADE)")
        // Materialize the expensive text predicates once per catalog or policy change.
        if (stringsIn(db, "SELECT value FROM family WHERE key='visibility_version'").firstOrNull() != "1") {
            db.beginTransactionNonExclusive()
            try {
                rebuildVisibility(db)
                db.execSQL("INSERT OR REPLACE INTO family VALUES('visibility_version','1')")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    private fun strings(sql: String): List<String> = stringsIn(readableDatabase, sql)
    private fun stringsIn(db: SQLiteDatabase, sql: String): List<String> = db.rawQuery(sql, null).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

    fun guideChannels(offset: Int) = readableDatabase.rawQuery(
        """SELECT ${Title.directColumns} FROM visible_film f JOIN source s ON s.id=f.source
           LEFT JOIN activity a ON a.url=f.url WHERE f.category=? AND f.is_primary=1
           ORDER BY f.source DESC, f._id LIMIT 11 OFFSET ?""",
        arrayOf(Category.LIVE.code.toString(), offset.toString())
    ).use { rows -> buildList { while (rows.moveToNext()) add(Title.read(rows)) } }

    fun importGuide(uri: Uri) = transaction { db ->
        db.execSQL("DELETE FROM programme")
        db.execSQL("DELETE FROM guide_alias")
        val input = app.contentResolver.openInputStream(uri) ?: throw SourceError("Fichier inaccessible.")
        input.use {
            val aliases = db.compileStatement("INSERT INTO programme VALUES(?,?,?,?)").use { insert ->
                XmlGuide.read(input) { id, item ->
                    insert.bindString(1, id)
                    insert.bindLong(2, item.startMs)
                    insert.bindLong(3, item.endMs)
                    insert.bindString(4, item.title)
                    insert.executeInsert()
                }
            }
            db.compileStatement("INSERT INTO guide_alias VALUES(?,?)").use { insert ->
                aliases.forEachAlias { key, id ->
                    insert.bindString(1, key)
                    if (id == null) insert.bindNull(2) else insert.bindString(2, id)
                    insert.executeInsert()
                }
            }
        }
    }

    fun xmlPrograms(url: String, name: String) = readableDatabase.rawQuery(
        // Before v13 the programme key was the lowercased display name.
        """SELECT title,start,stop FROM programme WHERE channel=CASE
           WHEN NOT EXISTS (SELECT 1 FROM guide_alias) THEN ?
           ELSE coalesce(
             (SELECT channel FROM programme WHERE channel=(
                SELECT tvg_id FROM film WHERE url=? AND is_primary=1 LIMIT 1) LIMIT 1),
             (SELECT channel FROM guide_alias WHERE name=?))
           END ORDER BY start""",
        arrayOf(name.lowercase(java.util.Locale.ROOT), url, guideName(name))
    ).use { rows -> buildList {
        while (rows.moveToNext()) add(EpgProgram(rows.getString(0), null, rows.getLong(1), rows.getLong(2)))
    } }

    fun viewers() = strings("SELECT name FROM viewer ORDER BY active DESC,name")
    fun familyPin() = strings("SELECT value FROM family WHERE key='pin'").firstOrNull()
    fun hidesAdult() = strings("SELECT value FROM family WHERE key='adult'").isNotEmpty()
    fun hidden(locked: Boolean) = strings(if (locked) "SELECT name FROM locked_group" else "SELECT name FROM hidden_group")

    private fun rebuildVisibility(db: SQLiteDatabase, replaced: Long? = null) {
        val conditions = mutableListOf<String>()
        for (table in listOf("hidden_group", "locked_group")) {
            if (stringsIn(db, "SELECT name FROM $table LIMIT 1").isNotEmpty()) {
                conditions.add("NOT EXISTS (SELECT 1 FROM $table g WHERE film.genre=g.name OR instr(film.genre,g.name || ' › ')=1)")
            }
        }
        if (stringsIn(db, "SELECT value FROM family WHERE key='adult'").isNotEmpty()) {
            val words = listOf("xxx", "adult", "18+", "+18", "porn", "erotic", "érotique", "Érotique", "erotik")
            conditions.add("NOT (" + words.joinToString(" OR ") { "genre LIKE '%$it%' OR title LIKE '%$it%'" } + ")")
        }
        if (replaced != null) {
            // ON DELETE CASCADE removed only this source's old exclusions. The view is unchanged.
            if (conditions.isNotEmpty()) {
                val allowed = conditions.joinToString(" AND ")
                db.execSQL("INSERT INTO blocked_film SELECT _id FROM film WHERE source=? AND NOT ($allowed)",
                    arrayOf(replaced))
            }
            return
        }
        db.execSQL("DELETE FROM blocked_film")
        if (conditions.isNotEmpty()) {
            val allowed = conditions.joinToString(" AND ")
            db.execSQL("INSERT INTO blocked_film SELECT _id FROM film WHERE NOT ($allowed)")
        }
        db.execSQL("DROP VIEW IF EXISTS visible_film")
        val where = if (conditions.isEmpty()) "" else "WHERE _id NOT IN (SELECT id FROM blocked_film)"
        db.execSQL("CREATE VIEW visible_film AS SELECT * FROM film $where")
        catalogVersion.incrementAndGet()
        homeCache = null
    }

    fun switchViewer(name: String) = transaction { db ->
        val old = viewers().first()
        if (name == old) return@transaction
        require(name.isNotBlank())
        for ((table, columns) in viewerTables) {
            db.execSQL("INSERT INTO parked_$table SELECT ?,$columns FROM $table", arrayOf(old))
            db.execSQL("DELETE FROM $table")
            db.execSQL("INSERT INTO $table($columns) SELECT $columns FROM parked_$table WHERE viewer=?", arrayOf(name))
            db.execSQL("DELETE FROM parked_$table WHERE viewer=?", arrayOf(name))
        }
        db.execSQL("UPDATE viewer SET active=0")
        db.execSQL("INSERT OR REPLACE INTO viewer VALUES(?,1)", arrayOf(name))
        rebuildVisibility(db)
    }

    fun setRestriction(group: String?, hide: Boolean, pin: String?) = transaction { db ->
        if (pin != null) {
            val token = familyPin()
            if (token == null) {
                require(pin.matches(Regex("[0-9]{4,8}")))
                val protected = Vault.protectLocal(pin)
                check(protected != pin)
                db.execSQL("INSERT INTO family VALUES('pin',?)", arrayOf(protected))
            } else if (Vault.unprotectLocal(token) != pin) throw SourceError(tr("PIN incorrect"))
        }
        if (group == null) {
            require(pin != null)
            db.execSQL(if (hide) "INSERT OR REPLACE INTO family VALUES('adult','1')" else "DELETE FROM family WHERE key='adult'")
        } else {
            val table = if (pin == null) "hidden_group" else "locked_group"
            db.execSQL(if (hide) "INSERT OR IGNORE INTO $table VALUES(?)" else "DELETE FROM $table WHERE name=?", arrayOf(group))
        }
        rebuildVisibility(db)
    }

    fun editionsFor(item: Title): List<Title> {
        val formats = setOf("hd", "fhd", "uhd", "4k", "hdr", "hevc", "1080p", "2160p", "vostfr")
        fun key(title: String, year: Int) = SearchEngine.fold(title).split(' ')
            .filter { it !in formats && (year == 0 || it != year.toString()) }
            .joinToString(" ").ifEmpty { title }
        val wanted = key(item.name, item.year)
        return readableDatabase.rawQuery(
            """SELECT ${Title.directColumns} FROM visible_film f JOIN source s ON s.id=f.source
               LEFT JOIN activity a ON a.url=f.url WHERE f.category=? AND f.is_primary=1
               AND (f.year=0 OR f.year=? OR ?='0')""",
            arrayOf(Category.MOVIES.code.toString(), item.year.toString(), item.year.toString())
        ).use { rows -> buildList {
            while (rows.moveToNext()) {
                if (key(rows.getString(2), rows.getInt(15)) == wanted) add(Title.read(rows))
            }
        } }
    }

    fun lists() = (listOf("Watchlist") + strings("SELECT DISTINCT name FROM collection_item WHERE name<>'#pins' ORDER BY name")).distinct()

    fun members(name: String) = readableDatabase.rawQuery(
        """SELECT ${Title.directColumns} FROM collection_item c JOIN visible_film f ON f.url=c.url AND f.is_primary=1
           JOIN source s ON s.id=f.source LEFT JOIN activity a ON a.url=f.url WHERE c.name=? ORDER BY c.rank""",
        arrayOf(name)
    ).use { rows -> buildList { while (rows.moveToNext()) add(Title.read(rows)) } }

    fun changeList(name: String, url: String, moveFirst: Boolean = false) = transaction { db ->
        val deleted = db.delete("collection_item", "name=? AND url=?", arrayOf(name, url))
        if (moveFirst || deleted == 0) {
            val rank = if (moveFirst) "coalesce(min(rank),0)-1" else "coalesce(max(rank),0)+1"
            db.execSQL("INSERT INTO collection_item SELECT ?,?,$rank FROM collection_item WHERE name=?", arrayOf(name, url, name))
        }
    }

    fun markEpisodes(series: String, episodes: List<Pair<Int, Episode>>, watched: Boolean) = transaction { db ->
        for ((number, episode) in episodes) {
            val url = XtreamUrl.redact(episode.url)
            db.execSQL("UPDATE activity SET position_ms=0,duration_ms=0 WHERE url=?", arrayOf(url))
            if (!watched) {
                db.execSQL("DELETE FROM episode_progress WHERE series_url=? AND episode_url=?", arrayOf(series, url))
            } else {
                db.execSQL("""INSERT OR REPLACE INTO episode_progress
                    (series_url,episode_url,episode_title,season,episode_num,position_ms,duration_ms,watched,updated_at)
                    VALUES(?,?,?,?,?,0,0,1,?)""", arrayOf<Any>(series, url, episode.title, episode.season, number, System.currentTimeMillis()))
            }
        }
    }

    fun list(page: Page, text: String = "", sourceId: Long? = null, category: Category = Category.ALL,
             group: String = "", sortOrder: SortOrder = SortOrder.DEFAULT): Cursor {
        val conditions = mutableListOf<String>()
        val args = mutableListOf<String>()
        when (page) {
            Page.FAVORITES -> conditions.add("a.favorite=1")
            Page.RECENT -> conditions.add("a.played>0")
            else -> Unit
        }
        if (sourceId != null) {
            conditions.add("f.source=?")
            args.add(sourceId.toString())
        } else {
            conditions.add("f.is_primary=1")
        }
        if (category != Category.ALL) {
            conditions.add("f.category=?")
            args.add(category.code.toString())
        }
        if (group.isNotEmpty()) {
            conditions.add("(f.genre=? OR instr(f.genre,?)=1 OR EXISTS (SELECT 1 FROM facet WHERE film_id=f._id AND (path=? OR instr(path,?)=1)))")
            args.add(group)
            args.add("$group › ")
            args.add(group)
            args.add("$group › ")
        }
        val db = readableDatabase
        val ftsMatch = if (text.isNotBlank() && hasFts(db)) {
            SearchEngine.ftsQuery(text, InterfaceLanguage.searchAliases())
        } else null

        if (text.isNotBlank() && ftsMatch == null) {
            val terms = SearchEngine.tokens(text).ifEmpty { listOf(text.trim()) }
            for (term in terms) {
                val pattern = "%" + term.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
                conditions.add("(f.title LIKE ? ESCAPE '!' OR f.genre LIKE ? ESCAPE '!' OR s.name LIKE ? ESCAPE '!' OR EXISTS (SELECT 1 FROM facet WHERE film_id=f._id AND path LIKE ? ESCAPE '!'))")
                args.addAll(listOf(pattern, pattern, pattern, pattern))
            }
        }

        val where = if (conditions.isEmpty()) "" else "WHERE " + conditions.joinToString(" AND ")
        val orderSql = when {
            page == Page.RECENT && sortOrder == SortOrder.DEFAULT -> "a.played DESC"
            page == Page.FAVORITES && sortOrder == SortOrder.DEFAULT && text.isBlank() ->
                "coalesce((SELECT rank FROM collection_item p WHERE p.name='#pins' AND p.url=f.url),0),s.id DESC,f._id"
            sortOrder == SortOrder.RECENTLY_ADDED -> "f.added DESC, f._id DESC"
            sortOrder == SortOrder.TOP_RATED -> "f.rating DESC, f.year DESC, f.title COLLATE NOCASE"
            sortOrder == SortOrder.NEWEST_YEAR -> "f.year DESC, f.added DESC, f.title COLLATE NOCASE"
            sortOrder == SortOrder.ALPHA -> "f.title COLLATE NOCASE ASC"
            ftsMatch != null -> "m.score, f._id"
            else -> "s.id DESC, f._id"
        }
        if (ftsMatch != null) {
            val sql = """WITH matched AS (
                    SELECT rowid AS film_id, bm25(film_fts, 10.0, 3.5, 2.0) AS score
                    FROM film_fts WHERE film_fts MATCH ?
                )
                SELECT ${Title.directColumns} FROM matched m
                JOIN visible_film f ON f._id=m.film_id
                JOIN source s ON s.id=f.source
                LEFT JOIN activity a ON a.url=f.url
                $where ORDER BY $orderSql"""
            return db.rawQuery(sql, (listOf(ftsMatch) + args).toTypedArray())
        }
        // Only collapse dated films in the unfiltered movie shelf. Search and categories
        // retain individual editions. Choose the most recently imported matching row.
        val editions = if (category == Category.MOVIES && page == Page.LIBRARY && text.isBlank() && group.isEmpty()) {
            """GROUP BY CASE WHEN f.year>0 THEN trim(replace(replace(replace(lower(f.title),
                ' [4k]',''),' [hd]',''),' [uhd]','')) ELSE f._id END, f.year HAVING f._id=max(f._id)"""
        } else ""
        val sql = """SELECT ${Title.directColumns} FROM visible_film f JOIN source s ON s.id=f.source LEFT JOIN activity a ON a.url=f.url
            $where $editions ORDER BY $orderSql"""
        return db.rawQuery(sql, args.toTypedArray())
    }

    fun home(): HomeFeed {
        val db = readableDatabase
        val imported = db.rawQuery("""SELECT 1 FROM source s WHERE s.kind<>'edition'
            AND EXISTS (SELECT 1 FROM visible_film f WHERE f.source=s.id) LIMIT 1""", null).use { it.moveToFirst() }
        val eligible = if (imported) "s.kind<>'edition'" else "s.kind='edition'"
        fun titles(sql: String): List<Title> = db.rawQuery(sql, null).use { rows ->
            buildList { while (rows.moveToNext()) add(Title.read(rows)) }
        }
        val recent = titles("""SELECT ${Title.directColumns} FROM activity a JOIN visible_film f ON f.url=a.url AND f.is_primary=1
            JOIN source s ON s.id=f.source WHERE a.played>0 AND $eligible
            ORDER BY a.played DESC, f._id LIMIT 8""")

        val playedCount = db.rawQuery("SELECT count(*) FROM activity WHERE played>0", null).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
        val favCount = db.rawQuery("SELECT count(*) FROM activity WHERE favorite=1", null).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
        val cacheKey = HomeCacheKey(catalogVersion.get(), playedCount, favCount)
        val cached = homeCache?.takeIf { it.key == cacheKey }
        val recommendations: List<Title>
        val discover: List<QuickFilter>
        if (cached != null) {
            recommendations = cached.recommendations
            discover = cached.discover
        } else {
            recommendations = if (playedCount == 0L && favCount == 0L) {
                titles("""SELECT ${Title.directColumns} FROM visible_film f JOIN source s ON s.id=f.source
                    LEFT JOIN activity a ON a.url=f.url
                    WHERE f.is_primary=1 AND f.title NOT GLOB '###*###' AND $eligible
                    ORDER BY f._id LIMIT 8""")
            } else titles("""WITH RECURSIVE tastes AS (
                    SELECT f.genre, f.category FROM activity a JOIN visible_film f ON f.url=a.url AND f.is_primary=1
                    JOIN source s ON s.id=f.source WHERE (a.played>0 OR a.favorite=1) AND $eligible
                ), matching_facets AS (
                    SELECT DISTINCT candidate.film_id FROM facet candidate JOIN (
                        SELECT DISTINCT x.path FROM activity a JOIN visible_film f ON f.url=a.url AND f.is_primary=1
                        JOIN source s ON s.id=f.source JOIN facet x ON x.film_id=f._id
                        WHERE (a.played>0 OR a.favorite=1) AND $eligible AND x.path NOT LIKE 'Années › %'
                        AND x.path NOT LIKE 'Éditions annoncées › %'
                    ) taste ON taste.path=candidate.path
                ), paths(genre,category,branch,rest,depth) AS (
                    SELECT DISTINCT genre,category,'',genre,0 FROM visible_film WHERE instr(genre,' › ')>0
                    UNION ALL
                    SELECT genre,category,
                        branch || CASE WHEN depth=0 THEN '' ELSE ' › ' END || substr(rest,1,instr(rest,' › ')-1),
                        substr(rest,instr(rest,' › ')+3),depth+1
                    FROM paths WHERE instr(rest,' › ')>0
                ), preferred AS (
                    SELECT DISTINCT p.branch,p.category FROM paths p JOIN tastes t
                    ON t.genre=p.genre AND t.category=p.category WHERE p.depth>0
                ), related AS (
                    SELECT p.genre,p.category,max(p.depth) AS depth FROM paths p JOIN preferred t
                    ON t.branch=p.branch AND t.category=p.category GROUP BY p.genre,p.category
                )
                SELECT ${Title.directColumns} FROM visible_film f JOIN source s ON s.id=f.source LEFT JOIN activity a ON a.url=f.url
                LEFT JOIN related r ON r.genre=f.genre AND r.category=f.category
                WHERE f.is_primary=1 AND coalesce(a.played,0)=0 AND f.title NOT GLOB '###*###' AND $eligible
                ORDER BY CASE
                    WHEN f._id IN (SELECT film_id FROM matching_facets) OR (f.genre<>'' AND f.genre IN (SELECT genre FROM tastes)) THEN -1000000
                    WHEN r.depth IS NOT NULL THEN -r.depth
                    WHEN f.category<>0 AND f.category IN (SELECT category FROM tastes) THEN 1
                    ELSE 2 END, f._id LIMIT 8""")
            discover = if (imported) quickFilters(null, Category.ALL, "", limit = 8) else emptyList()
            homeCache = HomeCacheValue(cacheKey, recommendations, discover)
        }
        val continueWatching = titles("""SELECT ${Title.directColumns} FROM activity a JOIN visible_film f ON f.url=a.url AND f.is_primary=1
            JOIN source s ON s.id=f.source
            WHERE a.duration_ms>0 AND a.position_ms>=10000 AND a.position_ms < a.duration_ms * 0.92 AND $eligible
            ORDER BY a.played DESC, f._id LIMIT 10""")
        val recentMovies = if (imported) titles("""SELECT ${Title.directColumns} FROM visible_film f JOIN source s ON s.id=f.source
            LEFT JOIN activity a ON a.url=f.url
            WHERE f.is_primary=1 AND f.category=${Category.MOVIES.code} AND f.title NOT GLOB '###*###' AND $eligible
            ORDER BY f.added DESC, f.year DESC, f._id DESC LIMIT 10""") else emptyList()
        val recentSeries = if (imported) titles("""SELECT ${Title.directColumns} FROM visible_film f JOIN source s ON s.id=f.source
            LEFT JOIN activity a ON a.url=f.url
            WHERE f.is_primary=1 AND f.category=${Category.SERIES.code} AND f.title NOT GLOB '###*###' AND $eligible
            ORDER BY f.added DESC, f.year DESC, f._id DESC LIMIT 10""") else emptyList()
        val favorites = titles("""SELECT ${Title.directColumns} FROM activity a JOIN visible_film f ON f.url=a.url AND f.is_primary=1
            JOIN source s ON s.id=f.source WHERE a.favorite=1 AND $eligible
            ORDER BY a.played DESC, f.title COLLATE NOCASE LIMIT 10""")
        return HomeFeed(recent, recommendations, discover, continueWatching, recentMovies, recentSeries, favorites)
    }

    fun quickFilters(
        sourceId: Long?,
        category: Category,
        currentGroup: String,
        limit: Int = 10
    ): List<QuickFilter> {
        val db = readableDatabase
        val filter = buildString {
            if (sourceId != null) append(" AND f.source=?")
            if (category != Category.ALL) append(" AND f.category=?")
        }
        val baseArgs = listOfNotNull(
            sourceId?.toString(),
            category.code.toString().takeIf { category != Category.ALL }
        )
        val counts = linkedMapOf<String, Int>()
        val groupClause = if (currentGroup.isEmpty()) "" else " AND (f.genre=? OR instr(f.genre,?)=1)"
        val groupArgs = if (currentGroup.isEmpty()) emptyList() else listOf(currentGroup, "$currentGroup › ")
        db.rawQuery(
            "SELECT f.genre, count(*) FROM visible_film f WHERE f.genre<>'' $filter $groupClause GROUP BY f.genre",
            (baseArgs + groupArgs).toTypedArray()
        ).use { rows ->
            while (rows.moveToNext()) {
                val g = rows.getString(0)
                counts[g] = (counts[g] ?: 0) + rows.getInt(1)
            }
        }
        val facetClause = if (currentGroup.isEmpty()) {
            " AND x.path NOT LIKE 'Distribution › %' AND x.path NOT LIKE 'Réalisation › %'"
        } else {
            " AND (x.path=? OR instr(x.path,?)=1)"
        }
        db.rawQuery(
            "SELECT x.path, count(*) FROM facet x JOIN visible_film f ON f._id=x.film_id WHERE 1=1 $filter $facetClause GROUP BY x.path",
            (baseArgs + groupArgs).toTypedArray()
        ).use { rows ->
            while (rows.moveToNext()) {
                val p = rows.getString(0)
                counts[p] = (counts[p] ?: 0) + rows.getInt(1)
            }
        }
        return SearchEngine.discoverFilters(counts, currentGroup, limit)
    }

    fun facetsForTitle(url: String, sourceId: Long? = null): List<String> {
        val db = readableDatabase
        val key = XtreamUrl.redact(url)
        val sourceClause = if (sourceId != null) " AND f.source=?" else ""
        val args = listOfNotNull(key, sourceId?.toString()).toTypedArray()
        val found = linkedSetOf<String>()
        db.rawQuery("SELECT DISTINCT f.genre FROM visible_film f WHERE f.url=? AND f.genre<>''$sourceClause", args).use { rows ->
            while (rows.moveToNext()) found.add(rows.getString(0))
        }
        db.rawQuery(
            "SELECT DISTINCT x.path FROM facet x JOIN visible_film f ON f._id=x.film_id WHERE f.url=?$sourceClause ORDER BY x.path COLLATE NOCASE LIMIT 16",
            args
        ).use { rows ->
            while (rows.moveToNext()) found.add(rows.getString(0))
        }
        return found.toList()
    }

    fun cachedInfo(url: String): TitleDetails? = readableDatabase.rawQuery(
        "SELECT plot, genres, director, cast_names, year, rating, duration, trailer FROM title_info WHERE url=?",
        arrayOf(XtreamUrl.redact(url))
    ).use { c ->
        if (!c.moveToFirst()) return@use null
        TitleDetails(
            plot = if (c.isNull(0)) null else c.getString(0),
            genres = if (c.isNull(1)) null else c.getString(1),
            director = if (c.isNull(2)) null else c.getString(2),
            cast = if (c.isNull(3)) null else c.getString(3),
            year = if (c.isNull(4)) null else c.getString(4),
            rating = if (c.isNull(5)) null else c.getString(5),
            duration = if (c.isNull(6)) null else c.getString(6),
            trailer = if (c.isNull(7)) null else c.getString(7),
            remoteLoaded = true
        )
    }

    fun saveInfo(url: String, details: TitleDetails) = transaction { db ->
        db.compileStatement(
            """INSERT OR REPLACE INTO title_info(url, plot, genres, director, cast_names, year, rating, duration, trailer, updated_at)
               VALUES(?,?,?,?,?,?,?,?,?,?)"""
        ).use { stmt ->
            stmt.bindString(1, XtreamUrl.redact(url))
            if (details.plot == null) stmt.bindNull(2) else stmt.bindString(2, details.plot)
            if (details.genres == null) stmt.bindNull(3) else stmt.bindString(3, details.genres)
            if (details.director == null) stmt.bindNull(4) else stmt.bindString(4, details.director)
            if (details.cast == null) stmt.bindNull(5) else stmt.bindString(5, details.cast)
            if (details.year == null) stmt.bindNull(6) else stmt.bindString(6, details.year)
            if (details.rating == null) stmt.bindNull(7) else stmt.bindString(7, details.rating)
            if (details.duration == null) stmt.bindNull(8) else stmt.bindString(8, details.duration)
            if (details.trailer == null) stmt.bindNull(9) else stmt.bindString(9, details.trailer)
            stmt.bindLong(10, System.currentTimeMillis())
            stmt.executeInsert()
        }
    }

    fun similarTitles(item: Title, limit: Int = 8): List<Title> {
        val db = readableDatabase
        val key = XtreamUrl.redact(item.url)
        val sql = """WITH item_facets AS (
                SELECT DISTINCT x.path FROM facet x JOIN visible_film f ON f._id=x.film_id
                WHERE f.url=? AND x.path NOT LIKE 'Années › %' AND x.path NOT LIKE 'Éditions annoncées › %'
            )
            SELECT ${Title.directColumns} FROM visible_film f
            JOIN source s ON s.id=f.source
            LEFT JOIN activity a ON a.url=f.url
            WHERE f.is_primary=1 AND f.url<>? AND f.category=? AND f.title NOT GLOB '###*###'
            AND (
                f.genre=? OR EXISTS (
                    SELECT 1 FROM facet x WHERE x.film_id=f._id AND x.path IN (SELECT path FROM item_facets)
                )
            )
            ORDER BY (
                SELECT count(*) FROM facet x WHERE x.film_id=f._id AND x.path IN (SELECT path FROM item_facets)
            ) DESC, f.rating DESC, f.year DESC, f._id
            LIMIT ?"""
        return db.rawQuery(
            sql,
            arrayOf(key, key, item.category.code.toString(), item.group, limit.toString())
        ).use { rows ->
            buildList { while (rows.moveToNext()) add(Title.read(rows)) }
        }
    }

    fun liveChannelsFor(item: Title, limit: Int = 120, favoritesOnly: Boolean = false): List<Title> {
        val db = readableDatabase
        if (limit <= 0) return emptyList()
        if (favoritesOnly) {
            return list(Page.FAVORITES, category = Category.LIVE).use { rows ->
                val urlColumn = rows.getColumnIndexOrThrow("url")
                while (rows.moveToNext() && rows.getString(urlColumn) != item.url) { /* locate current channel */ }
                val start = (rows.position - limit / 2).coerceIn(0, (rows.count - limit).coerceAtLeast(0))
                rows.moveToPosition(start - 1)
                buildList { while (size < limit && rows.moveToNext()) add(Title.read(rows)) }
            }
        }
        val groupFilter = if (item.group.isBlank()) "" else " AND f.genre=?"
        val args = mutableListOf(Category.LIVE.code.toString())
        if (item.group.isNotBlank()) args.add(item.group)
        val pool = "f.is_primary=1 AND f.category=?$groupFilter"
        // Locate the selected channel in provider order without materializing the entire group.
        val before = db.rawQuery(
            """SELECT count(*) FROM visible_film f JOIN visible_film target ON target.is_primary=1 AND target.url=?
               WHERE $pool AND (f.source>target.source OR
               (f.source=target.source AND f._id<target._id))""", (listOf(item.url) + args).toTypedArray()
        ).use { it.moveToFirst(); it.getLong(0) }
        val offset = (before - limit / 2).coerceAtLeast(0)
        val sql = """SELECT ${Title.directColumns} FROM visible_film f JOIN source s ON s.id=f.source
            LEFT JOIN activity a ON a.url=f.url
            WHERE $pool
            ORDER BY f.source DESC, f._id LIMIT ? OFFSET ?"""
        return db.rawQuery(sql, (args + listOf(limit.toString(), offset.toString())).toTypedArray()).use { rows ->
            buildList { while (rows.moveToNext()) add(Title.read(rows)) }
        }
    }

    fun sourceCounts(): Map<Long, Long> = readableDatabase.rawQuery(
        "SELECT source,count(*) FROM visible_film GROUP BY source", null
    ).use { rows ->
        buildMap { while (rows.moveToNext()) put(rows.getLong(0), rows.getLong(1)) }
    }

    fun sourceCategories(): Map<Long, Set<Int>> = readableDatabase.rawQuery(
        "SELECT DISTINCT source, category FROM film WHERE category > 0", null
    ).use { rows ->
        val map = mutableMapOf<Long, MutableSet<Int>>()
        while (rows.moveToNext()) {
            map.getOrPut(rows.getLong(0)) { linkedSetOf() }.add(rows.getInt(1))
        }
        map
    }

    fun channelActivity(urls: List<String>): Map<String, ChannelActivity> = buildMap {
        for (batch in urls.chunked(400)) {
            val marks = batch.joinToString(",") { "?" }
            readableDatabase.rawQuery("SELECT url,favorite,played FROM activity WHERE url IN ($marks)",
                batch.toTypedArray()).use { rows ->
                while (rows.moveToNext()) put(rows.getString(0), ChannelActivity(rows.getInt(1) != 0, rows.getLong(2)))
            }
        }
    }

    fun titleByUrl(url: String): Title? {
        val key = XtreamUrl.redact(url)
        return readableDatabase.rawQuery(
            """SELECT ${Title.directColumns} FROM visible_film f
               JOIN source s ON s.id=f.source
               LEFT JOIN activity a ON a.url=f.url
               WHERE f.url=? ORDER BY f.is_primary DESC, s.id DESC LIMIT 1""",
            arrayOf(key)
        ).use { c -> if (c.moveToFirst()) Title.read(c) else null }
    }

    fun rawProgress(url: String): Pair<Long, Long>? = readableDatabase.rawQuery(
        "SELECT position_ms, duration_ms FROM activity WHERE url=?",
        arrayOf(XtreamUrl.redact(url))
    ).use { c ->
        if (!c.moveToFirst()) return@use null
        val pos = c.getLong(0)
        val dur = c.getLong(1)
        if (dur > 0L) pos to dur else null
    }

    fun saveEpisodeProgress(
        seriesUrl: String,
        episodeUrl: String,
        episodeTitle: String,
        season: Long,
        episodeNum: Int,
        positionMs: Long,
        durationMs: Long
    ) {
        if (durationMs <= 0L) return
        val watched = positionMs >= durationMs * 0.92
        if (!watched && positionMs < 10_000L) return
        val sKey = XtreamUrl.redact(seriesUrl)
        val eKey = XtreamUrl.redact(episodeUrl)
        transaction { db ->
            writeProgress(db, sKey, positionMs, durationMs)
            writeProgress(db, eKey, positionMs, durationMs)
            db.compileStatement(
                """INSERT OR REPLACE INTO episode_progress
                   (series_url, episode_url, episode_title, season, episode_num, position_ms, duration_ms, watched, updated_at)
                   VALUES(?,?,?,?,?,?,?,?,?)"""
            ).use { stmt ->
                stmt.bindString(1, sKey)
                stmt.bindString(2, eKey)
                stmt.bindString(3, episodeTitle)
                stmt.bindLong(4, season)
                stmt.bindLong(5, episodeNum.toLong())
                stmt.bindLong(6, if (watched) 0L else positionMs)
                stmt.bindLong(7, durationMs)
                stmt.bindLong(8, if (watched) 1L else 0L)
                stmt.bindLong(9, System.currentTimeMillis())
                stmt.executeInsert()
            }
        }
    }

    fun episodeProgressForSeries(seriesUrl: String): Map<String, EpisodeProgress> =
        readableDatabase.rawQuery(
            """SELECT series_url, episode_url, episode_title, season, episode_num, position_ms, duration_ms, watched
               FROM episode_progress WHERE series_url=? ORDER BY watched ASC, updated_at DESC""",
            arrayOf(XtreamUrl.redact(seriesUrl))
        ).use { c ->
            val out = mutableMapOf<String, EpisodeProgress>()
            while (c.moveToNext()) {
                val ep = EpisodeProgress(
                    seriesUrl = c.getString(0),
                    episodeUrl = c.getString(1),
                    episodeTitle = c.getString(2),
                    season = c.getLong(3),
                    episodeNum = c.getInt(4),
                    positionMs = c.getLong(5),
                    durationMs = c.getLong(6),
                    watched = c.getInt(7) != 0
                )
                out[ep.episodeUrl] = ep
            }
            out
        }

    fun lastEpisodeForSeries(seriesUrl: String): EpisodeProgress? =
        readableDatabase.rawQuery(
            """SELECT series_url, episode_url, episode_title, season, episode_num, position_ms, duration_ms, watched
               FROM episode_progress WHERE series_url=? ORDER BY updated_at DESC LIMIT 1""",
            arrayOf(XtreamUrl.redact(seriesUrl))
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            EpisodeProgress(
                seriesUrl = c.getString(0),
                episodeUrl = c.getString(1),
                episodeTitle = c.getString(2),
                season = c.getLong(3),
                episodeNum = c.getInt(4),
                positionMs = c.getLong(5),
                durationMs = c.getLong(6),
                watched = c.getInt(7) != 0
            )
        }

    fun saveSeriesTracks(seriesUrl: String, audioLang: String?, subtitleLang: String?) {
        if (seriesUrl.isBlank()) return
        val key = XtreamUrl.redact(seriesUrl)
        transaction { db ->
            val current = seriesTracks(key)
            val audio = audioLang ?: current?.audioLang
            val sub = subtitleLang ?: current?.subtitleLang
            db.compileStatement(
                "INSERT OR REPLACE INTO series_tracks(series_url, audio_lang, subtitle_lang) VALUES(?,?,?)"
            ).use { stmt ->
                stmt.bindString(1, key)
                if (audio == null) stmt.bindNull(2) else stmt.bindString(2, audio)
                if (sub == null) stmt.bindNull(3) else stmt.bindString(3, sub)
                stmt.executeInsert()
            }
        }
    }

    fun seriesTracks(seriesUrl: String): SeriesTrackPrefs? =
        readableDatabase.rawQuery(
            "SELECT audio_lang, subtitle_lang FROM series_tracks WHERE series_url=?",
            arrayOf(XtreamUrl.redact(seriesUrl))
        ).use { c ->
            if (!c.moveToFirst()) return@use null
            SeriesTrackPrefs(
                audioLang = if (c.isNull(0)) null else c.getString(0),
                subtitleLang = if (c.isNull(1)) null else c.getString(1)
            )
        }

    fun sourceLoginForUrl(url: String): String? {
        if (!scopeLoginsLoaded) refreshScopeLogins()
        XtreamUrl.scopeKey(url)?.let { scope ->
            scopeLogins[scope]?.let { return it }
        }
        val key = XtreamUrl.redact(url)
        return readableDatabase.rawQuery(
            "SELECT s.uri FROM visible_film f JOIN source s ON s.id=f.source WHERE f.url=? AND s.kind='xtream' LIMIT 1",
            arrayOf(key)
        ).use { c ->
            if (c.moveToFirst()) Vault.unprotectLocal(c.getString(0)) else null
        }
    }

    fun resolveUrl(url: String): String =
        if (!XtreamUrl.isLogical(url)) url else XtreamUrl.resolve(url, sourceLoginForUrl(url))

    fun groups(sourceId: Long?, category: Category): List<String> {
        val filter = buildString {
            if (sourceId != null) append(" AND source=?")
            if (category != Category.ALL) append(" AND category=?")
        }
        val args = listOfNotNull(sourceId?.toString(), category.code.toString().takeIf { category != Category.ALL })
        return readableDatabase.rawQuery(
            "SELECT genre FROM visible_film WHERE genre<>'' $filter UNION SELECT path FROM facet JOIN visible_film ON film_id=_id WHERE 1=1 $filter ORDER BY 1 COLLATE NOCASE", (args + args).toTypedArray()
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
    }

    fun sources(): List<Source> = readableDatabase.rawQuery(
        "SELECT uri,name,kind,id,etag,last_modified,synced_at FROM source WHERE kind<>'edition' ORDER BY id DESC", null
    ).use { c -> buildList {
        while (c.moveToNext()) {
            add(
                Source(
                    Uri.parse(Vault.unprotectLocal(c.getString(0))),
                    c.getString(1),
                    c.getString(2),
                    c.getLong(3),
                    if (c.isNull(4)) null else c.getString(4),
                    if (c.isNull(5)) null else c.getString(5),
                    c.getLong(6)
                )
            )
        }
    } }

    fun staleSources(maxAgeMs: Long = 24L * 3600L * 1000L): List<Source> {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        return sources().filter { it.refreshable && it.syncedAt > 0L && it.syncedAt < cutoff }
    }

    fun pruneStaleCaches(maxAgeMs: Long = 30L * 24L * 3600L * 1000L) = transaction { db ->
        val cutoff = System.currentTimeMillis() - maxAgeMs
        db.execSQL("DELETE FROM title_info WHERE updated_at > 0 AND updated_at < ?", arrayOf<Any>(cutoff))
    }

    fun remove(source: Source) = transaction { db ->
        if (source.id > 0) {
            db.delete("source", "id=? AND kind<>'edition'", arrayOf(source.id.toString()))
        } else {
            findSourceId(db, source.uri.toString())?.let { sid ->
                db.delete("source", "id=? AND kind<>'edition'", arrayOf(sid.toString()))
            }
        }
        recomputePrimaryFlags(db)
        db.execSQL("DELETE FROM activity WHERE NOT EXISTS (SELECT 1 FROM film WHERE film.url=activity.url)")
        catalogVersion.incrementAndGet()
        refreshScopeLogins(db)
    }

    fun toggle(url: String) = transaction { db ->
        val key = XtreamUrl.redact(url)
        db.execSQL("INSERT OR IGNORE INTO activity(url) SELECT url FROM film WHERE url=? LIMIT 1", arrayOf(key))
        db.execSQL("UPDATE activity SET favorite=1-favorite WHERE url=?", arrayOf(key))
        db.delete("collection_item", "name='#pins' AND url=?", arrayOf(key))
    }

    fun clearHistory() = transaction { db ->
        db.execSQL("DELETE FROM activity WHERE played>0 AND favorite=0")
        db.execSQL("UPDATE activity SET played=0, position_ms=0, duration_ms=0 WHERE played>0 OR position_ms>0")
    }

    fun resetProgress(url: String) = transaction { db ->
        db.execSQL("UPDATE activity SET position_ms=0, duration_ms=0 WHERE url=?", arrayOf(XtreamUrl.redact(url)))
    }

    fun played(url: String) = transaction { db ->
        val key = XtreamUrl.redact(url)
        db.execSQL("INSERT OR IGNORE INTO activity(url) SELECT url FROM film WHERE url=? LIMIT 1", arrayOf(key))
        db.execSQL("UPDATE activity SET played=? WHERE url=?", arrayOf<Any>(System.currentTimeMillis(), key))
        db.execSQL("""UPDATE activity SET played=0 WHERE played>0 AND url NOT IN
            (SELECT url FROM activity ORDER BY played DESC LIMIT 40)""")
    }

    fun savedPosition(url: String): Int = readableDatabase.rawQuery(
        "SELECT position_ms, duration_ms FROM activity WHERE url=?", arrayOf(XtreamUrl.redact(url))
    ).use { c ->
        if (!c.moveToFirst()) return@use 0
        val pos = c.getLong(0)
        val dur = c.getLong(1)
        if (dur > 0 && pos >= 10_000 && pos < dur * 0.92) pos.toInt() else 0
    }

    fun saveProgress(url: String, positionMs: Int, durationMs: Int) {
        if (durationMs <= 0 || (positionMs < 10_000 && positionMs < durationMs * 0.92)) return
        val key = XtreamUrl.redact(url)
        transaction { db -> writeProgress(db, key, positionMs.toLong(), durationMs.toLong()) }
    }

    private fun writeProgress(db: SQLiteDatabase, key: String, position: Long, duration: Long) {
        if (position >= duration * 0.92) {
            db.execSQL("UPDATE activity SET position_ms=0, duration_ms=0 WHERE url=?", arrayOf(key))
        } else {
            db.execSQL("INSERT OR IGNORE INTO activity(url) VALUES(?)", arrayOf(key))
            db.execSQL("UPDATE activity SET position_ms=?, duration_ms=? WHERE url=?",
                arrayOf<Any>(position, duration, key))
        }
    }

    fun exportBackup(passphrase: String, preferences: BackupPreferences): ByteArray {
        val db = readableDatabase
        val sourceList = sources().filter { it.refreshable }.map {
            BackupSource(it.uri.toString(), it.name, it.kind)
        }
        val favList = db.rawQuery("SELECT url FROM activity WHERE favorite=1", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        val recList = db.rawQuery("SELECT url FROM activity WHERE played>0 ORDER BY played DESC LIMIT 40", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        val progList = db.rawQuery("SELECT url, position_ms, duration_ms FROM activity WHERE position_ms>=10000 AND duration_ms>0", null).use { c ->
            buildList { while (c.moveToNext()) add(BackupProgress(c.getString(0), c.getLong(1), c.getLong(2))) }
        }
        val epList = db.rawQuery(
            "SELECT series_url, episode_url, episode_title, season, episode_num, position_ms, duration_ms, watched FROM episode_progress",
            null
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        BackupEpisodeProgress(
                            seriesUrl = c.getString(0),
                            episodeUrl = c.getString(1),
                            episodeTitle = c.getString(2),
                            season = c.getLong(3),
                            episodeNum = c.getInt(4),
                            positionMs = c.getLong(5),
                            durationMs = c.getLong(6),
                            watched = c.getInt(7) != 0
                        )
                    )
                }
            }
        }
        val trackList = db.rawQuery("SELECT series_url, audio_lang, subtitle_lang FROM series_tracks", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        BackupSeriesTrack(
                            seriesUrl = c.getString(0),
                            audioLang = if (c.isNull(1)) null else c.getString(1),
                            subtitleLang = if (c.isNull(2)) null else c.getString(2)
                        )
                    )
                }
            }
        }
        return Vault.encryptBackup(
            BackupPayload(sourceList, favList, recList, progList, preferences, epList, trackList),
            passphrase
        )
    }

    fun restoreActivityFromBackup(payload: BackupPayload) = transaction { db ->
        for (url in payload.favorites) {
            val key = XtreamUrl.redact(url)
            db.execSQL("INSERT OR IGNORE INTO activity(url) VALUES(?)", arrayOf(key))
            db.execSQL("UPDATE activity SET favorite=1 WHERE url=?", arrayOf(key))
        }
        val now = System.currentTimeMillis()
        payload.recent.forEachIndexed { index, url ->
            val key = XtreamUrl.redact(url)
            db.execSQL("INSERT OR IGNORE INTO activity(url) VALUES(?)", arrayOf(key))
            db.execSQL("UPDATE activity SET played=max(played, ?) WHERE url=?",
                arrayOf<Any>(now - index * 1000L, key))
        }
        for (p in payload.progress) {
            if (p.durationMs > 0 && p.positionMs >= 10_000 && p.positionMs < p.durationMs * 0.92) {
                val key = XtreamUrl.redact(p.url)
                db.execSQL("INSERT OR IGNORE INTO activity(url) VALUES(?)", arrayOf(key))
                db.execSQL("UPDATE activity SET position_ms=?, duration_ms=? WHERE url=?",
                    arrayOf<Any>(p.positionMs, p.durationMs, key))
            }
        }
        if (payload.episodeProgress.isNotEmpty()) {
            db.compileStatement(
                """INSERT OR REPLACE INTO episode_progress
                   (series_url, episode_url, episode_title, season, episode_num, position_ms, duration_ms, watched, updated_at)
                   VALUES(?,?,?,?,?,?,?,?,?)"""
            ).use { stmt ->
                for (ep in payload.episodeProgress) {
                    stmt.bindString(1, XtreamUrl.redact(ep.seriesUrl))
                    stmt.bindString(2, XtreamUrl.redact(ep.episodeUrl))
                    stmt.bindString(3, ep.episodeTitle)
                    stmt.bindLong(4, ep.season)
                    stmt.bindLong(5, ep.episodeNum.toLong())
                    stmt.bindLong(6, ep.positionMs)
                    stmt.bindLong(7, ep.durationMs)
                    stmt.bindLong(8, if (ep.watched) 1L else 0L)
                    stmt.bindLong(9, now)
                    stmt.executeInsert()
                }
            }
        }
        if (payload.seriesTracks.isNotEmpty()) {
            db.compileStatement(
                "INSERT OR REPLACE INTO series_tracks(series_url, audio_lang, subtitle_lang) VALUES(?,?,?)"
            ).use { stmt ->
                for (st in payload.seriesTracks) {
                    stmt.bindString(1, XtreamUrl.redact(st.seriesUrl))
                    if (st.audioLang == null) stmt.bindNull(2) else stmt.bindString(2, st.audioLang)
                    if (st.subtitleLang == null) stmt.bindNull(3) else stmt.bindString(3, st.subtitleLang)
                    stmt.executeInsert()
                }
            }
        }
    }
}
