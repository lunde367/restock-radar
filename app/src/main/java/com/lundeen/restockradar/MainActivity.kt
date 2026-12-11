package com.lundeen.restockradar

import android.app.Activity
import android.content.Intent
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
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        root.removeAllViews()
        val store = CaptureStore(this)

        heading("Restock Radar", 26f)
        body("Capture mode: saves notifications from the checked apps so we can learn what they look like. " +
            "It doesn't hide anything yet, and nothing leaves your phone unless you share the log.")

        val granted = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        heading(if (granted) "✅ Notification access is on" else "⚠️ Notification access is off", 18f)
        button(if (granted) "Notification access settings" else "Turn on notification access") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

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

    private fun share(store: CaptureStore) {
        if (!store.logFile.exists()) {
            Toast.makeText(this, "Nothing captured yet", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", store.logFile)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Restock Radar capture log")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Share capture log"))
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
