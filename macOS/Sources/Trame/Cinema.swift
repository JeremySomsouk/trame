import TrameMedia
import AVKit
import SwiftUI

private struct Screen: NSViewRepresentable {
  let player: AVPlayer
  let controls: AVPlayerViewControlsStyle

  func makeNSView(context: Context) -> AVPlayerView {
    let view = AVPlayerView()
    view.showsFullScreenToggleButton = true
    view.allowsPictureInPicturePlayback = true
    updateNSView(view, context: context)
    return view
  }

  func updateNSView(_ view: AVPlayerView, context: Context) {
    if view.player !== player { view.player = player }
    if view.controlsStyle != controls { view.controlsStyle = controls }
  }

  static func dismantleNSView(_ view: AVPlayerView, coordinator: Void) {
    view.player = nil
  }
}

private struct WaitingIndicator: View {
  let opening: Bool
  let retry: () -> Void
  @ViewState private var visible = false
  @ViewState private var showRetry = false

  var body: some View {
    ZStack {
      if visible {
        HStack(spacing: 9) {
          LoadingSignal(label: opening ? tr("Ouverture…") : tr("Mise en mémoire tampon…"))
          if showRetry {
            Button(tr("Réessayer"), action: retry)
          }
        }
        .font(.callout)
        .padding(.horizontal, 14).padding(.vertical, 9)
        .background(ink.opacity(0.95), in: RoundedRectangle(cornerRadius: 6))
      }
    }
    .task {
      do {
        try await Task.sleep(for: .milliseconds(400))
        visible = true
        try await Task.sleep(for: .seconds(12))
        showRetry = true
      } catch {}
    }
  }
}

struct Cinema: View {
  @AppStorage("interfaceLanguage") private var language = "fr"
  let film: Film
  var resumePosition: Double = 0
  var onProgress: @MainActor (Double, Double) -> Void = { _, _ in }
  @ObservedObject var windowState: PlaybackWindowState
  var nextEpisode: (@MainActor () -> Void)? = nil
  let ready: @MainActor () -> Void
  let close: @MainActor () -> Void
  private struct Handoff {
    let offset: Double
    let volume: Double
    let muted: Bool
    let speed: Double
    let autoplay: Bool
  }

  @ViewState private var fallback: Handoff?
  @ViewState private var recorded = false
  @ViewState private var choosingTracks = false
  @ViewState private var appleControls = false
  @ViewState private var chromeVisible = true
  @ViewState private var chromePulse = 0
  @StateObject private var transport = Transport()

  private var headerBar: some View {
    HStack(spacing: 12) {
      Image(systemName: transport.audioOnly ? "waveform" : "play.rectangle")
        .foregroundStyle(coral).accessibilityHidden(true)
      VStack(alignment: .leading, spacing: 3) {
        Text(film.title).font(.headline).lineLimit(1)
        Text(InterfaceLanguage.sourceName(film.source)).font(.caption).foregroundStyle(.secondary).lineLimit(1)
      }
      Spacer()
      if let nextEpisode {
        Button(tr("Épisode suivant"), action: nextEpisode)
      }
      if fallback == nil {
        Menu {
          Toggle(tr("Commandes Apple (AirPlay, image dans l’image)"), isOn: $appleControls)
        } label: {
          Image(systemName: "ellipsis.circle")
        }.menuStyle(.borderlessButton).fixedSize().accessibilityLabel(tr("Options du lecteur Apple"))
        if canUseVLC {
          Button("VLC", action: switchToVLC).help(tr("Ouvrir avec le lecteur VLC"))
        }
      }
      Button(tr("Fermer"), action: close)
    }.padding(.horizontal, 18).padding(.vertical, 12)
      .background(windowState.isFullScreen ? panel.opacity(0.92) : panel)
  }

  var body: some View {
    Group {
      if windowState.isFullScreen {
        ZStack(alignment: .top) {
          if let fallback {
            CompatibilityPlayer(
              url: film.url, offset: fallback.offset, volume: fallback.volume, muted: fallback.muted,
              speed: fallback.speed, autoplay: fallback.autoplay,
              isFullScreen: true, controlsVisible: chromeVisible,
              toggleFullScreen: windowState.toggleFullScreen,
              onProgress: onProgress, ready: recordPlayback)
          } else {
            ZStack(alignment: .bottom) {
              nativeScreen
              if !appleControls {
                PlayerControls(
                  playing: transport.playing, canPlay: transport.canPlay,
                  timeline: transport.timeline, duration: transport.timeline.duration,
                  seekRange: transport.timeline.seekRange, volume: $transport.volume,
                  muted: $transport.muted, speed: $transport.speed, togglePlay: transport.togglePlay,
                  seek: transport.seek,
                  isFullScreen: true, toggleFullScreen: windowState.toggleFullScreen
                ) { trackButton }
                  .opacity(chromeVisible ? 1 : 0)
                  .allowsHitTesting(chromeVisible)
                  .animation(.easeOut(duration: 0.2), value: chromeVisible)
              }
            }
          }
          headerBar
            .opacity(chromeVisible ? 1 : 0)
            .allowsHitTesting(chromeVisible)
            .animation(.easeOut(duration: 0.2), value: chromeVisible)
        }
      } else {
        VStack(spacing: 0) {
          headerBar
          Divider()
          if let fallback {
            CompatibilityPlayer(
              url: film.url, offset: fallback.offset, volume: fallback.volume, muted: fallback.muted,
              speed: fallback.speed, autoplay: fallback.autoplay,
              isFullScreen: false, controlsVisible: true,
              toggleFullScreen: windowState.toggleFullScreen,
              onProgress: onProgress, ready: recordPlayback)
          } else {
            nativeScreen
            if !appleControls {
              PlayerControls(
                playing: transport.playing, canPlay: transport.canPlay,
                timeline: transport.timeline, duration: transport.timeline.duration,
                seekRange: transport.timeline.seekRange, volume: $transport.volume,
                muted: $transport.muted, speed: $transport.speed, togglePlay: transport.togglePlay,
                seek: transport.seek,
                isFullScreen: false, toggleFullScreen: windowState.toggleFullScreen
              ) { trackButton }
            }
          }
        }
      }
    }
    .frame(minWidth: 360, idealWidth: 700, maxWidth: .infinity).background(panel)
    .environment(\.locale, Locale(identifier: language))
    .background {
      Button("") {
        if windowState.isFullScreen { windowState.exitFullScreen() } else { close() }
      }.keyboardShortcut(.cancelAction).hidden()
    }
    .onContinuousHover { phase in
      if case .active = phase, windowState.isFullScreen {
        chromeVisible = true
        chromePulse += 1
      }
    }
    .onChange(of: windowState.isFullScreen) { _, fullScreen in
      chromeVisible = true
      if fullScreen { chromePulse += 1 }
    }
    .task(id: "\(windowState.isFullScreen)-\(chromePulse)-\(transport.playing)") {
      guard windowState.isFullScreen, chromeVisible, fallback != nil || transport.playing else {
        return
      }
      try? await Task.sleep(for: .seconds(2.5))
      if !Task.isCancelled && windowState.isFullScreen { chromeVisible = false }
    }
    .onAppear { transport.start(film.url, offset: resumePosition, ready: recordPlayback) }
    .onChange(of: transport.phase) {
      if case .failed = transport.phase { switchToVLC() }
    }
    .task(id: transport.playing) {
      guard fallback == nil, transport.playing else { return }
      while !Task.isCancelled {
        try? await Task.sleep(for: .seconds(5))
        guard !Task.isCancelled, fallback == nil else { break }
        if let duration = transport.timeline.duration, duration > 0 {
          onProgress(transport.timeline.elapsed, duration)
        }
      }
    }
    .onDisappear {
      if fallback == nil, let duration = transport.timeline.duration, duration > 0 {
        onProgress(transport.timeline.elapsed, duration)
      }
      transport.stop()
    }
  }

  private var trackButton: some View {
    Button {
      choosingTracks.toggle()
    } label: {
      Label(tr("Audio et sous-titres"), systemImage: "captions.bubble").labelStyle(.iconOnly)
    }
    .help(tr("Audio et sous-titres")).disabled(!transport.canPlay)
    .popover(isPresented: $choosingTracks) {
      if let item = transport.player.currentItem {
        PlaybackTracks(item: item, canUseVLC: canUseVLC, switchToVLC: switchToVLC).id(item)
      }
    }
  }

  private var nativeScreen: some View {
    ZStack(alignment: .bottom) {
      if transport.audioOnly {
        Image(systemName: "hifispeaker.2")
          .font(.system(size: 44, weight: .light)).foregroundStyle(coral).accessibilityHidden(true)
          .frame(maxWidth: .infinity, maxHeight: .infinity)
          .padding(.bottom, appleControls ? 48 : 0)
      }
      Screen(
        player: transport.player,
        controls: appleControls ? (transport.audioOnly ? .inline : .floating) : .none
      )
      .frame(height: transport.audioOnly ? (appleControls ? 48 : 0) : nil)
      .onTapGesture(count: 2) { windowState.toggleFullScreen() }
      if case .failed(let detail) = transport.phase {
        VStack(spacing: 10) {
          Text(tr("Lecture indisponible")).font(.headline)
          Text(detail).font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
          Button(tr("Réessayer"), action: transport.retry)
        }.padding(16).frame(maxWidth: .infinity, maxHeight: .infinity).background(ink)
      } else if transport.phase == .opening || transport.phase == .buffering {
        WaitingIndicator(opening: transport.phase == .opening, retry: transport.retry)
          .id(transport.player.currentItem).frame(maxWidth: .infinity, maxHeight: .infinity)
      }
    }.frame(minHeight: 100, idealHeight: transport.audioOnly ? 134 : 334, maxHeight: .infinity)
      .background(transport.audioOnly ? ink : .black)
  }

  private var canUseVLC: Bool {
    if film.url.isFileURL { return true }
    guard ["http", "https"].contains(film.url.scheme?.lowercased()) else { return false }
    // The optional host-restricted build relies on ATS, including on redirects.
    let ats = Bundle.main.object(forInfoDictionaryKey: "NSAppTransportSecurity") as? [String: Any]
    return ats?["NSExceptionDomains"] == nil
  }

  private func switchToVLC() {
    guard canUseVLC, fallback == nil else { return }
    let seconds = transport.player.currentTime().seconds
    let offset = seconds.isFinite && seconds > 0 ? seconds : resumePosition
    if let duration = transport.timeline.duration, duration > 0, offset > 0 {
      onProgress(offset, duration)
    }
    fallback = Handoff(
      offset: max(0, offset), volume: transport.volume,
      muted: transport.muted, speed: transport.speed,
      autoplay: transport.phase != .available || transport.player.timeControlStatus != .paused)
    choosingTracks = false
    transport.stop()
  }

  private func recordPlayback() {
    guard !recorded else { return }
    recorded = true
    ready()
  }
}
