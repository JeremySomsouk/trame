package app.trame.player

fun main() {
    val xtreamLive = SyncTargetCandidate(
        id = 10L,
        uri = "https://provider.test/player_api.php?username=alice&password=pw",
        kind = "xtream",
        refreshable = true,
        presentCategories = setOf(1)
    )
    val xtreamMovies = SyncTargetCandidate(
        id = 11L,
        uri = "https://provider.test/player_api.php?username=alice&password=pw&action=get_vod_streams",
        kind = "xtream",
        refreshable = true,
        presentCategories = setOf(2)
    )
    val xtreamSeries = SyncTargetCandidate(
        id = 12L,
        uri = "https://provider.test/player_api.php?username=alice&password=pw&action=get_series",
        kind = "xtream",
        refreshable = true,
        presentCategories = setOf(3)
    )
    val liveOnlyM3u = SyncTargetCandidate(
        id = 20L,
        uri = "https://free.test/live.m3u",
        kind = "playlist",
        refreshable = true,
        presentCategories = setOf(1)
    )
    val mixedM3u = SyncTargetCandidate(
        id = 21L,
        uri = "https://free.test/all.m3u",
        kind = "playlist",
        refreshable = true,
        presentCategories = setOf(1, 2, 3)
    )
    val localMedia = SyncTargetCandidate(
        id = 30L,
        uri = "content://media/video/1",
        kind = "media",
        refreshable = false,
        presentCategories = setOf(2)
    )

    val all = listOf(xtreamLive, xtreamMovies, xtreamSeries, liveOnlyM3u, mixedM3u, localMedia)

    // 1. Active tab refreshes only sources belonging to that tab
    check(SyncPlanning.selectRefreshIds(all, categoryCode = 3, selectedSourceId = null) == listOf(12L, 21L))
    check(SyncPlanning.selectRefreshIds(all, categoryCode = 2, selectedSourceId = null) == listOf(11L, 21L))
    check(SyncPlanning.selectRefreshIds(all, categoryCode = 1, selectedSourceId = null) == listOf(10L, 20L, 21L))
    check(SyncPlanning.selectRefreshIds(all, categoryCode = 0, selectedSourceId = null) == listOf(10L, 11L, 12L, 20L, 21L))

    // 2. Selected Xtream source remaps seamlessly to sibling section when user changes tab
    check(SyncPlanning.remapSelectedSourceForCategory(all, currentSourceId = 10L, newCategoryCode = 3) == 12L)
    check(SyncPlanning.remapSelectedSourceForCategory(all, currentSourceId = 12L, newCategoryCode = 2) == 11L)
    check(SyncPlanning.selectRefreshIds(all, categoryCode = 3, selectedSourceId = 10L) == listOf(12L))

    // 3. Fallback on empty tab never refreshes unrelated Xtream sections, only untyped playlists
    check(
        SyncPlanning.selectRefreshIds(
            listOf(xtreamLive, liveOnlyM3u),
            categoryCode = 3,
            selectedSourceId = null
        ) == listOf(20L)
    )
    check(
        SyncPlanning.selectRefreshIds(
            listOf(xtreamLive, xtreamMovies),
            categoryCode = 3,
            selectedSourceId = null
        ).isEmpty()
    )

    // 4. SyncProgressTracker emits monotonically non-decreasing percentages from 0% to 100%
    val emitted = mutableListOf<Int>()
    val tracker = SyncProgressTracker(totalSources = 2) { _, pct, _ ->
        emitted.add(pct)
    }
    tracker.startSource(0)
    tracker.updateSource(0, SyncStages.mainDownloadProgress(512, 1024, hasGroups = true))
    tracker.updateSource(0, SyncStages.groupDownloadProgress(100, 100))
    tracker.updateSource(0, SyncStages.parseProgress(500, 1000))
    // Out-of-order smaller fraction is ignored
    tracker.updateSource(0, 0.10f)
    tracker.completeSource(0)
    tracker.startSource(1)
    tracker.updateSource(1, SyncStages.mainDownloadProgress(4 * 1024 * 1024L, -1L, hasGroups = false))
    tracker.completeSource(1)

    check(emitted.first() == 0)
    check(emitted.last() == 100)
    for (i in 1 until emitted.size) {
        check(emitted[i] >= emitted[i - 1]) { "Non-monotonic progress: $emitted" }
    }
}
