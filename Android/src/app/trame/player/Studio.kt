package app.trame.player

import android.animation.ValueAnimator
import android.app.Dialog
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import kotlin.math.roundToInt

internal enum class Page(
    private val key: String,
    private val compactKey: String,
    val icon: Int,
    val activeIcon: Int
) {
    HOME("À l’affiche", "Affiche", R.drawable.ic_home, R.drawable.ic_home_on),
    LIBRARY("Bibliothèque", "Titres", R.drawable.ic_library, R.drawable.ic_library_on),
    FAVORITES("Favoris", "Favoris", R.drawable.ic_heart, R.drawable.ic_heart_on),
    RECENT("Historique", "Récents", R.drawable.ic_history, R.drawable.ic_history_on);
    val label get() = tr(key)
    val compactLabel get() = tr(compactKey)
}

internal enum class Category(val code: Int, private val key: String, val icon: Int, val activeIcon: Int) {
    ALL(0, "Tous", R.drawable.ic_library, R.drawable.ic_library_on),
    LIVE(1, "Direct", R.drawable.ic_live, R.drawable.ic_live_on),
    MOVIES(2, "Films", R.drawable.ic_feature, R.drawable.ic_feature_on),
    SERIES(3, "Séries", R.drawable.ic_series, R.drawable.ic_series_on);
    val label get() = tr(key)
}

internal data class Edition(val key: String, val title: String, val poster: Int, val plot: String) {
    val url get() = "android.resource://app.trame.player/raw/$key"
}

internal val editions = listOf(
    Edition("corail", "Interférences", R.drawable.corail, "Étude de mouvement sur les ondes et reflets coralliens, pensée pour tester la fluidité et les couleurs de votre écran."),
    Edition("maree", "Marée bleue", R.drawable.maree, "Variation lumineuse inspirée du flux des marées, conçue comme court-métrage de démonstration Trame."),
    Edition("orbite", "Orbite solaire", R.drawable.orbite, "Courte séquence cinétique aux contrastes profonds pour évaluer le rendu vidéo sur grand écran.")
)

internal object Spacing {
    const val XS = 6
    const val SM = 8
    const val MD = 12
    const val LG = 16
    const val XL = 20
}

internal val ink = Color.rgb(16, 17, 19)
internal val panel = Color.rgb(26, 27, 31)
internal val coral = Color.rgb(255, 150, 122)
internal val muted = Color.rgb(184, 183, 190)
internal val paper = Color.rgb(246, 243, 240)

internal fun isBackKey(keyCode: Int): Boolean =
    keyCode == KeyEvent.KEYCODE_BACK ||
        keyCode == KeyEvent.KEYCODE_ESCAPE ||
        keyCode == KeyEvent.KEYCODE_BUTTON_B

internal fun Dialog.enableTvBackDismiss(cancelable: Boolean = true, onCancel: (() -> Unit)? = null) {
    if (!cancelable) return
    var downSeen = false
    setOnKeyListener { _, keyCode, event ->
        if (!isBackKey(keyCode)) return@setOnKeyListener false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) downSeen = true
                true
            }
            KeyEvent.ACTION_UP -> {
                if (downSeen && !event.isCanceled) {
                    downSeen = false
                    onCancel?.invoke()
                    dismiss()
                }
                true
            }
            else -> true
        }
    }
}

internal fun Context.dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()

internal fun Context.isTv(): Boolean {
    val uiMode = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
    if (packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
    @Suppress("DEPRECATION")
    return packageManager.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
}

internal fun Context.shape(color: Int, radius: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
}

internal fun View.surface(color: Int, radius: Int = 0) {
    background = RippleDrawable(ColorStateList.valueOf(0x30ffffff), context.shape(color, radius), null)
}

internal fun View.pillSurface(fill: Int, stroke: Int = 0x26ffffff, radius: Int = 20) {
    val bg = context.shape(fill, radius).apply {
        setStroke(context.dp(1).coerceAtLeast(1), stroke)
    }
    background = RippleDrawable(ColorStateList.valueOf(0x38ffffff), bg, null)
}

internal fun View.glassSurface(radius: Int = 20, stroke: Int = 0x32ffffff) {
    val bg = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(0x30ffffff, 0x16ffffff)
    ).apply {
        cornerRadius = context.dp(radius).toFloat()
        setStroke(context.dp(1).coerceAtLeast(1), stroke)
    }
    background = RippleDrawable(ColorStateList.valueOf(0x44ffffff), bg, null)
}

internal fun View.coralGlowSurface(radius: Int = 28) {
    val bg = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xffffb199.toInt(), coral, 0xffe65f3e.toInt())
    ).apply {
        cornerRadius = context.dp(radius).toFloat()
        setStroke(context.dp(1).coerceAtLeast(1), 0x66ffffff)
    }
    background = RippleDrawable(ColorStateList.valueOf(0x48ffffff), bg, null)
    elevation = context.dp(6).toFloat()
}

internal fun View.markHeading() {
    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
}

internal fun View.tvFocusRing(radius: Int = 14, scale: Float = 1.04f, lightRing: Boolean = false) {
    isFocusable = true
    val tv = context.isTv()
    val strokeColor = if (tv && lightRing) paper else coral
    val fillColor = if (tv && lightRing) 0x24FFFFFF else if (tv) 0x28FF967A else 0x1aff967a
    val strokeWidth = if (tv) context.dp(3).coerceAtLeast(3) else context.dp(2).coerceAtLeast(2)
    val ring = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = context.dp(radius).toFloat()
        setStroke(strokeWidth, strokeColor)
    }
    val states = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), ring)
        addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
    }
    foreground = states
    val baseElevation = elevation
    val effectiveScale = if (tv && scale <= 1.02f) 1f else scale
    val previousListener = onFocusChangeListener
    onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
        previousListener?.onFocusChange(v, hasFocus)
        if (effectiveScale != 1f && ValueAnimator.areAnimatorsEnabled()) {
            v.animate().cancel()
            v.animate()
                .scaleX(if (hasFocus) effectiveScale else 1f)
                .scaleY(if (hasFocus) effectiveScale else 1f)
                .setDuration(120)
                .start()
        }
        v.elevation = if (hasFocus) maxOf(baseElevation, context.dp(6).toFloat()) else baseElevation
    }
}

internal fun View.showTvKeyboard() {
    requestFocus()
    if (this is EditText && selectionStart < 0) {
        setSelection(text?.length ?: 0)
    }
    post {
        if (!isAttachedToWindow) return@post
        if (Build.VERSION.SDK_INT >= 30) {
            windowInsetsController?.show(WindowInsets.Type.ime())
        }
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val shown = imm?.showSoftInput(this, 0) == true
        postDelayed({
            if (!isAttachedToWindow || !hasFocus()) return@postDelayed
            val imeVisible = if (Build.VERSION.SDK_INT >= 30) {
                rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
            } else {
                shown
            }
            if (!imeVisible) {
                imm?.restartInput(this)
                if (imm?.showSoftInput(this, 0) != true) {
                    @Suppress("DEPRECATION")
                    imm?.toggleSoftInput(InputMethodManager.SHOW_FORCED, InputMethodManager.HIDE_IMPLICIT_ONLY)
                }
            }
        }, 140)
    }
}

internal fun View.hideTvKeyboard() {
    if (Build.VERSION.SDK_INT >= 30) {
        windowInsetsController?.hide(WindowInsets.Type.ime())
    }
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    imm?.hideSoftInputFromWindow(windowToken, 0)
}

internal fun EditText.enableTvKeyboard(
    imeAction: Int = EditorInfo.IME_ACTION_DONE,
    nextFocus: View? = null,
    onAction: (() -> Unit)? = null
) {
    if (!context.isTv()) return
    isFocusable = true
    isFocusableInTouchMode = true
    isClickable = true
    imeOptions = imeAction or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    setOnClickListener { showTvKeyboard() }
    setOnKeyListener { _, keyCode, event ->
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    event.repeatCount == 0
                } else if (event.action == KeyEvent.ACTION_UP) {
                    showTvKeyboard()
                    true
                } else false
            }
            else -> false
        }
    }
    setOnEditorActionListener { _, actionId, event ->
        val handled = actionId == EditorInfo.IME_ACTION_DONE ||
            actionId == EditorInfo.IME_ACTION_NEXT ||
            actionId == EditorInfo.IME_ACTION_SEARCH ||
            actionId == EditorInfo.IME_ACTION_GO ||
            (actionId == EditorInfo.IME_NULL && event?.action == KeyEvent.ACTION_DOWN)
        if (handled) {
            when {
                onAction != null -> {
                    hideTvKeyboard()
                    onAction()
                }
                nextFocus != null -> nextFocus.requestFocus()
                else -> hideTvKeyboard()
            }
            true
        } else false
    }
}

internal fun ViewGroup.findFirstFocusable(): View? {
    for (i in 0 until childCount) {
        val child = getChildAt(i)
        if (child.visibility != View.VISIBLE) continue
        if (child is ViewGroup) {
            if (child.isFocusable && child.isEnabled && child.isClickable) return child
            val nested = child.findFirstFocusable()
            if (nested != null) return nested
            if (child.isFocusable && child.isEnabled) return child
        } else if (child.isFocusable && child.isEnabled) {
            return child
        }
    }
    return null
}

internal fun View.tactilePress() {
    setOnTouchListener { v, event ->
        if (!ValueAnimator.areAnimatorsEnabled()) return@setOnTouchListener false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.animate().cancel()
                v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate().cancel()
                v.animate().scaleX(1f).scaleY(1f).setDuration(180)
                    .setInterpolator(OvershootInterpolator(1.6f)).start()
            }
        }
        false
    }
}

internal fun Context.label(value: String, size: Float, color: Int = paper, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun weight() = LinearLayout.LayoutParams(0, -2, 1f)
internal fun View.pad(x: Int, y: Int) = setPadding(context.dp(x), context.dp(y), context.dp(x), context.dp(y))

internal fun Context.inputField(placeholder: String, type: Int = InputType.TYPE_TEXT_VARIATION_NORMAL) =
    EditText(this).apply {
        val tv = isTv()
        hint = placeholder
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or type
        textSize = if (tv) 16f else 15f
        setTextColor(paper)
        setHintTextColor(muted)
        minHeight = dp(if (tv) 52 else 48)
        pad(14, 12)
        val normal = shape(panel, 12).apply { setStroke(dp(1).coerceAtLeast(1), 0x34ffffff) }
        val focused = shape(if (tv) 0xFF23252D.toInt() else panel, 12).apply {
            setStroke(if (tv) dp(3).coerceAtLeast(3) else dp(2).coerceAtLeast(2), coral)
        }
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), normal)
        }
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        if (tv) enableTvKeyboard()
    }

internal fun Context.styledSpinner() = Spinner(this).apply {
    minimumHeight = dp(48)
    pad(12, 8)
    val normal = shape(panel, 12).apply { setStroke(dp(1).coerceAtLeast(1), 0x34ffffff) }
    val focused = shape(panel, 12).apply { setStroke(dp(2).coerceAtLeast(2), coral) }
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), focused)
        addState(intArrayOf(), normal)
    }
    isFocusable = true
}

internal fun Context.iconButton(icon: Int, description: String, action: () -> Unit) =
    ImageButton(this).apply {
        setImageResource(icon)
        contentDescription = description
        tooltipText = description
        imageTintList = ColorStateList.valueOf(coral)
        scaleType = ImageView.ScaleType.CENTER
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        glassSurface(24, 0x2cffffff)
        tvFocusRing(24, 1.08f)
        tactilePress()
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            action()
        }
    }

internal fun Context.action(label: String, action: () -> Unit) =
    Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        textSize = 14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isAllCaps = false
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        letterSpacing = 0f
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        minimumHeight = dp(48)
        pad(14, 0)
        setTextColor(paper)
        glassSurface(14, 0x2cffffff)
        tvFocusRing(14, 1.03f)
        tactilePress()
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            action()
        }
    }

internal fun Context.primaryCta(label: String, onClick: () -> Unit): Button =
    Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        textSize = 14.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        isAllCaps = false
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        letterSpacing = 0f
        setTextColor(ink)
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        minimumHeight = dp(48)
        pad(16, 0)
        coralGlowSurface(14)
        tvFocusRing(14, 1.03f, lightRing = true)
        tactilePress()
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onClick()
        }
    }

internal fun Context.secondaryCta(label: String, onClick: () -> Unit): Button =
    Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        textSize = 14f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isAllCaps = false
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        letterSpacing = 0f
        setTextColor(muted)
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        minimumHeight = dp(48)
        pad(16, 0)
        pillSurface(0x14FFFFFF, 0x22FFFFFF, 14)
        tvFocusRing(14, 1.03f)
        tactilePress()
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onClick()
        }
    }

internal fun Context.sheetCloseButton(onClick: () -> Unit): ImageButton =
    ImageButton(this).apply {
        setImageResource(R.drawable.ic_close)
        contentDescription = tr("Fermer")
        tooltipText = tr("Fermer")
        imageTintList = ColorStateList.valueOf(0xCCF6F3F0.toInt())
        scaleType = ImageView.ScaleType.CENTER
        background = InsetDrawable(
            RippleDrawable(
                ColorStateList.valueOf(0x38FFFFFF),
                shape(0x14FFFFFF, 18).apply { setStroke(dp(1).coerceAtLeast(1), 0x22FFFFFF) },
                null
            ),
            dp(6)
        )
        tvFocusRing(24, 1.06f)
        tactilePress()
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onClick()
        }
    }

internal fun Context.trameDialog(
    title: String,
    subtitle: String? = null,
    maxWidthDp: Int = 400,
    fixedHeightRatio: Float = 0f,
    cancelable: Boolean = true,
    showClose: Boolean = true,
    onCancel: (() -> Unit)? = null,
    buildBody: LinearLayout.(Dialog) -> Unit
): Dialog {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setCancelable(cancelable)
    dialog.setCanceledOnTouchOutside(cancelable)
    if (onCancel != null) dialog.setOnCancelListener { onCancel() }
    dialog.enableTvBackDismiss(cancelable, onCancel)

    val card = column().apply {
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF22242C.toInt(), 0xFF15161B.toInt())
        ).apply {
            cornerRadius = dp(24).toFloat()
            setStroke(dp(1).coerceAtLeast(1), 0x28FFFFFF)
        }
        elevation = dp(16).toFloat()
        clipChildren = false
        clipToPadding = false
    }

    val header = row().apply {
        setPadding(dp(20), dp(14), dp(if (isTv()) 20 else 10), dp(10))
        val titleCol = column().apply {
            addView(label(title, 18f, paper, bold = true).apply {
                letterSpacing = -0.02f
                if (isTv()) isSingleLine = true else maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                markHeading()
            })
            if (!subtitle.isNullOrBlank()) {
                addView(label(subtitle, 12f, muted).apply {
                    setPadding(0, dp(2), 0, 0)
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }
        addView(titleCol, weight())
        if (showClose && cancelable && !isTv()) {
            addView(sheetCloseButton {
                onCancel?.invoke()
                dialog.dismiss()
            }, dp(48), dp(48))
        }
    }
    card.addView(header, LinearLayout.LayoutParams(-1, -2))
    card.addView(View(this).apply { setBackgroundColor(0x18FFFFFF) },
        LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)))

    card.buildBody(dialog)

    dialog.setContentView(card)
    val tv = isTv()
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setDimAmount(0.68f)
        val dm = resources.displayMetrics
        val w = if (tv) {
            minOf(dm.widthPixels - dp(80), dp(maxOf(maxWidthDp, 480)))
        } else {
            minOf(dm.widthPixels - dp(32), dp(maxWidthDp))
        }
        val maxTvHeight = (dm.heightPixels * 0.86f).toInt()
        val h = if (fixedHeightRatio > 0f) {
            val targetH = minOf((dm.heightPixels * fixedHeightRatio).toInt(), dp(680))
            if (tv) minOf(targetH, maxTvHeight) else targetH
        } else {
            WindowManager.LayoutParams.WRAP_CONTENT
        }
        setLayout(w, h)
        setGravity(Gravity.CENTER)
        if (tv && fixedHeightRatio <= 0f) {
            card.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.height > maxTvHeight) {
                    setLayout(w, maxTvHeight)
                }
            }
        }
        if (tv) {
            clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        }
    }
    if (tv) {
        dialog.setOnShowListener {
            card.post {
                val bodyHasFocus = (2 until card.childCount).any { card.getChildAt(it).hasFocus() }
                if (!bodyHasFocus) {
                    for (i in 2 until card.childCount) {
                        val child = card.getChildAt(i)
                        val target = when {
                            child is ViewGroup -> child.findFirstFocusable()
                            child.isFocusable && child.isEnabled -> child
                            else -> null
                        }
                        if (target != null) {
                            target.requestFocus()
                            break
                        }
                    }
                }
            }
        }
    }
    return dialog
}

internal fun Context.messageSheet(title: String, message: String) {
    trameDialog(title, maxWidthDp = 360) { dialog ->
        val body = column().apply { setPadding(dp(20), dp(16), dp(20), dp(20)) }
        body.addView(label(message, 14.5f, muted).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
        })
        body.addView(secondaryCta(tr("Fermer")) { dialog.dismiss() }.apply {
            setTextColor(paper)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        addView(body)
    }.show()
}

internal fun Context.confirmSheet(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit
) {
    trameDialog(title, maxWidthDp = 360) { dialog ->
        val body = column().apply { setPadding(dp(20), dp(16), dp(20), dp(20)) }
        body.addView(label(message, 14.5f, muted).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
        })
        body.addView(primaryCta(confirmLabel) {
            dialog.dismiss()
            onConfirm()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        body.addView(secondaryCta(tr("Annuler")) { dialog.dismiss() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        addView(body)
    }.show()
}

internal fun Context.loadingSheet(title: String, message: String, onCancel: (() -> Unit)? = null): Dialog =
    trameDialog(title, maxWidthDp = 340, onCancel = onCancel) { dialog ->
        val body = column().apply { setPadding(dp(20), dp(18), dp(20), dp(20)) }
        body.addView(LoadingSignal(this@loadingSheet, message).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        })
        body.addView(secondaryCta(tr("Fermer")) {
            onCancel?.invoke()
            dialog.dismiss()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        addView(body)
    }.also { it.show() }
