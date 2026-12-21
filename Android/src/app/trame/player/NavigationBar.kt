package app.trame.player

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal class NavigationBar(
    context: Context,
    private val onSelect: (Page) -> Unit,
    private val onSelectCategory: (Category) -> Unit = {},
    private val onExitCategory: () -> Unit = {},
    private val onReselect: () -> Unit = {}
) : ViewGroup(context) {
    private val inset = context.dp(4)
    private val pillHeight = context.dp(56)
    private val itemHeight = pillHeight - 2 * inset
    private val collapsedSize = pillHeight
    private val backWidth = context.dp(48)
    private val backGap = context.dp(2)
    private val inactiveTint = 0xA6F6F3F0.toInt()
    private val pillZ = context.dp(10).toFloat()

    private inner class NavTab(context: Context) : LinearLayout(context) {
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val caption = TextView(context).apply {
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(coral)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = GONE
        }
        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            background = tabRipple()
            translationZ = pillZ
            tactilePress()
            tvFocusRing(24, 1.05f)
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Button"
                    info.isSelected = host.isSelected
                }
            }
            val iconSize = context.dp(22)
            addView(icon, LayoutParams(iconSize, iconSize))
            addView(caption, LayoutParams(-2, -2).apply { marginStart = context.dp(6) })
        }
    }

    private val pillSurface = View(context).apply {
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xF020222A.toInt(), 0xF514151A.toInt())
        ).apply {
            cornerRadius = (pillHeight / 2f)
            setStroke(context.dp(1).coerceAtLeast(1), 0x28FFFFFF)
        }
        elevation = pillZ
        outlineProvider = ViewOutlineProvider.BACKGROUND
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val indicator = View(context).apply {
        background = GradientDrawable().apply {
            setColor(0x28FF967A)
            cornerRadius = (itemHeight / 2f)
            setStroke(context.dp(1).coerceAtLeast(1), 0x48FF967A)
        }
        translationZ = pillZ
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun tabRipple() = RippleDrawable(
        ColorStateList.valueOf(0x24FFFFFF),
        null,
        context.shape(paper, 24)
    )

    private val backButton = ImageButton(context).apply {
        setImageResource(R.drawable.ic_back)
        contentDescription = tr("Navigation principale")
        tooltipText = tr("Navigation principale")
        imageTintList = ColorStateList.valueOf(0xCCF6F3F0.toInt())
        scaleType = ImageView.ScaleType.CENTER
        background = tabRipple()
        translationZ = pillZ
        tactilePress()
        tvFocusRing(24, 1.06f)
        visibility = GONE
        setOnClickListener {
            if (targetCollapsed) {
                expandWithFeedback()
            } else {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onExitCategory()
            }
        }
    }

    private val tabs = Page.entries.map { page ->
        NavTab(context).apply {
            icon.setImageResource(page.icon)
            icon.imageTintList = ColorStateList.valueOf(inactiveTint)
            caption.text = page.compactLabel
            contentDescription = page.label
            tooltipText = page.label
            setOnClickListener {
                if (targetCollapsed) {
                    expandWithFeedback()
                } else if (!isSelected) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSelect(page)
                } else {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onReselect()
                }
            }
        }
    }

    private var selected: Page? = null
    private var selectedCategory: Category? = null
    private var categoryMode = false
    private var selectedIndex = 0

    private var expandedLeft = 0f
    private var expandedWidth = 0f
    private var collapsedLeft = 0f
    private val tabWidths = IntArray(Page.entries.size)

    private var pendingAnimate = false
    private var pendingModeForward: Boolean? = null
    private var indicatorAnimator: ValueAnimator? = null
    private var indicatorX = 0f
    private var indicatorW = 0f

    private var targetCollapsed = false
    private var collapseProgress = 0f
    private var collapseAnimator: ValueAnimator? = null

    private var currentPillLeft = 0f
    private var currentPillRight = 0f

    val isCollapsed: Boolean get() = targetCollapsed

    init {
        clipChildren = false
        clipToPadding = false
        addView(pillSurface)
        addView(indicator)
        addView(backButton)
        tabs.forEach { addView(it) }
    }

    private fun expandWithFeedback() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        setCollapsed(false, animate = true)
    }

    fun setCollapsed(collapsed: Boolean, animate: Boolean = true) {
        val desired = if (context.isTv()) false else collapsed
        if (targetCollapsed == desired && (animate || collapseAnimator?.isRunning != true)) return
        targetCollapsed = desired
        val target = if (desired) 1f else 0f
        collapseAnimator?.cancel()
        if (!animate || !isLaidOut || !isShown || !ValueAnimator.areAnimatorsEnabled()) {
            collapseProgress = target
            applyCollapse()
            return
        }
        val start = collapseProgress
        if (start == target) {
            applyCollapse()
            return
        }
        collapseAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = if (desired) 260L else 280L
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { anim ->
                collapseProgress = anim.animatedValue as Float
                applyCollapse()
            }
            start()
        }
    }

    fun select(page: Page) {
        if (targetCollapsed) setCollapsed(false, animate = true)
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
            tab.icon.setImageResource(if (active) p.activeIcon else p.icon)
            tab.icon.imageTintList = ColorStateList.valueOf(if (active) coral else inactiveTint)
            tab.caption.text = p.compactLabel
            tab.caption.visibility = if (active) VISIBLE else GONE
            tab.caption.alpha = 1f
            tab.contentDescription = p.label
            tab.tooltipText = p.label
            tab.setOnClickListener {
                if (targetCollapsed) {
                    expandWithFeedback()
                } else if (!tab.isSelected) {
                    tab.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSelect(p)
                } else {
                    tab.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onReselect()
                }
            }
        }
        val animate = isLaidOut && isShown && ValueAnimator.areAnimatorsEnabled()
        if (animate) {
            pendingAnimate = true
            if (modeChanged) pendingModeForward = false
        }
        requestLayout()
    }

    fun selectCategory(category: Category) {
        if (targetCollapsed) setCollapsed(false, animate = true)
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
            tab.icon.setImageResource(if (active) c.activeIcon else c.icon)
            tab.icon.imageTintList = ColorStateList.valueOf(if (active) coral else inactiveTint)
            tab.caption.text = c.label
            tab.caption.visibility = if (active) VISIBLE else GONE
            tab.caption.alpha = 1f
            tab.contentDescription = c.label
            tab.tooltipText = c.label
            tab.setOnClickListener {
                if (targetCollapsed) {
                    expandWithFeedback()
                } else if (!tab.isSelected) {
                    tab.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSelectCategory(c)
                } else {
                    tab.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onReselect()
                }
            }
        }
        val animate = isLaidOut && isShown && ValueAnimator.areAnimatorsEnabled()
        if (animate) {
            pendingAnimate = true
            if (modeChanged) pendingModeForward = true
        }
        requestLayout()
    }

    private fun animateModeSwitch(forward: Boolean) {
        if (collapseProgress > 0.05f || !ValueAnimator.areAnimatorsEnabled()) return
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

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (ev.x < currentPillLeft || ev.x > currentPillRight || ev.y < 0f || ev.y > height) {
                return false
            }
            if (collapseProgress > 0.5f) {
                expandWithFeedback()
                return true
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val available = MeasureSpec.getSize(widthSpec)
        val backSlot = if (categoryMode) backWidth + backGap else 0
        val maxTrack = (available - 2 * inset - backSlot).coerceAtLeast(tabs.size)

        val activeTab = tabs[selectedIndex]
        val labelW = activeTab.caption.paint.measureText(activeTab.caption.text.toString()).roundToInt()
        val desiredActiveW = maxOf(context.dp(92), context.dp(22) + context.dp(6) + labelW + context.dp(28))
        val desiredIdleW = context.dp(50)
        val desiredTrack = desiredActiveW + (tabs.size - 1) * desiredIdleW

        if (desiredTrack <= maxTrack) {
            for (i in tabs.indices) tabWidths[i] = if (i == selectedIndex) desiredActiveW else desiredIdleW
        } else {
            val scale = maxTrack.toFloat() / desiredTrack.toFloat()
            var used = 0
            for (i in tabs.indices) {
                val w = ((if (i == selectedIndex) desiredActiveW else desiredIdleW) * scale).roundToInt().coerceAtLeast(1)
                tabWidths[i] = w
                used += w
            }
            tabWidths[selectedIndex] = (tabWidths[selectedIndex] + (maxTrack - used)).coerceAtLeast(1)
        }

        val trackW = tabWidths.sum()
        val pillW = (trackW + 2 * inset + backSlot).coerceIn(collapsedSize, maxOf(available, collapsedSize))

        val exactH = MeasureSpec.makeMeasureSpec(itemHeight, MeasureSpec.EXACTLY)
        tabs.forEachIndexed { i, tab ->
            tab.measure(MeasureSpec.makeMeasureSpec(tabWidths[i], MeasureSpec.EXACTLY), exactH)
        }
        indicator.measure(MeasureSpec.makeMeasureSpec(tabWidths[selectedIndex], MeasureSpec.EXACTLY), exactH)
        if (categoryMode) {
            backButton.measure(MeasureSpec.makeMeasureSpec(backWidth, MeasureSpec.EXACTLY), exactH)
        }
        pillSurface.measure(
            MeasureSpec.makeMeasureSpec(pillW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(pillHeight, MeasureSpec.EXACTLY)
        )
        setMeasuredDimension(available, pillHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val totalW = right - left
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val backSlot = if (categoryMode) backWidth + backGap else 0
        expandedWidth = (tabWidths.sum() + 2 * inset + backSlot).coerceIn(collapsedSize, maxOf(totalW, collapsedSize)).toFloat()
        expandedLeft = ((totalW - expandedWidth) * 0.5f).coerceAtLeast(0f)
        collapsedLeft = if (rtl) (totalW - collapsedSize).toFloat().coerceAtLeast(0f) else 0f

        if (categoryMode) {
            val bx = if (rtl) (expandedLeft + expandedWidth - inset - backWidth).roundToInt()
            else (expandedLeft + inset).roundToInt()
            backButton.layout(bx, inset, bx + backWidth, inset + itemHeight)
        }

        if (rtl) {
            var cursor = (expandedLeft + expandedWidth - inset - backSlot).roundToInt()
            tabs.forEachIndexed { i, tab ->
                val w = tabWidths[i]
                cursor -= w
                tab.layout(cursor, inset, cursor + w, inset + itemHeight)
            }
        } else {
            var cursor = (expandedLeft + inset + backSlot).roundToInt()
            tabs.forEachIndexed { i, tab ->
                val w = tabWidths[i]
                tab.layout(cursor, inset, cursor + w, inset + itemHeight)
                cursor += w
            }
        }

        val target = tabs[selectedIndex]
        val targetX = target.left.toFloat()
        val targetW = target.width.toFloat()

        if (pendingAnimate && indicatorW > 0f && targetW > 0f) {
            pendingAnimate = false
            val modeForward = pendingModeForward
            pendingModeForward = null
            val startX = indicatorX
            val startW = indicatorW
            indicatorAnimator?.cancel()
            indicatorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 230L
                interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    indicatorX = startX + (targetX - startX) * t
                    indicatorW = startW + (targetW - startW) * t
                    applyCollapse()
                }
                start()
            }
            if (modeForward != null) animateModeSwitch(modeForward)
        } else {
            pendingAnimate = false
            pendingModeForward = null
            indicatorAnimator?.cancel()
            indicatorX = targetX
            indicatorW = targetW
            applyCollapse()
        }
    }

    private fun applyCollapse() {
        if (width <= 0 || pillHeight <= 0) return
        val p = collapseProgress.coerceIn(0f, 1f)

        val pillLeft = expandedLeft + (collapsedLeft - expandedLeft) * p
        val pillW = expandedWidth + (collapsedSize - expandedWidth) * p
        val pillRight = pillLeft + pillW
        currentPillLeft = pillLeft
        currentPillRight = pillRight
        pillSurface.layout(pillLeft.roundToInt(), 0, pillRight.roundToInt(), pillHeight)

        val collapsedCenterX = collapsedLeft + collapsedSize * 0.5f
        val inactiveAlpha = (1f - p * 2.2f).coerceIn(0f, 1f)
        val inactiveScale = 1f - 0.22f * p
        val interactive = p < 0.5f

        if (categoryMode) {
            val backCenterX = (backButton.left + backButton.right) * 0.5f
            backButton.alpha = inactiveAlpha
            backButton.scaleX = inactiveScale
            backButton.scaleY = inactiveScale
            backButton.translationX = (collapsedCenterX - backCenterX) * p * 0.45f
            backButton.isClickable = interactive
            backButton.isFocusable = interactive
            backButton.importantForAccessibility = if (interactive) {
                IMPORTANT_FOR_ACCESSIBILITY_YES
            } else {
                IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }

        tabs.forEachIndexed { index, tab ->
            if (index == selectedIndex) {
                val iconCenterX = tab.left + tab.icon.left + tab.icon.width * 0.5f
                tab.alpha = 1f
                tab.scaleX = 1f
                tab.scaleY = 1f
                tab.translationX = (collapsedCenterX - iconCenterX) * p
                tab.caption.alpha = (1f - p * 2.5f).coerceIn(0f, 1f)
                tab.isClickable = true
                tab.isFocusable = true
                tab.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
                val baseLabel = if (categoryMode) Category.entries[index].label else Page.entries[index].label
                tab.contentDescription = if (interactive) baseLabel else "$baseLabel · ${tr("Navigation principale")}"
            } else {
                val tabCenterX = (tab.left + tab.right) * 0.5f
                tab.alpha = inactiveAlpha
                tab.scaleX = inactiveScale
                tab.scaleY = inactiveScale
                tab.translationX = (collapsedCenterX - tabCenterX) * p * 0.45f
                tab.isClickable = interactive
                tab.isFocusable = interactive
                tab.importantForAccessibility = if (interactive) {
                    IMPORTANT_FOR_ACCESSIBILITY_YES
                } else {
                    IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
            }
        }

        val collapsedIndLeft = collapsedLeft + inset
        val collapsedIndW = itemHeight.toFloat()
        val indLeft = indicatorX + (collapsedIndLeft - indicatorX) * p
        val indW = indicatorW + (collapsedIndW - indicatorW) * p
        indicator.layout(indLeft.roundToInt(), inset, (indLeft + indW).roundToInt(), inset + itemHeight)
        indicator.alpha = 1f - 0.35f * p
    }
}
