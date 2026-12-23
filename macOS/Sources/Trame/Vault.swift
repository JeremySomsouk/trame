import CommonCrypto
import CryptoKit
import Foundation
import Security
import TrameSources

enum VaultError: Error {
  case emptyPassphrase
  case invalidFormat
  case cryptoFailure
}

struct BackupSource: Codable, Equatable, Sendable {
  let uri: String
  let name: String
  let kind: String
}

struct BackupProgress: Codable, Equatable, Sendable {
  let url: String
  let positionMs: Int64
  let durationMs: Int64
}

struct BackupEpisodeProgress: Codable, Equatable, Sendable {
  let seriesUrl: String
  let episodeUrl: String
  let episodeTitle: String
  let season: Int64
  let episodeNum: Int
  let positionMs: Int64
  let durationMs: Int64
  let watched: Bool
}

struct BackupSeriesTrack: Codable, Equatable, Sendable {
  let seriesUrl: String
  let audioLang: String?
  let subtitleLang: String?
}

struct BackupPreferences: Codable, Equatable, Sendable {
  var language: String?
  var preferredAudio: String?
  var preferredSubtitle: String?
  var subtitleSize: String?
  var networkBuffer: String?
  var hwDecoder: String?
  var sortOrder: String?
  var tvGridMode: Bool?
}

struct BackupPayload: Codable, Equatable, Sendable {
  var v: Int = 2
  var sources: [BackupSource]
  var favorites: [String]
  var recent: [String]
  var progress: [BackupProgress]
  var preferences: BackupPreferences
  var episodeProgress: [BackupEpisodeProgress]?
  var seriesTracks: [BackupSeriesTrack]?

  init(
    v: Int = 2,
    sources: [BackupSource],
    favorites: [String],
    recent: [String],
    progress: [BackupProgress],
    preferences: BackupPreferences,
    episodeProgress: [BackupEpisodeProgress]? = nil,
    seriesTracks: [BackupSeriesTrack]? = nil
  ) {
    self.v = v
    self.sources = sources
    self.favorites = favorites
    self.recent = recent
    self.progress = progress
    self.preferences = preferences
    self.episodeProgress = episodeProgress
    self.seriesTracks = seriesTracks
  }
}

private struct BackupEnvelope: Codable {
  let v: Int
  let salt: String
  let iv: String
  let data: String
}

enum Vault {
  private static let keychainService = "app.trame.vault"
  private static let iterations: UInt32 = 100_000
  private static let keyByteCount = 32
  private static let saltByteCount = 16
  private static let tagByteCount = 16

  static func encryptBackup(_ payload: BackupPayload, passphrase: String) throws -> Data {
    guard !passphrase.isEmpty else { throw VaultError.emptyPassphrase }
    let salt = try randomBytes(count: saltByteCount)
    let key = try deriveKey(passphrase: passphrase, salt: salt)
    var sanitized = payload
    sanitized.favorites = payload.favorites.map { XtreamURL.redact($0) }
    sanitized.recent = payload.recent.map { XtreamURL.redact($0) }
    sanitized.progress = payload.progress.map {
      BackupProgress(url: XtreamURL.redact($0.url), positionMs: $0.positionMs, durationMs: $0.durationMs)
    }
    sanitized.episodeProgress = payload.episodeProgress?.map {
      BackupEpisodeProgress(
        seriesUrl: XtreamURL.redact($0.seriesUrl),
        episodeUrl: XtreamURL.redact($0.episodeUrl),
        episodeTitle: $0.episodeTitle,
        season: $0.season,
        episodeNum: $0.episodeNum,
        positionMs: $0.positionMs,
        durationMs: $0.durationMs,
        watched: $0.watched)
    }
    sanitized.seriesTracks = payload.seriesTracks?.map {
      BackupSeriesTrack(
        seriesUrl: XtreamURL.redact($0.seriesUrl),
        audioLang: $0.audioLang,
        subtitleLang: $0.subtitleLang)
    }
    let encoder = JSONEncoder()
    encoder.outputFormatting = .withoutEscapingSlashes
    let plaintext = try encoder.encode(sanitized)
    let sealed = try AES.GCM.seal(plaintext, using: key)
    let envelope = BackupEnvelope(
      v: 1,
      salt: salt.base64EncodedString(),
      iv: Data(sealed.nonce).base64EncodedString(),
      data: (sealed.ciphertext + sealed.tag).base64EncodedString()
    )
    return try encoder.encode(envelope)
  }

  static func decryptBackup(_ data: Data, passphrase: String) throws -> BackupPayload {
    guard !passphrase.isEmpty else { throw VaultError.emptyPassphrase }
    let envelope = try JSONDecoder().decode(BackupEnvelope.self, from: data)
    guard (envelope.v == 1 || envelope.v == 2),
      let salt = Data(base64Encoded: envelope.salt),
      let iv = Data(base64Encoded: envelope.iv),
      let combined = Data(base64Encoded: envelope.data),
      combined.count > tagByteCount
    else {
      throw VaultError.invalidFormat
    }
    let key = try deriveKey(passphrase: passphrase, salt: salt)
    let ciphertext = combined.prefix(combined.count - tagByteCount)
    let tag = combined.suffix(tagByteCount)
    let nonce = try AES.GCM.Nonce(data: iv)
    let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: ciphertext, tag: tag)
    let plaintext = try AES.GCM.open(box, using: key)
    return try JSONDecoder().decode(BackupPayload.self, from: plaintext)
  }

  private static func randomBytes(count: Int) throws -> Data {
    var bytes = Data(count: count)
    let status = bytes.withUnsafeMutableBytes { ptr in
      SecRandomCopyBytes(kSecRandomDefault, count, ptr.baseAddress!)
    }
    guard status == errSecSuccess else { throw VaultError.cryptoFailure }
    return bytes
  }

  private static func deriveKey(passphrase: String, salt: Data) throws -> SymmetricKey {
    let passwordData = Data(passphrase.utf8)
    var derived = Data(count: keyByteCount)
    let status = derived.withUnsafeMutableBytes { derivedPtr in
      salt.withUnsafeBytes { saltPtr in
        passwordData.withUnsafeBytes { passPtr in
          CCKeyDerivationPBKDF(
            CCPBKDFAlgorithm(kCCPBKDF2),
            passPtr.bindMemory(to: Int8.self).baseAddress,
            passwordData.count,
            saltPtr.bindMemory(to: UInt8.self).baseAddress,
            salt.count,
            CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
            iterations,
            derivedPtr.bindMemory(to: UInt8.self).baseAddress,
            keyByteCount
          )
        }
      }
    }
    guard status == kCCSuccess else { throw VaultError.cryptoFailure }
    return SymmetricKey(data: derived)
  }

  @discardableResult
  static func saveSecret(_ value: String, forKey key: String) -> Bool {
    guard let data = value.data(using: .utf8) else { return false }
    let query: [CFString: Any] = [
      kSecClass: kSecClassGenericPassword,
      kSecAttrService: keychainService,
      kSecAttrAccount: key,
    ]
    SecItemDelete(query as CFDictionary)
    var item = query
    item[kSecValueData] = data
    item[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
    return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
  }

  static func loadSecret(forKey key: String) -> String? {
    let query: [CFString: Any] = [
      kSecClass: kSecClassGenericPassword,
      kSecAttrService: keychainService,
      kSecAttrAccount: key,
      kSecReturnData: true,
      kSecMatchLimit: kSecMatchLimitOne,
    ]
    var result: AnyObject?
    let status = SecItemCopyMatching(query as CFDictionary, &result)
    guard status == errSecSuccess, let data = result as? Data else { return nil }
    return String(data: data, encoding: .utf8)
  }

  static func deleteSecret(forKey key: String) {
    let query: [CFString: Any] = [
      kSecClass: kSecClassGenericPassword,
      kSecAttrService: keychainService,
      kSecAttrAccount: key,
    ]
    SecItemDelete(query as CFDictionary)
  }
}
