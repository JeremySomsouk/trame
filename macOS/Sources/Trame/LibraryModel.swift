import TrameMedia
import Combine
import Foundation
import TrameSources
import os

@MainActor
final class Library: ObservableObject {
  @Published var notice: String?
  @Published private(set) var ready = false
  @Published private(set) var importStatus: String?
  var importing: Bool { importStatus != nil }
  @Published private(set) var committing = false
  @Published private(set) var syncing = false
  @Published private(set) var syncStatus: String?
  @Published private(set) var syncProgress: Double?
  @Published private(set) var catalogRevision = 0
  @Published private(set) var favoritesRevision = 0
  @Published private(set) var recentRevision = 0
  @Published private(set) var progressRevision = 0
  private let store: LibraryStore
  private var catalog = LibraryIndex.editions
  private var index = LibraryIndex.editions
  @Published private(set) var filtering = false
  private var filterTask: Task<Void, Never>?
  private var hiddenGroups: Set<String> {
    Set(UserDefaults.standard.stringArray(forKey: "lockedGroups") ?? [])
  }
  var lockedGroups: [String] { hiddenGroups.sorted() }
  var hiddenCategories: [String] { activity.hidden.sorted() }
  var viewer: String { activity.viewer }
  var profiles: [String] { ([viewer] + Array(activity.parked.keys)).sorted() }
  var lists: [String] { Array(Set(activity.lists.keys).union(["Watchlist"]).subtracting(["#pins"])).sorted() }
  var adultFilter: Bool { UserDefaults.standard.bool(forKey: "adultFilter") }
  var hasPIN: Bool { UserDefaults.standard.bool(forKey: "familyPIN") }

  func switchViewer(_ name: String) {
    guard !name.isEmpty, name != viewer, ready else { return }
    var others = activity.parked
    var next = others.removeValue(forKey: name) ?? LibraryActivity()
    activity.parked = [:]
    others[viewer] = activity
    next.viewer = name
    next.parked = others
    activity = next
    favoritesRevision += 1
    recentRevision += 1
    progressRevision += 1
    saveActivity()
    rebuildVisibility()
  }

  func setGroup(_ group: String, locked: Bool, hide: Bool) {
    var groups = locked ? hiddenGroups : activity.hidden
    if hide { groups.insert(group) } else { groups.remove(group) }
    if locked { UserDefaults.standard.set(Array(groups), forKey: "lockedGroups") }
    else { activity.hidden = groups; saveActivity() }
    rebuildVisibility()
  }

  func toggleAdultFilter() {
    UserDefaults.standard.set(!adultFilter, forKey: "adultFilter")
    rebuildVisibility()
  }

  private func rebuildVisibility(keepVisible: Bool = false) {
    filterTask?.cancel()
    let blocked = hiddenGroups.union(activity.hidden)
    let adult = adultFilter
    if blocked.isEmpty && !adult {
      index = catalog
      catalogRevision += 1
      filtering = false
      return
    }
    if !keepVisible || filtering {
      filtering = true
      index = LibraryIndex(sources: catalog.sources)
      catalogRevision += 1
    }
    let original = catalog
    filterTask = Task {
      let worker = Task.detached { original.filtered(groups: blocked, adult: adult) }
      let visible = await withTaskCancellationHandler {
        await worker.value
      } onCancel: { worker.cancel() }
      guard !Task.isCancelled else { return }
      index = visible
      index.sources = catalog.sources
      filtering = false
      catalogRevision += 1
    }
  }

  func listFilms(_ name: String) -> [Film] {
    (activity.lists[name] ?? []).compactMap { index.byKey[$0].map { index.all[$0] } }
  }

  func listed(_ film: Film, in name: String) -> Bool {
    activity.lists[name]?.contains(film.libraryKey) == true
  }

  func changeList(_ name: String, film: Film, moveFirst: Bool = false) {
    guard !name.isEmpty else { return }
    var keys = activity.lists[name] ?? []
    if let i = keys.firstIndex(of: film.libraryKey) {
      keys.remove(at: i)
      if moveFirst { keys.insert(film.libraryKey, at: 0) }
    } else { keys.append(film.libraryKey) }
    activity.lists[name] = keys
    catalogRevision += 1
    saveActivity()
  }

  func mark(_ episodes: [Episode], series: Film, watched: Bool) {
    var map = episodeProgressMap(for: series)
    for episode in episodes {
      let key = XtreamURL.redact(episode.url.absoluteString)
      activity.progress.removeValue(forKey: Film.mediaKey(for: episode.url.absoluteString))
      map[key] = watched ? EpisodeWatchProgress(episodeURL: key, title: episode.name,
        season: Int(episode.season), number: Int(episode.number ?? 0), position: 0,
        duration: map[key]?.duration ?? 0, watched: true, updatedAt: Date().timeIntervalSince1970) : nil
    }
    activity.episodeProgress[series.libraryKey] = map
    progressRevision += 1
    saveActivity()
  }

  private var activity = LibraryActivity()
  private var detailsCache: [String: TitleDetails] = [:]
  private var epgCache: [URL: (date: Date, limit: Int, epg: EpgNowNext)] = [:]
  private var importTask: Task<Void, Never>?
  private var refreshTask: Task<Void, Never>?

  init(directory: URL = URL.applicationSupportDirectory.appending(path: "Trame")) {
    store = LibraryStore(directory: directory)
    store.load { [weak self] index, activity, details, warning in
      guard let self else { return }
      self.catalog = index
      self.activity = activity
      rebuildVisibility()
      self.detailsCache = details
      catalogRevision += 1
      ready = true
      notice = warning
      refreshStaleSourcesIfNeeded()
    }
  }

  var all: [Film] { index.all }
  func homeSelection() async throws -> HomeSelection {
    try await HomeSelection.build(index: index, activity: activity)
  }

  func favoriteFilms() async throws -> [Film] {
    let pins = listFilms("#pins").filter { favorite($0) }
    let rest = activity.favorites.subtracting(activity.lists["#pins"] ?? [])
    return try await pins + index.favorites(for: rest)
  }

  func pin(_ film: Film) {
    guard favorite(film) else { return }
    var pins = activity.lists["#pins"] ?? []
    pins.removeAll { $0 == film.libraryKey }
    pins.insert(film.libraryKey, at: 0)
    activity.lists["#pins"] = pins
    favoritesRevision += 1
    saveActivity()
  }

  var recent: [Film] { activity.recent.compactMap { index.byKey[$0].map { index.all[$0] } } }
  var sources: [LibrarySourceInfo] { index.sources }
  var hasRefreshableSources: Bool { !sources.isEmpty }

  func sources(for kind: MediaKind?) -> [LibrarySourceInfo] {
    guard let kind else { return sources }
    let matched = sources.filter { source in
      if source.id.lastPathComponent.lowercased() == "player_api.php",
        let xtream = try? XtreamSource(source.id)
      {
        return xtream.section == kind
      }
      return source.kinds.isEmpty || source.kinds.contains(kind)
    }
    if !matched.isEmpty { return matched }
    return sources.filter { $0.id.lastPathComponent.lowercased() != "player_api.php" }
  }

  func favorite(_ film: Film) -> Bool { activity.favorites.contains(film.libraryKey) }

  func toggle(_ film: Film) {
    let key = film.libraryKey
    guard ready, index.byKey[key] != nil else { return }
    if !activity.favorites.insert(key).inserted {
      activity.favorites.remove(key)
      activity.lists["#pins"]?.removeAll { $0 == key }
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

  func episodeProgressMap(for series: Film) -> [String: EpisodeWatchProgress] {
    activity.episodeProgress[series.libraryKey] ?? [:]
  }

  func recordEpisodeProgress(
    series: Film,
    episodeURL: URL,
    title: String,
    season: Int,
    number: Int,
    position: Double,
    duration: Double
  ) {
    guard ready, duration.isFinite, duration > 0, position.isFinite, position >= 0 else { return }
    let seriesKey = series.libraryKey
    let epKey = XtreamURL.redact(episodeURL.absoluteString)
    let watched = position / duration >= 0.90
    if !watched && position < 5 { return }
    var map = activity.episodeProgress[seriesKey] ?? [:]
    if let existing = map[epKey],
      existing.watched == watched,
      abs(existing.position - position) < 2,
      abs(existing.duration - duration) < 2
    {
      return
    }
    map[epKey] = EpisodeWatchProgress(
      episodeURL: epKey,
      title: title,
      season: season,
      number: number,
      position: watched ? duration : position,
      duration: duration,
      watched: watched,
      updatedAt: Date().timeIntervalSince1970)
    activity.episodeProgress[seriesKey] = map
    progressRevision += 1
    saveActivity()
  }

  func resumeEpisode(for series: Film, in episodes: [Episode]) -> (index: Int, progress: EpisodeWatchProgress)? {
    let map = episodeProgressMap(for: series)
    guard !map.isEmpty else { return nil }
    // Prefer the most recently updated in-progress episode, else the episode after the latest watched.
    let entries = episodes.enumerated().compactMap { idx, ep -> (Int, EpisodeWatchProgress)? in
      let key = XtreamURL.redact(ep.url.absoluteString)
      guard let prog = map[key] else { return nil }
      return (idx, prog)
    }
    if let inProgress = entries.filter({ !$0.1.watched && $0.1.position >= 5 })
      .max(by: { $0.1.updatedAt < $1.1.updatedAt })
    {
      return inProgress
    }
    if let lastWatched = entries.filter({ $0.1.watched })
      .max(by: { $0.1.updatedAt < $1.1.updatedAt })
    {
      let watched = Set(entries.compactMap { $0.1.watched ? $0.0 : nil })
      if let nextIdx = Self.nextUnwatched(count: episodes.count, after: lastWatched.0, watched: watched) {
        let nextEp = episodes[nextIdx]
        let placeholder = EpisodeWatchProgress(
          episodeURL: XtreamURL.redact(nextEp.url.absoluteString),
          title: nextEp.name,
          season: Int(nextEp.season),
          number: Int(nextEp.number ?? UInt64(nextIdx + 1)),
          position: 0,
          duration: 0,
          watched: false,
          updatedAt: lastWatched.1.updatedAt)
        return (nextIdx, placeholder)
      }
    }
    return nil
  }

  nonisolated static func nextUnwatched(count: Int, after index: Int, watched: Set<Int>) -> Int? {
    guard (0..<count).contains(index) else { return nil }
    return ((index + 1)..<count).first { !watched.contains($0) }
      ?? (0..<index).first { !watched.contains($0) }
  }

  func seriesTrackPreference(for series: Film) -> SeriesTrackPreference? {
    activity.seriesTracks[series.libraryKey]
  }

  func setSeriesTrackPreference(for series: Film, audio: String?, subtitle: String?) {
    guard ready else { return }
    let key = series.libraryKey
    var pref = activity.seriesTracks[key] ?? SeriesTrackPreference()
    if let audio { pref.audio = audio }
    if let subtitle { pref.subtitle = subtitle }
    if pref != activity.seriesTracks[key] {
      activity.seriesTracks[key] = pref
      saveActivity()
    }
  }

  func xtreamLoginURL(for film: Film) -> URL? {
    guard let scope = XtreamURL.scopeKey(for: film.url) else { return nil }
    return index.sources.first { info in
      info.id.lastPathComponent.lowercased() == "player_api.php"
        && XtreamURL.scopeKey(for: info.id) == scope
    }?.id
  }

  func localDetails(for film: Film) -> TitleDetails {
    let facets = (film.facets ?? []).map { InterfaceLanguage.path($0) }
    let genres = facets.isEmpty ? nil : facets.prefix(3).joined(separator: " · ")
    let fallback = TitleDetails(
      plot: film.plot,
      genres: genres,
      year: film.year,
      rating: film.rating,
      remoteLoaded: false)
    return TitleDetails.merge(primary: detailsCache[film.libraryKey], fallback: fallback)
  }

  func cacheDetails(_ details: TitleDetails, for film: Film) {
    let merged = TitleDetails.merge(primary: details, fallback: localDetails(for: film))
    detailsCache[film.libraryKey] = merged
    store.saveDetail(merged, forKey: film.libraryKey)
  }

  func details(for film: Film, allowNetwork: Bool = true) async -> TitleDetails {
    let current = localDetails(for: film)
    guard allowNetwork, !current.remoteLoaded else { return current }
    if film.opensEpisodes == true, film.url.lastPathComponent.lowercased() == "player_api.php" {
      if let remote = await CatalogLoader.seriesInfo(at: film.url) {
        let merged = TitleDetails.merge(primary: remote, fallback: current)
        detailsCache[film.libraryKey] = merged
        store.saveDetail(merged, forKey: film.libraryKey)
        return merged
      }
      var marked = current
      marked.remoteLoaded = true
      detailsCache[film.libraryKey] = marked
      return marked
    }
    if film.kind == .movies, let login = xtreamLoginURL(for: film) {
      if let remote = await CatalogLoader.vodInfo(loginURL: login, streamURL: film.url) {
        let merged = TitleDetails.merge(primary: remote, fallback: current)
        detailsCache[film.libraryKey] = merged
        store.saveDetail(merged, forKey: film.libraryKey)
        return merged
      }
      var marked = current
      marked.remoteLoaded = true
      detailsCache[film.libraryKey] = marked
      return marked
    }
    return current
  }

  func shortEpg(for film: Film, limit: Int = 4) async -> EpgNowNext? {
    guard film.kind == .live, let login = xtreamLoginURL(for: film) else { return nil }
    if let cached = epgCache[film.url], cached.limit >= limit,
      Date().timeIntervalSince(cached.date) < 120, (cached.epg.now?.end ?? .distantFuture) > .now,
      (cached.epg.next?.start ?? .distantFuture) > .now
    {
      return cached.epg
    }
    guard let epg = await CatalogLoader.shortEpg(loginURL: login, streamURL: film.url, limit: limit),
      !Task.isCancelled else {
      return nil
    }
    if epgCache.count >= 32, let oldest = epgCache.min(by: { $0.value.date < $1.value.date }) {
      epgCache.removeValue(forKey: oldest.key)
    }
    epgCache[film.url] = (.now, limit, epg)
    return epg
  }

  func similarFilms(to film: Film, limit: Int = 8) async -> [Film] {
    let snapshot = index.all
    let targetKind = film.kind
    let targetGroup = film.group
    let targetFacets = Set(film.facets ?? [])
    let targetURL = film.url
    let targetYear = film.year
    return await Task.detached(priority: .userInitiated) {
      var scored: [(score: Int, film: Film)] = []
      scored.reserveCapacity(32)
      for candidate in snapshot where candidate.url != targetURL {
        if let targetKind, candidate.kind != targetKind { continue }
        var score = 0
        if !targetGroup.isEmpty && candidate.group == targetGroup { score += 5 }
        if !targetFacets.isEmpty, let cFacets = candidate.facets {
          score += targetFacets.intersection(cFacets).count * 3
        }
        guard score > 0 else { continue }
        if let r = candidate.rating, r >= 7 { score += 2 }
        if let ty = targetYear, let cy = candidate.year, abs(ty - cy) <= 3 { score += 1 }
        scored.append((score, candidate))
      }
      scored.sort {
        if $0.score != $1.score { return $0.score > $1.score }
        return ($0.film.rating ?? 0) > ($1.film.rating ?? 0)
      }
      return scored.prefix(limit).map(\.film)
    }.value
  }

  func liveChannels(around film: Film, limit: Int = 120, favoritesOnly: Bool = false) -> [Film] {
    guard film.kind == .live, limit > 0 else { return [] }
    let pool: [Film]
    if favoritesOnly {
      let pins = activity.lists["#pins"] ?? []
      let rest = activity.favorites.subtracting(pins).compactMap { index.byKey[$0] }.sorted()
      pool = (pins.compactMap { index.byKey[$0] } + rest)
        .map { index.all[$0] }.filter { $0.kind == .live }
    } else {
      guard let center = index.byKey[film.libraryKey], index.all[center].kind == .live else { return [] }
      let selected = index.all[center]
      func window(_ matches: @escaping (Film) -> Bool) -> [Film] {
        let before = index.all[..<center].reversed().lazy.filter {
          $0.kind == .live && matches($0)
        }
        var left = before.makeIterator()
        var prefix: [Film] = []
        while prefix.count < limit / 2, let item = left.next() { prefix.append(item) }
        var suffix = [selected]
        for item in index.all[(center + 1)...] {
          if prefix.count + suffix.count == limit { break }
          if item.kind == .live && matches(item) { suffix.append(item) }
        }
        while prefix.count + suffix.count < limit, let item = left.next() { prefix.append(item) }
        return prefix.reversed() + suffix
      }
      if !selected.group.isEmpty {
        let group = window { $0.group == selected.group }
        if group.count > 1 { return group }
      }
      return window { $0.source == selected.source }
    }
    guard pool.count > 1, let idx = pool.firstIndex(where: { $0.url == film.url }) else {
      return pool
    }
    if pool.count <= limit { return pool }
    let half = limit / 2
    let start = max(0, min(idx - half, pool.count - limit))
    return Array(pool[start..<(start + limit)])
  }

  private func refreshStaleSourcesIfNeeded() {
    guard !index.sources.isEmpty else { return }
    let cutoff = Date().addingTimeInterval(-24 * 3600)
    let stale = index.sources.filter { info in
      !info.id.isFileURL && (info.updatedAt == nil || (info.updatedAt ?? .distantPast) < cutoff)
    }
    guard !stale.isEmpty else { return }
    Task { @MainActor [weak self] in
      try? await Task.sleep(for: .seconds(4))
      guard let self, self.ready, !self.importing, !self.syncing else { return }
      self.refresh(stale, postersOnly: false)
    }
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
    func portableKey(_ key: String) -> String {
      if let offset = index.byKey[key] { return index.all[offset].redactedKey }
      return XtreamURL.redact(key)
    }
    var exportedEpisodes: [BackupEpisodeProgress] = []
    for (seriesKey, epMap) in activity.episodeProgress {
      let portableSeries = portableKey(seriesKey)
      for (_, ep) in epMap {
        exportedEpisodes.append(
          BackupEpisodeProgress(
            seriesUrl: portableSeries,
            episodeUrl: XtreamURL.redact(ep.episodeURL),
            episodeTitle: ep.title,
            season: Int64(ep.season),
            episodeNum: ep.number,
            positionMs: Int64((ep.position * 1000).rounded()),
            durationMs: Int64((ep.duration * 1000).rounded()),
            watched: ep.watched))
      }
    }
    let exportedTracks = activity.seriesTracks.map { seriesKey, pref in
      BackupSeriesTrack(
        seriesUrl: portableKey(seriesKey),
        audioLang: pref.audio,
        subtitleLang: pref.subtitle)
    }
    let payload = BackupPayload(
      v: 2,
      sources: index.sources.map { info in
        let kind = info.id.lastPathComponent.lowercased() == "player_api.php"
          ? "xtream" : "playlist"
        return BackupSource(uri: info.id.absoluteString, name: info.name, kind: kind)
      },
      favorites: activity.favorites.map(portableKey),
      recent: activity.recent.map(portableKey),
      progress: activity.progress.map { key, value in
        BackupProgress(
          url: portableKey(key),
          positionMs: Int64((value.position * 1000).rounded()),
          durationMs: Int64((value.duration * 1000).rounded()))
      },
      preferences: preferences,
      episodeProgress: exportedEpisodes,
      seriesTracks: exportedTracks
    )
    return try Vault.encryptBackup(payload, passphrase: passphrase)
  }

  private func mergeBackup(_ payload: BackupPayload, into base: LibraryActivity) -> LibraryActivity {
    var merged = base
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
    if let eps = payload.episodeProgress {
      for ep in eps {
        let epKey = XtreamURL.redact(ep.episodeUrl)
        var map = merged.episodeProgress[ep.seriesUrl] ?? [:]
        map[epKey] = EpisodeWatchProgress(
          episodeURL: epKey,
          title: ep.episodeTitle,
          season: Int(ep.season),
          number: ep.episodeNum,
          position: Double(ep.positionMs) / 1000.0,
          duration: Double(ep.durationMs) / 1000.0,
          watched: ep.watched,
          updatedAt: Date().timeIntervalSince1970)
        merged.episodeProgress[ep.seriesUrl] = map
      }
    }
    if let tracks = payload.seriesTracks {
      for track in tracks {
        merged.seriesTracks[track.seriesUrl] = SeriesTrackPreference(
          audio: track.audioLang, subtitle: track.subtitleLang)
      }
    }
    return index.migrateActivity(merged)
  }

  func importBackup(
    _ data: Data, passphrase: String, applyPreferences: @MainActor (BackupPreferences) -> Void
  ) throws {
    let payload = try Vault.decryptBackup(data, passphrase: passphrase)
    applyPreferences(payload.preferences)

    activity = mergeBackup(payload, into: activity)
    favoritesRevision += 1
    recentRevision += 1
    progressRevision += 1
    saveActivity()

    let existing = Set(index.sources.map(\.id))
    let newURLs = payload.sources.compactMap { URL(string: $0.uri) }
      .filter { !$0.isFileURL && !existing.contains($0) }
    if !newURLs.isEmpty {
      // Merge remaining remote sources in the background and re-apply imported activity once loaded.
      add(newURLs, playlist: true) { [weak self] in
        guard let self else { return }
        self.activity = self.mergeBackup(payload, into: self.activity)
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
      self.catalog = index
      epgCache.removeAll()
      rebuildVisibility(keepVisible: true)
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
    if let metadata = change.metadata {
      for i in catalog.sources.indices {
        let source = catalog.sources[i]
        guard let (validators, date) = metadata[source.id] else { continue }
        catalog.sources[i] = LibrarySourceInfo(
          id: source.id, name: source.name, count: source.count, validators: validators,
          needsPosterMetadata: source.needsPosterMetadata, updatedAt: date)
      }
      index.sources = catalog.sources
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
    syncProgress = playlist ? 0 : nil
    let progressLock = OSAllocatedUnfairLock(
      initialState: (slots: [Double](repeating: 0, count: urls.count), lastPct: -1))
    @Sendable func reportSlot(_ index: Int, _ value: Double, force: Bool = false) {
      guard playlist else { return }
      let next: Double? = progressLock.withLock { state in
        guard state.slots.indices.contains(index) else { return nil }
        let clamped = min(1, max(0, value))
        if clamped > state.slots[index] { state.slots[index] = clamped }
        let overall = (state.slots.reduce(0, +) / Double(urls.count)) * 0.94
        let pct = Int((overall * 100).rounded())
        guard force || pct != state.lastPct else { return nil }
        state.lastPct = pct
        return overall
      }
      if let next {
        Task { @MainActor [weak self] in
          guard let self, self.importing else { return }
          self.syncProgress = max(self.syncProgress ?? 0, next)
        }
      }
    }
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
        reportSlot(index, 0, force: true)
        do {
          let slotProgress: (@Sendable (Double) -> Void)? =
            if playlist { { @Sendable value in reportSlot(index, value) } } else { nil }
          let response = try await Importer.refresh(
            url, playlist: playlist, validators: nil,
            progress: slotProgress)
          reportSlot(index, 1, force: true)
          guard let films = response.films else { throw ImportError.invalidResponse }
          imports.append(
            .init(films: films, origin: playlist ? url : nil, validators: response.validators))
        } catch {
          reportSlot(index, 1, force: true)
          let detail =
            (error as? ImportError)?.localizedDescription
            ?? tr("Impossible d’ouvrir la source. Vérifiez le fichier ou la connexion.")
          failures.append(urls.count == 1 ? detail : Importer.sourceName(url) + " — " + detail)
        }
      }
      guard !Task.isCancelled, !imports.isEmpty else {
        if !Task.isCancelled { notice = failures.joined(separator: "\n") }
        syncProgress = nil
        importStatus = nil
        importTask = nil
        return
      }
      committing = true
      if playlist { syncProgress = 0.97 }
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
        syncProgress = nil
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

  func refreshSources(for kind: MediaKind? = nil) {
    refresh(sources(for: kind), postersOnly: false)
  }

  private func refresh(_ pending: [LibrarySourceInfo], postersOnly: Bool) {
    guard ready, !importing, !syncing, !pending.isEmpty else { return }
    syncing = true
    syncStatus = nil
    syncProgress = postersOnly ? nil : 0
    refreshTask = Task { [self] in
      let results = await Self.fetch(pending) { [weak self] fraction in
        guard !postersOnly else { return }
        Task { @MainActor in
          guard let self, self.syncing else { return }
          self.syncProgress = max(self.syncProgress ?? 0, fraction * 0.94)
        }
      }
      guard !Task.isCancelled else {
        syncStatus = tr("Actualisation annulée")
        syncProgress = nil
        syncing = false
        refreshTask = nil
        return
      }
      committing = true
      if !postersOnly { syncProgress = 0.97 }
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
        syncProgress = nil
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

  private nonisolated static func fetch(
    _ sources: [LibrarySourceInfo],
    onProgress: @escaping @Sendable (Double) -> Void = { _ in }
  ) async -> RefreshResults {
    let count = max(1, sources.count)
    let lock = OSAllocatedUnfairLock(
      initialState: (slots: [Double](repeating: 0, count: count), lastPct: -1))
    @Sendable func updateSlot(_ idx: Int, _ val: Double, force: Bool = false) {
      let emitted: Double? = lock.withLock { state in
        guard state.slots.indices.contains(idx) else { return nil }
        let clamped = min(1, max(0, val))
        if clamped > state.slots[idx] { state.slots[idx] = clamped }
        let overall = state.slots.reduce(0, +) / Double(count)
        let pct = Int((overall * 100).rounded())
        guard force || pct != state.lastPct else { return nil }
        state.lastPct = pct
        return overall
      }
      if let emitted { onProgress(emitted) }
    }
    return await withTaskGroup(of: (LibrarySourceInfo, SourceResponse).self) { group in
      var pending = sources.enumerated().makeIterator()
      var result = RefreshResults()
      func enqueue(_ index: Int, _ source: LibrarySourceInfo) {
        group.addTask {
          updateSlot(index, 0, force: true)
          do {
            let response = try await Importer.refresh(
              source.id, playlist: true, validators: source.validators,
              progress: { updateSlot(index, $0) })
            updateSlot(index, 1, force: true)
            return (
              source, .loaded(SourceUpdate(films: response.films, validators: response.validators))
            )
          } catch {
            updateSlot(index, 1, force: true)
            let detail =
              (error as? ImportError)?.localizedDescription
              ?? tr("Vérifiez le fichier ou la connexion.")
            return (source, .failed(detail))
          }
        }
      }
      // Bound simultaneous response buffers and provider connections.
      for _ in 0..<min(2, sources.count) {
        if let (idx, source) = pending.next() { enqueue(idx, source) }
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
        if let (idx, next) = pending.next() { enqueue(idx, next) }
      }
      return result
    }
  }
}
