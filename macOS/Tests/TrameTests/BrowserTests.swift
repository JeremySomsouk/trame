import Foundation
import Testing

@testable import Trame

@Test func catalogSearchMatchesTitlesSourcesAndGroups() async throws {
  let news = Film(url: URL(filePath: "/a"), title: "Été à Paris", group: "Régions", source: "Télé")
  let music = Film(url: URL(filePath: "/b"), title: "Jazz", group: "Musique", source: "Radio")
  let index = try await BrowserCollection.build(films: [news, music])
  #expect(index.groups == ["Musique", "Régions"])
  #expect(try await index.matches(text: "ete", group: "") == [news])
  #expect(try await index.matches(text: "TELE", group: "") == [news])
  #expect(try await index.matches(text: "regi", group: "Régions") == [news])
  #expect(try await index.matches(text: "PARIS", group: "Musique").isEmpty)
  var catalog = LibraryIndex()
  catalog.all = [news, music]
  catalog.byKey = [news.libraryKey: 0, music.libraryKey: 1]
  #expect(try await catalog.favorites(for: [music.libraryKey, "unknown"]) == [music])
  #expect(try await catalog.favorites(for: [music.libraryKey, news.libraryKey]) == [news, music])
}

@Test func homeCapsBothSectionsAndSkipsAllKnownRecentTitles() async throws {
  let films = (0..<24).map {
    Film(
      url: URL(filePath: "/film-\($0)"), title: "Film \($0)", group: "",
      source: "Archive", kind: $0.isMultiple(of: 2) ? .movies : .series)
  }
  let keys = Dictionary(
    uniqueKeysWithValues: films.enumerated().map { ($0.element.libraryKey, $0.offset) })
  let index = LibraryIndex(all: films, byKey: keys)
  let watched = stride(from: 18, through: 0, by: -2).map { films[$0] }
  let result = try await HomeSelection.build(
    index: index, activity: LibraryActivity(recent: watched.map(\.libraryKey)))
  #expect(result.recent == Array(watched.prefix(8)))
  #expect(result.recommendations == [20, 22, 1, 3, 5, 7, 9, 11].map { films[$0] })
}
