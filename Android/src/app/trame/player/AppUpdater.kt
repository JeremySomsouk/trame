package app.trame.player

import android.app.Activity
import android.app.Dialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal data class ReleaseInfo(
    val version: String,
    val tag: String,
    val notes: String,
    val htmlUrl: String,
    val apkUrl: String?
)

internal object AppUpdater {
    private const val REPO = "JeremySomsouk/trame"
    private const val LATEST_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val ACTION_INSTALL_COMPLETE = "app.trame.player.UPDATE_INSTALL_COMPLETE"
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    @Volatile
    private var activeReceiver: BroadcastReceiver? = null

    fun currentVersion(context: Context): String = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("0.0.0")

    fun isNewer(remote: String, local: String): Boolean {
        val r = parseVersion(remote)
        val l = parseVersion(local)
        val count = maxOf(r.size, l.size)
        for (i in 0 until count) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    internal fun parseVersion(raw: String): List<Int> =
        raw.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-')
            .split('.')
            .map { it.toIntOrNull() ?: 0 }

    private fun buildDialog(
        activity: Activity,
        title: String,
        badge: String? = null,
        cancelable: Boolean = true,
        onCancel: (() -> Unit)? = null,
        content: LinearLayout.(Dialog) -> Unit
    ): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(cancelable)
        dialog.setCanceledOnTouchOutside(cancelable)
        if (onCancel != null) dialog.setOnCancelListener { onCancel() }
        dialog.enableTvBackDismiss(cancelable, onCancel)

        val card = activity.column().apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF22242C.toInt(), 0xFF15161B.toInt())
            ).apply {
                cornerRadius = activity.dp(24).toFloat()
                setStroke(activity.dp(1).coerceAtLeast(1), 0x28FFFFFF)
            }
            elevation = activity.dp(16).toFloat()
            pad(22, 22)
            clipChildren = false
            clipToPadding = false
        }

        val header = activity.row().apply {
            val iconFrame = FrameLayout(activity).apply {
                background = activity.shape(panel, 10)
                clipToOutline = true
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.trame)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(-1, -1))
            }
            addView(iconFrame, LinearLayout.LayoutParams(activity.dp(38), activity.dp(38)))

            val titleCol = activity.column().apply {
                setPadding(activity.dp(12), 0, 0, 0)
                addView(activity.label(title, 18f, paper, bold = true).apply {
                    letterSpacing = -0.02f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    markHeading()
                })
                if (!badge.isNullOrBlank()) {
                    val pill = activity.label(badge, 11.5f, coral, bold = true).apply {
                        pad(9, 2)
                        background = GradientDrawable().apply {
                            setColor(0x22FF967A)
                            cornerRadius = activity.dp(10).toFloat()
                            setStroke(activity.dp(1).coerceAtLeast(1), 0x48FF967A)
                        }
                    }
                    addView(pill, LinearLayout.LayoutParams(-2, -2).apply {
                        topMargin = activity.dp(4)
                    })
                }
            }
            addView(titleCol, weight())
        }
        card.addView(header, LinearLayout.LayoutParams(-1, -2))

        card.content(dialog)

        dialog.setContentView(card)
        val tv = activity.isTv()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.68f)
            val screenW = activity.resources.displayMetrics.widthPixels
            val targetW = if (tv) {
                minOf(screenW - activity.dp(64), activity.dp(460))
            } else {
                minOf(screenW - activity.dp(40), activity.dp(376))
            }
            setLayout(targetW, WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        if (tv) {
            dialog.setOnShowListener {
                card.post {
                    if (!card.hasFocus()) card.findFirstFocusable()?.requestFocus()
                }
            }
        }
        return dialog
    }

    private fun primaryButton(context: Context, text: String, onClick: () -> Unit): Button =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            this.text = text
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isAllCaps = false
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            letterSpacing = 0f
            setTextColor(ink)
            minWidth = 0
            minimumWidth = 0
            minHeight = context.dp(48)
            minimumHeight = context.dp(48)
            pad(16, 0)
            coralGlowSurface(14)
            tvFocusRing(14, 1.03f, lightRing = true)
            tactilePress()
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }

    private fun secondaryButton(context: Context, text: String, onClick: () -> Unit): Button =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            this.text = text
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isAllCaps = false
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            letterSpacing = 0f
            setTextColor(muted)
            minWidth = 0
            minimumWidth = 0
            minHeight = context.dp(48)
            minimumHeight = context.dp(48)
            pad(16, 0)
            pillSurface(0x14FFFFFF, 0x22FFFFFF, 14)
            tvFocusRing(14, 1.03f)
            tactilePress()
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }

    private fun formatNotes(raw: String): String {
        val cleaned = raw.lineSequence()
            .map { it.trim() }
            .filter { line ->
                line.isNotEmpty() &&
                    !line.startsWith("#") &&
                    !line.startsWith("**Full Changelog**", ignoreCase = true) &&
                    !line.startsWith("Full Changelog:", ignoreCase = true)
            }
            .map { line ->
                var s = line
                    .replace(Regex("""\s+by\s+@\S+\s+in\s+https?://\S+"""), "")
                    .replace(Regex("""\s+in\s+https?://\S+"""), "")
                    .replace("**", "")
                    .replace("`", "")
                    .trim()
                if (s.startsWith("* ") || s.startsWith("- ")) {
                    s = "• " + s.substring(2).trim()
                }
                s
            }
            .filter { it.isNotEmpty() }
            .take(8)
            .joinToString("\n")
        return cleaned.take(520)
    }

    private fun formatMegabytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(InterfaceLanguage.locale, "%.1f Mo", mb)
    }

    private fun showInfoDialog(
        activity: Activity,
        title: String,
        message: String,
        primaryLabel: String = tr("Fermer"),
        secondaryLabel: String? = null,
        onPrimary: () -> Unit = {}
    ) {
        buildDialog(activity, title) { dialog ->
            addView(activity.label(message, 14.5f, muted).apply {
                setLineSpacing(activity.dp(3).toFloat(), 1f)
            }, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = activity.dp(16)
            })
            val primary = if (secondaryLabel != null) {
                primaryButton(activity, primaryLabel) {
                    dialog.dismiss()
                    onPrimary()
                }
            } else {
                secondaryButton(activity, primaryLabel) {
                    dialog.dismiss()
                    onPrimary()
                }.apply { setTextColor(paper) }
            }
            addView(primary, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = activity.dp(20)
            })
            if (secondaryLabel != null) {
                addView(secondaryButton(activity, secondaryLabel) {
                    dialog.dismiss()
                }, LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = activity.dp(10)
                })
            }
        }.show()
    }

    fun checkForUpdates(activity: Activity, manual: Boolean) {
        if (!busy.compareAndSet(false, true)) return
        val prefs = activity.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val current = currentVersion(activity)
        val cancelled = AtomicBoolean(false)
        val checkingDialog = if (manual) {
            buildDialog(
                activity,
                title = tr("Mises à jour"),
                badge = "v$current",
                cancelable = true,
                onCancel = { cancelled.set(true) }
            ) { dialog ->
                addView(LoadingSignal(activity, tr("Recherche de mises à jour…")).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }, LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = activity.dp(18)
                })
                addView(secondaryButton(activity, tr("Annuler")) {
                    cancelled.set(true)
                    dialog.dismiss()
                }, LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = activity.dp(20)
                })
            }.also { it.show() }
        } else null

        worker.execute {
            val result = runCatching { fetchLatestRelease() }
            activity.runOnUiThread {
                busy.set(false)
                if (activity.isFinishing || activity.isDestroyed || cancelled.get()) {
                    checkingDialog?.dismiss()
                    return@runOnUiThread
                }
                if (checkingDialog != null && !checkingDialog.isShowing) return@runOnUiThread
                checkingDialog?.dismiss()
                val release = result.getOrNull()
                if (release == null) {
                    if (manual) {
                        showInfoDialog(activity, tr("Mises à jour"), tr("Impossible de vérifier les mises à jour."))
                    }
                    return@runOnUiThread
                }
                if (!isNewer(release.version, current)) {
                    if (manual) {
                        showInfoDialog(
                            activity,
                            tr("Mises à jour"),
                            tr("Vous utilisez déjà la dernière version ({0}).", current)
                        )
                    }
                    return@runOnUiThread
                }
                if (!manual && prefs.getString("dismissedTag", "") == release.tag) {
                    return@runOnUiThread
                }
                showUpdatePrompt(activity, release, current) {
                    prefs.edit().putString("dismissedTag", release.tag).apply()
                }
            }
        }
    }

    private fun fetchLatestRelease(): ReleaseInfo {
        val conn = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Trame-Android")
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name")
            val version = tag.removePrefix("v").removePrefix("V")
            val htmlUrl = json.optString("html_url", "https://github.com/$REPO/releases/latest")
            val notes = json.optString("body").trim()
            val assets = json.optJSONArray("assets")
            var apkUrl: String? = null
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    val download = asset.optString("browser_download_url")
                    if (name.endsWith(".apk", ignoreCase = true) && download.startsWith("https://", ignoreCase = true)) {
                        apkUrl = download
                        if (name.contains("android", ignoreCase = true)) break
                    }
                }
            }
            return ReleaseInfo(version, tag, notes, htmlUrl, apkUrl)
        } finally {
            conn.disconnect()
        }
    }

    private fun showUpdatePrompt(
        activity: Activity,
        release: ReleaseInfo,
        current: String,
        onDismiss: () -> Unit
    ) {
        val badge = if (current.isNotBlank() && current != "0.0.0") {
            "v$current → v${release.version}"
        } else {
            "v${release.version}"
        }
        val notes = formatNotes(release.notes)
        buildDialog(
            activity,
            title = tr("Mise à jour disponible"),
            badge = badge,
            cancelable = true,
            onCancel = onDismiss
        ) { dialog ->
            addView(
                activity.label(tr("Une nouvelle version ({0}) est disponible.", release.version), 14.5f, muted).apply {
                    setLineSpacing(activity.dp(2).toFloat(), 1f)
                },
                LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = activity.dp(16)
                }
            )

            if (notes.isNotEmpty()) {
                val notesBox = ScrollView(activity).apply {
                    isVerticalScrollBarEnabled = true
                    background = GradientDrawable().apply {
                        setColor(0xFF111216.toInt())
                        cornerRadius = activity.dp(14).toFloat()
                        setStroke(activity.dp(1).coerceAtLeast(1), 0x1AFFFFFF)
                    }
                    pad(14, 12)
                    addView(activity.label(notes, 13f, 0xD8F6F3F0.toInt()).apply {
                        setLineSpacing(activity.dp(4).toFloat(), 1f)
                    })
                }
                val maxNotesHeight = activity.dp(168)
                val notesWrapper = FrameLayout(activity).apply {
                    addView(notesBox, FrameLayout.LayoutParams(-1, -2))
                }
                notesBox.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    if (v.height > maxNotesHeight) {
                        v.layoutParams = (v.layoutParams as FrameLayout.LayoutParams).apply {
                            height = maxNotesHeight
                        }
                    }
                }
                addView(notesWrapper, LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = activity.dp(14)
                })
            }

            val ctaLabel = if (release.apkUrl != null) {
                tr("Télécharger et installer")
            } else {
                tr("Ouvrir la page de téléchargement")
            }
            addView(primaryButton(activity, ctaLabel) {
                dialog.dismiss()
                if (release.apkUrl != null) {
                    downloadAndInstall(activity, release)
                } else {
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl))) }
                }
            }, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = activity.dp(20)
            })

            addView(secondaryButton(activity, tr("Plus tard")) {
                dialog.dismiss()
                onDismiss()
            }, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = activity.dp(10)
            })
        }.show()
    }

    private fun downloadAndInstall(activity: Activity, release: ReleaseInfo) {
        val apkUrl = release.apkUrl?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            showInfoDialog(
                activity,
                title = tr("Mise à jour disponible"),
                message = tr("Autorisez l’installation d’applications depuis Trame dans les paramètres, puis réessayez."),
                primaryLabel = tr("Paramètres"),
                secondaryLabel = tr("Annuler")
            ) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
                if (runCatching { activity.startActivity(intent) }.isFailure) {
                    runCatching { activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                }
            }
            return
        }
        if (!busy.compareAndSet(false, true)) return

        val cancelled = AtomicBoolean(false)
        lateinit var statusLabel: TextView
        lateinit var percentLabel: TextView
        lateinit var sizeLabel: TextView
        lateinit var fillView: View
        lateinit var restView: View
        lateinit var trackBox: LinearLayout
        lateinit var installSignal: LoadingSignal
        lateinit var cancelBtn: Button

        val progressDialog = buildDialog(
            activity,
            title = tr("Mise à jour…"),
            badge = "v${release.version}",
            cancelable = false
        ) {
            val statusRow = activity.row().apply {
                statusLabel = activity.label(tr("Téléchargement…"), 14f, paper, bold = true)
                percentLabel = activity.label("0 %", 14f, coral, bold = true).apply {
                    fontFeatureSettings = "tnum"
                }
                addView(statusLabel, weight())
                addView(percentLabel, LinearLayout.LayoutParams(-2, -2))
            }
            addView(statusRow, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = activity.dp(18)
            })

            trackBox = activity.row().apply {
                weightSum = 1000f
                background = activity.shape(0xFF262831.toInt(), 5)
                clipToOutline = true
                fillView = View(activity).apply {
                    background = GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(0xFFFFB199.toInt(), coral, 0xFFE65F3E.toInt())
                    ).apply {
                        cornerRadius = activity.dp(5).toFloat()
                    }
                }
                restView = View(activity)
                addView(fillView, LinearLayout.LayoutParams(0, -1, 0f))
                addView(restView, LinearLayout.LayoutParams(0, -1, 1000f))
            }
            addView(trackBox, LinearLayout.LayoutParams(-1, activity.dp(9)).apply {
                topMargin = activity.dp(10)
            })

            sizeLabel = activity.label("", 12f, muted).apply {
                fontFeatureSettings = "tnum"
            }
            addView(sizeLabel, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = activity.dp(8)
            })

            installSignal = LoadingSignal(activity, tr("Installation de la mise à jour…")).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                visibility = View.GONE
            }
            addView(installSignal, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = activity.dp(14)
            })

            cancelBtn = secondaryButton(activity, tr("Annuler")) {
                cancelled.set(true)
            }
            addView(cancelBtn, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = activity.dp(18)
            })
        }
        progressDialog.show()

        fun updateProgress(copied: Long, total: Long) {
            if (!progressDialog.isShowing) return
            if (total > 0L) {
                val permille = ((copied * 1000L) / total).toFloat().coerceIn(0f, 1000f)
                val pct = ((copied * 100L) / total).toInt().coerceIn(0, 100)
                percentLabel.text = "$pct %"
                sizeLabel.text = "${formatMegabytes(copied)} / ${formatMegabytes(total)}"
                (fillView.layoutParams as LinearLayout.LayoutParams).weight = permille
                (restView.layoutParams as LinearLayout.LayoutParams).weight = 1000f - permille
                trackBox.requestLayout()
            } else {
                percentLabel.text = ""
                sizeLabel.text = formatMegabytes(copied)
            }
        }

        worker.execute {
            val partFile = File(activity.cacheDir, "trame-update.apk.part")
            val outFile = File(activity.cacheDir, "trame-update.apk")
            partFile.delete()
            val downloaded = runCatching {
                val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "Trame-Android")
                }
                try {
                    if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
                    val total = conn.contentLengthLong
                    var copied = 0L
                    conn.inputStream.use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buf = ByteArray(16_384)
                            var lastUpdateMs = 0L
                            while (true) {
                                if (cancelled.get()) throw InterruptedException("Cancelled")
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                copied += n
                                val now = System.currentTimeMillis()
                                if (now - lastUpdateMs >= 80L || (total > 0 && copied == total)) {
                                    lastUpdateMs = now
                                    val c = copied
                                    activity.runOnUiThread { updateProgress(c, total) }
                                }
                            }
                            output.fd.sync()
                        }
                    }
                    if (total > 0 && copied != total) throw IllegalStateException("Truncated download ($copied / $total)")
                    // Verify ZIP/APK local file header magic (PK\x03\x04)
                    RandomAccessFile(partFile, "r").use { raf ->
                        if (raf.length() < 4 || raf.readInt() != 0x504b0304) {
                            throw IllegalStateException("Invalid APK header")
                        }
                    }
                    outFile.delete()
                    if (!partFile.renameTo(outFile)) throw IllegalStateException("Rename failed")
                } finally {
                    conn.disconnect()
                    if (partFile.exists()) partFile.delete()
                }
                outFile
            }

            activity.runOnUiThread {
                if (cancelled.get() || activity.isFinishing || activity.isDestroyed) {
                    busy.set(false)
                    outFile.delete()
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    return@runOnUiThread
                }
                val file = downloaded.getOrNull()
                if (file == null) {
                    busy.set(false)
                    progressDialog.dismiss()
                    showInfoDialog(
                        activity,
                        title = tr("Mise à jour disponible"),
                        message = tr("Impossible de télécharger la mise à jour."),
                        primaryLabel = tr("Ouvrir la page de téléchargement"),
                        secondaryLabel = tr("Fermer")
                    ) {
                        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl))) }
                    }
                    return@runOnUiThread
                }
                cancelBtn.isEnabled = false
                cancelBtn.alpha = 0.4f
                statusLabel.text = tr("Installation de la mise à jour…")
                percentLabel.text = "100 %"
                installSignal.visibility = View.VISIBLE
                commitPackageInstall(activity, file) {
                    busy.set(false)
                    if (progressDialog.isShowing) progressDialog.dismiss()
                }
            }
        }
    }

    private fun commitPackageInstall(activity: Activity, apkFile: File, onFinished: () -> Unit) {
        val appContext = activity.applicationContext
        activeReceiver?.let { prev ->
            runCatching { appContext.unregisterReceiver(prev) }
            activeReceiver = null
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                when (status) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION")
                        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        if (confirm != null) {
                            val launchedOnActivity = !activity.isFinishing && !activity.isDestroyed &&
                                runCatching { activity.startActivity(confirm) }.isSuccess
                            if (!launchedOnActivity) {
                                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { appContext.startActivity(confirm) }
                            }
                        }
                        onFinished()
                    }
                    PackageInstaller.STATUS_SUCCESS -> {
                        runCatching { appContext.unregisterReceiver(this) }
                        if (activeReceiver === this) activeReceiver = null
                        apkFile.delete()
                        onFinished()
                    }
                    else -> {
                        runCatching { appContext.unregisterReceiver(this) }
                        if (activeReceiver === this) activeReceiver = null
                        apkFile.delete()
                        onFinished()
                        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                        if (status != PackageInstaller.STATUS_FAILURE_ABORTED && !msg.isNullOrBlank()) {
                            Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        activeReceiver = receiver
        val filter = IntentFilter(ACTION_INSTALL_COMPLETE)
        if (Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(receiver, filter)
        }

        worker.execute {
            runCatching {
                val installer = appContext.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    apkFile.inputStream().use { input ->
                        session.openWrite("trame-update.apk", 0, apkFile.length()).use { output ->
                            input.copyTo(output)
                            session.fsync(output)
                        }
                    }
                    val callbackIntent = Intent(ACTION_INSTALL_COMPLETE).setPackage(appContext.packageName)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val pending = PendingIntent.getBroadcast(appContext, sessionId, callbackIntent, flags)
                    session.commit(pending.intentSender)
                }
            }.onFailure {
                runCatching { appContext.unregisterReceiver(receiver) }
                if (activeReceiver === receiver) activeReceiver = null
                apkFile.delete()
                activity.runOnUiThread {
                    onFinished()
                    Toast.makeText(appContext, tr("Impossible de télécharger la mise à jour."), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
