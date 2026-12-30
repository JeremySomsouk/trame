import AppKit
import Foundation
import TrameMedia
import TrameSources

struct LibrarySourceInfo: Identifiable, Sendable {
  let id: URL
  let name: String
  let count: Int
  let validators: CatalogValidators?
  let needsPosterMetadata: Bool
  let updatedAt: Date?
  var kinds: Set<MediaKind> = []
}

struct WatchProgress: Codable, Equatable, Sendable {
  var position: Double
  var duration: Double

  var fraction: Double {
    guard duration.isFinite, duration > 0, position.isFinite, position >= 0 else { return 0 }
    return min(1, position / duration)
  }

  var resumePosition: Double {
    guard duration.isFinite, duration > 0, position >= 10, fraction < 0.92 else { return 0 }
    return position
  }
}

struct EpisodeWatchProgress: Codable, Equatable, Sendable {
  var episodeURL: String
  var title: String
  var season: Int
  var number: Int
  var position: Double
  var duration: Double
  var watched: Bool
  var updatedAt: Double

  var fraction: Double {
    guard duration.isFinite, duration > 0, position.isFinite, position >= 0 else { return 0 }
    return min(1, position / duration)
  }

  var resumeTag: String {
    season > 0 ? "S\(season) · E\(number)" : "E\(number)"
  }
}

struct SeriesTrackPreference: Codable, Equatable, Sendable {
  var audio: String?
  var subtitle: String?
}

struct LibraryActivity: Codable, Equatable, Sendable {
  var viewer = "Default"
  var parked: [String: LibraryActivity] = [:]
  var lists: [String: [String]] = [:]
  var hidden: Set<String> = []
  var favorites: Set<String> = []
  var recent: [String] = []
  var progress: [String: WatchProgress] = [:]
  var episodeProgress: [String: [String: EpisodeWatchProgress]] = [:]
  var seriesTracks: [String: SeriesTrackPreference] = [:]

  init(
    favorites: Set<String> = [],
    recent: [String] = [],
    progress: [String: WatchProgress] = [:],
    episodeProgress: [String: [String: EpisodeWatchProgress]] = [:],
    seriesTracks: [String: SeriesTrackPreference] = [:]
  ) {
    self.favorites = favorites
    self.recent = recent
    self.progress = progress
    self.episodeProgress = episodeProgress
    self.seriesTracks = seriesTracks
  }

  enum CodingKeys: String, CodingKey {
    case viewer, parked, lists, hidden, favorites, recent, progress, episodeProgress, seriesTracks
  }

  init(from decoder: Decoder) throws {
    let container = try decoder.container(keyedBy: CodingKeys.self)
    viewer = try container.decodeIfPresent(String.self, forKey: .viewer) ?? "Default"
    parked = try container.decodeIfPresent([String: LibraryActivity].self, forKey: .parked) ?? [:]
    lists = try container.decodeIfPresent([String: [String]].self, forKey: .lists) ?? [:]
    hidden = try container.decodeIfPresent(Set<String>.self, forKey: .hidden) ?? []
    favorites = try container.decodeIfPresent(Set<String>.self, forKey: .favorites) ?? []
    recent = try container.decodeIfPresent([String].self, forKey: .recent) ?? []
    progress =
      try container.decodeIfPresent([String: WatchProgress].self, forKey: .progress) ?? [:]
    episodeProgress =
      try container.decodeIfPresent(
        [String: [String: EpisodeWatchProgress]].self, forKey: .episodeProgress) ?? [:]
    seriesTracks =
      try container.decodeIfPresent([String: SeriesTrackPreference].self, forKey: .seriesTracks)
      ?? [:]
  }
}

private struct SourceRecord: Codable {
  let origin: URL?
  var films: [Film]
  var excluded: Set<URL>?
  var validators: CatalogValidators?
  var legacy: Bool?
  var hasMediaMetadata: Bool?
  var hasPosterMetadata: Bool?
  var hasCatalogFacets: Bool?
  var hasRichMetadata: Bool?
  var hasGuideIDs: Bool?
  var updatedAt: Date?
}

private struct SyncSnapshot: Codable {
  struct Entry: Codable {
    let validators: CatalogValidators?
    let updatedAt: Date?
  }
  let revision: UUID
  let entries: [Entry]
}

private struct CatalogFile: Codable {
  var revision: UUID?
  var sources: [SourceRecord] = []
}

// A legacy library contained only flattened imports and had no playlist addresses.
private struct LegacyLibrary: Decodable {
  var imports: [Film]
  var favorites: Set<String>
  var recent: [String]
}

struct LibraryIndex: Sendable {
  var all: [Film] = []
  var byKey: [String: Int] = [:]
  var byRedactedURL: [String: Int] = [:]
  var sources: [LibrarySourceInfo] = []

  func favorites(for keys: Set<String>) async throws -> [Film] {
    var offsets: [Int] = []
    offsets.reserveCapacity(min(keys.count, all.count))
    for (index, key) in keys.enumerated() {
      if index.isMultiple(of: 256) { try Task.checkCancellation() }
      if let offset = byKey[key] { offsets.append(offset) }
    }
    // Match library order even when multiple playlists share titles.
    offsets.sort()
    try Task.checkCancellation()
    return offsets.map { all[$0] }
  }

  func resolveLibraryKey(_ key: String) -> String? {
    if byKey[key] != nil { return key }
    // Earlier versions used the complete media URL as the activity key.
    let migrated = Film.mediaKey(for: key)
    if byKey[migrated] != nil { return migrated }
    let redacted = XtreamURL.redact(key)
    if let offset = byRedactedURL[redacted] { return all[offset].libraryKey }
    return nil
  }

  func migrateActivity(_ saved: LibraryActivity) -> LibraryActivity {
    var migratedProgress: [String: WatchProgress] = [:]
    for (key, value) in saved.progress {
      if let resolved = resolveLibraryKey(key) {
        migratedProgress[resolved] = value
      }
    }
    var migratedEpisodes: [String: [String: EpisodeWatchProgress]] = [:]
    for (seriesKey, epMap) in saved.episodeProgress {
      let resolvedSeries = resolveLibraryKey(seriesKey) ?? seriesKey
      var normalized = migratedEpisodes[resolvedSeries] ?? [:]
      for (epKey, ep) in epMap {
        let redactedEp = XtreamURL.redact(epKey)
        if let existing = normalized[redactedEp], existing.updatedAt > ep.updatedAt {
          continue
        }
        var copy = ep
        copy.episodeURL = redactedEp
        normalized[redactedEp] = copy
      }
      if !normalized.isEmpty { migratedEpisodes[resolvedSeries] = normalized }
    }
    var migratedTracks: [String: SeriesTrackPreference] = [:]
    for (seriesKey, pref) in saved.seriesTracks {
      let resolvedSeries = resolveLibraryKey(seriesKey) ?? seriesKey
      migratedTracks[resolvedSeries] = pref
    }
    var seenRecent: Set<String> = []
    let migratedRecent = saved.recent.compactMap(resolveLibraryKey).filter { seenRecent.insert($0).inserted }
    var result = LibraryActivity(
      favorites: Set(saved.favorites.compactMap(resolveLibraryKey)),
      recent: migratedRecent,
      progress: migratedProgress,
      episodeProgress: migratedEpisodes,
      seriesTracks: migratedTracks)
    result.viewer = saved.viewer
    result.parked = saved.parked
    result.lists = saved.lists
    result.hidden = saved.hidden
    return result
  }

  static let editions = LibraryIndex(
    all: Film.editions,
    byKey: Dictionary(
      uniqueKeysWithValues: Film.editions.enumerated().map { ($0.element.libraryKey, $0.offset) }),
    byRedactedURL: Dictionary(
      uniqueKeysWithValues: Film.editions.enumerated().map { ($0.element.redactedKey, $0.offset) }))
}

struct SourceUpdate: Sendable {
  let films: [Film]?
  let validators: CatalogValidators?
}

struct CatalogChange: Sendable {
  var metadata: [URL: (CatalogValidators?, Date)]?
  var index: LibraryIndex?
  var error: String?
}

// The serial queue owns all mutable store state and orders disk writes, including at quit.
final class LibraryStore: NSObject, @unchecked Sendable {
  private let queue = DispatchQueue(label: "Trame.library-storage", qos: .userInitiated)
  private let directory: URL
  private var catalog = CatalogFile()
  private var pendingActivity: LibraryActivity?
  private var detailsCache: [String: TitleDetails] = [:]
  private var detailsDirty = false
  private var syncDirty = false
  private var catalogDirty = false
  private var canSave = true

  init(directory: URL) {
    self.directory = directory
    super.init()
    NotificationCenter.default.addObserver(
      self, selector: #selector(willTerminate(_:)), name: NSApplication.willTerminateNotification,
      object: nil)
  }

  @objc private func willTerminate(_ notification: Notification) { queue.sync {} }

  func load(
    _ completion: @escaping @MainActor @Sendable (LibraryIndex, LibraryActivity, [String: TitleDetails], String?) -> Void
  ) {
    queue.async { [self] in
      var activity = LibraryActivity()
      var warning: String?
      do {
        if let data = try read("library.json") {
          let decoder = JSONDecoder()
          if let file = try? decoder.decode(CatalogFile.self, from: data) {
            catalog = file
            // A stale or damaged sidecar is harmless. Only overlay its exact catalog generation.
            if let data = try? read("sync.json"),
              let sync = try? decoder.decode(SyncSnapshot.self, from: data),
              sync.revision == file.revision, sync.entries.count == file.sources.count
            {
              for (i, entry) in sync.entries.enumerated() {
                catalog.sources[i].validators = entry.validators
                catalog.sources[i].updatedAt = entry.updatedAt
              }
            }
          } else {
            let legacy = try decoder.decode(LegacyLibrary.self, from: data)
            catalog.sources = [SourceRecord(origin: nil, films: legacy.imports, legacy: true)]
            activity = LibraryActivity(favorites: legacy.favorites, recent: legacy.recent)
            catalogDirty = true
          }
        }
        if let data = try read("activity.json") {
          activity = try JSONDecoder().decode(LibraryActivity.self, from: data)
        }
        if let data = try read("details.json"),
          let decoded = try? JSONDecoder().decode([String: TitleDetails].self, from: data)
        {
          let cutoff = Date().addingTimeInterval(-30 * 24 * 3600)
          detailsCache = decoded.filter { $0.value.updatedAt >= cutoff }
          if detailsCache.count != decoded.count { detailsDirty = true }
        }
      } catch {
        canSave = false
        warning =
          tr("La bibliothèque enregistrée est illisible. Vos modifications seront limitées à cette session.")
      }
      let index = makeIndex()
      let migrated = index.migrateActivity(activity)
      if canSave && (catalogDirty || migrated != activity) {
        pendingActivity = migrated
        do { try writePendingChanges() } catch { warning = writeError }
      }
      activity = migrated
      let cachedDetails = detailsCache
      DispatchQueue.main.async { [activity, cachedDetails, warning] in
        completion(index, activity, cachedDetails, warning)
      }
    }
  }

  private func read(_ name: String) throws -> Data? {
    do {
      return try Data(contentsOf: directory.appending(path: name), options: .mappedIfSafe)
    } catch let error as CocoaError where error.code == .fileReadNoSuchFile { return nil }
  }

  private func write(_ value: some Encodable, to name: String) throws {
    try FileManager.default.createDirectory(
      at: directory, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
    try JSONEncoder().encode(value).write(to: directory.appending(path: name), options: .atomic)
  }

  private func writePendingChanges() throws {
    // On migration, persist activity before replacing the only combined copy.
    if let pendingActivity {
      try write(pendingActivity, to: "activity.json")
      self.pendingActivity = nil
    }
    if catalogDirty {
      catalog.revision = UUID()
      try write(catalog, to: "library.json")
      catalogDirty = false
      syncDirty = false
    } else if syncDirty, let revision = catalog.revision {
      let entries = catalog.sources.map { SyncSnapshot.Entry(validators: $0.validators, updatedAt: $0.updatedAt) }
      try write(SyncSnapshot(revision: revision, entries: entries), to: "sync.json")
      syncDirty = false
    }
    if detailsDirty {
      try write(detailsCache, to: "details.json")
      detailsDirty = false
    }
  }

  func saveDetail(_ details: TitleDetails, forKey key: String) {
    queue.async { [self] in
      guard canSave else { return }
      detailsCache[key] = details
      detailsDirty = true
      try? writePendingChanges()
    }
  }

  private var writeError: String {
    tr("L’enregistrement a échoué. Vérifiez l’espace disque et les permissions.")
  }

  func saveActivity(
    _ activity: LibraryActivity, onError: @escaping @MainActor @Sendable (String) -> Void
  ) {
    queue.async { [self] in
      guard canSave else { return }
      pendingActivity = activity
      do { try writePendingChanges() } catch {
        DispatchQueue.main.async { onError(self.writeError) }
      }
    }
  }

  private func makeIndex() -> LibraryIndex {
    var index = LibraryIndex()
    let capacity = catalog.sources.reduce(Film.editions.count) { $0 + $1.films.count }
    index.all.reserveCapacity(capacity)
    index.byKey.reserveCapacity(capacity)
    index.byRedactedURL.reserveCapacity(capacity)
    let editionURLs = Set(Film.editions.map(\.url))
    for record in catalog.sources {
      let section = record.origin.flatMap { url in
        url.lastPathComponent.lowercased() == "player_api.php"
          ? (try? XtreamSource(url))?.section : nil
      }
      var formatsByGroup: [String: [String]] = [:]
      var organizedGroups: [String: String] = [:]
      var recordKinds: Set<MediaKind> = []
      for var film in record.films {
        if record.hasMediaMetadata != true && !film.group.isEmpty {
          film.group = film.group.replacingOccurrences(of: " | ", with: " › ")
            .replacingOccurrences(of: " / ", with: " › ").replacingOccurrences(
              of: " > ", with: " › ")
        }
        if section != nil && !film.group.isEmpty && !film.group.contains("›") {
          let label = film.group
          if let cached = organizedGroups[label] { film.group = cached }
          else {
            film.group = organizedXtreamGroup(label)
            organizedGroups[label] = film.group
          }
        }
        if film.kind == nil {
          if let section {
            film.kind = section
          } else if film.opensEpisodes == true {
            film.kind = .series
          } else if record.origin != nil || record.legacy == true {
            film.kind = MediaKind.inferred(from: film.url)
          } else {
            film.kind = Importer.standaloneKind(film.url)
          }
        }
        if section != nil, film.kind != .live, record.hasCatalogFacets != true,
          film.facets == nil, let match = film.title.firstMatch(of: /\(([0-9]{4})\)/),
          let year = Int(match.1), (1880...2100).contains(year) {
          film.facets = ["Années › \(year / 10 * 10) › \(year)"]
        }
        if section != nil, record.hasCatalogFacets != true {
          let formats = formatsByGroup[film.group] ?? advertisedFormats(film.group)
          formatsByGroup[film.group] = formats
          if !formats.isEmpty { film.facets = (film.facets ?? []) + formats }
        }
        if let k = film.kind { recordKinds.insert(k) }
        let key = film.libraryKey
        if let position = index.byKey[key] {
          if index.all[position].posterURL == nil { index.all[position].posterURL = film.posterURL }
          continue
        }
        guard !editionURLs.contains(film.url) else { continue }
        let offset = index.all.count
        index.byKey[key] = offset
        if index.byRedactedURL[film.redactedKey] == nil {
          index.byRedactedURL[film.redactedKey] = offset
        }
        index.all.append(film)
      }
      if let url = record.origin {
        // Older imports discarded types and poster URLs. Reparse on their next refresh.
        index.sources.append(
          LibrarySourceInfo(
            id: url, name: url.isFileURL ? url.lastPathComponent : Importer.sourceName(url),
            count: record.films.count,
            validators: record.hasMediaMetadata == true && record.hasPosterMetadata == true
              && record.hasRichMetadata == true && record.hasGuideIDs == true
              && (section == nil || record.hasCatalogFacets == true)
              ? record.validators : nil,
            needsPosterMetadata: record.hasPosterMetadata != true && !record.films.isEmpty
              && !record.films.contains { $0.posterURL != nil },
            updatedAt: record.updatedAt,
            kinds: recordKinds))
      }
    }
    for film in Film.editions {
      let offset = index.all.count
      index.byKey[film.libraryKey] = offset
      index.byRedactedURL[film.redactedKey] = offset
      index.all.append(film)
    }
    return index
  }

  private typealias Mutation = @Sendable (inout CatalogFile) -> Bool
  typealias Completion = @MainActor @Sendable (CatalogChange) -> Void

  private func change(_ mutate: @escaping Mutation, then completion: @escaping Completion) {
    queue.async { [self] in
      let previous = catalog.sources.map(\.updatedAt)
      let changed = mutate(&catalog)
      var metadata: [URL: (CatalogValidators?, Date)] = [:]
      if !changed {
        for (i, record) in catalog.sources.enumerated() {
          if let url = record.origin, let date = record.updatedAt, previous[i] != date {
            metadata[url] = (record.validators, date)
          }
        }
        if !metadata.isEmpty {
          syncDirty = true
          // Upgrade pre-0.9.4 files once so subsequent snapshots have a stable identity.
          if catalog.revision == nil { catalogDirty = true }
        }
      }
      if changed { catalogDirty = true }
      guard changed || !metadata.isEmpty || ((catalogDirty || syncDirty || pendingActivity != nil) && canSave) else {
        DispatchQueue.main.async { completion(CatalogChange()) }
        return
      }
      let index = changed ? makeIndex() : nil
      var warning: String?
      if canSave {
        do {
          try writePendingChanges()
        } catch {
          warning = writeError
        }
      }
      DispatchQueue.main.async { [warning, metadata] in
        completion(CatalogChange(metadata: metadata.isEmpty ? nil : metadata, index: index, error: warning))
      }
    }
  }

  struct Import: Sendable {
    let films: [Film]
    let origin: URL?
    let validators: CatalogValidators?
  }

  func add(_ imports: [Import], then completion: @escaping Completion) {
    change(
      { catalog in
        var changed = false
        for source in imports.reversed() {
          if Self.add(source, to: &catalog) { changed = true }
        }
        return changed
      }, then: completion)
  }

  private static func add(_ source: Import, to catalog: inout CatalogFile) -> Bool {
    let (films, origin, validators) = (source.films, source.origin, source.validators)
    if let origin, let index = catalog.sources.firstIndex(where: { $0.origin == origin }) {
      return Self.replace(
        &catalog.sources[index], update: SourceUpdate(films: films, validators: validators))
    }
    if origin == nil, let film = films.first,
      catalog.sources.contains(where: { $0.films.contains(where: { $0.id == film.id }) })
    {
      return false
    }
    if origin != nil, let i = catalog.sources.firstIndex(where: { $0.legacy == true }) {
      // Old versions saved only the display source. Adopt matching channels only
      // when the user adds their playlist again.
      let channelSources = Dictionary(
        films.lazy.map { ($0.url, $0.source) }, uniquingKeysWith: { a, _ in a })
      catalog.sources[i].films.removeAll { channelSources[$0.url] == $0.source }
      if catalog.sources[i].films.isEmpty { catalog.sources.remove(at: i) }
    }
    catalog.sources.insert(
      SourceRecord(
        origin: origin, films: films, validators: validators, hasMediaMetadata: true,
        hasPosterMetadata: true, hasCatalogFacets: true, hasRichMetadata: true, hasGuideIDs: true, updatedAt: .now),
      at: 0)
    return true
  }

  private static func replace(_ record: inout SourceRecord, update: SourceUpdate) -> Bool {
    record.validators = update.validators
    record.updatedAt = .now
    guard let films = update.films else { return false }
    let metadataChanged = record.hasMediaMetadata != true || record.hasPosterMetadata != true
    let facetsChanged = record.hasCatalogFacets != true
    let richChanged = record.hasRichMetadata != true || record.hasGuideIDs != true
    record.hasGuideIDs = true
    record.hasCatalogFacets = true
    record.hasMediaMetadata = true
    record.hasPosterMetadata = true
    record.hasRichMetadata = true
    let visible =
      record.excluded.map { excluded in films.filter { !excluded.contains($0.url) } } ?? films
    guard visible != record.films else {
      return metadataChanged || facetsChanged || richChanged
    }
    record.films = visible
    return true
  }

  func refresh(
    _ updates: [URL: SourceUpdate], postersOnly: Bool = false, then completion: @escaping Completion
  ) {
    change(
      { catalog in
        var changed = false
        for i in catalog.sources.indices {
          guard let origin = catalog.sources[i].origin, let update = updates[origin] else {
            continue
          }
          if postersOnly {
            // The provider may have changed its lineup. Keep the saved titles, activity and
            // validators until an explicit catalogue refresh.
            guard catalog.sources[i].hasPosterMetadata != true, let films = update.films else { continue }
            let posters = Dictionary(
              films.lazy.compactMap { film in film.posterURL.map { (film.url, $0) } },
              uniquingKeysWith: { first, _ in first })
            for j in catalog.sources[i].films.indices {
              let url = catalog.sources[i].films[j].url
              if let poster = posters[url] { catalog.sources[i].films[j].posterURL = poster }
            }
            catalog.sources[i].hasPosterMetadata = true
            changed = true
          } else if Self.replace(&catalog.sources[i], update: update) { changed = true }
        }
        return changed
      }, then: completion)
  }

  func remove(_ film: Film, then completion: @escaping Completion) {
    change(
      { catalog in
        var changed = false
        for i in catalog.sources.indices {
          guard let match = catalog.sources[i].films.firstIndex(where: { $0.id == film.id }) else {
            continue
          }
          catalog.sources[i].films.remove(at: match)
          if catalog.sources[i].origin != nil {
            if catalog.sources[i].excluded == nil { catalog.sources[i].excluded = [] }
            catalog.sources[i].excluded?.insert(film.url)
          }
          changed = true
        }
        if changed { catalog.sources.removeAll { $0.origin == nil && $0.films.isEmpty } }
        return changed
      }, then: completion)
  }

  func removeSource(_ origin: URL, then completion: @escaping Completion) {
    change(
      { catalog in
        guard let i = catalog.sources.firstIndex(where: { $0.origin == origin }) else {
          return false
        }
        catalog.sources.remove(at: i)
        return true
      }, then: completion)
  }
}

extension LibraryIndex {
  func filtered(groups: Set<String>, adult: Bool) -> LibraryIndex {
    var result = LibraryIndex(sources: sources)
    result.all.reserveCapacity(all.count)
    result.byKey.reserveCapacity(all.count)
    result.byRedactedURL.reserveCapacity(all.count)
    let prefixes = groups.map { $0 + " › " }
    let markers = ["xxx", "adult", "18+", "+18", "porn", "erotic", "érotique", "erotik"]
    for (i, film) in all.enumerated() {
      if i.isMultiple(of: 256), Task.isCancelled { return LibraryIndex() }
      if groups.contains(film.group) || prefixes.contains(where: { film.group.hasPrefix($0) }) {
        continue
      }
      if adult {
        let text = (film.group + " " + film.title).lowercased()
        if markers.contains(where: { text.contains($0) }) { continue }
      }
      let offset = result.all.count
      result.byKey[film.libraryKey] = offset
      let redacted = film.redactedKey
      if result.byRedactedURL[redacted] == nil { result.byRedactedURL[redacted] = offset }
      result.all.append(film)
    }
    return result
  }
}
