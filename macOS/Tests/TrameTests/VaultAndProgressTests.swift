import Foundation
import Testing

@testable import Trame

@Test func watchProgressResumeThresholds() {
  let tooEarly = WatchProgress(position: 9.5, duration: 120)
  #expect(tooEarly.resumePosition == 0)

  let midFilm = WatchProgress(position: 320, duration: 1000)
  #expect(midFilm.resumePosition == 320)
  #expect(abs(midFilm.fraction - 0.32) < 0.0001)

  let nearEnd = WatchProgress(position: 920, duration: 1000)
  #expect(nearEnd.resumePosition == 0)

  let liveStream = WatchProgress(position: 500, duration: 0)
  #expect(liveStream.resumePosition == 0)
  #expect(liveStream.fraction == 0)
}

@Test func vaultBackupRoundTripAndWrongPassphrase() throws {
  let payload = BackupPayload(
    sources: [
      BackupSource(
        uri: "https://example.test/player_api.php?username=alice&password=secret",
        name: "Example",
        kind: "xtream")
    ],
    favorites: ["https://example.test/movie/1.mp4"],
    recent: ["https://example.test/movie/1.mp4"],
    progress: [
      BackupProgress(url: "https://example.test/movie/1.mp4", positionMs: 125_000, durationMs: 600_000)
    ],
    preferences: BackupPreferences(
      language: "fr",
      preferredAudio: "fr",
      preferredSubtitle: "off",
      subtitleSize: "large")
  )

  let encrypted = try Vault.encryptBackup(payload, passphrase: "correct horse battery staple")
  let decoded = try Vault.decryptBackup(encrypted, passphrase: "correct horse battery staple")
  #expect(decoded == payload)

  #expect(throws: (any Error).self) {
    _ = try Vault.decryptBackup(encrypted, passphrase: "wrong passphrase")
  }
}
