[![Trame media player for macOS and Android](docs/images/trame-banner.png)](Artwork/AppLogo.png)

# Trame

Built around a streaming Rust catalog engine and native macOS and Android apps, Trame turns sprawling, messy M3U and Xtream feeds into a fast, structured, private cinema library with automatic native-to-libVLC fallback.

Trame is an open-source IPTV and media player for macOS and Android. Open a local video, stream an HLS (.m3u8) URL, import an M3U playlist or connect an Xtream Codes account to browse live TV, video on demand (VOD) and series. Bring your own media or try the three bundled short films.

Browse live channels, movies and episodes by provider category, save favorites, resume playback from where you left off, jump directly to the next episode, and set default audio or subtitle languages (plus per-track delay and external `.srt`/`.vtt` subtitles in VLC). Export and import encrypted backups (`.tramebackup`) across macOS and Android from **Settings**. The interface supports English, French, Spanish, Italian, German and Dutch, including Belgian regional settings. Choose **Settings → Language** on Mac or Android.

On macOS, double-click the video or press `F` for immersive full screen with auto-hiding controls (`Esc` exits full screen), while VLC playback keeps the display awake automatically.

On Android and Android TV, playback starts with VLC (with display-sleep prevention and Chromecast discovery) and falls back to the system player if VLC reports a playback error. Video renders edge-to-edge behind the status bar and continues in Picture-in-Picture when returning Home. Tap the video or use an Android TV remote (D-pad and media keys) to control playback, including playback speed, screen lock, one-tap **Whole picture / Fill screen / Crop** cycling, **Cast**, and **Next / Previous episode**. On Android TV, scan a local Wi-Fi QR code from **Settings → Set up from phone** to enter Xtream or M3U credentials from your phone without typing on a remote.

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

Download the Mac ZIP or Android / Android TV APK from [GitHub Releases](https://github.com/JeremySomsouk/trame/releases/latest). On macOS 14 or later, unzip the download and move Trame to Applications. On Android 8 or later (phones, tablets, and Android TV boxes), open or sideload the APK to install it. Both apps check GitHub Releases for new versions and support one-click in-app updates from **Settings → Check for updates**.

## Architecture

One shared Rust engine streams and structures catalogs at constant memory, feeding two native apps with automatic engine fallback and compatible encrypted backups.

| Layer | Stack | Responsibilities |
| --- | --- | --- |
| [**Shared Core**](Core/src/) | Rust · C FFI & JNI | Streaming M3U / Xtream parsing, group taxonomy, metadata facets |
| [**macOS App**](macOS/Sources/) | SwiftUI · AVKit · VLCKit | Ranked search, watch progress, immersive playback, Keychain & backups |
| [**Android App**](Android/src/app/trame/player/) | Kotlin · SQLite FTS5 · libVLC | FTS5 search, PiP, edge-to-edge gestures, Cast, Keystore & backups |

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
