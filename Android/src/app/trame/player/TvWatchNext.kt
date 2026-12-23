package app.trame.player

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract.WatchNextPrograms
import java.util.concurrent.Executors

/**
 * Publishes in-progress titles from Trame's library into Android TV's system
 * "Watch Next" / Continue Watching launcher row.
 * All ContentResolver interactions are guarded because non-TV devices or custom
 * ROMs may lack `com.android.providers.tv`.
 */
internal object TvWatchNext {
    const val ACTION_WATCH_NEXT = "app.trame.player.WATCH_NEXT"
    const val EXTRA_WATCH_URL = "watchUrl"
    private const val MAX_ITEMS = 10

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "trame-watch-next").apply { isDaemon = true }
    }

    fun syncAsync(context: Context) {
        if (!context.isTv()) return
        val appContext = context.applicationContext
        worker.execute {
            runCatching { sync(appContext) }
        }
    }

    private fun sync(context: Context) {
        val resolver = context.contentResolver
        val lib = Library.open(context)
        val items = lib.home().continueWatching.take(MAX_ITEMS)
        val existing = mutableMapOf<String, Long>()
        resolver.query(
            WatchNextPrograms.CONTENT_URI,
            arrayOf(WatchNextPrograms._ID, WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val key = if (cursor.isNull(1)) null else cursor.getString(1)
                if (!key.isNullOrEmpty()) {
                    existing[key] = id
                }
            }
        }

        val activeKeys = mutableSetOf<String>()
        val now = System.currentTimeMillis()
        for ((index, item) in items.withIndex()) {
            val logicalUrl = XtreamUrl.redact(item.url)
            activeKeys.add(logicalUrl)
            val progress = lib.rawProgress(logicalUrl)
            val launchIntent = Intent(context, MainActivity::class.java)
                .setAction(ACTION_WATCH_NEXT)
                .putExtra(EXTRA_WATCH_URL, logicalUrl)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val values = ContentValues().apply {
                put(WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, logicalUrl)
                put(
                    WatchNextPrograms.COLUMN_TYPE,
                    if (item.episodes || item.category == Category.SERIES) {
                        WatchNextPrograms.TYPE_TV_SERIES
                    } else {
                        WatchNextPrograms.TYPE_MOVIE
                    }
                )
                put(WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                put(WatchNextPrograms.COLUMN_TITLE, item.name)
                put(WatchNextPrograms.COLUMN_SHORT_DESCRIPTION, item.plot ?: item.subtitle)
                if (!item.poster.isNullOrBlank()) {
                    put(WatchNextPrograms.COLUMN_POSTER_ART_URI, item.poster)
                    put(WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, WatchNextPrograms.ASPECT_RATIO_2_3)
                }
                if (progress != null) {
                    put(WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, progress.first.toInt())
                    put(WatchNextPrograms.COLUMN_DURATION_MILLIS, progress.second.toInt())
                }
                put(WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, now - index * 1000L)
                put(WatchNextPrograms.COLUMN_INTENT_URI, launchIntent.toUri(Intent.URI_INTENT_SCHEME))
                put(WatchNextPrograms.COLUMN_BROWSABLE, 1)
            }
            val existingId = existing[logicalUrl]
            if (existingId != null) {
                resolver.update(ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, existingId), values, null, null)
            } else {
                resolver.insert(WatchNextPrograms.CONTENT_URI, values)
            }
        }

        for ((key, id) in existing) {
            if (key !in activeKeys) {
                resolver.delete(ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, id), null, null)
            }
        }
    }
}
