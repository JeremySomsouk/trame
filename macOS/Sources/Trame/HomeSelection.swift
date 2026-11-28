import Foundation
import TrameSources

struct HomeSelection: Sendable {
  let recent: [Film]
  let recommendations: [Film]
  let demosOnly: Bool

  static func build(index: LibraryIndex, activity: LibraryActivity) async throws -> Self {
    let limit = 8
    let demosOnly = !index.all.contains { $0.artwork == nil }
    let watched = activity.recent.compactMap { index.byKey[$0] }
    let watchedOffsets = Set(watched)
    let recent = watched.lazy.map { index.all[$0] }.filter { demosOnly || $0.artwork == nil }
    var groups = Set<String>()
    var kinds = Set<MediaKind>()
    for offset in watchedOffsets.union(activity.favorites.compactMap { index.byKey[$0] }) {
      let film = index.all[offset]
      guard demosOnly || film.artwork == nil else { continue }
      if !film.group.isEmpty { groups.insert(film.group) }
      if let kind = film.kind { kinds.insert(kind) }
    }

    // Keep catalog order within each tier and bound the work retained for large IPTV lists.
    var byGroup: [Film] = []
    var byKind: [Film] = []
    var other: [Film] = []
    for (offset, film) in index.all.enumerated() {
      if offset.isMultiple(of: 256) { try Task.checkCancellation() }
      guard demosOnly || film.artwork == nil, !watchedOffsets.contains(offset) else { continue }
      if groups.contains(film.group) {
        byGroup.append(film)
        if byGroup.count == limit { break }
      } else if let kind = film.kind, kinds.contains(kind) {
        if byKind.count < limit { byKind.append(film) }
      } else if other.count < limit {
        other.append(film)
      }
      if groups.isEmpty && (byKind.count == limit || (kinds.isEmpty && other.count == limit)) {
        break
      }
    }
    return Self(
      recent: Array(recent.prefix(limit)),
      recommendations: Array((byGroup + byKind + other).prefix(limit)),
      demosOnly: demosOnly)
  }
}
