import Foundation
import Testing
import TrameSources

@testable import Trame

@Test func watchProgressResumeThresholds() {
  let tooEarly = WatchProgress(position: 9.5, duration: 120)
  #expect(tooEarly.resumePosition == 0)

  let midFilm = WatchProgress(position: 320, duration: 1000)
  #expect(midFilm.resumePosition == 320)
  #expect(abs(midFilm.fraction - 0.32) < 0.0001)

  let nearEnd = WatchProgress(position: 920, duration: 1000)
  #expect(nearEnd.resumePosition == 0)

  let liveStream = WatchProgress(position: 500, duration: 0)
  #expect(liveStream.resumePosition == 0)
  #expect(liveStream.fraction == 0)
}

@Test func vaultBackupRoundTripAndWrongPassphrase() throws {
  let payload = BackupPayload(
    v: 2,
    sources: [
      BackupSource(
        uri: "https://example.test/player_api.php?username=alice&password=secret",
        name: "Example",
        kind: "xtream")
    ],
    favorites: ["https://example.test/movie/alice/secret/42.mkv"],
    recent: ["https://example.test/movie/alice/secret/42.mkv"],
    progress: [
      BackupProgress(
        url: "https://example.test/movie/alice/secret/42.mkv",
        positionMs: 125_000, durationMs: 600_000)
    ],
    preferences: BackupPreferences(
      language: "fr",
      preferredAudio: "fr",
      preferredSubtitle: "off",
      subtitleSize: "large",
      sortOrder: "RATING_DESC",
      tvGridMode: true),
    episodeProgress: [
      BackupEpisodeProgress(
        seriesUrl: "https://example.test/player_api.php?username=alice&password=secret&action=get_series_info&series_id=99",
        episodeUrl: "https://example.test/series/alice/secret/1001.mkv",
        episodeTitle: "Pilot",
        season: 1,
        episodeNum: 1,
        positionMs: 300_000,
        durationMs: 2_400_000,
        watched: false)
    ],
    seriesTracks: [
      BackupSeriesTrack(
        seriesUrl: "https://example.test/player_api.php?username=alice&password=secret&action=get_series_info&series_id=99",
        audioLang: "en",
        subtitleLang: "fr")
    ]
  )

  let encrypted = try Vault.encryptBackup(payload, passphrase: "correct horse battery staple")
  let decoded = try Vault.decryptBackup(encrypted, passphrase: "correct horse battery staple")
  #expect(decoded.v == 2)
  // Credentials must be redacted in backup payloads.
  #expect(decoded.favorites == ["xtream://example.test/movie/42.mkv"])
  #expect(decoded.progress.first?.url == "xtream://example.test/movie/42.mkv")
  #expect(decoded.episodeProgress?.first?.seriesUrl == "xtream://example.test/series/99")
  #expect(decoded.episodeProgress?.first?.episodeUrl == "xtream://example.test/series/1001.mkv")
  #expect(decoded.seriesTracks?.first?.audioLang == "en")
  #expect(decoded.preferences.sortOrder == "RATING_DESC")
  #expect(decoded.preferences.tvGridMode == true)

  #expect(throws: (any Error).self) {
    _ = try Vault.decryptBackup(encrypted, passphrase: "wrong passphrase")
  }
}

@Test func crossPlatformBackupResolutionAndSorting() async throws {
  let movieURL = try #require(URL(string: "https://panel.test/movie/alice/secret/42.mkv"))
  let oldMovieURL = try #require(URL(string: "https://panel.test/movie/alice/secret/10.mkv"))
  let seriesURL = try #require(
    URL(string: "https://panel.test/player_api.php?username=alice&password=secret&action=get_series_info&series_id=99"))

  let filmA = Film(
    url: movieURL, title: "Zeta", group: "Drama", source: "Panel",
    kind: .movies, plot: "Recent hit", added: 2000, rating: 9.1, year: 2024)
  let filmB = Film(
    url: oldMovieURL, title: "Alpha", group: "Drama", source: "Panel",
    kind: .movies, plot: "Classic", added: 1000, rating: 7.4, year: 2010)
  let show = Film(
    url: seriesURL, title: "Horizon", group: "Sci-Fi", source: "Panel",
    opensEpisodes: true, kind: .series, added: 3000, rating: 8.5, year: 2025)

  let films = [filmA, filmB, show]
  let index = LibraryIndex(
    all: films,
    byKey: Dictionary(uniqueKeysWithValues: films.enumerated().map { ($0.element.libraryKey, $0.offset) }),
    byRedactedURL: Dictionary(uniqueKeysWithValues: films.enumerated().map { ($0.element.redactedKey, $0.offset) })
  )

  // Android-style redacted keys must resolve to full-credential macOS library keys.
  #expect(index.resolveLibraryKey("xtream://panel.test/movie/42.mkv") == filmA.libraryKey)
  #expect(index.resolveLibraryKey("xtream://panel.test/series/99") == show.libraryKey)

  let androidActivity = LibraryActivity(
    favorites: ["xtream://panel.test/movie/42.mkv"],
    recent: ["xtream://panel.test/movie/42.mkv"],
    progress: ["xtream://panel.test/movie/42.mkv": WatchProgress(position: 120, duration: 1000)])
  let migrated = index.migrateActivity(androidActivity)
  #expect(migrated.favorites == [filmA.libraryKey])
  #expect(migrated.recent == [filmA.libraryKey])
  #expect(migrated.progress[filmA.libraryKey]?.position == 120)

  // Sorting in BrowserCollection
  let snapshot = try await BrowserCollection.build(films: [filmB, filmA, show])
  #expect(try await snapshot.matches(text: "", group: "", sort: .recentlyAdded).map(\.title) == ["Horizon", "Zeta", "Alpha"])
  #expect(try await snapshot.matches(text: "", group: "", sort: .topRated).map(\.title) == ["Zeta", "Horizon", "Alpha"])
  #expect(try await snapshot.matches(text: "", group: "", sort: .newestYear).map(\.title) == ["Horizon", "Zeta", "Alpha"])
  #expect(try await snapshot.matches(text: "", group: "", sort: .alphabetical).map(\.title) == ["Alpha", "Horizon", "Zeta"])

  // HomeSelection shelves
  let home = try await HomeSelection.build(index: index, activity: migrated)
  #expect(home.continueWatching.map(\.title) == ["Zeta"])
  #expect(home.recentMovies.map(\.title) == ["Zeta", "Alpha"])
  #expect(home.recentSeries.map(\.title) == ["Horizon"])
  #expect(home.favorites.map(\.title) == ["Zeta"])
}

@Test func nextUnwatchedSkipsCompletedEpisodesAndFillsGaps() {
  #expect(Library.nextUnwatched(count: 4, after: 1, watched: [0, 1, 2]) == 3)
  #expect(Library.nextUnwatched(count: 4, after: 3, watched: [0, 2, 3]) == 1)
  #expect(Library.nextUnwatched(count: 4, after: 3, watched: [0, 1, 2, 3]) == nil)
}
