package app.trame.player

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import java.util.concurrent.Executors

internal data class Source(val uri: Uri, val name: String, val kind: String, val id: Long = 0) {
    val refreshable get() = kind == "playlist" || kind == "xtream"
}

internal data class Title(
    val url: String, val name: String, val group: String, val source: String, val favorite: Boolean,
    val episodes: Boolean, val xtream: Boolean, val category: Category, val poster: String?,
    val progress: Float = 0f,
    val remainingMs: Long = 0L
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
        const val columns = """min(f._id) AS _id, f.url, f.title, f.genre, s.name, coalesce(a.favorite,0),
            max(f.episodes), max(s.kind='xtream'), f.category, max(f.poster),
            coalesce(a.position_ms,0), coalesce(a.duration_ms,0)"""

        fun read(c: Cursor): Title {
            val posMs = c.getLong(10)
            val durMs = c.getLong(11)
            val progress = if (durMs > 0 && posMs >= 10_000 && posMs < durMs * 0.92) {
                (posMs.toFloat() / durMs).coerceIn(0f, 1f)
            } else 0f
            val leftMs = if (progress > 0f && durMs > posMs) durMs - posMs else 0L
            val cleanTitle = c.getString(2).replace('\n', ' ').replace('\r', ' ').trim()
            val cleanGroup = c.getString(3).replace('\n', ' ').replace('\r', ' ').trim()
            return Title(
                c.getString(1), cleanTitle, cleanGroup, c.getString(4), c.getInt(5) != 0,
                c.getInt(6) != 0, c.getInt(7) != 0,
                Category.entries.find { it.code == c.getInt(8) } ?: Category.ALL, c.getString(9),
                progress, leftMs
            )
        }
    }
}

internal data class HomeFeed(
    val recent: List<Title>,
    val recommendations: List<Title>,
    val discover: List<QuickFilter> = emptyList()
)

internal class Library private constructor(private val app: Context) :
    SQLiteOpenHelper(app, "library.db", null, 9) {
    companion object {
        val writes = Executors.newSingleThreadExecutor()
        private var instance: Library? = null
        @Synchronized fun open(context: Context): Library =
            instance ?: Library(context.applicationContext).also { instance = it }
    }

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
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE source (id INTEGER PRIMARY KEY, uri TEXT UNIQUE, name TEXT NOT NULL,
            kind TEXT NOT NULL, poster_pending INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE film (_id INTEGER PRIMARY KEY, source INTEGER NOT NULL REFERENCES source(id) ON DELETE CASCADE,
            url TEXT NOT NULL, title TEXT NOT NULL, genre TEXT NOT NULL, episodes INTEGER NOT NULL DEFAULT 0, category INTEGER NOT NULL DEFAULT 0, poster TEXT, UNIQUE(source,url))""")
        createFacets(db)
        db.execSQL("CREATE INDEX film_url ON film(url)")
        db.execSQL("CREATE TABLE activity (url TEXT PRIMARY KEY, favorite INTEGER DEFAULT 0, played INTEGER DEFAULT 0, position_ms INTEGER NOT NULL DEFAULT 0, duration_ms INTEGER NOT NULL DEFAULT 0)")
        createIndexesAndSearch(db)
        db.execSQL("INSERT INTO source(id,uri,name,kind) VALUES(1,'editions','Éditions Trame','edition')")
        for (edition in editions) {
            db.execSQL("INSERT INTO film(source,url,title,genre,category) VALUES(1,?,?,'Études de mouvement',?)",
                arrayOf<Any>(edition.url, edition.title, Category.MOVIES.code))
        }
        rebuildSearchIndex(db)
    }

    private fun createIndexesAndSearch(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS film_source_cat_genre ON film(source, category, genre)")
        db.execSQL("CREATE INDEX IF NOT EXISTS film_cat_genre ON film(category, genre)")
        try {
            db.execSQL("DROP TRIGGER IF EXISTS film_fts_delete")
            db.execSQL("DROP TABLE IF EXISTS film_fts")
            db.execSQL("CREATE VIRTUAL TABLE film_fts USING fts5(title, taxonomy, facets, tokenize='unicode61 remove_diacritics 2')")
            db.execSQL("CREATE TRIGGER film_fts_delete AFTER DELETE ON film BEGIN DELETE FROM film_fts WHERE rowid=old._id; END")
        } catch (_: Exception) {
            // Custom ROMs without FTS5 fall back to multi-token LIKE queries.
        }
    }

    private fun hasFts(db: SQLiteDatabase): Boolean =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='film_fts'", null).use { it.moveToFirst() }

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

    fun load(source: Source): Long {
        if (source.kind == "media") return replace(source) { sink ->
            sink.item(source.uri.toString(), source.name, "", mediaCategory(source.uri), false, null, "")
        }
        return Catalog.withRows(app, source) { rows -> replace(source, rows) }
    }

    private fun findSourceId(db: SQLiteDatabase, plainUri: String): Long? =
        db.rawQuery("SELECT id, uri FROM source", null).use { rows ->
            while (rows.moveToNext()) {
                if (Vault.unprotectLocal(rows.getString(1)) == plainUri) return@use rows.getLong(0)
            }
            null
        }

    private fun replace(source: Source, rows: MediaRows) = transaction { db ->
        val plainUri = source.uri.toString()
        val existingId = findSourceId(db, plainUri)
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
        db.execSQL("DELETE FROM film WHERE source=?", arrayOf(id))
        val ftsInsert = if (hasFts(db)) {
            db.compileStatement("INSERT OR REPLACE INTO film_fts(rowid,title,taxonomy,facets) VALUES(?,?,?,?)")
        } else null
        try {
            db.compileStatement("INSERT OR IGNORE INTO film(source,url,title,genre,episodes,category,poster) VALUES(?,?,?,?,?,?,?)").use { insert ->
                insert.bindLong(1, id)
                var any = false
                val add = object : MediaSink {
                    override fun reset() {
                        db.execSQL("DELETE FROM film WHERE source=?", arrayOf(id))
                        any = false
                    }
                    override fun item(url: String, title: String, group: String, category: Int, opensEpisodes: Boolean, poster: String?, facets: String) {
                        insert.bindString(2, url)
                        insert.bindString(3, title)
                        insert.bindString(4, group)
                        insert.bindLong(5, if (opensEpisodes) 1 else 0)
                        insert.bindLong(6, category.toLong())
                        if (poster == null) insert.bindNull(7) else insert.bindString(7, poster)
                        val filmId = insert.executeInsert()
                        if (filmId >= 0) {
                            if (facets.isNotEmpty()) {
                                for (path in facets.lineSequence().filter { it.isNotBlank() }) {
                                    db.execSQL("INSERT OR IGNORE INTO facet(film_id,path) VALUES(?,?)", arrayOf<Any>(filmId, path))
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
            ftsInsert?.close()
        }
        db.execSQL("DELETE FROM activity WHERE NOT EXISTS (SELECT 1 FROM film WHERE film.url=activity.url)")
        db.execSQL("UPDATE source SET kind=?,name=?,poster_pending=0 WHERE id=?", arrayOf<Any>(source.kind, source.name, id))
        id
    }

    fun pendingPosters(): List<Source> = readableDatabase.rawQuery(
        "SELECT uri,name,kind,id FROM source WHERE poster_pending=1 ORDER BY id DESC", null
    ).use { rows -> buildList {
        while (rows.moveToNext()) {
            add(Source(Uri.parse(Vault.unprotectLocal(rows.getString(0))), rows.getString(1), rows.getString(2), rows.getLong(3)))
        }
    } }

    fun recoverPosters(source: Source) = Catalog.withRows(app, source) { rows ->
        transaction { db ->
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            // A refresh or removal can finish while the catalogue is downloading.
            val args = arrayOf(source.id.toString())
            val pending = db.rawQuery("SELECT 1 FROM source WHERE id=? AND poster_pending=1", args)
                .use { it.moveToFirst() }
            if (!pending) return@transaction
            db.compileStatement("UPDATE film SET poster=? WHERE source=? AND url=?").use { update ->
                update.bindLong(2, source.id)
                rows(object : MediaSink {
                    override fun reset() {
                        db.execSQL("UPDATE film SET poster=NULL WHERE source=?", arrayOf(source.id))
                    }
                    override fun item(url: String, title: String, group: String, category: Int, opensEpisodes: Boolean, poster: String?, facets: String) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        if (poster == null) return
                        update.bindString(1, poster)
                        update.bindString(3, url)
                        update.executeUpdateDelete()
                    }
                })
            }
            db.execSQL("UPDATE source SET poster_pending=0 WHERE id=?", arrayOf(source.id))
        }
    }

    fun list(page: Page, text: String = "", sourceId: Long? = null, category: Category = Category.ALL,
             group: String = ""): Cursor {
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
        if (ftsMatch != null) {
            val sort = if (page == Page.RECENT) "a.played DESC" else "min(m.score), _id"
            val sql = """WITH matched AS (
                    SELECT rowid AS film_id, bm25(film_fts, 10.0, 3.5, 2.0) AS score
                    FROM film_fts WHERE film_fts MATCH ?
                )
                SELECT ${Title.columns} FROM matched m
                JOIN film f ON f._id=m.film_id
                JOIN source s ON s.id=f.source
                LEFT JOIN activity a ON a.url=f.url
                $where GROUP BY f.url ORDER BY $sort"""
            return db.rawQuery(sql, (listOf(ftsMatch) + args).toTypedArray())
        }
        val sort = if (page == Page.RECENT) "a.played DESC" else "s.id DESC, _id"
        val sql = """SELECT ${Title.columns} FROM film f JOIN source s ON s.id=f.source LEFT JOIN activity a ON a.url=f.url
            $where GROUP BY f.url ORDER BY $sort"""
        return db.rawQuery(sql, args.toTypedArray())
    }

    fun home(): HomeFeed {
        val db = readableDatabase
        val imported = db.rawQuery("""SELECT 1 FROM source s WHERE s.kind<>'edition'
            AND EXISTS (SELECT 1 FROM film f WHERE f.source=s.id) LIMIT 1""", null).use { it.moveToFirst() }
        val eligible = if (imported) "s.kind<>'edition'" else "s.kind='edition'"
        fun titles(sql: String): List<Title> = db.rawQuery(sql, null).use { rows ->
            buildList { while (rows.moveToNext()) add(Title.read(rows)) }
        }
        val recent = titles("""SELECT ${Title.columns} FROM activity a JOIN film f ON f.url=a.url
            JOIN source s ON s.id=f.source WHERE a.played>0 AND $eligible
            GROUP BY f.url ORDER BY a.played DESC, _id LIMIT 8""")
        val recommendations = titles("""WITH RECURSIVE tastes AS (
                SELECT f.genre, f.category FROM activity a JOIN film f ON f.url=a.url
                JOIN source s ON s.id=f.source WHERE (a.played>0 OR a.favorite=1) AND $eligible
            ), matching_facets AS (
                SELECT DISTINCT candidate.film_id FROM facet candidate JOIN (
                    SELECT DISTINCT x.path FROM activity a JOIN film f ON f.url=a.url
                    JOIN source s ON s.id=f.source JOIN facet x ON x.film_id=f._id
                    WHERE (a.played>0 OR a.favorite=1) AND $eligible AND x.path NOT LIKE 'Années › %'
                    AND x.path NOT LIKE 'Éditions annoncées › %'
                ) taste ON taste.path=candidate.path
            ), paths(genre,category,branch,rest,depth) AS (
                SELECT DISTINCT genre,category,'',genre,0 FROM film WHERE instr(genre,' › ')>0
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
            SELECT ${Title.columns} FROM film f JOIN source s ON s.id=f.source LEFT JOIN activity a ON a.url=f.url
            LEFT JOIN related r ON r.genre=f.genre AND r.category=f.category
            WHERE coalesce(a.played,0)=0 AND f.title NOT GLOB '###*###' AND $eligible GROUP BY f.url
            ORDER BY min(CASE
                WHEN f._id IN (SELECT film_id FROM matching_facets) OR (f.genre<>'' AND f.genre IN (SELECT genre FROM tastes)) THEN -1000000
                WHEN r.depth IS NOT NULL THEN -r.depth
                WHEN f.category<>0 AND f.category IN (SELECT category FROM tastes) THEN 1
                ELSE 2 END), _id LIMIT 8""")
        val discover = if (imported) quickFilters(null, Category.ALL, "", limit = 8) else emptyList()
        return HomeFeed(recent, recommendations, discover)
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
            "SELECT f.genre, count(*) FROM film f WHERE f.genre<>'' $filter $groupClause GROUP BY f.genre",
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
            "SELECT x.path, count(*) FROM facet x JOIN film f ON f._id=x.film_id WHERE 1=1 $filter $facetClause GROUP BY x.path",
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
        val sourceClause = if (sourceId != null) " AND f.source=?" else ""
        val args = listOfNotNull(url, sourceId?.toString()).toTypedArray()
        val found = linkedSetOf<String>()
        db.rawQuery("SELECT DISTINCT f.genre FROM film f WHERE f.url=? AND f.genre<>''$sourceClause", args).use { rows ->
            while (rows.moveToNext()) found.add(rows.getString(0))
        }
        db.rawQuery(
            "SELECT DISTINCT x.path FROM facet x JOIN film f ON f._id=x.film_id WHERE f.url=?$sourceClause ORDER BY x.path COLLATE NOCASE LIMIT 16",
            args
        ).use { rows ->
            while (rows.moveToNext()) found.add(rows.getString(0))
        }
        return found.toList()
    }

    fun groups(sourceId: Long?, category: Category): List<String> {
        val filter = buildString {
            if (sourceId != null) append(" AND source=?")
            if (category != Category.ALL) append(" AND category=?")
        }
        val args = listOfNotNull(sourceId?.toString(), category.code.toString().takeIf { category != Category.ALL })
        return readableDatabase.rawQuery(
            "SELECT genre FROM film WHERE genre<>'' $filter UNION SELECT path FROM facet JOIN film ON film_id=_id WHERE 1=1 $filter ORDER BY 1 COLLATE NOCASE", (args + args).toTypedArray()
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
    }

    fun sources(): List<Source> = readableDatabase.rawQuery(
        "SELECT uri,name,kind,id FROM source WHERE kind<>'edition' ORDER BY id DESC", null
    ).use { c -> buildList {
        while (c.moveToNext()) {
            add(Source(Uri.parse(Vault.unprotectLocal(c.getString(0))), c.getString(1), c.getString(2), c.getLong(3)))
        }
    } }

    fun remove(source: Source) = transaction { db ->
        if (source.id > 0) {
            db.delete("source", "id=? AND kind<>'edition'", arrayOf(source.id.toString()))
        } else {
            findSourceId(db, source.uri.toString())?.let { sid ->
                db.delete("source", "id=? AND kind<>'edition'", arrayOf(sid.toString()))
            }
        }
        db.execSQL("DELETE FROM activity WHERE NOT EXISTS (SELECT 1 FROM film WHERE film.url=activity.url)")
    }

    fun toggle(url: String) = transaction { db ->
        db.execSQL("INSERT OR IGNORE INTO activity(url) SELECT url FROM film WHERE url=? LIMIT 1", arrayOf(url))
        db.execSQL("UPDATE activity SET favorite=1-favorite WHERE url=?", arrayOf(url))
    }

    fun clearHistory() = transaction { db ->
        db.execSQL("DELETE FROM activity WHERE played>0 AND favorite=0")
        db.execSQL("UPDATE activity SET played=0, position_ms=0, duration_ms=0 WHERE played>0 OR position_ms>0")
    }

    fun resetProgress(url: String) = transaction { db ->
        db.execSQL("UPDATE activity SET position_ms=0, duration_ms=0 WHERE url=?", arrayOf(url))
    }

    fun played(url: String) = transaction { db ->
        db.execSQL("INSERT OR IGNORE INTO activity(url) SELECT url FROM film WHERE url=? LIMIT 1", arrayOf(url))
        db.execSQL("UPDATE activity SET played=? WHERE url=?", arrayOf<Any>(System.currentTimeMillis(), url))
        db.execSQL("""UPDATE activity SET played=0 WHERE played>0 AND url NOT IN
            (SELECT url FROM activity ORDER BY played DESC LIMIT 40)""")
    }

    fun savedPosition(url: String): Int = readableDatabase.rawQuery(
        "SELECT position_ms, duration_ms FROM activity WHERE url=?", arrayOf(url)
    ).use { c ->
        if (!c.moveToFirst()) return@use 0
        val pos = c.getLong(0)
        val dur = c.getLong(1)
        if (dur > 0 && pos >= 10_000 && pos < dur * 0.92) pos.toInt() else 0
    }

    fun saveProgress(url: String, positionMs: Int, durationMs: Int) {
        if (durationMs <= 0) return
        transaction { db ->
            db.execSQL("INSERT OR IGNORE INTO activity(url) VALUES(?)", arrayOf(url))
            if (positionMs >= durationMs * 0.92) {
                db.execSQL("UPDATE activity SET position_ms=0, duration_ms=0 WHERE url=?", arrayOf(url))
            } else if (positionMs >= 10_000) {
                db.execSQL("UPDATE activity SET position_ms=?, duration_ms=? WHERE url=?",
                    arrayOf<Any>(positionMs.toLong(), durationMs.toLong(), url))
            }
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
        return Vault.encryptBackup(BackupPayload(sourceList, favList, recList, progList, preferences), passphrase)
    }

    fun restoreActivityFromBackup(payload: BackupPayload) = transaction { db ->
        for (url in payload.favorites) {
            db.execSQL("INSERT OR IGNORE INTO activity(url) VALUES(?)", arrayOf(url))
            db.execSQL("UPDATE activity SET favorite=1 WHERE url=?", arrayOf(url))
        }
        val now = System.currentTimeMillis()
        payload.recent.forEachIndexed { index, url ->
            db.execSQL("INSERT OR IGNORE INTO activity(url) VALUES(?)", arrayOf(url))
            db.execSQL("UPDATE activity SET played=max(played, ?) WHERE url=?",
                arrayOf<Any>(now - index * 1000L, url))
        }
        for (p in payload.progress) {
            if (p.durationMs > 0 && p.positionMs >= 10_000 && p.positionMs < p.durationMs * 0.92) {
                db.execSQL("INSERT OR IGNORE INTO activity(url) VALUES(?)", arrayOf(p.url))
                db.execSQL("UPDATE activity SET position_ms=?, duration_ms=? WHERE url=?",
                    arrayOf<Any>(p.positionMs, p.durationMs, p.url))
            }
        }
    }
}
