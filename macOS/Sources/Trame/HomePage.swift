import AppKit
import SwiftUI
import TrameMedia
import TrameSources

struct HomePage: View {
  @ObservedObject var library: Library
  let loadPosters: Bool
  let play: (Film) -> Void
  var showDetails: ((Film) -> Void)? = nil
  var explore: (String) -> Void = { _ in }
  @ViewState private var selection: HomeSelection?
  @ViewState private var heroDetails: TitleDetails?

  var body: some View {
    Group {
      if let selection {
        if let recent = selection.recent.first {
          feed(
            hero: recent, heading: tr("Dernière lecture"),
            selection: selection,
            recentRemainder: Array(selection.recent.dropFirst()),
            recommendations: selection.recommendations)
        } else if let first = selection.recommendations.first {
          feed(
            hero: first, heading: selection.demosOnly ? tr("Éditions Trame") : tr("À découvrir"),
            selection: selection,
            recentRemainder: [],
            recommendations: Array(selection.recommendations.dropFirst()))
        } else {
          ContentUnavailableView(
            tr("Aucun titre"), systemImage: "rectangle.stack",
            description: Text(tr("Ajoutez une source pour découvrir son catalogue.")))
        }
      } else {
        ProgressView().controlSize(.small).frame(maxWidth: .infinity, maxHeight: .infinity)
      }
    }
    .task(id: [library.catalogRevision, library.recentRevision, library.favoritesRevision, library.progressRevision]) {
      guard let result = try? await library.homeSelection(), !Task.isCancelled else { return }
      selection = result
    }
  }

  private func feed(
    hero film: Film,
    heading: String,
    selection: HomeSelection,
    recentRemainder: [Film],
    recommendations: [Film]
  ) -> some View {
    let heroMetaParts = [
      heroDetails?.yearLabel ?? film.yearLabel,
      heroDetails?.ratingLabel ?? film.ratingLabel,
      heroDetails?.duration,
      heroDetails?.genres,
    ].compactMap { $0 }.filter { !$0.isEmpty }
    let heroPlot = heroDetails?.plot ?? film.plot
    let trailerURL = heroDetails?.trailerURL

    return ScrollView {
      VStack(alignment: .leading, spacing: 24) {
        HStack(spacing: 24) {
          VStack(alignment: .leading, spacing: 10) {
            Text(heading).font(.headline).foregroundStyle(coral)
            Text(film.title).font(.system(size: 38, weight: .medium, design: .serif)).lineLimit(2)
            if !heroMetaParts.isEmpty {
              Text(heroMetaParts.joined(separator: " · "))
                .font(.callout.weight(.semibold))
                .foregroundStyle(coral.opacity(0.9))
                .lineLimit(1)
            } else {
              Text(detail(film)).font(.callout).foregroundStyle(.secondary).lineLimit(1)
            }
            if let heroPlot, !heroPlot.isEmpty {
              Text(heroPlot)
                .font(.body)
                .foregroundStyle(.primary.opacity(0.84))
                .lineLimit(3)
                .fixedSize(horizontal: false, vertical: true)
            }
            HStack(spacing: 10) {
              Button {
                play(film)
              } label: {
                let resuming = library.resumePosition(for: film) > 0
                Label(
                  film.opensEpisodes == true
                    ? tr("Voir les épisodes")
                    : tr(resuming ? "Reprendre" : "Regarder"),
                  systemImage: film.opensEpisodes == true ? "list.bullet" : "play.fill"
                )
                .font(.headline).foregroundStyle(.black)
                .padding(.horizontal, 16).frame(height: 34)
                .background(coral, in: RoundedRectangle(cornerRadius: 6))
              }.buttonStyle(.plain)
              if let showDetails, film.kind == .movies, film.opensEpisodes != true {
                Button {
                  showDetails(film)
                } label: {
                  Label(tr("Voir la fiche"), systemImage: "info.circle")
                    .font(.callout.weight(.medium))
                    .padding(.horizontal, 12).frame(height: 34)
                    .background(Color.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 6))
                }.buttonStyle(.plain)
              }
              if let trailerURL {
                Button {
                  NSWorkspace.shared.open(trailerURL)
                } label: {
                  Label(tr("Bande-annonce"), systemImage: "play.rectangle")
                    .font(.callout.weight(.medium))
                    .foregroundStyle(coral)
                    .padding(.horizontal, 12).frame(height: 34)
                    .background(Color.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 6))
                }.buttonStyle(.plain)
              }
              FavoriteButton(film: film, library: library)
            }.padding(.top, 4)
          }.frame(maxWidth: .infinity, alignment: .leading)
          Poster(
            film: film, loadPosters: loadPosters, maxPixelSize: 960,
            progress: (library.progress(for: film)?.resumePosition ?? 0) > 0
              ? (library.progress(for: film)?.fraction ?? 0) : 0)
            .aspectRatio(portrait(film) ? 2.0 / 3 : 16.0 / 9, contentMode: .fit)
            .clipShape(RoundedRectangle(cornerRadius: 6))
            .frame(maxWidth: 325, maxHeight: 204, alignment: .trailing)
        }
        .padding(24)
        .background(panel, in: RoundedRectangle(cornerRadius: 9))
        .task(id: film.url) {
          heroDetails = library.localDetails(for: film)
          let loaded = await library.details(for: film, allowNetwork: true)
          if !Task.isCancelled { heroDetails = loaded }
        }

        if !selection.continueWatching.isEmpty {
          shelf(tr("Reprendre la lecture"), films: selection.continueWatching)
        }

        if !selection.discover.isEmpty {
          VStack(alignment: .leading, spacing: 10) {
            Text(tr("Explorer")).font(.title3.weight(.semibold))
            ScrollView(.horizontal, showsIndicators: false) {
              HStack(spacing: 8) {
                ForEach(selection.discover, id: \.path) { chip in
                  Button {
                    explore(chip.path)
                  } label: {
                    Text(tr(chip.rawLabel) + (chip.count > 0 ? " · \(chip.count)" : ""))
                      .font(.callout.weight(.medium))
                      .foregroundStyle(.primary)
                      .padding(.horizontal, 14).frame(height: 34)
                      .background(panel, in: Capsule())
                  }.buttonStyle(.plain)
                }
              }
            }
          }
        }

        if !selection.recentMovies.isEmpty {
          shelf(tr("Films ajoutés récemment"), films: selection.recentMovies)
        }
        if !selection.recentSeries.isEmpty {
          shelf(tr("Séries ajoutées récemment"), films: selection.recentSeries)
        }
        if !selection.favorites.isEmpty {
          shelf(tr("Favoris"), films: selection.favorites)
        }
        if !recentRemainder.isEmpty {
          shelf(tr("Autres lectures récentes"), films: recentRemainder)
        }
        if !recommendations.isEmpty {
          shelf(selection.demosOnly ? tr("Les études de mouvement") : tr("Recommandations"), films: recommendations)
        }
      }.padding(32)
    }
  }

  private func shelf(_ heading: String, films: [Film]) -> some View {
    VStack(alignment: .leading, spacing: 12) {
      Text(heading).font(.title3.weight(.semibold))
      ScrollView(.horizontal, showsIndicators: false) {
        LazyHStack(alignment: .top, spacing: 14) {
          ForEach(films) { film in
            Button {
              play(film)
            } label: {
              VStack(alignment: .leading, spacing: 7) {
                Poster(
                  film: film, loadPosters: loadPosters, maxPixelSize: 480,
                  progress: (library.progress(for: film)?.resumePosition ?? 0) > 0
                    ? (library.progress(for: film)?.fraction ?? 0) : 0)
                  .frame(width: portrait(film) ? 116 : 208, height: 168)
                  .clipShape(RoundedRectangle(cornerRadius: 6))
                Text(film.title).font(.headline).lineLimit(2)
                Text(cardSubtitle(film)).font(.caption).foregroundStyle(.secondary).lineLimit(1)
              }
              .frame(width: portrait(film) ? 116 : 208, alignment: .leading)
              .contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel(
              film.opensEpisodes == true ? tr("Épisodes de {0}", film.title) : tr("Lire") + " " + film.title)
          }
        }.padding(.bottom, 5)
      }
    }
  }

  private func portrait(_ film: Film) -> Bool {
    film.artwork == nil && (film.kind == .movies || film.kind == .series)
  }

  private func cardSubtitle(_ film: Film) -> String {
    let badges = [film.yearLabel, film.ratingLabel].compactMap { $0 }
    if !badges.isEmpty { return badges.joined(separator: " · ") }
    return detail(film)
  }

  private func detail(_ film: Film) -> String {
    if film.artwork != nil { return tr("Film court · 10 s") }
    return film.group.isEmpty
      ? InterfaceLanguage.sourceName(film.source)
      : InterfaceLanguage.path(film.group) + " · " + InterfaceLanguage.sourceName(film.source)
  }
}
