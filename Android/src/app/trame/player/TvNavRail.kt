package app.trame.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

internal class TvNavRail(
    context: Context,
    private val onSearch: () -> Unit,
    private val onSelectPage: (Page) -> Unit,
    private val onSelectCategory: (Category) -> Unit,
    private val onSettings: () -> Unit,
    private val onNavigateRight: (String) -> Boolean = { false }
) : LinearLayout(context) {
    private data class Entry(
        val key: String,
        val idleIcon: Int,
        val activeIcon: Int,
        val row: LinearLayout,
        val icon: ImageView,
        val label: TextView
    )

    private val entries = mutableListOf<Entry>()
    private val searchEntry: Entry
    private val settingsEntry: Entry
    private var selectedKey = "HOME"

    init {
        orientation = VERTICAL
        val border = GradientDrawable().apply {
            setColor(0x18FFFFFF)
        }
        val fill = GradientDrawable().apply {
            setColor(0xFF14151A.toInt())
        }
        background = LayerDrawable(arrayOf(fill, border)).apply {
            setLayerInset(1, 0, 0, 0, 0)
            setLayerGravity(1, Gravity.END or Gravity.FILL_VERTICAL)
            setLayerWidth(1, context.dp(1).coerceAtLeast(1))
        }
        setPadding(context.dp(24), context.dp(20), context.dp(14), context.dp(20))
        clipChildren = false
        clipToPadding = false

        val brandRow = context.row().apply {
            setPadding(context.dp(8), context.dp(2), context.dp(8), context.dp(14))
            val brandMark = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    setColor(panel)
                    cornerRadius = context.dp(9).toFloat()
                    setStroke(context.dp(1).coerceAtLeast(1), 0x26FFFFFF)
                }
                clipToOutline = true
                addView(ImageView(context).apply {
                    setImageResource(R.drawable.trame)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(-1, -1))
            }
            addView(brandMark, context.dp(32), context.dp(32))
            addView(context.label("Trame", 20f, paper, bold = true).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                letterSpacing = -0.04f
                setPadding(context.dp(10), 0, 0, 0)
            })
        }
        addView(brandRow, LayoutParams(-1, -2))

        fun addNavItem(
            key: String,
            text: String,
            idleIcon: Int,
            activeIcon: Int,
            onClick: () -> Unit
        ): Entry {
            val iconView = ImageView(context).apply {
                setImageResource(idleIcon)
                imageTintList = ColorStateList.valueOf(0xB8F6F3F0.toInt())
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val labelView = context.label(text, 14.5f, 0xCCF6F3F0.toInt()).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(context.dp(12), 0, 0, 0)
            }
            val rowView = context.row().apply {
                id = View.generateViewId()
                minimumHeight = context.dp(42)
                pad(12, 6)
                isClickable = true
                isFocusable = true
                tvFocusRing(12, 1.03f)
                setOnClickListener { onClick() }
                setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        onNavigateRight(key)
                    } else false
                }
                addView(iconView, LayoutParams(context.dp(20), context.dp(20)))
                addView(labelView, weight())
            }
            val entry = Entry(key, idleIcon, activeIcon, rowView, iconView, labelView)
            entries.add(entry)
            return entry
        }

        searchEntry = addNavItem("SEARCH", tr("Rechercher"), R.drawable.ic_search, R.drawable.ic_search) {
            onSearch()
        }
        val items = listOf(
            searchEntry,
            addNavItem("HOME", Page.HOME.label, Page.HOME.icon, Page.HOME.activeIcon) {
                onSelectPage(Page.HOME)
            },
            addNavItem("LIBRARY_ALL", Page.LIBRARY.label, Page.LIBRARY.icon, Page.LIBRARY.activeIcon) {
                onSelectCategory(Category.ALL)
            },
            addNavItem("LIBRARY_LIVE", Category.LIVE.label, Category.LIVE.icon, Category.LIVE.activeIcon) {
                onSelectCategory(Category.LIVE)
            },
            addNavItem("LIBRARY_MOVIES", Category.MOVIES.label, Category.MOVIES.icon, Category.MOVIES.activeIcon) {
                onSelectCategory(Category.MOVIES)
            },
            addNavItem("LIBRARY_SERIES", Category.SERIES.label, Category.SERIES.icon, Category.SERIES.activeIcon) {
                onSelectCategory(Category.SERIES)
            },
            addNavItem("FAVORITES", Page.FAVORITES.label, Page.FAVORITES.icon, Page.FAVORITES.activeIcon) {
                onSelectPage(Page.FAVORITES)
            },
            addNavItem("RECENT", Page.RECENT.label, Page.RECENT.icon, Page.RECENT.activeIcon) {
                onSelectPage(Page.RECENT)
            }
        )
        items.forEachIndexed { idx, entry ->
            addView(entry.row, LayoutParams(-1, -2).apply {
                if (idx < items.lastIndex) bottomMargin = context.dp(3)
            })
        }

        addView(View(context), LayoutParams(-1, 0, 1f))

        settingsEntry = addNavItem("SETTINGS", tr("Paramètres"), R.drawable.ic_settings, R.drawable.ic_settings) {
            onSettings()
        }
        addView(settingsEntry.row, LayoutParams(-1, -2))

        for (i in entries.indices) {
            val row = entries[i].row
            row.nextFocusUpId = if (i > 0) entries[i - 1].row.id else row.id
            row.nextFocusDownId = if (i < entries.lastIndex) entries[i + 1].row.id else row.id
        }

        updateSelection(Page.HOME, Category.ALL)
    }

    fun updateSelection(page: Page, category: Category) {
        selectedKey = when (page) {
            Page.HOME -> "HOME"
            Page.FAVORITES -> "FAVORITES"
            Page.RECENT -> "RECENT"
            Page.LIBRARY -> when (category) {
                Category.ALL -> "LIBRARY_ALL"
                Category.LIVE -> "LIBRARY_LIVE"
                Category.MOVIES -> "LIBRARY_MOVIES"
                Category.SERIES -> "LIBRARY_SERIES"
            }
        }
        for (entry in entries) {
            if (entry === settingsEntry || entry === searchEntry) continue
            val active = entry.key == selectedKey
            entry.row.isSelected = active
            entry.icon.setImageResource(if (active) entry.activeIcon else entry.idleIcon)
            entry.icon.imageTintList = ColorStateList.valueOf(if (active) coral else 0xA8F6F3F0.toInt())
            entry.label.setTextColor(if (active) coral else 0xCCF6F3F0.toInt())
            entry.label.typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
            entry.row.background = if (active) {
                context.shape(0x28FF967A, 12).apply {
                    setStroke(context.dp(1).coerceAtLeast(1), 0x48FF967A)
                }
            } else {
                null
            }
        }
    }

    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        if (!hasFocus() && direction == View.FOCUS_LEFT) {
            val active = entries.find { it.key == selectedKey }?.row ?: entries.firstOrNull()?.row
            if (active != null && active.isEnabled && active.visibility == View.VISIBLE) {
                views.add(active)
                return
            }
        }
        super.addFocusables(views, direction, focusableMode)
    }

    fun focusSelected() {
        val target = entries.find { it.key == selectedKey }?.row ?: entries.firstOrNull()?.row ?: return
        target.post { target.requestFocus() }
    }

    fun setSettingsEnabled(enabled: Boolean) {
        settingsEntry.row.isEnabled = enabled
        settingsEntry.row.alpha = if (enabled) 1f else 0.5f
    }
}
