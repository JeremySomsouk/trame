package app.trame.player

fun main() {
    val aliases = GuideNames()
    aliases.add("one", "Local")
    aliases.add("two", " LOCAL ")
    aliases.add("two", "local")
    aliases.add("two", "Regional   TV+")
    val keys = mutableMapOf<String, String?>()
    aliases.forEachAlias { name, id -> keys[name] = id }
    check(keys["local"] == null)
    check(keys[guideName(" Regional TV+ ")] == "two")
    check(keys["regional tv"] == null)

    val block = listOf(EpgProgram("Film", null, 0, GUIDE_SLOT * 2))
    check(block.guideSlots(0) == ("Film" to "→"))
    check(block.guideSlots(GUIDE_SLOT) == ("Film" to "—"))
    check(block.guideSlots(GUIDE_SLOT * 2) == ("—" to "—"))
    val split = listOf(EpgProgram("A", null, 0, GUIDE_SLOT), EpgProgram("B", null, GUIDE_SLOT, GUIDE_SLOT * 2))
    check(split.guideSlots(0) == ("A" to "B"))

    val news = EpgProgram("News", null, 100, 200)
    val sport = EpgProgram("Sport", null, 200, 300)
    val schedule = listOf(news, sport)
    check(schedule.nowNext(99)?.now == null)
    check(schedule.nowNext(100)?.now == news)
    check(schedule.nowNext(150)?.next == sport)
    check(schedule.nowNext(200)?.now == sport)
    check(schedule.nowNext(300) == null)

    // 1. Clean text strips HTML, collapses whitespace, and filters placeholders
    check(TitleInfo.cleanText("  <p>Un <b>film</b>\n\td'action.</p>  ") == "Un film d'action.")
    check(TitleInfo.cleanText("N/A") == null)
    check(TitleInfo.cleanText("0") == null)
    check(TitleInfo.cleanText("null") == null)
    check(TitleInfo.cleanText("   ") == null)

    // 2. Duration formatting handles HH:MM:SS, seconds, and minute strings
    check(TitleInfo.formatDuration("02:15:10") == "2 h 15")
    check(TitleInfo.formatDuration("01:00:00") == "1 h")
    check(TitleInfo.formatDuration("00:48:40") == "49 min")
    check(TitleInfo.formatDuration(null, 5400L) == "1 h 30")
    check(TitleInfo.formatDuration("45") == "45 min")
    check(TitleInfo.formatDuration("00:00:00") == null)

    // 3. Rating formatting handles 10-based, comma decimals, and 5-based fallback
    check(TitleInfo.formatRating("7.8") == "7.8")
    check(TitleInfo.formatRating("8,4") == "8.4")
    check(TitleInfo.formatRating(null, 4.2) == "8.4")
    check(TitleInfo.formatRating("0", 0.0) == null)

    // 4. Year extraction handles ISO release dates and parenthesized title years
    check(TitleInfo.extractYear("2024-05-12") == "2024")
    check(TitleInfo.extractYear(null, "FR - Dune (2021) 4K") == "2021")
    check(TitleInfo.extractYear("unknown") == null)

    // 5. Xtream get_vod_info URL derivation preserves credentials and extra params
    val vodUrl = TitleInfo.vodInfoUrl(
        "https://example.test/panel/player_api.php?tenant=demo&username=u%2B1&password=p%2F2&action=get_vod_streams",
        "https://example.test/panel/movie/u%2B1/p%2F2/98765.mkv"
    )
    check(vodUrl == "https://example.test/panel/player_api.php?tenant=demo&username=u%2B1&password=p%2F2&action=get_vod_info&vod_id=98765")
    check(TitleInfo.vodInfoUrl("https://example.test/list.m3u", "https://example.test/movie/1.mp4") == null)
    check(TitleInfo.vodInfoUrl("https://example.test/player_api.php?username=u&password=p", "https://example.test/movie/abc.mp4") == null)

    // 6. Merge prefers remote fields while retaining local fallbacks
    val local = TitleDetails(plot = "Local note", genres = "Action", director = "A", year = "2023", remoteLoaded = false)
    val remote = TitleDetails(plot = "Remote synopsis", rating = "8.1", duration = "1 h 52", remoteLoaded = true)
    val merged = TitleInfo.merge(remote, local)
    check(merged.plot == "Remote synopsis")
    check(merged.genres == "Action")
    check(merged.director == "A")
    check(merged.year == "2023")
    check(merged.rating == "8.1")
    check(merged.duration == "1 h 52")
    check(merged.remoteLoaded)

    // 7. YouTube trailer normalization
    check(TitleInfo.youtubeTrailerUrl("dQw4w9WgXcQ") == "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
    check(TitleInfo.youtubeTrailerUrl("https://youtu.be/abc123456") == "https://youtu.be/abc123456")
    check(TitleInfo.youtubeTrailerUrl("N/A") == null)

    // 8. Short EPG URL derivation & Base64 field decoding
    val epgUrl = TitleInfo.shortEpgUrl(
        "https://example.test/player_api.php?username=u&password=p&action=get_live_streams",
        "https://example.test/live/u/p/4321.m3u8"
    )
    check(epgUrl == "https://example.test/player_api.php?username=u&password=p&action=get_short_epg&stream_id=4321&limit=4")
    val b64 = java.util.Base64.getEncoder().encodeToString("Journal de 20h".toByteArray(Charsets.UTF_8))
    check(TitleInfo.decodeEpgField(b64) == "Journal de 20h")
    check(TitleInfo.decodeEpgField("Plain Title") == "Plain Title")
}
