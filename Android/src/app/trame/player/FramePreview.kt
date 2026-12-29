package app.trame.player

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import java.util.concurrent.Executors

/** Never open a second connection to a provider. Decode only local, seekable media. */
internal class FramePreview(context: Context) {
    val image = ImageView(context).apply {
        visibility = View.GONE
        background = context.shape(ink, 12)
        clipToOutline = true
        elevation = context.dp(6).toFloat()
    }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var generation = 0
    private var busy = false
    private var queued: Pair<Uri, Int>? = null
    private var failed: Uri? = null
    private val hide = Runnable { clear() }
    private val decode = Runnable { load() }

    fun request(uri: Uri, ms: Int) {
        if (android.os.Build.VERSION.SDK_INT < 27 || uri.scheme !in listOf("file", "content", "android.resource") || failed == uri) return
        val schedule = queued == null && !busy
        queued = uri to ms
        main.removeCallbacks(hide)
        main.postDelayed(hide, 1050)
        if (schedule) main.postDelayed(decode, 90)
    }

    private fun load() {
        val (uri, ms) = queued ?: return
        queued = null
        busy = true
        val ticket = generation
        val app = image.context.applicationContext
        worker.execute {
            val bitmap = runCatching {
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(app, uri)
                    reader.getScaledFrameAtTime(ms * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 352, 198)
                } finally { reader.release() }
            }.getOrNull()
            main.post {
                busy = false
                if (ticket == generation && !worker.isShutdown) {
                    if (bitmap == null) failed = uri else {
                        image.setImageBitmap(bitmap)
                        image.visibility = View.VISIBLE
                    }
                }
                if (queued != null && !worker.isShutdown) load()
            }
        }
    }

    fun clear() {
        generation++
        queued = null
        main.removeCallbacks(hide)
        main.removeCallbacks(decode)
        image.visibility = View.GONE
        image.setImageDrawable(null)
    }

    fun close() { clear(); worker.shutdownNow() }
}
