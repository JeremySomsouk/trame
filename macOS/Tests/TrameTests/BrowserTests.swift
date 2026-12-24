import Foundation
import TrameMedia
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

@Test func relatedBranchesAndMetadataAreAvailableBeyondTheProviderFolder() async throws {
  func movie(_ id: String, _ group: String, _ facets: [String]? = nil) -> Film {
    Film(url: URL(filePath: "/" + id), title: id, group: group, source: "Catalogue",
         kind: .movies, facets: facets)
  }
  let action = movie("A", "France › Genres › FR - ACTION", ["Genres › Aventure"])
  let unrelated = movie("B", "Indépendants")
  let netflix = movie("C", "France › Plateformes › FR - NETFLIX")
  let comedy = movie("D", "France › Genres › FR - COMEDIE")
  let adventure = movie("E", "Anglophone › EN - MOVIES", ["Genres › Aventure", "Années › 2020 › 2025"])
  let films = [action, unrelated, netflix, comedy, adventure]
  let browser = try await BrowserCollection.build(films: films)
  #expect(try await browser.matches(text: "2025", group: "Genres") == [adventure])
  #expect(try await browser.matches(text: "", group: "Genres › Aventure") == [action, adventure])
  let keys = Dictionary(uniqueKeysWithValues: films.enumerated().map { ($0.element.libraryKey, $0.offset) })
  let home = try await HomeSelection.build(index: LibraryIndex(all: films, byKey: keys),
                                           activity: LibraryActivity(recent: [action.libraryKey]))
  #expect(home.recommendations == [adventure, comedy, netflix, unrelated])
}

@Test func interfaceTranslationsCoverAllLanguagesAndBelgianRegions() throws {
  let labels = ["fr": "Bibliothèque", "en": "Library", "es": "Biblioteca", "it": "Libreria",
               "de": "Mediathek", "nl": "Bibliotheek", "fr-BE": "Bibliothèque",
               "nl-BE": "Bibliotheek", "de-BE": "Mediathek"]
  for (tag, _) in InterfaceLanguage.options {
    #expect(InterfaceLanguage.text("Bibliothèque", language: tag) == labels[tag])
  }
  let file = try #require(Bundle.cinemaResources.url(forResource: "interface", withExtension: "tsv"))
  let rows = try String(contentsOf: file, encoding: .utf8).split(whereSeparator: \.isNewline)
  var seen = Set<String>()
  for row in rows.dropFirst() {
    let cells = row.components(separatedBy: "\t")
    #expect(cells.count == 6)
    #expect(seen.insert(cells[0]).inserted)
    let slots = cells[0].matches(of: /\{[0-9]+\}/).map { String($0.output) }.sorted()
    for translation in cells.dropFirst() {
      #expect(!translation.isEmpty)
      #expect(translation.matches(of: /\{[0-9]+\}/).map { String($0.output) }.sorted() == slots)
    }
  }
}

@Test func multiTokenRankedSearchAndQuickDiscoveryFilters() async throws {
  let titleHit = Film(
    url: URL(filePath: "/1"), title: "Interstellar", group: "Anglophone › Films",
    source: "VOD", kind: .movies, facets: ["Genres › Science-Fiction", "Années › 2010 › 2014", "Éditions annoncées › 4K"])
  let facetOnlyHit = Film(
    url: URL(filePath: "/2"), title: "Autre Odyssey", group: "France › Films",
    source: "VOD", kind: .movies, facets: ["Réalisation › Interstellar Studio", "Années › 2010 › 2014", "Éditions annoncées › 4K"])
  let nonMatch = Film(
    url: URL(filePath: "/3"), title: "Comédie d’été", group: "France › Genres › FR - COMEDIE",
    source: "VOD", kind: .movies, facets: ["Genres › Comédie"])

  let browser = try await BrowserCollection.build(films: [facetOnlyHit, titleHit, nonMatch])
  // Multi-token search across title + facet + format ranks exact title hit ahead of facet-only hit
  let ranked = try await browser.matches(text: "interstellar 2014 4k", group: "")
  #expect(ranked == [titleHit, facetOnlyHit])

  // Diacritic-insensitive multi-token search across title and group
  #expect(try await browser.matches(text: "ete france", group: "") == [nonMatch])

  // Root quick filters surface 4K, genres, decade, and root countries without bare meta-roots
  let rootChips = browser.quickFilters(currentGroup: "", limit: 8)
  let chipPaths = rootChips.map(\.path)
  #expect(chipPaths.contains("Éditions annoncées › 4K"))
  #expect(chipPaths.contains("Genres › Science-Fiction"))
  #expect(!chipPaths.contains("Genres"))
  #expect(!chipPaths.contains("Éditions annoncées"))

  // Drill-down breadcrumbs expose clearsTo and child sub-groups
  let drilled = browser.quickFilters(currentGroup: "France", limit: 8)
  #expect(drilled.first?.active == true)
  #expect(drilled.first?.clearsTo == "")
  #expect(drilled.contains(where: { !$0.active && $0.path == "France › Genres" }))
}

@Test func filteredCatalogDoesNotExposeLockedOrAdultTitles() async throws {
  let films = ["Sports", "Locked › Sports", "XXX", "News"].enumerated().map { i, group in
    Film(url: URL(filePath: "/channel-\(i)"), title: i == 3 ? "18+" : "Public", group: group, source: "Test")
  }
  let visible = LibraryIndex(all: films).filtered(groups: ["Locked"], adult: true)
  #expect(visible.all == [films[0]])
  #expect(visible.byKey.count == 1)
  #expect(visible.byRedactedURL.count == 1)
  #expect(try await visible.favorites(for: Set(films.map(\.libraryKey))) == [films[0]])
}

@Test func catalogPerformanceProbe() async throws {
  guard ProcessInfo.processInfo.environment["TRAME_TIMINGS"] != nil else { return }
  let films = (0..<50_000).map { i in
    Film(url: URL(filePath: "/channel-\(i)"), title: "Channel \(i)", group: "Region \(i % 40)",
         source: "Test", kind: .live)
  }
  let start = ContinuousClock.now
  let index = try await BrowserCollection.build(films: films)
  let built = ContinuousClock.now
  for _ in 0..<5 {
    let before = ContinuousClock.now
    let matches = try await index.matches(text: "channel 47893", group: "")
    #expect(matches.count == 1)
    print("search", before.duration(to: .now))
  }
  let filtering = ContinuousClock.now
  let visible = LibraryIndex(all: films).filtered(groups: ["Region 2"], adult: true)
  #expect(visible.all.count == 48750)
  print("build", start.duration(to: built), "filter", filtering.duration(to: .now))
}

@Test func xmlGuideMatchesDisplayNamesAndTimeZones() throws {
  let formatter = DateFormatter()
  formatter.locale = Locale(identifier: "en_US_POSIX")
  formatter.dateFormat = "yyyyMMddHHmmss Z"
  formatter.timeZone = TimeZone(secondsFromGMT: 7200)
  let start = Date()
  let end = start.addingTimeInterval(3600)
  let url = URL.temporaryDirectory.appending(path: UUID().uuidString)
  defer { try? FileManager.default.removeItem(at: url) }
  try """
    <tv><channel id="station"><display-name>Local</display-name><display-name>Regional   TV</display-name></channel>
    <channel id="other"><display-name>Local</display-name></channel>
    <programme channel="other" start="\(formatter.string(from: start))" stop="\(formatter.string(from: end))">
    <title>Other show</title></programme>
    <programme channel="station" start="\(formatter.string(from: start))" stop="\(formatter.string(from: end))">
    <title>News &amp; Sport</title></programme></tv>
    """.write(to: url, atomically: true, encoding: .utf8)
  let guide = try XMLGuide.read(url)
  #expect(guide.programmes(id: nil, name: "local").isEmpty)
  #expect(guide.programmes(id: "other", name: "Regional TV").first?.title == "Other show")
  #expect(guide.programmes(id: "unknown", name: " regional tv ").first?.title == "News & Sport")
  let program = try #require(guide.programmes(id: "station", name: "Renamed").first)
  #expect(program.title == "News & Sport")
  #expect(abs(program.start.timeIntervalSince(start)) < 1)
  #expect(program.end.timeIntervalSince(program.start) == 3600)
  try "<tv/>".write(to: url, atomically: true, encoding: .utf8)
  #expect(throws: (any Error).self) { try XMLGuide.read(url) }
}

@Test func asciiFoldAndRankingPreserveProviderSearch() async throws {
  #expect(BrowserCollection.fold(" !!AC+ / TEST_1...") == "ac+ test 1")
  #expect(BrowserCollection.fold("Été & Œuvre") == "ete oeuvre")
  let films = ["AC+", "Radio AC+", "AC+ Talk"].map {
    Film(url: URL(filePath: "/\($0)"), title: $0, group: "Live", source: "Fixture")
  }
  let index = try await BrowserCollection.build(films: films)
  #expect(try await index.matches(text: "AC+", group: "") == [films[0], films[2], films[1]])
}

@Test func movieEditionsGroupOnlyOnUnfilteredShelf() async throws {
  let films = ["Title [HD]", "Title [4K]", "Title"].enumerated().map { i, title in
    Film(url: URL(filePath: "/movie-\(i)"), title: title, group: "", source: "Test", kind: .movies,
         year: i == 2 ? 2002 : 2022)
  }
  let shelf = try await BrowserCollection.build(films: films, kind: .movies)
  #expect(try await shelf.matches(text: "", group: "", groupEditions: true) == [films[0], films[2]])
  #expect(try await shelf.matches(text: "title", group: "", groupEditions: true) == films)
}

@Test func localGuideHandlesGapsAndProgrammeBoundaries() throws {
  let channel = Film(
    url: URL(filePath: "/test"), title: "Test", group: "", source: "Test", tvgId: "one")
  let start = Date()
  let middle = start.addingTimeInterval(60)
  let end = middle.addingTimeInterval(60)
  var guide = GuideIndex()
  guide.rows["one"] = [
    Broadcast(title: "News", start: start, end: middle),
    Broadcast(title: "Sport", start: middle, end: end),
  ]
  let restored = try JSONDecoder().decode(GuideIndex.self, from: JSONEncoder().encode(guide))
  #expect(restored.nowNext(for: channel, at: start.addingTimeInterval(-1))?.now == nil)
  #expect(restored.nowNext(for: channel, at: start)?.now?.title == "News")
  #expect(restored.nowNext(for: channel, at: start)?.next?.title == "Sport")
  #expect(restored.nowNext(for: channel, at: middle)?.now?.title == "Sport")
  #expect(restored.nowNext(for: channel, at: end) == nil)
}
