import TrameMedia
import SwiftUI

struct CategoryPicker: View {
  let collection: BrowserCollection
  let selected: String
  @Binding var parent: String
  @Binding var query: String
  var expanded = false
  let select: (String) -> Void
  @ViewState private var completedQuery = ""
  @ViewState private var results: [String] = []
  @FocusState private var searchFocused: Bool

  private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      if expanded && term.isEmpty {
        ScrollView(.horizontal) {
          HStack {
            Button(tr("Catégories")) { parent = "" }
            let parts = parent.components(separatedBy: " › ").filter { !$0.isEmpty }
            ForEach(parts.indices, id: \.self) { index in
              Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
              Button(tr(parts[index])) { parent = parts.prefix(index + 1).joined(separator: " › ") }
            }
          }.buttonStyle(.borderless)
        }
      }
      HStack {
        Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
        TextField(tr("Rechercher une catégorie…"), text: $query)
          .textFieldStyle(.plain).focused($searchFocused)
          .onSubmit {
            if !term.isEmpty, completedQuery == term, let first = results.first {
              open(first)
            }
          }
        if !query.isEmpty {
          Button {
            query = ""
            searchFocused = true
          } label: {
            Image(systemName: "xmark.circle.fill")
          }.buttonStyle(.borderless).accessibilityLabel(tr("Effacer la recherche"))
        }
      }.padding(8).background(panel, in: RoundedRectangle(cornerRadius: 6))
      if term.isEmpty {
        if !expanded && !parent.isEmpty {
          Button {
            parent = parent.components(separatedBy: " › ").dropLast().joined(separator: " › ")
          } label: {
            Label(InterfaceLanguage.path(parent), systemImage: "chevron.left").lineLimit(2)
          }.buttonStyle(.borderless).help(tr("Revenir à la catégorie parente"))
        }
        Button(parent.isEmpty ? tr("Toutes les catégories") : tr("Tous les titres de cette catégorie")) {
          select(parent)
        }.buttonStyle(.borderless)
      }
      Divider()
      if !term.isEmpty && completedQuery != term {
        ProgressView().controlSize(.small)
      } else if !term.isEmpty && results.isEmpty {
        Text(tr("Aucune catégorie trouvée")).foregroundStyle(.secondary)
      } else {
        ScrollView {
          LazyVGrid(columns: expanded ? [GridItem(.adaptive(minimum: 200), spacing: 12)]
            : [GridItem(.flexible())], spacing: expanded ? 10 : 0) {
            ForEach(term.isEmpty ? collection.children[parent] ?? [] : results, id: \.self) {
              path in
              let opensChildren = (expanded || term.isEmpty) && collection.children[path] != nil
              Button {
                open(path)
              } label: {
                HStack {
                  Text(term.isEmpty ? tr(path.components(separatedBy: " › ").last ?? path) : InterfaceLanguage.path(path))
                    .multilineTextAlignment(.leading)
                  Spacer()
                  if selected == path { Image(systemName: "checkmark").foregroundStyle(coral) }
                  if opensChildren {
                    Image(systemName: "chevron.right").foregroundStyle(.secondary)
                  }
                }.padding(.vertical, expanded ? 11 : 6).padding(.horizontal, expanded ? 10 : 0)
                  .frame(maxWidth: .infinity, minHeight: expanded ? 48 : nil)
                  .background(expanded ? panel : Color.clear, in: RoundedRectangle(cornerRadius: 6))
                  .contentShape(Rectangle())
              }.buttonStyle(.plain).accessibilityAddTraits(selected == path ? .isSelected : [])
            }
          }
        }.id(term.isEmpty ? parent : term)
      }
      Spacer(minLength: 0)
    }
    .padding(12)
    .frame(width: expanded ? nil : 360, height: expanded ? nil : 310)
    .frame(maxWidth: expanded ? .infinity : nil, maxHeight: expanded ? .infinity : nil)
    .onAppear { searchFocused = true }
    .task(id: term) {
      let input = term
      guard !input.isEmpty else { return }
      if let matches = try? await collection.matchingCategories(input), !Task.isCancelled {
        results = matches
        completedQuery = input
      }
    }
  }
  private func open(_ path: String) {
    if (expanded || term.isEmpty) && collection.children[path] != nil {
      parent = path
      query = ""
    } else {
      select(path)
    }
  }

}
