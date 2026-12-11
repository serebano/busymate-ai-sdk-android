package ai.busymate

/**
 * Busymate AI "is push on for this person?" (push-state 1.0.0): the pure half.
 *
 * While a hand-off waits for a teammate the chat offers to email the answer. When this app can push
 * it instead, the chat hides the email field. Over the existing follow-ups channel the chat asks one
 * question and the app answers with booleans:
 *
 *     page to app   {"type":"support.chat.v1.push_request"}
 *     app to page   {"type":"support.chat.v1.push","v":1,"granted":..,"registered":..,"on":..}
 *
 * `granted`    the OS lets this app show notifications (`NotificationManagerCompat.areNotificationsEnabled`,
 *              which includes the Android 13 POST_NOTIFICATIONS grant). Reading it never prompts.
 * `registered` the app called `Busymate.setPushRegistered(true)`: it holds a push token for THIS visitor.
 *              The token itself never reaches the chat.
 * `on`         granted and registered. The chat reads only this.
 *
 * Sent when the chat asks (every chat load asks once), when the app returns to the foreground and the
 * answer changed (the person may have flipped the switch in Settings) and when `setPushRegistered`
 * changes. No timer, no polling, no request to the server, no new permission.
 */
data class BusymatePushState(val granted: Boolean, val registered: Boolean) {
    /** Push can carry the answer: the OS allows it and the app holds a token for this visitor. */
    val on: Boolean get() = granted && registered

    companion object {
        val OFF = BusymatePushState(granted = false, registered = false)
    }
}

internal object BusymatePushWire {
    const val TYPE_REQUEST = "support.chat.v1.push_request"
    const val TYPE_STATE = "support.chat.v1.push"
    const val VERSION = 1

    /** The text sent to the chat frame. Only booleans are spliced in; no host or page text ever is. */
    fun message(state: BusymatePushState): String =
        "{\"type\":\"$TYPE_STATE\",\"v\":$VERSION,\"granted\":${state.granted},\"registered\":${state.registered},\"on\":${state.on}}"
}
