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
private class NotModifiedException(val origin: Uri, val meta: SyncMeta) : IOException()
internal class CancelToken {
    @Volatile var cancelled: Boolean = false
        private set
    @Volatile private var connection: HttpURLConnection? = null

    fun attach(conn: HttpURLConnection) {
        connection = conn
        if (cancelled) {
            conn.disconnect()
            throw InterruptedException()
        }
    }

    fun detach() {
        connection = null
    }

    fun cancel() {
        cancelled = true
        val attached = connection ?: return
        disconnects.execute { runCatching { attached.disconnect() } }
    }

    private companion object {
        val disconnects = java.util.concurrent.Executors.newFixedThreadPool(2)
    }
}

internal data class Episode(
    val url: String,
    val title: String,
    val season: Long,
    val plot: String? = null,
    val duration: String? = null,
    val poster: String? = null
)
internal data class SeriesBundle(val details: TitleDetails?, val episodes: List<Episode>)
internal typealias MediaRows = (MediaSink) -> Unit

internal object Catalog {
    private const val byteLimit = 2L * 1024 * 1024 * 1024
    private const val userAgent = "Trame/0.9"
    private fun tooLarge(): Nothing = throw SourceError(tr("La liste dépasse 2 Go. Importez une liste plus petite."))

    fun web(uri: Uri) = (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && !uri.host.isNullOrBlank()

    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        @Volatile var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = delegate.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) bytesRead += n
            return n
        }

        override fun close() = delegate.close()
    }

    private class ProgressMediaSink(
        private val delegate: MediaSink,
        private val fd: java.io.FileDescriptor,
        private val totalBytes: Long,
        private val onProgress: (Float) -> Unit
    ) : MediaSink {
        private var itemsSinceReport = 0

        private fun report() {
            if (totalBytes <= 0L) return
            val offset = try {
                android.system.Os.lseek(fd, 0L, android.system.OsConstants.SEEK_CUR)
            } catch (_: Exception) {
                return
            }
            onProgress(SyncStages.parseProgress(offset, totalBytes))
        }

        override fun reset() = delegate.reset()

        override fun item(
            url: String, title: String, group: String, category: Int, opensEpisodes: Boolean,
            poster: String?, facets: String, plot: String?, added: Long, rating: Float, year: Int, tvgId: String?
        ) {
            delegate.item(url, title, group, category, opensEpisodes, poster, facets, plot, added, rating, year, tvgId)
            if (++itemsSinceReport >= 256) {
                itemsSinceReport = 0
                report()
            }
        }

        override fun batch(
            urls: Array<String>, titles: Array<String>, groups: Array<String>, posters: Array<String?>,
            facets: Array<String>, plots: Array<String?>, tvgIds: Array<String?>, catFlags: IntArray,
            years: IntArray, added: LongArray, ratings: FloatArray, count: Int
        ) {
            delegate.batch(urls, titles, groups, posters, facets, plots, tvgIds, catFlags, years, added, ratings, count)
            itemsSinceReport = 0
            report()
        }
    }

    private class Body(
        val origin: Uri,
        val input: InputStream,
        val connection: HttpURLConnection? = null,
        val meta: SyncMeta = SyncMeta(),
        private val cancelToken: CancelToken? = null,
        val contentLength: Long = -1L,
        val wireBytesRead: () -> Long = { 0L }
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
            val length = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            }.getOrDefault(-1L)
            val raw = CountingInputStream(
                context.contentResolver.openInputStream(uri) ?: throw SourceError(tr("Fichier inaccessible."))
            )
            return Body(uri, raw, contentLength = length, wireBytesRead = { raw.bytesRead })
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
                throw NotModifiedException(Uri.parse(connection.url.toString()), SyncMeta(
                    connection.getHeaderField("ETag") ?: ifNoneMatch,
                    connection.getHeaderField("Last-Modified") ?: ifModifiedSince
                ))
            }
            if (status !in 200..299 || status == 206) throw HttpError(status)
            val totalLength = connection.contentLengthLong
            if (totalLength > byteLimit) tooLarge()
            val encoding = connection.contentEncoding
            val countingRaw = CountingInputStream(connection.inputStream)
            val stream = if (encoding.equals("gzip", ignoreCase = true)) {
                GZIPInputStream(countingRaw, 32 * 1024)
            } else countingRaw
            val meta = SyncMeta(
                etag = connection.getHeaderField("ETag")?.takeIf { it.isNotBlank() },
                lastModified = connection.getHeaderField("Last-Modified")?.takeIf { it.isNotBlank() }
            )
            return Body(
                Uri.parse(connection.url.toString()),
                stream,
                connection,
                meta,
                cancelToken,
                contentLength = totalLength,
                wireBytesRead = { countingRaw.bytesRead }
            )
        } catch (e: Exception) {
            cancelToken?.detach()
            connection.disconnect()
            throw e
        }
    }

    // An unlinked cache file bounds the heap on 32-bit phones and disappears even
    // if the process exits. The core reads it sequentially and emits rows to SQLite.
    private class Staged(
        val origin: Uri,
        val meta: SyncMeta,
        val file: ParcelFileDescriptor?,
        val sizeBytes: Long = 0L
    ) : Closeable {
        override fun close() { file?.close() }
    }

    private fun Body.stage(
        context: Context,
        token: CancelToken?,
        onBytes: (Long, Long) -> Unit = { _, _ -> }
    ): Staged {
        val originKey = catalogDigest(origin.toString()).finishKey()
        val hash = catalogDigest(originKey)
        val path = File.createTempFile("catalog-", null, context.cacheDir)
        try {
            RandomAccessFile(path, "rw").use { file ->
                if (!path.delete()) throw SourceError(tr("Impossible de préparer le catalogue temporaire."))
                val buffer = ByteArray(64 * 1024)
                var size = 0L
                while (true) {
                    if (token?.cancelled == true || Thread.currentThread().isInterrupted) throw InterruptedException()
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    if (size > byteLimit) tooLarge()
                    hash.update(buffer, 0, n)
                    try { file.write(buffer, 0, n) } catch (_: IOException) {
                        throw SourceError(tr("Impossible d’enregistrer le catalogue temporaire. Vérifiez l’espace disponible."))
                    }
                    val reported = wireBytesRead().let { if (it > 0L) it else size }
                    onBytes(reported, contentLength)
                }
                file.seek(0)
                return Staged(
                    origin,
                    meta.copy(digest = hash.finishKey(), originKey = originKey),
                    ParcelFileDescriptor.dup(file.fd),
                    sizeBytes = size
                )
            }
        } finally {
            if (path.exists()) path.delete()
        }
    }

    private fun download(
        context: Context,
        uri: Uri,
        previous: SyncMeta?,
        token: CancelToken?,
        groups: Boolean,
        onBytes: (Long, Long) -> Unit = { _, _ -> }
    ): Staged {
        // Never send a conditional request for a previously redirected playlist.
        val cached = previous?.takeIf { it.digest != null && it.originKey == catalogDigest(uri.toString()).finishKey() }
        val body = try {
            open(context, uri, ifNoneMatch = cached?.etag, ifModifiedSince = cached?.lastModified, cancelToken = token)
        } catch (e: NotModifiedException) {
            if (cached == null || (cached.etag.isNullOrBlank() && cached.lastModified.isNullOrBlank())) throw e
            if (e.origin != uri) return download(context, uri, null, token, groups, onBytes)
            return Staged(uri, cached.copy(etag = e.meta.etag, lastModified = e.meta.lastModified), null)
        } catch (e: HttpError) {
            if (!groups || (e.status != 404 && e.status != 405)) throw e
            Body(uri, "[]".byteInputStream(), contentLength = 2L, wireBytesRead = { 2L })
        }
        var staged: Staged? = null
        try {
            return body.use { it.stage(context, token, onBytes).also { value -> staged = value } }
        } catch (e: Exception) {
            staged?.close()
            throw e
        }
    }

    fun <T> withRows(
        context: Context,
        source: Source,
        previous: CatalogMeta? = null,
        token: CancelToken? = null,
        onProgress: (Float) -> Unit = {},
        consume: (MediaRows?, CatalogMeta) -> T
    ): T {
        val login = source.uri.toString()
        val plan = if (source.kind == "xtream" || source.uri.lastPathSegment.equals("player_api.php", true))
            JSONObject(NativeCore.endpoints(login)) else null
        val list = plan?.let { Uri.parse(it.getString("streams")) } ?: source.uri
        val groups = plan?.let { Uri.parse(it.getString("categories")) }
        val hasGroups = groups != null
        onProgress(0f)
        download(context, list, previous?.list, token, false) { read, total ->
            onProgress(SyncStages.mainDownloadProgress(read, total, hasGroups))
        }.use { streams ->
            groups?.let {
                download(context, it, previous?.groups, token, true) { read, total ->
                    onProgress(SyncStages.groupDownloadProgress(read, total))
                }
            }.use { categories ->
                val meta = CatalogMeta(streams.meta, categories?.meta)
                if (meta.matches(previous)) {
                    onProgress(1f)
                    return consume(null, meta)
                }
                // A changed sibling needs the bytes omitted by a 304. Reuse any staged 200.
                val retryList = if (streams.file == null) {
                    download(context, list, null, token, false) { read, total ->
                        onProgress(SyncStages.mainDownloadProgress(read, total, hasGroups))
                    }
                } else null
                retryList.use {
                    val rows = retryList ?: streams
                    val pfd = checkNotNull(rows.file)
                    val fd = pfd.fd
                    onProgress(SyncStages.DOWNLOAD_ALL_END)
                    if (groups == null) {
                        return consume({ sink ->
                            val tracked = ProgressMediaSink(sink, pfd.fileDescriptor, rows.sizeBytes, onProgress)
                            NativeCore.playlist(rows.origin.toString(), source.name, fd, tracked)
                        }, CatalogMeta(rows.meta))
                    }
                    val retryGroups = if (categories?.file == null) {
                        download(context, groups, null, token, true) { read, total ->
                            onProgress(SyncStages.groupDownloadProgress(read, total))
                        }
                    } else null
                    retryGroups.use {
                        val names = retryGroups ?: checkNotNull(categories)
                        val groupFd = checkNotNull(names.file).fd
                        return consume({ sink ->
                            val tracked = ProgressMediaSink(sink, pfd.fileDescriptor, rows.sizeBytes, onProgress)
                            NativeCore.catalog(login, fd, groupFd, tracked)
                        }, CatalogMeta(rows.meta, names.meta))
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
