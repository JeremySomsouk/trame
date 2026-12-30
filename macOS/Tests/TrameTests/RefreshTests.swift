import Foundation
import Testing
import TrameMedia

@testable import Trame

@MainActor @Test func refreshPerformanceProbe() async throws {
  guard ProcessInfo.processInfo.environment["TRAME_TIMINGS"] != nil else { return }
  for count in [10000, 50000, 100000] {
    let dir = URL.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: dir) }
    let store = LibraryStore(directory: dir)
    let origin = dir.appending(path: "test.m3u")
    let films = (0..<count).map { i in
      Film(
        url: URL(filePath: "/channel-\(i)"), title: "Channel \(i)", group: "Region \(i % 40)",
        source: "Test", kind: .live)
    }
    for i in 0...5 {
      let start = ContinuousClock.now
      let result: CatalogChange = await withCheckedContinuation { c in
        store.add([.init(films: films, origin: origin, validators: nil)]) {
          c.resume(returning: $0)
        }
      }
      let added = ContinuousClock.now
      let update = SourceUpdate(films: nil, validators: nil)
      let refreshed: CatalogChange = await withCheckedContinuation { c in
        store.refresh([origin: update]) { c.resume(returning: $0) }
      }
      let done = ContinuousClock.now
      #expect(result.error == nil && refreshed.error == nil)
      let lib = Library(directory: dir)
      while !lib.ready { try await Task.sleep(for: .milliseconds(2)) }
      let loaded = ContinuousClock.now
      let channels = lib.liveChannels(around: films[count / 2])
      let end = ContinuousClock.now
      #expect(channels.count == 120)
      let visible = LibraryIndex(all: films).filtered(groups: ["Region 2"], adult: true)
      #expect(visible.all.count == count - count / 40)
      print(
        "probe", count, i, start.duration(to: added), added.duration(to: done),
        done.duration(to: loaded), loaded.duration(to: end), end.duration(to: .now))
    }
  }
}

@MainActor @Test func unchangedRefreshSurvivesRestartWithoutReindexing() async throws {
  let dir = URL.temporaryDirectory.appending(path: UUID().uuidString)
  defer { try? FileManager.default.removeItem(at: dir) }
  let store = LibraryStore(directory: dir)
  let origin = dir.appending(path: "test.m3u")
  let film = Film(
    url: dir.appending(path: "live"), title: "News", group: "", source: "Test", kind: .live)
  let added: CatalogChange = await withCheckedContinuation { c in
    store.add([.init(films: [film], origin: origin, validators: nil)]) { c.resume(returning: $0) }
  }
  let initial = try #require(added.index?.sources.first?.updatedAt)
  let path = dir.appending(path: "library.json")
  let baseline = try Data(contentsOf: path)
  try await Task.sleep(for: .milliseconds(5))
  let update = SourceUpdate(films: nil, validators: nil)
  let refreshed: CatalogChange = await withCheckedContinuation { c in
    store.refresh([origin: update]) { c.resume(returning: $0) }
  }
  #expect(refreshed.index == nil && refreshed.error == nil)
  #expect(try Data(contentsOf: path) == baseline)
  let reopened = LibraryStore(directory: dir)
  let index: LibraryIndex = await withCheckedContinuation { c in
    reopened.load { index, _, _, _ in c.resume(returning: index) }
  }
  let restored = try #require(index.sources.first?.updatedAt)
  #expect(restored > initial)
  #expect(index.all.first == film)
  let snapshot = try Data(contentsOf: dir.appending(path: "sync.json"))
  let changed: CatalogChange = await withCheckedContinuation { c in
    store.refresh([origin: SourceUpdate(films: [], validators: nil)]) { c.resume(returning: $0) }
  }
  #expect(changed.index?.sources.first?.count == 0)
  try snapshot.write(to: dir.appending(path: "sync.json"))
  let latest: LibraryIndex = await withCheckedContinuation { c in
    LibraryStore(directory: dir).load { index, _, _, _ in c.resume(returning: index) }
  }
  #expect(latest.sources.first?.updatedAt == changed.index?.sources.first?.updatedAt)
}

@MainActor @Test func activeTabFiltersRefreshableSourcesBySection() async throws {
  let dir = URL.temporaryDirectory.appending(path: UUID().uuidString)
  defer { try? FileManager.default.removeItem(at: dir) }
  let store = LibraryStore(directory: dir)
  let liveURL = try #require(URL(string: "https://provider.test/player_api.php?username=u&password=p"))
  let vodURL = try #require(
    URL(string: "https://provider.test/player_api.php?username=u&password=p&action=get_vod_streams"))
  let seriesURL = try #require(
    URL(string: "https://provider.test/player_api.php?username=u&password=p&action=get_series"))
  let liveM3u = try #require(URL(string: "https://free.test/live.m3u"))

  let liveFilm = Film(
    url: try #require(URL(string: "https://provider.test/live/u/p/1.m3u8")),
    title: "Live 1", group: "", source: "provider.test", kind: .live)
  let vodFilm = Film(
    url: try #require(URL(string: "https://provider.test/movie/u/p/2.mkv")),
    title: "Movie 1", group: "", source: "provider.test · Films", kind: .movies)
  let seriesFilm = Film(
    url: try #require(
      URL(string: "https://provider.test/player_api.php?username=u&password=p&action=get_series_info&series_id=3")),
    title: "Series 1", group: "", source: "provider.test · Séries", opensEpisodes: true, kind: .series)
  let m3uFilm = Film(
    url: try #require(URL(string: "https://free.test/ch1.m3u8")),
    title: "Free Live", group: "", source: "free.test", kind: .live)

  let _: CatalogChange = await withCheckedContinuation { c in
    store.add([
      .init(films: [liveFilm], origin: liveURL, validators: nil),
      .init(films: [vodFilm], origin: vodURL, validators: nil),
      .init(films: [seriesFilm], origin: seriesURL, validators: nil),
      .init(films: [m3uFilm], origin: liveM3u, validators: nil),
    ]) { c.resume(returning: $0) }
  }

  let lib = Library(directory: dir)
  while !lib.ready { try await Task.sleep(for: .milliseconds(2)) }

  #expect(Set(lib.sources(for: nil).map(\.id)) == Set([liveURL, vodURL, seriesURL, liveM3u]))
  #expect(Set(lib.sources(for: .live).map(\.id)) == Set([liveURL, liveM3u]))
  #expect(lib.sources(for: .movies).map(\.id) == [vodURL])
  #expect(lib.sources(for: .series).map(\.id) == [seriesURL])
}
