import TrameMedia
import SwiftUI

struct HomePage: View {
  @ObservedObject var library: Library
  let loadPosters: Bool
  let play: (Film) -> Void
  var explore: (String) -> Void = { _ in }
  @ViewState private var selection: HomeSelection?

  var body: some View {
    Group {
      if let selection {
        if let recent = selection.recent.first {
          feed(
            hero: recent, heading: tr("Dernière lecture"), recent: selection.recent.dropFirst(),
            recommendations: selection.recommendations[...], demosOnly: selection.demosOnly,
            discover: selection.discover)
        } else if let first = selection.recommendations.first {
          feed(
            hero: first, heading: selection.demosOnly ? tr("Éditions Trame") : tr("À découvrir"),
            recent: [], recommendations: selection.recommendations.dropFirst(),
            demosOnly: selection.demosOnly, discover: selection.discover)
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
    hero film: Film, heading: String, recent: ArraySlice<Film>,
    recommendations: ArraySlice<Film>, demosOnly: Bool, discover: [QuickFilter]
  ) -> some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 24) {
        HStack(spacing: 24) {
          VStack(alignment: .leading, spacing: 12) {
            Text(heading).font(.headline).foregroundStyle(coral)
            Text(film.title).font(.system(size: 38, weight: .medium, design: .serif)).lineLimit(2)
            Text(detail(film)).font(.callout).foregroundStyle(.secondary).lineLimit(2)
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
        }.padding(24).background(panel, in: RoundedRectangle(cornerRadius: 9))

        if !discover.isEmpty {
          VStack(alignment: .leading, spacing: 10) {
            Text(tr("Explorer")).font(.title3.weight(.semibold))
            ScrollView(.horizontal, showsIndicators: false) {
              HStack(spacing: 8) {
                ForEach(discover, id: \.path) { chip in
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

        if !recent.isEmpty { shelf(tr("Autres lectures récentes"), films: recent) }
        if !recommendations.isEmpty {
          shelf(demosOnly ? tr("Les études de mouvement") : tr("Recommandations"), films: recommendations)
        }
      }.padding(32)
    }
  }

  private func shelf(_ heading: String, films: ArraySlice<Film>) -> some View {
    VStack(alignment: .leading, spacing: 12) {
      Text(heading).font(.title3.weight(.semibold))
      ScrollView(.horizontal) {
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
                  .frame(width: portrait(film) ? 108 : 208, height: 156)
                  .clipShape(RoundedRectangle(cornerRadius: 6))
                Text(film.title).font(.headline).lineLimit(2)
                Text(detail(film)).font(.caption).foregroundStyle(.secondary).lineLimit(1)
              }
              .frame(width: portrait(film) ? 108 : 208, alignment: .leading)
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

  private func detail(_ film: Film) -> String {
    if film.artwork != nil { return tr("Film court · 10 s") }
    return film.group.isEmpty ? InterfaceLanguage.sourceName(film.source) : InterfaceLanguage.path(film.group) + " · " + InterfaceLanguage.sourceName(film.source)
  }
}
