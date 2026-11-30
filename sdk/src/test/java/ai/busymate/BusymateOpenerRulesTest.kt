package ai.busymate

import ai.busymate.BusymateOpenerRules.CapsState
import ai.busymate.BusymateOpenerRules.Parsed
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The wire contract of `GET /api/openers/v1`, the screen key and the caps arithmetic. */
class BusymateOpenerRulesTest {
    private fun body(
        id: String = "op_1", render: String = "r1", variant: String? = "v-a",
        messages: String = """["Hi","Need help?"]""", replies: String = """["Yes","No"]""",
        trigger: String = """{"kind":"delay","value":3}""",
    ): String = """{"id":"$id","render":"$render",${variant?.let { "\"variant_id\":\"$it\"," } ?: ""}"messages":$messages,"replies":$replies,"trigger":$trigger}"""

    private fun opener(b: String = body()) = (BusymateOpenerRules.interpret(200, b, "Plans") as Parsed.Opener).value

    @Test fun screenKeyIsTrimmedAndRestricted() {
        assertEquals("Plans", BusymateOpenerRules.normaliseScreen("  Plans "))
        assertEquals("Order/123 a_b.c:d-e", BusymateOpenerRules.normaliseScreen("Order/123 a_b.c:d-e"))
        assertEquals("", BusymateOpenerRules.normaliseScreen(null))
        assertEquals("", BusymateOpenerRules.normaliseScreen("Plans?x=1"))
        assertEquals("", BusymateOpenerRules.normaliseScreen("Pläns"))
        assertEquals("a".repeat(120), BusymateOpenerRules.normaliseScreen("a".repeat(120)))
        assertEquals("", BusymateOpenerRules.normaliseScreen("a".repeat(121)))
    }

    @Test fun acceptsThreeMaximumMessagesAndFourReplies() {
        val answer = opener(body(messages = org.json.JSONArray(List(3) { "x".repeat(300) }).toString(), replies = org.json.JSONArray(List(4) { "r".repeat(60) }).toString()))
        assertEquals(3, answer.messages.size)
        assertEquals(4, answer.quickReplies.size)
    }

    @Test fun validBodyBecomesAnOpener() {
        val o = opener()
        assertEquals("op_1", o.id); assertEquals("r1", o.render); assertEquals("v-a", o.variantId)
        assertEquals(listOf("Hi", "Need help?"), o.messages)
        assertEquals(listOf("Yes", "No"), o.quickReplies)
        assertEquals(BusymateOpenerTrigger("delay", 3), o.trigger)
        assertEquals("Plans", o.screen)
    }

    @Test fun variantAndRepliesAreOptional() {
        val o = opener("""{"id":"a","render":"b","messages":["x"],"trigger":{"kind":"exit","value":0}}""")
        assertNull(o.variantId); assertTrue(o.quickReplies.isEmpty()); assertEquals("exit", o.trigger.kind)
    }

    @Test fun noContentAndOddStatusesMeanNoOpener() {
        assertEquals(Parsed.None, BusymateOpenerRules.interpret(204, null, "Plans"))
        assertEquals(Parsed.NotModified, BusymateOpenerRules.interpret(304, null, "Plans"))
        for (status in listOf(301, 302, 400, 404, 429, 500)) assertEquals(Parsed.None, BusymateOpenerRules.interpret(status, body(), "Plans"))
    }

    @Test fun malformedBodiesMeanNoOpener() {
        val bad = listOf(
            "", "not json", "[]", "{}",
            body(id = "bad id"), body(id = ""), body(id = "a".repeat(65)), body(render = "x/y"), body(variant = "no way"),
            body(messages = "[]"), body(messages = """["",""]"""), body(messages = """["a","b","c","d"]"""),
            body(messages = """["${"a".repeat(301)}"]"""), body(messages = "[1]"), body(messages = "\"x\""),
            body(replies = """["a","b","c","d","e"]"""), body(replies = """["${"a".repeat(61)}"]"""),
            body(trigger = """{"kind":"hover","value":1}"""), body(trigger = """{"kind":"delay"}"""), body(trigger = "null"),
        )
        for (b in bad) assertEquals(b, Parsed.None, BusymateOpenerRules.interpret(200, b, "Plans"))
    }

    @Test fun oversizeBodyIsRefused() {
        val padded = body(messages = """["${"a".repeat(200)}"]""") + " ".repeat(BusymateOpenerRules.MAX_BODY)
        assertEquals(Parsed.None, BusymateOpenerRules.interpret(200, padded, "Plans"))
    }

    @Test fun controlCharactersAreStrippedAndEmptiesDropped() {
        val o = opener(body(messages = JSONObject().put("m", org.json.JSONArray(listOf("Hel\u0000lo\n", "  ", "\u0007"))).get("m").toString(), replies = """["\u0001Go"]"""))
        assertEquals(listOf("Hello"), o.messages)
        assertEquals(listOf("Go"), o.quickReplies)
    }

    @Test fun triggerValueIsClamped() {
        assertEquals(60, opener(body(trigger = """{"kind":"delay","value":600}""")).trigger.value)
        assertEquals(0, opener(body(trigger = """{"kind":"delay","value":-4}""")).trigger.value)
        assertEquals(2, opener(body(trigger = """{"kind":"delay","value":2.9}""")).trigger.value)
    }

    @Test fun queryCarriesTheContractFieldsEncoded() {
        assertEquals("a=acme&p=screen%3AOrder%2F12%203&l=en-US&r=0&s=android&n=1", BusymateOpenerRules.query("acme", "Order/12 3", "en-US", false, null))
        assertEquals("a=acme&p=screen%3APlans&l=fr&r=1&s=android&n=1&v=tok-en", BusymateOpenerRules.query("acme", "Plans", "fr", true, "tok-en"))
    }

    @Test fun eventBodyOmitsVariantAndVisitorWhenAbsent() {
        val withBoth = JSONObject(BusymateOpenerRules.eventBody("acme", opener(), "tok", "shown"))
        assertEquals(setOf("a", "id", "render", "variant_id", "v", "s", "p", "e"), withBoth.keys().asSequence().toSet())
        assertEquals("android", withBoth.getString("s")); assertEquals("screen:Plans", withBoth.getString("p")); assertEquals("shown", withBoth.getString("e"))
        val bare = JSONObject(BusymateOpenerRules.eventBody("acme", opener(body(variant = null)), null, "dismissed"))
        assertEquals(setOf("a", "id", "render", "s", "p", "e"), bare.keys().asSequence().toSet())
    }

    @Test fun seedItems() {
        assertEquals(listOf("opener" to "op_1.r1", "opener_variant" to "v-a", "opener_page" to "screen:Plans"), BusymateOpenerRules.seedItems(opener(), null))
        assertEquals(listOf("opener" to "op_1.r1", "reply" to "1", "opener_variant" to "v-a", "opener_page" to "screen:Plans"), BusymateOpenerRules.seedItems(opener(), 1))
    }

    @Test fun capsPerVisitPerWeekAndQuietPeriod() {
        val day = 86_400_000L
        val caps = BusymateOpenerCaps(perVisit = 1, perWeek = 3, quietDaysAfterDismiss = 7)
        val now = 100 * day
        assertTrue(CapsState().allows(now, caps, 0))
        assertFalse(CapsState().allows(now, caps, 1))
        val three = CapsState(listOf(now - 6 * day, now - 3 * day, now - day))
        assertFalse(three.allows(now, caps, 0))
        assertTrue(three.allows(now + 2 * day, caps, 0)) // the oldest fell out of the 7 days
        val dismissed = CapsState(dismissedAt = now - 6 * day)
        assertFalse(dismissed.allows(now, caps, 0))
        assertTrue(dismissed.allows(now + 2 * day, caps, 0))
        assertTrue(CapsState(dismissedAt = now + 5 * day).allows(now, caps, 0)) // a clock that went back never locks it forever
    }

    @Test fun capsStateRoundTripsAndSurvivesGarbage() {
        val s = CapsState(listOf(5L, 9L), 7L)
        assertEquals(s, CapsState.decode(s.encode()))
        assertEquals(CapsState(), CapsState.decode(null))
        assertEquals(CapsState(), CapsState.decode("zzz"))
        assertEquals(CapsState(), CapsState.decode("d=x;s=1"))
    }
    @Test fun consoleSettingsAndTestTrafficSurviveTheWire() {
        val json = JSONObject(body()).put("caps", JSONObject().put("per_visit", 4).put("per_week", 8).put("quiet_days", 2)
            .put("followups_win", false).put("small_screen_badge_only", true)).put("test", true)
        val o = opener(json.toString())
        assertEquals(BusymateOpenerCaps(4, 8, 2), o.caps)
        assertFalse(o.followupsWin); assertTrue(o.smallScreenBadgeOnly)
        val e = JSONObject(BusymateOpenerRules.eventBody("acme", o, null, "tapped", 1))
        assertEquals("tapped", e.getString("e")); assertEquals(1, e.getInt("i")); assertEquals(1, e.getInt("x"))
        assertEquals("screen:Plans", e.getString("p"))
        val seed = BusymateOpenerRules.seedItems(o, 1).toMap()
        assertEquals("1", seed["opener_test"]); assertEquals("v-a", seed["opener_variant"])
        assertTrue(BusymateOpenerRules.query("acme", "Plans", "en", false, null, true, 2).contains("n=2"))
    }

}
