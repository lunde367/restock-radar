package com.lundeen.restockradar

import android.app.Notification
import android.content.Context
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android calls this whenever any app posts a notification (once Notification access is on).
 * Saves notifications from the checked apps to the capture log, then sends restocks through your rules.
 * It doesn't hide or change the original notifications yet.
 */
class CaptureService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        capture(sbn, alreadyShowing = false)
    }

    /** When access is turned on (or the service restarts), also record what's already in the notification shade. */
    override fun onListenerConnected() {
        val store = CaptureStore(this)
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        for (sbn in active) {
            if (store.alreadyCaptured(sbn.key, sbn.postTime)) continue
            capture(sbn, alreadyShowing = true)
        }
    }

    private fun capture(sbn: StatusBarNotification, alreadyShowing: Boolean) {
        if (sbn.packageName == packageName) return
        val store = CaptureStore(this)
        if (!alreadyShowing) store.noteSeen(sbn.packageName)
        if (!store.isWatched(sbn.packageName)) return
        runCatching {
            val o = toJson(sbn)
            if (!CaptureStore.passesFilter(sbn.packageName, o.toString())) return@runCatching
            if (alreadyShowing) o.put("capturedFromShade", true)
            store.append(o.toString())
            store.markCaptured(sbn.key, sbn.postTime)
            // Notifications that were already showing when access turned on are only logged, not alerted.
            if (!alreadyShowing) process(o, sbn)
        }
    }

    /** Runs a new notification through the parser and your rules, then alerts if it passes. */
    private fun process(o: JSONObject, sbn: StatusBarNotification) {
        val r = Parser.parse(o)
        if (r !is Parser.Result.Ok) return
        val out = Engine.get(this).process(r.p)
        if (out.action != Action.SKIPPED) TapTargets.offer(out.event.id, r.p.source, sbn.notification.contentIntent)
        Notifier.handle(this, out)
    }

    private fun toJson(sbn: StatusBarNotification): JSONObject {
        val n = sbn.notification
        return JSONObject().apply {
            put("time", sbn.postTime)
            put("package", sbn.packageName)
            put("app", appLabel(this@CaptureService, sbn.packageName))
            put("key", sbn.key)
            put("id", sbn.id)
            put("tag", sbn.tag ?: JSONObject.NULL)
            put("channel", n.channelId ?: JSONObject.NULL)
            put("category", n.category ?: JSONObject.NULL)
            put("group", n.group ?: JSONObject.NULL)
            put("isGroupSummary", (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0)
            put("hasTapAction", n.contentIntent != null)
            put("actions", JSONArray((n.actions ?: emptyArray()).map { it.title?.toString() ?: "" }))
            put("extras", bundleToJson(n.extras))
        }
    }
}

/** Turns a notification's extras (title, text, big text, message lines, ...) into JSON. Images are just noted. */
fun bundleToJson(b: Bundle?): JSONObject {
    val o = JSONObject()
    if (b == null) return o
    for (k in b.keySet()) {
        @Suppress("DEPRECATION")
        val v = runCatching { b.get(k) }.getOrNull() ?: continue
        val j: Any = when (v) {
            is CharSequence -> v.toString()
            is Number, is Boolean -> v
            is Bundle -> bundleToJson(v)
            is Array<*> -> JSONArray(v.map { item ->
                when (item) {
                    null -> JSONObject.NULL
                    is CharSequence -> item.toString()
                    is Bundle -> bundleToJson(item)
                    else -> "<" + item.javaClass.simpleName + ">"
                }
            })
            else -> "<" + v.javaClass.simpleName + ">"
        }
        o.put(k, j)
    }
    return o
}

fun appLabel(ctx: Context, pkg: String): String = try {
    val pm = ctx.packageManager
    @Suppress("DEPRECATION")
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
} catch (e: Exception) {
    pkg
}
