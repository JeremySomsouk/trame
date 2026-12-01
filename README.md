[![Trame media player for macOS and Android](docs/images/trame-banner.png)](Artwork/AppLogo.png)

# Trame

Trame is an open-source IPTV and media player for macOS and Android. Open a local video, stream an HLS (.m3u8) URL, import an M3U playlist or connect an Xtream Codes account to browse live TV, video on demand (VOD) and series. Bring your own media or try the three bundled short films.

Browse live channels, movies and episodes by provider category, save favorites and switch audio tracks or subtitles during playback. The interface supports English, French, Spanish, Italian, German and Dutch, including Belgian regional settings. Choose the globe menu on Mac or **+ Source → Language** on Android.

On Android, playback starts with VLC and falls back to the system player if VLC reports a playback error. Tap the video to show the controls. The top bar lets you switch players or enter landscape full screen with either player. Full screen zooms evenly until the picture fills the display, cropping the overflow equally on opposite sides. To keep every edge of the picture visible, choose **Video size → Show entire frame**. Both modes preserve the original aspect ratio. Both players remember your choice. Press Back to leave full screen and keep watching. Double-tap the right half of the video to skip ahead ten seconds, or the left half to go back ten seconds. The playback bar also offers ten-second and one-minute skips in either direction.

## Install

Download the Mac ZIP or Android APK from [GitHub Releases](https://github.com/JeremySomsouk/trame/releases/latest). On macOS 14 or later, unzip the download and move Trame to Applications. On Android 8 or later, open the APK to install it.

## Architecture

A shared [Rust engine](Core/src/) parses playlists and Xtream catalogs. The [SwiftUI app](macOS/Sources/) calls it through a C interface and plays media with AVKit or libVLC. The [Kotlin app](Android/src/app/trame/player/) uses JNI, indexes the library in SQLite and plays media with Android’s native player or libVLC.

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
