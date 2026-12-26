# Trame 0.9.0 performance review

See the [0.9.4 refresh and Live TV follow-up](PERFORMANCE-0.9.4.md) for updated measurements.

The largest repeatable UI improvement was Mac search. Median search time across 50,000 synthetic titles fell from 228 ms to 49 ms. Android's adult filter also needed work. Evaluating it in every query made Home take 166 ms in the initial emulator run. Rebuilding an exclusion index when the catalog or restrictions change brought the median to 19 ms over five subsequent launches.

These development measurements used an Apple M4 host, synthetic catalogs and local media. They measure specific operations during development. Live provider bandwidth, decoding high-bitrate 4K video, TV hardware, casting and long-session memory growth still need physical testing.

## Catalog engine

The release-mode harness generates one playlist and one Xtream response with unique live streams in a repeated group. The timed interval excludes fixture generation. Each cell gives the median of five passes after one warm-up. The comparison used the same harness on the 0.8.2 source and the candidate in consecutive runs. The first exploratory run had more variance.

| 100,000 rows | 0.8.2 | 0.9.0 | Reduction |
|---|---:|---:|---:|
| M3U visitor | 53.86 ms | 35.93 ms | 33% |
| M3U catalog and JSON | 78.20 ms | 56.23 ms | 28% |
| Xtream visitor | 96.26 ms | 82.28 ms | 15% |
| Xtream catalog and JSON | 109.83 ms | 95.04 ms | 13% |

M3U now reuses the most recent normalized group. Xtream computes format facets once per category. Gains will vary on catalogs with many unrelated groups. The visitor tests discard each emitted item. The JSON paths include catalog materialization and serialization. Neither includes downloading, Swift decoding, JNI, SQLite insertion, artwork or UI layout.

Memory grows with unique Xtream IDs and category metadata. Android stages downloads in a temporary file and feeds SQLite in batches. The Apple adapter holds the response data and builds a serialized result for Swift. Peak resident memory on real multi-provider imports remains an important measurement, especially during refresh when the old library must remain usable.

## Search and persistence

**Mac.** The 50,000-row release probe builds a browser snapshot and repeats a two-term search five times. Build time was 36 ms before and 31 ms after. The search improvement comes from normalizing ASCII directly and appending results into four ordered match tiers. Unicode folding still handles accented titles. Filtering and rebuilding the key maps took 253 ms in a background task. The UI shows a loading state during this work. Filtering frequently or switching profiles on very large libraries can still feel slow.

**Android.** An API 30 ARM64 phone emulator imported 10,000 live channels. One was hidden by parental settings. The unfiltered library also included three bundled films. With the new exclusion index, five process starts produced the following results.

| Operation | Median | Range |
|---|---:|---:|
| Android activity launch, am start -W | 131 ms | 103–153 ms |
| Home data query | 19 ms | 16–22 ms |
| List query and cursor count, 10,002 rows | 15 ms | 13–17 ms |
| Search for 4789, one result | 6 ms | 4–9 ms |

The original single observations for Home, list and search were 166, 28 and 23 ms. The Android timers exclude input debounce and rendering. Activity launch measures the first displayed activity, which can precede data readiness. The current tradeoff is extra work during source replacement and changes to blocked groups. Profile switching moves active and saved rows in one transaction. Time and storage grow with the viewer's saved activity. The Mac store writes the whole activity snapshot, including other profiles.

## Player paths

| Path | Local probe | Observation | Remaining risk |
|---|---|---|---|
| Mac AVPlayer | WAV, five launches | Median 199 ms to playback callback, 38 ms to see a paused seek reflected in the controls | WAV avoids video decode. Measure first video frame and HLS startup separately. |
| Mac VLCKit | Y4M through automatic fallback, five launches | Median 84 ms to callback, 2.2 ms for the seek control to reflect the target | The slider can update before decoded video catches up. Test slow streams and repeated reconnects. |
| Android libVLC | Bundled MP4, first open and five switches back | 63 ms first open, median 41 ms on switches to the Playing event | Native stop and surface teardown still run on the main thread. Profile stalled network disconnects. |
| Android system player | Same MP4, five switches | Median 33 ms to onPrepared, range 21–43 ms | Preparation precedes rendering. Verify audio sync and seek accuracy on hardware. |

The Mac probes use the debug Swift test target, including window setup. The Android timers start inside player open and exclude teardown of the previous engine. Comparing numbers across engines as a speed ranking would be misleading. Android process proportional memory ranged from 62.9 to 72.1 MiB over ten alternating switches. The last six samples alternated between about 63 and 66 MiB. This short run cannot establish leak freedom.

Android now checks Up Next every second while saving periodically at five-second intervals. Episode, series and per-episode positions share one write transaction. Pause and transition saves remain immediate. Episode numbering is linear in episode count. Stale VLC descriptor completions are discarded, and superseded guide requests are skipped before network access. The Mac native player observes a half-second playback timeline and no longer polls live progress for persistence. The VLC path avoids redundant timeline and state updates. Android VLC still offers 1, 2 and 4 second network buffers. The system player and AVPlayer manage their own buffering.

## Repeat the probes

Run from the repository root on the development Mac.

```sh
cargo test --manifest-path Core/Cargo.toml --release catalog_timings -- --ignored --nocapture
TRAME_TIMINGS=1 ./scripts/swift-with-core.sh test -c release --filter catalogPerformanceProbe
TRAME_TIMINGS=1 ./scripts/swift-with-core.sh test --filter playbackControlsPauseSeekAndResume
adb shell setprop log.tag.TrameTiming DEBUG
adb logcat -s TrameTiming:D
```

Android timing logs contain operation names, row counts and elapsed milliseconds. Turn them off with `adb shell setprop log.tag.TrameTiming INFO`. For the next pass, record the device, engine, codec, resolution, source type, buffer setting and network conditions. Measure first visible frame, stall time, dropped frames, audio drift, seek-to-frame time and memory after sustained playback. Use the same stream and hardware before drawing conclusions about decoder choice.
