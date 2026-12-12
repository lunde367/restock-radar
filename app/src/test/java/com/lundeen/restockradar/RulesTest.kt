package com.lundeen.restockradar

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Notification formats copied from real capture logs (personal details removed). */
class RulesTest {

    private val t0 = 1_797_000_000_000L
    private fun min(m: Int) = t0 + m * 60_000L

    private fun note(pkg: String, title: String, text: String, time: Long = t0, channel: String = "x",
                     summary: Boolean = false, extra: Map<String, Any> = emptyMap()) = JSONObject().apply {
        put("time", time); put("package", pkg); put("channel", channel); put("isGroupSummary", summary)
        put("extras", JSONObject().apply {
            put("android.title", title); put("android.text", text)
            extra.forEach { (k, v) -> put(k, v) }
        })
    }

    private fun tl(title: String, text: String, time: Long = t0) = note("com.trackalacker.app", title, text, time)
    private fun reddit(text: String, time: Long = t0, type: String = "SUBREDDIT_UPDATES_ALL") =
        note("com.reddit.frontpage", "New in r/PokemonRestocks", text, time,
            extra = mapOf("com.reddit.notification.type" to type))
    private fun discord(channel: String, sender: String, text: String, time: Long = t0) =
        note("com.discord", "DropNotify #🆓︱$channel: $sender", text, time,
            extra = mapOf("android.conversationTitle" to "DropNotify #🆓︱$channel"))
    private fun x(text: String, time: Long = t0, channel: String = "1-tweet_notifications_silent_v2") =
        note("com.twitter.android", "Pokemon TCG Restocks & News", text, time, channel,
            extra = mapOf("com.x.notifications.NEW_POSTS_AUTHOR_ID" to 1327781541624377344L))

    private fun ok(o: JSONObject): Parsed {
        val r = Parser.parse(o)
        assertTrue("expected a restock but got $r", r is Parser.Result.Ok)
        return (r as Parser.Result.Ok).p
    }

    private fun skipped(o: JSONObject) = assertTrue(Parser.parse(o) is Parser.Result.Skip)

    // ---------- parsing

    @Test fun trackaLackerInStock() {
        val p = ok(tl("IN STOCK at Walmart!", "Pokemon 30th Celebration Tin - 2 Ct in stock for \$74.99 (Above MSRP) • Affiliate"))
        assertEquals("Walmart", p.store)
        assertEquals("30th Celebration Tin - 2 Ct", p.product)
        assertEquals(74.99, p.price!!, 0.001)
        assertEquals("Above MSRP", p.label)
    }

    @Test fun trackaLackerPreorderAndApproxLabel() {
        val p = ok(tl("Available for pre-order!",
            "Pokemon 30th Celebration ETB and Booster Bundle… is available for pre-order at Costco for \$125.99 (MSRP) • Affiliate"))
        assertEquals(Kind.PREORDER, p.kind)
        assertEquals("Costco", p.store)
        assertEquals("30th Celebration ETB and Booster Bundle", p.product)
        val q = ok(tl("IN STOCK at eBay!", "Pokemon Flowing Fists Booster Display Box in stock for \$169.95 (~ MSRP) • Affiliate"))
        assertEquals("About MSRP", q.label)
        assertEquals("eBay", q.store)
    }

    @Test fun trackaLackerBundleSummaryIgnored() = skipped(note("com.trackalacker.app", "", "", summary = true))

    @Test fun redditBotPostWithShipping() {
        val p = ok(reddit("Pokemon 30th Celebration Elite Trainer Box is in stock at TCGplayer for \$60.44 (+\$5 shipping) (About MSRP)"))
        assertEquals("TCGplayer", p.store)
        assertEquals(60.44, p.price!!, 0.001)
        assertEquals(5.0, p.shipping, 0.001)
        assertEquals("About MSRP", p.label)
    }

    @Test fun redditDicks() {
        val p = ok(reddit("Pokemon TCG: 30th Celebration Binder Collection is in stock at Dick's Sporting Goods for \$60.00 (MSRP)"))
        assertEquals("Dick's", p.store)
    }

    @Test fun redditChatterAndSuggestionsIgnored() {
        skipped(reddit("Got lucky I guess ?"))
        skipped(reddit("(Many Realms) Delta Reign Booster Box \$161.64"))
        skipped(note("com.reddit.frontpage", "amazonprime:", "Decided to Stop Shopping on Amazon",
            extra = mapOf("com.reddit.notification.type" to "LIFECYCLE_POST_SUGGESTIONS")))
    }

    @Test fun discordRestockCleansSellerMarker() {
        val p = ok(discord("walmart", "Walmart Alerts",
            "Pokemon Trading Card Games First Partner Illustration Collection Series 3 N GT Collectibles RESTOCKED ⁨@Walmart Alerts⁩"))
        assertEquals("Walmart", p.store)
        assertEquals("First Partner Illustration Collection Series 3", p.product)
        assertNull(p.price)
        val q = ok(discord("bestbuy", "Best Buy Alerts",
            "Pokemon - Trading Card Game Scarlet  Violet - Prismatic Evolutions Elite Trainer Box RESTOCKED ⁨@Bestbuy Alerts⁩"))
        assertEquals("Best Buy", q.store)
    }

    @Test fun discordHeadsUpAndDeals() {
        val p = ok(discord("drop-channel", "Someone",
            "@Target Alerts @Target High Stock \n# 🎯 POTENTIAL TARGET DROP TONIGHT\nTarget has stock loaded...\n**[30th Celebration Ultra-Premium Collection - Day](<https://howl.link/abc123>)**"))
        assertEquals(Kind.HEADSUP, p.kind)
        assertEquals("Target", p.store)
        assertEquals("https://howl.link/abc123", p.link)
        skipped(discord("holiday-deals", "Deal Finder", "# FRIDAY DEALS FOR ALL"))
        skipped(note("com.discord", "Other Server #general: Friend", "hey",
            extra = mapOf("android.conversationTitle" to "Other Server #general")))
    }

    @Test fun xPosts() {
        val live = ok(x("Prismatic Evolutions ETB Checking Out for \$49.99 at Best Buy with Invite! ⚡️\n\n➡️ buff.ly/M3XBf3a\n\nLimit 1."))
        assertEquals(Kind.RESTOCK, live.kind)
        assertEquals("Best Buy", live.store)
        assertEquals(49.99, live.price!!, 0.001)
        assertEquals("https://buff.ly/M3XBf3a", live.link)
        val queue = ok(x("30th Celebration ETB + Booster Bundle 2-Pack Queue Dropping Soon at Costco! 🚨\n\nJoin Queue: costco.com/.product.20074…"))
        assertEquals(Kind.HEADSUP, queue.kind)
        assertEquals("Costco", queue.store)
        val drawing = ok(x("Mega Charizard UPC, 30th Celebration Ditto Collection & More Drawings Closing Soon at Target (Enter by 8AM PT / 11AM ET) 🎯"))
        assertEquals(Kind.HEADSUP, drawing.kind)
        skipped(note("com.twitter.android", "SportsCenter", "The crowd pop on this three", channel = "1-recommendations_high_priority_2"))
    }

    @Test fun facebookOnlyTheGroup() {
        skipped(note("com.facebook.katana", "On this day...", "You have memories to look back on."))
        val p = ok(note("com.facebook.katana", "Pokemon Restocks Twin Cities Metro", "Someone: Roseville Target just put out 30th ETBs"))
        assertEquals(Kind.LOCAL, p.kind)
        assertEquals("Target", p.store)
    }

    // ---------- rules

    private fun run(vararg notes: JSONObject): Pair<Engine, List<Outcome>> {
        val e = Engine(null)
        val outs = notes.map { e.process(ok(it)) }
        return e to outs
    }

    @Test fun blockedStoresAndAboveMsrpSkipped() {
        val (_, outs) = run(
            reddit("Pokemon Flowing Fists Booster Display Box is in stock at eBay for \$169.95 (About MSRP)"),
            reddit("Pokemon Delta Reign 3-Pack Blister is in stock at Amazon for \$18.99 (Above MSRP)"),
        )
        assertEquals(listOf(Action.SKIPPED, Action.SKIPPED), outs.map { it.action })
    }

    @Test fun msrpListOverridesLabels() {
        // Bot says "Above MSRP", but $52.99 is only 6% over your $49.99 ETB MSRP -> alert
        val (_, a) = run(reddit("Pokemon Pitch Black Elite Trainer Box is in stock at Walmart for \$52.99 (Above MSRP)"))
        assertEquals(Action.NEW_ALERT, a[0].action)
        // 2-pack tin at $74.99 vs 2 x $21.99 -> 70% over -> skipped
        val (_, b) = run(tl("IN STOCK at Walmart!", "Pokemon 30th Celebration Tin - 2 Ct in stock for \$74.99 (Above MSRP) • Affiliate"))
        assertEquals(Action.SKIPPED, b[0].action)
        assertTrue(b[0].event.reason.contains("2 × \$21.99"))
    }

    @Test fun atMsrpAlertsAndOtherAppsMerge() {
        val (_, outs) = run(
            tl("IN STOCK at Walmart!", "Pokemon Iono’s Bellibolt ex Premium Collection in stock for \$34.97 (MSRP) • Affiliate", min(0)),
            reddit("Pokemon Iono’s Bellibolt ex Premium Collection is in stock at Walmart for \$34.97 (MSRP) (originally \$49.97)", min(0) + 13_000),
        )
        assertEquals(Action.NEW_ALERT, outs[0].action)
        assertEquals(Action.MERGED, outs[1].action)
        assertEquals(listOf("TrackaLacker", "Reddit"), outs[1].event.sources)
    }

    @Test fun repeatsQuietFor24Hours() {
        val post = "Pokemon Iono’s Bellibolt ex Premium Collection is in stock at Walmart for \$34.97 (MSRP) (originally \$49.97)"
        val (_, outs) = run(
            reddit(post, min(0)),
            reddit(post, min(5 * 60)),                 // reposted overnight: quiet
            reddit(post.replace("34.97", "35.00"), min(23 * 60)),   // tiny price change: still quiet
            reddit(post, min(23 * 60 + 25 * 60)),      // 25h after the last one: new alert
        )
        assertEquals(listOf(Action.NEW_ALERT, Action.REPEAT, Action.REPEAT, Action.NEW_ALERT), outs.map { it.action })
    }

    @Test fun cheaperPriceAlertsAgain() {
        val (_, outs) = run(
            reddit("Pokemon Cynthias Garchomp ex Premium Collection is in stock at Walmart for \$40.00 (MSRP)", min(0)),
            reddit("Pokemon Cynthias Garchomp ex Premium Collection is in stock at Walmart for \$34.00 (MSRP)", min(60)),
        )
        assertEquals(listOf(Action.NEW_ALERT, Action.NEW_ALERT), outs.map { it.action })
        assertTrue(outs[1].event.note.contains("was \$40"))
    }

    @Test fun discordAndXSameRestockMerge() {
        val (_, outs) = run(
            discord("bestbuy", "Best Buy Alerts",
                "Pokemon - Trading Card Game Scarlet  Violet - Prismatic Evolutions Elite Trainer Box RESTOCKED @Bestbuy Alerts", min(0)),
            x("Prismatic Evolutions ETB Invite-Only Drop Live at Best Buy! Let us know if you score! ✨\n\n➡️ buff.ly/M3XBf3a", min(1)),
        )
        assertEquals(Action.NEW_ALERT, outs[0].action)
        assertEquals(Action.MERGED, outs[1].action)
        assertEquals("https://buff.ly/M3XBf3a", outs[1].event.link)
    }

    @Test fun differentStoresDontMerge() {
        val (_, outs) = run(
            reddit("Pokemon Cynthias Garchomp ex Premium Collection is in stock at Walmart for \$40.00 (MSRP)", min(0)),
            reddit("Pokemon Cynthias Garchomp ex Premium Collection is in stock at Target for \$39.99 (MSRP)", min(1)),
        )
        assertEquals(listOf(Action.NEW_ALERT, Action.NEW_ALERT), outs.map { it.action })
    }

    @Test fun headsUpsAreQuietAndDontBlockTheRealRestock() {
        val (_, outs) = run(
            x("30th Celebration ETB + Booster Bundle 2-Pack Queue Dropping Soon at Costco! 🚨", min(0)),
            tl("Available for pre-order!",
                "Pokemon 30th Celebration ETB and Booster Bundle… is available for pre-order at Costco for \$125.99 (MSRP) • Affiliate", min(5)),
        )
        assertEquals(Action.NEW_HEADSUP, outs[0].action)
        assertEquals(Action.NEW_ALERT, outs[1].action)
    }

    @Test fun duplicateTrackaLackerPostsInSecondsAreOneAlert() {
        val text = "Pokemon 30th Celebration ETB and Booster Bundle… is available for pre-order at Costco for \$125.99 (MSRP) • Affiliate"
        val (_, outs) = run(tl("Available for pre-order!", text, min(0)), tl("Available for pre-order!", text, min(0) + 1500))
        assertEquals(listOf(Action.NEW_ALERT, Action.REPEAT), outs.map { it.action })
    }

    @Test fun shorterNames() {
        assertEquals("Prismatic Evolutions ETB",
            Parser.cleanName("Pokemon - Trading Card Game Scarlet Violet - Prismatic Evolutions Elite Trainer Box"))
        assertEquals("30th Celebration UPC - Day", Parser.cleanName("30th Celebration Ultra-Premium Collection - Day"))
        assertEquals("30th Celebration Binder Collection", Parser.cleanName("Pokemon TCG: 30th Celebration Binder Collection"))
        assertEquals("Mega Evolution 5 Pitch Black 3 Pack Blister",
            Parser.cleanName("Pokemon Trading Card Games Mega Evolution 5 Pitch Black 3 Pack Blister"))
        assertEquals("30th Celebration Figure Collection & Delta Reign ETB",
            Parser.shortName("30th Celebration Figure Collection & Delta Reign ETB up at Macy's for any Star Money Rewards or Gift Cards! 🎉"))
        assertEquals("POTENTIAL TARGET DROP TONIGHT", Parser.shortName("🎯 POTENTIAL TARGET DROP TONIGHT"))
    }

    @Test fun macysFollowUpIsARepeat() {
        val (_, outs) = run(
            x("30th Celebration Figure Collection & Delta Reign ETB up at Macy's for any Star Money Rewards or Gift Cards! 🎉\n\nbuff.ly/ojo43e6", min(0)),
            x("30th Celebration Figure Collections and Delta Reign ETB Still Going In/Out of Stock at Macys! 🎉\n\nbuff.ly/VUjvtMA", min(47)),
        )
        assertEquals(listOf(Action.NEW_ALERT, Action.REPEAT), outs.map { it.action })
    }
}
