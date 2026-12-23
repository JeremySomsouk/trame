import AVFoundation
import Combine
import Observation
import TrameMedia

@MainActor
@Observable final class PlaybackTimeline {
  var elapsed = 0.0
  var duration: Double?
  var seekRange: ClosedRange<Double>?

  func updatePosition(_ seconds: Double, in ranges: [ClosedRange<Double>]) {
    let position = seconds.isFinite ? max(0, seconds) : 0
    // Playback can cross a discontinuity without a metadata change.
    let range = ranges.first { $0.contains(position) } ?? ranges.last
    if seekRange != range { seekRange = range }
    if elapsed != position { elapsed = position }
  }
}

@MainActor
final class Transport: ObservableObject {
  enum Phase: Equatable {
    case idle, opening, buffering, available
    case failed(String)
  }

  let timeline = PlaybackTimeline()
  private var seekableRanges: [ClosedRange<Double>] = []
  @Published private(set) var playing = false
  @Published private(set) var player = AVPlayer()
  @Published private(set) var phase: Phase = .idle
  @Published private(set) var audioOnly = false

  private var observations: [NSKeyValueObservation] = []
  private var failureObserver: AnyCancellable?
  private var endObserver: AnyCancellable?
  private var timeObserver: Any?
  @Published private(set) var reachedEnd = false
  private var onFirstPlayback: (@MainActor () -> Void)?
  private var url: URL?
  private var resumeTime: CMTime?
  private var seekOnReady = false
  private var appliedPreferredTracks = false

  func start(_ url: URL, offset: Double = 0, ready: @escaping @MainActor () -> Void) {
    stop()
    self.url = url
    if offset.isFinite && offset > 0 {
      resumeTime = CMTime(seconds: offset, preferredTimescale: 600)
    }
    onFirstPlayback = ready
    open(url)
  }

  func retry() {
    guard let url, let item = player.currentItem else { return }
    let position = item.currentTime()
    if position.isNumeric, position.seconds > 0, item.duration.isNumeric, position < item.duration {
      resumeTime = position
    }
    detach()
    open(url)
  }

  private func open(_ url: URL) {
    // A failed AVPlayer cannot accept another item. Keep the native view and
    // the user's audio settings when a retry requires a new playback engine.
    if player.status == .failed {
      let replacement = AVPlayer()
      replacement.volume = player.volume
      replacement.isMuted = player.isMuted
      replacement.defaultRate = player.defaultRate
      player = replacement
    }
    phase = .opening
    let item = AVPlayerItem(asset: AVURLAsset(url: url), automaticallyLoadedAssetKeys: [])
    player.replaceCurrentItem(with: item)
    let refresh: @Sendable () -> Void = { [weak self] in
      Task { @MainActor in self?.refresh(item) }
    }
    let settingsChanged: @Sendable () -> Void = { [weak self] in
      Task { @MainActor in
        guard let self, self.player.currentItem === item else { return }
        self.objectWillChange.send()
      }
    }
    observations = [
      player.observe(\.volume, options: [.new]) { _, _ in settingsChanged() },
      player.observe(\.isMuted, options: [.new]) { _, _ in settingsChanged() },
      player.observe(\.defaultRate, options: [.new]) { _, _ in settingsChanged() },
      item.observe(\.duration, options: [.new]) { [weak self] item, _ in
        Task { @MainActor in self?.updateMetadata(item) }
      },
      item.observe(\.seekableTimeRanges, options: [.new]) { [weak self] item, _ in
        Task { @MainActor in self?.updateMetadata(item) }
      },
      item.observe(\.status, options: [.initial, .new]) { _, _ in refresh() },
      player.observe(\.timeControlStatus, options: [.new]) { _, _ in refresh() },
      player.observe(\.status, options: [.new]) { _, _ in refresh() },
      item.observe(\.tracks, options: [.initial, .new]) { [weak self] item, _ in
        Task { @MainActor in self?.updateTracks(item) }
      },
    ]
    timeObserver = player.addPeriodicTimeObserver(
      forInterval: CMTime(value: 1, timescale: 2), queue: .main
    ) { @Sendable [weak self] _ in
      MainActor.assumeIsolated { self?.updateTimeline(item) }
    }
    endObserver = NotificationCenter.default.publisher(
      for: AVPlayerItem.didPlayToEndTimeNotification, object: item
    ).sink { @Sendable [weak self] _ in
      Task { @MainActor in
        guard let self, self.player.currentItem === item else { return }
        self.reachedEnd = true
        self.refresh(item)
      }
    }
    failureObserver = NotificationCenter.default.publisher(
      for: AVPlayerItem.failedToPlayToEndTimeNotification, object: item
    ).sink { @Sendable [weak self] notification in
      let error = notification.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? NSError
      Task { @MainActor in self?.fail(item, error: error) }
    }
    // AVPlayer starts as soon as its native buffering policy permits. Do not
    // gate live streams on duration metadata or a round trip through SwiftUI.
    seekOnReady = resumeTime != nil
    if !seekOnReady { player.play() }
  }

  private func refresh(_ item: AVPlayerItem) {
    guard player.currentItem === item else { return }
    if case .failed = phase { return }
    if item.status == .failed || player.status == .failed {
      fail(item, error: (item.error ?? player.error) as NSError?)
      return
    }
    let active = player.timeControlStatus != .paused
    if active != playing { playing = active }
    guard item.status == .readyToPlay else { return }
    if phase == .opening { updateMetadata(item) } else { updateTimeline(item) }
    if seekOnReady, let resumeTime {
      seekOnReady = false
      let tolerance = CMTime(value: 1, timescale: 2)
      player.seek(to: resumeTime, toleranceBefore: tolerance, toleranceAfter: tolerance)
      player.play()
    }
    let next: Phase =
      player.timeControlStatus == .waitingToPlayAtSpecifiedRate ? .buffering : .available
    if phase != next { phase = next }
    if player.timeControlStatus == .playing {
      resumeTime = nil
      let callback = onFirstPlayback
      onFirstPlayback = nil
      callback?()
    }
  }

  private func updateMetadata(_ item: AVPlayerItem) {
    guard player.currentItem === item, item.status == .readyToPlay else { return }
    let duration = item.duration.seconds
    timeline.duration = duration.isFinite && duration > 0 ? duration : nil
    seekableRanges = item.seekableTimeRanges.compactMap { value in
      let range = value.timeRangeValue
      let start = range.start.seconds
      let end = range.end.seconds
      guard start.isFinite, end.isFinite, end > start else { return nil }
      return start...end
    }
    if seekableRanges.isEmpty, url?.isFileURL == true, let length = timeline.duration {
      seekableRanges = [0...length]
    }
    updateTimeline(item)
  }

  private func updateTimeline(_ item: AVPlayerItem) {
    guard player.currentItem === item, item.status == .readyToPlay else { return }
    timeline.updatePosition(item.currentTime().seconds, in: seekableRanges)
  }

  var canPlay: Bool { phase == .available || phase == .buffering }

  var volume: Double {
    get { Double(player.volume) }
    set { player.volume = Float(max(0, min(1, newValue))) }
  }

  var muted: Bool {
    get { player.isMuted }
    set { player.isMuted = newValue }
  }

  var speed: Double {
    get { Double(player.defaultRate) }
    set {
      player.defaultRate = Float(newValue)
      if player.timeControlStatus != .paused { player.play() }
    }
  }

  func seek(to seconds: Double) {
    guard seconds.isFinite, canPlay, let range = timeline.seekRange,
      let item = player.currentItem
    else { return }
    let target = min(range.upperBound, max(range.lowerBound, seconds))
    if reachedEnd { reachedEnd = false }
    let tolerance = CMTime(value: 1, timescale: 4)
    player.seek(
      to: CMTime(seconds: target, preferredTimescale: 600),
      toleranceBefore: tolerance, toleranceAfter: tolerance
    ) { @Sendable [weak self] finished in
      guard finished else { return }
      // A paused timebase may not tick again after the seek completes.
      Task { @MainActor in self?.updateTimeline(item) }
    }
  }

  func togglePlay() {
    guard canPlay else { return }
    if player.timeControlStatus != .paused {
      player.pause()
    } else {
      let atEnd =
        timeline.duration.map { player.currentTime().seconds >= $0 - 1.0 / 600 } ?? reachedEnd
      if atEnd, let start = timeline.seekRange?.lowerBound { seek(to: start) }
      player.play()
    }
  }

  private func updateTracks(_ item: AVPlayerItem) {
    guard player.currentItem === item else { return }
    let tracks = item.tracks
    let onlyAudio =
      tracks.contains { $0.assetTrack?.mediaType == .audio }
      && !tracks.contains { $0.assetTrack?.mediaType == .video || $0.assetTrack == nil }
    if onlyAudio != audioOnly { audioOnly = onlyAudio }
    if !appliedPreferredTracks {
      appliedPreferredTracks = true
      Task { @MainActor [weak self] in
        await self?.applyPreferredTracks(to: item)
      }
    }
  }

  private func applyPreferredTracks(to item: AVPlayerItem) async {
    guard player.currentItem === item else { return }
    let audioPref = UserDefaults.standard.string(forKey: "preferredAudioLanguage") ?? ""
    let subPref = UserDefaults.standard.string(forKey: "preferredSubtitleLanguage") ?? ""
    if !audioPref.isEmpty,
      let group = try? await item.asset.loadMediaSelectionGroup(for: .audible),
      let match = Self.matchingOption(in: group.options, languageCode: audioPref)
    {
      guard player.currentItem === item else { return }
      item.select(match, in: group)
    }
    if !subPref.isEmpty,
      let group = try? await item.asset.loadMediaSelectionGroup(for: .legible)
    {
      guard player.currentItem === item else { return }
      if subPref == "off" {
        if group.allowsEmptySelection { item.select(nil, in: group) }
      } else if let match = Self.matchingOption(in: group.options, languageCode: subPref) {
        item.select(match, in: group)
      }
    }
  }

  private static func matchingOption(
    in options: [AVMediaSelectionOption], languageCode: String
  ) -> AVMediaSelectionOption? {
    let target = languageCode.lowercased()
    return options.first { option in
      if let code = option.locale?.language.languageCode?.identifier.lowercased(), code == target {
        return true
      }
      if let id = option.locale?.identifier.lowercased(),
        id == target || id.hasPrefix(target + "-") || id.hasPrefix(target + "_")
      {
        return true
      }
      return false
    }
  }

  private func fail(_ item: AVPlayerItem, error: NSError?) {
    guard player.currentItem === item else { return }
    if case .failed = phase { return }
    player.pause()
    if playing { playing = false }
    if error?.domain == NSURLErrorDomain {
      phase = .failed(tr("Vérifiez la connexion et la disponibilité de la source."))
    } else if url?.isFileURL == true {
      phase = .failed(
        tr("Vérifiez que le fichier est accessible et que son format est pris en charge."))
    } else {
      phase = .failed(tr("Vérifiez la disponibilité du flux et son format."))
    }
  }

  func stop() {
    detach()
    url = nil
    resumeTime = nil
    onFirstPlayback = nil
    if audioOnly { audioOnly = false }
    if phase != .idle { phase = .idle }
  }

  private func detach() {
    observations.removeAll()
    failureObserver = nil
    endObserver = nil
    if let timeObserver {
      player.removeTimeObserver(timeObserver)
      self.timeObserver = nil
    }
    reachedEnd = false
    appliedPreferredTracks = false
    if playing { playing = false }
    seekableRanges.removeAll()
    timeline.elapsed = 0
    timeline.duration = nil
    timeline.seekRange = nil
    if let item = player.currentItem {
      item.cancelPendingSeeks()
      player.pause()
      player.replaceCurrentItem(with: nil)
    }
  }
}
