import SwiftUI
@preconcurrency import VLCKit

@MainActor
private final class VLCSession: NSObject, ObservableObject, @preconcurrency VLCMediaPlayerDelegate {
  let player = VLCMediaPlayer(options: [
    "--quiet", "--no-video-title-show", "--no-metadata-network-access",
  ])
  @Published var state = VLCMediaPlayerState.opening
  @Published var elapsed = 0.0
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
    elapsed = offset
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
    if let ms = player.time.value?.doubleValue { elapsed = max(0, ms / 1000) }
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
            Text("Le lecteur VLC n’a pas pu ouvrir ce média.")
            Button("Réessayer") { restart(at: session.elapsed) }
          }.padding().background(panel)
        } else if session.state == .opening
          || (session.state == .buffering && session.wantsPlayback)
        {
          LoadingSignal(label: "Chargement avec VLC…").padding(8).background(panel)
        }
      }.frame(
        minWidth: 0, maxWidth: .infinity, minHeight: 100, idealHeight: 334, maxHeight: .infinity)
      PlayerControls(
        playing: session.wantsPlayback && session.state != .error, canPlay: session.canToggle,
        elapsed: session.elapsed, duration: session.duration,
        seekRange: player.isSeekable ? session.duration.map { 0...$0 } : nil,
        volume: $session.volume, muted: $session.muted, speed: $session.speed,
        togglePlay: togglePlay,
        seek: { seconds in
          player.time = VLCTime(number: NSNumber(value: seconds * 1000))
          session.elapsed = seconds
        }
      ) {
        Menu {
          trackMenu(
            "Audio", ids: player.audioTrackIndexes, names: player.audioTrackNames,
            selected: player.currentAudioTrackIndex
          ) {
            player.currentAudioTrackIndex = $0
            session.objectWillChange.send()
          }
          trackMenu(
            "Sous-titres", ids: player.videoSubTitlesIndexes, names: player.videoSubTitlesNames,
            selected: player.currentVideoSubTitleIndex
          ) {
            player.currentVideoSubTitleIndex = $0
            session.objectWillChange.send()
          }
        } label: {
          Image(systemName: "captions.bubble")
        }.menuStyle(.borderlessButton).fixedSize().accessibilityLabel("Audio et sous-titres")
      }
    }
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

  private func trackMenu(
    _ title: String, ids: [Any], names: [Any], selected: Int32,
    choose: @escaping (Int32) -> Void
  ) -> some View {
    Menu(title) {
      if ids.isEmpty { Text("Aucune piste disponible") }
      ForEach(Array(ids.indices), id: \.self) { i in
        if let id = (ids[i] as? NSNumber)?.int32Value {
          let name =
            id == -1
            ? "Désactivé"
            : (names.indices.contains(i) ? names[i] as? String : nil) ?? "Piste \(i + 1)"
          Button {
            choose(id)
          } label: {
            if id == selected { Label(name, systemImage: "checkmark") } else { Text(name) }
          }
        }
      }
    }
  }
}
