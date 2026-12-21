import AppKit
import Foundation
import TrameMedia

struct GitHubReleaseInfo: Identifiable, Equatable {
  let version: String
  let tag: String
  let notes: String
  let htmlURL: URL
  let zipURL: URL?
  var id: String { tag }
}

@MainActor
final class AppUpdater: ObservableObject {
  private static let repo = "JeremySomsouk/trame"
  private static let latestAPI = URL(string: "https://api.github.com/repos/\(repo)/releases/latest")!

  @Published var availableRelease: GitHubReleaseInfo?
  @Published var checking = false
  @Published var downloading = false
  @Published var statusAlert: String?

  var currentVersion: String {
    (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String) ?? "0.0.0"
  }

  static func isNewer(_ remote: String, than local: String) -> Bool {
    let r = parseVersion(remote)
    let l = parseVersion(local)
    let count = max(r.count, l.count)
    for i in 0..<count {
      let rv = i < r.count ? r[i] : 0
      let lv = i < l.count ? l[i] : 0
      if rv != lv { return rv > lv }
    }
    return false
  }

  private static func parseVersion(_ raw: String) -> [Int] {
    var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    if s.hasPrefix("v") || s.hasPrefix("V") { s.removeFirst() }
    let core = s.split(separator: "-", maxSplits: 1).first.map(String.init) ?? s
    return core.split(separator: ".").map { Int($0) ?? 0 }
  }

  func checkForUpdates(manual: Bool) async {
    if checking || downloading { return }
    checking = true
    defer { checking = false }

    do {
      var request = URLRequest(url: Self.latestAPI)
      request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
      request.setValue("Trame-macOS", forHTTPHeaderField: "User-Agent")
      request.timeoutInterval = 12
      let (data, response) = try await URLSession.shared.data(for: request)
      guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
        if manual { statusAlert = tr("Impossible de vérifier les mises à jour.") }
        return
      }
      struct Asset: Decodable {
        let name: String
        let browser_download_url: String
      }
      struct Payload: Decodable {
        let tag_name: String
        let html_url: String
        let body: String?
        let assets: [Asset]?
      }
      let decoded = try JSONDecoder().decode(Payload.self, from: data)
      let version = decoded.tag_name.trimmingCharacters(in: CharacterSet(charactersIn: "vV"))
      guard Self.isNewer(version, than: currentVersion) else {
        if manual {
          statusAlert = tr("Vous utilisez déjà la dernière version ({0}).", currentVersion)
        }
        return
      }
      let dismissed = UserDefaults.standard.string(forKey: "dismissedUpdateTag")
      if !manual && dismissed == decoded.tag_name { return }

      let httpsAssets = (decoded.assets ?? []).filter {
        $0.browser_download_url.lowercased().hasPrefix("https://")
      }
      let zipAsset = httpsAssets.first(where: {
        $0.name.lowercased().hasSuffix(".zip") && $0.name.lowercased().contains("macos")
      }) ?? httpsAssets.first(where: { $0.name.lowercased().hasSuffix(".zip") })

      availableRelease = GitHubReleaseInfo(
        version: version,
        tag: decoded.tag_name,
        notes: (decoded.body ?? "").trimmingCharacters(in: .whitespacesAndNewlines),
        htmlURL: URL(string: decoded.html_url) ?? URL(string: "https://github.com/\(Self.repo)/releases/latest")!,
        zipURL: zipAsset.flatMap { URL(string: $0.browser_download_url) }
      )
    } catch {
      if manual { statusAlert = tr("Impossible de vérifier les mises à jour.") }
    }
  }

  func dismissRelease(_ release: GitHubReleaseInfo) {
    UserDefaults.standard.set(release.tag, forKey: "dismissedUpdateTag")
    availableRelease = nil
  }

  func downloadAndInstall(_ release: GitHubReleaseInfo) async {
    guard let zipURL = release.zipURL, zipURL.scheme?.lowercased() == "https" else {
      NSWorkspace.shared.open(release.htmlURL)
      availableRelease = nil
      return
    }
    if downloading { return }
    availableRelease = nil
    downloading = true
    defer { downloading = false }

    do {
      var request = URLRequest(url: zipURL)
      request.setValue("Trame-macOS", forHTTPHeaderField: "User-Agent")
      let (tempZip, response) = try await URLSession.shared.download(for: request)
      guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
        try? FileManager.default.removeItem(at: tempZip)
        statusAlert = tr("Impossible de télécharger la mise à jour.")
        return
      }
      let fm = FileManager.default
      let staging = fm.temporaryDirectory.appendingPathComponent("trame-update-\(UUID().uuidString)")
      try fm.createDirectory(at: staging, withIntermediateDirectories: true)

      let unzip = Process()
      unzip.executableURL = URL(fileURLWithPath: "/usr/bin/ditto")
      unzip.arguments = ["-x", "-k", tempZip.path, staging.path]
      try unzip.run()
      unzip.waitUntilExit()
      try? fm.removeItem(at: tempZip)

      let extractedApp = staging.appendingPathComponent("Trame.app")
      guard unzip.terminationStatus == 0,
        fm.fileExists(atPath: extractedApp.path),
        Self.verifyExtractedBundle(at: extractedApp)
      else {
        try? fm.removeItem(at: staging)
        statusAlert = tr("Impossible de télécharger la mise à jour.")
        return
      }

      let currentBundle = Bundle.main.bundleURL
      let parentDir = currentBundle.deletingLastPathComponent()
      if currentBundle.pathExtension == "app", fm.isWritableFile(atPath: parentDir.path) {
        let pid = String(ProcessInfo.processInfo.processIdentifier)
        let script = """
          pid="$1"; dest="$2"; src="$3"; staging="$4"; bak="${dest}.trame-bak"
          i=0
          while kill -0 "$pid" 2>/dev/null && [ "$i" -lt 40 ]; do
            sleep 0.25
            i=$((i + 1))
          done
          rm -rf "$bak"
          if mv "$dest" "$bak"; then
            if mv "$src" "$dest"; then
              rm -rf "$bak" "$staging"
              xattr -dr com.apple.quarantine "$dest" 2>/dev/null || true
              open "$dest"
            else
              mv "$bak" "$dest"
              rm -rf "$staging"
            fi
          else
            rm -rf "$staging"
          fi
          """
        let helper = Process()
        helper.executableURL = URL(fileURLWithPath: "/bin/sh")
        helper.arguments = ["-c", script, "_", pid, currentBundle.path, extractedApp.path, staging.path]
        try helper.run()
        NSApplication.shared.terminate(nil)
      } else {
        NSWorkspace.shared.activateFileViewerSelecting([extractedApp])
      }
    } catch {
      statusAlert = tr("Impossible de télécharger la mise à jour.")
    }
  }

  private static func verifyExtractedBundle(at appURL: URL) -> Bool {
    guard let bundle = Bundle(url: appURL),
      bundle.bundleIdentifier == "app.trame.player"
    else { return false }
    let verify = Process()
    verify.executableURL = URL(fileURLWithPath: "/usr/bin/codesign")
    verify.arguments = ["--verify", "--strict", appURL.path]
    verify.standardOutput = FileHandle.nullDevice
    verify.standardError = FileHandle.nullDevice
    do {
      try verify.run()
      verify.waitUntilExit()
      return verify.terminationStatus == 0
    } catch {
      return false
    }
  }
}
