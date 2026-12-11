package com.lundeen.restockradar

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Stores which apps to capture, how many notifications each app has sent,
 * and the capture log itself (one JSON object per line, in the app's private storage).
 */
class CaptureStore(private val context: Context) {

    private val prefs = context.getSharedPreferences("capture", Context.MODE_PRIVATE)

    val logFile: File get() = File(context.filesDir, "captures.jsonl")

    fun watched(): Set<String> = prefs.getStringSet("watched", null) ?: DEFAULT_WATCHED

    fun isWatched(pkg: String): Boolean =
        pkg in watched() ||
            ((pkg in DEFAULT_WATCHED || pkg.contains("trackalacker", ignoreCase = true)) && pkg !in unwatched())

    fun setWatched(pkg: String, on: Boolean) {
        val w = watched().toMutableSet()
        val u = unwatched().toMutableSet()
        if (on) { w.add(pkg); u.remove(pkg) } else { w.remove(pkg); u.add(pkg) }
        prefs.edit().putStringSet("watched", w).putStringSet("unwatched", u).apply()
    }

    private fun unwatched(): Set<String> = prefs.getStringSet("unwatched", null) ?: emptySet()

    /** Only the app's package name and a count are kept for apps that aren't checked. */
    @Synchronized
    fun noteSeen(pkg: String) {
        val seen = seenCounts().toMutableMap()
        seen[pkg] = (seen[pkg] ?: 0) + 1
        prefs.edit().putString("seen", JSONObject(seen as Map<*, *>).toString()).apply()
    }

    fun seenCounts(): Map<String, Int> {
        val o = JSONObject(prefs.getString("seen", "{}") ?: "{}")
        return o.keys().asSequence().associateWith { o.optInt(it) }
    }

    @Synchronized
    fun append(line: String) {
        logFile.appendText(line + "\n")
    }

    /** Remembers recent (key, post time) pairs so the same notification isn't logged twice. */
    fun alreadyCaptured(key: String, time: Long): Boolean =
        (prefs.getStringSet("recentKeys", null) ?: emptySet()).contains("$key@$time")

    @Synchronized
    fun markCaptured(key: String, time: Long) {
        val s = (prefs.getStringSet("recentKeys", null) ?: emptySet()).toMutableList()
        s.add("$key@$time")
        prefs.edit().putStringSet("recentKeys", s.takeLast(300).toSet()).apply()
    }

    fun recent(n: Int): List<JSONObject> {
        if (!logFile.exists()) return emptyList()
        return logFile.readLines()
            .takeLast(n)
            .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
            .reversed()
    }

    fun count(): Int = if (logFile.exists()) logFile.useLines { it.count() } else 0

    fun clear() {
        logFile.delete()
    }

    companion object {
        /** Facebook, X, Reddit and Discord. TrackaLacker is picked up automatically by name. */
        val DEFAULT_WATCHED = setOf(
            "com.facebook.katana",
            "com.twitter.android",
            "com.reddit.frontpage",
            "com.discord",
        )

        /**
         * Apps where only some notifications are saved: the notification's text must mention this.
         * Discord: only the DropNotify server, not your other chats.
         */
        val ONLY_IF_MENTIONS = mapOf(
            "com.discord" to "dropnotify",
        )

        fun passesFilter(pkg: String, notificationJson: String): Boolean {
            val need = ONLY_IF_MENTIONS[pkg] ?: return true
            return notificationJson.contains(need, ignoreCase = true)
        }
    }
}
