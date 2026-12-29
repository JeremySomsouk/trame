package app.trame.player

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal data class TitleDetails(
    val plot: String? = null,
    val genres: String? = null,
    val director: String? = null,
    val cast: String? = null,
    val year: String? = null,
    val rating: String? = null,
    val duration: String? = null,
    val trailer: String? = null,
    val remoteLoaded: Boolean = false
) {
    val hasAnyMetadata: Boolean
        get() = !plot.isNullOrBlank() || !genres.isNullOrBlank() || !director.isNullOrBlank() ||
            !cast.isNullOrBlank() || !year.isNullOrBlank() || !rating.isNullOrBlank() ||
            !duration.isNullOrBlank() || !trailer.isNullOrBlank()
}

internal data class EpgProgram(
    val title: String,
    val description: String?,
    val startMs: Long,
    val endMs: Long,
    val archive: Boolean = false
) {
    fun progressAt(nowMs: Long = System.currentTimeMillis()): Float {
        if (endMs <= startMs) return 0f
        return ((nowMs - startMs).toFloat() / (endMs - startMs).toFloat()).coerceIn(0f, 1f)
    }
}

internal data class EpgNowNext(
    val now: EpgProgram? = null,
    val next: EpgProgram? = null,
    val schedule: List<EpgProgram> = emptyList()
) {
    val hasData get() = now != null || next != null
}

internal object TitleInfo {
    private val placeholders = setOf("0", "null", "n/a", "none", "-", "na", "00:00:00")
    private val htmlTag = Regex("<[^>]+>")
    private val whitespace = Regex("\\s+")
    private val yearInTitle = Regex("""\(((?:18|19|20)\d{2})\)""")
    private val yearPrefix = Regex("""^((?:18|19|20)\d{2})\b""")
    private val hmsPattern = Regex("""^(\d{1,2}):(\d{2})(?::(\d{2}))?$""")
    private val ytIdPattern = Regex("""^[A-Za-z0-9_-]{8,15}$""")

    fun youtubeTrailerUrl(raw: String?): String? {
        val cleaned = cleanText(raw) ?: return null
        if (cleaned.startsWith("http://", true) || cleaned.startsWith("https://", true)) {
            return cleaned
        }
        if (ytIdPattern.matches(cleaned)) {
            return "https://www.youtube.com/watch?v=$cleaned"
        }
        return null
    }

    fun shortEpgUrl(sourceLogin: String, streamUrl: String, limit: Int = 4): String? {
        val queryStart = sourceLogin.indexOf('?')
        if (queryStart < 0) return null
        val base = sourceLogin.substring(0, queryStart)
        if (!base.lowercase(Locale.ROOT).endsWith("player_api.php")) return null
        val pathPart = streamUrl.substringBefore('?').substringBefore('#')
        val lastSegment = pathPart.substringAfterLast('/', "")
        val streamId = lastSegment.substringBeforeLast('.', lastSegment)
        if (streamId.isEmpty() || !streamId.all { it in '0'..'9' }) return null

        val rawQuery = sourceLogin.substring(queryStart + 1).substringBefore('#')
        val kept = rawQuery.split('&').filter { pair ->
            val key = pair.substringBefore('=').lowercase(Locale.ROOT)
            pair.isNotEmpty() && key != "action" && key != "stream_id" && key != "limit"
        }
        if (kept.none { it.substringBefore('=').equals("username", true) } ||
            kept.none { it.substringBefore('=').equals("password", true) }
        ) return null
        val params = kept + listOf("action=get_short_epg", "stream_id=$streamId", "limit=${limit.coerceIn(1, 48)}")
        return "$base?${params.joinToString("&")}"
    }

    fun decodeEpgField(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val decoded = try {
            val bytes = java.util.Base64.getDecoder().decode(trimmed)
            val text = String(bytes, Charsets.UTF_8)
            // Verify it looks like readable text rather than binary garbage
            if (text.any { it.code < 32 && it != '\n' && it != '\r' && it != '\t' }) trimmed else text
        } catch (_: IllegalArgumentException) {
            trimmed
        }
        return cleanText(decoded)
    }

    fun parseShortEpg(json: String, nowMs: Long = System.currentTimeMillis(), includeArchive: Boolean = false): EpgNowNext? {
        val trimmed = json.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val root = JSONObject(trimmed)
            val listings = root.optJSONArray("epg_listings") ?: return null
            val programs = mutableListOf<EpgProgram>()
            for (i in 0 until listings.length()) {
                val obj = listings.optJSONObject(i) ?: continue
                val title = decodeEpgField(obj.optString("title", "")) ?: continue
                val desc = decodeEpgField(obj.optString("description", ""))
                val startSec = obj.optString("start_timestamp", "").toLongOrNull()
                    ?: obj.optLong("start_timestamp", 0L)
                val endSec = obj.optString("stop_timestamp", "").toLongOrNull()
                    ?: obj.optLong("stop_timestamp", 0L)
                val startMs = if (startSec > 0L) startSec * 1000L else 0L
                val endMs = if (endSec > 0L) endSec * 1000L else 0L
                programs.add(EpgProgram(title, desc, startMs, endMs, obj.optInt("has_archive") == 1))
            }
            if (programs.isEmpty()) return null
            if (includeArchive) return EpgNowNext(schedule = programs.sortedBy { it.startMs })
            val schedule = programs.filter { it.endMs == 0L || it.endMs > nowMs }
                .sortedBy { it.startMs }.take(48)
            val now = schedule.firstOrNull { it.startMs <= nowMs }
            val next = schedule.firstOrNull { it.startMs > nowMs }
                ?: schedule.getOrNull(1)
            if (schedule.isEmpty()) null else EpgNowNext(now, next, schedule)
        }.getOrNull()
    }

    fun cleanText(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val stripped = htmlTag.replace(raw, " ")
        val normalized = whitespace.replace(stripped, " ").trim()
        if (normalized.isEmpty()) return null
        if (normalized.lowercase(Locale.ROOT) in placeholders) return null
        return normalized
    }

    fun extractYear(vararg candidates: String?): String? {
        for (raw in candidates) {
            val cleaned = cleanText(raw) ?: continue
            yearPrefix.find(cleaned)?.groupValues?.get(1)?.let { return it }
            yearInTitle.find(cleaned)?.groupValues?.get(1)?.let { return it }
        }
        return null
    }

    fun formatRating(rawRating: String?, rating5: Double? = null): String? {
        val cleaned = cleanText(rawRating)
        val parsed = cleaned?.replace(',', '.')?.toDoubleOrNull()
        val score10 = when {
            parsed != null && parsed > 0.0 -> if (parsed <= 5.0 && rating5 == null) parsed else parsed
            rating5 != null && rating5 > 0.0 -> rating5 * 2.0
            else -> null
        } ?: return null
        if (score10 <= 0.0 || score10 > 10.0) return null
        return String.format(Locale.US, "%.1f", score10)
    }

    fun formatDuration(raw: String?, secs: Long? = null): String? {
        if (secs != null && secs > 0L) {
            val totalMins = ((secs + 30L) / 60L).toInt().coerceAtLeast(1)
            return formatMinutes(totalMins)
        }
        val cleaned = cleanText(raw) ?: return null
        hmsPattern.matchEntire(cleaned)?.let { m ->
            val h = m.groupValues[1].toIntOrNull() ?: 0
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val sec = m.groupValues[3].toIntOrNull() ?: 0
            val totalMins = h * 60 + min + if (sec >= 30) 1 else 0
            if (totalMins > 0) return formatMinutes(totalMins)
            return null
        }
        if (cleaned.endsWith("s", ignoreCase = true)) {
            val s = cleaned.dropLast(1).trim().toLongOrNull()
            if (s != null && s > 0L) return formatDuration(null, s)
        }
        cleaned.toIntOrNull()?.let { mins ->
            if (mins > 0) return formatMinutes(mins)
            return null
        }
        return cleaned
    }

    private fun formatMinutes(totalMins: Int): String =
        if (totalMins >= 60) {
            val h = totalMins / 60
            val m = totalMins % 60
            if (m == 0) "$h h" else "$h h ${m.toString().padStart(2, '0')}"
        } else {
            "$totalMins min"
        }

    /**
     * Builds an Xtream `get_vod_info` URL from a saved Xtream source login URL
     * (e.g. `https://host/player_api.php?username=u&password=p&action=get_vod_streams`)
     * and a movie playback URL (e.g. `https://host/movie/u/p/12345.mkv`).
     */
    fun vodInfoUrl(sourceLogin: String, streamUrl: String): String? {
        val queryStart = sourceLogin.indexOf('?')
        if (queryStart < 0) return null
        val base = sourceLogin.substring(0, queryStart)
        if (!base.lowercase(Locale.ROOT).endsWith("player_api.php")) return null
        val pathPart = streamUrl.substringBefore('?').substringBefore('#')
        val lastSegment = pathPart.substringAfterLast('/', "")
        val streamId = lastSegment.substringBeforeLast('.', lastSegment)
        if (streamId.isEmpty() || !streamId.all { it in '0'..'9' }) return null

        val rawQuery = sourceLogin.substring(queryStart + 1).substringBefore('#')
        val kept = rawQuery.split('&').filter { pair ->
            val key = pair.substringBefore('=').lowercase(Locale.ROOT)
            pair.isNotEmpty() && key != "action" && key != "vod_id"
        }
        if (kept.none { it.substringBefore('=').equals("username", true) } ||
            kept.none { it.substringBefore('=').equals("password", true) }
        ) return null
        val params = kept + listOf("action=get_vod_info", "vod_id=$streamId")
        return "$base?${params.joinToString("&")}"
    }

    fun fromLocal(item: Title, facets: List<String>): TitleDetails {
        val genres = mutableListOf<String>()
        val directors = mutableListOf<String>()
        val cast = mutableListOf<String>()
        var year: String? = null
        for (path in facets) {
            when {
                path.startsWith("Genres › ") -> {
                    val v = path.removePrefix("Genres › ").trim()
                    if (v.isNotEmpty() && v !in genres) genres.add(v)
                }
                path.startsWith("Réalisation › ") -> {
                    val v = path.removePrefix("Réalisation › ").trim()
                    if (v.isNotEmpty() && v !in directors) directors.add(v)
                }
                path.startsWith("Distribution › ") -> {
                    val v = path.removePrefix("Distribution › ").trim()
                    if (v.isNotEmpty() && v !in cast) cast.add(v)
                }
                path.startsWith("Années › ") && year == null -> {
                    year = extractYear(path.substringAfterLast(" › "))
                }
            }
        }
        if (year == null && item.year > 0) {
            year = item.year.toString()
        }
        if (year == null) {
            year = extractYear(item.name)
        }
        val localRating = item.rating.takeIf { it > 0f && it <= 10f }?.let { String.format(Locale.US, "%.1f", it) }
        return TitleDetails(
            plot = cleanText(item.plot),
            genres = genres.take(4).joinToString(" · ").ifEmpty { null },
            director = directors.take(2).joinToString(", ").ifEmpty { null },
            cast = cast.take(5).joinToString(", ").ifEmpty { null },
            year = year,
            rating = localRating,
            duration = null,
            remoteLoaded = false
        )
    }

    fun merge(primary: TitleDetails?, fallback: TitleDetails): TitleDetails {
        if (primary == null) return fallback
        return TitleDetails(
            plot = primary.plot ?: fallback.plot,
            genres = primary.genres ?: fallback.genres,
            director = primary.director ?: fallback.director,
            cast = primary.cast ?: fallback.cast,
            year = primary.year ?: fallback.year,
            rating = primary.rating ?: fallback.rating,
            duration = primary.duration ?: fallback.duration,
            trailer = primary.trailer ?: fallback.trailer,
            remoteLoaded = primary.remoteLoaded || fallback.remoteLoaded
        )
    }

    fun parseInfoObject(root: JSONObject, isSeries: Boolean = false): TitleDetails? {
        val info = root.optJSONObject("info") ?: return null
        val plot = cleanText(info.optString("plot", ""))
            ?: cleanText(info.optString("description", ""))
            ?: cleanText(info.optString("overview", ""))
        val genres = cleanText(info.optString("genre", ""))
            ?.split(',', ';', '|', '/')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in placeholders }
            ?.distinct()
            ?.take(4)
            ?.joinToString(" · ")
            ?.ifEmpty { null }
        val director = cleanText(info.optString("director", ""))
        val cast = cleanText(info.optString("cast", ""))
            ?: cleanText(info.optString("actors", ""))
        val year = extractYear(
            info.optString("releasedate", ""),
            info.optString("releaseDate", ""),
            info.optString("release_date", ""),
            info.optString("year", "")
        )
        val rating5 = info.optDouble("rating_5based", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
        val rating = formatRating(info.optString("rating", ""), rating5)
        val durationSecs = info.optLong("duration_secs", 0L).takeIf { it > 0L }
        val rawDur = cleanText(info.optString("duration", ""))
            ?: if (isSeries) cleanText(info.optString("episode_run_time", "")) else null
        val duration = formatDuration(rawDur, durationSecs)
        val trailer = youtubeTrailerUrl(info.optString("youtube_trailer", ""))
            ?: youtubeTrailerUrl(info.optString("trailer", ""))
        return TitleDetails(
            plot = plot,
            genres = genres,
            director = director,
            cast = cast,
            year = year,
            rating = rating,
            duration = duration,
            trailer = trailer,
            remoteLoaded = true
        )
    }

    fun parseVodInfo(json: String): TitleDetails? {
        val trimmed = json.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { parseInfoObject(JSONObject(trimmed), isSeries = false) }.getOrNull()
    }

    fun parseSeriesInfo(json: String): TitleDetails? {
        val trimmed = json.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { parseInfoObject(JSONObject(trimmed), isSeries = true) }.getOrNull()
    }

    fun parseEpisodeRows(rows: JSONArray): List<Episode> =
        List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            Episode(
                url = row.getString("url"),
                title = row.getString("name"),
                season = row.getLong("season"),
                plot = cleanText(row.optString("plot", "")),
                duration = formatDuration(row.optString("duration", "")),
                poster = row.optString("poster", "").takeIf { it.isNotBlank() }
            )
        }
}
