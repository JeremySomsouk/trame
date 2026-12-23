import Foundation
import TrameMedia
import TrameSources

enum BrowserSortOrder: String, CaseIterable, Identifiable, Sendable {
  case defaultOrder = "DEFAULT"
  case recentlyAdded = "ADDED_DESC"
  case topRated = "RATING_DESC"
  case newestYear = "YEAR_DESC"
  case alphabetical = "TITLE_ASC"

  var id: String { rawValue }

  var labelKey: String {
    switch self {
    case .defaultOrder: "Par défaut"
    case .recentlyAdded: "Ajouts récents"
    case .topRated: "Mieux notés"
    case .newestYear: "Plus récents"
    case .alphabetical: "A–Z"
    }
  }
}

struct QuickFilter: Equatable, Hashable, Sendable {
  let path: String
  let rawLabel: String
  let count: Int
  var active = false
  var clearsTo: String? = nil
}

/// A snapshot shared by successive searches until the displayed catalog changes.
struct BrowserCollection: Sendable {
  let films: [Film]
  let groups: [String]
  let children: [String: [String]]
  let rolledUpCounts: [String: Int]
  private let sources: Set<String>

  private static let hiddenRoots: Set<String> = [
    "Genres", "Années", "Éditions annoncées", "Distribution", "Réalisation", "Pays",
  ]
  private static let editionOrder = ["4K", "HDR", "VOSTFR", "Dolby Audio", "HEVC"]

  static func fold(_ text: String) -> String {
    guard !text.isEmpty else { return "" }
    // Avoid Foundation transliteration and substring arrays for ASCII provider labels.
    if text.utf8.allSatisfy({ $0 < 128 }) {
      var bytes: [UInt8] = []
      bytes.reserveCapacity(text.utf8.count)
      var gap = false
      for byte in text.utf8 {
        switch byte {
        case 43, 48...57, 65...90, 97...122:
          if gap { bytes.append(32); gap = false }
          bytes.append((65...90).contains(byte) ? byte + 32 : byte)
        default: gap = !bytes.isEmpty
        }
      }
      return String(decoding: bytes, as: UTF8.self)
    }
    let expanded = text
      .replacingOccurrences(of: "œ", with: "oe")
      .replacingOccurrences(of: "Œ", with: "oe")
      .replacingOccurrences(of: "æ", with: "ae")
      .replacingOccurrences(of: "Æ", with: "ae")
      .replacingOccurrences(of: "ß", with: "ss")
      .folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX"))
    var words: [Substring] = []
    var start: String.Index?
    for index in expanded.indices {
      let ch = expanded[index]
      if ch.isLetter || ch.isNumber || ch == "+" {
        if start == nil { start = index }
      } else if let s = start {
        words.append(expanded[s..<index])
        start = nil
      }
    }
    if let s = start { words.append(expanded[s..<expanded.endIndex]) }
    return words.joined(separator: " ")
  }

  static func tokens(_ query: String, maxTokens: Int = 10) -> [String] {
    let folded = fold(query)
    guard !folded.isEmpty else { return [] }
    var seen = Set<String>()
    var result: [String] = []
    for part in folded.split(separator: " ") {
      let word = String(part)
      if seen.insert(word).inserted {
        result.append(word)
        if result.count >= maxTokens { break }
      }
    }
    return result
  }

  static func discoverFilters(
    rolledUp: [String: Int],
    children: [String: [String]],
    currentGroup: String,
    limit: Int = 10
  ) -> [QuickFilter] {
    if rolledUp.isEmpty && currentGroup.isEmpty { return [] }

    if !currentGroup.isEmpty {
      var result: [QuickFilter] = []
      let parts = currentGroup.components(separatedBy: " › ").filter { !$0.isEmpty }
      var ancestor = ""
      for (index, part) in parts.enumerated() {
        let previous = ancestor
        let node = ancestor.isEmpty ? part : ancestor + " › " + part
        let isLast = index == parts.count - 1
        result.append(
          QuickFilter(
            path: node, rawLabel: part, count: rolledUp[node] ?? 0,
            active: true, clearsTo: isLast ? previous : node))
        ancestor = node
      }
      let subNodes = (children[currentGroup] ?? [])
        .sorted {
          let lhs = rolledUp[$0] ?? 0
          let rhs = rolledUp[$1] ?? 0
          return lhs != rhs ? lhs > rhs : $0 < $1
        }
        .prefix(limit)
      for child in subNodes {
        let label = child.components(separatedBy: " › ").last ?? child
        result.append(QuickFilter(path: child, rawLabel: label, count: rolledUp[child] ?? 0))
      }
      return result
    }

    var picked: [QuickFilter] = []
    var seenPaths = Set<String>()
    var seenLabels = Set<String>()

    func tryAdd(_ path: String, maxTotal: Int = limit) {
      guard picked.count < maxTotal,
        let count = rolledUp[path], count > 0,
        seenPaths.insert(path).inserted
      else { return }
      let label = path.components(separatedBy: " › ").last ?? path
      guard seenLabels.insert(fold(label)).inserted else { return }
      picked.append(QuickFilter(path: path, rawLabel: label, count: count))
    }

    for edition in editionOrder {
      tryAdd("Éditions annoncées › \(edition)", maxTotal: min(3, limit))
    }

    let themes: Set<String> = ["Sport", "Documentaires", "Jeunesse et animation", "Plateformes"]
    let genreCandidates = (children["Genres"] ?? []) + (children[""] ?? []).filter { themes.contains($0) }
    for genre in genreCandidates.sorted(by: { (rolledUp[$0] ?? 0) > (rolledUp[$1] ?? 0) }) {
      if picked.count >= max(4, limit * 6 / 10) { break }
      tryAdd(genre)
    }

    if let latestDecade = (children["Années"] ?? []).sorted(by: >).first {
      tryAdd(latestDecade)
    }

    let roots = ((children["Pays"] ?? []) + (children[""] ?? []).filter { !hiddenRoots.contains($0) })
      .sorted { (rolledUp[$0] ?? 0) > (rolledUp[$1] ?? 0) }
    for root in roots {
      if picked.count >= limit { break }
      tryAdd(root)
    }

    return picked
  }

  static func build(films: [Film], kind: MediaKind? = nil) async throws -> Self {
    var selected: [Film] = []
    var groups = Set<String>()
    var sources = Set<String>()
    var rawCounts: [String: Int] = [:]
    for (offset, film) in films.enumerated() {
      if offset.isMultiple(of: 256) { try Task.checkCancellation() }
      if let kind {
        guard film.kind == kind else { continue }
        selected.append(film)
      }
      var seenForFilm = Set<String>()
      if !film.group.isEmpty {
        groups.insert(film.group)
        seenForFilm.insert(film.group)
      }
      if let facets = film.facets {
        groups.formUnion(facets)
        seenForFilm.formUnion(facets)
      }
      for path in seenForFilm {
        var parent = ""
        for part in path.components(separatedBy: " › ") where !part.isEmpty {
          let node = parent.isEmpty ? part : parent + " › " + part
          rawCounts[node, default: 0] += 1
          parent = node
        }
      }
      sources.insert(film.source)
    }
    var tree: [String: Set<String>] = [:]
    for path in groups {
      try Task.checkCancellation()
      var parent = ""
      for part in path.components(separatedBy: " › ") where !part.isEmpty {
        let node = parent.isEmpty ? part : parent + " › " + part
        tree[parent, default: []].insert(node)
        parent = node
      }
    }
    let sortedChildren = tree.mapValues {
      $0.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
    }
    return Self(
      films: kind == nil ? films : selected,
      groups: groups.sorted { $0.localizedStandardCompare($1) == .orderedAscending },
      children: sortedChildren,
      rolledUpCounts: rawCounts,
      sources: sources)
  }

  func quickFilters(currentGroup: String, limit: Int = 10) -> [QuickFilter] {
    Self.discoverFilters(
      rolledUp: rolledUpCounts, children: children, currentGroup: currentGroup, limit: limit)
  }

  func matchingCategories(_ query: String) async throws -> [String] {
    let terms = query.split(whereSeparator: { $0.isWhitespace }).map(String.init)
    var pending = Array((children[""] ?? []).reversed())
    var result: [String] = []
    while let path = pending.popLast() {
      try Task.checkCancellation()
      let displayPath = InterfaceLanguage.path(path)
      if terms.allSatisfy({ path.localizedStandardContains($0) || displayPath.localizedStandardContains($0) }) { result.append(path) }
      if let descendants = children[path] { pending.append(contentsOf: descendants.reversed()) }
    }
    return result
  }

  func matches(text: String, group: String, sort: BrowserSortOrder = .defaultOrder,
               groupEditions: Bool = false) async throws -> [Film] {
    let terms = Self.tokens(text)
    if terms.isEmpty && group.isEmpty {
      guard groupEditions else { return Self.sortFilms(films, by: sort) }
      var seen = Set<String>()
      var grouped: [Film] = []
      for (offset, film) in films.enumerated() {
        if offset.isMultiple(of: 256) { try Task.checkCancellation() }
        if let year = film.year, year > 0, !seen.insert("\(year) " + film.editionTitle).inserted { continue }
        grouped.append(film)
      }
      return Self.sortFilms(grouped, by: sort)
    }

    // Pre-index folded text for unique groups and sources once per query.
    var groupSearchText: [String: String] = [:]
    if !terms.isEmpty {
      for g in groups {
        let localized = InterfaceLanguage.path(g)
        groupSearchText[g] = Self.fold(localized == g ? g : g + " " + localized)
      }
    }
    var sourceSearchText: [String: String] = [:]
    if !terms.isEmpty {
      for s in sources {
        let localized = InterfaceLanguage.sourceName(s)
        sourceSearchText[s] = Self.fold(localized == s ? s : s + " " + localized)
      }
    }

    let prefix = group + " › "
    if terms.isEmpty {
      var filtered: [Film] = []
      for (offset, film) in films.enumerated() {
        if offset.isMultiple(of: 256) { try Task.checkCancellation() }
        if group == film.group || film.group.hasPrefix(prefix)
          || film.facets?.contains(where: { $0 == group || $0.hasPrefix(prefix) }) == true
        {
          filtered.append(film)
        }
      }
      return Self.sortFilms(filtered, by: sort)
    }

    let joinedQuery = terms.joined(separator: " ")
    var tiers = [[Film]](repeating: [], count: 4)
    for (offset, film) in films.enumerated() {
      if offset.isMultiple(of: 128) { try Task.checkCancellation() }
      if !group.isEmpty
        && !(group == film.group || film.group.hasPrefix(prefix)
          || film.facets?.contains(where: { $0 == group || $0.hasPrefix(prefix) }) == true)
      {
        continue
      }
      let foldedTitle = Self.fold(film.title)
      let foldedGroup = groupSearchText[film.group] ?? ""
      let foldedSource = sourceSearchText[film.source] ?? ""
      var titleHits = 0
      var allMatched = true
      for token in terms {
        if foldedTitle.contains(token) {
          titleHits += 1
        } else if foldedGroup.contains(token) || foldedSource.contains(token)
          || film.facets?.contains(where: { (groupSearchText[$0] ?? "").contains(token) }) == true
        {
          continue
        } else {
          allMatched = false
          break
        }
      }
      guard allMatched else { continue }
      let tier: Int
      if titleHits == terms.count {
        tier = foldedTitle.hasPrefix(joinedQuery) ? 0 : 1
      } else if titleHits > 0 {
        tier = 2
      } else {
        tier = 3
      }
      tiers[tier].append(film)
    }
    return tiers.flatMap { Self.sortFilms($0, by: sort) }
  }

  private static func sortFilms(_ input: [Film], by sort: BrowserSortOrder) -> [Film] {
    if sort == .defaultOrder || input.count < 2 { return input }
    return input.sorted { compare($0, $1, by: sort) }
  }

  private static func compare(
    _ lhs: Film, _ rhs: Film, by sort: BrowserSortOrder, fallbackLeft: Int = 0, fallbackRight: Int = 0
  ) -> Bool {
    switch sort {
    case .defaultOrder:
      return fallbackLeft < fallbackRight
    case .recentlyAdded:
      let la = lhs.added ?? 0
      let ra = rhs.added ?? 0
      if la != ra { return la > ra }
    case .topRated:
      let lr = lhs.rating ?? 0
      let rr = rhs.rating ?? 0
      if lr != rr { return lr > rr }
    case .newestYear:
      let ly = lhs.year ?? 0
      let ry = rhs.year ?? 0
      if ly != ry { return ly > ry }
    case .alphabetical:
      break
    }
    return lhs.title.localizedStandardCompare(rhs.title) == .orderedAscending
  }
}
