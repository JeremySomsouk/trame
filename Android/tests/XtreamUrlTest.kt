package app.trame.player

fun main() {
    // 1. Redact live, movie, and series episode URLs
    check(
        XtreamUrl.redact("https://example.test/panel/live/user+name/p%2Fa%26ss/42.m3u8") ==
            "xtream://example.test/panel/live/42.m3u8"
    )
    check(
        XtreamUrl.redact("http://iptv.local:8080/movie/alice/secret/98765.mkv") ==
            "xtream://iptv.local:8080/movie/98765.mkv"
    )
    check(
        XtreamUrl.redact("https://example.test/series/u/p/777.mp4") ==
            "xtream://example.test/series/777.mp4"
    )

    // 2. Redact get_series_info URLs while keeping non-credential query params
    check(
        XtreamUrl.redact("https://example.test/panel/player_api.php?tenant=demo&username=u%2B1&password=p%2F2&action=get_series_info&series_id=42") ==
            "xtream://example.test/panel/player_api.php?tenant=demo&action=get_series_info&series_id=42"
    )

    // 3. Idempotent on already-logical URLs and leaves non-Xtream URLs untouched
    check(XtreamUrl.redact("xtream://example.test/movie/99.mkv") == "xtream://example.test/movie/99.mkv")
    check(XtreamUrl.redact("https://cdn.example.com/hls/master.m3u8") == "https://cdn.example.com/hls/master.m3u8")
    check(XtreamUrl.redact("content://com.android.providers/media/12") == "content://com.android.providers/media/12")
    check(XtreamUrl.redact("android.resource://app.trame.player/raw/corail") == "android.resource://app.trame.player/raw/corail")

    // 4. scopeKey matches login URLs and redacted URLs across password changes
    val loginOld = "https://example.test/panel/player_api.php?tenant=demo&username=user+name&password=old%2Fpass&action=get_vod_streams"
    val loginNew = "https://EXAMPLE.TEST/panel/player_api.php?tenant=demo&username=user+name&password=new%26pass&action=get_vod_streams"
    val redactedMovie = "xtream://example.test/panel/movie/98765.mkv"
    val redactedSeries = "xtream://example.test/panel/player_api.php?tenant=demo&action=get_series_info&series_id=42"
    check(XtreamUrl.scopeKey(loginOld) == "example.test/panel")
    check(XtreamUrl.scopeKey(loginNew) == "example.test/panel")
    check(XtreamUrl.scopeKey(redactedMovie) == "example.test/panel")
    check(XtreamUrl.scopeKey(redactedSeries) == "example.test/panel")

    // 5. Resolve round-trips special characters matching Rust Core ENCODE_IN_PATH
    val login = "https://example.test/panel/player_api.php?tenant=demo&username=user%2Bname&password=p%2Fa%26ss&action=get_vod_streams"
    val resolvedMovie = XtreamUrl.resolve(redactedMovie, login)
    check(resolvedMovie == "https://example.test/panel/movie/user%2Bname/p%2Fa%26ss/98765.mkv")

    val resolvedSeries = XtreamUrl.resolve(redactedSeries, login)
    check(resolvedSeries == "https://example.test/panel/player_api.php?username=user%2Bname&password=p%2Fa%26ss&tenant=demo&action=get_series_info&series_id=42")

    // Non-logical URLs pass through resolve unchanged
    check(XtreamUrl.resolve("https://cdn.example.com/v.mp4", login) == "https://cdn.example.com/v.mp4")
    check(XtreamUrl.resolve(redactedMovie, null) == redactedMovie)

    // 6. sectionCategoryCode and accountKey detect Live / Movies / Series Xtream sources
    val liveUrl = "https://example.test/panel/player_api.php?username=alice&password=pw"
    val moviesUrl = "https://example.test/panel/player_api.php?username=alice&password=pw&action=get_vod_streams"
    val seriesUrl = "https://example.test/panel/player_api.php?username=alice&password=pw&action=get_series"
    val m3uUrl = "https://example.test/playlist.m3u"
    check(XtreamUrl.sectionCategoryCode(liveUrl) == 1)
    check(XtreamUrl.sectionCategoryCode(moviesUrl) == 2)
    check(XtreamUrl.sectionCategoryCode(seriesUrl) == 3)
    check(XtreamUrl.sectionCategoryCode(m3uUrl) == null)
    check(XtreamUrl.accountKey(liveUrl) == "example.test/panel|alice")
    check(XtreamUrl.accountKey(moviesUrl) == XtreamUrl.accountKey(seriesUrl))
    check(XtreamUrl.accountKey(m3uUrl) == null)
}
