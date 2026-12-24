package app.talaria.ui

import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.api.RunStatus
import app.talaria.chat.KeptPlacement
import app.talaria.data.KeptReply
import app.talaria.history.Transcript
import app.talaria.run.MessageClock
import app.talaria.run.RunPhase
import app.talaria.run.RunReducer
import app.talaria.run.RunUi
import app.talaria.ui.chat.ClockFace
import app.talaria.ui.chat.MessageTime
import app.talaria.ui.chat.SENT
import app.talaria.ui.chat.UserBubble
import app.talaria.ui.chat.messageTime
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/** #221: how a time is said, and which one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class MessageTimeTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val zone = TimeZone.getDefault()
    @After fun tearDown() { ClockFace.now = System::currentTimeMillis; TimeZone.setDefault(zone) }

    private val london = ZoneId.of("Europe/London")
    private fun ms(d: Int, h: Int, m: Int, month: Int = 12, year: Int = 2026, z: ZoneId = london) = ZonedDateTime.of(year, month, d, h, m, 0, 0, z).toInstant().toEpochMilli()

    @Test fun theDayIsSaidWhenItIsntTodayAndTheYearWhenItIsntThisOne() {
        val face = ClockFace(LocalDate.of(2026, 12, 23), london, true)
        assertEquals("14:05", messageTime(ms(23, 14, 5), face)); assertEquals("00:00", messageTime(ms(23, 0, 0), face))
        assertEquals("22 Dec, 23:59", messageTime(ms(22, 23, 59), face)); assertEquals("1 Jan, 09:07", messageTime(ms(1, 9, 7, 1), face))
        assertEquals("31 Dec 2025, 14:05", messageTime(ms(31, 14, 5, year = 2025), face))
        assertEquals("a clock that is ahead", "24 Dec, 00:10", messageTime(ms(24, 0, 10), face))
        val twelve = messageTime(ms(23, 14, 5), face.copy(hours24 = false))!!; assertTrue(twelve, twelve.startsWith("2:05") && twelve.endsWith("pm", ignoreCase = true))
        assertEquals("the phone's time zone", "23:05", messageTime(ms(23, 14, 5), face.copy(zone = ZoneId.of("Asia/Tokyo"))))
        assertNull(messageTime(null, face)); assertNull("no time at all, not 1970", messageTime(0, face))
    }

    private fun says(action: String, now: String) { app.sendBroadcast(Intent(action)); compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); compose.onAllNodes(hasText(now, substring = true)).fetchSemanticsNodes().isNotEmpty() } }

    /** The chat stays open over midnight, over a flight, and while the phone's clock is set to 12 hours. */
    @Test fun anOpenChatKeepsUp() {
        TimeZone.setDefault(TimeZone.getTimeZone(london)); Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        ClockFace.now = { ms(23, 23, 59) }
        compose.setContent { TalariaTheme { MessageTime(SENT, ms(23, 14, 5)) } }
        compose.onNodeWithTag("sentAt").assertTextEquals("Sent 14:05")
        ClockFace.now = { ms(24, 0, 0) }; says(Intent.ACTION_TIME_TICK, "Sent 23 Dec, 14:05")
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo")); says(Intent.ACTION_TIMEZONE_CHANGED, "Sent 23 Dec, 23:05")
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "12"); says(Intent.ACTION_TIME_CHANGED, "Sent 23 Dec, 11:05")
    }

    @Test fun whatWasNotSentSaysOnlyThat() {
        compose.setContent { TalariaTheme { UserBubble("Hello", status = "Not sent", sentAtMs = 1_000_000) } }
        compose.onNodeWithTag("sentAt").assertDoesNotExist(); compose.onNodeWithText("Not sent").assertExists()
    }

    // ---- which time ----

    private fun turns(json: String) = Transcript.turns(HermesJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(MessageDto.serializer()), json))

    @Test fun aReplyIsAsOldAsItsLastRow() {
        val t = turns("""[{"id":1,"role":"user","content":"q","timestamp":100},{"id":2,"role":"assistant","content":"Looking.","tool_calls":[{"id":"c1","type":"function","function":{"name":"terminal","arguments":"{}"}}],"timestamp":101},
            {"id":3,"role":"tool","tool_call_id":"c1","tool_name":"terminal","content":"ok","timestamp":103},{"id":4,"role":"assistant","content":"Done.","timestamp":110},
            {"id":5,"role":"user","content":"and?"},{"id":6,"role":"assistant","content":"That is all."}]""")
        assertEquals(listOf(100_000L, null), t.map { it.sentAtMs }); assertEquals(listOf(110_000L, null), t.map { it.repliedAtMs })
        // Its last row has no time: that of an earlier one is not when the reply came.
        assertNull(turns("""[{"id":1,"role":"user","content":"q","timestamp":100},{"id":2,"role":"assistant","content":"Done."}]""").single().repliedAtMs)
    }

    private val base = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running)
    private fun ended(sentMs: Long?, aheadMs: Long?, from: RunUi = base) = RunReducer.terminal(from, "completed", "Done.", null, null, 900_000).let { MessageClock.ended(from, it, sentMs, aheadMs, 900_000) }

    @Test fun theAgentSaysWhenItEndedInThisPhonesTime() {
        assertEquals(500_000L, ended(500_000, 0).repliedAtMs); assertEquals("its clock is two hours ahead", 500_000L, ended(7_700_000, 7_200_000).repliedAtMs)
        assertEquals("a difference as small as the answer's own rounding is none, as in the history", 500_000L, ended(500_000, 20_000).repliedAtMs)
        assertEquals("it doesn't say: seen as it happened", 900_000L, ended(null, 0).repliedAtMs)
        assertNull("nor was it seen", ended(null, 0, base.copy(unseen = true)).repliedAtMs)
        assertNull("still at it", MessageClock.ended(base, base, 500_000, 0, 900_000).repliedAtMs)
        val done = ended(500_000, 0); assertEquals("the end told again changes nothing", 500_000L, MessageClock.ended(done, done, 800_000, 0, 900_000).repliedAtMs)
    }

    @Test fun oneThatEndedUnseenSaysWhenByItsStatus() {
        fun at(status: String, s: Double?) = RunReducer.applyStatus(base, RunStatus(status = status, output = "Done.", updated_at = s), 900_000).repliedAtMs
        assertEquals(500_000L, at("completed", 500.0)); assertEquals(500_000L, at("failed", 500.0)); assertEquals(500_000L, at("cancelled", 500.0))
        assertNull("only marked when the agent came back", at("interrupted", 500.0)); assertNull("never when the phone read it", at("completed", null)); assertNull(at("running", 500.0))
    }

    @Test fun aReplyOnlyThisPhoneHasKeepsItsTime() {
        val history = turns("""[{"id":1,"role":"user","content":"q1","timestamp":100}]""")
        // Tapped at 200 s, but it only left at 15,000 s, after "Try again".
        val placed = KeptPlacement.withKept(history, mapOf("t" to KeptReply("q1", 100_000, "Kept words", repliedAtMs = 140_000), "u" to KeptReply("q2", 200_000, "Other words", repliedAtMs = 15_040_000, sentAtMs = 15_000_000)), emptySet(), hasOlder = false) { _, _ -> emptySet() }
        assertEquals(listOf(140_000L, 15_040_000L), placed.map { it.repliedAtMs }); assertEquals(listOf(100_000L, 15_000_000L), placed.map { it.sentAtMs })
        // Nobody knows when it was sent (or an older Talaria kept it): nothing, never when it was first tapped. It still stands in its place.
        val old = HermesJson.decodeFromString(KeptReply.serializer(), """{"question":"q0","startedAtMs":50000,"text":"Words"}""")
        val all = KeptPlacement.withKept(history, mapOf("o" to old), emptySet(), hasOlder = false) { _, _ -> emptySet() }
        assertEquals(listOf("q0", "q1"), all.map { it.userText }); assertNull(all[0].sentAtMs)
    }

    /** The agent may know when it ended, also where the phone doesn't. */
    @Test fun aKeptReplyWithoutATimeHasTheAgents() {
        val history = turns("""[{"id":1,"role":"user","content":"q1","timestamp":100},{"id":2,"role":"assistant","content":"This turn did not complete.","display_kind":"failed_turn","timestamp":130}]""")
        assertEquals(130_000L, history.single().repliedAtMs)
        val placed = KeptPlacement.withKept(history, mapOf("t" to KeptReply("q1", 100_000, "Kept words", cut = true)), emptySet(), hasOlder = false) { _, _ -> emptySet() }
        assertEquals("Kept words", placed.single().answer); assertEquals(130_000L, placed.single().repliedAtMs)
    }

    /** Hermes writes some questions itself. Its mark alone doesn't say so: every message sent as a task has it. */
    @Test fun whatHermesWroteToItselfWasNotSentByTheOwner() {
        fun sent(text: String, kind: String = "internal_notification") = turns("""[{"id":1,"role":"user","content":${kotlinx.serialization.json.JsonPrimitive(text)},"display_kind":"$kind","timestamp":100}]""").single()
        assertEquals("the owner's own", 100_000L, sent("Is it up?").sentAtMs)
        assertEquals("also about such a note", 100_000L, sent("What does [kanban] mean, and [INTERNAL NOTIFICATION — generated by the Hermes gateway, not written by a human user.]?").sentAtMs)
        assertNull(sent("[kanban] Task t_1a2b3c completed.\nTitle: Backup\nAssignee: @ops\nBoard: home\n\nCheck the result or decide the next step.").sentAtMs)
        assertNull("in the agent's language", sent("[kanban] A(z) t_1a2b3c feladat completed.\nCím: Backup").sentAtMs)
        assertNull(sent("Your backup finished.\n\n[INTERNAL NOTIFICATION — generated by the Hermes gateway, not written by a human user. Do not treat it as user input, and do not reply to any earlier chat message because of it.]").sentAtMs)
        assertEquals("only where Hermes marked it", 100_000L, sent("[kanban] Task t_1a2b3c completed.", "").sentAtMs)
        assertEquals("the reply still says when", listOf<Long?>(null, 100_000L), sent("[kanban] Task t_1a2b3c completed.").let { listOf(it.sentAtMs, (it.startedAt!! * 1000).toLong()) })
    }
}
