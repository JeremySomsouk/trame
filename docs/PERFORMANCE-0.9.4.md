# Trame 0.9.4 refresh and Live TV measurements

The biggest avoidable cost was rewriting an unchanged Android source. In the 100,000-channel loopback test, a repeated HTTP 200 went from about a second to tens of milliseconds. A one-title edit still incurs a full source replacement. On Mac, changed HTTP validators alone used to trigger a full index build and JSON write. The new metadata write took under a millisecond in the store probe.

## Method

The baseline was 0.9.3 at `4156df6`, with the existing local Android resume changes for the player probe. Apple M4, 16 GiB, Swift release configuration, optimized Rust, Android API 34 ARM64 emulator, repository Kotlin/D8 packaging, separate test application and database. The emulator had no FTS5 table. Timings are **median / maximum in milliseconds** over five repetitions after an initial pass. The maximum is a short-run tail observation. Five samples cannot estimate production p99. Host load varied between runs, particularly during builds.

The Android fixture server ran over adb reverse on loopback. The M3U had unique URLs and guide IDs, a repeated group and no artwork. No real accounts were used. Tests measured completion on the database worker or main queue as indicated. They exclude scrolling, artwork rendering and provider WAN latency. The original [0.9.0 review](PERFORMANCE-0.9.0.md) used different devices and probes.

## Android refresh

The size sweep kept the smaller imports in the same library. Each size started with a full import. For HTTP 200 the server ignored conditional headers. For HTTP 304 it honored Last-Modified. The timed interval covered Library.load through commit.

| Rows | Identical 200, 0.9.3 | Identical 200, 0.9.4 | 304, 0.9.3 | 304, 0.9.4 |
|---:|---:|---:|---:|---:|
| 10,000 | 106 / 145 | 26 / 56 | 1 / 8 | 27 / 43 |
| 50,000 | 505 / 579 | 28 / 38 | 1 / 3 | 1 / 2 |
| 100,000 | 999 / 1,013 | 38 / 54 | 1 / 3 | 1 / 3 |

The first 10k batch had a slower 304 path in this run. An earlier candidate gave 7 / 13 ms there and 21 / 24 ms for the 100k identical 200. Server logs confirmed 304s. Startup and emulator variability need more sampling. A force-stop and restart kept all three sources conditional. Sampled process PSS in the HTTP 200 sweep ranged from 26–63 MiB before and about 29–64 MiB after. These are post-operation samples, not peak memory or leak tests.

A separate instrumented 100k run with one hidden group split out the following phases. The server changed one title between requests for the edit case. Staging includes the HTTP request, transfer, decompression if applicable, file I/O and any queue delay up to the writer. Hash time is included in staging. JNI streams directly into SQLite, so the row interval includes parsing, removal, inserts, facets and index maintenance. The handoff measures the delay to a main-thread callback after the load returns.

| Phase | Identical before | Identical after | One edit before | One edit after |
|---|---:|---:|---:|---:|
| Request and staging | 19.7 / 20.4 | 24.1 / 25.6 | 36.0 / 46.3 | 18.5 / 19.4 |
| SHA-256 chunk updates | — | 4.9 / 6.9 | — | 4.0 / 4.2 |
| Row replacement | 887 / 908 | skipped | 1,025 / 1,102 | 849 / 857 |
| Primary flags | 7.1 / 7.4 | skipped | 9.6 / 10.5 | 6.7 / 7.3 |
| Visibility | 21.8 / 22.0 | skipped | 27.1 / 32.8 | 9.6 / 10.0 |
| Load through commit | 980 / 997 | 24.6 / 26.0 | 1,149 / 1,225 | 919 / 926 |
| Main queue handoff | 0.084 / 0.103 | 0.045 / 0.062 | 0.088 / 0.129 | 0.064 / 0.099 |

The shared parser was unchanged. The baseline Rust-only 100k M3U visitor took 36.6 / 37.2 ms and Xtream took 84.8 / 85.3 ms on the host. These discard rows and cannot be subtracted from emulator timings. Most of the changed-source path remains intact, so the difference in row times alone is weak evidence of a speedup.

Two hostnames serving tiny playlists with 500 ms of deliberate delay each took 1,016 / 1,050 ms sequentially and 510 / 512 ms with bounded fetching. The latter overlaps the provider delay. Sections on one hostname stay serial. Hostnames cannot identify providers operating under multiple aliases.

### Refresh rules

- Schema 14 records a versioned source identity and separate stream and category fingerprints, origin hashes and HTTP validators. Upgrades need one full fetch. Bump the digest namespace when parser output or stored row semantics change. Hash decompressed bytes while staging to unlinked files. A redirect changes the base for relative URLs.
- Check both Xtream endpoints. If a changed half needs the bytes omitted by a sibling's 304, request that sibling without validators. A 404 or 405 on the optional category endpoint keeps the existing empty-category fallback. Other failures preserve the previous transaction.
- Two workers hold at most two staged sources. A single writer owns commits. Cancellation disconnects active requests and checks staged reads and row insertion. Check the source identity and sync time again inside the transaction. Unchanged responses update only sync metadata. Changed sources still reconcile duplicates across the library. Existing foreign-key cascades permit rebuilding exclusions for the replacement alone. Viewer and restriction changes rebuild the complete exclusion set.
- A local Xtream probe exercised paired 304s, a category change with unchanged streams, guide IDs, viewer-specific exclusions, HTTP 500, cancellation and removal during a delayed response. A large incremental merge would need evidence that its additional comparison and ordering work pays off without losing duplicate precedence, guide IDs or activity. It was left out of this release.

## macOS

The release store probe alternated a one-title change and a validators-only update in a 100k library. Queue handoff ends at entry to the main-thread completion. SwiftUI layout is outside this interval.

| Operation | 0.9.3 | 0.9.4 |
|---|---:|---:|
| Validators only, build index | 169 / 176 | skipped |
| Validators only, persist | 199 / 265 | 0.46 / 0.51 |
| Validators only, handoff | 0.036 / 1.64 | 0.013 / 0.015 |
| One edit, build index | 184 / 211 | 144 / 145 |
| One edit, persist | 238 / 287 | 160 / 161 |
| One edit, handoff | 0.036 / 4.75 | 0.023 / 0.024 |

Full changes still build and atomically save the catalog before publication. Metadata-only updates use an atomic sync.json file tied to the exact library.json generation. A mismatched or damaged snapshot is ignored. Older catalogs get a generation on their next write. At 100k rows, a successful refresh with identical validators went from 0.069 / 0.080 ms to 0.305 / 0.320 ms. The old path omitted the timestamp write. The new path survives restart.

The lineup probe used the middle channel, 40 interleaved groups and a 120-channel window. Filtering excluded one group and applied the adult filter.

| Rows | Filter before | Filter after | Lineup before | Lineup after |
|---:|---:|---:|---:|---:|
| 10,000 | 50.6 / 51.2 | 46.5 / 46.9 | 0.19 / 0.31 | 0.25 / 0.29 |
| 50,000 | 283 / 305 | 232 / 252 | 2.43 / 3.52 | 0.29 / 0.30 |
| 100,000 | 646 / 1,202 | 455 / 468 | 3.60 / 4.83 | 0.28 / 0.29 |

The visible index stays available during catalog-only filtering. Viewer or restriction changes clear it immediately. Superseded filters check cancellation. The lineup walks outward from the existing key offset. Rare groups may still require a full scan. Pinned favorites keep their order.

## Live TV

Android libVLC alternated two bundled MP4 files on one attached surface, one second after each Playing event. Timings start before switchMedia. The first-picture proxy polls VLC's displayedPictures counter every 8 ms after Playing. It includes VLC statistics lag and does not measure physical display scanout.

| Android switch | 0.9.3 | 0.9.4 |
|---|---:|---:|
| Main thread return | 40.8 / 65.9 | 0.059 / 0.178 |
| Playing | 97 / 114 | 100 / 115 |
| First positive displayed-picture count | 408 / 432 | 417 / 448 |

The UI returned sooner. The first picture was 9 ms later at the median. An earlier run measured 454 / 461 ms, so this is not evidence of faster decoding. The worker stops the old stream before opening the latest requested destination. A ten-switch burst reached Playing for the last destination in 98 ms, with a displayed picture at 420 ms. Closing during another switch completed release without opening the pending destination. Engine changes wait for that release. Buffer defaults and engine fallback remain unchanged. Test stalled disconnects, rapid backgrounding, casting and actual decoder output on hardware before drawing playback-speed conclusions.

For the Android guide, a two-second stale response began 100 ms before a fast request. On one worker, the fast result reached the main queue in 1,905 / 1,907 ms with no cancellation and 2 / 2 ms with disconnection. This measures parsed programme availability, not banner paint. The player separates guide work from resume reads and checks generations before XMLTV fallback and publication. Mac uses the existing cancellable channel task and shares a bounded cache of up to 32 short schedules, respecting programme boundaries and the requested listing count.

## Repeat and extend

Run from the repository root. The Swift probe prints size, iteration, add, unchanged refresh, reopen, lineup and filter durations. Iteration zero is warm-up.

```sh
cargo test --manifest-path Core/Cargo.toml --release catalog_timings -- --ignored --nocapture
TRAME_TIMINGS=1 ./scripts/swift-with-core.sh test -c release --filter refreshPerformanceProbe
./scripts/swift-with-core.sh test -c release --filter previousChannelTogglesWithinLivePlayback
./scripts/test.sh
```

The phase breakdowns and Android emulator runs used temporary test harnesses. The shipping Android app logs guide readiness and player readiness with the existing opt-in TrameTiming tag. Use operation names and durations only. Never log addresses, provider credentials or response content. Repeat with FTS5, real TV hardware, provider throttling, sustained switching and Mac first-frame instrumentation. No real provider, physical display or sustained memory measurements were made here.
