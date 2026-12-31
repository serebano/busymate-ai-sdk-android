# Changelog

## Unreleased

- License: the SDK is now MIT. Adds a `LICENSE` file; packages carry it from the next release. No SDK code or wire change.

## 1.3.0

- **Push tells the chat to skip the email (push-state 1.0.0).** While a hand-off waits for a teammate, the chat's "The team will answer shortly" card offers to email the answer. When this app can push it instead, the chat hides the email field. Over the existing follow-ups channel (`BusymateEvents`) the chat asks `support.chat.v1.push_request`; the SDK answers `support.chat.v1.push {v:1, granted, registered, on}`, booleans only, never a token. `granted` is the OS notification switch (`NotificationManagerCompat.areNotificationsEnabled`, which includes the Android 13 grant; reading it never prompts), `registered` is the new `Busymate.setPushRegistered(true)` that your app calls once it holds a push token for this visitor. Sent when the chat asks, on return to the foreground if the answer changed, and when `setPushRegistered` changes. No timer, no polling, no request, no new permission. New `BusymatePush.kt`; `Busymate.kt`, `BusymateMessages.kt` and `BusymateLaunch.kt` (version constant) change. Identity v1/v2 and microphone bytes unchanged. Version 1.2.2 stays immutable. Contract: busymate-ai-project `.coordination/plans/g5b-web-reply-wait/SDK-PUSH-SIGNAL.md`.

## 1.2.2

- **Every corner of a bubble is round** (serebano/busymate-ai-src#7676). The follow-up bubble and the opener bubbles (Compose and Views) drew the corner next to the chat button as a 6 dp "tail". On an opener as wide as the column (320 dp), flush with the quick replies' edge, that square-looking corner read as a bubble cut off by its container (seen on a 360 dp phone). All four corners are now 20 dp, like the website widget's bubbles. Width, alignment with the quick replies, elevation and edge are unchanged. No API or wire change. A custom `shape` passed to the Compose `BusymateTeaserBubble` is kept.

## 1.2.1

- **Openers are on by default** (`openers = false` opts out), like follow-ups and the other SDKs (owner 2026-12-02, busymate-ai-src#7676). 1.2.0 shipped them off by default; that release stays immutable.
- **Bubbles read on any screen background** (serebano/busymate-ai-src#7676). The follow-up bubble, the opener bubbles and the quick replies (Compose and Views) wear one elevation: Material level 3 (6 dp, was 3 dp) and a 1 dp hairline edge (`onSurface` at 13%, the website widget's edge; 20% on a dark surface, where a shadow does not show). The Compose quick replies are now filled, raised chips (`surfaceContainerHigh`): the outlined ones had no surface and were lost on a photo or a busy screen; the View quick replies get the same elevation. The opener's scroll box no longer cuts the last shadow. No layout change, no asset, no API or wire change.

## 1.2.0

- Private opener responses bypass reusable caches; account changes cancel pending personal text and clear opener state before another visitor can see it.

Console delivery settings are honored, including caps, follow-up priority and small-screen badge-only. Named screen keys and repeat-screen counts match the server. Quick replies preserve variant/page/test metadata and report tapped; the server alone records accepted replies. Control groups report held without showing a bubble and pass attribution to the chat. Optional testing mode previews Testing openers.

Openers: a proactive first message for the screen the person is on, chosen by the workspace in the Console. On by default (slice S4 of the Openers feature; the server contract `GET /api/openers/v1` is built against, not yet live). Owner 2026-12-02: openers are available to every integration, native and web, like follow-ups (busymate-ai-src#7676).

- **Config.** `BusymateConfig(assistant, openers = true, openerCaps = BusymateOpenerCaps(perVisit = 1, perWeek = 3, quietDaysAfterDismiss = 7))`. On by default: every workspace has openers on in its Console (busymate-ai-src#7665) and a workspace with no live opener answers 204, so nothing shows (one small request per screen at most, cached for the launch). With `openers = false` there is no request, no timer, no state and no UI work.
- **API.** `Busymate.setScreen("Plans")` (key trimmed, at most 120 characters of `[A-Za-z0-9 _./:-]`, else ""; the same key twice does nothing; a new key cancels the pending request or timer and hides an opener still showing for the old screen). `Busymate.openers` (`StateFlow<BusymateOpener?>`) and `addOnOpenerListener(OnOpenerListener)` for Java. `Busymate.openOpener(replyIndex = null)` (tapped / replied, then opens the chat), `Busymate.dismissOpener()`. `Busymate.badge` (`StateFlow<BusymateUnread>`: unread, or the opener's messages when more).
- **Server.** `GET <chat origin>/api/openers/v1?a&p&l&r&s=android[&v]` with `If-None-Match`, `X-Busymate-SDK`; no cookies, no redirects, 8 s, at most 8 KB; 200 / 204 / 304, anything else or malformed means no opener. In-memory cache per screen and locale with the ETag (an answer is reused for 5 minutes). Events `shown`, `tapped`, `replied`, `dismissed` go to `POST /api/openers/v1/event` (text/plain, fire and forget, no retry) with the server's `variant_id`. The visitor token is the follow-ups token, read only; nothing new is stored but the caps.
- **Caps** (persisted in the app's private preferences): one opener per app launch, three per rolling week, none for seven days after a dismiss. Counted when the bubbles are drawn. Follow-up wins: while an unread follow-up (count or bubble) is showing, the opener is held back, not shown and not counted, and shows when nothing is unread.
- **Trigger.** `delay` waits that many seconds on the screen (cancelled by a screen change); `scroll` and `exit` have no native signal and show at once.
- **Launcher.** `BusymateOpenerLauncher` in `sdk-compose` (Compose, Material 3) and `ai.busymate.view.BusymateOpenerLauncher` in `sdk` (Views): follow-up bubble, one to three staggered message bubbles, quick replies, dismiss, chat button with badge; light and dark, 48dp targets, TalkBack labels, font scaling, reduced motion honoured. Visual polish still needs a design pass.
- **Seeding.** After a tap, the next `BusymateLaunch.chatUrl(...)` appends `opener=<id>.<render>` (and `reply=<index>`) once, then forgets it. `BusymateLaunch.kt` (launch 1.1.0) changes its version constant and adds this append hook (`seed`, null unless the SDK sets it, so a copy used on its own behaves exactly as before).
- 43 new JVM tests (wire rules, a mocked local server for 200/204/304/malformed/oversize/redirect/event, the state machine: caps, follow-up wins, triggers, seeding). Identity v1/v2 bytes, microphone adapter 1.0.2 and files adapter 1.0.0 are unchanged. Version 1.1.0 stays immutable.

## 1.1.0

Follow-ups on your app's own screens: a message channel between the chat WebView and the app, an unread badge and a message bubble (owner ask 2026-11-27, "follow-ups on every surface").

- **Channel.** `Busymate.attach(webView)` registers a `WebViewCompat.addWebMessageListener` named `BusymateEvents`, and `BusymateBridge` when that name is free (the frozen kit v2 identity pipe keeps the name when installed, so call `attach` after `BusymateBridge.install`). Allowed origins are only the chat's own: `https://busymate.ai`, `https://<assistant>.busymate.ai`, the origin of your chat URL and the exact https origins you list. No `addJavascriptInterface`. Messages are schema-checked (at most 4 KB) and unknown types are dropped. Handled: `support.chat.v1.unread` `{n, t, at}` and `support.chat.v1.identity` `{v}`; sent: `support.chat.v1.open` when the person opens the chat from the badge or bubble.
- **API.** `Busymate.init(context, BusymateConfig(assistant))`, `Busymate.unread` (`StateFlow<BusymateUnread(count, preview, at)>`), `Busymate.teaser`, `OnUnreadListener` / `OnTeaserListener` for Java and callbacks, `refreshUnread()`, `openChat()`, `dismissTeaser()`, `reset()`.
- **With the WebView closed.** `refreshUnread()` sends `POST <chat origin>/api/chat/unread` with `{a, v}`; it runs by itself on init, on every app foreground (`ProcessLifecycleOwner` `ON_START`) and when the chat screen closes. One small request, no polling, no background work, no permission.
- **Token.** The visitor token is encrypted with a non-exportable Android Keystore key (AES-256-GCM, bound to the assistant), kept in private preferences and never logged. A value that does not open is deleted (fail closed).
- **Components (Material 3, light and dark, font scaling, TalkBack).** `BusymateLauncherButton` (count badge) and `BusymateTeaserBubble` (preview, a dismiss control that leaves the message unread, tap opens the chat at the conversation). Views in `sdk` (`ai.busymate.view`, no Material library needed); Jetpack Compose in the new optional module `sdk-compose` (`ai.busymate.compose`), so apps without Compose take on no Compose dependency.
- **Dependencies.** `sdk` adds kotlinx-coroutines-core 1.10.2 (for `StateFlow`). `sdk-compose` uses the Compose BOM 2025.07.00.
- **Example app.** A main screen (`HomeActivity`) with the button and the bubble in both flavours; the chat moved behind it (`ChatActivity`). Guide: `docs/follow-ups.md`.
- 35 new JVM tests (message schema and origins, token store with real AES-GCM, badge/bubble rules, server answers). Identity v1/v2, microphone adapter 1.0.2 and files adapter 1.0.0 bytes are unchanged; `BusymateLaunch.kt` changes only its version constant. Version 1.0.5 stays immutable.

## 1.0.5

Launch parameters. New `BusymateLaunch.kt` (launch 1.0.0): `BusymateLaunch.chatUrl(chatUrl, context)` appends `sdkVersion=<this SDK's version>` and `hostAppId=<your applicationId>` (only when it matches `^[A-Za-z][A-Za-z0-9._-]{1,127}$`) to the chat address you load, so the workspace's Insights can show which SDK release, in which app, a chat ran in. Your own query items (`channel=android`) are kept. No new request, permission or stored id. Wrap the URL you load: `webView.loadUrl(BusymateLaunch.chatUrl(chatUrl, context))`; the example app does. Identity v1/v2 and microphone/files sources are unchanged. Version 1.0.4 stays immutable.

## 1.0.4

Chat address: the hosted chat's frame address is now `https://busymate.ai/chat/w/<assistant>` (busymate-ai-src#6079: no `/support` URLs). The example app defaults to `https://busymate.ai/chat/w/demos?channel=android&locale=en` and the docs name the new address. `/support/<assistant>` keeps working forever as a silent alias, so apps built on 1.0.3 and older need no change. No SDK source bytes changed (identity v1/v2, microphone adapter 1.0.2 and files adapter 1.0.0 are identical to 1.0.3).

## 1.0.3

Attachments: the hosted chat's attach (+) button now opens the system document picker. Android WebView ignores `<input type="file">` unless the host's `WebChromeClient` answers `onShowFileChooser`, which no SDK piece did, so on 1.0.2 and older the + button did nothing (reported 2026-11-19 after visitor attachments went live in every workspace chat). New `BusymateFiles.kt` (files adapter 1.0.0): registers `OpenDocument`/`OpenMultipleDocuments` launchers, wraps the host `WebChromeClient` at `ON_START` (forwarding every other callback; a host that already overrides `onShowFileChooser` keeps its own) and exposes an inert `window.BusymateFiles` capability object to busymate.ai and the listed origins. No new permission. Microphone adapter 1.0.2 (wire 1 unchanged) installs it, so hosts using the microphone adapter only update the SDK. Identity v1/v2 bytes unchanged. Example app installs it explicitly. Verified on a farm Pixel 4a (Android 13): + opens the picker, an image and a PDF attach and the mate reads both.

## 1.0.2

Release packaging: the microphone adapter source (`BusymateMicrophone.kt`, adapter 1.0.1, wire 1, sha256 `7b49ef8232dd8b834b54927b58d5f980fce3c17914380523fde1124696a49632`) is attached to every GitHub release and listed in `SHA256SUMS`; docs link the release, not busymate.ai. No SDK code change (refs serebano/busymate-ai-src#2156). CI also uploads the example debug APK as a build artifact.

## 1.0.1

Microphone adapter 1.0.1 (microphone wire 1 unchanged): `allowMedia` now asks Android for `RECORD_AUDIO` when an allowed chat origin requests audio capture before the app holds the permission, then grants or denies that WebView request with the user's answer. 1.0.0 denied such requests silently, so a chat capture path that did not send the `BusymateMicrophone` event first (for example the chat's built-in speech dictation) never showed the OS prompt (#7). Untrusted origins and non-audio requests are still denied without a prompt. Identity v1/v2 source bytes are unchanged. The example app now defaults to the public `demos` workspace. Upgrading needs your app's own release.

Keyboard and window insets (documentation and example app only; no SDK source bytes changed for this item): the example `ChatActivity` declares `adjustResize` and applies the `ime()` + system-bar insets on an edge-to-edge window so the hosted chat's composer docks on the keyboard; `docs/configuration.md` → "Keyboard and window insets" explains the three host-window configurations and which one hides the composer (busymate-ai-src#2097).

## 1.0.0

First independent OS distribution: existing identity v1 bridge, frozen identity v2 bridge build 2.0.0, and microphone adapter 1.0.0. Identity source bytes are unchanged. Hosted chat receives updates separately; your native app release is needed to install or upgrade native SDK code.
