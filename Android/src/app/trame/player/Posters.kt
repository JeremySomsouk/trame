package app.trame.player

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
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
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal class Posters {
    private data class Key(val url: String, val maxPixelSize: Int)

    @Volatile private var memoryCache: LruCache<Key, Bitmap>? = null
    @Volatile private var diskDir: File? = null
    private val diskWrites = AtomicInteger(0)
    private val trimmer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "trame-poster-trim").apply { isDaemon = true }
    }
    private val lifoQueue = object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable): Boolean = offerFirst(e)
    }
    private val workers = ThreadPoolExecutor(3, 3, 60L, TimeUnit.SECONDS, lifoQueue).apply {
        allowCoreThreadTimeOut(true)
    }
    private val main = Handler(Looper.getMainLooper())
    private class Request(val key: Key) { var future: Future<*>? = null }
    private val pending = mutableMapOf<ImageView, Request>()

    private fun cache(context: Context): LruCache<Key, Bitmap> {
        memoryCache?.let { return it }
        synchronized(this) {
            memoryCache?.let { return it }
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memClassMb = am?.memoryClass ?: 64
            val bytes = (memClassMb.toLong() * 1024L * 1024L / 8L)
                .coerceIn(12L * 1024L * 1024L, 64L * 1024L * 1024L)
                .toInt()
            return object : LruCache<Key, Bitmap>(bytes) {
                override fun sizeOf(key: Key, value: Bitmap) = value.allocationByteCount.coerceAtLeast(1)
            }.also { memoryCache = it }
        }
    }

    private fun postersDir(context: Context): File {
        diskDir?.let { return it }
        synchronized(this) {
            diskDir?.let { return it }
            val dir = File(context.cacheDir, "posters")
            if (!dir.exists()) dir.mkdirs()
            diskDir = dir
            trimmer.execute { trimDiskCache(dir, DISK_LIMIT_BYTES) }
            return dir
        }
    }

    fun cancel(view: ImageView) {
        pending.remove(view)?.future?.cancel(true)
        view.animate().cancel()
        view.alpha = 1f
    }

    fun cancelAll() {
        pending.values.forEach { it.future?.cancel(true) }
        pending.clear()
    }

    fun close() {
        cancelAll()
        workers.shutdownNow()
        trimmer.shutdownNow()
    }

    fun bind(view: ImageView, url: String?, maxPixelSize: Int = 384, fit: Boolean = false) {
        val key = url?.let { Key(it, maxPixelSize) }
        if (key != null && pending[view]?.key == key) return
        cancel(view)
        if (key == null) return
        val appContext = view.context.applicationContext
        val mem = cache(appContext)
        mem.get(key)?.let { show(view, it, animate = false, fit = fit); return }
        val request = Request(key)
        pending[view] = request
        request.future = workers.submit {
            if (Thread.currentThread().isInterrupted) return@submit
            val bitmap = try {
                mem.get(key) ?: loadOrDownload(key, postersDir(appContext))
            } catch (_: Exception) {
                null
            }
            if (Thread.currentThread().isInterrupted) return@submit
            main.post {
                if (pending[view] !== request) return@post
                pending.remove(view)
                if (bitmap != null) {
                    mem.put(key, bitmap)
                    show(view, bitmap, animate = true, fit = fit)
                }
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

    private fun loadOrDownload(key: Key, directory: File): Bitmap? {
        val hash = sha256Hex(key.url)
        val cachedFile = File(directory, "$hash.img")
        if (cachedFile.isFile && cachedFile.length() > 0L) {
            cachedFile.setLastModified(System.currentTimeMillis())
            decodeFile(cachedFile, key.maxPixelSize)?.let { return it }
            cachedFile.delete()
        }
        val tempFile = File(directory, "$hash.tmp.${Thread.currentThread().id}")
        return try {
            if (!fetch(URL(key.url), tempFile)) return null
            val bitmap = decodeFile(tempFile, key.maxPixelSize) ?: return null
            if (!tempFile.renameTo(cachedFile)) {
                cachedFile.delete()
                tempFile.renameTo(cachedFile)
            }
            if (diskWrites.incrementAndGet() % 40 == 0) {
                trimmer.execute { trimDiskCache(directory, DISK_LIMIT_BYTES) }
            }
            bitmap
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private fun decodeFile(file: File, maxPixelSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            inSampleSize = 1
        }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize > maxPixelSize) {
            bounds.inSampleSize *= 2
        }
        val hwOptions = BitmapFactory.Options().apply {
            inSampleSize = bounds.inSampleSize
            inPreferredConfig = Bitmap.Config.HARDWARE
        }
        return runCatching { BitmapFactory.decodeFile(file.path, hwOptions) }.getOrNull()
            ?: runCatching {
                BitmapFactory.decodeFile(
                    file.path,
                    BitmapFactory.Options().apply {
                        inSampleSize = bounds.inSampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                )
            }.getOrNull()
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
                connection.setRequestProperty("User-Agent", "Trame/0.8")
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
            } finally {
                connection.disconnect()
            }
        }
        return false
    }

    private fun trimDiskCache(dir: File, maxBytes: Long) {
        runCatching {
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".img") } ?: return
            var total = 0L
            for (f in files) total += f.length()
            if (total <= maxBytes) return
            files.sortBy { it.lastModified() }
            for (f in files) {
                if (total <= maxBytes) break
                val len = f.length()
                if (f.delete()) total -= len
            }
        }
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        val hex = "0123456789abcdef"
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            chars[i * 2] = hex[b ushr 4]
            chars[i * 2 + 1] = hex[b and 0x0F]
        }
        return String(chars)
    }

    private companion object {
        const val DISK_LIMIT_BYTES = 150L * 1024L * 1024L
    }
}
