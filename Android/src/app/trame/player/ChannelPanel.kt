package app.trame.player

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.Date
import java.util.concurrent.ExecutorService

internal data class ChannelActivity(val favorite: Boolean, val played: Long)

internal fun Activity.channelPanel(
    urls: List<String>, names: List<String>, current: Int, schedule: List<EpgProgram>,
    worker: ExecutorService, select: (Int) -> Unit
): Dialog {
    val now = System.currentTimeMillis()
    var slot = 0
    var filter = 0
    var activity = emptyMap<String, ChannelActivity>()
    val all = names.indices.filter { it < urls.size }
    var shown = all
    var programmes = mapOf(current to schedule)
    val format = android.text.format.DateFormat.getTimeFormat(this)
    val list = ListView(this).apply {
        divider = ColorDrawable(0x20ffffff)
        dividerHeight = dp(1)
        selector = shape(0x38ff967a, 10).apply { setStroke(dp(2), coral) }
    }
    val time = label("", 14f, paper, true).apply { gravity = Gravity.CENTER }
    val later = label("", 14f, muted, true).apply { gravity = Gravity.CENTER }
    val empty = label("", 14f, muted).apply { gravity = Gravity.CENTER }
    fun columnText(weight: Float, primary: Boolean) = label("", if (primary) 15f else 13f, paper, primary).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        pad(5, 6)
        layoutParams = LinearLayout.LayoutParams(0, -2, weight)
    }
    val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = names[shown[position]]
        override fun getItemId(position: Int) = shown[position].toLong()
        override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
            val i = shown[position]
            val row = convert as? LinearLayout ?: row().apply {
                minimumHeight = dp(62)
                addView(columnText(1.2f, true))
                addView(columnText(1f, false))
                addView(columnText(1f, false))
            }
            val (left, right) = programmes[i].orEmpty().guideSlots(now + slot * GUIDE_SLOT)
            val star = if (activity[urls[i]]?.favorite == true) "★ " else ""
            (row.getChildAt(0) as TextView).apply {
                text = star + names[i]
                setTextColor(if (i == current) coral else paper)
            }
            (row.getChildAt(1) as TextView).text = left
            (row.getChildAt(2) as TextView).apply { text = right; setTextColor(muted) }
            return row
        }
    }
    list.adapter = adapter
    val buttons = listOf("Chaînes", "Favoris", "Récents").map { name ->
        action(tr(name)) {}.apply { pad(3, 0); textSize = 13f }
    }
    fun refresh(reset: Boolean) {
        shown = when (filter) {
            1 -> all.filter { activity[urls[it]]?.favorite == true }
            2 -> all.filter { (activity[urls[it]]?.played ?: 0L) > 0L }.sortedByDescending { activity[urls[it]]?.played }
            else -> all
        }
        buttons.forEachIndexed { index, b -> b.setTextColor(if (filter == index) coral else paper) }
        empty.text = tr(if (filter == 1) "Aucun favori" else "Aucun résultat")
        empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        val start = now + slot * GUIDE_SLOT
        time.text = format.format(Date(start))
        later.text = format.format(Date(start + GUIDE_SLOT))
        adapter.notifyDataSetChanged()
        if (reset) list.setSelection(shown.indexOf(current).coerceAtLeast(0))
    }
    fun move(delta: Int) {
        slot = (slot + delta).coerceIn(0, 46)
        refresh(false)
    }
    val dialog = playerPanel(tr("Chaînes")) { dlg ->
        addView(row().apply {
            pad(10, 4)
            buttons.forEachIndexed { i, b ->
                b.setOnClickListener { filter = i; refresh(true) }
                addView(b, weight())
            }
        })
        addView(row().apply {
            pad(10, 0)
            addView(action("‹") { move(-1) }.apply { contentDescription = "−30 min" }, dp(48), dp(48))
            addView(label(tr("Guide TV") + "   ±30 min", 13f, muted).apply { gravity = Gravity.CENTER }, weight())
            addView(action("›") { move(1) }.apply { contentDescription = "+30 min" }, dp(48), dp(48))
        })
        addView(row().apply {
            pad(10, 4)
            addView(label(tr("Chaînes"), 14f, muted, true).apply { pad(5, 0) }, LinearLayout.LayoutParams(0, -2, 1.2f))
            addView(time, weight())
            addView(later, weight())
        })
        addView(empty)
        addView(list, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dp(10), 0, dp(10), dp(12)) })
        list.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_DPAD_LEFT && key != KeyEvent.KEYCODE_DPAD_RIGHT) false
            else {
                if (event.action == KeyEvent.ACTION_DOWN) move(if (key == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
                true
            }
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            val i = shown[pos]
            dlg.dismiss()
            if (i != current) select(i)
        }
    }
    refresh(true)
    dialog.setOnShowListener {
        list.post { list.requestFocus(); list.setSelection(shown.indexOf(current).coerceAtLeast(0)) }
        val task = worker.submit {
            val db = Library.open(applicationContext)
            val states = db.channelActivity(urls)
            runOnUiThread { if (dialog.isShowing) { activity = states; refresh(false) } }
            val data = mutableMapOf<Int, List<EpgProgram>>()
            for (i in all) {
                if (Thread.currentThread().isInterrupted) return@submit
                data[i] = if (i == current && schedule.isNotEmpty()) schedule
                    else db.xmlPrograms(urls[i], names[i]).filter { it.endMs > now && it.startMs < now + 24 * 3600000L }
            }
            runOnUiThread { if (dialog.isShowing) { programmes = data; refresh(false) } }
        }
        dialog.setOnDismissListener { task.cancel(true) }
    }
    return dialog
}
