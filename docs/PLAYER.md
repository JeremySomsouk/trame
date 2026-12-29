# Trame player guide

[Install Trame](../README.md#install) · [Releases](https://github.com/JeremySomsouk/trame/releases)

Check the version installed on your device. The controls below require Android app version 0.10.0 or later.

## Android TV and touch controls in 0.10.0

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

## Refreshing sources in 0.9.4

Android skips rebuilding unchanged playlists, checks Xtream categories independently and can refresh two different hosts at once. Mac saves successful refresh dates across restarts and keeps the filtered library available during catalog updates. Live TV switches release the Android UI thread while VLC stops the old stream.

The first refresh after upgrading can take longer while Android records fingerprints and Mac updates its saved catalog. See the [0.9.4 measurements and limitations](PERFORMANCE-0.9.4.md).

## Live TV in 0.9.3

Live TV now shows the current programme, its progress and the next programme when you tune in. The banner disappears after a few seconds. Trame uses the provider’s Xtream schedule when available and falls back to imported XMLTV.

- **Mac** — Switch channels with **⌥↑ / ⌥↓** or the channel menu. Press **⌥←** or click the return arrow to toggle between the last two channels in this player window.
- **Android and Android TV** — Switch once, then tap **Previous channel** in the player controls or press **Last Channel** or **Media Previous** on the remote. The Back button keeps its usual behaviour.
- **Upgrading** — Refresh your sources and reimport your XMLTV file once to enable ID matching. Older guide imports still work by name.

0.9.2 adds automatic player fallback when an Xtream movie or episode stalls during startup on Android and fixes the Xtream stream address retry.

0.9.1 fixes an Android series sheet layout issue that could let episode rows overlap the trailer button.

## Profiles and library

- **Profiles** share sources. Favorites, history, progress, track preferences, hidden categories and collections belong to each viewer. The original viewer is called Default. Backup v2 covers the current viewer's existing activity fields and sources. It omits other profiles, collections, pins, guide data and parental settings.
- **Parental controls** use a device-wide PIN. Right-click a title on Mac or long-press on Android to hide its group for one viewer or lock it for everyone. Unlock groups in Settings. The adult filter looks for common markers in provider titles and categories. Review the catalog manually before sharing it with children. This filter cannot classify unlabelled content.
- **Collections** include a Watchlist. Add series and select **New episodes** to check for unstarted episodes after the last recorded one. This check contacts the provider on demand. Open the episode context menu to mark it watched or unwatched, or mark its season watched. Use **Other editions** on a movie to find versions. The unfiltered Movies shelf groups dated variants conservatively. Search shows individual entries.
- **Live TV** supports favorites-only switching, moving favorites or collection items to the top, and a two-hour guide. Open the calendar in the Mac toolbar or **Settings → TV guide** on Android. Import a local, uncompressed XMLTV file using **XMLTV…**. Trame matches M3U `tvg-id` or Xtream `epg_channel_id` to the exact XMLTV channel ID first. Otherwise, it compares the channel title with XMLTV display names and IDs, ignoring case and extra whitespace. Ambiguous names are skipped. Import again to update the schedule. Xtream catch-up depends on provider archive flags and local time. Future shows offer calendar handoff where available.
- **My sources** shows counts and refresh dates. **Test connection** checks reachability and requests Xtream account status, expiry and connection counts when available. A dash means unknown.
- **Sleep timer** stops playback after 15, 30 or 60 minutes, or at the end of a non-live title. Android VLC supports Chromecast. On Android phones, **AirPlay via app** opens the system chooser for a compatible third-party video sender. Only select a trusted app because the URL may include login details.

See the [three-day QA checklist](QA-0.9.0.md) and [performance review](PERFORMANCE-0.9.0.md).
