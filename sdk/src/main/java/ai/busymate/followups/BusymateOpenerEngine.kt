package ai.busymate

/**
 * Which opener shows when, as one small state machine on the main thread (no Android types).
 *
 * On by default: the host creates it unless `BusymateConfig.openers` is false (opt-out). It never touches the
 * network or a timer by itself; every effect goes through [Env], which the tests replace.
 */
internal class BusymateOpenerEngine(private val env: Env, private val caps: BusymateOpenerCaps) {
    interface Env {
        /** Wall-clock milliseconds (for the persisted caps). */
        fun now(): Long
        /** Runs [task] on the main thread after [delayMs]; the result cancels it. */
        fun postDelayed(delayMs: Long, task: Runnable): () -> Unit
        /** Asks the server (off the main thread) and calls [done] on the main thread. [etag] is the one held for this screen and locale. */
        fun fetch(screen: String, locale: String, etag: String?, done: (BusymateOpenerClient.Fetch) -> Unit)
        /** Fire and forget; [event] is shown, tapped, replied or dismissed. */
        fun sendEvent(opener: BusymateOpener, event: String, replyIndex: Int? = null)
        fun loadCaps(): String?
        fun saveCaps(value: String)
        fun recordScreenVisit(screen: String): Int = 1
        fun locale(): String
        /** True while an unread follow-up (count or teaser) is on screen or waiting: it wins. */
        fun followUpActive(): Boolean
        /** The opener to draw (null: none) and the number its badge adds. Called only when one of them changed. */
        fun publish(opener: BusymateOpener?, badge: Int)
    }

    private class Cached(val opener: BusymateOpener?, val etag: String?, val at: Long)

    private var heldControl: BusymateOpener? = null
    fun controlSeed(): List<Pair<String, String>> {
        val control = heldControl ?: return emptyList()
        heldControl = null
        return listOf("opener_held" to (control.id + "." + control.variantId), "opener_page" to BusymateOpenerRules.pageKey(control.screen)) + if (control.isTest) listOf("opener_test" to "1") else emptyList()
    }

    private var screen = ""
    private var generation = 0
    private var visits = 1
    private var cancelTimer: (() -> Unit)? = null
    private val cache = HashMap<String, Cached>()
    private var presented: BusymateOpener? = null
    private var held: BusymateOpener? = null
    private val consumed = HashSet<String>()
    private var shownThisVisit = 0
    private var badge = 0
    private var capsState: BusymateOpenerRules.CapsState? = null

    /** The key the host reported ("" when none or dropped). */
    val currentScreen: String get() = screen

    fun setScreen(raw: String?) {
        val key = BusymateOpenerRules.normaliseScreen(raw)
        if (key == screen) return
        screen = key
        generation += 1
        cancelTimer?.invoke(); cancelTimer = null
        held = null
        if (presented != null) { presented = null; badge = 0; publish() }
        if (key.isEmpty()) return
        visits = env.recordScreenVisit(key)
        load(key, generation)
    }

    private fun load(key: String, gen: Int) {
        val locale = env.locale()
        val cacheKey = "$key|$locale|$visits"
        val cached = cache[cacheKey]
        if (cached != null && env.now() - cached.at in 0 until FRESH_MS) { arrive(cached.opener, gen); return }
        if (cache.size >= 32) cache.clear()
        env.fetch(key, locale, cached?.etag) { result ->
            if (gen != generation) return@fetch
            when (result) {
                is BusymateOpenerClient.Fetch.Held -> { heldControl = result.opener; env.sendEvent(result.opener, "held") }
                is BusymateOpenerClient.Fetch.Got -> {
                    if (result.cacheable) cache[cacheKey] = Cached(result.opener, result.etag, env.now()) else cache.remove(cacheKey)
                    arrive(result.opener, gen)
                }
                BusymateOpenerClient.Fetch.UncachedNone -> { cache.remove(cacheKey); arrive(null, gen) }
                BusymateOpenerClient.Fetch.None -> { cache[cacheKey] = Cached(null, null, env.now()); arrive(null, gen) }
                BusymateOpenerClient.Fetch.NotModified -> if (cached != null) { cache[cacheKey] = Cached(cached.opener, cached.etag, env.now()); arrive(cached.opener, gen) }
            }
        }
    }

    private fun arrive(opener: BusymateOpener?, gen: Int) {
        if (opener == null) return
        // delay waits; scroll and exit have no native signal, so they show at once.
        val delayMs = if (opener.trigger.kind == "delay") opener.trigger.value * 1000L else 0L
        if (delayMs > 0) cancelTimer = env.postDelayed(delayMs) { cancelTimer = null; if (gen == generation) tryPresent(opener) }
        else tryPresent(opener)
    }

    private fun tryPresent(opener: BusymateOpener) {
        if (opener.id in consumed || presented != null) return
        val now = env.now()
        val state = capsState ?: BusymateOpenerRules.CapsState.decode(env.loadCaps()).also { capsState = it }
        if (!state.allows(now, opener.caps ?: caps, shownThisVisit)) return
        if (opener.followupsWin && env.followUpActive()) { held = opener; return } // follow-up wins: not shown, not counted
        held = null
        val next = state.shown(now)
        capsState = next
        env.saveCaps(next.encode())
        shownThisVisit += 1
        presented = opener
        badge = opener.messages.size
        env.sendEvent(opener, "shown")
        publish()
    }

    /** The follow-up state changed: a held opener shows once nothing unread is left. */
    fun onFollowUpChanged() {
        val waiting = held ?: return
        if (!env.followUpActive()) { held = null; tryPresent(waiting) }
    }

    /** The person dismissed (x): the bubbles go, the badge stays until the chat opens. */
    fun dismiss() {
        val opener = presented ?: return
        presented = null
        consumed += opener.id
        val next = (capsState ?: BusymateOpenerRules.CapsState.decode(env.loadCaps())).dismissed(env.now())
        capsState = next
        env.saveCaps(next.encode())
        env.sendEvent(opener, "dismissed")
        publish()
    }

    /**
     * The person tapped the bubble ([replyIndex] null) or a quick reply. Records the event, consumes the
     * opener and returns what to seed the chat URL with; null when no opener is showing.
     */
    fun tap(replyIndex: Int?): List<Pair<String, String>>? {
        val opener = presented ?: return null
        val reply = replyIndex?.takeIf { it in opener.quickReplies.indices }
        presented = null
        consumed += opener.id
        env.sendEvent(opener, "tapped", reply)
        publish()
        return BusymateOpenerRules.seedItems(opener, reply)
    }

    /** The chat opened: the badge this opener added clears; a bubble still showing is consumed. */
    fun onChatOpened() {
        val opener = presented
        if (opener != null) { presented = null; consumed += opener.id }
        held = null
        if (opener != null || badge != 0) { badge = 0; publish() }
    }

    /** Sign-out or another assistant: forget everything in memory (the persisted caps stay). */
    fun reset() {
        generation += 1
        cancelTimer?.invoke(); cancelTimer = null
        screen = ""; heldControl = null; held = null; presented = null; badge = 0
        cache.clear(); consumed.clear(); shownThisVisit = 0; capsState = null
        publish()
    }

    private var lastPublished: Pair<BusymateOpener?, Int> = null to 0

    private fun publish() {
        val now = presented to badge
        if (now == lastPublished) return
        lastPublished = now
        env.publish(presented, badge)
    }

    companion object {
        /** A fetched answer (also "none") is reused this long before the server is asked again. */
        const val FRESH_MS = 5L * 60 * 1000
    }
}
