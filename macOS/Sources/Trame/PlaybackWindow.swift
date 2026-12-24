import SwiftUI

@MainActor
final class PlaybackWindowState: ObservableObject {
  @Published var isFullScreen = false
  var changedChannel: (Film) -> Void = { _ in }
  var toggleFullScreen: () -> Void = {}
  var exitFullScreen: () -> Void = {}
}

@MainActor
final class PlaybackWindow: NSObject, ObservableObject, NSWindowDelegate {
  @Published private(set) var window: NSWindow?
  private var filmID: Film.ID?
  private let windowState = PlaybackWindowState()

  func open(
    _ film: Film,
    resumePosition: Double = 0,
    onProgress: @escaping @MainActor (Double, Double) -> Void = { _, _ in },
    episodeResume: @escaping @MainActor (URL) -> Double = { _ in 0 },
    episodeProgress: @escaping @MainActor (URL, Double, Double) -> Void = { _, _, _ in },
    liveChannels: [Film] = [],
    liveChannelIndex: Int? = nil,
    library: Library? = nil,
    ready: @escaping @MainActor () -> Void
  ) {
    let playerWindow: NSWindow
    if let window {
      playerWindow = window
    } else {
      playerWindow = NSWindow(
        contentRect: NSRect(x: 0, y: 0, width: 700, height: 450),
        styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered,
        defer: false)
      playerWindow.isReleasedWhenClosed = false
      playerWindow.collectionBehavior.insert(.fullScreenPrimary)
      playerWindow.delegate = self
      playerWindow.center()
      window = playerWindow
      windowState.isFullScreen = playerWindow.styleMask.contains(.fullScreen)
      windowState.changedChannel = { [weak self] channel in
        self?.filmID = channel.id
        self?.window?.title = channel.title
      }
      windowState.toggleFullScreen = { [weak playerWindow] in
        playerWindow?.toggleFullScreen(nil)
      }
      windowState.exitFullScreen = { [weak playerWindow] in
        if playerWindow?.styleMask.contains(.fullScreen) == true {
          playerWindow?.toggleFullScreen(nil)
        }
      }
    }

    if filmID != film.id {
      let close: @MainActor () -> Void = { [weak playerWindow] in playerWindow?.performClose(nil) }
      let content = Group {
        if film.opensEpisodes == true {
          SeriesEpisodes(
            series: film, library: library, windowState: windowState,
            episodeResume: episodeResume, episodeProgress: episodeProgress,
            selectSimilar: { [weak self, weak library] next in
              guard let self, let library else { return }
              self.open(
                next,
                resumePosition: library.resumePosition(for: next),
                onProgress: { pos, dur in library.recordProgress(next, position: pos, duration: dur) },
                episodeResume: { url in library.resumePosition(forURL: url) },
                episodeProgress: { url, pos, dur in library.recordProgress(url: url, position: pos, duration: dur) },
                library: library,
                ready: { library.played(next) })
            },
            ready: ready, close: close)
        } else {
          Cinema(
            film: film,
            resumePosition: resumePosition,
            onProgress: onProgress,
            windowState: windowState,
            liveChannels: liveChannels,
            liveChannelIndex: liveChannelIndex,
            library: library,
            ready: ready,
            close: close)
        }
      }.preferredColorScheme(.dark)
      playerWindow.contentView = NSHostingView(rootView: content)
      playerWindow.title = film.title
      filmID = film.id
    }
    playerWindow.makeKeyAndOrderFront(nil)
  }

  func windowDidEnterFullScreen(_ notification: Notification) {
    windowState.isFullScreen = true
  }

  func windowDidExitFullScreen(_ notification: Notification) {
    windowState.isFullScreen = false
  }

  func windowWillClose(_ notification: Notification) {
    windowState.isFullScreen = false
    window?.contentView = nil
    window = nil
    filmID = nil
  }
}
