package ai.busymate

import java.net.HttpURLConnection
import java.net.URL

/** `GET /api/openers/v1` and `POST /api/openers/v1/event`: no cookies, no redirects, 8 s, nothing logged. */
internal object BusymateOpenerClient {
    sealed class Fetch {
        data class Got(val opener: BusymateOpener, val etag: String?, val cacheable: Boolean = true) : Fetch()
        data class Held(val opener: BusymateOpener) : Fetch()
        object None : Fetch()
        object UncachedNone : Fetch()
        object NotModified : Fetch()
    }

    /** Blocking; call off the main thread. [base] is the chat origin (https; tests use a local server). Never throws. */
    fun fetch(base: String, assistant: String, screen: String, locale: String, returning: Boolean, visitor: String?, etag: String?, sdkVersion: String, testing: Boolean = false, visits: Int = 1): Fetch {
        var connection: HttpURLConnection? = null
        return try {
            val query = BusymateOpenerRules.query(assistant, screen, locale, returning, visitor, testing, visits)
            connection = (URL("$base/api/openers/v1?$query").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-Busymate-SDK", "android/$sdkVersion")
                if (etag != null) setRequestProperty("If-None-Match", etag)
            }
            val status = connection.responseCode
            val headersCacheable = cacheable(connection.getHeaderField("Cache-Control"), null)
            if (status == 204) {
                val parts = connection.getHeaderField("x-opener-holdout")?.split(".")
                if (parts?.size == 2 && parts.all { Regex("[a-fA-F0-9-]{36}").matches(it) }) {
                    return Fetch.Held(BusymateOpener(parts[0], "", parts[1], emptyList(), emptyList(), BusymateOpenerTrigger("delay", 0), screen, isTest = testing))
                }
            }
            val text = if (status == 200) connection.inputStream.use { stream ->
                val buffer = ByteArray(BusymateOpenerRules.MAX_BODY + 1)
                var size = 0
                while (size < buffer.size) {
                    val read = stream.read(buffer, size, buffer.size - size)
                    if (read < 0) break
                    size += read
                }
                if (size > BusymateOpenerRules.MAX_BODY) null else String(buffer, 0, size, Charsets.UTF_8)
            } else null
            when (val parsed = BusymateOpenerRules.interpret(status, text, screen)) {
                is BusymateOpenerRules.Parsed.Opener -> Fetch.Got(parsed.value, connection.getHeaderField("ETag")?.takeIf { it.length <= 256 && it.none(Char::isISOControl) }, headersCacheable && cacheable(null, text))
                BusymateOpenerRules.Parsed.NotModified -> if (headersCacheable) Fetch.NotModified else Fetch.UncachedNone
                BusymateOpenerRules.Parsed.None -> if (headersCacheable) Fetch.None else Fetch.UncachedNone
            }
        } catch (_: Exception) {
            Fetch.None
        } finally {
            connection?.disconnect()
        }
    }

    internal fun cacheable(cacheControl: String?, body: String?): Boolean {
        val directives = cacheControl.orEmpty().lowercase().split(',').map { it.trim().substringBefore('=').trim() }
        if ("private" in directives || "no-store" in directives) return false
        return try { body == null || !org.json.JSONObject(body).optBoolean("private", false) } catch (_: Exception) { false }
    }

    /** Fire and forget: one attempt, no retry; the answer (204) is not read. Blocking; call off the main thread. */
    fun postEvent(base: String, body: String, sdkVersion: String) {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("$base/api/openers/v1/event").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = false
                useCaches = false
                doOutput = true
                setRequestProperty("Content-Type", "text/plain")
                setRequestProperty("X-Busymate-SDK", "android/$sdkVersion")
            }
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            connection.responseCode
        } catch (_: Exception) {
        } finally {
            connection?.disconnect()
        }
    }
}
