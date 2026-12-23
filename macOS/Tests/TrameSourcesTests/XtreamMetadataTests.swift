import Foundation
import Testing

@testable import TrameSources

@Test func xtreamURLRedactionAndActionBuilders() throws {
  // Stream redaction with credentials, port, and prefix
  #expect(
    XtreamURL.redact("https://panel.example:8443/live/alice/secret/101.ts")
      == "xtream://panel.example:8443/live/101.ts")
  #expect(
    XtreamURL.redact("http://panel.example/iptv/movie/alice/secret/42.mkv")
      == "xtream://panel.example/iptv/movie/42.mkv")
  #expect(
    XtreamURL.redact(
      "https://panel.example/player_api.php?username=alice&password=secret&action=get_series_info&series_id=99"
    ) == "xtream://panel.example/series/99")
  // Already redacted or non-Xtream URL passes through
  #expect(XtreamURL.redact("xtream://panel.example/movie/42.mkv") == "xtream://panel.example/movie/42.mkv")
  #expect(XtreamURL.redact("https://cdn.example/video.m3u8") == "https://cdn.example/video.m3u8")

  // Scope key matching
  let login = try #require(URL(string: "https://panel.example:8443/iptv/player_api.php?username=a&password=b"))
  let movie = try #require(URL(string: "https://panel.example:8443/iptv/movie/a/b/42.mkv"))
  let live = try #require(URL(string: "https://panel.example:8443/iptv/live/a/b/101.ts"))
  #expect(XtreamURL.scopeKey(for: login) == "panel.example:8443/iptv")
  #expect(XtreamURL.scopeKey(for: movie) == "panel.example:8443/iptv")

  let vodInfo = try #require(XtreamURL.vodInfoURL(loginURL: login, streamURL: movie))
  #expect(vodInfo.absoluteString.contains("action=get_vod_info"))
  #expect(vodInfo.absoluteString.contains("vod_id=42"))

  let epgURL = try #require(XtreamURL.shortEpgURL(loginURL: login, streamURL: live))
  #expect(epgURL.absoluteString.contains("action=get_short_epg"))
  #expect(epgURL.absoluteString.contains("stream_id=101"))
}

@Test func xtreamMetadataTrailerDurationAndEpgParsing() throws {
  // Trailer normalization
  #expect(
    XtreamURL.normalizeTrailer("dQw4w9WgXcQ")?.absoluteString
      == "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
  #expect(
    XtreamURL.normalizeTrailer("https://youtu.be/dQw4w9WgXcQ")?.absoluteString
      == "https://www.youtube.com/watch?v=dQw4w9WgXcQ")
  #expect(XtreamURL.normalizeTrailer("javascript:alert(1)") == nil)

  // Duration formatting
  #expect(XtreamURL.formatDuration(raw: "01:42:10", seconds: nil) == "1h 42m")
  #expect(XtreamURL.formatDuration(raw: nil, seconds: 2880) == "48 min")

  // VOD info parsing
  let vodJSON = Data("""
  {
    "info": {
      "plot": "<p>Un <b>voyage</b> inoubliable &amp; intense.</p>",
      "genre": "Aventure, Drame",
      "director": "Claire Denis",
      "cast": "Jean, Marie",
      "releasedate": "2024-05-12",
      "rating": "8.4",
      "duration_secs": 6120,
      "youtube_trailer": "dQw4w9WgXcQ"
    }
  }
  """.utf8)
  let vod = try #require(XtreamURL.parseVodInfo(data: vodJSON))
  #expect(vod.plot == "Un voyage inoubliable & intense.")
  #expect(vod.genres == "Aventure, Drame")
  #expect(vod.director == "Claire Denis")
  #expect(vod.year == 2024)
  #expect(vod.duration == "1h 42m")
  #expect(vod.trailerURL?.absoluteString == "https://www.youtube.com/watch?v=dQw4w9WgXcQ")

  // Base64 Short EPG parsing
  let nowTs = Int(Date().timeIntervalSince1970)
  let titleNow = Data("Journal du soir".utf8).base64EncodedString()
  let descNow = Data("Actualités internationales".utf8).base64EncodedString()
  let titleNext = Data("Film de 21h".utf8).base64EncodedString()
  let epgJSON = Data("""
  {
    "epg_listings": [
      { "title": "\(titleNow)", "description": "\(descNow)", "start_timestamp": "\(nowTs - 600)", "stop_timestamp": "\(nowTs + 1200)" },
      { "title": "\(titleNext)", "description": "", "start_timestamp": "\(nowTs + 1200)", "stop_timestamp": "\(nowTs + 4800)" }
    ]
  }
  """.utf8)
  let epg = try #require(XtreamURL.parseShortEpg(data: epgJSON))
  #expect(epg.schedule.map(\.title) == ["Journal du soir", "Film de 21h"])
  #expect(epg.now?.title == "Journal du soir")
  #expect(epg.now?.summary == "Actualités internationales")
  #expect(epg.next?.title == "Film de 21h")
  let frac = try #require(epg.now?.progress())
  #expect(frac > 0.2 && frac < 0.5)
}
