import AVFoundation
import SwiftUI

@MainActor
enum NativeTrackChoices {
  case group(AVMediaSelectionGroup)
  case embedded([EmbeddedTrack])

  struct EmbeddedTrack: Identifiable {
    let track: AVPlayerItemTrack
    let name: String
    var enabled: Bool
    var id: ObjectIdentifier { ObjectIdentifier(track) }
  }

  static func load(_ characteristic: AVMediaCharacteristic, for item: AVPlayerItem) async
    -> NativeTrackChoices
  {
    if let group = try? await item.asset.loadMediaSelectionGroup(for: characteristic),
      !group.options.isEmpty
    {
      return .group(group)
    }

    // A file can contain playable tracks without declaring an alternate-selection group.
    var embedded: [EmbeddedTrack] = []
    for track in item.tracks {
      guard !Task.isCancelled, let assetTrack = track.assetTrack else { continue }
      let type = assetTrack.mediaType
      if characteristic == .audible {
        guard type == .audio else { continue }
      } else if type == .text {
        guard (try? await assetTrack.load(.mediaCharacteristics))?.contains(.legible) == true
        else { continue }
      } else {
        guard type == .subtitle || type == .closedCaption else { continue }
      }
      guard (try? await assetTrack.load(.isPlayable)) == true else { continue }
      let labels = try? await assetTrack.load(.extendedLanguageTag, .languageCode)
      let language = labels?.0 ?? labels?.1
      var name = "Piste \(embedded.count + 1)"
      if let language, language != "und",
        let localized = Locale(identifier: "fr").localizedString(forIdentifier: language)
      {
        name += " · " + localized
      }
      embedded.append(EmbeddedTrack(track: track, name: name, enabled: track.isEnabled))
    }
    return .embedded(embedded)
  }

  mutating func selectEmbedded(_ id: ObjectIdentifier?) {
    guard case .embedded(var tracks) = self else { return }
    if let id, !tracks.contains(where: { $0.id == id }) { return }
    for index in tracks.indices {
      let track = tracks[index].track
      track.isEnabled = tracks[index].id == id
      tracks[index].enabled = track.isEnabled
    }
    self = .embedded(tracks)
  }
}

struct PlaybackTracks: View {
  let item: AVPlayerItem
  let canUseVLC: Bool
  let switchToVLC: @MainActor () -> Void
  @ViewState private var audio = NativeTrackChoices.embedded([])
  @ViewState private var subtitles = NativeTrackChoices.embedded([])
  @ViewState private var selection: AVMediaSelection?
  @ViewState private var revision = 0
  @ViewState private var loaded = false

  var body: some View {
    VStack(alignment: .leading, spacing: 12) {
      if loaded {
        trackPicker("Audio", choices: $audio, canDisable: false)
        Divider()
        trackPicker("Sous-titres", choices: $subtitles, canDisable: true)
      } else {
        LoadingSignal(label: "Recherche des pistes…")
      }
      if canUseVLC {
        Divider()
        Button("Chercher les pistes avec VLC", action: switchToVLC)
      }
    }
    .padding(16).frame(width: 290)
    .onReceive(item.publisher(for: \.tracks, options: [.new]).receive(on: RunLoop.main)) { _ in
      revision += 1
    }
    .onReceive(
      NotificationCenter.default.publisher(
        for: .AVAssetMediaSelectionGroupsDidChange, object: item.asset
      ).receive(on: RunLoop.main)
    ) { _ in revision += 1 }
    .task(id: revision) {
      // Load the observable key so the asset publishes later group changes.
      _ = try? await item.asset.load(.availableMediaCharacteristicsWithMediaSelectionOptions)
      let audioChoices = await NativeTrackChoices.load(.audible, for: item)
      let subtitleChoices = await NativeTrackChoices.load(.legible, for: item)
      guard !Task.isCancelled else { return }
      audio = audioChoices
      subtitles = subtitleChoices
      selection = item.currentMediaSelection
      loaded = true
    }
    .onReceive(
      NotificationCenter.default.publisher(
        for: AVPlayerItem.mediaSelectionDidChangeNotification, object: item
      ).receive(on: RunLoop.main)
    ) { _ in
      selection = item.currentMediaSelection
    }
  }

  @ViewBuilder
  private func trackPicker(
    _ title: String, choices: Binding<NativeTrackChoices>, canDisable: Bool
  ) -> some View {
    VStack(alignment: .leading, spacing: 5) {
      Text(title).font(.headline)
      switch choices.wrappedValue {
      case .group(let group):
        Picker(
          title,
          selection: Binding(
            get: { selection?.selectedMediaOption(in: group) },
            set: { option in
              item.select(option, in: group)
              selection = item.currentMediaSelection
            }
          )
        ) {
          if canDisable && group.allowsEmptySelection {
            Text("Désactivés").tag(nil as AVMediaSelectionOption?)
          }
          ForEach(Array(group.options.enumerated()), id: \.offset) { index, option in
            let name = option.displayName(with: Locale(identifier: "fr"))
            Text(name.isEmpty ? "Piste \(index + 1)" : name)
              .tag(option as AVMediaSelectionOption?)
          }
        }.labelsHidden().frame(maxWidth: .infinity)
      case .embedded(let tracks) where !tracks.isEmpty:
        let active = tracks.filter(\.enabled).map(\.name).joined(separator: ", ")
        Menu(active.isEmpty ? (canDisable ? "Désactivés" : "Choisir une piste") : active) {
          if canDisable {
            Button("Désactivés") { choices.wrappedValue.selectEmbedded(nil) }
          }
          ForEach(tracks) { track in
            Button {
              choices.wrappedValue.selectEmbedded(track.id)
            } label: {
              if track.enabled {
                Label(track.name, systemImage: "checkmark")
              } else {
                Text(track.name)
              }
            }
          }
        }.accessibilityLabel(title)
      case .embedded:
        Text(
          canDisable
            ? "Aucun sous-titre reconnu par le lecteur Apple."
            : "Aucune piste audio reconnue par le lecteur Apple."
        )
        .font(.callout).foregroundStyle(.secondary)
      }
    }
  }
}
