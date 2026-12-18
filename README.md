[![Trame media player for macOS and Android](docs/images/trame-banner.png)](Artwork/AppLogo.png)

# Trame

Built around a streaming Rust catalog engine and native macOS and Android apps, Trame turns sprawling, messy M3U and Xtream feeds into a fast, structured, private cinema library with automatic native-to-libVLC fallback.

Trame is an open-source IPTV and media player for macOS and Android. Open a local video, stream an HLS (.m3u8) URL, import an M3U playlist or connect an Xtream Codes account to browse live TV, video on demand (VOD) and series. Bring your own media or try the three bundled short films.

Browse live channels, movies and episodes by provider category, save favorites, resume playback from where you left off, jump directly to the next episode, and set default audio or subtitle languages (plus per-track delay and external `.srt`/`.vtt` subtitles in VLC). Export and import encrypted backups (`.tramebackup`) across macOS and Android from **Settings**. The interface supports English, French, Spanish, Italian, German and Dutch, including Belgian regional settings. Choose **Settings → Language** on Mac or Android.

On macOS, double-click the video or press `F` for immersive full screen with auto-hiding controls (`Esc` exits full screen), while VLC playback keeps the display awake automatically.

On Android, playback starts with VLC (with display-sleep prevention and Chromecast discovery) and falls back to the system player if VLC reports a playback error. Video renders edge-to-edge behind the status bar and continues in Picture-in-Picture when returning Home. Tap the video to show controls (including playback speed, screen lock, one-tap **Whole picture / Fill screen / Crop** cycling, **Cast**, and **Next episode**), swipe vertically on the left or right half for brightness or volume, spread two fingers to zoom in, and double-tap either side to skip ten seconds.

## Install

Download the Mac ZIP or Android APK from [GitHub Releases](https://github.com/JeremySomsouk/trame/releases/latest). On macOS 14 or later, unzip the download and move Trame to Applications. On Android 8 or later, open the APK to install it.

## Architecture

A shared [Rust engine](Core/src/) streams and normalizes M3U playlists and Xtream catalogs at constant memory, extracting hierarchical groups and metadata facets. The [SwiftUI app](macOS/Sources/) calls it through a C interface, runs ranked multi-token search and quick facet discovery, and plays media with AVKit or libVLC. The [Kotlin app](Android/src/app/trame/player/) streams rows across JNI into SQLite WAL with FTS5 ranked search and plays media with libVLC or Android’s native player.

```mermaid
flowchart TB
    subgraph Sources["Media Sources"]
        M3U["M3U / HLS Playlists"]
        XT["Xtream Codes API (Live, VOD, Series)"]
        LOC["Local Media & Bundled Shorts"]
    end

    subgraph Core["Shared Rust Engine (Core/src)"]
        PARSE["Streaming Parsers (playlist.rs, xtream.rs)"]
        TAX["Taxonomy & Facet Extractor (catalog_groups.rs)"]
        PARSE --> TAX
    end

    subgraph Mac["macOS App (SwiftUI)"]
        CABI["C FFI (bindings/apple.rs)"]
        MSTORE["LibraryStore & Ranked Search (BrowserCollection)"]
        MPLAY["AVKit <-> libVLC Handoff"]
        CABI --> MSTORE --> MPLAY
    end

    subgraph Android["Android App (Kotlin)"]
        JNI["JNI Streaming Sink (bindings/android.rs)"]
        ADB["SQLite WAL + FTS5 Search & Facets (Library.kt)"]
        APLAY["libVLC <-> Android Player Fallback"]
        JNI --> ADB --> APLAY
    end

    M3U --> PARSE
    XT --> PARSE
    TAX --> CABI
    TAX --> JNI
    LOC --> MSTORE
    LOC --> ADB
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
