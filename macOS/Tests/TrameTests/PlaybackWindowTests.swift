import AVKit
import SwiftUI
import Testing
@preconcurrency import VLCKit

@testable import Trame

private let windowScreen = ConditionTrait.enabled("Requires a display for window placement and resizing") {
  await MainActor.run { !NSScreen.screens.isEmpty }
}

@MainActor
@Test(windowScreen) func playbackWindowResizesTheNativeVideo() async throws {
  try await checkPlaybackWindow(film: #require(Film.editions.first), display: AVPlayerView.self)
}

@MainActor
@Test(windowScreen) func playbackWindowResizesAfterAutomaticVLCFallback() async throws {
  // YUV4MPEG is readable by VLC and triggers the AVPlayer failure path offline.
  let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID()).y4m")
  defer { try? FileManager.default.removeItem(at: url) }
  try writeVLCFixture(to: url)
  let film = Film(url: url, title: "Test VLC", group: "", source: "Test")
  try await checkPlaybackWindow(film: film, display: VLCVideoView.self)
}

@MainActor
private func checkPlaybackWindow<Video: NSView>(film: Film, display: Video.Type) async throws {
  _ = NSApplication.shared
  var ready = false
  let playback = PlaybackWindow()
  playback.open(film) { ready = true }
  let window = try #require(playback.window)
  defer { playback.window?.close() }
  #expect(window.sheetParent == nil)
  #expect(window.isMovable && window.styleMask.contains([.titled, .resizable]))
  #expect(window.collectionBehavior.contains(.fullScreenPrimary))
  let content = try #require(window.contentView)
  let originalPosition = window.frame.origin
  let moved = CGPoint(x: originalPosition.x + 40, y: originalPosition.y - 30)
  window.setFrameOrigin(moved)
  func playerView(in view: NSView) -> Video? {
    if let video = view as? Video { return video }
    for child in view.subviews {
      if let video = playerView(in: child) { return video }
    }
    return nil
  }
  let clock = ContinuousClock()
  let deadline = clock.now + .seconds(8)
  var video: Video?
  repeat {
    try await Task.sleep(for: .milliseconds(20))
    video = playerView(in: content)
  } while (video == nil || !ready) && clock.now < deadline
  let surface = try #require(video)
  try #require(ready)
  #expect(surface.window === window)
  #expect(window.frame.origin == moved)
  #expect(window.contentMinSize.width <= 480 && window.contentMinSize.height <= 300)
  #expect(window.contentMaxSize.width >= 800 && window.contentMaxSize.height >= 480)
  var sizes: [CGSize] = []
  for size in [
    CGSize(width: 480, height: 300), CGSize(width: 800, height: 480),
    CGSize(width: 480, height: 300),
  ] {
    window.setContentSize(size)
    try await Task.sleep(for: .milliseconds(100))
    content.layoutSubtreeIfNeeded()
    sizes.append(surface.bounds.size)
  }
  #expect(sizes[1].width > sizes[0].width + 250)
  #expect(sizes[1].height > sizes[0].height + 120)
  #expect(sizes[2] == sizes[0])
  playback.open(film) { Issue.record("Selecting the playing title restarted playback") }
  #expect(playback.window === window && window.contentView === content)
  window.performClose(nil)
  #expect(playback.window == nil)
  #expect(surface.window == nil)
}

private func writeVLCFixture(to url: URL) throws {
  var media = Data("YUV4MPEG2 W32 H18 F10:1 Ip A1:1 C420jpeg\n".utf8)
  for _ in 0..<100 {
    media.append(contentsOf: "FRAME\n".utf8)
    media.append(Data(repeating: 128, count: 32 * 18 * 3 / 2))
  }
  try media.write(to: url)
}

@MainActor
@Test(.serialized, arguments: ["wav", "y4m"])
func playbackControlsPauseSeekAndResume(format: String) async throws {
  let url = URL.temporaryDirectory.appending(path: UUID().uuidString + "." + format)
  defer { try? FileManager.default.removeItem(at: url) }
  if format == "y4m" {
    try writeVLCFixture(to: url)
  } else {
    // PCM exercises AVPlayer on machines without a video decoder or a display.
    let format = try #require(AVAudioFormat(standardFormatWithSampleRate: 8_000, channels: 1))
    let samples = try #require(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 80_000))
    samples.frameLength = samples.frameCapacity
    samples.floatChannelData?[0].update(repeating: 0, count: Int(samples.frameLength))
    try AVAudioFile(forWriting: url, settings: format.settings).write(from: samples)
  }

  // Request SwiftUI’s in-process accessibility tree, as an assistive client would.
  NSApplication.shared.accessibilitySetValue(
    true, forAttribute: NSAccessibility.Attribute(rawValue: "AXEnhancedUserInterface"))
  let playback = PlaybackWindow()
  var ready = false
  let started = ContinuousClock.now
  playback.open(Film(url: url, title: "Test", group: "", source: "Test")) {
    if ProcessInfo.processInfo.environment["TRAME_TIMINGS"] != nil {
      print("ready \(format) \(started.duration(to: .now))")
    }
    ready = true
  }
  let window = try #require(playback.window)
  defer { window.close() }
  window.setContentSize(CGSize(width: 360, height: 260))
  let content = try #require(window.contentView)

  func controls() -> [String: NSObject] {
    var found: [String: NSObject] = [:]
    func visit(_ element: NSObject) {
      let node = element as AnyObject
      if let label = node.accessibilityLabel?(), !label.isEmpty { found[label] = element }
      // SwiftUI represents Menu with an AppKit menu-button cell and an attributed title.
      if element.responds(to: #selector(NSAccessibilityProtocol.accessibilityTitle)),
        let title = element.value(forKey: "accessibilityTitle") as? NSAttributedString
      { found[title.string] = element }
      for child in (node.accessibilityChildren?() ?? nil) as? [NSObject] ?? [] { visit(child) }
    }
    visit(content)
    return found
  }
  func enabledControl(_ name: String) -> AnyObject? {
    guard let element = controls()[name] else { return nil }
    let node = element as AnyObject
    return node.isAccessibilityEnabled?() == true ? node : nil
  }
  func waitUntil(sourceLocation: SourceLocation = #_sourceLocation, _ condition: () -> Bool) async throws {
    let deadline = ContinuousClock.now + .seconds(6)
    while ContinuousClock.now < deadline {
      if condition() { return }
      try await Task.sleep(for: .milliseconds(30))
    }
    try #require(condition(), sourceLocation: sourceLocation)
  }
  try await waitUntil { ready && enabledControl("Pause") != nil }
  func hasBackend(_ view: NSView) -> Bool {
    (format == "y4m" ? view is VLCVideoView : view is AVPlayerView)
      || view.subviews.contains(where: hasBackend)
  }
  #expect(hasBackend(content))
  let actions = controls()
  for name in ["Position de lecture", "Reculer de 10 secondes", "Avancer de 10 secondes",
               "Couper le son", "Volume", "Vitesse de lecture", "Audio et sous-titres", "Plein écran"] {
    let element = try #require(actions[name], "Missing control: \(name)")
    let frame = try #require((element as AnyObject).accessibilityFrame?())
    #expect(frame.width > 0 && frame.height > 0 && content.accessibilityFrame().contains(frame))
  }
  try await waitUntil { enabledControl("Pause")?.accessibilityPerformPress?() == true }
  try await waitUntil { enabledControl("Lecture") != nil && enabledControl("Position de lecture") != nil }

  let position = try #require(enabledControl("Position de lecture"))
  let seekStart = ContinuousClock.now
  position.setAccessibilityValue?(NSNumber(value: 6))
  func seconds() -> Double {
    (controls()["Position de lecture"]?.value(forKey: "accessibilityValue") as? NSNumber)?.doubleValue ?? -1
  }
  try await waitUntil { abs(seconds() - 6) < 0.3 }
  if ProcessInfo.processInfo.environment["TRAME_TIMINGS"] != nil {
    print("seek \(format) \(seekStart.duration(to: .now))")
  }
  let time = controls()["Position de lecture"]?.value(forKey: "accessibilityValueDescription") as? String
  #expect(time == PlayerControls<EmptyView>.clock(6))
  try await waitUntil { enabledControl("Lecture")?.accessibilityPerformPress?() == true }
  try await waitUntil { controls()["Pause"] != nil && seconds() > 6.3 }
}

@Test func displaySleepInhibitorTogglesAndDeduplicates() {
  var inhibitor: DisplaySleepInhibitor? = DisplaySleepInhibitor()
  #expect(inhibitor?.isActive == false)

  inhibitor?.setActive(false)
  #expect(inhibitor?.isActive == false)

  inhibitor?.setActive(true)
  #expect(inhibitor?.isActive == true)
  inhibitor?.setActive(true)
  #expect(inhibitor?.isActive == true)

  inhibitor?.setActive(false)
  #expect(inhibitor?.isActive == false)

  inhibitor?.setActive(true)
  #expect(inhibitor?.isActive == true)
  inhibitor = nil
}

@MainActor
@Test func compatibilityPlayerDisplaySleepPolicy() {
  #expect(CompatibilityPlayer.shouldPreventDisplaySleep(wantsPlayback: true, state: .playing))
  #expect(CompatibilityPlayer.shouldPreventDisplaySleep(wantsPlayback: true, state: .buffering))

  for state in [
    VLCMediaPlayerState.opening, .paused, .stopped, .ended, .error, .esAdded,
  ] {
    #expect(!CompatibilityPlayer.shouldPreventDisplaySleep(wantsPlayback: true, state: state))
  }

  for state in [
    VLCMediaPlayerState.opening, .buffering, .playing, .paused, .stopped, .ended, .error,
  ] {
    #expect(!CompatibilityPlayer.shouldPreventDisplaySleep(wantsPlayback: false, state: state))
  }
}

@MainActor
@Test(windowScreen) func previousChannelTogglesWithinLivePlayback() async throws {
  _ = NSApplication.shared
  let channels = Film.editions.map { Film(url: $0.url, title: $0.title, group: "", source: "Test", kind: .live) }
  try #require(channels.count >= 2)
  let playback = PlaybackWindow()
  var ready = false
  playback.open(channels[0], liveChannels: channels, liveChannelIndex: 0) { ready = true }
  let window = try #require(playback.window)
  defer { window.close() }
  let deadline = ContinuousClock.now + .seconds(5)
  while !ready && ContinuousClock.now < deadline { try await Task.sleep(for: .milliseconds(20)) }
  try #require(ready)
  func press(_ arrow: Int, code: UInt16, expected: Film) async throws {
    let key = String(try #require(UnicodeScalar(arrow)))
    let event = try #require(NSEvent.keyEvent(
      with: .keyDown, location: .zero, modifierFlags: [.option, .function, .numericPad],
      timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: window.windowNumber, context: nil,
      characters: key, charactersIgnoringModifiers: key, isARepeat: false, keyCode: code))
    try #require(window.performKeyEquivalent(with: event))
    try await Task.sleep(for: .milliseconds(150))
    #expect(window.title == expected.title, "key \(code) to \(expected.title)")
  }
  try await press(NSDownArrowFunctionKey, code: 125, expected: channels[1])
  try await press(NSLeftArrowFunctionKey, code: 123, expected: channels[0])
  try await press(NSLeftArrowFunctionKey, code: 123, expected: channels[1])
}
