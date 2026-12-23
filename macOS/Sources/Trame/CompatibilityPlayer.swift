import TrameMedia
import SwiftUI
import UniformTypeIdentifiers
@preconcurrency import VLCKit

internal final class DisplaySleepInhibitor {
  private var activity: NSObjectProtocol?
  var isActive: Bool { activity != nil }

  func setActive(_ active: Bool) {
    if active {
      guard activity == nil else { return }
      activity = ProcessInfo.processInfo.beginActivity(
        options: .idleDisplaySleepDisabled, reason: "VLC video playback")
    } else if let token = activity {
      activity = nil
      ProcessInfo.processInfo.endActivity(token)
    }
  }

  deinit {
    if let token = activity {
      ProcessInfo.processInfo.endActivity(token)
    }
  }
}

@MainActor
private final class VLCSession: NSObject, ObservableObject, @preconcurrency VLCMediaPlayerDelegate {
  let player = VLCMediaPlayer(options: [
    "--quiet", "--no-video-title-show", "--no-metadata-network-access",
  ])
  @Published var state = VLCMediaPlayerState.opening { didSet { updateDisplaySleep() } }
  let timeline = PlaybackTimeline()
  @Published var volume = 1.0 { didSet { player.audio?.volume = Int32((volume * 100).rounded()) } }
  @Published var muted = false { didSet { player.audio?.isMuted = muted } }
  @Published var speed = 1.0 { didSet { player.rate = Float(speed) } }
  @Published private(set) var wantsPlayback = true { didSet { updateDisplaySleep() } }
  @Published private(set) var reconnecting = false
  private let displaySleep = DisplaySleepInhibitor()

  var duration: Double? {
    guard let ms = player.media?.length.value?.doubleValue, ms > 0 else { return nil }
    return ms / 1000
  }

  private var ready: (() -> Void)?
  var onProgress: (@MainActor (Double, Double) -> Void)?
  var onTrackPreferenceChanged: (@MainActor (String?, String?) -> Void)?
  var isLive = false
  var preferredAudioOverride: String?
  var preferredSubtitleOverride: String?
  private var currentURL: URL?
  private var hadPlayed = false
  private var reconnectAttempt = 0
  private var reconnectTask: Task<Void, Never>?
  private var lastReportedTime = -10.0
  private var userPickedAudio = false
  private var userPickedSubtitle = false

  var canToggle: Bool { state != .error && ready == nil && (!wantsPlayback || player.canPause) }

  func togglePause() {
    wantsPlayback.toggle()
    if wantsPlayback { player.play() } else { player.pause() }
    reportProgress(force: true)
  }

  func open(_ url: URL, offset: Double, autoplay: Bool, ready: @escaping () -> Void) {
    reconnectTask?.cancel()
    reconnectTask = nil
    reconnecting = false
    reconnectAttempt = 0
    hadPlayed = false
    currentURL = url
    self.ready = ready
    state = .opening
    timeline.elapsed = offset
    lastReportedTime = -10.0
    userPickedAudio = false
    userPickedSubtitle = false
    wantsPlayback = autoplay
    let media = VLCMedia(url: url)
    if offset.isFinite && offset > 0 { media.addOption(":start-time=\(offset)") }
    player.delegate = self
    player.media = media
    player.play()
  }

  func close() {
    reconnectTask?.cancel()
    reconnectTask = nil
    reconnecting = false
    reportProgress(force: true)
    ready = nil
    onProgress = nil
    onTrackPreferenceChanged = nil
    wantsPlayback = false
    displaySleep.setActive(false)
    player.delegate = nil
    player.stop()
    player.drawable = nil
  }

  func markUserPickedAudio(name: String? = nil) {
    userPickedAudio = true
    if let name, !name.isEmpty { onTrackPreferenceChanged?(name, nil) }
  }

  func markUserPickedSubtitle(name: String? = nil) {
    userPickedSubtitle = true
    if let name, !name.isEmpty { onTrackPreferenceChanged?(nil, name) }
  }

  private func scheduleLiveReconnect() {
    guard isLive, hadPlayed, wantsPlayback, reconnectAttempt < 3, let url = currentURL else { return }
    let delays: [Double] = [1.5, 3.5, 7.0]
    let delay = delays[reconnectAttempt]
    reconnectAttempt += 1
    reconnecting = true
    reconnectTask?.cancel()
    reconnectTask = Task { @MainActor [weak self] in
      try? await Task.sleep(for: .seconds(delay))
      guard let self, !Task.isCancelled, self.wantsPlayback else { return }
      let media = VLCMedia(url: url)
      self.player.media = media
      self.player.play()
    }
  }

  private func reportProgress(force: Bool) {
    guard !isLive, let duration, duration > 0 else { return }
    if force || abs(timeline.elapsed - lastReportedTime) >= 5 {
      lastReportedTime = timeline.elapsed
      onProgress?(timeline.elapsed, duration)
    }
  }

  private func updateDisplaySleep() {
    displaySleep.setActive(
      CompatibilityPlayer.shouldPreventDisplaySleep(wantsPlayback: wantsPlayback, state: state))
  }

  func mediaPlayerStateChanged(_ notification: Notification) {
    let next = player.state
    if next != state && next != .esAdded && !(next == .stopped && state == .error) { state = next }
    if next == .esAdded {
      applyPreferredTracks()
      objectWillChange.send()
    }
    if next == .ended {
      if let duration, duration > 0 { onProgress?(duration, duration) }
      if isLive && hadPlayed && wantsPlayback && reconnectAttempt < 3 {
        scheduleLiveReconnect()
      } else {
        wantsPlayback = false
      }
    } else if next == .error && isLive && hadPlayed && wantsPlayback && reconnectAttempt < 3 {
      scheduleLiveReconnect()
    } else if next == .stopped && ready == nil {
      reportProgress(force: true)
      wantsPlayback = false
    }
    if next == .playing {
      hadPlayed = true
      reconnectAttempt = 0
      reconnecting = false
      started()
    }
  }

  func mediaPlayerTimeChanged(_ notification: Notification) {
    if let ms = player.time.value?.doubleValue {
      let seconds = max(0, ms / 1000)
      if seconds != timeline.elapsed { timeline.elapsed = seconds }
    }
    if player.isPlaying {
      if state != .playing { state = .playing }
      started()
      reportProgress(force: false)
    }
  }

  private func started() {
    guard let callback = ready else { return }
    ready = nil
    // Some outputs become available only after the first frame is decoded.
    player.audio?.volume = Int32((volume * 100).rounded())
    player.audio?.isMuted = muted
    player.rate = Float(speed)
    applyPreferredTracks()
    if !wantsPlayback { player.pause() }
    callback()
  }

  private func applyPreferredTracks() {
    let audioPref = (preferredAudioOverride?.isEmpty == false ? preferredAudioOverride : nil)
      ?? UserDefaults.standard.string(forKey: "preferredAudioLanguage") ?? ""
    if !userPickedAudio && !audioPref.isEmpty,
      let match = Self.matchingTrackIndex(
        code: audioPref, ids: player.audioTrackIndexes, names: player.audioTrackNames)
    {
      if player.currentAudioTrackIndex != match { player.currentAudioTrackIndex = match }
      userPickedAudio = true
    }

    let subPref = (preferredSubtitleOverride?.isEmpty == false ? preferredSubtitleOverride : nil)
      ?? UserDefaults.standard.string(forKey: "preferredSubtitleLanguage") ?? ""
    if !userPickedSubtitle && !subPref.isEmpty {
      if subPref == "off" {
        if player.currentVideoSubTitleIndex != -1 { player.currentVideoSubTitleIndex = -1 }
        userPickedSubtitle = true
      } else if let match = Self.matchingTrackIndex(
        code: subPref, ids: player.videoSubTitlesIndexes, names: player.videoSubTitlesNames)
      {
        if player.currentVideoSubTitleIndex != match { player.currentVideoSubTitleIndex = match }
        userPickedSubtitle = true
      }
    }
  }

  private static func matchingTrackIndex(code: String, ids: [Any], names: [Any]) -> Int32? {
    let target = code.lowercased()
    var needles = [target]
    if let localized = InterfaceLanguage.locale.localizedString(forLanguageCode: target)?.lowercased() {
      needles.append(localized)
    }
    if let native = Locale(identifier: target).localizedString(forLanguageCode: target)?.lowercased() {
      needles.append(native)
    }
    if let english = Locale(identifier: "en").localizedString(forLanguageCode: target)?.lowercased() {
      needles.append(english)
    }
    for (index, value) in ids.enumerated() {
      guard let id = value as? NSNumber, id.int32Value != -1 else { continue }
      let rawName = (names.indices.contains(index) ? names[index] as? String : nil)?.lowercased() ?? ""
      if needles.contains(where: { needle in
        !needle.isEmpty && (rawName.contains(needle) || rawName == needle)
      }) {
        return id.int32Value
      }
    }
    return nil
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
  var isFullScreen: Bool = false
  var controlsVisible: Bool = true
  var isLive: Bool = false
  var preferredAudioOverride: String? = nil
  var preferredSubtitleOverride: String? = nil
  var onTrackPreferenceChanged: (@MainActor (String?, String?) -> Void)? = nil
  var toggleFullScreen: () -> Void = { NSApp.keyWindow?.toggleFullScreen(nil) }
  var onEnd: @MainActor () -> Void = {}
  var onProgress: @MainActor (Double, Double) -> Void = { _, _ in }
  let ready: () -> Void
  @StateObject private var session = VLCSession()

  private var player: VLCMediaPlayer { session.player }

  var body: some View {
    let videoSurface = ZStack {
      VLCDisplay(session: session)
        .onTapGesture(count: 2) { toggleFullScreen() }
      if session.reconnecting {
        LoadingSignal(label: tr("Reconnexion au flux…")).padding(8).background(panel)
      } else if session.state == .error {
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

    let controlsBar = PlayerControls(
      playing: session.wantsPlayback && session.state != .error, canPlay: session.canToggle,
      timeline: session.timeline, duration: session.duration,
      seekRange: player.isSeekable ? session.duration.map { 0...$0 } : nil,
      volume: $session.volume, muted: $session.muted, speed: $session.speed,
      togglePlay: togglePlay,
      seek: { seconds in
        player.time = VLCTime(number: NSNumber(value: seconds * 1000))
        session.timeline.elapsed = seconds
      },
      isFullScreen: isFullScreen,
      toggleFullScreen: toggleFullScreen
    ) {
      VLCTrackButton(
        player: player,
        onManualAudio: { name in session.markUserPickedAudio(name: name) },
        onManualSubtitle: { name in session.markUserPickedSubtitle(name: name) }
      ).fixedSize()
    }

    Group {
      if isFullScreen {
        ZStack(alignment: .bottom) {
          videoSurface
          controlsBar
            .opacity(controlsVisible ? 1 : 0)
            .allowsHitTesting(controlsVisible)
            .animation(.easeOut(duration: 0.2), value: controlsVisible)
        }
      } else {
        VStack(spacing: 0) {
          videoSurface
          controlsBar
        }
      }
    }
    .environment(\.locale, Locale(identifier: language))
    .onAppear {
      session.onProgress = onProgress
      session.onTrackPreferenceChanged = onTrackPreferenceChanged
      session.isLive = isLive
      session.preferredAudioOverride = preferredAudioOverride
      session.preferredSubtitleOverride = preferredSubtitleOverride
      session.volume = volume
      session.muted = muted
      session.speed = speed
      session.open(url, offset: offset, autoplay: autoplay, ready: ready)
    }
    .onChange(of: session.state) { if session.state == .ended { onEnd() } }
    .onChange(of: url) { _, nextURL in
      session.isLive = isLive
      session.open(nextURL, offset: 0, autoplay: true, ready: ready)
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

  internal static func shouldPreventDisplaySleep(
    wantsPlayback: Bool, state: VLCMediaPlayerState
  ) -> Bool {
    wantsPlayback && (state == .playing || state == .buffering)
  }

}

private struct VLCTrackButton: NSViewRepresentable {
  let player: VLCMediaPlayer
  let onManualAudio: @MainActor (String?) -> Void
  let onManualSubtitle: @MainActor (String?) -> Void

  func makeCoordinator() -> Coordinator {
    Coordinator(player: player, onManualAudio: onManualAudio, onManualSubtitle: onManualSubtitle)
  }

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
    let onManualAudio: @MainActor (String?) -> Void
    let onManualSubtitle: @MainActor (String?) -> Void
    init(
      player: VLCMediaPlayer,
      onManualAudio: @escaping @MainActor (String?) -> Void,
      onManualSubtitle: @escaping @MainActor (String?) -> Void
    ) {
      self.player = player
      self.onManualAudio = onManualAudio
      self.onManualSubtitle = onManualSubtitle
    }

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

      menu.addItem(.separator())

      let delayOffsets = [-500, -100, 0, 100, 500]
      let audioDelayMenu = NSMenu(title: tr("Décalage audio"))
      let currentAudioMs = player.currentAudioPlaybackDelay / 1000
      for ms in delayOffsets {
        let item = audioDelayMenu.addItem(
          withTitle: ms > 0 ? "+\(ms) ms" : "\(ms) ms",
          action: #selector(selectAudioDelay(_:)), keyEquivalent: "")
        item.target = self
        item.tag = ms
        item.state = currentAudioMs == ms ? .on : .off
      }
      menu.addItem(withTitle: tr("Décalage audio"), action: nil, keyEquivalent: "").submenu = audioDelayMenu

      let subDelayMenu = NSMenu(title: tr("Décalage sous-titres"))
      let currentSubMs = player.currentVideoSubTitleDelay / 1000
      for ms in delayOffsets {
        let item = subDelayMenu.addItem(
          withTitle: ms > 0 ? "+\(ms) ms" : "\(ms) ms",
          action: #selector(selectSubtitleDelay(_:)), keyEquivalent: "")
        item.target = self
        item.tag = ms
        item.state = currentSubMs == ms ? .on : .off
      }
      menu.addItem(withTitle: tr("Décalage sous-titres"), action: nil, keyEquivalent: "").submenu = subDelayMenu

      let loadSub = menu.addItem(
        withTitle: tr("Charger un sous-titre…"),
        action: #selector(loadSubtitle(_:)), keyEquivalent: "")
      loadSub.target = self

      menu.popUp(positioning: nil, at: NSPoint(x: 0, y: button.bounds.minY), in: button)
    }

    @objc func selectAudio(_ item: NSMenuItem) {
      onManualAudio(item.tag == -1 ? nil : item.title)
      if player.currentAudioTrackIndex != Int32(item.tag) { player.currentAudioTrackIndex = Int32(item.tag) }
    }

    @objc func selectSubtitle(_ item: NSMenuItem) {
      onManualSubtitle(item.tag == -1 ? "off" : item.title)
      if player.currentVideoSubTitleIndex != Int32(item.tag) { player.currentVideoSubTitleIndex = Int32(item.tag) }
    }

    @objc func selectAudioDelay(_ item: NSMenuItem) {
      player.currentAudioPlaybackDelay = item.tag * 1000
    }

    @objc func selectSubtitleDelay(_ item: NSMenuItem) {
      player.currentVideoSubTitleDelay = item.tag * 1000
    }

    @objc func loadSubtitle(_ item: NSMenuItem) {
      let panel = NSOpenPanel()
      panel.allowsMultipleSelection = false
      panel.canChooseDirectories = false
      panel.allowedContentTypes = ["srt", "vtt", "ass", "ssa", "sub"]
        .compactMap { UTType(filenameExtension: $0) }
      guard panel.runModal() == .OK, let url = panel.url else { return }
      onManualSubtitle(nil)
      player.addPlaybackSlave(url, type: .subtitle, enforce: true)
    }
  }
}
