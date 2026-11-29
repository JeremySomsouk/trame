import AVFoundation
import Testing

@testable import Trame

@MainActor
private func waitForPlaybackState(
  sourceLocation: SourceLocation = #_sourceLocation, _ predicate: () -> Bool
) async throws {
  let clock = ContinuousClock()
  let deadline = clock.now.advanced(by: .seconds(8))
  while !predicate(), clock.now < deadline {
    try await Task.sleep(for: .milliseconds(20))
  }
  try #require(predicate(), sourceLocation: sourceLocation)
}

@MainActor
@Test func localVideoStartsAndRecoversAtItsPosition() async throws {
  let url = try #require(Film.editions.first?.url)
  let transport = Transport()
  defer { transport.stop() }
  var starts = 0
  transport.start(url) { starts += 1 }
  try await waitForPlaybackState { starts == 1 }
  let oldItem = try #require(transport.player.currentItem)
  #expect(!transport.audioOnly)
  #expect(oldItem.automaticallyLoadedAssetKeys.isEmpty)
  // AVKit's native scrubber can still seek with duration removed from the startup gate.
  let moved = await transport.player.seek(to: CMTime(seconds: 4, preferredTimescale: 600))
  #expect(moved)
  NotificationCenter.default.post(
    name: AVPlayerItem.failedToPlayToEndTimeNotification, object: oldItem)
  try await waitForPlaybackState { if case .failed = transport.phase { true } else { false } }
  transport.retry()
  NotificationCenter.default.post(
    name: AVPlayerItem.failedToPlayToEndTimeNotification, object: oldItem)
  try await waitForPlaybackState {
    transport.phase == .available && transport.player.timeControlStatus == .playing
      && transport.player.currentTime().seconds >= 3
  }
  #expect(transport.player.currentItem !== oldItem)
  #expect(starts == 1)
  transport.stop()
  #expect(transport.player.currentItem == nil)
  #expect(transport.phase == .idle)
}

@MainActor
@Test func nativeControlsKeepPositionAndSpeedAcrossPauseAndReplay() async throws {
  let url = try #require(Film.editions.first?.url)
  let transport = Transport()
  defer { transport.stop() }
  transport.start(url) {}
  try await waitForPlaybackState {
    transport.canPlay && transport.player.timeControlStatus == .playing
      && transport.timeline.seekRange != nil
  }
  let duration = try #require(transport.timeline.duration)
  transport.togglePlay()
  try await waitForPlaybackState { !transport.playing }
  transport.speed = 1.5
  transport.volume = 0.25
  transport.muted = true
  #expect(transport.player.rate == 0)
  #expect(transport.player.volume == 0.25 && transport.player.isMuted)
  transport.seek(to: duration - 1)
  try await waitForPlaybackState { abs(transport.timeline.elapsed - (duration - 1)) <= 0.4 }
  transport.togglePlay()
  try await waitForPlaybackState { transport.player.rate == 1.5 }
  try await waitForPlaybackState {
    !transport.playing && transport.timeline.elapsed >= duration - 0.1
  }
  transport.togglePlay()
  try await waitForPlaybackState { transport.playing && transport.timeline.elapsed < duration - 1 }
  #expect(transport.player.defaultRate == 1.5)
}

@MainActor
@Test func audioOnlyFileUsesTheSameTransport() async throws {
  let url = URL.temporaryDirectory.appending(path: UUID().uuidString + ".wav")
  defer { try? FileManager.default.removeItem(at: url) }
  let format = try #require(AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 1))
  do {
    let file = try AVAudioFile(forWriting: url, settings: format.settings)
    let samples = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 88_200))
    samples.frameLength = samples.frameCapacity
    samples.floatChannelData?[0].update(repeating: 0, count: Int(samples.frameLength))
    try file.write(from: samples)
  }
  let transport = Transport()
  defer { transport.stop() }
  var started = false
  transport.start(url) { started = true }
  try await waitForPlaybackState { transport.audioOnly && started }
  let item = try #require(transport.player.currentItem)
  let choices = await NativeTrackChoices.load(.audible, for: item)
  guard case .embedded(let tracks) = choices else {
    Issue.record("A WAV has a standalone soundtrack without a media selection group")
    return
  }
  #expect(tracks.count == 1)
  #expect(tracks.first?.enabled == true)
  #expect(transport.phase == .available)
  transport.stop()
  #expect(!transport.audioOnly)
}

@MainActor
@Test func playbackOfMissingFileCanBeClosedDuringRetry() async throws {
  let transport = Transport()
  let url = URL.temporaryDirectory.appending(path: UUID().uuidString + ".mp4")
  var started = false
  transport.start(url) { started = true }
  try await waitForPlaybackState { if case .failed = transport.phase { true } else { false } }
  transport.retry()
  transport.stop()
  await Task.yield()
  #expect(transport.player.currentItem == nil)
  #expect(transport.phase == .idle)
  #expect(!started)
}

@MainActor
@Test func playbackPositionFollowsDiscontinuousAndMovingLiveRanges() {
  let timeline = PlaybackTimeline()
  let ranges = [10.0...20, 30.0...40]
  timeline.updatePosition(15, in: ranges)
  #expect(timeline.seekRange == ranges.first)
  timeline.updatePosition(31, in: ranges)
  #expect(timeline.seekRange == ranges.last)
  timeline.updatePosition(31, in: [32...42])
  #expect(timeline.seekRange == 32...42)
  #expect(timeline.elapsed == 31)
  timeline.updatePosition(31, in: [])
  #expect(timeline.seekRange == nil)
}
