package com.lundeen.restockradar

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(32))
        }
        setContentView(ScrollView(this).apply { addView(root) })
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

        heading("Restock Radar", 26f)
        body("Watches TrackaLacker, Reddit, X, Discord (DropNotify) and Facebook, and sends one alert per restock " +
            "that passes your rules. Nothing leaves your phone unless you share the log.")

        val granted = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        heading(if (granted) "✅ Notification access is on" else "⚠️ Notification access is off", 18f)
        button(if (granted) "Notification access settings" else "Turn on notification access") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        val canAlert = NotificationManagerCompat.from(this).areNotificationsEnabled()
        heading(if (canAlert) "✅ Restock alerts are allowed" else "⚠️ Restock alerts are blocked", 18f)
        button("Alert settings (sound, Do Not Disturb)") {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }

        heading("Restocks", 22f)
        body("Your rules: no eBay or TCGplayer · at most ${Rules.maxAbovePct.toInt()}% over MSRP · " +
            "repeats stay quiet for ${Rules.repeatQuietHours.toInt()} hours · no-price restocks still alert · " +
            "drawings, queues and drops coming soon alert as ⏰.")
        button("Test rules on capture log") { replay(store) }
        val feed = Engine.get(this).recent(60)
        if (feed.isEmpty()) body("No restocks yet. New ones appear here as the apps report them.")
        val tf = SimpleDateFormat("EEE h:mm a", Locale.US)
        for (e in feed) {
            val line = eventLine(e, tf)
            root.addView(TextView(this).apply {
                text = line
                textSize = 14f
                setPadding(0, dp(6), 0, dp(10))
                alpha = if (e.status == Status.SKIPPED) 0.45f else 1f
                if (e.status != Status.SKIPPED) setOnClickListener {
                    startActivity(Intent(this@MainActivity, OpenActivity::class.java).putExtra("eventId", e.id))
                }
            })
        }

        heading("Capture", 22f)

        heading("Apps to capture", 18f)
        body("Every app that has sent a notification since setup appears here, with its count. " +
            "Check TrackaLacker, Facebook, X, Reddit and Discord. Only checked apps have their text saved. " +
            "For Discord, only notifications from the DropNotify server are saved.")
        val seen = store.seenCounts()
        val labels = (seen.keys + CaptureStore.DEFAULT_WATCHED).associateWith { appLabel(this, it) }
        for ((pkg, label) in labels.entries.sortedBy { it.value.lowercase() }) {
            root.addView(CheckBox(this).apply {
                text = "$label  (${seen[pkg] ?: 0})\n$pkg"
                isChecked = store.isWatched(pkg)
                setOnCheckedChangeListener { _, on -> store.setWatched(pkg, on) }
            })
        }

        heading("Captured: ${store.count()} notifications", 18f)
        button("Share capture log") { share(store) }
        button("Save log to Downloads") { saveToDownloads(store) }
        button("Copy latest 150 to clipboard") { copyLatest(store) }
        button("Refresh") { render() }
        button("Clear log") {
            store.clear()
            render()
        }

        heading("Latest", 18f)
        val fmt = SimpleDateFormat("MMM d, h:mm:ss a", Locale.US)
        val latest = store.recent(40)
        if (latest.isEmpty()) body("Nothing captured yet.")
        for (o in latest) {
            val ex = o.optJSONObject("extras") ?: JSONObject()
            val title = ex.optString("android.title")
            val text = ex.optString("android.bigText").ifEmpty { ex.optString("android.text") }
            small("${fmt.format(Date(o.optLong("time")))} · ${o.optString("app")}\n$title\n$text")
        }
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

    // --- tiny layout helpers ---

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun heading(s: String, size: Float) = root.addView(TextView(this).apply {
        text = s
        textSize = size
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(18), 0, dp(6))
    })

    private fun body(s: String) = root.addView(TextView(this).apply {
        text = s
        textSize = 15f
        setPadding(0, 0, 0, dp(8))
    })

    private fun small(s: String) = root.addView(TextView(this).apply {
        text = s
        textSize = 13f
        setPadding(0, dp(6), 0, dp(10))
    })

    private fun button(s: String, onClick: () -> Unit) = root.addView(Button(this).apply {
        text = s
        setOnClickListener { onClick() }
    })
}
