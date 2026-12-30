package app.trame.player

import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * Pure-Kotlin helper for credential-free logical Xtream URLs stored in SQLite and backups.
 *
 * - Stream URLs: `https://host:port/prefix/(live|movie|series)/user/pass/12345.mkv`
 *   -> `xtream://host:port/prefix/(live|movie|series)/12345.mkv`
 * - Series info URLs: `https://host:port/prefix/player_api.php?username=u&password=p&action=get_series_info&series_id=42`
 *   -> `xtream://host:port/prefix/player_api.php?action=get_series_info&series_id=42`
 */
internal object XtreamUrl {
    private const val LOGICAL_SCHEME = "xtream://"
    private val streamRoutes = setOf("live", "movie", "series")
    private val digitsOnly = Regex("^[0-9]+$")
    private val extPattern = Regex("^[A-Za-z0-9]{1,8}$")

    fun isLogical(url: String): Boolean =
        url.startsWith(LOGICAL_SCHEME, ignoreCase = true)

    /**
     * Returns the fixed category code (1 = LIVE, 2 = MOVIES, 3 = SERIES) for an Xtream
     * `player_api.php` source URL, or `null` for non-Xtream URLs (such as M3U playlists).
     */
    fun sectionCategoryCode(url: String): Int? {
        val trimmed = url.trim().substringBefore('#')
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val schemeEnd = trimmed.indexOf("://") + 3
        val queryIdx = trimmed.indexOf('?', schemeEnd)
        val beforeQuery = if (queryIdx >= 0) trimmed.substring(0, queryIdx) else trimmed
        val pathIdx = beforeQuery.indexOf('/', schemeEnd)
        if (pathIdx < 0) return null
        val segments = beforeQuery.substring(pathIdx).split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || !segments.last().equals("player_api.php", ignoreCase = true)) return null
        val rawQuery = if (queryIdx >= 0) trimmed.substring(queryIdx + 1) else ""
        var action: String? = null
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decodeQueryComponent(if (eq >= 0) pair.substring(0, eq) else pair)
            if (key.equals("action", ignoreCase = true)) {
                action = if (eq >= 0) decodeQueryComponent(pair.substring(eq + 1)) else ""
            }
        }
        return when (action?.lowercase(Locale.ROOT)) {
            "get_vod_streams" -> 2
            "get_series" -> 3
            else -> 1
        }
    }

    /**
     * Returns a stable `<scope>|<username>` identifier for an Xtream `player_api.php` login URL,
     * allowing sibling sections (Live / Movies / Series) of the same account to be matched.
     */
    fun accountKey(url: String): String? {
        if (sectionCategoryCode(url) == null) return null
        val scope = scopeKey(url) ?: return null
        val trimmed = url.trim().substringBefore('#')
        val queryIdx = trimmed.indexOf('?')
        if (queryIdx < 0) return null
        for (pair in trimmed.substring(queryIdx + 1).split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decodeQueryComponent(if (eq >= 0) pair.substring(0, eq) else pair)
            if (key.equals("username", ignoreCase = true)) {
                val user = if (eq >= 0) decodeQueryComponent(pair.substring(eq + 1)) else ""
                if (user.isNotEmpty()) return "$scope|$user"
            }
        }
        return null
    }

    fun redact(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || isLogical(trimmed)) return trimmed
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return trimmed

        val withoutFrag = trimmed.substringBefore('#')
        val schemeEnd = withoutFrag.indexOf("://") + 3
        val queryIdx = withoutFrag.indexOf('?', schemeEnd)
        val beforeQuery = if (queryIdx >= 0) withoutFrag.substring(0, queryIdx) else withoutFrag
        val rawQuery = if (queryIdx >= 0) withoutFrag.substring(queryIdx + 1) else null

        val pathIdx = beforeQuery.indexOf('/', schemeEnd)
        if (pathIdx < 0) return trimmed
        val authority = beforeQuery.substring(schemeEnd, pathIdx)
        val path = beforeQuery.substring(pathIdx)
        if (authority.isEmpty()) return trimmed

        val segments = path.split('/').filter { it.isNotEmpty() }
        // Series info URL: .../player_api.php?...&action=get_series_info&series_id=...
        if (segments.isNotEmpty() && segments.last().equals("player_api.php", ignoreCase = true) && !rawQuery.isNullOrEmpty()) {
            val pairs = rawQuery.split('&').filter { it.isNotEmpty() }
            val hasSeriesAction = pairs.any { p ->
                val eq = p.indexOf('=')
                eq > 0 &&
                    p.substring(0, eq).equals("action", ignoreCase = true) &&
                    p.substring(eq + 1).equals("get_series_info", ignoreCase = true)
            }
            if (hasSeriesAction) {
                val kept = pairs.filter { p ->
                    val key = p.substringBefore('=').lowercase(Locale.ROOT)
                    key != "username" && key != "password"
                }
                if (kept.isNotEmpty()) {
                    return "$LOGICAL_SCHEME$authority$path?${kept.joinToString("&")}"
                }
            }
            return trimmed
        }

        // Stream URL: .../{live|movie|series}/{user}/{pass}/{digits}.{ext}
        if (segments.size >= 4) {
            val file = segments.last()
            val pass = segments[segments.size - 2]
            val user = segments[segments.size - 3]
            val route = segments[segments.size - 4].lowercase(Locale.ROOT)
            if (route in streamRoutes && user.isNotEmpty() && pass.isNotEmpty() && isStreamFile(file)) {
                val prefixSegments = segments.subList(0, segments.size - 4)
                val prefixPath = if (prefixSegments.isEmpty()) "" else "/" + prefixSegments.joinToString("/")
                return "$LOGICAL_SCHEME$authority$prefixPath/$route/$file"
            }
        }
        return trimmed
    }

    fun scopeKey(url: String): String? {
        val trimmed = url.trim()
        val schemeEnd = when {
            trimmed.startsWith(LOGICAL_SCHEME, ignoreCase = true) -> LOGICAL_SCHEME.length
            trimmed.startsWith("http://", ignoreCase = true) -> 7
            trimmed.startsWith("https://", ignoreCase = true) -> 8
            else -> return null
        }
        val withoutFrag = trimmed.substringBefore('#')
        val withoutQuery = withoutFrag.substringBefore('?')
        val pathIdx = withoutQuery.indexOf('/', schemeEnd)
        if (pathIdx < 0) return null
        val authority = withoutQuery.substring(schemeEnd, pathIdx).lowercase(Locale.ROOT)
        val path = withoutQuery.substring(pathIdx)
        if (authority.isEmpty()) return null

        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null

        if (segments.last().equals("player_api.php", ignoreCase = true)) {
            val prefixSegments = segments.subList(0, segments.size - 1)
            val prefixPath = if (prefixSegments.isEmpty()) "" else "/" + prefixSegments.joinToString("/")
            return "$authority$prefixPath"
        }

        // Logical stream URL: .../{live|movie|series}/{digits}.{ext}
        if (segments.size >= 2 && isLogical(trimmed)) {
            val route = segments[segments.size - 2].lowercase(Locale.ROOT)
            if (route in streamRoutes && isStreamFile(segments.last())) {
                val prefixSegments = segments.subList(0, segments.size - 2)
                val prefixPath = if (prefixSegments.isEmpty()) "" else "/" + prefixSegments.joinToString("/")
                return "$authority$prefixPath"
            }
        }

        // Full authenticated stream URL: .../{live|movie|series}/{user}/{pass}/{digits}.{ext}
        if (segments.size >= 4) {
            val route = segments[segments.size - 4].lowercase(Locale.ROOT)
            if (route in streamRoutes && isStreamFile(segments.last())) {
                val prefixSegments = segments.subList(0, segments.size - 4)
                val prefixPath = if (prefixSegments.isEmpty()) "" else "/" + prefixSegments.joinToString("/")
                return "$authority$prefixPath"
            }
        }
        return null
    }

    fun resolve(url: String, sourceLoginUri: String?): String {
        val trimmed = url.trim()
        if (!isLogical(trimmed) || sourceLoginUri.isNullOrBlank()) return url
        val login = sourceLoginUri.trim().substringBefore('#')
        val loginSchemeEnd = login.indexOf("://")
        if (loginSchemeEnd <= 0) return url
        val loginScheme = login.substring(0, loginSchemeEnd).lowercase(Locale.ROOT)
        if (loginScheme != "http" && loginScheme != "https") return url

        val loginQueryIdx = login.indexOf('?', loginSchemeEnd + 3)
        if (loginQueryIdx < 0) return url
        val loginBeforeQuery = login.substring(loginSchemeEnd + 3, loginQueryIdx)
        val loginRawQuery = login.substring(loginQueryIdx + 1)
        val loginPathIdx = loginBeforeQuery.indexOf('/')
        if (loginPathIdx < 0) return url
        val loginAuthority = loginBeforeQuery.substring(0, loginPathIdx)
        val loginPath = loginBeforeQuery.substring(loginPathIdx)
        val loginSegments = loginPath.split('/').filter { it.isNotEmpty() }
        if (loginSegments.isEmpty() || !loginSegments.last().equals("player_api.php", ignoreCase = true)) {
            return url
        }
        val prefixSegments = loginSegments.subList(0, loginSegments.size - 1)
        val prefixPath = if (prefixSegments.isEmpty()) "" else "/" + prefixSegments.joinToString("/")

        var username: String? = null
        var password: String? = null
        val extras = mutableListOf<Pair<String, String>>()
        for (pair in loginRawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            val key = decodeQueryComponent(rawKey)
            val value = decodeQueryComponent(rawVal)
            when (key.lowercase(Locale.ROOT)) {
                "username" -> username = value
                "password" -> password = value
                "action" -> Unit
                else -> extras.add(key to value)
            }
        }
        if (username.isNullOrEmpty() || password.isNullOrEmpty()) return url

        val logicalBody = trimmed.substring(LOGICAL_SCHEME.length).substringBefore('#')
        val lQueryIdx = logicalBody.indexOf('?')
        val lBeforeQuery = if (lQueryIdx >= 0) logicalBody.substring(0, lQueryIdx) else logicalBody
        val lRawQuery = if (lQueryIdx >= 0) logicalBody.substring(lQueryIdx + 1) else null
        val lPathIdx = lBeforeQuery.indexOf('/')
        if (lPathIdx < 0) return url
        val lPath = lBeforeQuery.substring(lPathIdx)
        val lSegments = lPath.split('/').filter { it.isNotEmpty() }
        if (lSegments.isEmpty()) return url

        if (lSegments.last().equals("player_api.php", ignoreCase = true)) {
            val lPairs = lRawQuery.orEmpty().split('&').filter { it.isNotEmpty() }
            val existingKeys = lPairs.map { decodeQueryComponent(it.substringBefore('=')).lowercase(Locale.ROOT) }.toSet()
            val merged = mutableListOf<String>()
            for ((k, v) in extras) {
                if (k.lowercase(Locale.ROOT) !in existingKeys) {
                    merged.add("${encodeQueryComponent(k)}=${encodeQueryComponent(v)}")
                }
            }
            merged.add("username=${encodeQueryComponent(username)}")
            merged.add("password=${encodeQueryComponent(password)}")
            for (pair in lPairs) {
                val key = decodeQueryComponent(pair.substringBefore('=')).lowercase(Locale.ROOT)
                if (key != "username" && key != "password") {
                    merged.add(pair)
                }
            }
            return "$loginScheme://$loginAuthority$prefixPath/player_api.php?${merged.joinToString("&")}"
        }

        if (lSegments.size >= 2) {
            val route = lSegments[lSegments.size - 2].lowercase(Locale.ROOT)
            val file = lSegments.last()
            if (route in streamRoutes && isStreamFile(file)) {
                val encUser = encodePathSegment(username)
                val encPass = encodePathSegment(password)
                return "$loginScheme://$loginAuthority$prefixPath/$route/$encUser/$encPass/$file"
            }
        }
        return url
    }

    private fun isStreamFile(file: String): Boolean {
        val dot = file.lastIndexOf('.')
        if (dot <= 0 || dot == file.lastIndex) return false
        val id = file.substring(0, dot)
        val ext = file.substring(dot + 1)
        return digitsOnly.matches(id) && extPattern.matches(ext)
    }

    /**
     * Exact match to Rust `ENCODE_IN_PATH` in `Core/src/xtream.rs`:
     * leaves ASCII alphanumerics and `- . _ ~` unescaped; percent-encodes all other UTF-8 bytes as uppercase `%XX`.
     */
    internal fun encodePathSegment(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (raw in bytes) {
            val b = raw.toInt() and 0xFF
            val isUnreserved =
                (b in 'A'.code..'Z'.code) ||
                    (b in 'a'.code..'z'.code) ||
                    (b in '0'.code..'9'.code) ||
                    b == '-'.code || b == '.'.code || b == '_'.code || b == '~'.code
            if (isUnreserved) {
                out.append(b.toChar())
            } else {
                out.append('%')
                out.append("0123456789ABCDEF"[b ushr 4])
                out.append("0123456789ABCDEF"[b and 0x0F])
            }
        }
        return out.toString()
    }

    private fun encodeQueryComponent(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private fun decodeQueryComponent(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
