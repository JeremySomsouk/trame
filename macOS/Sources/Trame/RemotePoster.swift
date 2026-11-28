import ImageIO
import SwiftUI
import TrameSources

private actor PosterCache {
  static let shared = PosterCache()
  private let images = NSCache<NSString, CGImage>()

  init() { images.totalCostLimit = 8 * 1024 * 1024 }

  func thumbnail(at url: URL, maxPixelSize: Int) async throws -> CGImage? {
    let key = "\(maxPixelSize) \(url.absoluteString)" as NSString
    if let image = images.object(forKey: key) { return image }
    let data = try await CatalogLoader.posterData(at: url)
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
