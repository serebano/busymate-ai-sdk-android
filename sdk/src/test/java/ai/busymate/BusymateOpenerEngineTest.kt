package ai.busymate

import ai.busymate.BusymateOpenerClient.Fetch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which opener shows when: screens, triggers, caps, follow-up-wins, events and seeding, against a fake world. */
class BusymateOpenerEngineTest {
    private val day = 86_400_000L

    private class Timer(val at: Long, val task: Runnable) { var cancelled = false }

    private class World : BusymateOpenerEngine.Env {
        var now = 1_000L * 86_400_000L
        val timers = mutableListOf<Timer>()
        val fetches = mutableListOf<Triple<String, String, String?>>()
        val events = mutableListOf<Pair<String, String>>() // id, event
        var answers = HashMap<String, Fetch>()
        var held = false
        var stored: String? = null
        val published = mutableListOf<Pair<BusymateOpener?, Int>>()
        var locale = "en-US"
        var deferred: ((Fetch) -> Unit)? = null
        var deferFetch = false
        val visits = HashMap<String, Int>()
        override fun recordScreenVisit(screen: String): Int = ((visits[screen] ?: 0) + 1).also { visits[screen] = it }

        override fun now() = now
        override fun postDelayed(delayMs: Long, task: Runnable): () -> Unit { val t = Timer(now + delayMs, task); timers += t; return { t.cancelled = true } }
        override fun fetch(screen: String, locale: String, etag: String?, done: (Fetch) -> Unit) { fetches += Triple(screen, locale, etag); if (deferFetch) deferred = done else done(answers[screen] ?: Fetch.None) }
        override fun sendEvent(opener: BusymateOpener, event: String, replyIndex: Int?) { events += opener.id to event }
        override fun loadCaps() = stored
        override fun saveCaps(value: String) { stored = value }
        override fun locale() = locale
        override fun followUpActive() = held
        override fun publish(opener: BusymateOpener?, badge: Int) { published += opener to badge }

        fun advance(ms: Long) { now += ms; timers.filter { !it.cancelled && it.at <= now }.forEach { it.cancelled = true; it.task.run() } }
        val shown get() = published.lastOrNull()?.first
        val badge get() = published.lastOrNull()?.second ?: 0
    }

    private fun opener(id: String = "op_1", screen: String = "Plans", messages: Int = 2, delay: Int = 0, kind: String = "delay") =
        BusymateOpener(id, "r1", "v1", List(messages) { "m$it" }, listOf("Yes", "No"), BusymateOpenerTrigger(kind, delay), screen)

    private fun engine(world: World, caps: BusymateOpenerCaps = BusymateOpenerCaps()) = BusymateOpenerEngine(world, caps)

    @Test fun identityResetRejectsOldInFlightPersonalResponse() {
        val w = World(); w.deferFetch = true
        val e = engine(w)
        e.setScreen("Plans")
        val visitorAResponse = w.deferred!!
        e.reset() // the synchronous identity-message hook runs before token replacement
        e.setScreen("Plans")
        visitorAResponse(Fetch.Got(opener("private-a"), "a", false))
        assertNull(w.shown)
        w.deferred!!(Fetch.Got(opener("private-b"), "b", false))
        assertEquals("private-b", w.shown?.id)
    }

    @Test fun privateAnswersNeverSupplyAnEtagAndResetCancelsPersonalDelay() {
        val w = World()
        w.answers["Plans"] = Fetch.Got(opener(delay = 5), "personal", cacheable = false)
        val e = engine(w)
        e.setScreen("Plans")
        e.reset() // identity changes before the personal response can appear
        w.advance(6000)
        assertNull(w.shown)
        w.visits.clear()
        e.setScreen("Plans")
        assertNull(w.fetches.last().third)
        e.setScreen("Home")
        w.visits.clear()
        e.setScreen("Plans")
        assertNull(w.fetches.last().third)
        assertEquals(4, w.fetches.size)
    }

    @Test fun nothingHappensUntilAScreenIsSet() {
        val w = World(); val e = engine(w)
        e.setScreen(""); e.setScreen("   "); e.setScreen("bad?key")
        assertTrue(w.fetches.isEmpty()); assertTrue(w.timers.isEmpty()); assertTrue(w.published.isEmpty()); assertTrue(w.events.isEmpty())
    }

    @Test fun defaultConfigurationIsOn() {
        assertTrue(BusymateConfig("acme").openers)
        assertFalse(BusymateConfig("acme", openers = false).openers)
        assertEquals(1, BusymateConfig("acme").openerCaps.perVisit)
        assertEquals(3, BusymateConfig("acme").openerCaps.perWeek)
        assertEquals(7, BusymateConfig("acme").openerCaps.quietDaysAfterDismiss)
    }

    @Test fun immediateOpenerShowsAndSendsShownOnce() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), "\"e\"")
        val e = engine(w); e.setScreen("Plans"); e.setScreen("Plans")
        assertEquals(1, w.fetches.size)
        assertEquals("op_1", w.shown?.id); assertEquals(2, w.badge)
        assertEquals(listOf("op_1" to "shown"), w.events)
    }

    @Test fun delayWaitsAndIsCancelledByAScreenChange() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(delay = 5), null)
        val e = engine(w); e.setScreen("Plans")
        assertNull(w.shown); w.advance(4_999); assertNull(w.shown)
        e.setScreen("Home"); w.advance(10_000)
        assertNull(w.shown); assertTrue(w.events.isEmpty()) // the timer for Plans never fired
        e.setScreen("Plans"); w.advance(5_000)
        assertEquals("op_1", w.shown?.id)
    }

    @Test fun scrollAndExitShowAtOnceOnNative() {
        for (kind in listOf("scroll", "exit")) {
            val w = World(); w.answers["Plans"] = Fetch.Got(opener(delay = 30, kind = kind), null)
            engine(w).setScreen("Plans")
            assertNotNull(kind, w.shown)
        }
    }

    @Test fun screenChangeHidesAShownOpenerWithoutAnEventAndClearsTheBadge() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), null)
        val e = engine(w); e.setScreen("Plans"); e.setScreen("Home")
        assertNull(w.shown); assertEquals(0, w.badge)
        assertEquals(listOf("op_1" to "shown"), w.events)
    }

    @Test fun aStaleAnswerForTheOldScreenIsIgnored() {
        val pending = mutableListOf<(Fetch) -> Unit>()
        val w = object : BusymateOpenerEngine.Env by World() {
            override fun fetch(screen: String, locale: String, etag: String?, done: (Fetch) -> Unit) { pending += done }
        }
        val e = BusymateOpenerEngine(w, BusymateOpenerCaps())
        e.setScreen("Plans"); e.setScreen("Home")
        pending[0](Fetch.Got(opener(), null)) // arrives late
        pending[1](Fetch.None)
        assertEquals("Home", e.currentScreen)
    }

    @Test fun capPerVisitIsOne() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener("a"), null); w.answers["Cart"] = Fetch.Got(opener("b", "Cart"), null)
        val e = engine(w); e.setScreen("Plans"); e.setScreen("Cart")
        assertNull(w.shown); assertEquals(listOf("a" to "shown"), w.events)
    }

    @Test fun capPerWeekAndItSurvivesARestart() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), null)
        val caps = BusymateOpenerCaps(perVisit = 5, perWeek = 3)
        repeat(3) { n ->
            val e = engine(w, caps) // a new launch each time: the stored counts carry over
            w.answers["Plans"] = Fetch.Got(opener("o$n"), null)
            e.setScreen("Plans"); assertNotNull(n.toString(), w.shown)
            w.advance(day)
        }
        w.answers["Plans"] = Fetch.Got(opener("o9"), null)
        engine(w, caps).setScreen("Plans")
        assertEquals(3, w.events.count { it.second == "shown" })
        w.advance(5 * day) // the first fell out of the 7 days
        w.published.clear()
        engine(w, caps).setScreen("Plans")
        assertEquals("o9", w.shown?.id)
    }

    @Test fun dismissStartsAQuietPeriodAndKeepsTheBadge() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), null)
        val caps = BusymateOpenerCaps(perVisit = 5, perWeek = 5, quietDaysAfterDismiss = 7)
        val e = engine(w, caps); e.setScreen("Plans")
        e.dismiss()
        assertNull(w.shown); assertEquals(2, w.badge)
        assertEquals(listOf("op_1" to "shown", "op_1" to "dismissed"), w.events)
        e.dismiss(); assertEquals(2, w.events.size) // once per presentation
        w.advance(3 * day); w.answers["Home"] = Fetch.Got(opener("b", "Home"), null)
        engine(w, caps).setScreen("Home")
        assertNull(w.shown); assertEquals(2, w.events.size)
        w.advance(5 * day)
        engine(w, caps).setScreen("Home")
        assertEquals("b", w.shown?.id)
    }

    @Test fun chatOpeningClearsTheBadge() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), null)
        val e = engine(w); e.setScreen("Plans"); e.dismiss()
        assertEquals(2, w.badge)
        e.onChatOpened()
        assertEquals(0, w.badge)
    }

    @Test fun followUpWinsThenTheOpenerShowsOnceItIsGone() {
        val w = World(); w.held = true; w.answers["Plans"] = Fetch.Got(opener(), null)
        val e = engine(w); e.setScreen("Plans")
        assertNull(w.shown); assertTrue(w.events.isEmpty()); assertNull(w.stored) // not shown, not counted
        e.onFollowUpChanged(); assertNull(w.shown) // still unread
        w.held = false; e.onFollowUpChanged()
        assertEquals("op_1", w.shown?.id); assertEquals(listOf("op_1" to "shown"), w.events); assertNotNull(w.stored)
        assertEquals(1, w.fetches.size) // the fetched result was kept
    }

    @Test fun aHeldOpenerIsDroppedWhenTheScreenChanges() {
        val w = World(); w.held = true; w.answers["Plans"] = Fetch.Got(opener(), null)
        val e = engine(w); e.setScreen("Plans"); e.setScreen("Home")
        w.held = false; e.onFollowUpChanged()
        assertNull(w.shown)
    }

    @Test fun tapRecordsTappedConsumesAndSeedsOnce() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), null)
        val e = engine(w, BusymateOpenerCaps(perVisit = 5, perWeek = 5)); e.setScreen("Plans")
        assertEquals(listOf("opener" to "op_1.r1", "opener_variant" to "v1", "opener_page" to "screen:Plans"), e.tap(null))
        assertNull(w.shown); assertEquals(listOf("op_1" to "shown", "op_1" to "tapped"), w.events)
        assertNull(e.tap(null)) // consumed: nothing to tap twice
        e.setScreen("Home"); e.setScreen("Plans") // cached; consumed this visit
        assertNull(w.shown)
    }

    @Test fun replyRecordsRepliedWithItsIndex() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), null)
        val e = engine(w); e.setScreen("Plans")
        assertEquals(listOf("opener" to "op_1.r1", "reply" to "1", "opener_variant" to "v1", "opener_page" to "screen:Plans"), e.tap(1))
        assertEquals("tapped", w.events.last().second)
    }

    @Test fun anOutOfRangeReplyCountsAsABubbleTap() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), null)
        val e = engine(w); e.setScreen("Plans")
        assertEquals(listOf("opener" to "op_1.r1", "opener_variant" to "v1", "opener_page" to "screen:Plans"), e.tap(9))
        assertEquals("tapped", w.events.last().second)
    }

    @Test fun newVisitRechecksTargetingInsteadOfReusingThePriorVisit() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), "\"e1\"")
        val caps = BusymateOpenerCaps(perVisit = 9, perWeek = 9)
        val e = engine(w, caps); e.setScreen("Plans"); e.dismiss()
        e.setScreen("Home"); e.setScreen("Plans")
        assertEquals(listOf("Plans", "Home", "Plans"), w.fetches.map { it.first }) // targeting may change by visit count
        w.advance(BusymateOpenerEngine.FRESH_MS + 1)
        w.answers["Plans"] = Fetch.NotModified
        e.setScreen("Home"); e.setScreen("Plans")
        assertNull(w.fetches.last().third) // prior visit cache must not suppress new targeting
    }

    @Test fun localeIsPartOfTheCacheKey() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), null)
        val e = engine(w, BusymateOpenerCaps(perVisit = 9, perWeek = 9)); e.setScreen("Plans"); e.setScreen("Home")
        w.locale = "fr-FR"; e.setScreen("Plans")
        assertEquals(listOf("en-US", "en-US", "fr-FR"), w.fetches.map { it.second })
    }

    @Test fun noOpenerForAScreenShowsNothing() {
        val w = World(); val e = engine(w); e.setScreen("Plans")
        assertEquals(1, w.fetches.size); assertTrue(w.published.isEmpty())
    }

    @Test fun resetForgetsEverything() {
        val w = World(); w.answers["Plans"] = Fetch.Got(opener(), null)
        val e = engine(w); e.setScreen("Plans"); e.reset()
        assertNull(w.shown); assertEquals("", e.currentScreen)
    }
    @Test fun repeatScreenDoesNotReuseFirstVisitNoOpener() {
        val w = World(); val e = engine(w)
        e.setScreen("Plans"); e.setScreen("Plans")
        assertEquals(1, w.visits["Plans"])
        e.setScreen("Home")
        w.answers["Plans"] = Fetch.Got(opener(), null)
        e.setScreen("Plans")
        assertEquals(2, w.visits["Plans"])
        assertEquals("op_1", w.shown?.id)
        assertEquals(3, w.fetches.size)
    }

    @Test fun holdoutNeverShowsAndSeedsOnlyTheControlAtManualOpen() {
        val w = World(); val e = engine(w)
        w.answers["Plans"] = Fetch.Held(opener().copy(messages = emptyList(), render = ""))
        e.setScreen("Plans")
        assertNull(w.shown); assertEquals(0, w.badge)
        assertEquals(listOf("op_1" to "held"), w.events)
        assertEquals("op_1.v1", e.controlSeed().toMap()["opener_held"])
        assertTrue(e.controlSeed().isEmpty())
    }

}
