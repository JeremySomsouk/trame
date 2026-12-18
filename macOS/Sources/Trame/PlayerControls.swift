import SwiftUI
import TrameMedia

struct PlayerControls<Tracks: View>: View {
  @AppStorage("interfaceLanguage") private var language = "fr"
  let playing: Bool
  let canPlay: Bool
  let timeline: PlaybackTimeline
  let duration: Double?
  let seekRange: ClosedRange<Double>?
  @Binding var volume: Double
  @Binding var muted: Bool
  @Binding var speed: Double
  let togglePlay: () -> Void
  let seek: (Double) -> Void
  var isFullScreen: Bool = false
  var toggleFullScreen: () -> Void = { NSApp.keyWindow?.toggleFullScreen(nil) }
  @ViewBuilder let tracks: () -> Tracks

  var body: some View {
    VStack(spacing: 6) {
      PlaybackScrubber(
        timeline: timeline, duration: duration, seekRange: seekRange,
        seek: seek, bounded: bounded, clock: Self.clock)

      HStack(spacing: 10) {
        tool(tr("Reculer de 10 secondes"), "gobackward.10") { seek(bounded(timeline.elapsed - 10)) }
          .keyboardShortcut(.leftArrow, modifiers: []).disabled(seekRange == nil)
        tool(
          playing ? tr("Pause") : tr("Lecture"), playing ? "pause.fill" : "play.fill",
          action: togglePlay
        )
        .keyboardShortcut(.space, modifiers: []).disabled(!canPlay)
        tool(tr("Avancer de 10 secondes"), "goforward.10") { seek(bounded(timeline.elapsed + 10)) }
          .keyboardShortcut(.rightArrow, modifiers: []).disabled(seekRange == nil)
        Divider().frame(height: 16)
        tool(
          muted ? tr("Rétablir le son") : tr("Couper le son"),
          muted || volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill"
        ) { muted.toggle() }
        Slider(
          value: Binding(
            get: { muted ? 0 : volume },
            set: {
              volume = $0
              muted = false
            }), in: 0...1
        )
        .frame(minWidth: 34, maxWidth: 78).accessibilityLabel(tr("Volume"))
        Spacer(minLength: 0)
        Menu {
          ForEach([0.5, 0.75, 1, 1.25, 1.5, 2], id: \.self) { rate in
            Button {
              speed = rate
            } label: {
              if rate == speed {
                Label(Self.rateLabel(rate), systemImage: "checkmark")
              } else {
                Text(Self.rateLabel(rate))
              }
            }
          }
        } label: {
          Text(Self.rateLabel(speed)).font(.caption.monospacedDigit())
        }.menuStyle(.borderlessButton).fixedSize()
          .accessibilityLabel(tr("Vitesse de lecture")).help(tr("Vitesse de lecture"))
        tracks()
        tool(
          tr(isFullScreen ? "Quitter le plein écran" : "Plein écran"),
          isFullScreen ? "arrow.down.right.and.arrow.up.left" : "arrow.up.left.and.arrow.down.right",
          action: toggleFullScreen
        ).keyboardShortcut("f", modifiers: [])
      }.controlSize(.small)
    }
    .environment(\.locale, Locale(identifier: language))
    .padding(.horizontal, 12).padding(.vertical, 8).background(panel)
  }

  private func tool(_ title: String, _ symbol: String, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      Image(systemName: symbol).frame(minWidth: 18, minHeight: 20).contentShape(Rectangle())
    }.buttonStyle(.plain).accessibilityLabel(title).help(title)
  }

  private func bounded(_ seconds: Double) -> Double {
    guard let seekRange else { return 0 }
    return max(seekRange.lowerBound, min(seekRange.upperBound, seconds))
  }

  static func clock(_ seconds: Double) -> String {
    guard seconds.isFinite, seconds >= 0 else { return "–:––" }
    let time = Duration.seconds(seconds.rounded(.down))
    return time.formatted(.time(pattern: seconds >= 3600 ? .hourMinuteSecond : .minuteSecond))
  }

  private static func rateLabel(_ rate: Double) -> String {
    rate.formatted(.number.locale(InterfaceLanguage.locale)) + "×"
  }
}

private struct PlaybackScrubber: View {
  let timeline: PlaybackTimeline
  let duration: Double?
  let seekRange: ClosedRange<Double>?
  let seek: (Double) -> Void
  let bounded: (Double) -> Double
  let clock: (Double) -> String
  @ViewState private var preview: Double?
  @ViewState private var dragging = false

  var body: some View {
    HStack(spacing: 9) {
      Text(clock(preview ?? timeline.elapsed))
      Slider(
        value: Binding(
          get: { bounded(preview ?? timeline.elapsed) },
          set: { if dragging { preview = $0 } else { seek(bounded($0)) } }
        ), in: seekRange ?? 0...1,
        onEditingChanged: { editing in
          dragging = editing
          if !editing, let preview {
            if seekRange != nil { seek(bounded(preview)) }
            self.preview = nil
          }
        }
      ).disabled(seekRange == nil)
        .accessibilityLabel(tr("Position de lecture"))
        .accessibilityValue(clock(preview ?? timeline.elapsed))
      if let duration { Text(clock(duration)) }
    }.font(.caption.monospacedDigit()).foregroundStyle(.secondary)
  }
}
