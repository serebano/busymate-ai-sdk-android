package ai.busymate

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** push-state 1.0.0: the question the chat asks and the booleans-only answer it gets. */
class BusymatePushTest {
    @Test fun onNeedsPermissionAndAToken() {
        assertTrue(BusymatePushState(granted = true, registered = true).on)
        assertFalse(BusymatePushState(granted = true, registered = false).on)
        assertFalse(BusymatePushState(granted = false, registered = true).on)
        assertFalse(BusymatePushState.OFF.on)
    }

    @Test fun theChatsQuestionIsRecognised() {
        assertEquals(BusymateMessage.PushRequest, BusymateMessages.parse("""{"type":"support.chat.v1.push_request"}"""))
        assertEquals(BusymateMessage.PushRequest, BusymateMessages.parse("""{"type":"support.chat.v1.push_request","extra":1}"""))
    }

    @Test fun theAnswerAndOtherShapesAreNotQuestions() {
        assertNull(BusymateMessages.parse("""{"type":"support.chat.v1.push","on":true}"""))
        assertNull(BusymateMessages.parse("""{"type":"support.chat.v2.push_request"}"""))
        assertNull(BusymateMessages.parse("""{"type":"support.chat.v1.push_request"""))
    }

    @Test fun theAnswerCarriesOnlyBooleansAndAVersion() {
        val json = JSONObject(BusymatePushWire.message(BusymatePushState(granted = true, registered = false)))
        assertEquals(setOf("type", "v", "granted", "registered", "on"), json.keys().asSequence().toSet())
        assertEquals("support.chat.v1.push", json.getString("type"))
        assertEquals(1, json.getInt("v"))
        assertTrue(json.getBoolean("granted"))
        assertFalse(json.getBoolean("registered"))
        assertFalse(json.getBoolean("on"))
        assertTrue(JSONObject(BusymatePushWire.message(BusymatePushState(true, true))).getBoolean("on"))
        assertEquals(
            """{"type":"support.chat.v1.push","v":1,"granted":false,"registered":false,"on":false}""",
            BusymatePushWire.message(BusymatePushState.OFF),
        )
    }
}
