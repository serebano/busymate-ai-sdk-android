package ai.busymate

import ai.busymate.whitelabel.BusymateLaunch
import android.content.Context
import android.os.Handler
import java.util.Locale
import java.util.concurrent.Executor

/** The Android side of [BusymateOpenerEngine]: main-thread timers, the I/O thread, private preferences. */
internal class BusymateOpenerRuntime(
    private val context: Context,
    private val assistant: String,
    private val apiOrigin: String,
    private val tokens: Lazy<BusymateTokenStore>,
    private val main: Handler,
    private val io: Executor,
    private val followUpActive: () -> Boolean,
    private val onPublish: (BusymateOpener?, Int) -> Unit,
    caps: BusymateOpenerCaps,
) : BusymateOpenerEngine.Env {
    val engine = BusymateOpenerEngine(this, caps)
    private val key = CAPS_KEY + assistant

    override fun now() = System.currentTimeMillis()

    override fun postDelayed(delayMs: Long, task: Runnable): () -> Unit {
        main.postDelayed(task, delayMs)
        return { main.removeCallbacks(task) }
    }

    override fun fetch(screen: String, locale: String, etag: String?, done: (BusymateOpenerClient.Fetch) -> Unit) {
        io.execute {
            val visitor = visitor()
            val result = BusymateOpenerClient.fetch(apiOrigin, assistant, screen, locale, visitor != null, visitor, etag, BusymateLaunch.SDK_VERSION)
            main.post { done(result) }
        }
    }

    override fun sendEvent(opener: BusymateOpener, event: String) {
        io.execute {
            BusymateOpenerClient.postEvent(apiOrigin, BusymateOpenerRules.eventBody(assistant, opener, visitor(), event), BusymateLaunch.SDK_VERSION)
        }
    }

    override fun loadCaps(): String? = try { prefs().getString(key, null) } catch (_: Exception) { null }

    override fun saveCaps(value: String) {
        try { prefs().edit().putString(key, value).apply() } catch (_: Exception) { }
    }

    override fun locale(): String = Locale.getDefault().toLanguageTag()

    override fun followUpActive() = followUpActive.invoke()

    override fun publish(opener: BusymateOpener?, badge: Int) = onPublish(opener, badge)

    private fun visitor(): String? = try { tokens.value.load(assistant) } catch (_: Exception) { null }

    private fun prefs() = context.getSharedPreferences(BusymateTokenStore.PREFS, Context.MODE_PRIVATE)

    private companion object { const val CAPS_KEY = "bm_openers:" }
}
