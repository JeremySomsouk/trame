import TrameMedia
import SwiftUI
@preconcurrency import VLCKit

@MainActor
private final class VLCSession: NSObject, ObservableObject, @preconcurrency VLCMediaPlayerDelegate {
  let player = VLCMediaPlayer(options: [
    "--quiet", "--no-video-title-show", "--no-metadata-network-access",
  ])
  @Published var state = VLCMediaPlayerState.opening
  let timeline = PlaybackTimeline()
  @Published var volume = 1.0 { didSet { player.audio?.volume = Int32((volume * 100).rounded()) } }
  @Published var muted = false { didSet { player.audio?.isMuted = muted } }
  @Published var speed = 1.0 { didSet { player.rate = Float(speed) } }
  @Published private(set) var wantsPlayback = true

  var duration: Double? {
    guard let ms = player.media?.length.value?.doubleValue, ms > 0 else { return nil }
    return ms / 1000
  }

  private var ready: (() -> Void)?

  var canToggle: Bool { state != .error && ready == nil && (!wantsPlayback || player.canPause) }

  func togglePause() {
    wantsPlayback.toggle()
    if wantsPlayback { player.play() } else { player.pause() }
  }

  func open(_ url: URL, offset: Double, autoplay: Bool, ready: @escaping () -> Void) {
    self.ready = ready
    state = .opening
    timeline.elapsed = offset
    wantsPlayback = autoplay
    let media = VLCMedia(url: url)
    if offset.isFinite && offset > 0 { media.addOption(":start-time=\(offset)") }
    player.delegate = self
    player.media = media
    player.play()
  }

  func close() {
    ready = nil
    player.delegate = nil
    player.stop()
    player.drawable = nil
  }

  func mediaPlayerStateChanged(_ notification: Notification) {
    let next = player.state
    if next != .esAdded && !(next == .stopped && state == .error) { state = next }
    if next == .esAdded { objectWillChange.send() }
    if next == .ended || (next == .stopped && ready == nil) { wantsPlayback = false }
    if next == .playing { started() }
  }

  func mediaPlayerTimeChanged(_ notification: Notification) {
    if let ms = player.time.value?.doubleValue { timeline.elapsed = max(0, ms / 1000) }
    if player.isPlaying {
      if state != .playing { state = .playing }
      started()
    }
  }

  private func started() {
    guard let callback = ready else { return }
    ready = nil
    // Some outputs become available only after the first frame is decoded.
    player.audio?.volume = Int32((volume * 100).rounded())
    player.audio?.isMuted = muted
    player.rate = Float(speed)
    if !wantsPlayback { player.pause() }
    callback()
  }
}

private struct VLCDisplay: NSViewRepresentable {
  let session: VLCSession
  func makeNSView(context: Context) -> VLCVideoView {
    let view = VLCVideoView()
    session.player.drawable = view
    return view
  }
  func updateNSView(_ view: VLCVideoView, context: Context) {}

  func sizeThatFits(_ proposal: ProposedViewSize, nsView: VLCVideoView, context: Context) -> CGSize?
  {
    proposal.replacingUnspecifiedDimensions(by: CGSize(width: 640, height: 334))
  }
}

struct CompatibilityPlayer: View {
  @AppStorage("interfaceLanguage") private var language = "fr"
  let url: URL
  let offset: Double
  let volume: Double
  let muted: Bool
  let speed: Double
  let autoplay: Bool
  let ready: () -> Void
  @StateObject private var session = VLCSession()

  private var player: VLCMediaPlayer { session.player }

  var body: some View {
    VStack(spacing: 0) {
      ZStack {
        VLCDisplay(session: session)
        if session.state == .error {
          VStack {
            Text(tr("Le lecteur VLC n’a pas pu ouvrir ce média."))
            Button(tr("Réessayer")) { restart(at: session.timeline.elapsed) }
          }.padding().background(panel)
        } else if session.state == .opening
          || (session.state == .buffering && session.wantsPlayback)
        {
          LoadingSignal(label: tr("Chargement avec VLC…")).padding(8).background(panel)
        }
      }.frame(
        minWidth: 0, maxWidth: .infinity, minHeight: 100, idealHeight: 334, maxHeight: .infinity)
      PlayerControls(
        playing: session.wantsPlayback && session.state != .error, canPlay: session.canToggle,
        timeline: session.timeline, duration: session.duration,
        seekRange: player.isSeekable ? session.duration.map { 0...$0 } : nil,
        volume: $session.volume, muted: $session.muted, speed: $session.speed,
        togglePlay: togglePlay,
        seek: { seconds in
          player.time = VLCTime(number: NSNumber(value: seconds * 1000))
          session.timeline.elapsed = seconds
        }
      ) {
        VLCTrackButton(player: player).fixedSize()
      }
    }
    .environment(\.locale, Locale(identifier: language))
    .onAppear {
      session.volume = volume
      session.muted = muted
      session.speed = speed
      session.open(url, offset: offset, autoplay: autoplay, ready: ready)
    }
    .onDisappear { session.close() }
  }

  private func togglePlay() {
    if session.state == .ended || session.state == .stopped {
      restart(at: 0)
    } else {
      session.togglePause()
    }
  }

  private func restart(at seconds: Double) {
    player.stop()
    session.open(url, offset: seconds, autoplay: true, ready: ready)
  }

}

private struct VLCTrackButton: NSViewRepresentable {
  let player: VLCMediaPlayer

  func makeCoordinator() -> Coordinator { Coordinator(player: player) }

  func makeNSView(context: Context) -> NSButton {
    let button = NSButton(
      image: NSImage(systemSymbolName: "captions.bubble", accessibilityDescription: tr("Audio et sous-titres"))!,
      target: context.coordinator, action: #selector(Coordinator.showTracks(_:)))
    button.isBordered = false
    button.toolTip = tr("Audio et sous-titres")
    return button
  }

  func updateNSView(_ button: NSButton, context: Context) {}

  @MainActor
  final class Coordinator: NSObject {
    let player: VLCMediaPlayer
    init(player: VLCMediaPlayer) { self.player = player }

    @objc func showTracks(_ button: NSButton) {
      let menu = NSMenu()
      for audio in [true, false] {
        let title = audio ? tr("Audio") : tr("Sous-titres")
        let ids = audio ? player.audioTrackIndexes : player.videoSubTitlesIndexes
        let names = audio ? player.audioTrackNames : player.videoSubTitlesNames
        let selected = audio ? player.currentAudioTrackIndex : player.currentVideoSubTitleIndex
        let group = NSMenu(title: title)
        menu.addItem(withTitle: title, action: nil, keyEquivalent: "").submenu = group
        for (index, value) in ids.enumerated() {
          guard let id = value as? NSNumber else { continue }
          let name = names.indices.contains(index) ? names[index] as? String : nil
          let item = group.addItem(
            withTitle: id.int32Value == -1 ? tr("Désactivé") : name ?? tr("Piste") + " \(index + 1)",
            action: audio ? #selector(selectAudio(_:)) : #selector(selectSubtitle(_:)), keyEquivalent: "")
          item.target = self
          item.tag = id.intValue
          item.state = id.int32Value == selected ? .on : .off
        }
        if group.items.isEmpty {
          group.addItem(withTitle: tr("Aucune piste disponible"), action: nil, keyEquivalent: "")
        }
      }
      menu.popUp(positioning: nil, at: NSPoint(x: 0, y: button.bounds.minY), in: button)
    }

    @objc func selectAudio(_ item: NSMenuItem) {
      if player.currentAudioTrackIndex != Int32(item.tag) { player.currentAudioTrackIndex = Int32(item.tag) }
    }

    @objc func selectSubtitle(_ item: NSMenuItem) {
      if player.currentVideoSubTitleIndex != Int32(item.tag) { player.currentVideoSubTitleIndex = Int32(item.tag) }
    }
  }
}
