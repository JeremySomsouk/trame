package app.trame.player

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import kotlin.math.roundToInt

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
        background = RippleDrawable(
            ColorStateList.valueOf(0x40ffffff),
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x46ff967a, 0x24ff7857)
            ).apply {
                cornerRadius = context.dp(22).toFloat()
                setStroke(context.dp(1), 0x68ff967a)
            },
            null
        )
        tactilePress()
        visibility = GONE
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onExitCategory()
        }
    }
    private val indicator = View(context).apply {
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x52ff967a, 0x28ff7857)
        ).apply {
            cornerRadius = context.dp(22).toFloat()
            setStroke(context.dp(1), 0x78ff967a)
        }
        pivotX = 0f
        pivotY = 0f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val accentPill = View(context).apply {
        background = context.shape(coral, 2)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun tabRipple() = RippleDrawable(ColorStateList.valueOf(0x28ffffff), null, context.shape(paper, 18))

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
            background = tabRipple()
            setOnClickListener {
                if (!isSelected) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSelect(page)
                }
            }
        }
    }
    private var selected: Page? = null
    private var selectedCategory: Category? = null
    private var categoryMode = false
    private var selectedIndex = 0
    private var columns = tabs.size
    private val categoryIcons = intArrayOf(R.drawable.ic_library, R.drawable.ic_live, R.drawable.ic_feature, R.drawable.ic_series)
    private var pendingAnimate = false
    private var pendingModeForward: Boolean? = null
    private var indicatorAnimator: ValueAnimator? = null
    private var currentIndicatorX = 0f
    private var currentIndicatorW = 0

    init {
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xf223242b.toInt(), 0xf615161b.toInt())
        ).apply {
            cornerRadius = context.dp(28).toFloat()
            setStroke(context.dp(1), 0x34ffffff)
        }
        elevation = context.dp(12).toFloat()
        addView(indicator)
        addView(accentPill)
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
        if (modeChanged) {
            backButton.isPressed = false
            backButton.jumpDrawablesToCurrentState()
        }
        tabs.forEachIndexed { index, tab ->
            if (modeChanged) {
                tab.isPressed = false
                tab.jumpDrawablesToCurrentState()
                tab.background = tabRipple()
            }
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
            tab.setOnClickListener {
                if (!tab.isSelected) {
                    tab.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSelect(p)
                }
            }
            tab.compoundDrawableTintList = ColorStateList.valueOf(color)
            tab.setTextColor(color)
            tab.typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
        }
        val animate = isLaidOut && isShown && ValueAnimator.areAnimatorsEnabled()
        if (animate) {
            pendingAnimate = true
            if (modeChanged) pendingModeForward = false
        }
        requestLayout()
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
            if (modeChanged) {
                tab.isPressed = false
                tab.jumpDrawablesToCurrentState()
                tab.background = tabRipple()
            }
            val c = Category.entries[index]
            val active = index == selectedIndex
            tab.isSelected = active
            val color = if (active) coral else muted
            tab.setCompoundDrawablesWithIntrinsicBounds(0, categoryIcons[index], 0, 0)
            tab.contentDescription = c.label
            tab.tooltipText = c.label
            tab.setOnClickListener {
                if (!tab.isSelected) {
                    tab.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSelectCategory(c)
                }
            }
            tab.compoundDrawableTintList = ColorStateList.valueOf(color)
            tab.setTextColor(color)
            tab.typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
        }
        val animate = isLaidOut && isShown && ValueAnimator.areAnimatorsEnabled()
        if (animate) {
            pendingAnimate = true
            if (modeChanged) pendingModeForward = true
        }
        requestLayout()
    }

    private fun animateModeSwitch(forward: Boolean) {
        val shift = context.dp(8).toFloat() * if (forward) 1f else -1f
        val views: List<View> = if (forward) listOf(backButton) + tabs else tabs
        views.forEach { view ->
            view.animate().cancel()
            view.alpha = 0.35f
            view.translationX = shift
            view.animate().alpha(1f).translationX(0f).setDuration(170)
                .setInterpolator(DecelerateInterpolator(1.6f)).start()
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
        accentPill.measure(
            MeasureSpec.makeMeasureSpec(context.dp(20), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(context.dp(3), MeasureSpec.EXACTLY)
        )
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
        if (indicator.width != w || indicator.height != h) {
            indicator.layout(0, 0, w, h)
        }
        val aw = accentPill.measuredWidth
        val ah = accentPill.measuredHeight
        if (accentPill.width != aw || accentPill.height != ah) {
            accentPill.layout(0, 0, aw, ah)
        }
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
        val target = tabs[selectedIndex]
        val targetX = target.left.toFloat()
        val targetY = target.top.toFloat()
        val accentOffsetY = targetY + h - context.dp(5)
        if (pendingAnimate && currentIndicatorW > 0 && w > 0) {
            pendingAnimate = false
            val modeForward = pendingModeForward
            pendingModeForward = null
            val startX = currentIndicatorX
            val startScale = (currentIndicatorW.toFloat() / w).coerceIn(0.2f, 3f)
            indicatorAnimator?.cancel()
            indicatorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 230
                interpolator = OvershootInterpolator(0.85f)
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    val x = startX + (targetX - startX) * t
                    val sx = startScale + (1f - startScale) * t
                    indicator.translationX = x
                    indicator.translationY = targetY
                    indicator.scaleX = sx
                    accentPill.translationX = x + (w * sx - aw) * 0.5f
                    accentPill.translationY = accentOffsetY
                    currentIndicatorX = x
                    currentIndicatorW = (w * sx).roundToInt().coerceAtLeast(1)
                }
                start()
            }
            if (modeForward != null) animateModeSwitch(modeForward)
        } else {
            pendingAnimate = false
            pendingModeForward = null
            indicatorAnimator?.cancel()
            indicator.translationX = targetX
            indicator.translationY = targetY
            indicator.scaleX = 1f
            accentPill.translationX = targetX + (w - aw) * 0.5f
            accentPill.translationY = accentOffsetY
            currentIndicatorX = targetX
            currentIndicatorW = w
        }
    }
}
