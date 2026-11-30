package ai.busymate

/**
 * When an opener appears: [kind] is `delay`, `scroll` or `exit`; [value] is seconds (0..60) for a delay.
 * Native apps have no scroll or exit signal of their own, so every kind shows as soon as the screen is
 * on (after `delay` seconds for a delay).
 */
data class BusymateOpenerTrigger(val kind: String, val value: Int)

/**
 * A proactive opener for the current screen: one to three short messages from the mate and up to four
 * quick replies, chosen by the workspace in the Console (Openers). Shown by the ready-made launcher or
 * by your own UI over [Busymate.openers].
 *
 * @property id the opener's id.
 * @property render which rendering of it the server picked; it travels with every event.
 * @property variantId the experiment variant the server picked, or null.
 * @property messages 1 to 3 bubbles, each at most 280 characters.
 * @property quickReplies 0 to 4 replies, each at most 60 characters.
 * @property trigger when the server wants it shown.
 * @property screen the screen key it was fetched for ([Busymate.setScreen]).
 */
data class BusymateOpener(
    val id: String,
    val render: String,
    val variantId: String?,
    val messages: List<String>,
    val quickReplies: List<String>,
    val trigger: BusymateOpenerTrigger,
    val screen: String,
    val caps: BusymateOpenerCaps? = null,
    val followupsWin: Boolean = true,
    val smallScreenBadgeOnly: Boolean = false,
    val isTest: Boolean = false,
    val sound: Boolean = false,
)

/** For hosts that do not collect [Busymate.openers]: the opener to show, or null to hide it. Main thread. */
fun interface OnOpenerListener {
    fun onOpenerChanged(opener: BusymateOpener?)
}

/**
 * How often the SDK may show an opener. Counted on this device and remembered across launches.
 *
 * @property perVisit openers shown per app launch (default 1).
 * @property perWeek openers shown in any rolling 7 days (default 3).
 * @property quietDaysAfterDismiss days without an opener after the person dismisses one (default 7).
 */
data class BusymateOpenerCaps @JvmOverloads constructor(
    val perVisit: Int = 1,
    val perWeek: Int = 3,
    val quietDaysAfterDismiss: Int = 7,
)
