package com.lundeen.restockradar

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Your rules. Change these to tweak what alerts you. */
object Rules {
    var maxAbovePct = 10.0                    // alert only if price is at most this % over MSRP
    var repeatQuietHours = 24.0               // same product + store again within this = no new alert...
    var priceDropPct = 5.0                    // ...unless it's at least this much cheaper than last time
    var mergeMinutes = 10.0                   // reports this close together count as one restock
    var alertWhenNoPrice = true               // DropNotify and Facebook rarely include a price
    val blockedStores = setOf("eBay", "TCGplayer")

    /** Your MSRP list: first match wins. Used when a price is given, to double-check the source's label. */
    val msrpTable: List<Pair<Regex, Double>> = listOf(
        r("30th.*(ultra.?premium|\\bupc\\b)") to 179.99,
        r("30th.*mini tin display") to 120.00,
        r("30th.*figure collection") to 29.99,
        r("30th.*booster bundle") to 24.99,
        r("30th.*\\btin\\b") to 21.99,
        r("elite trainer box|\\betb\\b") to 49.99,
    )

    private fun r(p: String) = Regex(p, RegexOption.IGNORE_CASE)
}

enum class Status { ALERT, HEADSUP, SKIPPED }

data class Event(
    val id: Long,
    val time: Long,
    val kind: Kind,
    val store: String?,
    val product: String,
    val price: Double?,
    val shipping: Double,
    val note: String,                  // e.g. "MSRP", "6% above your $49.99 MSRP"
    var link: String?,
    val keywords: Set<String>,
    val sources: MutableList<String>,
    val status: Status,
    val reason: String,                // why it was skipped, if it was
    var lastSeen: Long,
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("time", time); put("kind", kind.name); put("store", store ?: JSONObject.NULL)
        put("product", product); put("price", price ?: JSONObject.NULL); put("shipping", shipping)
        put("note", note); put("link", link ?: JSONObject.NULL); put("keywords", JSONArray(keywords.toList()))
        put("sources", JSONArray(sources)); put("status", status.name); put("reason", reason); put("lastSeen", lastSeen)
    }

    companion object {
        fun fromJson(o: JSONObject): Event {
            val kw = o.optJSONArray("keywords") ?: JSONArray()
            val src = o.optJSONArray("sources") ?: JSONArray()
            return Event(
                o.getLong("id"), o.getLong("time"), Kind.valueOf(o.getString("kind")),
                if (o.isNull("store")) null else o.getString("store"), o.getString("product"),
                if (o.isNull("price")) null else o.getDouble("price"), o.optDouble("shipping", 0.0),
                o.optString("note"), if (o.isNull("link")) null else o.getString("link"),
                (0 until kw.length()).map { kw.getString(it) }.toSet(),
                (0 until src.length()).map { src.getString(it) }.toMutableList(),
                Status.valueOf(o.getString("status")), o.optString("reason"), o.optLong("lastSeen"),
            )
        }
    }
}

/** What to do with one parsed notification. */
data class Outcome(val event: Event, val action: Action)

enum class Action {
    NEW_ALERT,      // loud notification
    NEW_HEADSUP,    // quiet notification
    MERGED,         // another app reported the same restock: update the existing notification silently
    REPEAT,         // seen recently: nothing
    SKIPPED,        // filtered out by your rules
}

/**
 * Filters, merges and remembers restock events. Pass file = null for a throwaway engine (tests, replays).
 */
class Engine(private val file: File?) {

    val events = ArrayList<Event>()
    private var lastId = 0L

    init {
        val f = file
        if (f != null && f.exists()) runCatching {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) events.add(Event.fromJson(arr.getJSONObject(i)))
            lastId = events.maxOfOrNull { it.id } ?: 0L
        }
    }

    @Synchronized
    fun process(p: Parsed): Outcome {
        val kw = keywords(p.product)
        val loudKind = p.kind != Kind.HEADSUP

        // 1. Stores you don't want
        if (p.store != null && p.store in Rules.blockedStores) return skip(p, kw, "${p.store} isn't wanted")

        // 2. Price
        val (priceOk, note) = priceCheck(p)
        if (!priceOk) return skip(p, kw, note)

        // 3. Already reported?
        val match = events.lastOrNull {
            it.status != Status.SKIPPED &&
                (it.kind != Kind.HEADSUP) == loudKind &&
                p.time - it.lastSeen <= Rules.repeatQuietHours * 3_600_000 &&
                sameStore(it.store, p.store) && similar(kw, it.keywords)
        }
        val newTotal = p.price?.plus(p.shipping)
        val oldTotal = match?.let { m -> m.price?.plus(m.shipping) }
        val priceDrop = match != null && newTotal != null && oldTotal != null &&
            newTotal <= oldTotal * (1 - Rules.priceDropPct / 100)
        if (match != null && !priceDrop) {
            val newSource = p.source !in match.sources
            if (newSource) match.sources.add(p.source)
            if (match.link == null) match.link = p.link
            match.lastSeen = maxOf(match.lastSeen, p.time)
            save()
            val merged = newSource && p.time - match.time <= Rules.mergeMinutes * 60_000
            return Outcome(match, if (merged) Action.MERGED else Action.REPEAT)
        }

        // 4. New
        val noPrice = p.price == null
        val status = when {
            !loudKind -> Status.HEADSUP
            noPrice && !Rules.alertWhenNoPrice -> Status.HEADSUP
            else -> Status.ALERT
        }
        val fullNote = if (priceDrop) "$note · ↓ was \$${fmt(oldTotal!!)}" else note
        val e = newEvent(p, kw, fullNote, status, "")
        return Outcome(e, if (status == Status.ALERT) Action.NEW_ALERT else Action.NEW_HEADSUP)
    }

    fun find(id: Long): Event? = synchronized(this) { events.firstOrNull { it.id == id } }

    fun recent(n: Int): List<Event> = synchronized(this) { events.takeLast(n).reversed() }

    // ---- rules

    private fun priceCheck(p: Parsed): Pair<Boolean, String> {
        val label = p.label
        val price = p.price
        val msrp = msrpFor(p.product)
        if (msrp != null && price != null) {
            val count = packCount(p.product)
            val target = msrp * count
            val total = price + p.shipping
            val pct = (total - target) / target * 100
            val what = if (count > 1) "$count × \$${fmt(msrp)}" else "\$${fmt(msrp)}"
            val note = when {
                pct > 0.5 -> "${pct.toInt()}% above your $what MSRP"
                pct < -0.5 -> "${(-pct).toInt()}% below your $what MSRP"
                else -> "at your $what MSRP"
            }
            return (pct <= Rules.maxAbovePct) to note
        }
        if (label != null && label.equals("Above MSRP", true)) return false to "Above MSRP"
        return true to (label ?: if (price == null) "no price given" else "MSRP unknown")
    }

    private fun msrpFor(product: String): Double? {
        val l = product.lowercase()
        if (" and " in l || "+" in l || " & " in l) return null     // combo listings: trust the label
        if ("pokemon center" in l || "pokémon center" in l) return null
        return Rules.msrpTable.firstOrNull { it.first.containsMatchIn(product) }?.second
    }

    private fun packCount(product: String): Int =
        Regex("""-\s*(\d+)\s*ct\b""", RegexOption.IGNORE_CASE).find(product)?.groupValues?.get(1)?.toIntOrNull() ?: 1

    // ---- matching

    private fun sameStore(a: String?, b: String?) = a == null || b == null || a.equals(b, true)

    private fun skip(p: Parsed, kw: Set<String>, reason: String): Outcome {
        val e = newEvent(p, kw, reason, Status.SKIPPED, reason)
        return Outcome(e, Action.SKIPPED)
    }

    private fun newEvent(p: Parsed, kw: Set<String>, note: String, status: Status, reason: String): Event {
        lastId = maxOf(lastId + 1, p.time)
        val e = Event(lastId, p.time, p.kind, p.store, p.product, p.price, p.shipping, note, p.link,
            kw, mutableListOf(p.source), status, reason, p.time)
        events.add(e)
        // Keep the last 2 days, at most 300 events
        val cutoff = p.time - 48 * 3_600_000L
        events.removeAll { it.lastSeen < cutoff }
        while (events.size > 300) events.removeAt(0)
        save()
        return e
    }

    private fun save() {
        val f = file ?: return
        runCatching { f.writeText(JSONArray(events.map { it.toJson() }).toString()) }
    }

    companion object {
        private val STOP = setOf(
            "pokemon", "pokémon", "tcg", "trading", "card", "cards", "game", "games", "the", "and", "of", "at", "in",
            "for", "is", "a", "an", "on", "with", "to", "now", "up", "live", "drop", "dropped", "restock", "restocked",
            "stock", "back", "invite", "only", "checking", "out", "still", "going", "available", "pre", "order",
            "scarlet", "violet", "mega", "evolution", "series", "set", "new", "msrp", "about", "above", "below",
        )

        /** Words that identify a product, so different wordings of the same thing match. */
        fun keywords(s: String): Set<String> = s.lowercase().replace('é', 'e')
            .split(Regex("""[^a-z0-9]+""")).filter { it.isNotEmpty() }
            .flatMap {
                when (it) {
                    "etb" -> listOf("elite", "trainer", "box")
                    "upc" -> listOf("ultra", "premium", "collection")
                    else -> listOf(it)
                }
            }
            .filter { it !in STOP && !(it.all(Char::isDigit) && it.length > 2) }
            .toSet()

        /** Two products match if most of the shorter one's keywords appear in the other. */
        fun similar(a: Set<String>, b: Set<String>): Boolean {
            val m = minOf(a.size, b.size)
            if (m < 2) return false
            val shared = a.intersect(b).size
            return shared.toDouble() / m >= 0.7
        }

        fun fmt(d: Double) = if (d % 1.0 == 0.0) d.toInt().toString() else String.format("%.2f", d)

        @Volatile private var instance: Engine? = null

        fun get(ctx: android.content.Context): Engine = instance ?: synchronized(this) {
            instance ?: Engine(File(ctx.filesDir, "events.json")).also { instance = it }
        }
    }
}
