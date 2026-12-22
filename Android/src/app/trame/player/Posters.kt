package app.trame.player

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Future
import java.util.concurrent.Executors

internal class Posters {
    private data class Key(val url: String, val maxPixelSize: Int)
    private val cache = object : LruCache<Key, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Bitmap) = value.byteCount
    }
    private val workers = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private class Request(val key: Key) { var future: Future<*>? = null }
    private val pending = mutableMapOf<ImageView, Request>()

    fun cancel(view: ImageView) {
        pending.remove(view)?.future?.cancel(true)
        view.animate().cancel()
        view.alpha = 1f
    }

    fun cancelAll() {
        pending.values.forEach { it.future?.cancel(true) }
        pending.clear()
    }

    fun close() { cancelAll(); workers.shutdownNow() }

    fun bind(view: ImageView, url: String?, maxPixelSize: Int = 384, fit: Boolean = false) {
        val key = url?.let { Key(it, maxPixelSize) }
        if (key != null && pending[view]?.key == key) return
        cancel(view)
        if (key == null) return
        cache.get(key)?.let { show(view, it, animate = false, fit = fit); return }
        val request = Request(key)
        val context = view.context.applicationContext
        pending[view] = request
        request.future = workers.submit {
            val bitmap = try { cache.get(key) ?: download(key, context.cacheDir) } catch (_: Exception) { null }
            if (Thread.currentThread().isInterrupted) return@submit
            main.post {
                if (pending[view] !== request) return@post
                pending.remove(view)
                if (bitmap != null) { cache.put(key, bitmap); show(view, bitmap, animate = true, fit = fit) }
            }
        }
    }

    private fun show(view: ImageView, bitmap: Bitmap, animate: Boolean, fit: Boolean) {
        view.animate().cancel()
        view.imageTintList = null
        if (fit) {
            val p = view.context.dp(6)
            view.setPadding(p, view.context.dp(4), p, view.context.dp(4))
            view.scaleType = ImageView.ScaleType.FIT_CENTER
        } else {
            view.setPadding(0, 0, 0, 0)
            view.scaleType = ImageView.ScaleType.CENTER_CROP
        }
        view.setImageBitmap(bitmap)
        if (animate && ValueAnimator.areAnimatorsEnabled()) {
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(160L).setInterpolator(DecelerateInterpolator()).start()
        } else {
            view.alpha = 1f
        }
    }

    private fun download(key: Key, directory: File): Bitmap? {
        val file = File.createTempFile("poster-", null, directory)
        return try {
            if (!fetch(URL(key.url), file)) return null
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
            BitmapFactory.decodeFile(file.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return null
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > key.maxPixelSize) {
                options.inSampleSize *= 2
            }
            options.inJustDecodeBounds = false
            BitmapFactory.decodeFile(file.path, options)
        } finally { file.delete() }
    }

    private fun fetch(address: URL, file: File): Boolean {
        val limit = 12 * 1024 * 1024
        var url = address
        repeat(6) {
            if (Thread.currentThread().isInterrupted || url.protocol !in listOf("http", "https")) return false
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 8000
                connection.readTimeout = 10000
                connection.instanceFollowRedirects = false
                val status = connection.responseCode
                if (status in listOf(301, 302, 303, 307, 308)) {
                    url = URL(url, connection.getHeaderField("Location") ?: return false)
                    return@repeat
                }
                if (status != 200 || connection.contentLengthLong > limit) return false
                val chunk = ByteArray(16 * 1024)
                var size = 0
                connection.inputStream.use { input ->
                    file.outputStream().use { output ->
                        while (!Thread.currentThread().isInterrupted) {
                            val count = input.read(chunk)
                            if (count < 0) return true
                            if (count > limit - size) return false
                            output.write(chunk, 0, count)
                            size += count
                        }
                    }
                }
                return false
            } finally { connection.disconnect() }
        }
        return false
    }
}
