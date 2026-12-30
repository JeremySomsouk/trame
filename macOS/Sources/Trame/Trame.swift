import SwiftUI
import TrameMedia
import TrameSources

typealias ViewState<Value> = SwiftUI.State<Value>

@main
struct TrameApp: App {
  @StateObject private var library = Library()
  @StateObject private var playerWindow = PlaybackWindow()
  @StateObject private var updater = AppUpdater()

  var body: some Scene {
    Window("Trame", id: "library") {
      Studio(library: library, playerWindow: playerWindow, updater: updater).preferredColorScheme(.dark)
    }
    .defaultSize(width: 1160, height: 760)
    .windowStyle(.hiddenTitleBar)
  }
}

enum Page: String, CaseIterable {
  case home = "À l’affiche"
  case library = "Bibliothèque"
  case favorites = "Favoris"
  case recent = "Historique"
  var icon: String {
    switch self {
    case .home: "rectangle.on.rectangle.angled"
    case .library: "rectangle.stack"
    case .favorites: "heart"
    case .recent: "clock.arrow.circlepath"
    }
  }
}

private struct LibraryFilterOption: Identifiable, Equatable {
  let kind: MediaKind?
  let key: String
  let icon: String
  var id: String { key }
}

private let libraryFilterOptions: [LibraryFilterOption] = [
  LibraryFilterOption(kind: nil, key: "Tous", icon: "rectangle.stack"),
  LibraryFilterOption(kind: .live, key: "Direct", icon: "antenna.radiowaves.left.and.right"),
  LibraryFilterOption(kind: .movies, key: "Films", icon: "film"),
  LibraryFilterOption(kind: .series, key: "Séries", icon: "tv"),
]

private struct NavigationBar: View {
  let selected: Page
  let mediaKind: MediaKind?
  let select: (Page) -> Void
  let selectKind: (MediaKind?) -> Void
  let exitLibrary: () -> Void
  @Namespace private var indicator
  @Namespace private var categoryIndicator
  @Environment(\.accessibilityReduceMotion) private var reduceMotion

  var body: some View {
    let inLibrary = selected == .library
    HStack(spacing: 4) {
      if inLibrary {
        Button(action: exitLibrary) {
          Image(systemName: "chevron.left")
            .font(.system(size: 15, weight: .semibold))
            .foregroundStyle(coral)
            .frame(width: 38, height: 48)
            .background(
              RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(Color(red: 0.19, green: 0.16, blue: 0.15))
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .help(tr("Navigation principale"))
        .accessibilityLabel(tr("Navigation principale"))
        .transition(
          reduceMotion
            ? .identity
            : .move(edge: .leading).combined(with: .opacity))

        HStack(spacing: 0) {
          ForEach(Array(libraryFilterOptions.enumerated()), id: \.element.id) { index, option in
            let active = mediaKind == option.kind
            Button {
              if !active { selectKind(option.kind) }
            } label: {
              VStack(spacing: 4) {
                Image(systemName: option.icon)
                  .symbolVariant(active ? .fill : .none)
                  .font(.system(size: 17, weight: active ? .semibold : .regular))
                  .frame(height: 20)
                Text(tr(option.key)).font(.system(size: 12, weight: .medium))
              }
              .frame(maxWidth: .infinity).frame(height: 48)
              .foregroundStyle(active ? coral : Color.secondary)
              .background {
                if active {
                  RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Color(red: 0.26, green: 0.19, blue: 0.17))
                    .matchedGeometryEffect(id: "categorySelection", in: categoryIndicator)
                }
              }
              .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .keyboardShortcut(KeyEquivalent(Character(String(index + 1))), modifiers: .command)
            .help("\(tr(option.key)) (⌘\(index + 1))")
            .accessibilityAddTraits(active ? .isSelected : [])
          }
        }
        .transition(
          reduceMotion
            ? .identity
            : .asymmetric(
              insertion: .move(edge: .trailing).combined(with: .opacity),
              removal: .move(edge: .trailing).combined(with: .opacity)))
      } else {
        HStack(spacing: 0) {
          ForEach(Array(Page.allCases.enumerated()), id: \.element) { index, page in
            let active = selected == page
            Button {
              if !active { select(page) }
            } label: {
              VStack(spacing: 4) {
                Image(systemName: page.icon)
                  .symbolVariant(active ? .fill : .none)
                  .font(.system(size: 17, weight: active ? .semibold : .regular))
                  .frame(height: 20)
                Text(tr(page.rawValue)).font(.system(size: 12, weight: .medium))
              }
              .frame(maxWidth: .infinity).frame(height: 48)
              .foregroundStyle(active ? coral : Color.secondary)
              .background {
                if active {
                  RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Color(red: 0.26, green: 0.19, blue: 0.17))
                    .matchedGeometryEffect(id: "selection", in: indicator)
                }
              }
              .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .keyboardShortcut(KeyEquivalent(Character(String(index + 1))), modifiers: .command)
            .help("\(tr(page.rawValue)) (⌘\(index + 1))")
            .accessibilityAddTraits(active ? .isSelected : [])
          }
        }
        .transition(
          reduceMotion
            ? .identity
            : .asymmetric(
              insertion: .move(edge: .leading).combined(with: .opacity),
              removal: .move(edge: .leading).combined(with: .opacity)))
      }
    }
    .padding(4).frame(width: inLibrary ? 464 : 432)
    .background {
      RoundedRectangle(cornerRadius: 20, style: .continuous)
        .fill(Color(red: 0.14, green: 0.14, blue: 0.16))
        .strokeBorder(.white.opacity(0.13), lineWidth: 1)
        .shadow(color: .black.opacity(0.26), radius: 5, y: 2)
    }
    .animation(reduceMotion ? nil : .easeOut(duration: 0.22), value: inLibrary)
    .animation(reduceMotion ? nil : .easeOut(duration: 0.22), value: selected)
    .animation(reduceMotion ? nil : .easeOut(duration: 0.22), value: mediaKind)
    .accessibilityElement(children: .contain)
    .accessibilityLabel(tr("Navigation principale"))
  }
}

let ink = Color(red: 0.062, green: 0.067, blue: 0.076)
let panel = Color(red: 0.092, green: 0.098, blue: 0.11)
let coral = Color(red: 1, green: 0.59, blue: 0.48)

struct Studio: View {
  @AppStorage("loadPosters") private var loadPosters = true
  @AppStorage("interfaceLanguage") private var language = "fr"
  @AppStorage("preferredAudioLanguage") private var preferredAudio = ""
  @AppStorage("preferredSubtitleLanguage") private var preferredSubtitle = ""
  @AppStorage("sortOrder") private var sortOrderRaw = BrowserSortOrder.defaultOrder.rawValue
  @AppStorage("browserGridMode") private var browserGridMode = false
  @ObservedObject var library: Library
  @ObservedObject var playerWindow: PlaybackWindow
  @ObservedObject var updater: AppUpdater
  @ViewState private var page = Page.home
  @ViewState private var adding = false
  @ViewState private var guideChannels: [Film]?
  @ViewState private var selectedList: String?
  @ViewState private var results: [Film] = []
  @ViewState private var checkingSeries = false
  @ViewState private var failedSeries = 0

  private func discoverEpisodes() {
    selectedList = "#episodes"
    results = []
    failedSeries = 0
    checkingSeries = true
  }

  private func checkEpisodes() async {
    defer { checkingSeries = false }
    for film in library.listFilms("Watchlist") where film.opensEpisodes == true {
      if Task.isCancelled { return }
      let progress = library.episodeProgressMap(for: film)
      do {
        let episodes = try await CatalogLoader.episodes(at: film.url)
        guard !Task.isCancelled else { return }
        let last = episodes.lastIndex { progress[XtreamURL.redact($0.url.absoluteString)] != nil }
        if !episodes.isEmpty && (last ?? -1) < episodes.count - 1 { results.append(film) }
      } catch { failedSeries += 1 }
    }
  }

  private func editions(_ film: Film) {
    let films = library.all
    let revision = library.catalogRevision
    Task {
      let matches = await Task.detached {
        let key = film.editionTitle
        return films.filter { other in
          other.kind == .movies && (film.year == nil || other.year == nil || film.year == other.year)
            && other.editionTitle == key
        }
      }.value
      guard revision == library.catalogRevision else { return }
      results = matches
      selectedList = "#editions"
    }
  }
  @ViewState private var familyTask: FamilyAction?
  @ViewState private var familyText = ""

  private enum FamilyAction {
    case profile, collection(Film), lock(String), unlock(String), adult
    var pin: Bool {
      switch self {
      case .profile, .collection: false
      default: true
      }
    }
  }

  private func changeFamily(_ action: FamilyAction, text: String) {
    let name = text.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !name.isEmpty, !name.hasPrefix("#") else { return }
    if action.pin {
      guard (4...8).contains(name.count), name.allSatisfy({ $0.isASCII && $0.isNumber }) else {
        library.notice = tr("PIN incorrect")
        return
      }
      if library.hasPIN {
        guard Vault.loadSecret(forKey: "family") == name else {
          library.notice = tr("PIN incorrect")
          return
        }
      } else {
        guard Vault.saveSecret(name, forKey: "family") else {
          library.notice = tr("Échec de l’enregistrement.")
          return
        }
        UserDefaults.standard.set(true, forKey: "familyPIN")
      }
    }
    switch action {
    case .profile: switchViewer(name)
    case .collection(let film): library.changeList(name, film: film)
    case .lock(let group): library.setGroup(group, locked: true, hide: true)
    case .unlock(let group): library.setGroup(group, locked: true, hide: false)
    case .adult: library.toggleAdultFilter()
    }
  }

  private func switchViewer(_ name: String) {
    selectedList = nil
    search = ""
    group = ""
    page = .home
    library.switchViewer(name)
  }

  private var familyMenu: some View {
    Group {
      Menu(tr("Profils") + " · " + library.viewer) {
        ForEach(library.profiles, id: \.self) { name in
          Button(name) { switchViewer(name) }.disabled(name == library.viewer)
        }
        Button(tr("Nouveau profil")) { familyTask = .profile }
      }
      Menu(tr("Collections")) {
        Button(tr("Nouveaux épisodes")) { discoverEpisodes() }
        ForEach(library.lists, id: \.self) { name in
          Button(name == "Watchlist" ? tr("À voir") : name) { selectedList = name }
        }
      }
      Menu(tr("Contrôle parental")) {
        Button((library.adultFilter ? "✓ " : "") + tr("Masquer le contenu adulte")) { familyTask = .adult }
        ForEach(library.lockedGroups, id: \.self) { group in
          Button(tr("Déverrouiller") + " · " + group) { familyTask = .unlock(group) }
        }
      }
      if !library.hiddenCategories.isEmpty {
        Menu(tr("Catégories masquées")) {
          ForEach(library.hiddenCategories, id: \.self) { group in
            Button(group) { library.setGroup(group, locked: false, hide: false) }
          }
        }
      }
    }.disabled(!library.ready || library.syncing || library.importing || playerWindow.window != nil)
  }

  private var familyPrompt: String {
    if familyTask?.pin == true { return library.hasPIN ? "PIN" : tr("Créer un PIN (4–8 chiffres)") }
    if case .profile = familyTask { return tr("Nouveau profil") }
    return tr("Nouvelle collection")
  }

  @ViewState private var detailFilm: Film?
  @ViewState private var backupAction: BackupAction?
  @ViewState private var backupPassphrase = ""
  @ViewState private var backupURL: URL?
  @ViewState private var search = ""
  @ViewState private var group = ""
  @ViewState private var choosingCategory = false
  @ViewState private var exploringFilters = false
  @ViewState private var filterParent = ""
  @ViewState private var filterQuery = ""
  @ViewState private var mediaKind: MediaKind?
  @FocusState private var searchFocus: Bool
  @ViewState private var sourceToRemove: LibrarySourceInfo?
  @ViewState private var collection: BrowserCollection?
  @ViewState private var collectionKey: CollectionKey?
  @ViewState private var matches: [Film] = []
  @ViewState private var displayedKey: CollectionKey?

  private enum BackupAction {
    case export, `import`
  }

  private struct CollectionKey: Hashable {
    let page: Page
    let kind: MediaKind?
    let catalog: Int
    let selection: Int
  }

  private struct Query: Equatable {
    let key: CollectionKey
    let text: String
    let group: String
    let sort: BrowserSortOrder
  }

  private var sortOrder: BrowserSortOrder {
    BrowserSortOrder(rawValue: sortOrderRaw) ?? .defaultOrder
  }

  private var query: Query {
    Query(
      key: CollectionKey(
        page: page, kind: page == .library ? mediaKind : nil, catalog: library.catalogRevision,
        selection: page == .recent
          ? library.recentRevision : page == .favorites ? library.favoritesRevision : 0),
      text: search, group: group, sort: sortOrder)
  }

  var body: some View {
    VStack(alignment: .leading, spacing: 0) {
      HStack(spacing: 16) {
        brand
        Divider().frame(height: 28)
        Text(tr(page.rawValue)).font(.system(size: 27, weight: .semibold))
        Spacer()
        if page == .recent {
          Button(tr("Effacer tout l’historique"), role: .destructive) { library.clearHistory() }
            .disabled(library.recent.isEmpty)
        }
        if updater.downloading {
          HStack(spacing: 6) {
            ProgressView().controlSize(.small)
            Text(tr("Téléchargement…")).font(.caption).foregroundStyle(.secondary).lineLimit(1)
          }
        } else if let status = library.committing
          ? tr("Enregistrement…") : library.syncing ? tr("Actualisation…") : library.syncStatus
        {
          if let progress = library.syncProgress, library.syncing || library.committing {
            let clamped = min(1, max(0, progress))
            let pct = Int((clamped * 100).rounded())
            HStack(spacing: 8) {
              Text(status).font(.caption).foregroundStyle(.secondary).lineLimit(1)
              ProgressView(value: clamped)
                .progressViewStyle(.linear)
                .tint(coral)
                .frame(width: 72)
              Text(tr("{0} %", String(pct)))
                .font(.caption.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(coral)
            }
          } else {
            Text(status).font(.caption).foregroundStyle(.secondary).lineLimit(1)
          }
        }
        if library.hasRefreshableSources {
          syncControls
        }
        if library.ready {
          Button {
            let films = library.all
            let revision = library.catalogRevision
            Task {
              let channels = await Task.detached { films.filter { $0.kind == .live } }.value
              if library.catalogRevision == revision { guideChannels = channels }
            }
          } label: { Image(systemName: "calendar.badge.clock") }
            .help(tr("Guide TV")).accessibilityLabel(tr("Guide TV"))
            .sheet(isPresented: Binding(get: { guideChannels != nil }, set: { if !$0 { guideChannels = nil } })) {
              GuideView(channels: guideChannels ?? [], library: library, play: play)
            }
        }
        settingsMenu
          .alert(familyPrompt, isPresented: Binding(get: { familyTask != nil }, set: {
            if !$0 { familyTask = nil; familyText = "" }
          }), presenting: familyTask) { action in
            if action.pin { SecureField("PIN", text: $familyText) }
            else { TextField(familyPrompt, text: $familyText) }
            Button(tr("Annuler"), role: .cancel) {}
            Button(tr("Enregistrer")) { changeFamily(action, text: familyText) }
          }
          .sheet(isPresented: Binding(get: { selectedList != nil }, set: { if !$0 { selectedList = nil } })) {
            if let name = selectedList {
              let dynamic = name.hasPrefix("#")
              let films = dynamic ? results : library.listFilms(name)
              VStack {
                HStack {
                  Text(dynamic ? tr(name == "#episodes" ? "Nouveaux épisodes" : "Autres versions")
                    : (name == "Watchlist" ? tr("À voir") : name)).font(.headline)
                  if name == "#episodes" && checkingSeries { ProgressView().controlSize(.small) }
                  Spacer()
                  Button(tr("Fermer")) { selectedList = nil }
                }
                if name == "#episodes" && failedSeries > 0 { Text(tr("Connexion impossible") + " · \(failedSeries)") }
                if films.isEmpty && !checkingSeries { Text(tr("Aucun résultat")) }
                List(films, id: \.libraryKey) { film in
                  HStack {
                    Button(film.title) {
                      selectedList = nil
                      play(film, lineup: films.filter { $0.kind == .live })
                    }
                    Spacer()
                    if !dynamic {
                      Button(tr("Placer en tête")) { library.changeList(name, film: film, moveFirst: true) }
                      Button(tr("Retirer")) { library.changeList(name, film: film) }
                    } else { Text(film.source + " · " + film.group).font(.caption) }
                  }
                }.task { if name == "#episodes" { await checkEpisodes() } }
              }.padding().frame(width: 520, height: 420)
            }
          }
      }.padding(.horizontal, 32).frame(height: 84)
      Divider()
      if !library.ready || library.filtering {
        ProgressView(tr("Ouverture de la bibliothèque…")).frame(
          maxWidth: .infinity, maxHeight: .infinity)
      } else if page == .home {
        HomePage(
          library: library,
          loadPosters: loadPosters,
          play: open,
          showDetails: { detailFilm = $0 }
        ) { path in
          exploreFacet(path)
        }
      } else {
        browser
      }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    .safeAreaInset(edge: .bottom, spacing: 0) {
      NavigationBar(
        selected: page,
        mediaKind: mediaKind,
        select: navigate,
        selectKind: { kind in
          mediaKind = kind
          group = ""
          filterParent = ""
          filterQuery = ""
        },
        exitLibrary: { navigate(.home) }
      )
      .frame(maxWidth: .infinity).padding(.vertical, 10)
    }
    .id(language).environment(\.locale, Locale(identifier: language))
    .background(ink).tint(coral)
    .frame(minWidth: 760, minHeight: 540)
    .onChange(of: library.ready && loadPosters, initial: true) { _, enabled in
      if enabled { library.recoverPosterMetadata() }
    }
    .sheet(isPresented: $adding) {
      SourceSheet(library: library) {
        adding = false
        navigate(.library)
      }
    }
    .sheet(item: $detailFilm) { film in
      MovieDetailSheet(
        film: film,
        library: library,
        loadPosters: loadPosters,
        play: play,
        selectSimilar: { next in
          if next.kind == .movies && next.opensEpisodes != true {
            detailFilm = next
          } else {
            detailFilm = nil
            open(next)
          }
        },
        close: { detailFilm = nil }
      )
      .environment(\.locale, Locale(identifier: language))
      .tint(coral)
    }
    .alert(
      tr(backupAction == .export ? "Exporter une sauvegarde chiffrée…" : "Importer une sauvegarde chiffrée…"),
      isPresented: Binding(
        get: { backupAction != nil },
        set: {
          if !$0 {
            backupAction = nil
            backupPassphrase = ""
            backupURL = nil
          }
        })
    ) {
      SecureField(tr("Mot de passe de chiffrement"), text: $backupPassphrase)
      Button(tr("Annuler"), role: .cancel) {
        backupAction = nil
        backupPassphrase = ""
        backupURL = nil
      }
      Button(tr(backupAction == .export ? "Enregistrer" : "Importer")) {
        performBackup()
      }.disabled(backupPassphrase.isEmpty)
    }
    .alert(
      tr("Bibliothèque"),
      isPresented: Binding(
        get: { !adding && library.notice != nil }, set: { if !$0 { library.notice = nil } })
    ) {
      Button(tr("Fermer")) { library.notice = nil }
    } message: {
      Text(library.notice ?? "")
    }
    .confirmationDialog(
      tr("Retirer cette source ?"),
      isPresented: Binding(
        get: { sourceToRemove != nil }, set: { if !$0 { sourceToRemove = nil } }
      ), presenting: sourceToRemove
    ) { source in
      Button(tr("Retirer") + " " + InterfaceLanguage.sourceName(source.name), role: .destructive) { library.removeSource(source.id) }
      Button(tr("Annuler"), role: .cancel) {}
    } message: { _ in
      Text(tr("Les titres fournis uniquement par cette source seront retirés de la bibliothèque."))
    }
    .background {
      Button("") {
        if page != .library { navigate(.library) }
        searchFocus = true
      }.keyboardShortcut("f").hidden()
      Button("") {
        if library.ready && !library.importing && !library.syncing {
          library.notice = nil
          adding = true
        }
      }.keyboardShortcut("o").hidden()
    }
    .task {
      await updater.checkForUpdates(manual: false)
    }
    .alert(
      tr("Mise à jour disponible"),
      isPresented: Binding(
        get: { updater.availableRelease != nil },
        set: { if !$0 { updater.availableRelease = nil } }
      ),
      presenting: updater.availableRelease
    ) { release in
      Button(tr("Télécharger et installer")) {
        Task { await updater.downloadAndInstall(release) }
      }
      Button(tr("Plus tard"), role: .cancel) {
        updater.dismissRelease(release)
      }
    } message: { release in
      Text(
        tr("Une nouvelle version ({0}) est disponible.", release.version)
          + (release.notes.isEmpty ? "" : "\n\n" + String(release.notes.prefix(500))))
    }
    .alert(
      tr("Mises à jour"),
      isPresented: Binding(
        get: { updater.statusAlert != nil },
        set: { if !$0 { updater.statusAlert = nil } }
      )
    ) {
      Button(tr("Fermer")) { updater.statusAlert = nil }
    } message: {
      Text(updater.statusAlert ?? "")
    }
  }

  private func exploreFacet(_ path: String) {
    exploringFilters = false
    mediaKind = nil
    page = .library
    search = ""
    group = path
  }

  private var settingsMenu: some View {
    Menu {
      familyMenu
      Section(tr("Sources")) {
        Button {
          library.notice = nil
          adding = true
        } label: {
          Label(tr("Ajouter une source") + " (⌘O)", systemImage: "plus")
        }.disabled(!library.ready || library.importing || library.syncing)
        if library.hasRefreshableSources {
          Button {
            library.refreshSources()
          } label: {
            Label(tr("Tout actualiser") + " (⌘R)", systemImage: "arrow.clockwise")
          }.disabled(library.importing || library.syncing)
        }
        if !library.sources.isEmpty {
          Menu(tr("Mes sources")) {
            ForEach(library.sources) { source in
              Menu(InterfaceLanguage.sourceName(source.name)) {
                Button(tr("Tester la connexion")) {
                  Task {
                    library.notice = await SourceCheck.inspect(source.id)
                  }
                }
                Text(String(source.count) + " " + tr(source.count == 1 ? "titre" : "titres"))
                Text(tr("Dernière actualisation") + " · " +
                  (source.updatedAt?.formatted(date: .abbreviated, time: .shortened) ?? "—"))
              }
            }
          }
          Menu(tr("Retirer une source")) {
            ForEach(library.sources) { source in
              Button(InterfaceLanguage.sourceName(source.name) + " · " + String(source.count)) {
                sourceToRemove = source
              }
            }
          }.disabled(library.syncing || library.importing)
        }
      }
      Section(tr("Préférences")) {
        Toggle(tr("Charger les affiches"), isOn: $loadPosters)
        Picker(tr("Langue"), selection: $language) {
          ForEach(InterfaceLanguage.options, id: \.0) { tag, name in Text(name).tag(tag) }
        }
        Picker(tr("Langue audio par défaut"), selection: $preferredAudio) {
          Text(tr("Automatique")).tag("")
          ForEach(Self.trackLanguages, id: \.0) { code, label in Text(label).tag(code) }
        }
        Picker(tr("Sous-titres par défaut"), selection: $preferredSubtitle) {
          Text(tr("Automatique")).tag("")
          Text(tr("Désactivés")).tag("off")
          ForEach(Self.trackLanguages, id: \.0) { code, label in Text(label).tag(code) }
        }
      }
      Section(tr("Sauvegarde")) {
        Button(tr("Exporter une sauvegarde chiffrée…")) {
          beginExportBackup()
        }.disabled(!library.ready)
        Button(tr("Importer une sauvegarde chiffrée…")) {
          beginImportBackup()
        }.disabled(!library.ready || library.importing || library.syncing)
      }
      Section(tr("Mises à jour")) {
        Button {
          Task { await updater.checkForUpdates(manual: true) }
        } label: {
          Label(
            tr("Vérifier les mises à jour") + " (v\(updater.currentVersion))",
            systemImage: "arrow.down.circle"
          )
        }.disabled(updater.checking || updater.downloading)
      }
    } label: {
      Image(systemName: "gearshape").font(.system(size: 15))
    }
    .fixedSize()
    .help(tr("Paramètres"))
    .accessibilityLabel(tr("Paramètres"))
  }

  private static let trackLanguages: [(String, String)] = [
    ("fr", "Français"),
    ("en", "English"),
    ("es", "Español"),
    ("it", "Italiano"),
    ("de", "Deutsch"),
    ("nl", "Nederlands"),
  ]

  private func beginExportBackup() {
    let panel = NSSavePanel()
    panel.nameFieldStringValue = "trame-backup.tramebackup"
    panel.canCreateDirectories = true
    guard panel.runModal() == .OK, let url = panel.url else { return }
    backupURL = url
    backupPassphrase = ""
    backupAction = .export
  }

  private func beginImportBackup() {
    let panel = NSOpenPanel()
    panel.allowsMultipleSelection = false
    panel.canChooseDirectories = false
    guard panel.runModal() == .OK, let url = panel.url else { return }
    backupURL = url
    backupPassphrase = ""
    backupAction = .import
  }

  private func performBackup() {
    guard let url = backupURL, let action = backupAction else { return }
    let passphrase = backupPassphrase
    backupAction = nil
    backupPassphrase = ""
    backupURL = nil
    do {
      switch action {
      case .export:
        let prefs = BackupPreferences(
          language: language,
          preferredAudio: preferredAudio,
          preferredSubtitle: preferredSubtitle,
          sortOrder: sortOrder.rawValue,
          tvGridMode: browserGridMode)
        let data = try library.exportBackup(passphrase: passphrase, preferences: prefs)
        try data.write(to: url, options: .atomic)
        library.notice = tr("Sauvegarde exportée.")
      case .import:
        let data = try Data(contentsOf: url)
        try library.importBackup(data, passphrase: passphrase) { prefs in
          if let lang = prefs.language, InterfaceLanguage.options.contains(where: { $0.0 == lang }) {
            language = lang
          }
          if let audio = prefs.preferredAudio { preferredAudio = audio }
          if let sub = prefs.preferredSubtitle { preferredSubtitle = sub }
          if let sort = prefs.sortOrder, BrowserSortOrder(rawValue: sort) != nil {
            sortOrderRaw = sort
          }
          if let grid = prefs.tvGridMode { browserGridMode = grid }
        }
        library.notice = tr("Sauvegarde importée.")
      }
    } catch {
      library.notice = tr("Mot de passe incorrect ou fichier invalide.")
    }
  }

  private func open(_ film: Film) {
    if film.kind == .movies && film.opensEpisodes != true {
      detailFilm = film
    } else {
      play(film)
    }
  }

  private func play(_ film: Film) { play(film, lineup: []) }

  private func play(_ film: Film, lineup: [Film]) {
    let resume = library.resumePosition(for: film)
    let liveChannels = film.kind == .live
      ? (lineup.isEmpty ? library.liveChannels(around: film, limit: 120, favoritesOnly: page == .favorites) : lineup)
      : []
    let liveIndex = liveChannels.firstIndex(where: { $0.url == film.url })
    playerWindow.open(
      film, resumePosition: resume,
      onProgress: { [library] position, duration in
        library.recordProgress(film, position: position, duration: duration)
      },
      episodeResume: { [library] url in
        library.resumePosition(forURL: url)
      },
      episodeProgress: { [library] url, position, duration in
        library.recordProgress(url: url, position: position, duration: duration)
      },
      liveChannels: liveChannels,
      liveChannelIndex: liveIndex,
      library: library
    ) { [library] in
      library.played(film)
    }
  }

  private var activeRefreshKind: MediaKind? {
    page == .library ? mediaKind : nil
  }

  private var activeRefreshTooltip: String {
    guard let kind = activeRefreshKind,
      let opt = libraryFilterOptions.first(where: { $0.kind == kind })
    else { return tr("Tout actualiser") }
    return "\(tr("Actualiser")) · \(tr(opt.key))"
  }

  private var syncControls: some View {
    HStack(spacing: 3) {
      if library.syncing {
        ProgressView().controlSize(.small).accessibilityLabel(tr("Actualisation en cours"))
        Button {
          library.cancelRefresh()
        } label: {
          Image(systemName: "xmark")
        }.disabled(library.committing).help(tr("Annuler l’actualisation")).accessibilityLabel(
          tr("Annuler l’actualisation"))
      } else {
        let targets = library.sources(for: activeRefreshKind)
        Button {
          library.refreshSources(for: activeRefreshKind)
        } label: {
          Image(systemName: "arrow.clockwise")
        }.keyboardShortcut("r").help(activeRefreshTooltip + " (⌘R)").accessibilityLabel(
          activeRefreshTooltip
        )
        .disabled(library.importing || targets.isEmpty)
      }
    }
  }

  private func navigate(_ destination: Page) {
    if destination == .home {
      collection = nil
      collectionKey = nil
      displayedKey = nil
      matches = []
    }
    exploringFilters = false
    page = destination
    group = ""
    search = ""
  }

  private static let mark = Bundle.cinemaResources.url(forResource: "Marque", withExtension: "png")
    .flatMap(NSImage.init(contentsOf:))

  private var brand: some View {
    HStack(spacing: 9) {
      if let mark = Self.mark {
        Image(nsImage: mark).resizable().frame(width: 32, height: 32)
          .clipShape(RoundedRectangle(cornerRadius: 6)).accessibilityHidden(true)
      }
      Text("Trame").font(.system(size: 19, weight: .bold))
    }.accessibilityElement(children: .combine)
  }

  private func updateBrowser(_ input: Query) async {
    do {
      let snapshot: BrowserCollection
      if collectionKey == input.key, let collection {
        snapshot = collection
      } else {
        let films: [Film]
        switch input.key.page {
        case .favorites: films = try await library.favoriteFilms()
        case .recent: films = library.recent
        case .home, .library: films = library.all
        }
        snapshot = try await BrowserCollection.build(films: films, kind: input.key.kind)
        try Task.checkCancellation()
        guard query == input else { return }
        collection = snapshot
        collectionKey = input.key
      }
      if !input.group.isEmpty && snapshot.children[input.group] == nil
        && !snapshot.groups.contains(input.group)
      {
        group = ""
        return
      }
      let result = try await snapshot.matches(
        text: input.text, group: input.group, sort: input.sort,
        groupEditions: input.key.page == .library && input.key.kind == .movies)
      try Task.checkCancellation()
      guard query == input else { return }
      matches = result
      displayedKey = input.key
    } catch {
      // A new query or navigation cancelled the work.
    }
  }

  private func startFilterBrowser(_ collection: BrowserCollection) {
    filterQuery = ""
    filterParent = collection.children[group] != nil ? group
      : group.components(separatedBy: " › ").dropLast().joined(separator: " › ")
  }

  private var browser: some View {
    let input = query
    return VStack(alignment: .leading, spacing: 14) {
      if exploringFilters, let collection, collectionKey == input.key {
        HStack {
          Text(tr("Explorer les filtres")).font(.title2.bold())
          Spacer()
          Button(tr("Revenir aux titres")) { exploringFilters = false }.keyboardShortcut(.cancelAction)
        }
        CategoryPicker(collection: collection, selected: group, parent: $filterParent, query: $filterQuery, expanded: true) { path in
          group = path
          exploringFilters = false
        }.id(input.key)
      } else {
        HStack {
          Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
          TextField(tr("Rechercher un titre, genre, acteur, 4K…"), text: $search).textFieldStyle(.plain).focused(
            $searchFocus)
          if !search.isEmpty {
            Button {
              search = ""
              searchFocus = true
            } label: {
              Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
            }.buttonStyle(.plain).accessibilityLabel(tr("Effacer la recherche")).help(
              tr("Effacer la recherche"))
          }
          if collectionKey == input.key, let collection, !collection.children.isEmpty {
            Button {
              startFilterBrowser(collection)
              choosingCategory.toggle()
            } label: {
              Label(group.isEmpty ? tr("Catégories") : InterfaceLanguage.path(group), systemImage: "folder").lineLimit(1)
                .frame(maxWidth: 220, alignment: .leading).fixedSize(
                  horizontal: true, vertical: false)
            }
            .help(group.isEmpty ? tr("Choisir une catégorie ou une sous-catégorie") : group)
            .popover(isPresented: $choosingCategory) {
              VStack(alignment: .leading, spacing: 0) {
                Button {
                  choosingCategory = false
                  exploringFilters = true
                } label: {
                  Label(tr("Explorer dans toute la fenêtre"), systemImage: "arrow.up.left.and.arrow.down.right")
                }.buttonStyle(.borderless).padding(12)
                Divider()
                CategoryPicker(collection: collection, selected: group, parent: $filterParent, query: $filterQuery) { path in
                  group = path
                  choosingCategory = false
                }
              }.id(input.key)
            }
            Button {
              startFilterBrowser(collection)
              exploringFilters = true
            } label: {
              Label(tr("Explorer les filtres"), systemImage: "arrow.up.left.and.arrow.down.right")
            }.help(tr("Parcourir les catégories dans toute la fenêtre"))
          }
        }.padding(12).background(panel, in: RoundedRectangle(cornerRadius: 6))
        if page == .library, collectionKey == input.key, let collection {
          let chips = collection.quickFilters(currentGroup: group, limit: 12)
          if !chips.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
              HStack(spacing: 8) {
                ForEach(chips, id: \.path) { chip in
                  let isLeafActive = chip.active && chip.path == group
                  let caption: String = {
                    if isLeafActive { return "✕ " + tr(chip.rawLabel) }
                    if chip.active { return tr(chip.rawLabel) + " ›" }
                    if chip.count > 0 { return tr(chip.rawLabel) + " · \(chip.count)" }
                    return tr(chip.rawLabel)
                  }()
                  Button {
                    group = chip.active ? (chip.clearsTo ?? "") : chip.path
                  } label: {
                    Text(caption)
                      .font(.system(size: 12.5, weight: chip.active ? .semibold : .medium))
                      .foregroundStyle(chip.active ? coral : .primary)
                      .padding(.horizontal, 12).frame(height: 30)
                      .background(
                        chip.active ? Color(red: 0.23, green: 0.16, blue: 0.15) : panel,
                        in: Capsule())
                  }
                  .buttonStyle(.plain)
                  .help(isLeafActive ? tr("Effacer le filtre") : InterfaceLanguage.path(chip.path))
                }
              }
            }
          }
        }
        if displayedKey != input.key {
          ProgressView().controlSize(.small).frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if matches.isEmpty {
          ContentUnavailableView {
            Label(
              search.isEmpty && group.isEmpty && input.key.kind == nil
                ? tr(page.rawValue) : tr("Aucun résultat"),
              systemImage: page.icon)
          } description: {
            Text(
              !search.isEmpty || !group.isEmpty
                ? tr("Essayez un autre titre ou groupe.")
                : page == .favorites
                  ? tr("Utilisez le cœur d’un film ou d’une chaîne pour le retrouver ici.")
                  : page == .library
                    ? tr("Ajoutez une source ou choisissez un autre type de contenu.")
                    : tr("Vos dernières lectures apparaîtront ici."))
          }.frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
          HStack(spacing: 12) {
            Text(matches.count.formatted(.number.locale(InterfaceLanguage.locale)) + " " + tr(matches.count == 1 ? "titre" : "titres"))
              .font(.caption).monospacedDigit().foregroundStyle(.secondary)
            Spacer()
            Menu {
              ForEach(BrowserSortOrder.allCases) { option in
                Button {
                  sortOrderRaw = option.rawValue
                } label: {
                  if sortOrder == option {
                    Label(tr(option.labelKey), systemImage: "checkmark")
                  } else {
                    Text(tr(option.labelKey))
                  }
                }
              }
            } label: {
              Label(tr(sortOrder.labelKey), systemImage: "arrow.up.arrow.down")
                .font(.caption)
            }
            .fixedSize()
            .help(tr("Trier par"))
            Picker("", selection: $browserGridMode) {
              Image(systemName: "list.bullet").tag(false).help(tr("Liste"))
              Image(systemName: "square.grid.2x2").tag(true).help(tr("Grille"))
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .frame(width: 64)
            Toggle(tr("Affiches"), isOn: $loadPosters).toggleStyle(.switch).controlSize(.mini)
              .font(.caption).foregroundStyle(.secondary)
          }
          ScrollView {
            if browserGridMode {
              LazyVGrid(
                columns: [GridItem(.adaptive(minimum: 144, maximum: 184), spacing: 16)],
                spacing: 18
              ) {
                ForEach(matches) { film in
                  gridCard(film)
                }
              }
              .padding(.bottom, 16)
            } else {
              LazyVStack(spacing: 0) {
                ForEach(matches) { film in
                  row(film).overlay(alignment: .bottom) { Divider() }
                }
              }
            }
          }
        }
      }
    }.padding(24).task(id: input) { await updateBrowser(input) }
  }

  private func gridCard(_ film: Film) -> some View {
    let isPortrait = film.artwork == nil && (film.kind == .movies || film.kind == .series)
    let wp = library.progress(for: film)
    let meta = [film.yearLabel, film.ratingLabel].compactMap { $0 }.joined(separator: " · ")
    return Button {
      open(film)
    } label: {
      VStack(alignment: .leading, spacing: 6) {
        Poster(
          film: film, loadPosters: loadPosters, maxPixelSize: 420,
          progress: (wp?.resumePosition ?? 0) > 0 ? (wp?.fraction ?? 0) : 0
        )
        .aspectRatio(isPortrait ? 2.0 / 3 : 16.0 / 9, contentMode: .fill)
        .frame(maxWidth: .infinity)
        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay(
          RoundedRectangle(cornerRadius: 8, style: .continuous)
            .strokeBorder(.white.opacity(0.12), lineWidth: 1)
        )
        HStack(alignment: .firstTextBaseline, spacing: 4) {
          Text(film.title)
            .font(.callout.weight(.semibold))
            .lineLimit(1)
          Spacer(minLength: 0)
          if library.favorite(film) {
            Image(systemName: "heart.fill")
              .font(.system(size: 10))
              .foregroundStyle(coral)
          }
        }
        Text(
          meta.isEmpty
            ? (film.group.isEmpty ? InterfaceLanguage.sourceName(film.source) : InterfaceLanguage.path(film.group))
            : meta
        )
        .font(.caption)
        .foregroundStyle(meta.isEmpty ? Color.secondary : coral.opacity(0.9))
        .lineLimit(1)
      }
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .contextMenu { filmContextMenu(film) }
  }

  @ViewBuilder
  private func filmContextMenu(_ film: Film) -> some View {
    Button(film.opensEpisodes == true ? tr("Voir les épisodes") : tr("Regarder")) {
      play(film)
    }
    if film.kind == .movies && film.opensEpisodes != true {
      Button(tr("Voir la fiche")) { detailFilm = film }
      Button(tr("Autres versions")) { editions(film) }
    }
    Button(library.favorite(film) ? tr("Retirer des favoris") : tr("Ajouter aux favoris")) {
      library.toggle(film)
    }
    if library.favorite(film) {
      Button(tr("Placer en tête") + " · " + tr("Favoris")) { library.pin(film) }
    }
    Menu(tr("Collections")) {
      ForEach(library.lists, id: \.self) { name in
        Button((library.listed(film, in: name) ? "✓ " : "") + (name == "Watchlist" ? tr("À voir") : name)) {
          library.changeList(name, film: film)
        }
      }
      Button(tr("Nouvelle collection")) { familyTask = .collection(film) }
    }
    if !film.group.isEmpty && playerWindow.window == nil {
      Button(tr("Masquer la catégorie")) { library.setGroup(film.group, locked: false, hide: true) }
      Button(tr("Verrouiller la catégorie")) { familyTask = .lock(film.group) }
        .disabled(playerWindow.window != nil)
    }
    let facets = ([film.group].filter { !$0.isEmpty } + (film.facets ?? [])).reduce(into: [String]()) { acc, item in
      if !acc.contains(item) { acc.append(item) }
    }
    if !facets.isEmpty {
      Section(tr("Explorer")) {
        ForEach(facets.prefix(12), id: \.self) { path in
          Button(InterfaceLanguage.path(path)) {
            if page == .library {
              group = path
            } else {
              exploreFacet(path)
            }
          }
        }
      }
    }
    if film.artwork == nil {
      Button(tr("Retirer de la bibliothèque"), role: .destructive) {
        library.remove(film)
      }
    }
  }

  private func row(_ film: Film) -> some View {
    let meta = [film.yearLabel, film.ratingLabel].compactMap { $0 }.joined(separator: " · ")
    let groupLine = film.group.isEmpty
      ? InterfaceLanguage.sourceName(film.source)
      : InterfaceLanguage.path(film.group) + " · " + InterfaceLanguage.sourceName(film.source)
    return HStack {
      Button {
        open(film)
      } label: {
        HStack(spacing: 14) {
          let wp = library.progress(for: film)
          Poster(
            film: film, loadPosters: loadPosters,
            progress: (wp?.resumePosition ?? 0) > 0 ? (wp?.fraction ?? 0) : 0)
            .frame(width: 64, height: 36).clipShape(RoundedRectangle(cornerRadius: 4))
          VStack(alignment: .leading, spacing: 3) {
            Text(film.title).font(.headline).lineLimit(1)
            Text(meta.isEmpty ? groupLine : meta + " · " + groupLine)
              .font(.caption)
              .foregroundStyle(.secondary)
              .lineLimit(1)
            if film.kind == .live {
              LiveRowEpg(film: film, library: library)
            }
          }
          Spacer()
          Image(systemName: film.kind == .movies && film.opensEpisodes != true ? "info.circle" : "play.fill")
            .font(.caption).foregroundStyle(.secondary)
        }.contentShape(Rectangle())
      }.buttonStyle(.plain).accessibilityLabel(tr("Lire") + " " + film.title)
      FavoriteButton(film: film, library: library)
    }.padding(.vertical, 7).contextMenu { filmContextMenu(film) }
  }

}

struct LiveRowEpg: View {
  let film: Film
  @ObservedObject var library: Library
  @ViewState private var epg: EpgNowNext?

  var body: some View {
    Group {
      if let now = epg?.now {
        Text(
          tr("En ce moment") + " : " + now.title
            + (epg?.next.map { " · " + tr("À suivre") + " : " + $0.title } ?? "")
        )
        .font(.caption2)
        .foregroundStyle(coral.opacity(0.88))
        .lineLimit(1)
      }
    }
    .task(id: film.url) {
      let loaded = await library.shortEpg(for: film)
      if !Task.isCancelled { epg = loaded }
    }
  }
}

struct FavoriteButton: View {
  let film: Film
  @ObservedObject var library: Library

  var body: some View {
    let selected = library.favorite(film)
    return Button {
      library.toggle(film)
    } label: {
      Image(systemName: selected ? "heart.fill" : "heart").frame(width: 27, height: 26)
    }.buttonStyle(.borderless).foregroundStyle(selected ? coral : .secondary).help(
      selected ? tr("Retirer des favoris") : tr("Ajouter aux favoris")
    )
    .accessibilityLabel(tr(selected ? "Retirer {0} des favoris" : "Ajouter {0} aux favoris", film.title))
  }
}

struct Poster: View {
  let film: Film
  let loadPosters: Bool
  var maxPixelSize = 192
  var progress: Double = 0

  private static let artwork = Dictionary(
    uniqueKeysWithValues: Film.editions.compactMap { film -> (String, NSImage)? in
      guard let key = film.artwork,
        let url = Bundle.cinemaResources.url(forResource: key, withExtension: "jpg"),
        let image = NSImage(contentsOf: url)
      else { return nil }
      return (key, image)
    })
  var body: some View {
    LinearGradient(colors: [panel, ink], startPoint: .topLeading, endPoint: .bottomTrailing).overlay
    {
      if let key = film.artwork, let image = Self.artwork[key] {
        Image(nsImage: image).resizable().scaledToFill()
      } else {
        Image(systemName: film.symbol).font(maxPixelSize > 192 ? .largeTitle : .body)
          .foregroundStyle(coral)
        if loadPosters, let url = film.posterURL {
          RemotePoster(
            url: url, maxPixelSize: maxPixelSize, contentMode: film.kind == .live ? .fit : .fill
          )
          .id(url)
        }
      }
    }
    .overlay(alignment: .bottomLeading) {
      if progress > 0 && progress < 1 {
        GeometryReader { geo in
          Rectangle()
            .fill(coral)
            .frame(width: geo.size.width * min(1, max(0, progress)), height: 3)
        }
        .frame(height: 3)
        .background(.black.opacity(0.45))
      }
    }
    .clipped().accessibilityHidden(true)
  }
}
