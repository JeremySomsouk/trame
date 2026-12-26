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
