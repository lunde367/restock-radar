package com.lundeen.restockradar

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var root: LinearLayout
    private var tab = 0                 // 0 = Restocks, 1 = Setup
    private var showSkipped = false
    private var showOtherApps = false

    // Colors (dark theme)
    private val bg = Color.parseColor("#0F1115")
    private val cardBg = Color.parseColor("#1B1E24")
    private val cardBg2 = Color.parseColor("#252932")
    private val textMain = Color.parseColor("#ECEDEF")
    private val textSub = Color.parseColor("#9AA0A8")
    private val accent = Color.parseColor("#B69DF8")
    private val green = Color.parseColor("#7DD3A0")
    private val red = Color.parseColor("#F28B82")
    private val amber = Color.parseColor("#FDD663")
    private val blue = Color.parseColor("#8AB4F8")
    private val orange = Color.parseColor("#FF9E6D")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)
        // Keep content out from under the clock/battery: pad the scroll view itself (content is clipped there)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, b.top, 0, 0)
            root.setPadding(dp(16), dp(16), dp(16), b.bottom + dp(32))
            insets
        }
        window.decorView.setBackgroundColor(bg)
        Notifier.ensureChannels(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        root.removeAllViews()
        val store = CaptureStore(this)
        val listening = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        val canAlert = NotificationManagerCompat.from(this).areNotificationsEnabled()

        // Header
        root.addView(text("Restock Radar", 28f, textMain, bold = true))
        root.addView(text(
            if (listening && canAlert) "● Watching TrackaLacker, Reddit, X, Discord, Facebook" else "● Needs setup",
            13f, if (listening && canAlert) green else red,
        ).apply { setPadding(0, dp(2), 0, dp(14)) })

        if (!listening || !canAlert) {
            val c = card(Color.parseColor("#3A2326"))
            c.addView(text("⚠️  Restock Radar can't work yet", 16f, textMain, bold = true))
            if (!listening) {
                c.addView(text("Notification access is off, so it can't see the other apps' alerts.", 14f, textSub).pad(top = 6))
                c.addView(pill("Turn on notification access", accent, Color.BLACK) {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                })
            }
            if (!canAlert) {
                c.addView(text("Restock Radar's own alerts are blocked.", 14f, textSub).pad(top = 6))
                c.addView(pill("Allow alerts", accent, Color.BLACK) { openAlertSettings() })
            }
            root.addView(c)
        }

        // Tabs
        val tabs = row().apply { setPadding(0, 0, 0, dp(14)) }
        listOf("Restocks", "Setup").forEachIndexed { i, label ->
            tabs.addView(pill(label, if (tab == i) accent else cardBg2, if (tab == i) Color.BLACK else textMain, weight = 1f) {
                tab = i; render()
            }.apply { (layoutParams as LinearLayout.LayoutParams).setMargins(if (i == 0) 0 else dp(6), 0, if (i == 0) dp(6) else 0, 0) })
        }
        root.addView(tabs)

        if (tab == 0) renderRestocks() else renderSetup(store, listening, canAlert)
    }

    // ---------------- Restocks tab

    private fun renderRestocks() {
        val all = Engine.get(this).recent(80)
        val shown = all.filter { it.status != Status.SKIPPED }.take(40)
        val skipped = all.filter { it.status == Status.SKIPPED }

        if (shown.isEmpty()) {
            val c = card(cardBg)
            c.addView(text("No restocks yet", 17f, textMain, bold = true))
            c.addView(text("When TrackaLacker, Reddit, X, DropNotify or the Twin Cities group report a restock that " +
                "passes your rules, it shows up here and you get one alert.", 14f, textSub).pad(top = 6))
            root.addView(c)
        }
        val tf = SimpleDateFormat("EEE h:mm a", Locale.US)
        for (e in shown) root.addView(eventCard(e, tf))

        if (skipped.isNotEmpty()) {
            root.addView(pill(if (showSkipped) "Hide skipped (${skipped.size})" else "Show skipped (${skipped.size})",
                cardBg2, textSub) { showSkipped = !showSkipped; render() })
            if (showSkipped) {
                val c = card(cardBg)
                for (e in skipped.take(40)) {
                    c.addView(text("${e.store ?: "?"} · ${e.product}", 13f, textMain).pad(top = 8))
                    c.addView(text("${tf.format(Date(e.time))} · ${e.reason} · ${e.sources.joinToString()}", 12f, textSub))
                }
                root.addView(c)
            }
        }
    }

    private fun eventCard(e: Event, tf: SimpleDateFormat): View {
        val (label, color) = when (e.kind) {
            Kind.RESTOCK -> "🔥 IN STOCK" to orange
            Kind.PREORDER -> "📦 PRE-ORDER" to blue
            Kind.LOCAL -> "📍 LOCAL" to green
            Kind.HEADSUP -> "⏰ HEADS-UP" to amber
        }
        val c = card(cardBg)
        val top = row().apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(chip(label, color))
        e.store?.let { top.addView(chip(it, textMain).apply { (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(6) }) }
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(text(tf.format(Date(e.time)), 12f, textSub))
        c.addView(top)
        c.addView(text(e.product, 16f, textMain, bold = true).pad(top = 10))
        val price = e.price?.let { "\$" + Engine.fmt(it) + if (e.shipping > 0) " + \$${Engine.fmt(e.shipping)} ship" else "" }
        val noteColor = if (e.note.contains("MSRP", true) && !e.note.contains("above", true)) green else textSub
        val detail = row().apply { setPadding(0, dp(4), 0, 0) }
        price?.let { detail.addView(text("$it  ", 14f, textMain, bold = true)) }
        if (e.note.isNotEmpty()) detail.addView(text(e.note, 14f, noteColor))
        c.addView(detail)
        c.addView(text("via " + e.sources.joinToString(" · "), 12f, textSub).pad(top = 8))
        c.setOnClickListener {
            startActivity(Intent(this, OpenActivity::class.java).putExtra("eventId", e.id))
        }
        return c
    }

    // ---------------- Setup tab

    private fun renderSetup(store: CaptureStore, listening: Boolean, canAlert: Boolean) {
        // Status
        val s = card(cardBg)
        s.addView(text("Status", 17f, textMain, bold = true))
        s.addView(statusRow(listening, "Notification access", "Reads the other apps' alerts") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        s.addView(statusRow(canAlert, "Restock alerts", "Sound and Do Not Disturb: tap to change") { openAlertSettings() })
        root.addView(s)

        // Rules
        val r = card(cardBg)
        r.addView(text("Your rules", 17f, textMain, bold = true))
        listOf(
            "🚫  No eBay or TCGplayer",
            "💲  At most ${Rules.maxAbovePct.toInt()}% over MSRP",
            "🔁  Same product at the same store stays quiet for ${Rules.repeatQuietHours.toInt()} hours, " +
                "unless it's ${Rules.priceDropPct.toInt()}%+ cheaper",
            "❓  Restocks with no price still alert",
            "⏰  Drawings, queues and drops alert in their own category",
        ).forEach { r.addView(text(it, 14f, textMain).pad(top = 8)) }
        r.addView(pill("Test rules on capture log", accent, Color.BLACK) { replay(store) })
        root.addView(r)

        // Sources
        val seen = store.seenCounts()
        val restockApps = (CaptureStore.DEFAULT_WATCHED + seen.keys.filter { it.contains("trackalacker", true) })
            .associateWith { appLabel(this, it) }
        val src = card(cardBg)
        src.addView(text("Restock apps", 17f, textMain, bold = true))
        src.addView(text("Notifications seen since setup. Discord: DropNotify only. Facebook: Twin Cities group only.", 13f, textSub).pad(top = 4))
        for ((pkg, label) in restockApps.entries.sortedBy { it.value.lowercase() }) {
            src.addView(switchRow(label, plural(seen[pkg] ?: 0, "notification"), store.isWatched(pkg)) { on -> store.setWatched(pkg, on) })
        }
        if (restockApps.keys.none { it.contains("trackalacker") }) {
            src.addView(text("TrackaLacker will appear here after its first alert.", 13f, amber).pad(top = 8))
        }
        val others = seen.keys.filter { it !in restockApps.keys }
        if (others.isNotEmpty()) {
            src.addView(pill(if (showOtherApps) "Hide other apps" else "Other apps (${others.size})", cardBg2, textSub) {
                showOtherApps = !showOtherApps; render()
            })
            if (showOtherApps) {
                src.addView(text("Only turn these on if one of them posts restocks.", 12f, textSub).pad(top = 4))
                for (pkg in others.sortedBy { appLabel(this, it).lowercase() }) {
                    src.addView(switchRow(appLabel(this, pkg), plural(seen[pkg] ?: 0, "notification"), store.isWatched(pkg)) { on ->
                        store.setWatched(pkg, on)
                    })
                }
            }
        }
        root.addView(src)

        // Capture log
        val log = card(cardBg)
        log.addView(text("Capture log", 17f, textMain, bold = true))
        log.addView(text("${store.count()} notifications saved on this phone. Send it to Claude to tune the rules.", 13f, textSub).pad(top = 4))
        log.addView(pill("Save log to Downloads", cardBg2, textMain) { saveToDownloads(store) })
        log.addView(pill("Share log", cardBg2, textMain) { share(store) })
        log.addView(pill("Copy latest 150", cardBg2, textMain) { copyLatest(store) })
        log.addView(pill("Clear log", cardBg2, red) { store.clear(); render() })
        root.addView(log)

        root.addView(text("Version ${appVersion()}", 12f, textSub).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
    }

    private fun plural(n: Int, word: String) = "$n $word" + if (n == 1) "" else "s"

    private fun openAlertSettings() {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }

    // ---------------- small UI building blocks

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun TextView.pad(top: Int = 0): TextView = apply { setPadding(paddingLeft, dp(top), paddingRight, paddingBottom) }

    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun card(color: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color, 18)
        setPadding(dp(16), dp(14), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(12) }
    }

    private fun chip(s: String, color: Int) = TextView(this).apply {
        text = s
        textSize = 11f
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        background = rounded(Color.argb(46, Color.red(color), Color.green(color), Color.blue(color)), 10)
        setPadding(dp(8), dp(3), dp(8), dp(3))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    private fun pill(s: String, fill: Int, fg: Int, weight: Float = 0f, onClick: () -> Unit) = TextView(this).apply {
        text = s
        textSize = 15f
        setTextColor(fg)
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        background = rounded(fill, 24)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = (if (weight > 0f) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
        else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            .apply { if (weight == 0f) topMargin = dp(10) }
        setOnClickListener { onClick() }
    }

    private fun statusRow(ok: Boolean, title: String, sub: String, onClick: () -> Unit): View {
        val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
        r.addView(text(if (ok) "✅" else "⚠️", 18f, textMain).apply { setPadding(0, 0, dp(12), 0) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(title + if (ok) " — on" else " — off", 15f, if (ok) textMain else red, bold = true))
        col.addView(text(sub, 12f, textSub))
        r.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(text("›", 22f, textSub))
        r.setOnClickListener { onClick() }
        return r
    }

    private fun switchRow(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit): View {
        val r = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, 0) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(title, 15f, textMain, bold = true))
        col.addView(text(sub, 12f, textSub))
        r.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(Switch(this).apply {
            isChecked = on
            setOnCheckedChangeListener { _, v -> onChange(v) }
        })
        return r
    }

    private fun eventLine(e: Event, tf: SimpleDateFormat): String {
        val icon = when {
            e.status == Status.SKIPPED -> "🔕"
            e.kind == Kind.HEADSUP -> "⏰"
            e.kind == Kind.PREORDER -> "📦"
            e.kind == Kind.LOCAL -> "📍"
            else -> "🔥"
        }
        val price = e.price?.let { "\$" + Engine.fmt(it) + if (e.shipping > 0) " + \$${Engine.fmt(e.shipping)} ship" else "" }
        val detail = listOfNotNull(price, e.note.takeIf { it.isNotEmpty() }).joinToString(" · ")
        val status = if (e.status == Status.SKIPPED) "skipped: ${e.reason}" else "via ${e.sources.joinToString(", ")}"
        return "$icon ${e.store ?: "?"} · ${e.product}\n$detail\n${tf.format(Date(e.time))} · $status"
    }

    /** Runs every captured notification through the rules (no alerts sent) and shows what would have happened. */
    private fun replay(store: CaptureStore) {
        if (!store.logFile.exists()) {
            Toast.makeText(this, "Nothing captured yet", Toast.LENGTH_SHORT).show()
            return
        }
        val engine = Engine(null)
        val counts = linkedMapOf<String, Int>()
        val lines = store.logFile.readLines()
            .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
            .sortedBy { it.optLong("time") }
        for (o in lines) {
            when (val r = Parser.parse(o)) {
                is Parser.Result.Skip -> counts[r.reason] = (counts[r.reason] ?: 0) + 1
                is Parser.Result.Ok -> {
                    val out = engine.process(r.p)
                    val k = when (out.action) {
                        Action.NEW_ALERT -> "🔥 alert"
                        Action.NEW_HEADSUP -> "⏰ drawing / queue / drop alert"
                        Action.MERGED -> "merged into an alert (no buzz)"
                        Action.REPEAT -> "repeat within ${Rules.repeatQuietHours.toInt()}h (no buzz)"
                        Action.SKIPPED -> "skipped: " + out.event.reason.replace(Regex("""\d+% above.*"""), "too far over MSRP")
                    }
                    counts[k] = (counts[k] ?: 0) + 1
                }
            }
        }
        val tf = SimpleDateFormat("EEE h:mm a", Locale.US)
        val alerts = engine.events.filter { it.status != Status.SKIPPED }
        val text = buildString {
            append("${lines.size} notifications →\n\n")
            counts.entries.sortedByDescending { it.value }.forEach { append("${it.value} × ${it.key}\n") }
            append("\nWhat you'd have been alerted about:\n\n")
            alerts.forEach { append(eventLine(it, tf)).append("\n\n") }
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Rules test")
            .setMessage(text)
            .setPositiveButton("OK", null)
            .show()
    }

    /** Copies the log to a .txt file, since some apps won't accept a .jsonl file. */
    private fun exportFile(store: CaptureStore): java.io.File? {
        if (!store.logFile.exists() || store.count() == 0) {
            Toast.makeText(this, "Nothing captured yet", Toast.LENGTH_SHORT).show()
            return null
        }
        val dir = java.io.File(filesDir, "export").apply { mkdirs() }
        val out = java.io.File(dir, "restock-radar-log.txt")
        store.logFile.copyTo(out, overwrite = true)
        return out
    }

    private fun share(store: CaptureStore) {
        val file = exportFile(store) ?: return
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Restock Radar capture log")
                clipData = ClipData.newRawUri("Restock Radar capture log", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "Share capture log"))
        } catch (e: Exception) {
            Toast.makeText(this, "Share failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** Saves a copy to the phone's Downloads folder, where any app's file picker can find it. */
    private fun saveToDownloads(store: CaptureStore) {
        val file = exportFile(store) ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, "Needs Android 10 or newer", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val name = "restock-radar-log-" +
                SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date()) + ".txt"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("couldn't create the file")
            contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            Toast.makeText(this, "Saved to Downloads as $name", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** Copies the newest 150 captures as text, to paste straight into a chat. */
    private fun copyLatest(store: CaptureStore) {
        if (!store.logFile.exists()) {
            Toast.makeText(this, "Nothing captured yet", Toast.LENGTH_SHORT).show()
            return
        }
        val text = store.logFile.readLines().takeLast(150).joinToString("\n")
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Restock Radar log", text))
        Toast.makeText(this, "Copied ${text.length / 1000}K characters", Toast.LENGTH_LONG).show()
    }

}
