package ai.busymate

import ai.busymate.whitelabel.BusymateLaunch
import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.WebView
import androidx.annotation.MainThread
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Follow-ups in YOUR app: the channel between the Busymate chat WebView and the app around it.
 *
 * When the mate writes while the chat is closed (a follow-up, a late answer), the chat tells the app
 * and the app shows it on its own screens: a count badge on the chat button and a small message
 * bubble. It works with the WebView closed too: on start and every time the app comes to the
 * foreground the SDK asks the server what is unread.
 *
 *     // Application.onCreate (or before the first screen):
 *     Busymate.init(context, BusymateConfig(assistant = "acme"))
 *
 *     // Where you create the chat WebView, before loadUrl (after BusymateBridge.install if you use it):
 *     Busymate.attach(webView)
 *
 *     // On your main screen: BusymateLauncherButton + BusymateTeaserBubble (Compose or View),
 *     // or your own UI over Busymate.unread / OnUnreadListener. Call Busymate.openChat() when the
 *     // person opens the chat from your own badge.
 *
 * Security: messages are accepted only from the chat's own origins (`https://busymate.ai`,
 * `https://<assistant>.busymate.ai`, the origin of your chat URL and the exact origins you list),
 * through `WebViewCompat.addWebMessageListener` (no `addJavascriptInterface`), schema-checked, and
 * unknown types are dropped. The visitor token is encrypted with an Android Keystore key and never logged.
 */
object Busymate {
    /** The follow-ups channel's JS object, always registered on an attached WebView. */
    const val EVENTS_NAME = "BusymateEvents"

    /**
     * The same channel under the contract's name. Registered when the name is free; a WebView whose
     * host installed the kit v2 identity pipe already has a `BusymateBridge`, which keeps the name.
     */
    const val BRIDGE_NAME = "BusymateBridge"

    private const val OPEN_WINDOW_MS = 30_000L
    private const val MIN_REFRESH_GAP_MS = 1_500L
    private const val CLOSED_REFRESH_DELAY_MS = 800L
    private const val SEED_WINDOW_MS = 60_000L
    private const val DISMISSED_KEY = "bm_teaser_dismissed:"

    private val main = Handler(Looper.getMainLooper())
    private val io: Executor by lazy {
        Executors.newSingleThreadExecutor { task -> Thread(task, "busymate-unread").apply { isDaemon = true } }
    }

    private val unreadFlow = MutableStateFlow(BusymateUnread.NONE)
    private val teaserFlow = MutableStateFlow<BusymateUnread?>(null)
    private val listeners = CopyOnWriteArraySet<OnUnreadListener>()
    private val teaserListeners = CopyOnWriteArraySet<OnTeaserListener>()
    private val openerFlow = MutableStateFlow<BusymateOpener?>(null)
    private val badgeFlow = MutableStateFlow(BusymateUnread.NONE)
    private val openerListeners = CopyOnWriteArraySet<OnOpenerListener>()
    private val badgeListeners = CopyOnWriteArraySet<OnUnreadListener>()

    private class Session(val context: Context, val config: BusymateConfig, val origins: Set<String>, val apiOrigin: String) {
        val tokens: BusymateTokenStore by lazy { BusymateTokenStore.create(context) }
        /** Null when `config.openers` is false: with openers off nothing of that feature exists. */
        val openers: BusymateOpenerRuntime? = if (config.openers) BusymateOpenerRuntime(
            context, config.assistant, apiOrigin, lazy { tokens }, main, io,
            followUpActive = { state.unread.count > 0 || state.teaser != null },
            onPublish = { opener, badge -> if (session === this) publishOpener(this, opener, badge) },
            caps = config.openerCaps,
            testing = config.openersTesting,
        ) else null
        val state = BusymateUnreadState(
            try { context.getSharedPreferences(BusymateTokenStore.PREFS, Context.MODE_PRIVATE).getString(DISMISSED_KEY + config.assistant, null) } catch (_: Exception) { null },
        )
    }

    private class Attached(val ownsBridgeName: Boolean) : View.OnAttachStateChangeListener {
        var reply: JavaScriptReplyProxy? = null
        var openSent = 0
        var pushSent: BusymatePushState? = null
        override fun onViewAttachedToWindow(view: View) {
            // A preloaded chat that is shown only now: deliver the open it was waiting for.
            if (view is WebView && reply != null) sendOpen(view, this)
        }
        override fun onViewDetachedFromWindow(view: View) {
            // The chat screen closed: what it showed is now seen, so ask the server for the truth.
            main.postDelayed({ refreshUnread() }, CLOSED_REFRESH_DELAY_MS)
        }
    }

    @Volatile private var session: Session? = null
    private val attached = WeakHashMap<WebView, Attached>()
    private var lifecycleObserved = false
    private var refreshing = false
    private var refreshedAt = 0L
    private var openUntil = 0L
    private var openRequest = 0
    private var openerBadge = 0
    private var pendingScreen: String? = null
    private var lastScreen = ""
    private val seedLock = Any()
    private var pendingSeed: List<Pair<String, String>>? = null
    private var seedExpires = 0L

    /** How many mate messages wait unseen, with the newest one's preview. Starts at [BusymateUnread.NONE]. */
    @JvmStatic
    val unread: StateFlow<BusymateUnread> = unreadFlow.asStateFlow()

    /**
     * The message the teaser bubble shows, or null: the newest unread preview until the person
     * dismisses it. Dismissing leaves the message unread, so [unread] keeps its count.
     */
    @JvmStatic
    val teaser: StateFlow<BusymateUnread?> = teaserFlow.asStateFlow()

    /**
     * The opener to show on the current screen ([setScreen]), or null. Always null unless
     * [BusymateConfig.openers] is true. The ready-made [ai.busymate.view.BusymateOpenerLauncher] (and the
     * Compose one) draw it; build your own UI over this flow if you prefer.
     */
    @JvmStatic
    val openers: StateFlow<BusymateOpener?> = openerFlow.asStateFlow()

    /**
     * What a launcher badge should show: [unread], but never fewer than the messages of the opener that is
     * showing. After the person dismisses an opener the badge stays until the chat opens. Equal to
     * [unread] when openers are off. The built-in launcher buttons follow this.
     */
    @JvmStatic
    val badge: StateFlow<BusymateUnread> = badgeFlow.asStateFlow()

    /** True once [init] ran with a valid assistant. */
    @JvmStatic
    val isReady: Boolean get() = session != null

    /**
     * Call once, early (Application.onCreate is best). Asks the server what is unread right away and
     * again each time the app comes to the foreground. Calling it again with another assistant
     * switches to it and forgets the first one's state (not its stored token).
     *
     * An invalid assistant slug leaves the SDK inert.
     */
    @JvmStatic
    fun init(context: Context, config: BusymateConfig) {
        val origins = BusymateMessages.chatOrigins(config)
        if (origins.isEmpty()) return
        val apiOrigin = BusymateMessages.originOfUrl(config.chatUrl) ?: "https://busymate.ai"
        val next = Session(context.applicationContext, config, origins, apiOrigin)
        onMain {
            val before = session
            if (before == null || before.config.assistant != config.assistant || before.origins != origins || before.apiOrigin != apiOrigin ||
                before.config.openers != config.openers || before.config.openersTesting != config.openersTesting || !sameCaps(before.config.openerCaps, config.openerCaps)) {
                before?.openers?.engine?.reset()
                session = next
                BusymateLaunch.seed = if (next.openers != null) ({ takeSeed() }) else null
                synchronized(seedLock) { pendingSeed = null }
                publish(next)
                next.openers?.engine?.let { engine -> pendingScreen?.let(engine::setScreen) }
                pendingScreen = null
            }
            if (!lifecycleObserved) {
                lifecycleObserved = true
                // Fires at once when the app is already in the foreground, then on every return to it.
                ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                    override fun onStart(owner: LifecycleOwner) { refreshUnread(); sendPushToAll(onlyIfChanged = true) }
                })
            }
            refreshUnread()
        }
    }

    /**
     * Connect a chat WebView. Call on the main thread before `loadUrl`, and AFTER
     * `BusymateBridge.install` when your app uses the kit v2 identity pipe (both want the JS name
     * `BusymateBridge`; the identity pipe keeps it and this channel uses [EVENTS_NAME]).
     *
     * Returns false when [init] has not run or the device's WebView is too old for
     * `WEB_MESSAGE_LISTENER` (WebView 82-). There is deliberately no `addJavascriptInterface`
     * fallback: the badge then relies on [refreshUnread] alone.
     */
    @JvmStatic
    @MainThread
    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun attach(webView: WebView): Boolean {
        val current = session ?: return false
        if (attached.containsKey(webView)) return true
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return false
        webView.settings.javaScriptEnabled = true
        var entry: Attached? = null
        try {
            WebViewCompat.addWebMessageListener(webView, EVENTS_NAME, current.origins) { view, message, sourceOrigin, _, reply ->
                entry?.let { receive(view, it, message.data, sourceOrigin, reply, answerV2 = false) }
            }
        } catch (_: IllegalArgumentException) {
            return false
        }
        val ownsBridgeName = try {
            WebViewCompat.addWebMessageListener(webView, BRIDGE_NAME, current.origins) { view, message, sourceOrigin, _, reply ->
                entry?.let { receive(view, it, message.data, sourceOrigin, reply, answerV2 = true) }
            }
            true
        } catch (_: IllegalArgumentException) {
            false // the kit v2 identity pipe owns the name on this WebView
        }
        entry = Attached(ownsBridgeName).also {
            attached[webView] = it
            webView.addOnAttachStateChangeListener(it)
        }
        return true
    }

    /** Disconnect a WebView you are about to destroy. Safe to call for one that was never attached. */
    @JvmStatic
    @MainThread
    @SuppressLint("RequiresFeature")
    fun detach(webView: WebView) {
        val entry = attached.remove(webView) ?: return
        webView.removeOnAttachStateChangeListener(entry)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            try {
                WebViewCompat.removeWebMessageListener(webView, EVENTS_NAME)
                if (entry.ownsBridgeName) WebViewCompat.removeWebMessageListener(webView, BRIDGE_NAME)
            } catch (_: Exception) { /* the WebView is already gone */ }
        }
        refreshUnread()
    }

    /**
     * Ask the server what is unread (`POST /api/chat/unread` with the stored visitor token). Runs by
     * itself on [init], on every app foreground and when the chat screen closes; call it after your
     * own push notification if you have one. Does nothing until the person has opened the chat once
     * on this device (there is no token to ask with). Never throws; a failed request changes nothing.
     */
    @JvmStatic
    fun refreshUnread() = onMain {
        val current = session ?: return@onMain
        val now = SystemClock.elapsedRealtime()
        if (refreshing || (refreshedAt != 0L && now - refreshedAt < MIN_REFRESH_GAP_MS)) return@onMain
        refreshing = true
        refreshedAt = now
        io.execute {
            val answer = try {
                current.tokens.load(current.config.assistant)?.let {
                    BusymateUnreadClient.ask(current.apiOrigin, current.config.assistant, it, BusymateLaunch.SDK_VERSION)
                }
            } catch (_: Exception) { null }
            main.post {
                refreshing = false
                if (session === current && answer is BusymateUnreadClient.Answer.Known) apply(current, answer.unread)
            }
        }
    }

    /**
     * The person opens the chat from a badge or a bubble. The built-in components call this for you;
     * call it from your own UI just before you show the chat screen. It hides the teaser and asks the
     * chat (now, or as soon as it loads) to show the conversation at the new message.
     */
    @JvmStatic
    fun openChat() = onMain {
        val current = session ?: return@onMain
        current.openers?.engine?.tap(null)?.let { seed ->
            synchronized(seedLock) { pendingSeed = seed; seedExpires = SystemClock.elapsedRealtime() + SEED_WINDOW_MS }
        }
        openUntil = SystemClock.elapsedRealtime() + OPEN_WINDOW_MS
        openRequest += 1
        current.openers?.engine?.onChatOpened()
        if (current.state.dismiss()) { remember(current); publish(current) }
        for ((view, entry) in attached.entries.toList()) if (entry.reply != null) sendOpen(view, entry)
    }

    /** Hide the teaser bubble. The message stays unread: the badge keeps its count. */
    @JvmStatic
    fun dismissTeaser() = onMain {
        val current = session ?: return@onMain
        if (current.state.dismiss()) { remember(current); publish(current) }
    }

    /** Your user signed out: forget this device's visitor token and clear the badge. */
    @JvmStatic
    fun reset() = onMain {
        val current = session ?: return@onMain
        current.state.update(BusymateUnread.NONE)
        remember(current)
        publish(current)
        current.openers?.engine?.reset()
        synchronized(seedLock) { pendingSeed = null; seedExpires = 0L }
        io.execute { try { current.tokens.clear(current.config.assistant) } catch (_: Exception) { } }
    }

    /** Called on the main thread with the current value at once, then on every change. */
    @JvmStatic
    fun addOnUnreadListener(listener: OnUnreadListener) {
        if (listeners.add(listener)) onMain { if (listener in listeners) listener.onUnreadChanged(unreadFlow.value) }
    }

    @JvmStatic
    fun removeOnUnreadListener(listener: OnUnreadListener) {
        listeners.remove(listener)
    }

    /** Called on the main thread with the current teaser at once, then each time it shows, changes or hides. */
    @JvmStatic
    fun addOnTeaserListener(listener: OnTeaserListener) {
        if (teaserListeners.add(listener)) onMain { if (listener in teaserListeners) listener.onTeaserChanged(teaserFlow.value) }
    }

    @JvmStatic
    fun removeOnTeaserListener(listener: OnTeaserListener) {
        teaserListeners.remove(listener)
    }

    // ── openers ─────────────────────────────────────────────────────────────

    /**
     * Tells the SDK which screen of your app is showing, so the workspace's opener for it can appear
     * ("Plans", "Checkout", "Order/123"). Call it whenever the visible screen changes, also with ""
     * when no opener should show. The key is trimmed and limited to 120 characters of letters, digits
     * and ` _ . / : -` (anything else counts as ""). The same key twice does nothing; a new key
     * cancels a pending request and hides an opener that was showing for the old screen.
     *
     * Does nothing when [BusymateConfig.openers] is false (opt-out): no request, no timer, no state.
     */
    @JvmStatic
    fun setScreen(key: String?) = onMain {
        val current = session
        if (current == null) { pendingScreen = key; return@onMain }
        current.openers?.engine?.setScreen(key)
    }

    /**
     * The person taps the opener's bubble ([replyIndex] null) or one of its quick replies (its index in
     * [BusymateOpener.quickReplies]). Records the `tapped` or `replied` event, consumes the opener and
     * opens the chat like [openChat]; the next [ai.busymate.whitelabel.BusymateLaunch.chatUrl] carries
     * `opener=<id>.<render>` (and `reply=<index>`) once, so the chat starts from what the person tapped.
     * The built-in launcher calls this for you.
     */
    @JvmStatic
    @JvmOverloads
    fun openOpener(replyIndex: Int? = null) = onMain {
        val current = session ?: return@onMain
        val seed = current.openers?.engine?.tap(replyIndex)
        if (seed != null) synchronized(seedLock) { pendingSeed = seed; seedExpires = SystemClock.elapsedRealtime() + SEED_WINDOW_MS }
        openChat()
    }

    /** The person closes the opener (x): records `dismissed`, hides the bubbles and starts the quiet period. The badge stays until the chat opens. */
    @JvmStatic
    fun dismissOpener() = onMain { session?.openers?.engine?.dismiss() }

    /** Called on the main thread with the current opener at once, then each time one shows or hides. */
    @JvmStatic
    fun addOnOpenerListener(listener: OnOpenerListener) {
        if (openerListeners.add(listener)) onMain { if (listener in openerListeners) listener.onOpenerChanged(openerFlow.value) }
    }

    @JvmStatic
    fun removeOnOpenerListener(listener: OnOpenerListener) {
        openerListeners.remove(listener)
    }

    /** Like [addOnUnreadListener] for [badge]. */
    @JvmStatic
    fun addOnBadgeListener(listener: OnUnreadListener) {
        if (badgeListeners.add(listener)) onMain { if (listener in badgeListeners) listener.onUnreadChanged(badgeFlow.value) }
    }

    @JvmStatic
    fun removeOnBadgeListener(listener: OnUnreadListener) {
        badgeListeners.remove(listener)
    }

    private fun takeSeed(): List<Pair<String, String>> = synchronized(seedLock) {
        val seed = pendingSeed
        pendingSeed = null
        if (seed != null && SystemClock.elapsedRealtime() < seedExpires) seed else session?.openers?.engine?.controlSeed() ?: emptyList()
    }

    private fun sameCaps(a: BusymateOpenerCaps, b: BusymateOpenerCaps) =
        a.perVisit == b.perVisit && a.perWeek == b.perWeek && a.quietDaysAfterDismiss == b.quietDaysAfterDismiss

    private fun publishOpener(current: Session, opener: BusymateOpener?, badge: Int) {
        openerBadge = badge
        if (openerFlow.value != opener) {
            openerFlow.value = opener
            for (listener in openerListeners) listener.onOpenerChanged(opener)
        }
        publishBadge(current)
    }

    private fun publishBadge(current: Session) {
        val unread = current.state.unread
        val value = if (unread.count >= openerBadge) unread else BusymateUnread(openerBadge, unread.preview, unread.at)
        if (badgeFlow.value != value) {
            badgeFlow.value = value
            for (listener in badgeListeners) listener.onUnreadChanged(value)
        }
    }

    // ── the channel ─────────────────────────────────────────────────────────

    /** Runs on the UI thread (WebMessageListener contract). */
    private fun receive(view: WebView, entry: Attached, data: String?, sourceOrigin: Uri, reply: JavaScriptReplyProxy, answerV2: Boolean) {
        val current = session ?: return
        // The WebView already filtered by origin rule; checked again so a rule mistake cannot widen it.
        if (BusymateMessages.origin(sourceOrigin.toString()) !in current.origins) return
        when (val message = BusymateMessages.parse(data)) {
            null -> return
            is BusymateMessage.V2Request -> {
                // Not the identity pipe: say so at once, so the chat does not wait for a `hello`.
                if (answerV2) try {
                    reply.postMessage(org.json.JSONObject().put("bm", 2).put("id", message.id).put("ok", false).put("e", "unsupported").toString())
                } catch (_: Exception) { }
                return
            }
            is BusymateMessage.Unread -> apply(current, message.value)
            is BusymateMessage.PushRequest -> {
                entry.reply = reply
                sendPush(view, entry, onlyIfChanged = false)
                return
            }
            is BusymateMessage.Identity -> {
                val token = message.token
                current.openers?.engine?.reset()
                synchronized(seedLock) { pendingSeed = null; seedExpires = 0L }
                io.execute { try { current.tokens.save(current.config.assistant, token) } catch (_: Exception) { } }
            }
        }
        entry.reply = reply
        sendOpen(view, entry)
    }

    @Volatile private var pushRegistered = false

    /**
     * Tell the SDK your app holds a push token for THIS visitor (and has given it to your backend / Busymate).
     * Call with `false` on sign-out or when the token is removed. While a teammate has not answered yet the chat
     * then uses push instead of asking for an email, provided the OS notification switch is on too. The token
     * itself never reaches the chat. Any thread.
     */
    @JvmStatic
    fun setPushRegistered(registered: Boolean) {
        if (pushRegistered == registered) return
        pushRegistered = registered
        onMain { sendPushToAll(onlyIfChanged = true) }
    }

    /** The answer to "is push on?": the OS switch (reading it never prompts) and the app's own token flag. */
    private fun pushState(current: Session): BusymatePushState = BusymatePushState(
        granted = try { NotificationManagerCompat.from(current.context).areNotificationsEnabled() } catch (_: Exception) { false },
        registered = pushRegistered,
    )

    private fun sendPushToAll(onlyIfChanged: Boolean) {
        for ((view, entry) in attached.entries.toList()) if (entry.reply != null) sendPush(view, entry, onlyIfChanged)
    }

    /** A chat's own question is always answered; a foreground return or a flag change sends only a changed answer. */
    private fun sendPush(view: WebView, entry: Attached, onlyIfChanged: Boolean) {
        val current = session ?: return
        val state = pushState(current)
        if (onlyIfChanged && entry.pushSent == state) return
        entry.pushSent = state
        val text = BusymatePushWire.message(state)
        try { entry.reply?.postMessage(text) } catch (_: Exception) { /* that frame is gone */ }
        // The same signal the iOS SDK sends, for a frame that listens on its own window.
        if (BusymateMessages.originOfUrl(view.url) in current.origins) {
            view.evaluateJavascript("window.postMessage($text,location.origin)", null)
        }
    }

    /** Once per [openChat] and WebView, while the request is fresh and the chat is on screen. */
    private fun sendOpen(view: WebView, entry: Attached) {
        val current = session ?: return
        if (entry.openSent == openRequest || SystemClock.elapsedRealtime() >= openUntil || !view.isAttachedToWindow) return
        entry.openSent = openRequest
        try { entry.reply?.postMessage(BusymateMessages.OPEN_MESSAGE) } catch (_: Exception) { /* that frame is gone */ }
        // The same signal the iOS SDK sends, for a frame that listens on its own window.
        if (BusymateMessages.originOfUrl(view.url) in current.origins) {
            view.evaluateJavascript("window.postMessage(${BusymateMessages.OPEN_MESSAGE},location.origin)", null)
        }
    }

    private fun apply(current: Session, next: BusymateUnread) {
        if (current.state.update(next)) { remember(current); publish(current) }
    }

    private fun publish(current: Session) {
        val value = current.state.unread
        val bubble = current.state.teaser
        if (teaserFlow.value != bubble) {
            teaserFlow.value = bubble
            for (listener in teaserListeners) listener.onTeaserChanged(bubble)
        }
        if (unreadFlow.value != value) {
            unreadFlow.value = value
            for (listener in listeners) listener.onUnreadChanged(value)
        }
        publishBadge(current)
        current.openers?.engine?.onFollowUpChanged()
    }

    /** Remembers WHICH message was dismissed (a digest of its time, never its text). */
    private fun remember(current: Session) {
        try {
            val prefs = current.context.getSharedPreferences(BusymateTokenStore.PREFS, Context.MODE_PRIVATE)
            val key = DISMISSED_KEY + current.config.assistant
            val value = current.state.dismissedKey
            if (prefs.getString(key, null) != value) prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
        } catch (_: Exception) { }
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post { block() }
    }
}
