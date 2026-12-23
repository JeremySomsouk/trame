package app.trame.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.RandomAccessFile
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject

internal open class SourceError(message: String) : IOException(tr(message))
private class HttpError(val status: Int) : SourceError(tr("Le serveur a répondu avec le code HTTP {0}.", status))
internal class NotModifiedException : IOException()
internal data class SyncMeta(val etag: String? = null, val lastModified: String? = null)

internal class CancelToken {
    @Volatile var cancelled: Boolean = false
        private set
    @Volatile private var connection: HttpURLConnection? = null

    fun attach(conn: HttpURLConnection) {
        connection = conn
        if (cancelled) runCatching { conn.disconnect() }
    }

    fun detach() {
        connection = null
    }

    fun cancel() {
        cancelled = true
        runCatching { connection?.disconnect() }
    }
}

internal data class Episode(
    val url: String,
    val title: String,
    val season: Long,
    val plot: String? = null,
    val duration: String? = null
)
internal data class SeriesBundle(val details: TitleDetails?, val episodes: List<Episode>)
internal typealias MediaRows = (MediaSink) -> Unit

internal object Catalog {
    private const val byteLimit = 2L * 1024 * 1024 * 1024
    private const val userAgent = "Trame/0.9"
    private fun tooLarge(): Nothing = throw SourceError(tr("La liste dépasse 2 Go. Importez une liste plus petite."))

    fun web(uri: Uri) = (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && !uri.host.isNullOrBlank()

    private class Body(
        val origin: Uri,
        val input: InputStream,
        val connection: HttpURLConnection? = null,
        val meta: SyncMeta = SyncMeta(),
        private val cancelToken: CancelToken? = null
    ) : Closeable {
        override fun close() {
            try {
                input.close()
            } finally {
                cancelToken?.detach()
                connection?.disconnect()
            }
        }
    }

    private fun open(
        context: Context,
        uri: Uri,
        connectTimeoutMs: Int = 15000,
        readTimeoutMs: Int = 30000,
        ifNoneMatch: String? = null,
        ifModifiedSince: String? = null,
        cancelToken: CancelToken? = null
    ): Body {
        if (cancelToken?.cancelled == true) throw InterruptedException()
        if (uri.scheme == "content") {
            return Body(uri, context.contentResolver.openInputStream(uri) ?: throw SourceError(tr("Fichier inaccessible.")))
        }
        if (!web(uri)) throw SourceError(tr("Saisissez une adresse HTTP ou HTTPS."))
        val connection = URL(uri.toString()).openConnection() as HttpURLConnection
        cancelToken?.attach(connection)
        try {
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("Accept-Encoding", "gzip")
            connection.setRequestProperty("User-Agent", userAgent)
            if (!ifNoneMatch.isNullOrBlank()) connection.setRequestProperty("If-None-Match", ifNoneMatch)
            if (!ifModifiedSince.isNullOrBlank()) connection.setRequestProperty("If-Modified-Since", ifModifiedSince)
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED) {
                cancelToken?.detach()
                connection.disconnect()
                throw NotModifiedException()
            }
            if (status !in 200..299 || status == 206) throw HttpError(status)
            if (connection.contentLengthLong > byteLimit) tooLarge()
            val encoding = connection.contentEncoding
            val rawStream = connection.inputStream
            val stream = if (encoding.equals("gzip", ignoreCase = true)) {
                GZIPInputStream(rawStream, 32 * 1024)
            } else rawStream
            val meta = SyncMeta(
                etag = connection.getHeaderField("ETag")?.takeIf { it.isNotBlank() },
                lastModified = connection.getHeaderField("Last-Modified")?.takeIf { it.isNotBlank() }
            )
            return Body(Uri.parse(connection.url.toString()), stream, connection, meta, cancelToken)
        } catch (e: Exception) {
            cancelToken?.detach()
            connection.disconnect()
            throw e
        }
    }

    // An unlinked cache file bounds the heap on 32-bit phones and disappears even
    // if the process exits. The core reads it sequentially and emits rows to SQLite.
    private fun <T> Body.withFile(context: Context, cancelToken: CancelToken? = null, consume: (Int) -> T): T {
        val path = File.createTempFile("catalog-", null, context.cacheDir)
        try {
            RandomAccessFile(path, "rw").use { file ->
                if (!path.delete()) throw SourceError(tr("Impossible de préparer le catalogue temporaire."))
                val buffer = ByteArray(64 * 1024)
                var size = 0L
                while (true) {
                    if (cancelToken?.cancelled == true) throw InterruptedException()
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > byteLimit) tooLarge()
                    try { file.write(buffer, 0, n) } catch (_: IOException) {
                        throw SourceError(tr("Impossible d’enregistrer le catalogue temporaire. Vérifiez l’espace disponible."))
                    }
                }
                file.seek(0)
                return ParcelFileDescriptor.dup(file.fd).use { consume(it.fd) }
            }
        } finally {
            if (path.exists()) path.delete()
        }
    }

    // Fetch before the consumer opens a write transaction. Reading the file descriptors
    // is synchronous and finishes before the downloaded files are closed.
    fun <T> withRows(
        context: Context,
        source: Source,
        previousMeta: SyncMeta? = null,
        consume: (MediaRows, SyncMeta) -> T
    ): T {
        if (source.kind != "xtream" && !source.uri.lastPathSegment.equals("player_api.php", true)) {
            return open(
                context,
                source.uri,
                ifNoneMatch = previousMeta?.etag,
                ifModifiedSince = previousMeta?.lastModified
            ).use { body ->
                body.withFile(context) { fd ->
                    consume({ sink -> NativeCore.playlist(body.origin.toString(), source.name, fd, sink) }, body.meta)
                }
            }
        }
        val login = source.uri.toString()
        val plan = JSONObject(NativeCore.endpoints(login))
        val groups = Uri.parse(plan.getString("categories"))
        val streamsUri = Uri.parse(plan.getString("streams"))
        return open(
            context,
            streamsUri,
            ifNoneMatch = previousMeta?.etag,
            ifModifiedSince = previousMeta?.lastModified
        ).use { streams ->
            val categories = try { open(context, groups) } catch (e: HttpError) {
                if (e.status != 404 && e.status != 405) throw e
                Body(groups, "[]".byteInputStream())
            }
            categories.use { body ->
                body.withFile(context) { groupFile ->
                    streams.withFile(context) { fd ->
                        consume({ sink -> NativeCore.catalog(login, fd, groupFile, sink) }, streams.meta)
                    }
                }
            }
        }
    }

    private fun readBoundedText(input: InputStream, maxBytes: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (total + n > maxBytes) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toString("UTF-8")
    }

    fun fetchVodInfo(context: Context, endpoint: Uri, cancelToken: CancelToken? = null): TitleDetails? =
        open(context, endpoint, connectTimeoutMs = 6000, readTimeoutMs = 8000, cancelToken = cancelToken).use { body ->
            val text = readBoundedText(body.input, 512 * 1024)
            TitleInfo.parseVodInfo(text)
        }

    fun diagnose(context: Context, source: Source): String {
        val account = source.uri.lastPathSegment.equals("player_api.php", true)
        val endpoint = if (account) source.uri.buildUpon().clearQuery()
            .appendQueryParameter("username", source.uri.getQueryParameter("username"))
            .appendQueryParameter("password", source.uri.getQueryParameter("password")).build() else source.uri
        val started = android.os.SystemClock.elapsedRealtime()
        return open(context, endpoint, 5000, 8000).use { body ->
            val summary = mutableListOf<String>()
            if (account) {
                val user = org.json.JSONObject(readBoundedText(body.input, 512 * 1024)).optJSONObject("user_info")
                    ?: throw SourceError(tr("Réponse Xtream inattendue."))
                val status = when {
                    user.optInt("auth", -1) == 0 -> tr("Accès refusé")
                    else -> user.optString("status").take(32).ifEmpty { "—" }
                }
                summary.add(status)
                val expiry = user.optLong("exp_date").takeIf { it in 1..253402300799L }
                summary.add(tr("Expiration") + " · " + (expiry?.let {
                    java.text.DateFormat.getDateInstance().format(java.util.Date(it * 1000))
                } ?: "—"))
                summary.add(tr("Connexions") + " · " + user.optInt("active_cons", -1).let {
                    if (it >= 0) it.toString() else "—"
                } + "/" + user.optInt("max_connections", -1).let { if (it >= 0) it.toString() else "—" })
            } else if (body.input.read() < 0) throw SourceError(tr("Réponse inattendue."))
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            (listOf(tr("Source accessible") + " · $elapsed ms") + summary).joinToString("\n")
        }
    }

    fun guide(context: Context, shortUrl: String): List<EpgProgram> {
        val full = shortUrl.replace("action=get_short_epg&", "action=get_simple_data_table&").substringBefore("&limit=")
        val rows = runCatching {
            open(context, Uri.parse(full), 4500, 6000).use { body ->
                TitleInfo.parseShortEpg(readBoundedText(body.input, 4194304), includeArchive = true)?.schedule
            }
        }.getOrNull()
        if (!rows.isNullOrEmpty()) return rows
        return fetchShortEpg(context, Uri.parse(shortUrl))?.schedule.orEmpty()
    }

    fun fetchShortEpg(context: Context, endpoint: Uri, cancelToken: CancelToken? = null): EpgNowNext? =
        open(context, endpoint, connectTimeoutMs = 4500, readTimeoutMs = 6000, cancelToken = cancelToken).use { body ->
            val text = readBoundedText(body.input, 256 * 1024)
            TitleInfo.parseShortEpg(text)
        }

    fun fetchSeriesInfoOnly(context: Context, endpoint: Uri, cancelToken: CancelToken? = null): TitleDetails? =
        open(context, endpoint, connectTimeoutMs = 6000, readTimeoutMs = 8000, cancelToken = cancelToken).use { body ->
            val text = readBoundedText(body.input, 4 * 1024 * 1024)
            TitleInfo.parseSeriesInfo(text)
        }

    fun seriesBundle(context: Context, endpoint: Uri, cancelToken: CancelToken? = null): SeriesBundle =
        open(context, endpoint, cancelToken = cancelToken).use { body ->
            val path = File.createTempFile("series-", null, context.cacheDir)
            try {
                RandomAccessFile(path, "rw").use { file ->
                    if (!path.delete()) throw SourceError(tr("Impossible de préparer le catalogue temporaire."))
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        if (cancelToken?.cancelled == true) throw InterruptedException()
                        val n = body.input.read(buffer)
                        if (n < 0) break
                        size += n
                        if (size > byteLimit) tooLarge()
                        file.write(buffer, 0, n)
                    }
                    file.seek(0)
                    val rows = JSONArray(ParcelFileDescriptor.dup(file.fd).use { NativeCore.episodes(endpoint.toString(), it.fd) })
                    val episodes = TitleInfo.parseEpisodeRows(rows).map { ep ->
                        ep.copy(url = XtreamUrl.redact(ep.url))
                    }
                    val details = if (size <= 4L * 1024 * 1024) {
                        file.seek(0)
                        val bytes = ByteArray(size.toInt())
                        file.readFully(bytes)
                        TitleInfo.parseSeriesInfo(String(bytes, Charsets.UTF_8))
                    } else null
                    SeriesBundle(details, episodes)
                }
            } finally {
                if (path.exists()) path.delete()
            }
        }

    fun episodes(context: Context, endpoint: Uri): List<Episode> = seriesBundle(context, endpoint).episodes
}
