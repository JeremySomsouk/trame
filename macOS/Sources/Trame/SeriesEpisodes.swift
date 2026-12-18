import TrameMedia
import SwiftUI
import TrameSources

struct SeriesEpisodes: View {
  @AppStorage("interfaceLanguage") private var language = "fr"
  let series: Film
  @ObservedObject var windowState: PlaybackWindowState
  var episodeResume: @MainActor (URL) -> Double = { _ in 0 }
  var episodeProgress: @MainActor (URL, Double, Double) -> Void = { _, _, _ in }
  let ready: @MainActor () -> Void
  let close: @MainActor () -> Void
  @ViewState private var episodes: [Episode]?
  @ViewState private var error: String?
  @ViewState private var attempt = 0
  @ViewState private var selected: Episode?

  private var nextAction: (@MainActor () -> Void)? {
    guard let selected, let episodes,
      let index = episodes.firstIndex(where: { $0.id == selected.id }),
      index + 1 < episodes.count
    else { return nil }
    let next = episodes[index + 1]
    return { self.selected = next }
  }

  var body: some View {
    if let selected {
      Cinema(
        film: Film(
          url: selected.url, title: selected.name, group: series.title, source: series.source),
        resumePosition: episodeResume(selected.url),
        onProgress: { position, duration in
          episodeProgress(selected.url, position, duration)
        },
        windowState: windowState, nextEpisode: nextAction, ready: ready, close: close
      )
      .id(selected.id)
    } else {
      VStack(alignment: .leading) {
        HStack {
          Text(series.title).font(.headline)
          Spacer()
          Button(tr("Fermer"), action: close).keyboardShortcut(.cancelAction)
        }
        if let error {
          Text(error)
          Button(tr("Réessayer")) { attempt += 1 }
        } else if let episodes {
          if episodes.isEmpty { Text(tr("Aucun épisode disponible.")) }
          List(episodes) { episode in
            Button {
              selected = episode
            } label: {
              Text(episode.season > 0 ? tr("Saison") + " \(episode.season) · \(episode.name)" : episode.name)
            }
          }
        } else {
          LoadingSignal(label: tr("Chargement des épisodes…"))
        }
      }.padding().frame(minWidth: 440, minHeight: 280)
    .environment(\.locale, Locale(identifier: language))
        .task(id: attempt) {
          error = nil
          do { episodes = try await CatalogLoader.episodes(at: series.url) } catch {
            if !Task.isCancelled {
              self.error =
                (error as? ImportError)?.localizedDescription
                ?? tr("Impossible de charger les épisodes.")
            }
          }
        }
    }
  }
}
