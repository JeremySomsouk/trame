import Foundation
import TrameSources

struct HomeSelection: Sendable {
  let recent: [Film]
  let recommendations: [Film]
  let demosOnly: Bool
  let discover: [QuickFilter]

  static func build(index: LibraryIndex, activity: LibraryActivity) async throws -> Self {
    let limit = 8
    let demosOnly = !index.all.contains { $0.artwork == nil }
    let watched = activity.recent.compactMap { index.byKey[$0] }
    let watchedOffsets = Set(watched)
    let recent = watched.lazy.map { index.all[$0] }.filter { demosOnly || $0.artwork == nil }
    var groups = Set<String>()
    var interests = Set<String>()
    var kinds = Set<MediaKind>()
    var branches: [MediaKind: Set<String>] = [:]
    var pathCache: [String: [String]] = [:]
    func ancestors(_ group: String) -> [String] {
      if let cached = pathCache[group] { return cached }
      var parts = group.components(separatedBy: " › ")
      var paths: [String] = []
      while parts.count > 1 {
        parts.removeLast()
        paths.append(parts.joined(separator: " › "))
      }
      pathCache[group] = paths
      return paths
    }
    for offset in watchedOffsets.union(activity.favorites.compactMap { index.byKey[$0] }) {
      let film = index.all[offset]
      guard demosOnly || film.artwork == nil else { continue }
      if let facets = film.facets { interests.formUnion(facets.filter { !$0.hasPrefix("Années › ") && !$0.hasPrefix("Éditions annoncées › ") }) }
      if !film.group.isEmpty { groups.insert(film.group) }
      if let kind = film.kind {
        kinds.insert(kind)
        branches[kind, default: []].formUnion(ancestors(film.group))
      }
    }

    // Keep catalog order within each tier and bound the work retained for large IPTV lists.
    var exact: [Film] = []
    var related: [Int: [Film]] = [:]
    var byKind: [Film] = []
    var other: [Film] = []
    for (offset, film) in index.all.enumerated() {
      if offset.isMultiple(of: 256) { try Task.checkCancellation() }
      guard demosOnly || film.artwork == nil, !watchedOffsets.contains(offset),
        !(film.title.hasPrefix("###") && film.title.hasSuffix("###"))
      else { continue }
      if groups.contains(film.group) || film.facets?.contains(where: interests.contains) == true {
        exact.append(film)
        if exact.count == limit { break }
      } else if let kind = film.kind, kinds.contains(kind) {
        let paths = ancestors(film.group)
        if let match = paths.firstIndex(where: { branches[kind]?.contains($0) == true }) {
          let depth = paths.count - match
          if related[depth, default: []].count < limit { related[depth, default: []].append(film) }
        } else if byKind.count < limit { byKind.append(film) }
      } else if other.count < limit {
        other.append(film)
      }
      if groups.isEmpty && (byKind.count == limit || (kinds.isEmpty && other.count == limit)) {
        break
      }
    }
    let nearby = related.keys.sorted(by: >).flatMap { related[$0] ?? [] }
    var discover: [QuickFilter] = []
    if !demosOnly {
      let snapshot = try await BrowserCollection.build(films: index.all)
      discover = snapshot.quickFilters(currentGroup: "", limit: 8)
    }
    return Self(
      recent: Array(recent.prefix(limit)),
      recommendations: Array((exact + nearby + byKind + other).prefix(limit)),
      demosOnly: demosOnly,
      discover: discover)
  }
}
