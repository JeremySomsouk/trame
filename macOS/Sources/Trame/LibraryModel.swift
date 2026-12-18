import TrameMedia
import Combine
import Foundation
import TrameSources

@MainActor
final class Library: ObservableObject {
  @Published var notice: String?
  @Published private(set) var ready = false
  @Published private(set) var importStatus: String?
  var importing: Bool { importStatus != nil }
  @Published private(set) var committing = false
  @Published private(set) var syncing = false
  @Published private(set) var syncStatus: String?
  @Published private(set) var catalogRevision = 0
  @Published private(set) var favoritesRevision = 0
  @Published private(set) var recentRevision = 0
  @Published private(set) var progressRevision = 0
  private let store: LibraryStore
  private var index = LibraryIndex.editions
  private var activity = LibraryActivity()
  private var importTask: Task<Void, Never>?
  private var refreshTask: Task<Void, Never>?

  init(directory: URL = URL.applicationSupportDirectory.appending(path: "Trame")) {
    store = LibraryStore(directory: directory)
    store.load { [weak self] index, activity, warning in
      guard let self else { return }
      self.index = index
      self.activity = activity
      catalogRevision += 1
      ready = true
      notice = warning
    }
  }

  var all: [Film] { index.all }
  func homeSelection() async throws -> HomeSelection {
    try await HomeSelection.build(index: index, activity: activity)
  }

  func favoriteFilms() async throws -> [Film] {
    try await index.favorites(for: activity.favorites)
  }

  var recent: [Film] { activity.recent.compactMap { index.byKey[$0].map { index.all[$0] } } }
  var sources: [LibrarySourceInfo] { index.sources }
  var hasRefreshableSources: Bool { !sources.isEmpty }

  func favorite(_ film: Film) -> Bool { activity.favorites.contains(film.libraryKey) }

  func toggle(_ film: Film) {
    let key = film.libraryKey
    guard ready, index.byKey[key] != nil else { return }
    if !activity.favorites.insert(key).inserted {
      activity.favorites.remove(key)
    }
    favoritesRevision += 1
    saveActivity()
  }

  func played(_ film: Film) {
    let key = film.libraryKey
    guard ready, index.byKey[key] != nil, activity.recent.first != key else { return }
    activity.recent = [key] + activity.recent.filter { $0 != key }.prefix(39)
    recentRevision += 1
    saveActivity()
  }

  func clearHistory() {
    guard ready, !activity.recent.isEmpty || !activity.progress.isEmpty else { return }
    activity.recent.removeAll()
    activity.progress.removeAll()
    recentRevision += 1
    progressRevision += 1
    saveActivity()
  }

  func progress(for film: Film) -> WatchProgress? {
    activity.progress[film.libraryKey]
  }

  func resumePosition(for film: Film) -> Double {
    progress(for: film)?.resumePosition ?? 0
  }

  func resumePosition(forURL url: URL) -> Double {
    activity.progress[Film.mediaKey(for: url.absoluteString)]?.resumePosition ?? 0
  }

  func recordProgress(_ film: Film, position: Double, duration: Double) {
    let key = film.libraryKey
    guard ready, index.byKey[key] != nil else { return }
    updateProgress(forKey: key, position: position, duration: duration)
  }

  func recordProgress(url: URL, position: Double, duration: Double) {
    guard ready else { return }
    updateProgress(forKey: Film.mediaKey(for: url.absoluteString), position: position, duration: duration)
  }

  private func updateProgress(forKey key: String, position: Double, duration: Double) {
    guard duration.isFinite, duration > 0, position.isFinite, position >= 0 else { return }
    if position / duration >= 0.92 {
      if activity.progress.removeValue(forKey: key) != nil {
        progressRevision += 1
        saveActivity()
      }
      return
    }
    guard position >= 10 else { return }
    if let existing = activity.progress[key],
      abs(existing.position - position) < 2,
      abs(existing.duration - duration) < 2
    {
      return
    }
    activity.progress[key] = WatchProgress(position: position, duration: duration)
    progressRevision += 1
    saveActivity()
  }

  func exportBackup(
    passphrase: String, preferences: BackupPreferences
  ) throws -> Data {
    let payload = BackupPayload(
      sources: index.sources.map { info in
        let kind = info.id.lastPathComponent.lowercased() == "player_api.php"
          ? "xtream" : "playlist"
        return BackupSource(uri: info.id.absoluteString, name: info.name, kind: kind)
      },
      favorites: Array(activity.favorites),
      recent: activity.recent,
      progress: activity.progress.map { key, value in
        BackupProgress(
          url: key,
          positionMs: Int64((value.position * 1000).rounded()),
          durationMs: Int64((value.duration * 1000).rounded()))
      },
      preferences: preferences
    )
    return try Vault.encryptBackup(payload, passphrase: passphrase)
  }

  func importBackup(
    _ data: Data, passphrase: String, applyPreferences: @MainActor (BackupPreferences) -> Void
  ) throws {
    let payload = try Vault.decryptBackup(data, passphrase: passphrase)
    applyPreferences(payload.preferences)

    var merged = activity
    merged.favorites.formUnion(payload.favorites)
    for key in payload.recent.reversed() where !merged.recent.contains(key) {
      merged.recent.insert(key, at: 0)
    }
    if merged.recent.count > 40 {
      merged.recent = Array(merged.recent.prefix(40))
    }
    for entry in payload.progress where entry.durationMs > 0 && entry.positionMs >= 10_000 {
      let wp = WatchProgress(
        position: Double(entry.positionMs) / 1000.0,
        duration: Double(entry.durationMs) / 1000.0)
      if wp.resumePosition > 0 {
        merged.progress[entry.url] = wp
      }
    }
    activity = index.migrateActivity(merged)
    favoritesRevision += 1
    recentRevision += 1
    progressRevision += 1
    saveActivity()

    let existing = Set(index.sources.map(\.id))
    let newURLs = payload.sources.compactMap { URL(string: $0.uri) }
      .filter { !$0.isFileURL && !existing.contains($0) }
    if !newURLs.isEmpty {
      // Merge remaining remote sources in the background and re-apply imported activity once loaded.
      let importedFavorites = Set(payload.favorites)
      let importedRecent = payload.recent
      let importedProgress = payload.progress
      add(newURLs, playlist: true) { [weak self] in
        guard let self else { return }
        var updated = self.activity
        updated.favorites.formUnion(importedFavorites)
        for key in importedRecent.reversed() where !updated.recent.contains(key) {
          updated.recent.insert(key, at: 0)
        }
        updated.recent = Array(updated.recent.prefix(40))
        for entry in importedProgress where entry.durationMs > 0 && entry.positionMs >= 10_000 {
          let wp = WatchProgress(
            position: Double(entry.positionMs) / 1000.0,
            duration: Double(entry.durationMs) / 1000.0)
          if wp.resumePosition > 0 { updated.progress[entry.url] = wp }
        }
        self.activity = self.index.migrateActivity(updated)
        self.favoritesRevision += 1
        self.recentRevision += 1
        self.progressRevision += 1
        self.saveActivity()
      }
    }
  }

  private func saveActivity() {
    store.saveActivity(activity) { [weak self] error in self?.notice = error }
  }

  private func apply(_ change: CatalogChange) {
    if let index = change.index {
      self.index = index
      catalogRevision += 1
      let favoriteCount = activity.favorites.count
      let recentCount = activity.recent.count
      activity.favorites = activity.favorites.filter { index.byKey[$0] != nil }
      activity.recent.removeAll { index.byKey[$0] == nil }
      if favoriteCount != activity.favorites.count { favoritesRevision += 1 }
      if recentCount != activity.recent.count { recentRevision += 1 }
      if favoriteCount != activity.favorites.count || recentCount != activity.recent.count {
        saveActivity()
      }
    }
    if let error = change.error { notice = error }
  }

  func remove(_ film: Film) {
    guard ready else { return }
    store.remove(film) { [weak self] change in self?.apply(change) }
  }

  func removeSource(_ id: URL) {
    guard ready else { return }
    store.removeSource(id) { [weak self] change in self?.apply(change) }
  }

  func cancelImport() { if !committing { importTask?.cancel() } }

  func add(_ urls: [URL], playlist: Bool, completion: @escaping @MainActor () -> Void) {
    guard ready, !importing, !syncing, !urls.isEmpty else { return }
    notice = nil
    importStatus = tr("Import en cours…")
    importTask = Task {
      var imports: [LibraryStore.Import] = []
      var failures: [String] = []
      for (index, url) in urls.enumerated() {
        if Task.isCancelled { break }
        if url.lastPathComponent.lowercased() == "player_api.php",
          let source = try? XtreamSource(url)
        {
          let section =
            switch source.section {
            case .live: tr("Chaînes en direct")
            case .movies: tr("Films")
            case .series: tr("Séries")
            }
          importStatus =
            urls.count == 1 ? "Import · " + section : "\(section) · \(index + 1) \(tr("sur")) \(urls.count)"
        }
        do {
          let response = try await Importer.refresh(url, playlist: playlist, validators: nil)
          guard let films = response.films else { throw ImportError.invalidResponse }
          imports.append(
            .init(films: films, origin: playlist ? url : nil, validators: response.validators))
        } catch {
          let detail =
            (error as? ImportError)?.localizedDescription
            ?? tr("Impossible d’ouvrir la source. Vérifiez le fichier ou la connexion.")
          failures.append(urls.count == 1 ? detail : Importer.sourceName(url) + " — " + detail)
        }
      }
      guard !Task.isCancelled, !imports.isEmpty else {
        if !Task.isCancelled { notice = failures.joined(separator: "\n") }
        importStatus = nil
        importTask = nil
        return
      }
      committing = true
      importStatus = tr("Enregistrement…")
      store.add(imports) { [self, failures] change in
        apply(change)
        if !failures.isEmpty {
          notice =
            ([tr("Certaines rubriques n’ont pas pu être importées.")] + failures
            + [change.error].compactMap { $0 }).joined(separator: "\n")
        } else if change.index == nil && change.error == nil {
          notice =
            urls.count == 1
            ? tr("Cette source figure déjà dans votre bibliothèque.")
            : tr("Ces sources figurent déjà dans votre bibliothèque.")
        }
        committing = false
        importStatus = nil
        importTask = nil
        completion()
      }
    }
  }

  func cancelRefresh() { if !committing { refreshTask?.cancel() } }

  func recoverPosterMetadata() {
    refresh(sources.filter(\.needsPosterMetadata), postersOnly: true)
  }

  func refreshSources() {
    refresh(sources, postersOnly: false)
  }

  private func refresh(_ pending: [LibrarySourceInfo], postersOnly: Bool) {
    guard ready, !importing, !syncing, !pending.isEmpty else { return }
    syncing = true
    syncStatus = nil
    refreshTask = Task {
      let results = await Self.fetch(pending)
      guard !Task.isCancelled else {
        syncStatus = tr("Actualisation annulée")
        syncing = false
        refreshTask = nil
        return
      }
      committing = true
      store.refresh(results.updates, postersOnly: postersOnly) { [self] change in
        apply(change)
        if !postersOnly && !results.failed.isEmpty {
          let errors = results.failed.prefix(3).joined(separator: "\n")
          let suffix = results.failed.count > 3 ? "\n…" : ""
          notice = [
            change.error,
            tr("Le dernier catalogue des sources indisponibles a été conservé.") + "\n" + errors + suffix,
          ].compactMap { $0 }.joined(separator: "\n")
        }
        committing = false
        if postersOnly {
          syncStatus = results.failed.isEmpty ? nil : tr("Affiches indisponibles · Réessayez avec ⌘R")
        } else {
          syncStatus =
            results.failed.isEmpty
            ? (change.index == nil ? tr("Sources à jour") : tr("Catalogue actualisé"))
            : tr("{0} sur {1} actualisées", String(results.updates.count), String(pending.count))
        }
        syncing = false
        refreshTask = nil
      }
    }
  }

  private struct RefreshResults: Sendable {
    var updates: [URL: SourceUpdate] = [:]
    var failed: [String] = []
  }

  private enum SourceResponse: Sendable {
    case loaded(SourceUpdate)
    case failed(String)
  }

  private nonisolated static func fetch(_ sources: [LibrarySourceInfo]) async -> RefreshResults {
    await withTaskGroup(of: (LibrarySourceInfo, SourceResponse).self) { group in
      var pending = sources.makeIterator()
      var result = RefreshResults()
      func enqueue(_ source: LibrarySourceInfo) {
        group.addTask {
          do {
            let response = try await Importer.refresh(
              source.id, playlist: true, validators: source.validators)
            return (
              source, .loaded(SourceUpdate(films: response.films, validators: response.validators))
            )
          } catch {
            let detail =
              (error as? ImportError)?.localizedDescription
              ?? tr("Vérifiez le fichier ou la connexion.")
            return (source, .failed(detail))
          }
        }
      }
      // Bound simultaneous response buffers and provider connections.
      for _ in 0..<min(2, sources.count) {
        if let source = pending.next() { enqueue(source) }
      }
      for await (source, update) in group {
        guard !Task.isCancelled else {
          group.cancelAll()
          break
        }
        switch update {
        case .loaded(let snapshot):
          result.updates[source.id] = snapshot
        case .failed(let detail):
          result.failed.append(source.name + " — " + detail)
        }
        if let next = pending.next() { enqueue(next) }
      }
      return result
    }
  }
}
