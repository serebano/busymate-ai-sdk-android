# Openers: a first message for the screen the person is on

A proactive opener is a short message (one to three bubbles) with up to four quick replies that your workspace sets for a screen in the Console, for example "Questions about the plans?" on your Plans screen. The SDK fetches the one for the screen the person is on, shows it above the chat button and, on a tap, opens the chat already started from that opener and the reply they chose. From SDK 1.2.0.

## At a glance

- **You get:** bubbles, quick replies, a badge and a dismiss control above your chat button, only on screens that have an opener, and only as often as the caps allow (one per launch, three a week, none for seven days after a dismiss).
- **You do:** switch it on once, and call `Busymate.setScreen(...)` when the visible screen changes.
- **On by default.** Every workspace has openers on in its Console; a workspace with no live opener answers 204 (one small request per screen at most, cached for the launch). With `openers = false` the SDK makes no request, starts no timer and keeps no state for this feature.
- **Follow-ups first:** while an unread follow-up shows, the opener waits (it is not shown and not counted).

```kotlin
// Application.onCreate: openers are on by default (openers = false opts out)
Busymate.init(this, BusymateConfig(assistant = "acme"))

// Whenever the visible screen changes (Compose: LaunchedEffect(screen), Views: onResume)
Busymate.setScreen("Plans")

// Compose (module sdk-compose): the follow-up bubble, the opener and the chat button in one
BusymateOpenerLauncher(onOpenChat = { openChatScreen() })

// Views (module sdk): ai.busymate.view.BusymateOpenerLauncher in your layout
launcher.onOpenChat = { openChatScreen() }

// Where you load the chat (the seed rides along once)
webView.loadUrl(BusymateLaunch.chatUrl(chatUrl, this))
```

Set up `init` and `attach` as in [follow-ups](follow-ups.md); openers use the same visitor token and the same button.

## Screens

`setScreen` takes a key you choose ("Plans", "Checkout", "Order/123"). It is trimmed and must be at most 120 characters of letters, digits and ` _ . / : -`; anything else counts as "" (no opener). Calling it with the same key does nothing. A new key cancels the pending request or timer of the old screen and hides an opener that was showing there. Pass "" when no opener should show. Target `screen:Plans` in Console for `setScreen("Plans")`; paths such as `/pricing` remain unchanged.

## What the SDK does

1. `GET <chat origin>/api/openers/v1?a=<assistant>&p=<screen>&l=<locale>&r=<0|1 returning>&s=android[&v=<visitor token>]` with `X-Busymate-SDK` and `If-None-Match`. No cookies, redirects are not followed, 8 s timeout. `204` means no opener for this screen; `304` keeps the cached one; anything else, a malformed body, or more than 8 KB means no opener. Nothing is logged.
2. Reusable public answers are cached in memory per screen, locale and visit count (with the ETag), for five minutes and at most 32 entries. Identity changes discard them.
3. The trigger decides when: `delay` waits that many seconds (0 to 60) on the screen; `scroll` and `exit` have no native signal and show at once.
4. When the bubbles are drawn: `POST /api/openers/v1/event` with `e = shown`. A tap on a bubble sends `tapped`, a quick reply `tapped` with its reply index, the dismiss control `dismissed`; each once per opener, with the `variant_id` the server chose. Text/plain, fire and forget, no retry.
5. Badge: while an opener shows, the launcher badge shows the larger of the unread count and the number of bubbles. After a dismiss the bubbles go and the badge stays until the chat opens.
6. A tap consumes the opener (not shown again this launch) and opens the chat; the next `BusymateLaunch.chatUrl(...)` carries `opener=<id>.<render>` and, for a reply, `reply=<index>` (0-based), once.

Caps live in the app's private preferences: `BusymateOpenerCaps(perVisit = 1, perWeek = 3, quietDaysAfterDismiss = 7)`, set through `BusymateConfig(openerCaps = ...)`.

## Your own UI

```kotlin
lifecycleScope.launch { Busymate.openers.collect { opener -> /* BusymateOpener? */ } }
```

```java
Busymate.addOnOpenerListener(opener -> { /* null hides */ });   // main thread, current value at once
```

`BusymateOpener(id, render, variantId, messages, quickReplies, trigger, screen)`. Draw it, then call `Busymate.openOpener()` for a bubble tap or `Busymate.openOpener(index)` for a reply (records the event, consumes the opener and opens the chat like `openChat()`), and `Busymate.dismissOpener()` for the x. `Busymate.badge` is the count a launcher should show.

## API

| Member | What it does |
|---|---|
| `BusymateConfig(openers, openerCaps)` | Openers are on by default; `openers = false` opts out. Sets the caps. |
| `Busymate.setScreen(key)` | Tells the SDK which screen is showing. |
| `Busymate.openers` / `addOnOpenerListener` | The opener to show, or null. |
| `Busymate.openOpener(replyIndex = null)` | Bubble or reply tapped: event, consume, open the chat. |
| `Busymate.dismissOpener()` | The x: event, quiet period, badge stays. |
| `Busymate.badge` | `StateFlow<BusymateUnread>`: unread, or the opener's bubble count when larger. |
| `BusymateOpenerLauncher` (Compose / View) | The ready-made launcher. |

Wording: override `busymate_opener_message`, `busymate_opener_reply` and `busymate_opener_dismiss` in your app's resources. The example app's main screen has Home / Plans / Checkout buttons that call `setScreen`, and uses the launcher in both flavours.

## Console settings and test mode

The SDK sends named screens as `screen:Plans`; a path such as `/pricing` stays a path. Use the corresponding key in Console targeting. Limits returned by the Console take precedence over SDK defaults, including the per-visit/week caps, quiet period, follow-up priority and small-screen badge-only setting.

Quick replies send a `tapped` event with the reply index. The server records `replied` only after the chat accepts that reply. The selected variant, screen and test marker travel into the seeded chat, keeping Shown and Learning attached to the right opener. Test impressions do not update learning counters.
Use `BusymateConfig(..., openersTesting = true)` to preview a workspace in Testing mode.

Screen transitions include `n`, the number of visits to that screen for this assistant. Repeating the current screen key or refreshing unread does not add a visit; call `setScreen` when navigation changes (including clearing it when leaving a screen). Web counts last for the tab session; native apps persist counts locally. This enables Console rules such as showing on the second visit.

## Private answers and sound

`private: true` and HTTP `private` / `no-store` answers are never kept in the reusable opener cache. Opener message text is never persisted to device/browser storage. Visitor-token changes and sign-out cancel pending text and clear displayed openers, reusable answers and pending seed metadata. Call `Busymate.reset()` when your app signs the user out or changes accounts.

Sound is off by default and enabled only by the Console `sound` setting. The SDK uses the system key-click effect only in normal ringer mode with system sound effects enabled. No new permission is requested.

The native opener stack is bounded to 65% of screen height; the web stack stays inside the available viewport. Longer stacks scroll so all four quick-reply controls remain reachable. Messages support up to 300 characters and replies up to 60.
