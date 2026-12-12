package com.lundeen.restockradar

import android.app.ActivityOptions
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.util.concurrent.ConcurrentHashMap

/** Posts Restock Radar's own notifications: one per restock, updated as more apps report it. */
object Notifier {
    const val CH_ALERT = "restocks"
    const val CH_HEADSUP = "drops"          // drawings, queues, drops coming soon (alerts too)
    private const val OLD_HEADSUP = "headsups"     // the old quiet version

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Restocks", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "One alert per restock that passes your rules"
            enableVibration(true)
        })
        nm.createNotificationChannel(NotificationChannel(CH_HEADSUP, "Drawings, queues & drops", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Drawings opening or closing, queues and drops coming soon"
            enableVibration(true)
        })
        nm.deleteNotificationChannel(OLD_HEADSUP)
    }

    fun handle(ctx: Context, out: Outcome) {
        when (out.action) {
            Action.NEW_ALERT, Action.NEW_HEADSUP -> show(ctx, out.event)
            Action.MERGED -> show(ctx, out.event)   // update with the new source; won't buzz again
            Action.REPEAT, Action.SKIPPED -> Unit
        }
    }

    private fun show(ctx: Context, e: Event) {
        val headsUp = e.kind == Kind.HEADSUP
        ensureChannels(ctx)
        val icon = when (e.kind) {
            Kind.PREORDER -> "📦"
            Kind.LOCAL -> "📍"
            Kind.HEADSUP -> "⏰"
            Kind.RESTOCK -> "🔥"
        }
        val title = "$icon ${e.store ?: "Restock"} · ${e.product}"
        val price = e.price?.let { "\$" + Engine.fmt(it) + if (e.shipping > 0) " + \$${Engine.fmt(e.shipping)} ship" else "" }
        val body = listOfNotNull(price, e.note.takeIf { it.isNotEmpty() }, "via " + e.sources.joinToString(", "))
            .joinToString(" · ")
        val tap = PendingIntent.getActivity(
            ctx, notifId(e),
            Intent(ctx, OpenActivity::class.java).putExtra("eventId", e.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, if (headsUp) CH_HEADSUP else CH_ALERT)
            .setSmallIcon(android.R.drawable.star_big_on)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText("${e.product}\n$body"))
            .setWhen(e.time)
            .setShowWhen(true)
            .setOnlyAlertOnce(true)          // updates (more sources) don't buzz again
            .setAutoCancel(true)
            .setCategory(if (headsUp) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_EVENT)
            .setContentIntent(tap)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(notifId(e), n)
        } catch (_: SecurityException) {
            // Notification permission not granted yet
        }
    }

    private fun notifId(e: Event) = (e.id % Int.MAX_VALUE).toInt()
}

/**
 * The original notifications' tap actions (open that exact post in Reddit, X, ...).
 * Android only lets us hold these in memory, so they're lost if the app is restarted.
 */
object TapTargets {
    private val map = ConcurrentHashMap<Long, Pair<String, PendingIntent>>()

    fun offer(eventId: Long, source: String, pi: PendingIntent?) {
        if (pi == null) return
        val cur = map[eventId]
        // Prefer TrackaLacker (goes straight to the product), otherwise keep the first one.
        if (cur == null || (source == "TrackaLacker" && cur.first != "TrackaLacker")) map[eventId] = source to pi
    }

    fun get(eventId: Long): PendingIntent? = map[eventId]?.second

    fun sourcePackage(source: String?) = when (source) {
        "TrackaLacker" -> "com.trackalacker.app"
        "Reddit" -> "com.reddit.frontpage"
        "X" -> "com.twitter.android"
        "Discord" -> "com.discord"
        "Facebook" -> "com.facebook.katana"
        else -> null
    }
}

/** Invisible screen that opens the best place for a restock, then closes. */
class OpenActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        open(intent.getLongExtra("eventId", -1))
        finish()
    }

    private fun open(id: Long) {
        // 1. The original post, in the app that reported it
        TapTargets.get(id)?.let { pi ->
            try {
                val opts = if (Build.VERSION.SDK_INT >= 34) {
                    @Suppress("DEPRECATION")
                    ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                        .toBundle()
                } else null
                pi.send(this, 0, null, null, null, null, opts)
                return
            } catch (_: Exception) { }
        }
        val e = Engine.get(this).find(id)
        // 2. A link from the post
        e?.link?.let {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))); return } catch (_: Exception) { }
        }
        // 3. The app that reported it
        TapTargets.sourcePackage(e?.sources?.firstOrNull())?.let { pkg ->
            packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it); return }
        }
        startActivity(Intent(this, MainActivity::class.java))
    }
}
