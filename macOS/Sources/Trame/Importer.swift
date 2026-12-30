import Foundation
import TrameSources

enum Importer {
  static func standaloneKind(_ url: URL) -> MediaKind? {
    let kind = MediaKind.inferred(from: url)
    if kind == .live
      && (url.isFileURL
        || ["aac", "mp3", "m4a", "aiff", "caf", "wav", "flac", "alac"].contains(
          url.pathExtension.lowercased()))
    {
      return nil
    }
    return kind
  }

  static func sourceName(_ url: URL) -> String {
    if url.isFileURL { return url.deletingPathExtension().lastPathComponent }
    let host = url.host ?? "Flux"
    guard url.lastPathComponent.lowercased() == "player_api.php",
      let source = try? XtreamSource(url)
    else { return host }
    switch source.section {
    case .live: return host
    case .movies: return host + " · Films"
    case .series: return host + " · Séries"
    }
  }

  static func refresh(
    _ url: URL, playlist: Bool, validators: CatalogValidators?,
    progress: (@Sendable (Double) -> Void)? = nil
  ) async throws -> (
    films: [Film]?, validators: CatalogValidators?
  ) {
    let name = sourceName(url)
    guard playlist else {
      progress?(1)
      return (
        [
          Film(
            url: url, title: name, group: "",
            source: url.isFileURL ? "Fichier multimédia" : "Flux réseau", kind: standaloneKind(url))
        ], nil
      )
    }
    let loaderProgress: (@Sendable (Double) -> Void)? =
      if let cb = progress { { @Sendable value in cb(min(0.85, max(0, value * 0.85))) } } else { nil }
    let update = try await CatalogLoader.refresh(
      url, name: name, validators: validators,
      progress: loaderProgress)
    let total = update.catalog?.channels.count ?? 0
    let films = try update.catalog?.channels.enumerated().map { idx, channel in
      if idx.isMultiple(of: 1024) {
        try Task.checkCancellation()
        if total > 0 {
          progress?(0.85 + 0.15 * Double(idx) / Double(total))
        }
      }
      return Film(
        url: channel.url, title: channel.name, group: channel.group, source: name,
        opensEpisodes: channel.opensEpisodes ? true : nil, kind: channel.kind, posterURL: channel.posterUrl,
        facets: channel.facets, plot: channel.plot, added: channel.added, rating: channel.rating,
        year: channel.year.map(Int.init), tvgId: channel.tvgId)
    }
    progress?(1)
    return (films, update.validators)
  }
}
