package app.trame.player

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView

internal class NavigationBar(
    context: Context,
    private val onSelect: (Page) -> Unit,
    private val onSelectCategory: (Category) -> Unit = {},
    private val onExitCategory: () -> Unit = {}
) : ViewGroup(context) {
    private val inset = context.dp(4)
    private val backGap = context.dp(4)
    private val backWidth = context.dp(40)
    private val backButton = ImageButton(context).apply {
        setImageResource(R.drawable.ic_back)
        contentDescription = tr("Navigation principale")
        tooltipText = tr("Navigation principale")
        imageTintList = ColorStateList.valueOf(coral)
        scaleType = ImageView.ScaleType.CENTER
        background = RippleDrawable(ColorStateList.valueOf(0x28ffffff), context.shape(0xff302827.toInt(), 18), null)
        visibility = GONE
        setOnClickListener { onExitCategory() }
    }
    private val indicator = View(context).apply {
        background = context.shape(0xff42302b.toInt(), 18)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val tabs = Page.entries.map { page ->
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            isAllCaps = false
            letterSpacing = 0f
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isSingleLine = true
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            gravity = Gravity.CENTER
            contentDescription = page.label
            tooltipText = page.label
            setPadding(context.dp(2), context.dp(5), context.dp(2), context.dp(5))
            compoundDrawablePadding = context.dp(3)
            setCompoundDrawablesWithIntrinsicBounds(0, page.icon, 0, 0)
            background = RippleDrawable(ColorStateList.valueOf(0x28ffffff), null, context.shape(paper, 18))
            setOnClickListener { if (!isSelected) onSelect(page) }
        }
    }
    private var selected: Page? = null
    private var selectedCategory: Category? = null
    private var categoryMode = false
    private var selectedIndex = 0
    private var columns = tabs.size
    private val categoryIcons = intArrayOf(R.drawable.ic_library, R.drawable.ic_live, R.drawable.ic_feature, R.drawable.ic_series)

    init {
        background = context.shape(0xff242429.toInt(), 23).apply {
            setStroke(context.dp(1), 0xff454247.toInt())
        }
        elevation = context.dp(6).toFloat()
        addView(indicator)
        addView(backButton)
        tabs.forEach { addView(it) }
    }

    fun select(page: Page) {
        if (!categoryMode && selected == page) return
        val modeChanged = categoryMode
        categoryMode = false
        selected = page
        selectedCategory = null
        selectedIndex = page.ordinal
        backButton.visibility = GONE
        tabs.forEachIndexed { index, tab ->
            val p = Page.entries[index]
            val active = index == selectedIndex
            tab.isSelected = active
            val color = if (active) coral else muted
            val icon = if (index == Page.FAVORITES.ordinal) {
                if (active) R.drawable.ic_heart_on else R.drawable.ic_heart
            } else p.icon
            tab.setCompoundDrawablesWithIntrinsicBounds(0, icon, 0, 0)
            tab.contentDescription = p.label
            tab.tooltipText = p.label
            tab.setOnClickListener { if (!tab.isSelected) onSelect(p) }
            tab.compoundDrawableTintList = ColorStateList.valueOf(color)
            tab.setTextColor(color)
        }
        requestLayout()
        val animate = isLaidOut && isShown && ValueAnimator.areAnimatorsEnabled()
        if (modeChanged && animate) animateModeSwitch(forward = false)
        placeIndicator(animate)
    }

    fun selectCategory(category: Category) {
        if (categoryMode && selectedCategory == category) return
        val modeChanged = !categoryMode
        categoryMode = true
        selected = null
        selectedCategory = category
        selectedIndex = category.ordinal
        backButton.visibility = VISIBLE
        tabs.forEachIndexed { index, tab ->
            val c = Category.entries[index]
            val active = index == selectedIndex
            tab.isSelected = active
            val color = if (active) coral else muted
            tab.setCompoundDrawablesWithIntrinsicBounds(0, categoryIcons[index], 0, 0)
            tab.contentDescription = c.label
            tab.tooltipText = c.label
            tab.setOnClickListener { if (!tab.isSelected) onSelectCategory(c) }
            tab.compoundDrawableTintList = ColorStateList.valueOf(color)
            tab.setTextColor(color)
        }
        requestLayout()
        val animate = isLaidOut && isShown && ValueAnimator.areAnimatorsEnabled()
        if (modeChanged && animate) animateModeSwitch(forward = true)
        placeIndicator(animate)
    }

    private fun animateModeSwitch(forward: Boolean) {
        val shift = context.dp(12).toFloat() * if (forward) 1f else -1f
        val views: List<View> = if (forward) listOf(backButton) + tabs else tabs
        views.forEach { view ->
            view.animate().cancel()
            view.alpha = 0f
            view.translationX = shift
            view.animate().alpha(1f).translationX(0f).setDuration(200)
                .setInterpolator(DecelerateInterpolator(1.5f)).start()
        }
    }

    private fun placeIndicator(animate: Boolean) {
        val target = tabs[selectedIndex]
        indicator.animate().cancel()
        val x = target.left.toFloat()
        val y = target.top.toFloat()
        if (animate) {
            indicator.animate().translationX(x).translationY(y).setDuration(220)
                .setInterpolator(DecelerateInterpolator(1.5f)).start()
        } else {
            indicator.translationX = x
            indicator.translationY = y
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = minOf(MeasureSpec.getSize(widthSpec), context.dp(448))
        val fullTrack = (width - 2 * inset).coerceAtLeast(0)
        val backSlot = if (categoryMode) backWidth + backGap else 0
        val track = (fullTrack - backSlot).coerceAtLeast(0)
        val shortest = tabs.indices.maxOf { i ->
            val tab = tabs[i]
            val compact = if (categoryMode) Category.entries[i].label else Page.entries[i].compactLabel
            tab.paint.measureText(compact) + tab.paddingLeft + tab.paddingRight
        }
        columns = if (track / tabs.size < maxOf(shortest, context.dp(48).toFloat())) 2 else tabs.size
        val cell = track / columns
        var height = context.dp(56)
        tabs.forEachIndexed { index, tab ->
            val caption = if (categoryMode) {
                Category.entries[index].label
            } else {
                val page = Page.entries[index]
                if (tab.paint.measureText(page.label) + tab.paddingLeft + tab.paddingRight <= cell)
                    page.label else page.compactLabel
            }
            if (tab.text != caption) tab.text = caption
            tab.measure(MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            height = maxOf(height, tab.measuredHeight)
        }
        val rows = tabs.size / columns
        val exactHeight = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        val exactWidth = MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY)
        tabs.forEach { it.measure(exactWidth, exactHeight) }
        indicator.measure(exactWidth, exactHeight)
        if (categoryMode) {
            backButton.measure(
                MeasureSpec.makeMeasureSpec(backWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height * rows, MeasureSpec.EXACTLY)
            )
        }
        setMeasuredDimension(width, height * rows + 2 * inset)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = indicator.measuredWidth
        val h = indicator.measuredHeight
        val target = tabs[selectedIndex]
        val oldLeft = target.left
        val oldTop = target.top
        indicator.layout(0, 0, w, h)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val backSlot = if (categoryMode) backWidth + backGap else 0
        if (categoryMode) {
            val bx = if (rtl) (right - left) - inset - backWidth else inset
            backButton.layout(bx, inset, bx + backWidth, inset + backButton.measuredHeight)
        }
        val tabStart = if (rtl) inset else inset + backSlot
        tabs.forEachIndexed { i, tab ->
            val column = if (rtl) columns - 1 - i % columns else i % columns
            val x = tabStart + column * w
            val y = inset + (i / columns) * h
            tab.layout(x, y, x + w, y + h)
        }
        if (changed || target.left != oldLeft || target.top != oldTop) placeIndicator(false)
    }
}
