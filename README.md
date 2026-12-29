# Trame — Open-source IPTV player for Android TV, Android and macOS

[![Installer downloads](https://raw.githubusercontent.com/JeremySomsouk/trame/download-stats/downloads.svg)](https://github.com/JeremySomsouk/trame/tree/download-stats)

[English](https://trametv.pages.dev/) · [Français](https://trametv.pages.dev/fr/) · [Español](https://trametv.pages.dev/es/) · [Italiano](https://trametv.pages.dev/it/) · [Deutsch](https://trametv.pages.dev/de/) · [Nederlands](https://trametv.pages.dev/nl/)

[**Official site**](https://trametv.pages.dev/) · [**Get the Android APK**](https://github.com/JeremySomsouk/trame/releases/latest) · [**Find the latest Mac ZIP**](https://github.com/JeremySomsouk/trame/releases) · [Player guide](docs/PLAYER.md) · [Build from source](#build)

Set up your TV from your phone. Scan a QR code, paste your M3U playlist URL or enter your Xtream Codes details, then use the remote to browse live TV, movies and series.

Trame also plays local videos and HLS streams (`.m3u8`). **Bring your own media.** No TV channels or subscriptions are included. Try one of the three built-in short films before adding a source.

<table>
  <tr>
    <td width="24%"><img src="docs/images/android-library.png" alt="Trame on Android showing the built-in short films" width="100%" /></td>
    <td width="76%"><img src="docs/images/macos-playback.png" alt="Playing the short film Orbite solaire in Trame on macOS" width="100%" /></td>
  </tr>
</table>

## Install

| Device | Get started |
| --- | --- |
| Android TV or TV box · Android 8+ | Enter [trametv.pages.dev/Trame.apk](https://trametv.pages.dev/Trame.apk) in your downloader and install the APK. |
| Android phone or tablet · Android 8+ | Open the [latest release](https://github.com/JeremySomsouk/trame/releases/latest), download the APK under **Assets** and open it. |
| Mac · macOS 14+ | Find the most recent [release with a macOS ZIP](https://github.com/JeremySomsouk/trame/releases), unzip it and move Trame to Applications. |

For updates, open **Settings → Check for updates**. The app supports English, French, Spanish, Italian, German and Dutch, including Belgian regional settings.

## Set up Android TV from your phone

1. Connect the phone and TV to the same Wi-Fi network.
2. On the TV, open **Settings → Set up from phone** and scan the QR code with your phone.
3. Enter your M3U or Xtream Codes details on the temporary local page. Browse the imported library on your TV.

Keep the setup code private. To recommend Trame to someone else, share [the public download page](https://trametv.pages.dev/).

## What can I do with Trame?

- **Watch live TV with a programme guide.** Import an XMLTV file for the electronic programme guide (EPG). See what's on now and next, switch between favorites or return to the previous channel. Catch-up depends on your provider.
- **Keep track of a series.** Save it to your Watchlist, check for new episodes and resume where you stopped. Profiles share sources and keep separate favorites, history and playback progress.
- **Choose audio and subtitles.** Set preferred languages, adjust track timing or load external SRT and WebVTT subtitles in VLC.
- **Use the player that fits your device.** Android starts with built-in VLC and falls back to the system player. It supports Picture-in-Picture and Chromecast. On Mac, use native AVKit playback with VLC fallback and press `F` for full screen.

See the [player guide](docs/PLAYER.md) for remote shortcuts, touchscreen gestures, parental controls and guide setup.

### How does Trame handle large M3U playlists?

On Android, Trame skips rewriting an unchanged playlist. In a [five-run emulator test](docs/PERFORMANCE-0.9.4.md), refreshing the same 100,000-channel M3U took a median **38 ms** in 0.9.4, down from 999 ms in 0.9.3. The server returned the full playlist over loopback. This measures refresh through database commit and excludes first import, provider latency, artwork and playback. Changing even one title still triggers a full replacement.

### Can I move my library between Mac and Android?

Use **Settings** to export an encrypted `.tramebackup` and import it on the other device. Transfers are manual. Backups cover sources and the current viewer's activity, with [some exclusions](docs/PLAYER.md#profiles-and-library). There is no automatic cloud sync.

## Help other viewers

[Share Trame](https://trametv.pages.dev/) or [report a compatibility issue](https://github.com/JeremySomsouk/trame/issues/new). Include your device model, OS and Trame versions, player engine and steps to reproduce. Leave out playlist URLs, QR codes and credentials.

The badge counts downloads of Android APKs and macOS ZIPs on GitHub, including repeat downloads, updates and tests. The [daily CSV files](https://github.com/JeremySomsouk/trame/tree/download-stats) show cumulative counts per version and platform in UTC. Android TV uses the same APK as phones and tablets.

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

Install Rust 1.88 or later and Python 3. For macOS, install Swift 6 and run `./scripts/build-app.sh`. For Android, install JDK 17+, Kotlin/JVM 2.2, Android SDK 36, build-tools 36.0.0 and NDK 27.1.12297006, then run the following commands.

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
./scripts/build-android.sh
```

Builds are written to `dist/`.

## License

[GNU General Public License v3.0](LICENSE).
