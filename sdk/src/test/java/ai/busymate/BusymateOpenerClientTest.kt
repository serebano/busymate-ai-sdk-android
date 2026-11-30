package ai.busymate

import ai.busymate.BusymateOpenerClient.Fetch
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The real HTTP code against a mocked local server (the production code is https only; this passes http://127.0.0.1). */
class BusymateOpenerClientTest {
    private lateinit var server: HttpServer
    private lateinit var base: String
    private var handler: (HttpExchange) -> Unit = { it.sendResponseHeaders(204, -1) }
    private val requests = mutableListOf<Triple<String, String, Map<String, String>>>() // method, path+query, headers
    private var posted: String? = null

    private val valid = """{"id":"op_1","render":"r1","messages":["Hi"],"replies":["Yes"],"trigger":{"kind":"delay","value":2}}"""

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requests += Triple(ex.requestMethod, ex.requestURI.toString(), ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() })
            if (ex.requestMethod == "POST") posted = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            handler(ex)
            ex.close()
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun stop() = server.stop(0)

    private fun respond(ex: HttpExchange, status: Int, text: String, vararg headers: Pair<String, String>) {
        headers.forEach { ex.responseHeaders.add(it.first, it.second) }
        val bytes = text.toByteArray()
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun fetch(etag: String? = null, visitor: String? = null) =
        BusymateOpenerClient.fetch(base, "acme", "Plans", "en-US", visitor != null, visitor, etag, "1.2.0")

    @Test fun okReturnsTheOpenerWithItsEtagAndSendsTheContractRequest() {
        handler = { respond(it, 200, valid, "ETag" to "\"abc\"") }
        val got = fetch(etag = "\"old\"", visitor = "tok") as Fetch.Got
        assertEquals("op_1", got.opener.id); assertEquals("\"abc\"", got.etag)
        val (method, target, headers) = requests.single()
        assertEquals("GET", method)
        assertEquals("/api/openers/v1?a=acme&p=screen%3APlans&l=en-US&r=1&s=android&n=1&v=tok", target)
        assertEquals("android/1.2.0", headers["x-busymate-sdk"]); assertEquals("\"old\"", headers["if-none-match"])
        assertNull(headers["cookie"])
    }

    @Test fun privateAnswersAreNeverReusable() {
        for (header in listOf("private, max-age=300", "public, no-store")) {
            handler = { respond(it, 200, valid, "Cache-Control" to header, "ETag" to "personal") }
            assertTrue(!(fetch() as Fetch.Got).cacheable)
        }
        handler = { respond(it, 200, JSONObject(valid).put("private", true).toString(), "ETag" to "personal") }
        assertTrue(!(fetch() as Fetch.Got).cacheable)
        handler = { it.responseHeaders.add("Cache-Control", "private, no-store"); it.sendResponseHeaders(304, -1) }
        assertEquals(Fetch.UncachedNone, fetch("personal"))
    }

    @Test fun noEtagHeaderIsSentWithoutOne() {
        handler = { respond(it, 200, valid) }
        val got = fetch() as Fetch.Got
        assertNull(got.etag); assertNull(requests.single().third["if-none-match"])
        assertTrue(requests.single().second.contains("r=0")); assertTrue(!requests.single().second.contains("&v="))
    }

    @Test fun noContentMeansNone() { handler = { it.sendResponseHeaders(204, -1) }; assertEquals(Fetch.None, fetch()) }

    @Test fun notModifiedKeepsTheCache() { handler = { it.sendResponseHeaders(304, -1) }; assertEquals(Fetch.NotModified, fetch("\"x\"")) }

    @Test fun malformedAndErrorsMeanNone() {
        handler = { respond(it, 200, "<html>captive</html>") }; assertEquals(Fetch.None, fetch())
        handler = { respond(it, 500, valid) }; assertEquals(Fetch.None, fetch())
    }

    @Test fun oversizeIsRefused() {
        handler = { respond(it, 200, valid + " ".repeat(BusymateOpenerRules.MAX_BODY)) }
        assertEquals(Fetch.None, fetch())
    }

    @Test fun redirectsAreNotFollowed() {
        handler = { ex -> if (ex.requestURI.path == "/api/openers/v1") { ex.responseHeaders.add("Location", "/elsewhere"); ex.sendResponseHeaders(302, -1) } else respond(ex, 200, valid) }
        assertEquals(Fetch.None, fetch())
        assertEquals(1, requests.size)
    }

    @Test fun unreachableServerMeansNone() {
        server.stop(0)
        assertEquals(Fetch.None, fetch())
    }

    @Test fun eventIsPostedAsPlainTextJson() {
        val done = CountDownLatch(1)
        handler = { it.sendResponseHeaders(204, -1); done.countDown() }
        val body = BusymateOpenerRules.eventBody("acme", BusymateOpenerRules.parse(valid, "Plans")!!, "tok", "shown")
        BusymateOpenerClient.postEvent(base, body, "1.2.0")
        assertTrue(done.await(2, TimeUnit.SECONDS))
        val (method, target, headers) = requests.single()
        assertEquals("POST", method); assertEquals("/api/openers/v1/event", target)
        assertTrue(headers["content-type"]!!.startsWith("text/plain"))
        assertEquals("android/1.2.0", headers["x-busymate-sdk"])
        assertEquals("shown", JSONObject(posted!!).getString("e"))
        assertNotNull(JSONObject(posted!!).getString("id"))
    }

    @Test fun eventFailureNeverThrowsAndIsNotRetried() {
        handler = { it.sendResponseHeaders(500, -1) }
        BusymateOpenerClient.postEvent(base, "{}", "1.2.0")
        assertEquals(1, requests.size)
    }
}
