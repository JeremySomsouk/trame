# Trame 0.9.0 development QA

These local builds share the installed app's library. Export an encrypted backup before testing an upgrade. Use test media and accounts. Backup v2 contains the active viewer’s portable activity and sources. Keep the original data directory intact. Additional profiles, local organization and parental settings stay on the device.

Record the build, platform, player engine, source type and steps for each failure. Omit credentials, provider URLs and personal viewing history.

## Day 1 — Upgrade and library

- [ ] Upgrade a populated 0.8.2 installation on Mac, Android phone and TV. Compare source counts, favorites, watch positions and episode badges before and after restarting.
- [ ] Refresh one reachable and one offline source. Verify the retained library, refresh date and error message. A past refresh date does not establish current connectivity.
- [ ] Export on each platform and restore on the other with a disposable library. Check a wrong password and an interrupted import.
- [ ] Open a group with more than 120 channels. Start channel 150 and switch in both directions. Open Favorites and confirm switching stays among saved channels across groups.
- [ ] Switch between two profiles, restart, and verify independent favorites, history, episode progress, watchlists and hidden groups.
- [ ] Lock a category, try a wrong PIN and switch profiles. Search, Home, Favorites, the player channel list, guide and TV launcher should exclude locked titles. Unlock and confirm that the original favorites return.
- [ ] Pin favorites, reorder a collection, refresh the source and verify the order. Compare dated HD and 4K variants in Movies with the results in Search.
- [ ] Check an active and expired Xtream account and a provider with missing account metadata. Never treat a missing expiry date as an unlimited subscription.

## Day 2 — Playback

- [ ] Open an Xtream channel with schedule data. Check times across midnight, change channels quickly and repeat with a missing schedule. Verify that playback works without listings.
- [ ] Resume a partially watched episode, skip completed episodes across seasons and revisit a finished series. Check a missing episode in the middle.
- [ ] On each playback engine, set and cancel a timed stop. Test 15 minutes through pause, fullscreen and Android picture-in-picture. Check that end-of-title closes playback before autoplay and is absent on live channels.
- [ ] Test phone rotation, compact portrait controls and a TV remote with no touch input. Check focus return after dismissing the guide and timer.
- [ ] Import local XMLTV, then try malformed XML. Verify the previous schedule remains. Test a future calendar reminder and a provider-marked archive entry. Check time zone offsets.
- [ ] Mark an episode and a season watched, then undo one episode. Check New episodes on a watchlisted series before and after the provider adds an episode.

## Day 3 — Recovery and casting

- [ ] Disconnect Wi-Fi during live playback, restore it, then change channels. Check stale guide data and reconnect behavior.
- [ ] Test existing Android VLC Chromecast discovery, playback, pause, disconnect and return to local playback. Test Mac AirPlay with the Apple player.
- [ ] Repeat startup and refresh on Android without FTS5. Check search, source removal and restart.
- [ ] Test Android AirPlay handoff with a trusted sender and a URL without credentials. Verify cancellation leaves playback usable. This requires another app.
- [ ] Use the [performance probes](PERFORMANCE-0.9.0.md) and capture first visible frame, dropped frames, audio drift, sustained memory use and reconnect latency on each physical device.

## Development checks completed

The API 30 phone emulator imported a 10,000-channel playlist and local XMLTV, switched profiles, preserved favorites and rejected a wrong PIN. The signed candidate retained the imported schedule and filtered channels across an in-place QA upgrade. Mac tests cover activity persistence, XMLTV offsets, search, movie grouping and both playback backends. Physical phone, TV, real Xtream archive playback, external calendar, casting receivers and multi-day soak checks remain open.
