package ai.busymate

import org.json.JSONArray
import org.json.JSONObject

/** The wire rules of `GET /api/openers/v1`, the screen key and the client caps. Pure: no Android types. */
internal object BusymateOpenerRules {
    const val MAX_BODY = 8 * 1024
    const val MAX_MESSAGES = 3
    const val MAX_REPLIES = 4
    const val MAX_MESSAGE = 280
    const val MAX_REPLY = 60
    const val MAX_SCREEN = 120
    const val MAX_TRIGGER_SECONDS = 60
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val WEEK_MS = 7 * DAY_MS

    private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val SCREEN = Regex("^[A-Za-z0-9 _./:-]*$")
    private val KINDS = setOf("delay", "scroll", "exit")

    /** Trimmed; at most 120 characters of `[A-Za-z0-9 _./:-]`, else "" (no opener for that screen). */
    fun normaliseScreen(raw: String?): String {
        val key = raw?.trim().orEmpty()
        return if (key.length <= MAX_SCREEN && SCREEN.matches(key)) key else ""
    }

    sealed class Parsed {
        data class Opener(val value: BusymateOpener) : Parsed()
        /** 204, or anything the contract does not accept. */
        object None : Parsed()
        /** 304: keep the cached one. */
        object NotModified : Parsed()
    }

    fun interpret(status: Int, body: String?, screen: String): Parsed = when (status) {
        304 -> Parsed.NotModified
        200 -> body?.takeIf { it.length <= MAX_BODY }?.let { parse(it, screen) }?.let { Parsed.Opener(it) } ?: Parsed.None
        else -> Parsed.None
    }

    fun parse(body: String, screen: String): BusymateOpener? {
        val json = try { JSONObject(body) } catch (_: Exception) { return null }
        val id = (json.opt("id") as? String)?.takeIf { ID.matches(it) } ?: return null
        val render = (json.opt("render") as? String)?.takeIf { ID.matches(it) } ?: return null
        val variant = when (val v = json.opt("variant_id")) {
            null, JSONObject.NULL -> null
            is String -> v.takeIf { ID.matches(it) } ?: return null
            else -> return null
        }
        val messages = strings(json.opt("messages"), MAX_MESSAGES, MAX_MESSAGE) ?: return null
        if (messages.isEmpty()) return null
        val replies = when (val r = json.opt("replies")) {
            null, JSONObject.NULL -> emptyList()
            else -> strings(r, MAX_REPLIES, MAX_REPLY) ?: return null
        }
        val trigger = json.optJSONObject("trigger") ?: return null
        val kind = (trigger.opt("kind") as? String)?.takeIf { it in KINDS } ?: return null
        val value = (trigger.opt("value") as? Number)?.toDouble()?.takeIf { !it.isNaN() } ?: return null
        return BusymateOpener(id, render, variant, messages, replies, BusymateOpenerTrigger(kind, value.coerceIn(0.0, MAX_TRIGGER_SECONDS.toDouble()).toInt()), screen)
    }

    /** Control characters stripped, empty ones dropped; null when the list breaks the contract (not an array, too many, too long). */
    private fun strings(value: Any?, maxCount: Int, maxLength: Int): List<String>? {
        val array = value as? JSONArray ?: return null
        if (array.length() > maxCount) return null
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val text = (array.opt(i) as? String)?.filterNot { Character.isISOControl(it) }?.trim() ?: return null
            if (text.length > maxLength) return null
            if (text.isNotEmpty()) out += text
        }
        return out
    }

    /** `?a=&p=&l=&r=&s=[&v=]`, percent-encoded. */
    fun query(assistant: String, screen: String, locale: String, returning: Boolean, visitor: String?): String {
        val items = ArrayList<Pair<String, String>>()
        items += "a" to assistant
        items += "p" to screen
        items += "l" to locale
        items += "r" to (if (returning) "1" else "0")
        items += "s" to "android"
        if (visitor != null) items += "v" to visitor
        return items.joinToString("&") { encode(it.first) + "=" + encode(it.second) }
    }

    private fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** The event POST body: `variant_id` and `v` are left out when there is none. */
    fun eventBody(assistant: String, opener: BusymateOpener, visitor: String?, event: String): String {
        val json = JSONObject().put("a", assistant).put("id", opener.id).put("render", opener.render)
        if (opener.variantId != null) json.put("variant_id", opener.variantId)
        if (visitor != null) json.put("v", visitor)
        return json.put("s", "android").put("p", opener.screen).put("e", event).toString()
    }

    /** The chat URL's seeding items: `opener=<id>.<render>` and, for a tapped quick reply, `reply=<index>`. */
    fun seedItems(opener: BusymateOpener, replyIndex: Int?): List<Pair<String, String>> =
        listOfNotNull("opener" to "${opener.id}.${opener.render}", replyIndex?.let { "reply" to it.toString() })

    /** What is persisted per assistant: when openers were shown (last 7 days) and when one was last dismissed. */
    data class CapsState(val shownAt: List<Long> = emptyList(), val dismissedAt: Long = 0L) {
        fun allows(now: Long, caps: BusymateOpenerCaps, shownThisVisit: Int): Boolean {
            if (shownThisVisit >= caps.perVisit) return false
            if (shownAt.count { now - it in 0 until WEEK_MS } >= caps.perWeek) return false
            if (dismissedAt != 0L && now - dismissedAt in 0 until caps.quietDaysAfterDismiss * DAY_MS) return false
            return true
        }
        fun shown(now: Long) = copy(shownAt = (shownAt.filter { now - it in 0 until WEEK_MS } + now).takeLast(50))
        fun dismissed(now: Long) = copy(dismissedAt = now)
        fun encode(): String = "d=$dismissedAt;s=" + shownAt.joinToString(",")

        companion object {
            fun decode(raw: String?): CapsState {
                if (raw == null) return CapsState()
                return try {
                    val parts = raw.split(';')
                    val dismissed = parts.first { it.startsWith("d=") }.substring(2).toLong()
                    val shown = parts.first { it.startsWith("s=") }.substring(2).split(',').filter { it.isNotEmpty() }.map { it.toLong() }
                    CapsState(shown.takeLast(50), dismissed)
                } catch (_: Exception) { CapsState() }
            }
        }
    }
}
