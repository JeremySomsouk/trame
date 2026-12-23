import Foundation
import TrameMedia

enum SourceCheck {
  static func inspect(_ url: URL) async -> String {
    if url.isFileURL {
      return tr(
        FileManager.default.isReadableFile(atPath: url.path)
          ? "Source accessible" : "Fichier inaccessible.")
    }
    guard var parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else {
      return tr("Connexion impossible")
    }
    let account = url.lastPathComponent.lowercased() == "player_api.php"
    if account {
      parts.queryItems = parts.queryItems?.filter { ["username", "password"].contains($0.name) }
    }
    guard let endpoint = parts.url else { return tr("Connexion impossible") }
    let session = URLSession(configuration: .ephemeral)
    defer { session.invalidateAndCancel() }
    let start = ContinuousClock.now
    do {
      let (bytes, response) = try await session.bytes(
        for: URLRequest(url: endpoint, timeoutInterval: 8))
      guard let http = response as? HTTPURLResponse else { return tr("Connexion impossible") }
      guard (200...299).contains(http.statusCode) else { return "HTTP \(http.statusCode)" }
      var data = Data()
      for try await byte in bytes {
        data.append(byte)
        if !account { break }
        if data.count > 524288 { return tr("Réponse Xtream inattendue.") }
      }
      guard !data.isEmpty else { return tr("Connexion impossible") }
      let elapsed = start.duration(to: .now).components
      let ms = elapsed.seconds * 1000 + elapsed.attoseconds / 1_000_000_000_000_000
      var lines = [tr("Source accessible") + " · \(ms) ms"]
      if account {
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
          let user = json["user_info"] as? [String: Any]
        else { return tr("Réponse Xtream inattendue.") }
        func field(_ key: String) -> String {
          guard let value = user[key], !(value is NSNull) else { return "—" }
          return String(String(describing: value).prefix(32))
        }
        lines.append(field("auth") == "0" ? tr("Accès refusé") : field("status"))
        let expiry = Double(field("exp_date")).flatMap { time in
          (1...253_402_300_799).contains(time)
            ? Date(timeIntervalSince1970: time).formatted(date: .abbreviated, time: .omitted) : nil
        }
        lines.append(tr("Expiration") + " · " + (expiry ?? "—"))
        lines.append(
          tr("Connexions") + " · " + field("active_cons") + "/" + field("max_connections"))
      }
      return lines.joined(separator: "\n")
    } catch { return tr("Connexion impossible") }
  }
}
