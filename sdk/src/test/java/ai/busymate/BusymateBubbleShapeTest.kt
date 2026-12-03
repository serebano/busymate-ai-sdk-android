package ai.busymate

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bubbles above the chat button (follow-up and openers, Compose and Views) have every corner round. 1.2.1 and
 * earlier drew the bottom end corner as a 6 dp "tail": on a full-width opener bubble, flush with the quick replies'
 * edge, it read as a bubble cut off by its container (CPH2581, 2026-12-03). The four components must share the one
 * shape, so this reads their sources: the module has no screenshot tests.
 */
class BusymateBubbleShapeTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "release-manifest.json").isFile }
    private fun source(path: String) = File(root, path).readText()

    @Test fun composeBubblesShareTheRoundShape() {
        val followUps = source("sdk-compose/src/main/java/ai/busymate/compose/BusymateFollowUps.kt")
        val openers = source("sdk-compose/src/main/java/ai/busymate/compose/BusymateOpenerLauncher.kt")
        assertTrue(followUps.contains("internal val BubbleShape: Shape = RoundedCornerShape(20.dp)"))
        assertTrue(followUps.contains("shape: Shape = BubbleShape"))
        assertTrue(openers.contains("shape = BubbleShape"))
        for (text in listOf(followUps, openers)) assertFalse(Regex("bottom(End|Start) = ").containsMatchIn(text))
    }

    @Test fun viewBubblesShareTheRoundCorner() {
        val colors = source("sdk/src/main/java/ai/busymate/followups/view/BusymateColors.kt")
        assertTrue(colors.contains("internal const val BUBBLE_CORNER_DP = 20f"))
        for (path in listOf("BusymateOpenerLauncher.kt", "BusymateTeaserBubble.kt")) {
            val text = source("sdk/src/main/java/ai/busymate/followups/view/$path")
            assertTrue(path, text.contains("cornerRadius = dp(BusymateColors.BUBBLE_CORNER_DP).toFloat()"))
            assertFalse(path, text.contains("cornerRadii"))
        }
    }

    @Test fun bubbleAndQuickRepliesShareOneMaxWidth() {
        val openers = source("sdk-compose/src/main/java/ai/busymate/compose/BusymateOpenerLauncher.kt")
        assertTrue(Regex("widthIn\\(max = 320.dp\\)").findAll(openers).count() == 2)
        val views = source("sdk/src/main/java/ai/busymate/followups/view/BusymateOpenerLauncher.kt")
        assertTrue(Regex("maxWidth = dp\\(320f\\)").findAll(views).count() == 2)
    }
}
