[![Trame media player for macOS and Android](docs/images/trame-banner.png)](Artwork/AppLogo.png)

# Trame

Built around a streaming Rust catalog engine and native macOS and Android apps, Trame turns sprawling, messy M3U and Xtream feeds into a fast, structured, private cinema library with automatic native-to-libVLC fallback.

Trame is an open-source IPTV and media player for macOS and Android. Open a local video, stream an HLS (.m3u8) URL, import an M3U playlist or connect an Xtream Codes account to browse live TV, video on demand (VOD) and series. Bring your own media or try the three bundled short films.

Browse live channels, movies and episodes by provider category, save favorites, resume playback from where you left off, jump directly to the next episode, and set default audio or subtitle languages (plus per-track delay and external `.srt`/`.vtt` subtitles in VLC). Export and import encrypted backups (`.tramebackup`) across macOS and Android from **Settings**. The interface supports English, French, Spanish, Italian, German and Dutch, including Belgian regional settings. Choose **Settings → Language** on Mac or Android.

On macOS, double-click the video or press `F` for immersive full screen with auto-hiding controls (`Esc` exits full screen), while VLC playback keeps the display awake automatically.

On Android and Android TV, playback starts with VLC (with display-sleep prevention and Chromecast discovery) and falls back to the system player if VLC reports a playback error. Video renders edge-to-edge behind the status bar and continues in Picture-in-Picture when returning Home. After unlocking your phone, seekable movies and episodes resume where you left off. Tap the video or use an Android TV remote (D-pad and media keys) to control playback, including playback speed, screen lock, one-tap **Whole picture / Fill screen / Crop** cycling, **Cast**, and **Next / Previous episode**. On Android TV, scan a local Wi-Fi QR code from **Settings → Set up from phone** to enter Xtream or M3U credentials from your phone without typing on a remote.

## 0.10.0 · Android player

On Android TV, hide the controls to use these shortcuts. When controls are visible, arrows navigate buttons and the timeline.

| Remote | Movies and episodes | Live TV |
| --- | --- | --- |
| OK / hold OK | Play or pause / options | Show info / toggle favorite |
| Up | Episode browser or movie options | Programme guide |
| Down | Playback controls | Channel browser |
| Left / right | Seek 10 seconds, hold to accelerate | Change channels when a list is available |

The channel browser includes favorites, recent channels and two half-hour columns. Use left and right inside it to browse the local schedule. Programme availability depends on the imported guide and provider.

Browse seasons without leaving the player. Long-press an episode to change watched status. The player remembers framing and the manual intro skip length for each series. Autoplay can skip watched episodes and can be disabled. The options panel also displays technical details reported by the active player.

On touchscreens, double-tap the middle to play or pause and either side to skip in 10-second steps. Hold for 2×, swipe horizontally to seek, swipe vertically for brightness (left) or volume (right), and pinch to zoom. Toggle gestures individually in **More options**. Tap the duration to show remaining time. Compatible local videos on Android 8.1+ support frame previews. Remote streams use timestamps to avoid a second video connection.

See the [local build and device checks](docs/MERGE-ANDROID-PLAYER.md) for the signed Android release.

## 0.9.4 QA build

Android skips rebuilding unchanged playlists, checks Xtream categories independently and can refresh two different hosts at once. Mac saves successful refresh dates across restarts and keeps the filtered library available during catalog updates. Live TV switches release the Android UI thread while VLC stops the old stream.

The first refresh after upgrading can take longer while Android records fingerprints and Mac updates its saved catalog. See the [0.9.4 measurements and limitations](docs/PERFORMANCE-0.9.4.md).

### Live TV in 0.9.3

Live TV now shows the current programme, its progress and the next programme when you tune in. The banner disappears after a few seconds. Trame uses the provider’s Xtream schedule when available and falls back to imported XMLTV.

- **Mac** — Switch channels with **⌥↑ / ⌥↓** or the channel menu. Press **⌥←** or click the return arrow to toggle between the last two channels in this player window.
- **Android and Android TV** — Switch once, then tap **Previous channel** in the player controls or press **Last Channel** or **Media Previous** on the remote. The Back button keeps its usual behaviour.
- **Upgrading** — Refresh your sources and reimport your XMLTV file once to enable ID matching. Older guide imports still work by name.

0.9.2 adds automatic player fallback when an Xtream movie or episode stalls during startup on Android and fixes the Xtream stream address retry.

0.9.1 fixes an Android series sheet layout issue that could let episode rows overlap the trailer button.

- **Profiles** share sources. Favorites, history, progress, track preferences, hidden categories and collections belong to each viewer. The original viewer is called Default. Backup v2 covers the current viewer's existing activity fields and sources. It omits other profiles, collections, pins, guide data and parental settings.
- **Parental controls** use a device-wide PIN. Right-click a title on Mac or long-press on Android to hide its group for one viewer or lock it for everyone. Unlock groups in Settings. The adult filter looks for common markers in provider titles and categories. Review the catalog manually before sharing it with children. This filter cannot classify unlabelled content.
- **Collections** include a Watchlist. Add series and select **New episodes** to check for unstarted episodes after the last recorded one. This check contacts the provider on demand. Open the episode context menu to mark it watched or unwatched, or mark its season watched. Use **Other editions** on a movie to find versions. The unfiltered Movies shelf groups dated variants conservatively. Search shows individual entries.
- **Live TV** supports favorites-only switching, moving favorites or collection items to the top, and a two-hour guide. Open the calendar in the Mac toolbar or **Settings → TV guide** on Android. Import a local, uncompressed XMLTV file using **XMLTV…**. Trame matches M3U `tvg-id` or Xtream `epg_channel_id` to the exact XMLTV channel ID first. Otherwise, it compares the channel title with XMLTV display names and IDs, ignoring case and extra whitespace. Ambiguous names are skipped. Import again to update the schedule. Xtream catch-up depends on provider archive flags and local time. Future shows offer calendar handoff where available.
- **My sources** shows counts and refresh dates. **Test connection** checks reachability and requests Xtream account status, expiry and connection counts when available. A dash means unknown.
- **Sleep timer** stops playback after 15, 30 or 60 minutes, or at the end of a non-live title. Android VLC supports Chromecast. On Android phones, **AirPlay via app** opens the system chooser for a compatible third-party video sender. Only select a trusted app because the URL may include login details.

See the [three-day QA checklist](docs/QA-0.9.0.md) and [performance review](docs/PERFORMANCE-0.9.0.md).

## Preview

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/images/mock-home.png" alt="Trame home screen with floating pill navigation bar" width="260" /><br />
      <sub><b>Featured &amp; Floating Pill Navbar</b></sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/mock-library.png" alt="Trame library with Film, Series, and Live badges and retracted navigation pill" width="260" /><br />
      <sub><b>Library Badges &amp; Retracted Navbar</b></sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/mock-settings.png" alt="Trame cinema-glass Settings and in-app updater" width="260" /><br />
      <sub><b>Settings, QR Setup &amp; Updates</b></sub>
    </td>
  </tr>
</table>

## Install

For Android and Android TV, open [trame-14d.pages.dev](https://trame-14d.pages.dev/) or enter [trame-14d.pages.dev/Trame.apk](https://trame-14d.pages.dev/Trame.apk) in your downloader.

Download the Mac ZIP or Android / Android TV APK from [GitHub Releases](https://github.com/JeremySomsouk/trame/releases/latest). On macOS 14 or later, unzip the download and move Trame to Applications. On Android 8 or later (phones, tablets, and Android TV boxes), open or sideload the APK to install it. Both apps check GitHub Releases for new versions and support one-click in-app updates from **Settings → Check for updates**.

## Architecture

The shared Rust engine parses catalogs for both native apps. Android streams batches into SQLite. The Mac app builds an in-memory catalog from the serialized result.

| Layer | Stack | Responsibilities |
| --- | --- | --- |
| [**Shared Core**](Core/src/) | Rust · C FFI & JNI | Streaming M3U / Xtream parsing, group taxonomy, metadata facets |
| [**macOS App**](macOS/Sources/) | SwiftUI · AVKit · VLCKit | Ranked search, watch progress, immersive playback, Keychain & backups |
| [**Android App**](Android/src/app/trame/player/) | Kotlin · SQLite with optional FTS5 · libVLC | FTS5 search, PiP, edge-to-edge gestures, Cast, Keystore & backups |

```mermaid
flowchart LR
    classDef source fill:#1a1b1f,stroke:#454247,color:#f6f3f0,rx:8,ry:8
    classDef core fill:#2b1e1b,stroke:#ff967a,stroke-width:2px,color:#f6f3f0,rx:8,ry:8
    classDef app fill:#1e2026,stroke:#5c5960,color:#f6f3f0,rx:8,ry:8
    classDef player fill:#242429,stroke:#ff967a,color:#ff967a,rx:8,ry:8

    subgraph Inputs["1 · Sources"]
        direction TB
        FEED["M3U / Xtream Feeds"]:::source
        LOCAL["Local Media & Shorts"]:::source
    end

    subgraph Engine["2 · Shared Rust Core"]
        direction TB
        RUST["Streaming Parser & Facets"]:::core
    end

    subgraph Clients["3 · Native Apps & Playback"]
        direction TB
        subgraph Mac["macOS · SwiftUI"]
            MACSTORE["Ranked Store & Keychain"]:::app
            MACPLAY["AVKit -> libVLC"]:::player
            MACSTORE --> MACPLAY
        end
        subgraph And["Android · Kotlin"]
            ANDSTORE["SQLite FTS5 & Keystore"]:::app
            ANDPLAY["libVLC -> System / Cast"]:::player
            ANDSTORE --> ANDPLAY
        end
    end

    BACKUP["Portable .tramebackup"]:::source

    FEED --> RUST
    RUST -->|"C FFI"| MACSTORE
    RUST -->|"JNI"| ANDSTORE
    LOCAL --> MACSTORE
    LOCAL --> ANDSTORE
    MACSTORE -.->|"AES-256-GCM"| BACKUP
    ANDSTORE -.->|"AES-256-GCM"| BACKUP
```

## Privacy

Your library, favorites and playback history stay on your device. Loading a playlist, stream or artwork contacts the provider and any hosts it references. Source URLs can contain credentials stored in plain text. Use HTTPS when available and keep library backups private.

## Build

Install Rust 1.88 or later and Python 3. For macOS, install Swift 6 and run `./scripts/build-app.sh`. For Android, install JDK 17+, Kotlin/JVM 2.2, Android SDK 36, build-tools 36.0.0 and NDK 27.1.12297006, then run:

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
./scripts/build-android.sh
```

Builds are written to `dist/`.

## License

[GNU General Public License v3.0](LICENSE).
