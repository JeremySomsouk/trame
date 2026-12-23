import CryptoKit
import Foundation
import ImageIO
import SwiftUI
import TrameSources

private actor PosterCache {
  static let shared = PosterCache()
  private let images = NSCache<NSString, CGImage>()
  private let diskDirectory: URL?
  private let maxDiskBytes = 200 * 1024 * 1024
  private var writeCount = 0

  init() {
    images.totalCostLimit = 48 * 1024 * 1024
    images.countLimit = 480
    if let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first {
      let dir = caches.appending(path: "Trame/Posters", directoryHint: .isDirectory)
      try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
      diskDirectory = dir
      Task { await self.pruneDiskIfNeeded() }
    } else {
      diskDirectory = nil
    }
  }

  private func diskURL(for url: URL) -> URL? {
    guard let diskDirectory else { return nil }
    let digest = SHA256.hash(data: Data(url.absoluteString.utf8))
    let name = digest.map { String(format: "%02x", $0) }.joined()
    return diskDirectory.appending(path: name)
  }

  private func loadFromDisk(for url: URL) -> Data? {
    guard let fileURL = diskURL(for: url),
      let data = try? Data(contentsOf: fileURL), !data.isEmpty
    else { return nil }
    try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: fileURL.path)
    return data
  }

  private func saveToDisk(_ data: Data, for url: URL) {
    guard let fileURL = diskURL(for: url), data.count <= 8 * 1024 * 1024 else { return }
    try? data.write(to: fileURL, options: .atomic)
    writeCount += 1
    if writeCount % 40 == 0 {
      pruneDiskIfNeeded()
    }
  }

  private func pruneDiskIfNeeded() {
    guard let diskDirectory else { return }
    let fm = FileManager.default
    guard let urls = try? fm.contentsOfDirectory(
      at: diskDirectory,
      includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey],
      options: .skipsHiddenFiles
    ) else { return }
    struct Entry {
      let url: URL
      let size: Int
      let modified: Date
    }
    var total = 0
    var entries: [Entry] = []
    for url in urls {
      guard let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey]),
        let size = values.fileSize
      else { continue }
      total += size
      entries.append(Entry(url: url, size: size, modified: values.contentModificationDate ?? .distantPast))
    }
    guard total > maxDiskBytes else { return }
    entries.sort { $0.modified < $1.modified }
    let target = Int(Double(maxDiskBytes) * 0.8)
    for entry in entries {
      if total <= target { break }
      try? fm.removeItem(at: entry.url)
      total -= entry.size
    }
  }

  func thumbnail(at url: URL, maxPixelSize: Int) async throws -> CGImage? {
    let key = "\(maxPixelSize) \(url.absoluteString)" as NSString
    if let image = images.object(forKey: key) { return image }
    let data: Data
    if let cached = loadFromDisk(for: url) {
      data = cached
    } else {
      let fetched = try await CatalogLoader.posterData(at: url)
      try Task.checkCancellation()
      saveToDisk(fetched, for: url)
      data = fetched
    }
    try Task.checkCancellation()
    guard let source = CGImageSourceCreateWithData(data as CFData, nil),
      let image = CGImageSourceCreateThumbnailAtIndex(
        source, 0,
        [
          kCGImageSourceCreateThumbnailFromImageAlways: true,
          kCGImageSourceCreateThumbnailWithTransform: true,
          kCGImageSourceShouldCacheImmediately: true,
          kCGImageSourceThumbnailMaxPixelSize: maxPixelSize,
        ] as CFDictionary)
    else { return nil }
    images.setObject(image, forKey: key, cost: image.bytesPerRow * image.height)
    return image
  }
}

struct RemotePoster: View {
  let url: URL
  var maxPixelSize = 192
  var contentMode: ContentMode = .fill
  @ViewState private var image: CGImage?

  var body: some View {
    Group {
      if let image {
        panel.overlay {
          Image(decorative: image, scale: 1).resizable().aspectRatio(contentMode: contentMode)
        }.clipped()
      } else {
        Color.clear
      }
    }
    .accessibilityHidden(true)
    .task(id: "\(maxPixelSize) \(url.absoluteString)") {
      image = nil
      let thumbnail = try? await PosterCache.shared.thumbnail(at: url, maxPixelSize: maxPixelSize)
      if !Task.isCancelled { image = thumbnail }
    }
  }
}
