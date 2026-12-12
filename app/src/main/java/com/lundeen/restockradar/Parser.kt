package com.lundeen.restockradar

import org.json.JSONObject

enum class Kind { RESTOCK, PREORDER, LOCAL, HEADSUP }

/** One notification, turned into what we care about. */
data class Parsed(
    val source: String,        // TrackaLacker, Reddit, X, Discord, Facebook
    val kind: Kind,
    val store: String?,        // "Walmart", "Best Buy", ... (null if unknown)
    val product: String,
    val price: Double?,
    val shipping: Double,
    val label: String?,        // "MSRP", "About MSRP", "Above MSRP", ...
    val link: String?,
    val time: Long,
)

/**
 * Reads a captured notification (the same JSON the capture log saves) and decides what it is.
 * Formats are based on real notifications from the capture logs.
 */
object Parser {

    sealed class Result {
        data class Ok(val p: Parsed) : Result()
        data class Skip(val reason: String) : Result()
    }

    /** @PokemonRestocks on X ("Pokemon TCG Restocks & News"). */
    const val X_AUTHOR_ID = "1327781541624377344"

    private val IC = RegexOption.IGNORE_CASE
    private val PRICE = Regex("""\$\s?([\d,]+(?:\.\d{1,2})?)""")
    private val LABEL = Regex("""\(\s*(~\s?MSRP|About MSRP|Above MSRP|Below MSRP|MSRP)\s*\)""", IC)
    private val SHIPPING = Regex("""\(\+\$([\d,]+(?:\.\d{1,2})?) shipping\)""", IC)
    private val URL = Regex("""(https?://[^\s)>\]]+|\b(?:buff\.ly|howl\.link|bit\.ly|costco\.com|target\.com|walmart\.com|bestbuy\.com)/[^\s)>\]]+)""")

    fun parse(o: JSONObject): Result {
        if (o.optBoolean("isGroupSummary")) return Result.Skip("bundle summary")
        val pkg = o.optString("package")
        val ex = o.optJSONObject("extras") ?: JSONObject()
        val title = clean(ex.optString("android.title"))
        val text = clean(ex.optString("android.bigText").ifEmpty { ex.optString("android.text") })
        val time = o.optLong("time")
        return when {
            pkg.contains("trackalacker") -> trackaLacker(title, text, time)
            pkg == "com.reddit.frontpage" -> reddit(ex, title, text, time)
            pkg == "com.discord" -> discord(ex, title, text, time)
            pkg == "com.twitter.android" -> x(o, ex, title, text, time)
            pkg == "com.facebook.katana" -> facebook(ex, title, text, time)
            else -> Result.Skip("not a restock app")
        }
    }

    // ---- TrackaLacker: "IN STOCK at Walmart!" / "Pokemon X in stock for $74.99 (Above MSRP) • Affiliate"

    private fun trackaLacker(title: String, text: String, time: Long): Result {
        val inStock = Regex("""^IN STOCK at (.+?)!?$""", IC).find(title)
        val preorder = title.contains("pre-order", true) || text.contains("available for pre-order", true)
        if (inStock == null && !preorder) return Result.Skip("TrackaLacker: unknown alert type")
        val store = inStock?.groupValues?.get(1)
            ?: Regex(""" at (.+?) for \$""", IC).find(text)?.groupValues?.get(1)
        val product = text.split(Regex(""" (?:is )?(?:in stock for|available for pre-order at) """, IC))[0]
            .trim().trimEnd('…', '.', ' ')
        return Result.Ok(Parsed("TrackaLacker", if (preorder) Kind.PREORDER else Kind.RESTOCK,
            canonStore(store), cleanName(product), price(text), shipping(text), label(text), null, time))
    }

    // ---- Reddit bot: "Pokemon X is in stock at Walmart for $34.97 (MSRP) (originally $49.97)"

    private fun reddit(ex: JSONObject, title: String, text: String, time: Long): Result {
        if (ex.optString("com.reddit.notification.type") != "SUBREDDIT_UPDATES_ALL") return Result.Skip("Reddit: suggested post")
        if (!title.contains("PokemonRestocks", true)) return Result.Skip("Reddit: other subreddit")
        val m = Regex("""^(.+?) is (in stock|available for pre-order) at (.+?) for \$""", IC).find(text)
            ?: return Result.Skip("Reddit: chatter")
        val kind = if (m.groupValues[2].contains("pre", true)) Kind.PREORDER else Kind.RESTOCK
        return Result.Ok(Parsed("Reddit", kind, canonStore(m.groupValues[3]), cleanName(m.groupValues[1]),
            price(text), shipping(text), label(text), null, time))
    }

    // ---- Discord DropNotify: "DropNotify #🆓︱walmart: Walmart Alerts" / "Pokemon X N GT Collectibles RESTOCKED @Walmart Alerts"

    private fun discord(ex: JSONObject, title: String, text: String, time: Long): Result {
        val conv = clean(ex.optString("android.conversationTitle")).ifEmpty { title.substringBefore(":") }
        if (!conv.contains("DropNotify", true)) return Result.Skip("Discord: other server")
        val channel = conv.substringAfterLast('︱').substringAfterLast('#').trim().lowercase()
        if (channel.contains("deal")) return Result.Skip("Discord: deals channel")
        val sender = title.substringAfter(": ", "")
        val restocked = Regex("""\b(RESTOCKED|BACK IN STOCK|IN STOCK)\b""").find(text)
        if (restocked != null) {
            val product = text.substring(0, restocked.range.first).trim()
                .replace(Regex("""\s+N(\s+.*)?$"""), "")   // "... N GT Collectibles" = a marketplace seller
                .trim()
            val store = findStore(channel) ?: findStore(sender)
            return Result.Ok(Parsed("Discord", Kind.RESTOCK, store, cleanName(product),
                price(text), shipping(text), label(text), link(text), time))
        }
        val headline = text.lines().map { it.trim().trimStart('#', ' ').trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("@") } ?: text
        return Result.Ok(Parsed("Discord", Kind.HEADSUP, findStore(text), shortName(headline),
            null, 0.0, null, link(text), time))
    }

    // ---- X @PokemonRestocks: free text, e.g. "Prismatic Evolutions ETB Checking Out for $49.99 at Best Buy with Invite!"

    private fun x(o: JSONObject, ex: JSONObject, title: String, text: String, time: Long): Result {
        if (o.optString("channel").contains("recommendations")) return Result.Skip("X: suggested post")
        val author = ex.opt("com.x.notifications.NEW_POSTS_AUTHOR_ID")?.toString() ?: ""
        if (author != X_AUTHOR_ID && !title.contains("Pokemon TCG Restocks", true)) return Result.Skip("X: other account")
        val headline = text.lines().firstOrNull { it.isNotBlank() }?.trim() ?: return Result.Skip("X: empty")
        val l = headline.lowercase()
        val later = listOf("drawing", "queue", "closing soon", "dropping soon", "coming soon", "tomorrow",
            "tonight", "reminder", "expected").any { l.contains(it) }
        val live = listOf(" up at", "live at", "live!", "in stock", "in/out of stock", "still going", "restock",
            "checking out", "available", "back at", "dropped").any { l.contains(it) }
        val kind = if (live && !later) Kind.RESTOCK else Kind.HEADSUP
        return Result.Ok(Parsed("X", kind, findStore(headline), shortName(headline),
            price(headline), shipping(text), label(text), link(text), time))
    }

    // ---- Facebook: only posts from the Twin Cities group (local, usually no price)

    private fun facebook(ex: JSONObject, title: String, text: String, time: Long): Result {
        val all = "$title $text ${ex.optString("android.subText")}"
        if (!all.contains("Twin Cities", true)) return Result.Skip("Facebook: not the Twin Cities group")
        return Result.Ok(Parsed("Facebook", Kind.LOCAL, findStore(all), text.ifEmpty { title },
            price(text), 0.0, null, null, time))
    }

    // ---- helpers

    /** "Pokemon - Trading Card Game Scarlet Violet - Prismatic Evolutions ETB" -> "Prismatic Evolutions ETB" */
    fun cleanName(s: String): String {
        var t = s.trim()
        val prefixes = listOf(
            Regex("""^pok[eé]mon\s*(-\s*)?(tcg|trading card games?)\s*:?\s*(-\s*)?""", IC),
            Regex("""^(scarlet\s*(&|and)?\s*violet|sv)\s*-\s*""", IC),
            Regex("""^pok[eé]mon\s+""", IC),
            Regex("""^tcg\s*:?\s*""", IC),
        )
        repeat(3) { prefixes.forEach { t = t.replace(it, "").trim() } }
        t = t.replace(Regex("""elite\s+trainer\s+box(es)?""", IC), "ETB")
            .replace(Regex("""ultra[\s-]*premium\s+collection""", IC), "UPC")
        return t.ifEmpty { s.trim() }
    }

    /** A post headline cut down to what it's about: drops emoji and "... up at Macy's for any rewards!" */
    fun shortName(s: String): String {
        var t = s.replace(Regex("""[\x{1F000}-\x{1FAFF}\x{2600}-\x{27BF}\x{FE0F}\x{200D}]"""), "").trim()
        t = t.replace(Regex("""\s+(up at|live at|now live|is live|checking out|still going|in stock at|back at|restocked at|available at)\b.*$""", IC), "")
        t = t.trimEnd('!', '.', ' ', ':')
        return cleanName(t).ifEmpty { s.trim() }
    }

    fun clean(s: String): String = s.replace("⁨", "").replace("⁩", "")
        .replace("\\|", "|").replace(Regex("""[ \t]+"""), " ").trim()

    private fun price(s: String) = PRICE.find(s)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
    private fun shipping(s: String) = SHIPPING.find(s)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: 0.0
    private fun label(s: String) = LABEL.find(s)?.groupValues?.get(1)?.replace(Regex("""~\s?"""), "About ")

    private fun link(s: String): String? {
        val raw = URL.find(s)?.value ?: return null
        if (raw.contains("…")) return null          // cut-off link in the notification text, unusable
        val u = raw.trimEnd('.', ',', '!', '*')
        return if (u.startsWith("http")) u else "https://$u"
    }

    private val STORES = listOf(
        "Pokemon Center" to listOf("pokemon center", "pokémon center", "pokemoncenter"),
        "Best Buy" to listOf("best buy", "bestbuy"),
        "Walmart" to listOf("walmart"),
        "Target" to listOf("target"),
        "Costco" to listOf("costco"),
        "Sam's Club" to listOf("sam's club", "sams club", "samsclub"),
        "Amazon" to listOf("amazon"),
        "GameStop" to listOf("gamestop"),
        "Dick's" to listOf("dick's", "dicks sporting"),
        "Macy's" to listOf("macy's", "macys"),
        "Barnes & Noble" to listOf("barnes"),
        "Meijer" to listOf("meijer"),
        "Kohl's" to listOf("kohl's", "kohls"),
        "Walgreens" to listOf("walgreens"),
        "eBay" to listOf("ebay"),
        "TCGplayer" to listOf("tcgplayer"),
    )

    /** The store mentioned earliest in the text, as a standard name. */
    fun findStore(text: String): String? {
        val l = text.lowercase()
        return STORES.mapNotNull { (name, keys) ->
            keys.map { l.indexOf(it) }.filter { it >= 0 }.minOrNull()?.let { name to it }
        }.minByOrNull { it.second }?.first
    }

    fun canonStore(s: String?): String? {
        val t = s?.trim()?.trimEnd('!') ?: return null
        if (t.isEmpty()) return null
        return findStore(t) ?: t
    }
}
