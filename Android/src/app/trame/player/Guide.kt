package app.trame.player

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.util.Xml
import android.view.Gravity
import android.view.View
import android.widget.*
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

internal object XmlGuide {
    fun read(input: InputStream, emit: (String, EpgProgram) -> Unit): GuideNames {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(input, null)
        val names = GuideNames()
        val ids = mutableSetOf<String>()
        val format = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply { isLenient = false }
        fun time(key: String): Long {
            val raw = parser.getAttributeValue(null, key) ?: return 0
            return runCatching { format.parse(if (raw.length == 14) "$raw +0000" else raw)?.time }.getOrNull() ?: 0
        }
        val now = System.currentTimeMillis()
        var channel = ""
        var start = 0L
        var end = 0L
        var title = ""
        var count = 0
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "channel" -> channel = parser.getAttributeValue(null, "id").orEmpty().trim()
                    "display-name" -> names.add(channel, parser.nextText().trim().take(1024))
                    "programme" -> {
                        channel = parser.getAttributeValue(null, "channel").orEmpty().trim()
                        start = time("start")
                        end = time("stop")
                        title = ""
                    }
                    "title" -> if (title.isEmpty()) title = parser.nextText().trim().take(1024)
                }
                XmlPullParser.END_TAG -> if (parser.name == "programme" && channel.isNotEmpty() &&
                    title.isNotEmpty() && start > 0 && end > start && end > now - 86400000L && start < now + 604800000L) {
                    require(++count <= 250000)
                    if (ids.add(channel)) names.add(channel, channel)
                    emit(channel, EpgProgram(title, null, start, end))
                }
            }
        }
        require(count > 0)
        return names
    }
}

internal fun Activity.showGuide(
    library: Library, workers: ExecutorService, importFile: () -> Unit,
    play: (Title, String?) -> Unit
) {
    val context = this
    val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
    val clock = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
    val root = column().apply { setBackgroundColor(ink); pad(12, 12) }
    val toolbar = row()
    val pages = row()
    val body = column()
    var offset = 0
    var anchor = System.currentTimeMillis() / 1800000 * 1800000
    val width = (resources.displayMetrics.widthPixels - dp(32)).coerceAtLeast(dp(240))
    val channelWidth = (width / 3).coerceAtMost(dp(200))
    val scale = (width - channelWidth) / 7200000.0
    val cache = mutableMapOf<String, List<EpgProgram>>()
    var worker: Future<*>? = null
    var revision = 0
    val heading = label("", 14f, paper, bold = true)
    val dialog = android.app.Dialog(this)
    dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    fun button(text: String, action: () -> Unit) = Button(context).apply {
        this.text = text
        isAllCaps = false
        textSize = 13f
        setTextColor(paper)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF),
            android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF242429.toInt())
                cornerRadius = context.dp(6).toFloat()
                setStroke(context.dp(1), ink)
            }, null)
        tvFocusRing(6, 1.01f)
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
        minWidth = 0
        minimumWidth = 0
        pad(4, 0)
        setOnClickListener { action() }
    }

    fun details(channel: Title, entry: EpgProgram) {
        val info = AlertDialog.Builder(context).setTitle(entry.title)
            .setMessage(date.format(Date(entry.startMs)) + " – " + clock.format(Date(entry.endMs)))
            .setNegativeButton(tr("Fermer"), null)
            .setPositiveButton(tr("Direct")) { _, _ -> dialog.dismiss(); play(channel, null) }
        if (entry.startMs > System.currentTimeMillis()) {
            info.setNeutralButton(tr("Rappel")) { _, _ ->
                val request = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, entry.title)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, entry.startMs)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, entry.endMs)
                    .putExtra(CalendarContract.Events.HAS_ALARM, true)
                if (runCatching { startActivity(request) }.isFailure) {
                    Toast.makeText(context, tr("Calendrier indisponible"), Toast.LENGTH_LONG).show()
                }
            }
        } else if (entry.archive && entry.endMs <= System.currentTimeMillis()) {
            info.setNeutralButton(tr("Replay")) { _, _ ->
                workers.execute {
                    val url = runCatching {
                        val original = Uri.parse(library.resolveUrl(channel.url))
                        val path = original.encodedPath.orEmpty()
                        require(path.contains("/live/"))
                        val stamp = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).format(Date(entry.startMs))
                        val length = (entry.endMs - entry.startMs + 59999) / 60000
                        val id = path.substringAfterLast('/').substringBefore('.').toLong()
                        original.buildUpon().encodedPath(path.substringBeforeLast('/').replace("/live/", "/timeshift/") +
                            "/$length/$stamp/$id.ts").build().toString()
                    }.getOrNull()
                    runOnUiThread {
                        if (dialog.isShowing && url != null) { dialog.dismiss(); play(channel, url) }
                        else if (dialog.isShowing) Toast.makeText(context, tr("Lecture impossible"), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        info.show()
    }

    fun paint(line: FrameLayout, channel: Title, programs: List<EpgProgram>) {
        line.removeAllViews()
        for (entry in programs) {
            if (entry.endMs <= anchor || entry.startMs >= anchor + 7200000 || entry.endMs <= entry.startMs) continue
            val left = ((entry.startMs - anchor).coerceAtLeast(0) * scale).toInt()
            val right = ((entry.endMs - anchor).coerceAtMost(7200000) * scale).toInt()
            if (right - left < dp(14)) continue
            line.addView(button(entry.title) { details(channel, entry) }, FrameLayout.LayoutParams(
                (right - left).coerceAtLeast(1), dp(48)).apply { leftMargin = left })
        }
        if (line.childCount == 0) line.addView(label("—", 13f, muted))
    }

    fun load() {
        val generation = ++revision
        val first = offset
        worker?.cancel(true)
        body.removeAllViews()
        heading.text = date.format(Date(anchor))
        worker = workers.submit {
            val channels = runCatching { library.guideChannels(first) }.getOrNull()
            runOnUiThread {
                if (!dialog.isShowing || generation != revision) return@runOnUiThread
                pages.getChildAt(0).isEnabled = first > 0
                pages.getChildAt(2).isEnabled = (channels?.size ?: 0) > 10
                if (channels.isNullOrEmpty()) {
                    body.addView(label(tr(if (channels == null) "Impossible de lire la bibliothèque." else "Aucun titre"), 14f, paper))
                    return@runOnUiThread
                }
                val pending = mutableListOf<Pair<Title, FrameLayout>>()
                val ruler = row()
                ruler.addView(View(context), channelWidth, dp(26))
                for (i in 0..3) ruler.addView(label(clock.format(Date(anchor + i * 1800000)), 11f, muted), weight())
                body.addView(ruler)
                for (channel in channels.take(10)) {
                    val line = row()
                    line.addView(button(channel.name) { dialog.dismiss(); play(channel, null) }, channelWidth, dp(48))
                    val timeline = FrameLayout(context)
                    line.addView(timeline, width - channelWidth, dp(48))
                    body.addView(line)
                    val entries = cache[channel.url]
                    if (entries != null) paint(timeline, channel, entries) else pending.add(channel to timeline)
                }
                worker = workers.submit {
                    for ((channel, line) in pending) {
                        if (Thread.currentThread().isInterrupted) break
                        val programs = runCatching {
                            val login = if (channel.xtream) library.sourceLoginForUrl(channel.url) else null
                            val url = login?.let { TitleInfo.shortEpgUrl(it, channel.url, 48) }
                            val remote = url?.let { runCatching { Catalog.guide(context, it) }.getOrNull() }
                            remote?.takeIf { it.isNotEmpty() } ?: library.xmlPrograms(channel.url, channel.name)
                        }.getOrDefault(emptyList())
                        runOnUiThread {
                            if (generation == revision && dialog.isShowing) {
                                if (programs.isNotEmpty()) cache[channel.url] = programs
                                paint(line, channel, programs)
                            }
                        }
                    }
                }
            }
        }
    }
    toolbar.addView(button("−2 h") { anchor -= 7200000; load() }, dp(60), dp(48))
    toolbar.addView(heading.apply { gravity = Gravity.CENTER }, weight())
    toolbar.addView(button("+2 h") { anchor += 7200000; load() }, dp(60), dp(48))
    pages.addView(button("↑") { offset = (offset - 10).coerceAtLeast(0); load() }.apply { contentDescription = tr("Précédent") }, weight())
    pages.addView(button("XMLTV…") { dialog.dismiss(); importFile() }, weight())
    pages.addView(button("↓") { offset += 10; load() }.apply { contentDescription = tr("Suivant") }, weight())
    pages.addView(button(tr("Fermer")) { dialog.dismiss() }, weight())
    root.addView(toolbar)
    root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
    root.addView(pages)
    dialog.setContentView(root)
    dialog.setOnDismissListener { revision++; worker?.cancel(true) }
    dialog.show()
    dialog.window?.apply { setBackgroundDrawableResource(android.R.color.transparent); setLayout(-1, -1) }
    load()
}
