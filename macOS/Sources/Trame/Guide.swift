import AppKit
import SwiftUI
import TrameMedia
import TrameSources

struct Broadcast: Codable, Sendable, Hashable {
  let title: String
  let start: Date
  let end: Date
  var archive = false

  func replay(_ channel: Film) -> Film? {
    guard archive, end <= Date(),
      var parts = URLComponents(url: channel.url, resolvingAgainstBaseURL: false)
    else { return nil }
    var path = parts.percentEncodedPath.split(separator: "/").map(String.init)
    guard path.count >= 4, path[path.count - 4] == "live",
      let id = path.last?.split(separator: ".").first, id.allSatisfy(\.isNumber)
    else { return nil }
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "en_US_POSIX")
    formatter.dateFormat = "yyyy-MM-dd:HH-mm"
    path[path.count - 4] = "timeshift"
    path.removeLast()
    path += [
      String(max(1, Int(ceil(end.timeIntervalSince(start) / 60)))), formatter.string(from: start),
      "\(id).ts",
    ]
    parts.percentEncodedPath = "/" + path.joined(separator: "/")
    guard let url = parts.url else { return nil }
    return Film(url: url, title: title, group: channel.group, source: channel.source, kind: .movies)
  }

  @MainActor func remind() {
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "en_US_POSIX")
    formatter.timeZone = TimeZone(secondsFromGMT: 0)
    formatter.dateFormat = "yyyyMMdd'T'HHmmss'Z'"
    let safe = title.replacingOccurrences(of: "\\", with: "\\\\")
      .replacingOccurrences(of: ",", with: "\\,").replacingOccurrences(of: ";", with: "\\;")
      .components(separatedBy: .newlines).joined(separator: " ")
    let id = UUID().uuidString
    let lines = [
      "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Trame//Guide//EN",
      "BEGIN:VEVENT", "UID:\(id)@trame", "DTSTAMP:" + formatter.string(from: Date()),
      "DTSTART:" + formatter.string(from: start), "DTEND:" + formatter.string(from: end),
      "SUMMARY:" + safe, "BEGIN:VALARM", "ACTION:DISPLAY", "TRIGGER:-PT5M", "DESCRIPTION:" + safe,
      "END:VALARM", "END:VEVENT", "END:VCALENDAR", "",
    ]
    let panel = NSSavePanel()
    panel.nameFieldStringValue = "Trame.ics"
    guard panel.runModal() == .OK, let url = panel.url else { return }
    do {
      try lines.joined(separator: "\r\n").write(to: url, atomically: true, encoding: .utf8)
      NSWorkspace.shared.open(url)
    } catch { NSAlert(error: error).runModal() }
  }
}

struct GuideIndex: Codable, Sendable {
  var rows: [String: [Broadcast]] = [:]
  private var aliases: [String: String] = [:]

  private static func key(_ name: String) -> String {
    name.lowercased().split(whereSeparator: \.isWhitespace).joined(separator: " ")
  }

  mutating func add(_ name: String, for id: String) {
    let key = Self.key(name)
    guard !key.isEmpty, !id.isEmpty else { return }
    // Empty marks a collision, including any further uses of this alias.
    aliases[key] = aliases[key].map { $0 == id ? id : "" } ?? id
  }

  func programmes(id: String?, name: String) -> [Broadcast] {
    if let id, let exact = rows[id] { return exact }
    guard let key = aliases[Self.key(name)], !key.isEmpty else { return [] }
    return rows[key] ?? []
  }

  func nowNext(for channel: Film, at date: Date = .now) -> EpgNowNext? {
    let schedule = programmes(id: channel.tvgId, name: channel.title)
      .lazy.filter { $0.end > date }.prefix(48)
      .map { EpgProgram(title: $0.title, start: $0.start, end: $0.end) }
    guard !schedule.isEmpty else { return nil }
    return EpgNowNext(
      now: schedule.first { ($0.start ?? .distantFuture) <= date },
      next: schedule.first { ($0.start ?? .distantPast) > date }, schedule: Array(schedule))
  }
}

// Decode once across channel switches. Only replace the cache after a successful import.
actor GuideStore {
  static let shared = GuideStore()
  private var cached: GuideIndex?

  func load() -> GuideIndex {
    if let cached { return cached }
    var index = GuideIndex()
    if let data = try? Data(contentsOf: XMLGuide.file) {
      let decoder = JSONDecoder()
      if let saved = try? decoder.decode(GuideIndex.self, from: data) {
        index = saved
      } else if let legacy = try? decoder.decode([String: [Broadcast]].self, from: data) {
        // Old keys were titles, never provider IDs.
        for (name, entries) in legacy {
          let key = "\0" + name
          index.add(name, for: key)
          index.rows[key] = entries
        }
      }
    }
    cached = index
    return index
  }

  func nowNext(for channel: Film) -> EpgNowNext? {
    load().nowNext(for: channel)
  }

  func replace(from url: URL) throws -> GuideIndex {
    let result = try XMLGuide.read(url)
    try FileManager.default.createDirectory(
      at: XMLGuide.file.deletingLastPathComponent(), withIntermediateDirectories: true)
    try JSONEncoder().encode(result).write(to: XMLGuide.file, options: .atomic)
    cached = result
    return result
  }
}

final class XMLGuide: NSObject, XMLParserDelegate {
  private var index = GuideIndex()
  private var rows: [String: [Broadcast]] = [:]
  private var channel = ""
  private var title = ""
  private var start: Date?
  private var end: Date?
  private var field = ""
  private var value = ""
  private var count = 0
  private let formatter = DateFormatter()
  private let now = Date()
  static var file: URL { URL.applicationSupportDirectory.appending(path: "Trame/guide.json") }

  static func read(_ url: URL) throws -> GuideIndex {
    let guide = XMLGuide()
    guide.formatter.locale = Locale(identifier: "en_US_POSIX")
    guide.formatter.dateFormat = "yyyyMMddHHmmss Z"
    guard let parser = XMLParser(contentsOf: url) else { throw CocoaError(.fileReadCorruptFile) }
    parser.shouldResolveExternalEntities = false
    parser.delegate = guide
    guard parser.parse(), !guide.rows.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
    for id in guide.rows.keys { guide.index.add(id, for: id) }
    guide.index.rows = guide.rows.mapValues { $0.sorted { $0.start < $1.start } }
    return guide.index
  }

  func parser(
    _ parser: XMLParser, didStartElement name: String, namespaceURI: String?,
    qualifiedName: String?, attributes attr: [String: String]
  ) {
    switch name {
    case "channel": channel = attr["id"]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    case "programme":
      channel = attr["channel"]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
      title = ""
      start = attr["start"].flatMap { formatter.date(from: $0.count == 14 ? $0 + " +0000" : $0) }
      end = attr["stop"].flatMap { formatter.date(from: $0.count == 14 ? $0 + " +0000" : $0) }
    case "title", "display-name":
      field = name
      value = ""
    default: break
    }
  }

  func parser(_ parser: XMLParser, foundCharacters string: String) {
    if !field.isEmpty && value.utf8.count < 1024 { value += String(string.prefix(1024)) }
  }

  func parser(
    _ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?
  ) {
    if name == field {
      let text = value.trimmingCharacters(in: .whitespacesAndNewlines)
      if name == "display-name" { index.add(text, for: channel) }
      if name == "title", title.isEmpty { title = text }
      field = ""
    }
    if name == "programme", let start, let end, end > start, !title.isEmpty, !channel.isEmpty,
      end > now.addingTimeInterval(-86400), start < now.addingTimeInterval(604800)
    {
      count += 1
      if count > 250000 {
        parser.abortParsing()
        return
      }
      rows[channel, default: []].append(Broadcast(title: title, start: start, end: end))
    }
  }
}

struct GuideView: View {
  let channels: [Film]
  let library: Library
  let play: (Film) -> Void
  @Environment(\.dismiss) private var dismiss
  @ViewState private var offset = 0
  @ViewState private var anchor = Date(
    timeIntervalSince1970: floor(Date().timeIntervalSince1970 / 1800) * 1800)
  @ViewState private var schedules: [URL: [Broadcast]] = [:]
  @ViewState private var xml = GuideIndex()
  @ViewState private var loading = false
  @ViewState private var error = false
  private var page: [Film] { Array(channels.dropFirst(offset).prefix(10)) }

  var body: some View {
    VStack(spacing: 12) {
      HStack {
        Text(tr("Guide TV")).font(.headline)
        Button("XMLTV…") { chooseXML() }.disabled(loading)
        if loading { ProgressView().controlSize(.small) }
        Spacer()
        Button("−2 h") { anchor.addTimeInterval(-7200) }
        Text(anchor.formatted(date: .abbreviated, time: .shortened)).monospacedDigit()
        Button("+2 h") { anchor.addTimeInterval(7200) }
        Button(tr("Fermer")) { dismiss() }
      }
      if error { Text(tr("Fichier inaccessible.")) }
      if channels.isEmpty { Text(tr("Aucun titre")) }
      ScrollView {
        VStack(spacing: 4) {
          HStack(spacing: 0) {
            Color.clear.frame(width: 170, height: 24)
            ForEach(0..<4) { i in
              Text(anchor.addingTimeInterval(Double(i * 1800)), style: .time)
                .font(.caption).frame(width: 152, alignment: .leading)
            }
          }
          ForEach(page) { channel in
            HStack(spacing: 0) {
              Button(channel.title) {
                dismiss()
                play(channel)
              }
              .lineLimit(1).frame(width: 170, alignment: .leading).buttonStyle(.plain)
              row(channel)
            }
          }
        }
      }
      HStack {
        Button("↑") { offset -= 10 }.disabled(offset == 0).accessibilityLabel(tr("Précédent"))
        Text(
          "\(min(offset + 1, channels.count))–\(min(offset + 10, channels.count)) / \(channels.count)"
        )
        Button("↓") { offset += 10 }.disabled(offset + 10 >= channels.count).accessibilityLabel(
          tr("Suivant"))
        Spacer()
      }
    }.padding().frame(width: 820, height: 580)
      .task {
        xml = await GuideStore.shared.load()
      }
      .task(id: offset) {
        for channel in page {
          guard !Task.isCancelled else { return }
          guard schedules[channel.url] == nil, let login = library.xtreamLoginURL(for: channel)
          else { continue }
          let items = await CatalogLoader.guide(loginURL: login, streamURL: channel.url)
          if !Task.isCancelled && !items.isEmpty {
            schedules[channel.url] = items.compactMap { item in
              guard let start = item.start, let end = item.end, end > start else { return nil }
              return Broadcast(title: item.title, start: start, end: end, archive: item.archive)
            }
          }
        }
      }
  }

  private func row(_ channel: Film) -> some View {
    let entries = schedules[channel.url] ?? xml.programmes(id: channel.tvgId, name: channel.title)
    let visible = entries.filter { $0.start < anchor.addingTimeInterval(7200) && $0.end > anchor }
    return ZStack(alignment: .leading) {
      if visible.isEmpty { Text("—").foregroundStyle(.secondary) }
      ForEach(visible, id: \.self) { item in
        let left = max(0, item.start.timeIntervalSince(anchor)) * 152 / 1800
        let right = min(7200, item.end.timeIntervalSince(anchor)) * 152 / 1800
        Menu {
          Text(item.title)
          Text(
            item.start.formatted() + " – " + item.end.formatted(date: .omitted, time: .shortened))
          Button(tr("Direct")) {
            dismiss()
            play(channel)
          }
          if item.start > Date() { Button(tr("Rappel")) { item.remind() } }
          if let replay = item.replay(channel) {
            Button(tr("Replay")) {
              dismiss()
              play(replay)
            }
          }
        } label: {
          Text(item.title).lineLimit(1)
        }
        .menuStyle(.borderlessButton).frame(width: max(1, right - left - 3), height: 38)
        .background(.white.opacity(0.08)).clipped().offset(x: left)
      }
    }.frame(width: 608, height: 40, alignment: .leading).clipped()
  }

  private func chooseXML() {
    let panel = NSOpenPanel()
    guard panel.runModal() == .OK, let url = panel.url else { return }
    loading = true
    error = false
    Task {
      defer { loading = false }
      do {
        xml = try await GuideStore.shared.replace(from: url)
      } catch { self.error = true }
    }
  }
}
