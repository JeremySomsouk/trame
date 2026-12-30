<div align="center">

<img src="Artwork/AppLogo.png" alt="Trame logo" width="96" />

# Trame

**Free, open-source IPTV & media player for Android TV, Android, and macOS.**

[![Release](https://img.shields.io/github/v/release/JeremySomsouk/trame?style=for-the-badge&color=ff3b6b&labelColor=1a1b1f&logo=github&logoColor=white)](https://github.com/JeremySomsouk/trame/releases)
[![Downloads](https://raw.githubusercontent.com/JeremySomsouk/trame/download-stats/downloads.svg)](https://github.com/JeremySomsouk/trame/tree/download-stats)
[![License](https://img.shields.io/badge/license-GPL--3.0-ff987f?style=for-the-badge&labelColor=1a1b1f)](LICENSE)

![Android TV](https://img.shields.io/badge/Android_TV-8.0+-3ddc84?style=flat-square&logo=androidtv&logoColor=white&labelColor=1a1b1f)
![Android](https://img.shields.io/badge/Android-8.0+-3ddc84?style=flat-square&logo=android&logoColor=white&labelColor=1a1b1f)
![macOS](https://img.shields.io/badge/macOS-14+-f6f3f0?style=flat-square&logo=apple&logoColor=white&labelColor=1a1b1f)
![Rust core](https://img.shields.io/badge/core-Rust-ff987f?style=flat-square&logo=rust&logoColor=white&labelColor=1a1b1f)
![VLC](https://img.shields.io/badge/playback-VLC-ff8800?style=flat-square&logo=vlcmediaplayer&logoColor=white&labelColor=1a1b1f)
![Privacy](https://img.shields.io/badge/telemetry-none-5c5960?style=flat-square&labelColor=1a1b1f)

[**⬇ Download**](https://trametv.pages.dev/) &nbsp;·&nbsp; [**Android APK**](https://trametv.pages.dev/Trame.apk) &nbsp;·&nbsp; [**macOS ZIP**](https://trametv.pages.dev/Trame-macOS.zip) &nbsp;·&nbsp; [**Player Guide**](docs/PLAYER.md) &nbsp;·&nbsp; [**Releases**](https://github.com/JeremySomsouk/trame/releases)

<sub>Website: [English](https://trametv.pages.dev/) · [Français](https://trametv.pages.dev/fr/) · [Español](https://trametv.pages.dev/es/) · [Italiano](https://trametv.pages.dev/it/) · [Deutsch](https://trametv.pages.dev/de/) · [Nederlands](https://trametv.pages.dev/nl/)</sub>

<br />

<img src="docs/images/hero.png" alt="Trame on Android TV and Android" width="100%" />

</div>

Bring your own M3U playlists, Xtream Codes accounts, HLS streams (`.m3u8`), or local videos — or try the three built-in short films right away. No TV channels or subscriptions are included.

## Screenshots

<table>
  <tr>
    <td width="50%"><img src="docs/images/tv-player.png" alt="Trame player on Android TV" /><br /><sub><b>Android TV</b> — remote-first player with seek, tracks, speed and Cast</sub></td>
    <td width="50%"><img src="docs/images/macos-featured.png" alt="Trame on macOS" /><br /><sub><b>macOS</b> — native SwiftUI library with ranked search</sub></td>
  </tr>
</table>

## Quick Start

### 1. Install

| Platform | How to install |
| --- | --- |
| **Android TV / TV Box** *(Android 8+)* | Open your TV downloader and enter **`trametv.pages.dev/Trame.apk`** |
| **Android Phone / Tablet** *(Android 8+)* | Download [**Trame.apk**](https://trametv.pages.dev/Trame.apk) and open it to install |
| **macOS** *(macOS 14+)* | Download [**Trame-macOS.zip**](https://trametv.pages.dev/Trame-macOS.zip), unzip, and drag **Trame** to Applications |

To update anytime, open **Settings → Check for updates**.

### 2. Set up Android TV from your phone *(no remote typing)*

1. Put your phone and TV on the same Wi-Fi network.
2. On your TV, go to **Settings → Set up from phone**.
3. Scan the QR code with your phone and paste your M3U URL or Xtream Codes login.

## Features

- **Live TV & EPG guide** — Import XMLTV guides to see what's on now and next, browse favorites, and zap channels with your remote.
- **Movies & series** — Resume playback, track new episodes in your Watchlist, switch seasons in-player, and use separate profiles per viewer.
- **VLC built in** — Automatic fallback between native playback and VLC, audio/subtitle tracks, external `.srt`/`.vtt` subtitles, Picture-in-Picture, and Chromecast.
- **TV remote & touch gestures** — Instant D-pad navigation on TV, plus swipe-to-seek, double-tap skip, long-press 2× speed, and pinch-to-zoom on phones ([all shortcuts & controls →](docs/PLAYER.md)).
- **Fast on huge playlists** — Shared streaming Rust engine that refreshes unchanged 100k-channel M3U playlists in milliseconds ([benchmarks →](docs/PERFORMANCE-0.9.4.md)).
- **Private & portable** — Everything stays on your device. Move sources and progress between Mac and Android with encrypted `.tramebackup` files.

## Architecture

The shared Rust engine parses catalogs for both native apps. Android streams batches into SQLite; the Mac app builds an in-memory catalog from the serialized result.

| Layer | Stack | Responsibilities |
| --- | --- | --- |
| [**Shared Core**](Core/src/) | Rust · C FFI & JNI | Streaming M3U / Xtream parsing, group taxonomy, metadata facets |
| [**macOS App**](macOS/Sources/) | SwiftUI · AVKit · VLCKit | Ranked search, watch progress, immersive playback, Keychain & backups |
| [**Android App**](Android/src/app/trame/player/) | Kotlin · SQLite (optional FTS5) · libVLC | FTS5 search, PiP, edge-to-edge gestures, Cast, Keystore & backups |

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

### Performance & Backups

- **Large playlists**: On Android, Trame skips rewriting an unchanged playlist. In a [five-run emulator test](docs/PERFORMANCE-0.9.4.md), refreshing the same 100,000-channel M3U over loopback took a median **38 ms** (down from 999 ms in 0.9.3), measured through database commit (excluding first import, provider latency, artwork, and playback). Any title change triggers a full replacement.
- **Portable backups**: Export an encrypted `.tramebackup` (AES-256-GCM) from **Settings** to move sources and the active profile's activity between Mac and Android ([exclusions](docs/PLAYER.md#profiles-and-library)). Transfers are manual; there is no cloud sync.
- **Download stats**: The badge counts GitHub Release downloads of Android APKs and macOS ZIPs (cumulative, including updates and repeat downloads; daily UTC CSVs live on the [`download-stats`](https://github.com/JeremySomsouk/trame/tree/download-stats) branch).

## Build from Source

Requires **Rust 1.88+** and **Python 3**. Builds output to `dist/`.

**macOS** *(Swift 6)*:
```sh
./scripts/build-app.sh
```

**Android** *(JDK 17+, Kotlin/JVM 2.2, Android SDK 36, build-tools 36.0.0, NDK 27.1.12297006)*:
```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
./scripts/build-android.sh
```

## Privacy

Your library, favorites, and watch history stay on your device — there is no cloud sync or telemetry. Loading a playlist or stream only contacts the provider URLs you configure.

## Contributing & License

Issues, pull requests, and forks are welcome — feel free to use the code, build on it, or [report a bug](https://github.com/JeremySomsouk/trame/issues/new).

Licensed under the [GNU General Public License v3.0](LICENSE).
