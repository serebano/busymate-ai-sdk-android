package ai.busymate.compose

import androidx.compose.ui.layout.layout
import androidx.compose.material3.SuggestionChipDefaults
import ai.busymate.Busymate
import ai.busymate.BusymateOpener
import ai.busymate.BusymateUnread
import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import ai.busymate.sdk.R as SdkR

/**
 * The ready-made launcher with openers: the chat button with its badge, and above it, when the mate has
 * something to say on the current screen ([Busymate.setScreen]), one to three message bubbles (they
 * appear one after the other), the quick replies and a dismiss control. An unread follow-up wins: while
 * its bubble shows, the opener waits.
 *
 *     BusymateOpenerLauncher(onOpenChat = { navController.navigate("chat") })
 *
 * A tap on a bubble or a reply records the event, then calls [onOpenChat]; load the chat through
 * `BusymateLaunch.chatUrl(...)` there so it starts from what the person tapped. The x dismisses the
 * bubbles and keeps the badge until the chat opens. With "Remove animations" on, everything appears at
 * once. Colours and shapes come from your [MaterialTheme]; text scales with the system font size.
 * Without `BusymateConfig(openers = true)` it is just the chat button and the follow-up bubble.
 *
 * @param opener the opener to draw; by default collected from [Busymate.openers].
 * @param teaser the follow-up bubble to draw; by default collected from [Busymate.teaser].
 */
@Composable
fun BusymateOpenerLauncher(
    onOpenChat: () -> Unit,
    modifier: Modifier = Modifier,
    opener: BusymateOpener? = Busymate.openers.collectAsState().value,
    teaser: BusymateUnread? = Busymate.teaser.collectAsState().value,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BusymateTeaserBubble(onClick = onOpenChat, teaser = teaser)
        val shown = opener != null && (teaser == null || !opener.followupsWin) && (!opener.smallScreenBadgeOnly || LocalConfiguration.current.screenWidthDp >= 600)
        AnimatedVisibility(visible = shown, enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
            opener?.let { OpenerStack(it, onOpenChat) }
        }
        BusymateLauncherButton(onClick = onOpenChat)
    }
}

@Composable
private fun OpenerStack(opener: BusymateOpener, onOpenChat: () -> Unit) {
    val scroll = remember(opener.id) { ScrollState(0) }
    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        // The scroll box cuts what is drawn below it: 8 dp of room inside it for the last shadow, taken back from its
        // reported height, so nothing moves (the room overlaps the gap above the chat button and takes no taps).
        modifier = Modifier
            .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.65f).dp)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val room = 8.dp.roundToPx().coerceAtMost(placeable.height)
                layout(placeable.width, placeable.height - room) { placeable.place(0, 0) }
            }
            .verticalScroll(scroll)
            .padding(bottom = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        IconButton(onClick = { Busymate.dismissOpener() }) {
            Icon(
                painter = painterResource(SdkR.drawable.busymate_ic_close),
                contentDescription = stringResource(SdkR.string.busymate_opener_dismiss),
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        opener.messages.forEachIndexed { index, message ->
            Staggered(opener.id, index) {
                Surface(
                    onClick = { Busymate.openOpener(); onOpenChat() },
                    modifier = Modifier.widthIn(max = 320.dp),
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shadowElevation = BubbleElevation,
                    border = bubbleEdge(),
                ) {
                    Text(message, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        opener.quickReplies.forEachIndexed { index, reply ->
            Staggered(opener.id, opener.messages.size + index) {
                SuggestionChip(
                    onClick = { Busymate.openOpener(index); onOpenChat() },
                    modifier = Modifier.widthIn(max = 320.dp),
                    label = { Text(reply) },
                    // A filled, raised chip: an outlined one has no surface of its own and is lost on a photo or a busy screen.
                    colors = SuggestionChipDefaults.suggestionChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    elevation = SuggestionChipDefaults.suggestionChipElevation(elevation = BubbleElevation),
                )
            }
        }
    }
}

/** Each item appears 140 ms after the one before it; at once when animations are off. */
@Composable
private fun Staggered(key: Any, index: Int, content: @Composable () -> Unit) {
    val motion = remember { Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled() }
    var visible by remember(key) { mutableStateOf(!motion) }
    LaunchedEffect(key) { if (motion) { delay(index * 140L); visible = true } }
    AnimatedVisibility(
        visible = visible,
        enter = if (motion) fadeIn(tween(200)) + slideInVertically(tween(260)) { it / 3 } else fadeIn(tween(0)),
    ) { content() }
}
