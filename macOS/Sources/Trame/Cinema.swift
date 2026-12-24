import AVKit
import SwiftUI
import TrameMedia
import TrameSources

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
  var liveChannels: [Film] = []
  var liveChannelIndex: Int? = nil
  var library: Library? = nil
  var preferredAudioOverride: String? = nil
  var preferredSubtitleOverride: String? = nil
  var onTrackPreferenceChanged: (@MainActor (String?, String?) -> Void)? = nil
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
  @ViewState private var activeFilm: Film?
  @ViewState private var activeChannelIndex: Int?
  @ViewState private var previousChannelIndex: Int?
  @ViewState private var showingProgramme = false
  @ViewState private var liveEpg: EpgNowNext?
  @ViewState private var recorded = false
  @ViewState private var choosingTracks = false
  @ViewState private var appleControls = false
  @ViewState private var chromeVisible = true
  @ViewState private var chromePulse = 0
  @StateObject private var transport = Transport()

  private var currentFilm: Film { activeFilm ?? film }
  private var isLive: Bool { currentFilm.kind == .live }

  @ViewState private var sleepDeadline: Date?
  @ViewState private var sleepAtEnd = false

  private var sleepMenu: some View {
    Menu {
      if let sleepDeadline {
        Text(sleepDeadline, style: .time)
      }
      Button(tr("Désactivé")) {
        sleepDeadline = nil
        sleepAtEnd = false
      }
      ForEach([15, 30, 60], id: \.self) { minutes in
        Button("\(minutes) min") {
          sleepAtEnd = false
          sleepDeadline = Date().addingTimeInterval(Double(minutes * 60))
        }
      }
      if !isLive {
        Button(tr("Fin du titre")) {
          sleepDeadline = nil
          sleepAtEnd = true
        }
      }
    } label: {
      Image(systemName: sleepDeadline != nil || sleepAtEnd ? "moon.fill" : "moon")
    }.menuStyle(.borderlessButton).fixedSize().accessibilityLabel(tr("Minuterie"))
      .help(tr("Minuterie"))
  }

  private var headerBar: some View {
    HStack(spacing: 12) {
      Image(systemName: transport.audioOnly ? "waveform" : "play.rectangle")
        .foregroundStyle(coral).accessibilityHidden(true)
      VStack(alignment: .leading, spacing: 2) {
        Text(currentFilm.title).font(.headline).lineLimit(1)
        if !showingProgramme, let now = liveEpg?.now {
          Text(
            tr("En ce moment") + " : " + now.title
              + (liveEpg?.next.map { " · " + tr("À suivre") + " : " + $0.title } ?? "")
          )
          .font(.caption).foregroundStyle(coral.opacity(0.9)).lineLimit(1)
        } else {
          Text(InterfaceLanguage.sourceName(currentFilm.source))
            .font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
      }
      Spacer()
      if liveChannels.count > 1 {
        if let previous = previousChannelIndex {
          Button {
            if let index = previousChannelIndex { zapToChannel(index) }
          } label: {
            Image(systemName: "arrow.uturn.backward")
          }
          .keyboardShortcut(.leftArrow, modifiers: .option)
          .accessibilityLabel(tr("Chaîne précédente"))
          .help(tr("Chaîne précédente") + " · " + liveChannels[previous].title + " (⌥←)")
        }
        Menu {
          ForEach(Array(liveChannels.enumerated()), id: \.element.id) { idx, ch in
            Button {
              zapToChannel(idx)
            } label: {
              if idx == (activeChannelIndex ?? liveChannelIndex ?? -1) {
                Label(ch.title, systemImage: "checkmark")
              } else {
                Text(ch.title)
              }
            }
          }
        } label: {
          Label(tr("Chaînes"), systemImage: "list.bullet")
        }
        .fixedSize()
        .help(tr("Chaînes"))
      }
      if let liveEpg {
        Menu {
          ForEach(Array(liveEpg.schedule.enumerated()), id: \.offset) { _, program in
            let time = program.start?.formatted(date: .abbreviated, time: .shortened) ?? ""
            Text(time + "   " + program.title)
          }
        } label: {
          Image(systemName: "calendar.badge.clock")
        }.fixedSize().accessibilityLabel(tr("Guide TV")).help(tr("Guide TV"))
      }
      sleepMenu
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

  private func zapToChannel(_ index: Int) {
    guard liveChannels.indices.contains(index) else { return }
    let target = liveChannels[index]
    guard target.url != currentFilm.url else { return }
    previousChannelIndex = activeChannelIndex ?? liveChannelIndex
    windowState.changedChannel(target)
    showingProgramme = false
    activeFilm = target
    activeChannelIndex = index
    liveEpg = nil
    recorded = false
    if fallback == nil {
      transport.start(target.url, offset: 0, ready: recordPlayback)
    }
  }

  private var programmeBanner: some View {
    VStack(alignment: .leading, spacing: 6) {
      Text(currentFilm.title).font(.caption).foregroundStyle(.secondary)
      if let now = liveEpg?.now {
        Text(tr("En ce moment") + " · " + now.title).font(.headline)
        if let progress = now.progress() {
          ProgressView(value: progress).tint(coral).accessibilityLabel(now.title)
        }
      }
      if let next = liveEpg?.next {
        Text(tr("À suivre") + " · " + next.title).font(.callout).foregroundStyle(coral)
      }
    }
    .lineLimit(1).frame(maxWidth: 360, alignment: .leading)
    .padding(14).background(ink.opacity(0.94), in: RoundedRectangle(cornerRadius: 8))
    .padding(.horizontal, 18).padding(.top, 76)
    .allowsHitTesting(false)
  }

  var body: some View {
    Group {
      if windowState.isFullScreen {
        ZStack(alignment: .top) {
          if let fallback {
            CompatibilityPlayer(
              url: currentFilm.url, offset: fallback.offset, volume: fallback.volume, muted: fallback.muted,
              speed: fallback.speed, autoplay: fallback.autoplay,
              isFullScreen: true, controlsVisible: chromeVisible,
              isLive: isLive,
              preferredAudioOverride: preferredAudioOverride,
              preferredSubtitleOverride: preferredSubtitleOverride,
              onTrackPreferenceChanged: onTrackPreferenceChanged,
              toggleFullScreen: windowState.toggleFullScreen,
              onEnd: { if sleepAtEnd { close() } }, onProgress: onProgress, ready: recordPlayback)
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
              url: currentFilm.url, offset: fallback.offset, volume: fallback.volume, muted: fallback.muted,
              speed: fallback.speed, autoplay: fallback.autoplay,
              isFullScreen: false, controlsVisible: true,
              isLive: isLive,
              preferredAudioOverride: preferredAudioOverride,
              preferredSubtitleOverride: preferredSubtitleOverride,
              onTrackPreferenceChanged: onTrackPreferenceChanged,
              toggleFullScreen: windowState.toggleFullScreen,
              onEnd: { if sleepAtEnd { close() } }, onProgress: onProgress, ready: recordPlayback)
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
    .overlay(alignment: .topLeading) {
      if showingProgramme { programmeBanner }
    }
    .environment(\.locale, Locale(identifier: language))
    .background {
      Button("") {
        if windowState.isFullScreen { windowState.exitFullScreen() } else { close() }
      }.keyboardShortcut(.cancelAction).hidden()
      if liveChannels.count > 1 {
        Button("") {
          let cur = activeChannelIndex ?? liveChannelIndex ?? 0
          zapToChannel((cur - 1 + liveChannels.count) % liveChannels.count)
        }.keyboardShortcut(.upArrow, modifiers: .option).hidden()
        Button("") {
          let cur = activeChannelIndex ?? liveChannelIndex ?? 0
          zapToChannel((cur + 1) % liveChannels.count)
        }.keyboardShortcut(.downArrow, modifiers: .option).hidden()
      }
    }
    .task(id: currentFilm.url) {
      guard isLive else { return }
      let channel = currentFilm
      var loaded: EpgNowNext?
      if let login = library?.xtreamLoginURL(for: channel) {
        loaded = await CatalogLoader.shortEpg(loginURL: login, streamURL: channel.url, limit: 48)
      }
      guard !Task.isCancelled else { return }
      if loaded == nil { loaded = await GuideStore.shared.nowNext(for: channel) }
      guard !Task.isCancelled else { return }
      liveEpg = loaded
    }
    .task(id: recorded && liveEpg != nil ? currentFilm.url : nil) {
      guard recorded, liveEpg != nil else { return }
      showingProgramme = true
      try? await Task.sleep(for: .seconds(5))
      if !Task.isCancelled { showingProgramme = false }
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
    .onAppear {
      if activeChannelIndex == nil { activeChannelIndex = liveChannelIndex }
      transport.start(currentFilm.url, offset: resumePosition, ready: recordPlayback)
    }
    .task(id: sleepDeadline) {
      guard let sleepDeadline else { return }
      do {
        try await Task.sleep(for: .seconds(max(0, sleepDeadline.timeIntervalSinceNow)))
        if !Task.isCancelled { close() }
      } catch {}
    }
    .onChange(of: transport.reachedEnd) {
      if transport.reachedEnd && sleepAtEnd { close() }
    }
    .onChange(of: transport.phase) {
      if case .failed = transport.phase { switchToVLC() }
    }
    .task(id: transport.playing) {
      guard !isLive, fallback == nil, transport.playing else { return }
      while !Task.isCancelled {
        try? await Task.sleep(for: .seconds(5))
        guard !Task.isCancelled, fallback == nil else { break }
        if let duration = transport.timeline.duration, duration > 0 {
          onProgress(transport.timeline.elapsed, duration)
        }
      }
    }
    .onDisappear {
      if !isLive, fallback == nil, let duration = transport.timeline.duration, duration > 0 {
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
    if currentFilm.url.isFileURL { return true }
    guard ["http", "https"].contains(currentFilm.url.scheme?.lowercased()) else { return false }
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
    if let activeFilm { library?.played(activeFilm) } else { ready() }
  }
}
