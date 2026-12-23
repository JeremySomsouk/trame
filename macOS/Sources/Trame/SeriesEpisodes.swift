import AppKit
import SwiftUI
import TrameMedia
import TrameSources

struct SeriesEpisodes: View {
  @AppStorage("interfaceLanguage") private var language = "fr"
  @AppStorage("loadPosters") private var loadPosters = true
  let series: Film
  var library: Library? = nil
  @ObservedObject var windowState: PlaybackWindowState
  var episodeResume: @MainActor (URL) -> Double = { _ in 0 }
  var episodeProgress: @MainActor (URL, Double, Double) -> Void = { _, _, _ in }
  var selectSimilar: (@MainActor (Film) -> Void)? = nil
  let ready: @MainActor () -> Void
  let close: @MainActor () -> Void

  @ViewState private var episodes: [Episode]?
  @ViewState private var details: TitleDetails?
  @ViewState private var similar: [Film] = []
  @ViewState private var activeSeason: UInt?
  @ViewState private var error: String?
  @ViewState private var attempt = 0
  @ViewState private var selected: Episode?
  @ViewState private var markedRevision = 0

  private var seasonKeys: [UInt] {
    guard let episodes else { return [] }
    let unique = Set(episodes.map(\.season))
    return unique.sorted { a, b in
      if a == 0 { return false }
      if b == 0 { return true }
      return a < b
    }
  }

  private var visibleEpisodes: [(globalIndex: Int, episode: Episode)] {
    guard let episodes else { return [] }
    return episodes.enumerated().compactMap { idx, ep in
      if let activeSeason, seasonKeys.count > 1, ep.season != activeSeason { return nil }
      return (idx, ep)
    }
  }

  private var resumeInfo: (index: Int, progress: EpisodeWatchProgress)? {
    guard let library, let episodes else { return nil }
    return library.resumeEpisode(for: series, in: episodes)
  }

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
      let epNumber = Int(selected.number ?? UInt64((episodes?.firstIndex(where: { $0.id == selected.id }) ?? 0) + 1))
      let epResume: Double = {
        if let map = library?.episodeProgressMap(for: series),
          let prog = map[XtreamURL.redact(selected.url.absoluteString)],
          !prog.watched, prog.position >= 5
        {
          return prog.position
        }
        return episodeResume(selected.url)
      }()
      let trackPref = library?.seriesTrackPreference(for: series)
      Cinema(
        film: Film(
          url: selected.url, title: selected.name, group: series.title, source: series.source,
          kind: .series),
        resumePosition: epResume,
        onProgress: { position, duration in
          episodeProgress(selected.url, position, duration)
          library?.recordEpisodeProgress(
            series: series,
            episodeURL: selected.url,
            title: selected.name,
            season: Int(selected.season),
            number: epNumber,
            position: position,
            duration: duration)
        },
        windowState: windowState,
        nextEpisode: nextAction,
        library: library,
        preferredAudioOverride: trackPref?.audio,
        preferredSubtitleOverride: trackPref?.subtitle,
        onTrackPreferenceChanged: { audio, subtitle in
          library?.setSeriesTrackPreference(for: series, audio: audio, subtitle: subtitle)
        },
        ready: ready,
        close: close
      )
      .id(selected.id)
    } else {
      let _ = markedRevision
      let epProgressMap = library?.episodeProgressMap(for: series) ?? [:]
      let metaParts = [
        details?.yearLabel ?? series.yearLabel,
        details?.ratingLabel ?? series.ratingLabel,
        details?.duration,
      ].compactMap { $0 }.filter { !$0.isEmpty }
      let plotText = details?.plot ?? series.plot

      VStack(alignment: .leading, spacing: 0) {
        HStack(alignment: .top, spacing: 18) {
          Poster(film: series, loadPosters: loadPosters, maxPixelSize: 420)
            .frame(width: 96, height: 142)
            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            .overlay(
              RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(.white.opacity(0.12), lineWidth: 1)
            )

          VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .top) {
              Text(series.title)
                .font(.system(size: 22, weight: .semibold, design: .serif))
                .lineLimit(2)
              Spacer()
              Button(action: close) {
                Image(systemName: "xmark.circle.fill")
                  .font(.title2)
                  .foregroundStyle(.secondary)
              }
              .buttonStyle(.plain)
              .keyboardShortcut(.cancelAction)
              .accessibilityLabel(tr("Fermer"))
            }
            if !metaParts.isEmpty {
              Text(metaParts.joined(separator: " · "))
                .font(.callout.weight(.semibold))
                .foregroundStyle(coral)
            }
            if let genres = details?.genres, !genres.isEmpty {
              Text(genres).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            if let plotText, !plotText.isEmpty {
              Text(plotText)
                .font(.callout)
                .foregroundStyle(.primary.opacity(0.88))
                .lineLimit(3)
            }
            let credits = [
              details?.director.map { "\(tr("Réalisation")) : \($0)" },
              details?.cast.map { "\(tr("Avec")) : \($0)" },
            ].compactMap { $0 }.joined(separator: " · ")
            if !credits.isEmpty {
              Text(credits).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }

            HStack(spacing: 10) {
              if let resumeInfo, let episodes, episodes.indices.contains(resumeInfo.index) {
                Button {
                  selected = episodes[resumeInfo.index]
                } label: {
                  Label("\(tr("Reprendre")) \(resumeInfo.progress.resumeTag)", systemImage: "play.fill")
                    .font(.callout.weight(.semibold))
                    .foregroundStyle(.black)
                    .padding(.horizontal, 14)
                    .frame(height: 30)
                    .background(coral, in: RoundedRectangle(cornerRadius: 6))
                }
                .buttonStyle(.plain)
              }
              if let trailer = details?.trailerURL {
                Button {
                  NSWorkspace.shared.open(trailer)
                } label: {
                  Label(tr("Bande-annonce"), systemImage: "play.rectangle")
                    .font(.caption.weight(.medium))
                    .foregroundStyle(coral)
                    .padding(.horizontal, 12)
                    .frame(height: 30)
                    .background(Color.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 6))
                }
                .buttonStyle(.plain)
              }
              if let library {
                FavoriteButton(film: series, library: library)
              }
            }
            .padding(.top, 4)
          }
          .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(18)
        .background(panel)

        Divider()

        if let error {
          VStack(spacing: 12) {
            Text(error).foregroundStyle(.secondary)
            Button(tr("Réessayer")) { attempt += 1 }
          }
          .frame(maxWidth: .infinity, maxHeight: .infinity)
          .padding()
        } else if let episodes {
          if episodes.isEmpty {
            Text(tr("Aucun épisode disponible."))
              .foregroundStyle(.secondary)
              .frame(maxWidth: .infinity, maxHeight: .infinity)
          } else {
            if seasonKeys.count > 1 {
              ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                  ForEach(seasonKeys, id: \.self) { season in
                    let active = (activeSeason ?? seasonKeys.first) == season
                    Button {
                      activeSeason = season
                    } label: {
                      Text(season > 0 ? "\(tr("Saison")) \(season)" : tr("Épisodes"))
                        .font(.callout.weight(active ? .semibold : .medium))
                        .foregroundStyle(active ? coral : .secondary)
                        .padding(.horizontal, 14)
                        .frame(height: 30)
                        .background(
                          active ? coral.opacity(0.18) : Color.white.opacity(0.06),
                          in: Capsule())
                    }
                    .buttonStyle(.plain)
                  }
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 10)
              }
              Divider()
            }

            ScrollView {
              LazyVStack(spacing: 0) {
                ForEach(visibleEpisodes, id: \.episode.id) { entry in
                  let ep = entry.episode
                  let epKey = XtreamURL.redact(ep.url.absoluteString)
                  let prog = epProgressMap[epKey]
                  let watched = prog?.watched == true
                  Button {
                    selected = ep
                  } label: {
                    HStack(alignment: .top, spacing: 12) {
                      Text(watched ? "✓" : String(ep.number ?? UInt64(entry.globalIndex + 1)))
                        .font(.caption.weight(.bold))
                        .foregroundStyle(watched ? Color.green : coral)
                        .frame(width: 28, height: 28)
                        .background(
                          (watched ? Color.green : coral).opacity(0.15),
                          in: Circle())
                      VStack(alignment: .leading, spacing: 3) {
                        Text(ep.name)
                          .font(.headline)
                          .lineLimit(1)
                        let epMeta = [
                          ep.season > 0 ? "\(tr("Saison")) \(ep.season)" : nil,
                          ep.duration,
                          watched ? tr("Vu") : nil,
                        ].compactMap { $0 }.joined(separator: " · ")
                        if !epMeta.isEmpty {
                          Text(epMeta).font(.caption).foregroundStyle(.secondary)
                        }
                        if let plot = ep.plot, !plot.isEmpty {
                          Text(plot)
                            .font(.callout)
                            .foregroundStyle(.primary.opacity(0.8))
                            .lineLimit(2)
                        }
                        if let prog, !watched, prog.fraction > 0 {
                          GeometryReader { geo in
                            Capsule()
                              .fill(Color.white.opacity(0.16))
                              .overlay(alignment: .leading) {
                                Capsule()
                                  .fill(coral)
                                  .frame(width: geo.size.width * min(1, max(0.03, prog.fraction)))
                              }
                          }
                          .frame(width: 140, height: 3)
                          .padding(.top, 3)
                        }
                      }
                      Spacer()
                      Image(systemName: "play.fill")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .padding(.top, 6)
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 10)
                    .contentShape(Rectangle())
                  }
                  .buttonStyle(.plain)
                  .contextMenu {
                    if let library {
                      Button(tr(watched ? "Marquer comme non vu" : "Marquer comme vu")) {
                        library.mark([ep], series: series, watched: !watched)
                        markedRevision += 1
                      }
                      Button(tr("Saison vue")) {
                        library.mark(visibleEpisodes.map(\.episode), series: series, watched: true)
                        markedRevision += 1
                      }
                    }
                  }
                  Divider().padding(.leading, 58)
                }

                if !similar.isEmpty, let selectSimilar {
                  VStack(alignment: .leading, spacing: 10) {
                    Text(tr("Titres similaires").uppercased(with: InterfaceLanguage.locale))
                      .font(.caption.weight(.bold))
                      .foregroundStyle(coral)
                      .tracking(1.1)
                    ScrollView(.horizontal, showsIndicators: false) {
                      LazyHStack(alignment: .top, spacing: 12) {
                        ForEach(similar) { candidate in
                          Button {
                            selectSimilar(candidate)
                          } label: {
                            VStack(alignment: .leading, spacing: 5) {
                              Poster(film: candidate, loadPosters: loadPosters, maxPixelSize: 280)
                                .frame(width: 84, height: 124)
                                .clipShape(RoundedRectangle(cornerRadius: 6))
                              Text(candidate.title)
                                .font(.caption.weight(.semibold))
                                .lineLimit(2)
                            }
                            .frame(width: 84, alignment: .leading)
                          }
                          .buttonStyle(.plain)
                        }
                      }
                    }
                  }
                  .padding(18)
                }
              }
            }
          }
        } else {
          LoadingSignal(label: tr("Chargement des épisodes…"))
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
      }
      .background(ink)
      .frame(minWidth: 560, idealWidth: 680, minHeight: 400, idealHeight: 540)
      .environment(\.locale, Locale(identifier: language))
      .task(id: attempt) {
        error = nil
        if let local = library?.localDetails(for: series) {
          details = local
        }
        do {
          let bundle = try await CatalogLoader.seriesBundle(at: series.url)
          guard !Task.isCancelled else { return }
          episodes = bundle.episodes
          if let remote = bundle.details {
            details = TitleDetails.merge(primary: remote, fallback: details ?? TitleDetails())
            library?.cacheDetails(remote, for: series)
          }
          if activeSeason == nil {
            if let library, let resume = library.resumeEpisode(for: series, in: bundle.episodes),
              bundle.episodes.indices.contains(resume.index)
            {
              activeSeason = bundle.episodes[resume.index].season
            } else {
              activeSeason = seasonKeys.first
            }
          }
          if let library {
            let sims = await library.similarFilms(to: series, limit: 8)
            if !Task.isCancelled { similar = sims }
          }
        } catch {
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
