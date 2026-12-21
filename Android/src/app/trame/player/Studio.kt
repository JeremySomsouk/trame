package app.trame.player

import android.animation.ValueAnimator
import android.app.Dialog
import android.app.UiModeManager
import android.content.Context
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
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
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

internal data class Edition(val key: String, val title: String, val poster: Int) {
    val url get() = "android.resource://app.trame.player/raw/$key"
}

internal val editions = listOf(
    Edition("corail", "Interférences", R.drawable.corail),
    Edition("maree", "Marée bleue", R.drawable.maree),
    Edition("orbite", "Orbite solaire", R.drawable.orbite)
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

internal fun Context.dp(n: Int) = (resources.displayMetrics.density * n).roundToInt()

internal fun Context.isTv(): Boolean {
    val uiMode = getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    return uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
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

internal fun View.tvFocusRing(radius: Int = 14, scale: Float = 1.04f) {
    isFocusable = true
    val ring = GradientDrawable().apply {
        setColor(0x1aff967a)
        cornerRadius = context.dp(radius).toFloat()
        setStroke(context.dp(2).coerceAtLeast(2), coral)
    }
    val states = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), ring)
        addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
    }
    foreground = states
    val baseElevation = elevation
    val previousListener = onFocusChangeListener
    onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
        previousListener?.onFocusChange(v, hasFocus)
        if (scale != 1f && ValueAnimator.areAnimatorsEnabled()) {
            v.animate().cancel()
            v.animate()
                .scaleX(if (hasFocus) scale else 1f)
                .scaleY(if (hasFocus) scale else 1f)
                .setDuration(120)
                .start()
        }
        v.elevation = if (hasFocus) maxOf(baseElevation, context.dp(6).toFloat()) else baseElevation
    }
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
        hint = placeholder
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or type
        textSize = 15f
        setTextColor(paper)
        setHintTextColor(muted)
        minHeight = dp(48)
        pad(14, 12)
        val normal = shape(panel, 12).apply { setStroke(dp(1).coerceAtLeast(1), 0x34ffffff) }
        val focused = shape(panel, 12).apply { setStroke(dp(2).coerceAtLeast(2), coral) }
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), normal)
        }
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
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
        letterSpacing = 0f
        setTextColor(ink)
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        minimumHeight = dp(48)
        pad(16, 0)
        coralGlowSurface(14)
        tvFocusRing(14, 1.03f)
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
        setPadding(dp(20), dp(14), dp(10), dp(10))
        val titleCol = column().apply {
            addView(label(title, 18f, paper, bold = true).apply {
                letterSpacing = -0.02f
                maxLines = 2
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
        if (showClose && cancelable) {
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
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setDimAmount(0.68f)
        val dm = resources.displayMetrics
        val w = minOf(dm.widthPixels - dp(32), dp(maxWidthDp))
        val h = if (fixedHeightRatio > 0f) {
            minOf((dm.heightPixels * fixedHeightRatio).toInt(), dp(680))
        } else {
            WindowManager.LayoutParams.WRAP_CONTENT
        }
        setLayout(w, h)
        setGravity(Gravity.CENTER)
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
