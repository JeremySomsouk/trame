import AppKit
import SwiftUI
import TrameMedia
import TrameSources

struct MovieDetailSheet: View {
  let film: Film
  @ObservedObject var library: Library
  let loadPosters: Bool
  let play: (Film) -> Void
  let selectSimilar: (Film) -> Void
  let close: () -> Void

  @ViewState private var details: TitleDetails?
  @ViewState private var similar: [Film] = []
  @ViewState private var loadingDetails = false

  private var isEdition: Bool { film.artwork != nil }

  var body: some View {
    let wp = library.progress(for: film)
    let resuming = (wp?.resumePosition ?? 0) > 0
    let metaParts = [
      details?.yearLabel ?? film.yearLabel,
      details?.ratingLabel ?? film.ratingLabel,
      details?.duration,
    ].compactMap { $0 }.filter { !$0.isEmpty }
    let plotText = details?.plot ?? film.plot

    ScrollView {
      VStack(alignment: .leading, spacing: 20) {
        HStack(alignment: .top, spacing: 22) {
          Poster(
            film: film,
            loadPosters: loadPosters,
            maxPixelSize: 640,
            progress: resuming ? (wp?.fraction ?? 0) : 0
          )
          .frame(width: isEdition ? 220 : 168, height: isEdition ? 128 : 252)
          .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
          .overlay(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
              .strokeBorder(.white.opacity(0.14), lineWidth: 1)
          )

          VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top) {
              Text(film.title)
                .font(.system(size: 26, weight: .semibold, design: .serif))
                .lineLimit(3)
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
              Text(genres)
                .font(.callout)
                .foregroundStyle(.secondary)
                .lineLimit(2)
            } else if !film.group.isEmpty {
              Text(InterfaceLanguage.path(film.group))
                .font(.callout)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            }

            if let wp, resuming {
              let remainingSec = max(0, wp.duration - wp.position)
              let remMin = max(1, Int((remainingSec / 60).rounded()))
              Text(tr("Il reste {0} min", String(remMin)))
                .font(.caption.weight(.semibold))
                .foregroundStyle(coral)
            }

            Divider().padding(.vertical, 2)

            Text(tr("Résumé").uppercased(with: InterfaceLanguage.locale))
              .font(.caption.weight(.bold))
              .foregroundStyle(coral)
              .tracking(1.1)

            if let plotText, !plotText.isEmpty {
              Text(plotText)
                .font(.body)
                .foregroundStyle(.primary.opacity(0.92))
                .lineSpacing(3)
                .fixedSize(horizontal: false, vertical: true)
            } else if loadingDetails {
              Text(tr("Chargement du résumé…"))
                .font(.callout.italic())
                .foregroundStyle(.secondary)
            } else {
              Text(tr("Aucun résumé disponible."))
                .font(.callout.italic())
                .foregroundStyle(.secondary)
            }

            if let director = details?.director, !director.isEmpty {
              Text("\(tr("Réalisation")) : \(director)")
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(2)
            }
            if let cast = details?.cast, !cast.isEmpty {
              Text("\(tr("Avec")) : \(cast)")
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(2)
            }

            Spacer(minLength: 8)

            HStack(spacing: 10) {
              Button {
                close()
                play(film)
              } label: {
                Label(
                  tr(resuming ? "Reprendre" : "Regarder"),
                  systemImage: "play.fill"
                )
                .font(.headline)
                .foregroundStyle(.black)
                .padding(.horizontal, 18)
                .frame(height: 36)
                .background(coral, in: RoundedRectangle(cornerRadius: 8))
              }
              .buttonStyle(.plain)
              .keyboardShortcut(.defaultAction)

              if let trailer = details?.trailerURL {
                Button {
                  NSWorkspace.shared.open(trailer)
                } label: {
                  Label(tr("Bande-annonce"), systemImage: "play.rectangle")
                    .font(.callout.weight(.medium))
                    .foregroundStyle(coral)
                    .padding(.horizontal, 14)
                    .frame(height: 36)
                    .background(Color.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
                }
                .buttonStyle(.plain)
              }

              FavoriteButton(film: film, library: library)
            }
          }
          .frame(maxWidth: .infinity, alignment: .leading)
        }

        if !similar.isEmpty {
          Divider()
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
                    VStack(alignment: .leading, spacing: 6) {
                      Poster(film: candidate, loadPosters: loadPosters, maxPixelSize: 320)
                        .frame(width: 96, height: 140)
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                      Text(candidate.title)
                        .font(.caption.weight(.semibold))
                        .lineLimit(2)
                    }
                    .frame(width: 96, alignment: .leading)
                    .contentShape(Rectangle())
                  }
                  .buttonStyle(.plain)
                }
              }
            }
          }
        }
      }
      .padding(24)
    }
    .background(ink)
    .frame(minWidth: 640, idealWidth: 700, minHeight: 340, idealHeight: 460)
    .task(id: film.url) {
      let local = library.localDetails(for: film)
      details = local
      loadingDetails = !local.remoteLoaded && film.kind == .movies && film.artwork == nil
      async let fetchedDetails = library.details(for: film, allowNetwork: true)
      async let fetchedSimilar = library.similarFilms(to: film, limit: 8)
      let (d, s) = await (fetchedDetails, fetchedSimilar)
      guard !Task.isCancelled else { return }
      details = d
      similar = s
      loadingDetails = false
    }
  }
}
