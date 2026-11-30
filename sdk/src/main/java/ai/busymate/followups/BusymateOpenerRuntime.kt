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
    private val testing: Boolean = false,
) : BusymateOpenerEngine.Env {
    val engine = BusymateOpenerEngine(this, caps)
    private val key = CAPS_KEY + assistant
    private var visits = 1

    override fun recordScreenVisit(screen: String): Int {
        val visitKey = "bm_opener_screen:" + assistant + ":" + BusymateOpenerRules.pageKey(screen)
        visits = try { (prefs().getInt(visitKey, 0) + 1).coerceIn(1, 1000000).also { prefs().edit().putInt(visitKey, it).apply() } } catch (_: Exception) { 1 }
        return visits
    }

    override fun now() = System.currentTimeMillis()

    override fun postDelayed(delayMs: Long, task: Runnable): () -> Unit {
        main.postDelayed(task, delayMs)
        return { main.removeCallbacks(task) }
    }

    override fun fetch(screen: String, locale: String, etag: String?, done: (BusymateOpenerClient.Fetch) -> Unit) {
        val count = visits
        io.execute {
            val visitor = visitor()
            val result = BusymateOpenerClient.fetch(apiOrigin, assistant, screen, locale, visitor != null, visitor, etag, BusymateLaunch.SDK_VERSION, testing, count)
            if (visitor == visitor()) main.post { done(result) }
        }
    }

    override fun sendEvent(opener: BusymateOpener, event: String, replyIndex: Int?) {
        io.execute {
            BusymateOpenerClient.postEvent(apiOrigin, BusymateOpenerRules.eventBody(assistant, opener, visitor(), event, replyIndex), BusymateLaunch.SDK_VERSION)
        }
    }

    override fun loadCaps(): String? = try { prefs().getString(key, null) } catch (_: Exception) { null }

    override fun saveCaps(value: String) {
        try { prefs().edit().putString(key, value).apply() } catch (_: Exception) { }
    }

    override fun locale(): String = Locale.getDefault().toLanguageTag()

    override fun followUpActive() = followUpActive.invoke()

    private var sounded: String? = null
    override fun publish(opener: BusymateOpener?, badge: Int) {
        if (opener?.sound == true && sounded != opener.id) {
            sounded = opener.id
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            if (audio?.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL &&
                android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.SOUND_EFFECTS_ENABLED, 0) != 0) {
                audio.playSoundEffect(android.media.AudioManager.FX_KEY_CLICK)
            }
        }
        onPublish(opener, badge)
    }

    private fun visitor(): String? = try { tokens.value.load(assistant) } catch (_: Exception) { null }

    private fun prefs() = context.getSharedPreferences(BusymateTokenStore.PREFS, Context.MODE_PRIVATE)

    private companion object { const val CAPS_KEY = "bm_openers:" }
}
