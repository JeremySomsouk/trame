import Foundation

public enum InterfaceLanguage {
  public static let options = [
    ("fr", "Français"), ("en", "English"), ("es", "Español"), ("it", "Italiano"),
    ("de", "Deutsch"), ("nl", "Nederlands"), ("fr-BE", "Français (Belgique)"),
    ("nl-BE", "Nederlands (België)"), ("de-BE", "Deutsch (Belgien)")
  ]
  public static var tag: String { UserDefaults.standard.string(forKey: "interfaceLanguage") ?? "fr" }
  public static var locale: Locale { Locale(identifier: tag) }
  private static let translations: [String: [String: String]] = {
    guard let file = Bundle.cinemaResources.url(forResource: "interface", withExtension: "tsv"),
      let data = try? String(contentsOf: file, encoding: .utf8) else { return [:] }
    let rows = data.split(whereSeparator: \.isNewline)
      .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
      .map { $0.components(separatedBy: "\t") }
    guard let header = rows.first else { return [:] }
    return Dictionary(
      rows.dropFirst().compactMap { row -> (String, [String: String])? in
        guard let key = row.first, !key.isEmpty else { return nil }
        return (key, Dictionary(uniqueKeysWithValues: zip(header, row)))
      },
      uniquingKeysWith: { _, latest in latest }
    )
  }()
  public static func text(_ key: String, language: String = tag) -> String {
    translations[key]?[String(language.prefix(2))] ?? key
  }
  public static func sourceName(_ source: String) -> String {
    let parts = source.components(separatedBy: " · ")
    guard parts.count > 1, let section = parts.last, ["Direct", "Films", "Séries"].contains(section) else {
      return text(source)
    }
    return (Array(parts.dropLast()) + [text(section)]).joined(separator: " · ")
  }
  public static func path(_ path: String) -> String {
    path.components(separatedBy: " › ").map { text($0) }.joined(separator: " › ")
  }
}

public func tr(_ key: String, _ arguments: String...) -> String {
  let format = InterfaceLanguage.text(key)
  guard !arguments.isEmpty else { return format }
  return format.split(separator: "{", omittingEmptySubsequences: false).enumerated().map { i, part in
    guard i > 0 else { return String(part) }
    guard let end = part.firstIndex(of: "}"), let index = Int(part[..<end]),
      arguments.indices.contains(index) else { return "{" + part }
    return arguments[index] + part[part.index(after: end)...]
  }.joined()
}
