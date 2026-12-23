import Foundation

public struct TitleDetails: Codable, Equatable, Sendable {
  public var plot: String?
  public var genres: String?
  public var director: String?
  public var cast: String?
  public var year: Int?
  public var rating: Float?
  public var duration: String?
  public var trailerURL: URL?
  public var remoteLoaded: Bool
  public var updatedAt: Date

  public init(
    plot: String? = nil,
    genres: String? = nil,
    director: String? = nil,
    cast: String? = nil,
    year: Int? = nil,
    rating: Float? = nil,
    duration: String? = nil,
    trailerURL: URL? = nil,
    remoteLoaded: Bool = false,
    updatedAt: Date = .now
  ) {
    self.plot = plot
    self.genres = genres
    self.director = director
    self.cast = cast
    self.year = year
    self.rating = rating
    self.duration = duration
    self.trailerURL = trailerURL
    self.remoteLoaded = remoteLoaded
    self.updatedAt = updatedAt
  }

  public var hasAnyMetadata: Bool {
    !(plot?.isEmpty ?? true)
      || !(genres?.isEmpty ?? true)
      || !(director?.isEmpty ?? true)
      || !(cast?.isEmpty ?? true)
      || (year ?? 0) > 0
      || (rating ?? 0) > 0
      || !(duration?.isEmpty ?? true)
      || trailerURL != nil
  }

  public var yearLabel: String? {
    year.flatMap { (1888...2100).contains($0) ? String($0) : nil }
  }

  public var ratingLabel: String? {
    rating.flatMap { $0 > 0 ? String(format: "★ %.1f", $0) : nil }
  }

  public static func merge(primary: TitleDetails?, fallback: TitleDetails) -> TitleDetails {
    guard let primary else { return fallback }
    return TitleDetails(
      plot: nonEmpty(primary.plot) ?? nonEmpty(fallback.plot),
      genres: nonEmpty(primary.genres) ?? nonEmpty(fallback.genres),
      director: nonEmpty(primary.director) ?? nonEmpty(fallback.director),
      cast: nonEmpty(primary.cast) ?? nonEmpty(fallback.cast),
      year: (primary.year ?? 0) > 0 ? primary.year : fallback.year,
      rating: (primary.rating ?? 0) > 0 ? primary.rating : fallback.rating,
      duration: nonEmpty(primary.duration) ?? nonEmpty(fallback.duration),
      trailerURL: primary.trailerURL ?? fallback.trailerURL,
      remoteLoaded: primary.remoteLoaded || fallback.remoteLoaded,
      updatedAt: max(primary.updatedAt, fallback.updatedAt)
    )
  }

  private static func nonEmpty(_ value: String?) -> String? {
    guard let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty
    else { return nil }
    return trimmed
  }
}

public struct EpgProgram: Equatable, Sendable {
  public let title: String
  public let summary: String?
  public let start: Date?
  public let end: Date?
  public var archive = false

  public init(title: String, summary: String? = nil, start: Date? = nil, end: Date? = nil) {
    self.title = title
    self.summary = summary
    self.start = start
    self.end = end
  }

  public func progress(at date: Date = .now) -> Double? {
    guard let start, let end, end > start else { return nil }
    let elapsed = date.timeIntervalSince(start)
    let total = end.timeIntervalSince(start)
    return min(max(elapsed / total, 0), 1)
  }
}

public struct EpgNowNext: Equatable, Sendable {
  public let now: EpgProgram?
  public let next: EpgProgram?

  public let schedule: [EpgProgram]

  public init(now: EpgProgram?, next: EpgProgram?, schedule: [EpgProgram] = []) {
    self.schedule = schedule
    self.now = now
    self.next = next
  }
}

public struct SeriesBundle: Sendable {
  public let details: TitleDetails?
  public let episodes: [Episode]

  public init(details: TitleDetails?, episodes: [Episode]) {
    self.details = details
    self.episodes = episodes
  }
}

public enum XtreamURL {
  private static let scheme = "xtream"
  private static let kinds: Set<String> = ["live", "movie", "series"]

  /// Redacts Xtream credentials from stream and `get_series_info` URLs into a stable,
  /// credential-free `xtream://` logical key matching Android's `XtreamUrl.redact`.
  public static func redact(_ raw: String) -> String {
    guard !raw.isEmpty,
      !raw.lowercased().hasPrefix("\(scheme)://"),
      let components = URLComponents(string: raw),
      let rawScheme = components.scheme?.lowercased(),
      rawScheme == "http" || rawScheme == "https",
      let host = components.host?.lowercased(), !host.isEmpty
    else { return raw }

    let authority: String
    if let port = components.port, port > 0 {
      authority = "\(host):\(port)"
    } else {
      authority = host
    }

    let path = components.percentEncodedPath
    let lowerPath = path.lowercased()
    if lowerPath.hasSuffix("/player_api.php") {
      let queryItems = components.queryItems ?? []
      let hasUser = queryItems.contains { $0.name == "username" && !($0.value ?? "").isEmpty }
      let hasPass = queryItems.contains { $0.name == "password" && !($0.value ?? "").isEmpty }
      let action = queryItems.first { $0.name == "action" }?.value
      let seriesId = queryItems.first { $0.name == "series_id" }?.value ?? ""
      if hasUser && hasPass && action == "get_series_info" && !seriesId.isEmpty {
        let prefix = String(path.dropLast("/player_api.php".count))
        return "\(scheme)://\(authority)\(prefix)/series/\(seriesId)"
      }
      return raw
    }

    let parts = path.split(separator: "/", omittingEmptySubsequences: true).map(String.init)
    guard parts.count >= 4 else { return raw }
    let kindIdx = parts.count - 4
    let kind = parts[kindIdx].lowercased()
    guard kinds.contains(kind) else { return raw }
    let user = parts[kindIdx + 1]
    let pass = parts[kindIdx + 2]
    let rest = parts[kindIdx + 3]
    guard !user.isEmpty, !pass.isEmpty, !rest.isEmpty else { return raw }
    let prefixParts = parts[..<kindIdx]
    let prefix = prefixParts.isEmpty ? "" : "/" + prefixParts.joined(separator: "/")
    return "\(scheme)://\(authority)\(prefix)/\(kind)/\(rest)"
  }

  /// Scope key (`host[:port]<prefix>`) for an Xtream `player_api.php` URL or stream URL.
  public static func scopeKey(for url: URL) -> String? {
    guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
      let rawScheme = components.scheme?.lowercased(),
      rawScheme == "http" || rawScheme == "https" || rawScheme == scheme,
      let host = components.host?.lowercased(), !host.isEmpty
    else { return nil }
    let authority = components.port.map { "\($0)" }.map { "\(host):\($0)" } ?? host
    let path = components.percentEncodedPath
    if path.lowercased().hasSuffix("/player_api.php") {
      let prefix = String(path.dropLast("/player_api.php".count))
      return "\(authority)\(prefix)"
    }
    let parts = path.split(separator: "/", omittingEmptySubsequences: true).map(String.init)
    if rawScheme == scheme, parts.count >= 2, kinds.contains(parts[parts.count - 2].lowercased()) {
      let prefixParts = parts[..<(parts.count - 2)]
      let prefix = prefixParts.isEmpty ? "" : "/" + prefixParts.joined(separator: "/")
      return "\(authority)\(prefix)"
    }
    if parts.count >= 4, kinds.contains(parts[parts.count - 4].lowercased()) {
      let prefixParts = parts[..<(parts.count - 4)]
      let prefix = prefixParts.isEmpty ? "" : "/" + prefixParts.joined(separator: "/")
      return "\(authority)\(prefix)"
    }
    return nil
  }

  public static func vodInfoURL(loginURL: URL, streamURL: URL) -> URL? {
    guard let vodId = extractStreamId(from: streamURL, expectedKind: "movie") else { return nil }
    return apiActionURL(loginURL: loginURL, action: "get_vod_info", idParam: "vod_id", id: vodId)
  }

  public static func shortEpgURL(loginURL: URL, streamURL: URL, limit: Int = 4) -> URL? {
    guard let streamId = extractStreamId(from: streamURL, expectedKind: "live") else { return nil }
    return apiActionURL(
      loginURL: loginURL,
      action: "get_short_epg",
      idParam: "stream_id",
      id: streamId,
      extra: [URLQueryItem(name: "limit", value: String(limit))]
    )
  }

  private static func extractStreamId(from url: URL, expectedKind: String) -> String? {
    let parts = url.path.split(separator: "/", omittingEmptySubsequences: true).map(String.init)
    guard parts.count >= 2 else { return nil }
    let matchesKind: Bool
    if url.scheme?.lowercased() == scheme {
      matchesKind = parts[parts.count - 2].lowercased() == expectedKind
    } else if parts.count >= 4 {
      matchesKind = parts[parts.count - 4].lowercased() == expectedKind
    } else {
      matchesKind = false
    }
    guard matchesKind, let last = parts.last else { return nil }
    let stem = last.split(separator: ".", maxSplits: 1).first.map(String.init) ?? last
    guard !stem.isEmpty, stem.allSatisfy(\.isNumber) else { return nil }
    return stem
  }

  private static func apiActionURL(
    loginURL: URL, action: String, idParam: String, id: String, extra: [URLQueryItem] = []
  ) -> URL? {
    guard var components = URLComponents(url: loginURL, resolvingAgainstBaseURL: false) else {
      return nil
    }
    let existing = components.queryItems ?? []
    guard let username = existing.first(where: { $0.name == "username" })?.value,
      let password = existing.first(where: { $0.name == "password" })?.value,
      !username.isEmpty, !password.isEmpty
    else { return nil }
    components.queryItems =
      [
        URLQueryItem(name: "username", value: username),
        URLQueryItem(name: "password", value: password),
        URLQueryItem(name: "action", value: action),
        URLQueryItem(name: idParam, value: id),
      ] + extra
    return components.url
  }

  public static func normalizeTrailer(_ raw: String?) -> URL? {
    guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty
    else { return nil }
    let idChars = CharacterSet(
      charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-")
    if trimmed.count == 11, trimmed.unicodeScalars.allSatisfy({ idChars.contains($0) }) {
      return URL(string: "https://www.youtube.com/watch?v=\(trimmed)")
    }
    guard let url = URL(string: trimmed), let host = url.host?.lowercased() else { return nil }
    if host.contains("youtu.be") {
      let id = url.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
      if !id.isEmpty { return URL(string: "https://www.youtube.com/watch?v=\(id)") }
    }
    if host.contains("youtube.com") {
      if let v = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?
        .first(where: { $0.name == "v" })?.value, !v.isEmpty
      {
        return URL(string: "https://www.youtube.com/watch?v=\(v)")
      }
      return url
    }
    guard let scheme = url.scheme?.lowercased(), scheme == "https" || scheme == "http" else {
      return nil
    }
    return url
  }

  public static func cleanSummary(_ raw: String?) -> String? {
    guard var text = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty
    else { return nil }
    if text.contains("<") {
      text = text.replacingOccurrences(of: "<[^>]+>", with: " ", options: .regularExpression)
    }
    let entities: [(String, String)] = [
      ("&amp;", "&"),
      ("&quot;", "\""),
      ("&#39;", "'"),
      ("&apos;", "'"),
      ("&nbsp;", " "),
      ("&lt;", "<"),
      ("&gt;", ">"),
    ]
    for (entity, replacement) in entities where text.contains(entity) {
      text = text.replacingOccurrences(of: entity, with: replacement)
    }
    text = text.replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
      .trimmingCharacters(in: .whitespacesAndNewlines)
    return text.isEmpty ? nil : text
  }

  public static func formatDuration(raw: String?, seconds: Int?) -> String? {
    var totalSeconds = seconds ?? 0
    if totalSeconds <= 0, let cleaned = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
      !cleaned.isEmpty
    {
      let parts = cleaned.split(separator: ":").compactMap { Int($0) }
      if parts.count == 3 {
        totalSeconds = parts[0] * 3600 + parts[1] * 60 + parts[2]
      } else if parts.count == 2 {
        totalSeconds = parts[0] * 60 + parts[1]
      } else if let minutes = Int(cleaned), minutes > 0 {
        totalSeconds = minutes * 60
      } else {
        return cleaned
      }
    }
    guard totalSeconds > 0 else { return nil }
    let totalMinutes = max(1, (totalSeconds + 30) / 60)
    let hours = totalMinutes / 60
    let mins = totalMinutes % 60
    if hours > 0 && mins > 0 { return "\(hours)h \(mins)m" }
    if hours > 0 { return "\(hours)h" }
    return "\(mins) min"
  }

  public static func parseVodInfo(data: Data) -> TitleDetails? {
    guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
      let info = root["info"] as? [String: Any]
    else { return nil }
    return parseInfoDictionary(info)
  }

  public static func parseSeriesInfo(data: Data) -> TitleDetails? {
    guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
      let info = root["info"] as? [String: Any]
    else { return nil }
    return parseInfoDictionary(info)
  }

  private static func parseInfoDictionary(_ info: [String: Any]) -> TitleDetails {
    func string(_ keys: String...) -> String? {
      for key in keys {
        if let value = info[key] as? String {
          let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
          if !trimmed.isEmpty { return trimmed }
        } else if let num = info[key] as? NSNumber {
          let text = num.stringValue
          if !text.isEmpty { return text }
        }
      }
      return nil
    }
    let plot = cleanSummary(string("plot", "description", "overview"))
    let genres = cleanSummary(string("genre", "genres"))
    let director = cleanSummary(string("director"))
    let cast = cleanSummary(string("cast", "actors"))
    let yearRaw = string("releaseDate", "releasedate", "release_date", "year")
    let year = yearRaw.flatMap { raw -> Int? in
      guard raw.count >= 4 else { return nil }
      let prefix = String(raw.prefix(4))
      guard let parsed = Int(prefix), (1888...2100).contains(parsed) else { return nil }
      return parsed
    }
    let rating: Float? = {
      if let raw = string("rating", "rating_10"), let val = Float(raw), val > 0 {
        return val > 10 ? val / 10 : val
      }
      if let raw5 = string("rating_5based"), let val5 = Float(raw5), val5 > 0 {
        return min(val5 * 2, 10)
      }
      return nil
    }()
    let durationSecs = (info["duration_secs"] as? Int)
      ?? (info["duration_secs"] as? String).flatMap(Int.init)
    let duration = formatDuration(raw: string("duration", "episode_run_time"), seconds: durationSecs)
    let trailerURL = normalizeTrailer(string("youtube_trailer", "trailer"))
    return TitleDetails(
      plot: plot,
      genres: genres,
      director: director,
      cast: cast,
      year: year,
      rating: rating,
      duration: duration,
      trailerURL: trailerURL,
      remoteLoaded: true,
      updatedAt: .now
    )
  }

  public static func parseShortEpg(data: Data, includeArchive: Bool = false) -> EpgNowNext? {
    guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
      let listings = root["epg_listings"] as? [[String: Any]], !listings.isEmpty
    else { return nil }

    let nowSec = Date().timeIntervalSince1970
    let parsed: [EpgProgram] = listings.compactMap { entry in
      guard let rawTitle = entry["title"] as? String,
        let title = decodeEpgText(rawTitle)
      else { return nil }
      let summary = (entry["description"] as? String).flatMap(decodeEpgText)
      let startTs = parseTimestamp(entry["start_timestamp"]) ?? parseEpgDate(entry["start"])
      let stopTs = parseTimestamp(entry["stop_timestamp"]) ?? parseEpgDate(entry["end"])
      var item = EpgProgram(
        title: title,
        summary: summary,
        start: startTs.map(Date.init(timeIntervalSince1970:)),
        end: stopTs.map(Date.init(timeIntervalSince1970:))
      )
      item.archive = (entry["has_archive"] as? NSNumber)?.boolValue == true || entry["has_archive"] as? String == "1"
      return item
    }
    if includeArchive {
      return EpgNowNext(now: nil, next: nil, schedule: parsed.sorted { ($0.start ?? .distantPast) < ($1.start ?? .distantPast) })
    }
    let schedule = parsed.filter { ($0.end?.timeIntervalSince1970 ?? .infinity) > nowSec }
      .sorted { ($0.start ?? .distantPast) < ($1.start ?? .distantPast) }
    guard let first = schedule.first else { return nil }
    let now = (first.start?.timeIntervalSince1970 ?? 0) <= nowSec ? first : nil
    let next = now == nil ? first : schedule.dropFirst().first
    return EpgNowNext(now: now, next: next, schedule: Array(schedule.prefix(48)))
  }

  private static func decodeEpgText(_ raw: String) -> String? {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty else { return nil }
    if let data = Data(base64Encoded: trimmed, options: .ignoreUnknownCharacters),
      let decoded = String(data: data, encoding: .utf8),
      !decoded.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
      decoded.rangeOfCharacter(from: .controlCharacters.subtracting(.whitespacesAndNewlines)) == nil
    {
      return cleanSummary(decoded)
    }
    return cleanSummary(trimmed)
  }

  private static func parseTimestamp(_ value: Any?) -> TimeInterval? {
    if let num = value as? NSNumber {
      let v = num.doubleValue
      return v > 0 ? v : nil
    }
    if let str = value as? String, let v = Double(str), v > 0 { return v }
    return nil
  }

  private static func parseEpgDate(_ value: Any?) -> TimeInterval? {
    guard let str = value as? String, !str.isEmpty else { return nil }
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "en_US_POSIX")
    formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"
    return formatter.date(from: str)?.timeIntervalSince1970
  }
}
