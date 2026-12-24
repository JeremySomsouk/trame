import AppKit
import CryptoKit
import Foundation
import TrameMedia
import TrameSources

struct Film: Identifiable, Codable, Hashable, Sendable {
  let url: URL
  let title: String
  var group: String
  let source: String
  var artwork: String?
  var opensEpisodes: Bool?
  var kind: MediaKind?
  var posterURL: URL?
  var facets: [String]?
  var plot: String?
  var added: Int64?
  var rating: Float?
  var year: Int?
  var tvgId: String?
  var id: URL { url }

  var symbol: String {
    switch kind {
    case .movies: return "film"
    case .series: return "tv"
    case .live: return "antenna.radiowaves.left.and.right"
    case nil: break
    }
    return switch url.pathExtension.lowercased() {
    case "aac", "mp3", "m4a", "aiff", "caf", "wav", "flac", "alac": "waveform"
    default: url.isFileURL ? "film" : "antenna.radiowaves.left.and.right"
    }
  }

  var editionTitle: String {
    let formats = Set(["hd", "fhd", "uhd", "4k", "hdr", "hevc", "1080p", "2160p", "vostfr"])
    let words = BrowserCollection.fold(title).split(separator: " ").map(String.init)
    let key = words.filter { !formats.contains($0) && $0 != year.map(String.init) }
    return key.isEmpty ? title : key.joined(separator: " ")
  }

  var ratingLabel: String? {
    rating.flatMap { $0 > 0 ? String(format: "★ %.1f", $0) : nil }
  }

  var yearLabel: String? {
    year.flatMap { (1888...2100).contains($0) ? String($0) : nil }
  }

  var redactedKey: String {
    artwork.map { "edition/" + $0 } ?? XtreamURL.redact(url.absoluteString)
  }

  static let editions: [Film] = [
    (
      "corail", "Interférences",
      "Des ondes corail et ambre s’entrelacent dans un mouvement fluide conçu pour calibrer l’image et la fluidité."
    ),
    (
      "maree", "Marée bleue",
      "Une dérive lumineuse aux teintes marines qui traverse des textures lentes et contrastées en haute définition."
    ),
    (
      "orbite", "Orbite solaire",
      "Une étude géométrique de lumière dorée et de noir profond, idéale pour tester le contraste et les dégradés."
    ),
  ].compactMap { key, title, plot -> Film? in
    guard let url = Bundle.cinemaResources.url(forResource: key, withExtension: "mp4") else {
      return nil
    }
    return Film(
      url: url, title: title, group: "Études de mouvement", source: "Éditions Trame", artwork: key,
      kind: .movies, plot: plot, year: 2025)
  }

  // A resource name stays stable when the application moves.
  var libraryKey: String {
    artwork.map { "edition/" + $0 } ?? Self.mediaKey(for: url.absoluteString)
  }

  static func mediaKey(for address: String) -> String {
    "media/" + Data(SHA256.hash(data: Data(address.utf8))).base64EncodedString()
  }
}
