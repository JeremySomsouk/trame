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
