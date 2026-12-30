import CTrameCore
import Foundation
import os

public typealias XtreamSection = MediaKind

public struct Episode: Identifiable, Decodable, Sendable {
  public var id: URL { url }
  public let name: String
  public let season: UInt
  public let number: UInt64?
  public let url: URL
  public let plot: String?
  public let duration: String?

  public init(
    name: String,
    season: UInt,
    number: UInt64? = nil,
    url: URL,
    plot: String? = nil,
    duration: String? = nil
  ) {
    self.name = name
    self.season = season
    self.number = number
    self.url = url
    self.plot = plot
    self.duration = duration
  }
}

public struct XtreamSource: Sendable {
  private struct Endpoints: Decodable, Sendable {
    let streams, categories: URL
    let section: XtreamSection
  }
  private let login: URL
  private let endpoints: Endpoints

  public static func apiURL(
    server: URL, username: String, password: String,
    section: XtreamSection = .live
  ) throws -> URL {
    guard !username.utf8.contains(0), !password.utf8.contains(0) else {
      throw ImportError.invalidAddress
    }
    return try decodeCoreResponse(
      trame_xtream_login(server.absoluteString, username, password, section.rawValue))
  }
  public var section: XtreamSection { endpoints.section }

  public init(_ url: URL) throws {
    login = url
    endpoints = try decodeCoreResponse(trame_xtream_endpoints(url.absoluteString))
  }
  private func fetch(
    _ url: URL, validator: HTTPValidator?, session: URLSession, limit: Int,
    progress: (@Sendable (Double) -> Void)? = nil
  )
    async throws -> CatalogBody
  {
    do {
      return try await CatalogLoader.fetch(
        url, validator: validator, session: session, limit: limit, progress: progress)
    } catch ImportError.httpStatus(let status)
      where url == endpoints.categories && [404, 405].contains(status)
    {
      progress?(1)
      return .content(Data("[]".utf8), origin: url)
    }
  }
  func refresh(
    name: String, validators: CatalogValidators?, session: URLSession, limit: Int,
    progress: (@Sendable (Double) -> Void)? = nil
  )
    async throws -> CatalogUpdate
  {
    let state = OSAllocatedUnfairLock(initialState: (streams: 0.0, groups: 0.0, best: 0.0))
    @Sendable func report(streams: Double? = nil, groups: Double? = nil, floor: Double? = nil) {
      guard let progress else { return }
      let next = state.withLock { s -> Double in
        if let streams { s.streams = max(s.streams, min(1, max(0, streams))) }
        if let groups { s.groups = max(s.groups, min(1, max(0, groups))) }
        let combined = s.streams * 0.65 + s.groups * 0.05
        s.best = max(s.best, floor ?? combined)
        return s.best
      }
      progress(next)
    }
    let groupsProgress: (@Sendable (Double) -> Void)? =
      if progress != nil { { @Sendable value in report(groups: value) } } else { nil }
    let streamsProgress: (@Sendable (Double) -> Void)? =
      if progress != nil { { @Sendable value in report(streams: value) } } else { nil }
    async let groupsRequest = fetch(
      endpoints.categories, validator: validators?.categories, session: session, limit: limit,
      progress: groupsProgress)
    var streams = try await fetch(
      endpoints.streams, validator: validators?.list, session: session, limit: limit,
      progress: streamsProgress)
    var groups = try await groupsRequest
    if streams.isUnchanged(since: validators?.list)
      && groups.isUnchanged(since: validators?.categories)
    {
      report(floor: 1)
      return (nil, CatalogValidators(list: streams.validator, categories: groups.validator))
    }
    // A changed group can affect every channel. Rebuild the pair from fresh or validated
    // responses without retaining a second copy of a potentially very large provider list.
    if streams.data == nil {
      streams = try await fetch(
        endpoints.streams, validator: nil, session: session, limit: limit,
        progress: streamsProgress)
    }
    if groups.data == nil {
      groups = try await fetch(
        endpoints.categories, validator: nil, session: session, limit: limit,
        progress: groupsProgress)
    }
    guard let streamData = streams.data, let groupData = groups.data else {
      throw ImportError.invalidResponse
    }
    report(floor: 0.75)
    let catalog: Catalog = try streamData.withUnsafeBytes { streams in
      try groupData.withUnsafeBytes { groups in
        try decodeCoreResponse(
          trame_xtream_catalog(
            login.absoluteString,
            streams.bindMemory(to: UInt8.self).baseAddress, streams.count,
            groups.bindMemory(to: UInt8.self).baseAddress, groups.count))
      }
    }
    report(floor: 1)
    return (
      Catalog(name: name, channels: catalog.channels),
      CatalogValidators(list: streams.validator, categories: groups.validator)
    )
  }

  static func episodes(_ data: Data, at url: URL) throws -> [Episode] {
    try data.withUnsafeBytes { bytes in
      try decodeCoreResponse(
        trame_xtream_episodes(
          url.absoluteString, bytes.bindMemory(to: UInt8.self).baseAddress, bytes.count))
    }
  }
}
