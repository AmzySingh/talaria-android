package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.history.Transcript
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.AnswerCheck
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** #39: what Hermes puts in a chat after the reply (recorded from a real Hermes). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class BackgroundTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun unread(): Set<String> { var v: Set<String>? = null; val t = Thread { v = kotlinx.coroutines.runBlocking { h.graph.store.unread.first() } }.apply { start() }; until { !t.isAlive }; return v.orEmpty() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun rows(json: String) = HermesJson.decodeFromString(ListSerializer(MessageDto.serializer()), json)

    private val RESULT = "[ASYNC DELEGATION BATCH COMPLETE — deleg_5438d630]\nA background fan-out unit you dispatched earlier — 1 subagent(s) — has finished.\n\n--- ✓ TASK 1/1: count the files (status=completed) ---\nThere are 42 files.\nFull live transcript (complete tool/assistant trace): /root/.hermes/delegations/deleg_5438d630.jsonl"
    private val dispatched = """{"id":2,"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","function":{"name":"delegate_task","arguments":"{\"goal\":\"count the files\"}"}}],"timestamp":101},
      {"id":3,"role":"tool","tool_call_id":"c1","tool_name":"delegate_task","content":"{\"status\": \"dispatched\", \"delegation_id\": \"deleg_5438d630\", \"goals\": [\"count the files\"]}","timestamp":102},
      {"id":4,"role":"assistant","content":"A helper is counting.","timestamp":103}"""
    private fun result(id: Int, at: Int) = """{"id":$id,"role":"user","display_kind":"async_delegation_complete","content":${JsonPrimitive(RESULT)},"timestamp":$at}"""

    // ---- the row ----
    @Test fun aResultIsNoMessageOfTheOwner() {
        val t = Transcript.turns(rows("""[{"id":1,"role":"user","display_kind":"internal_notification","content":"Count the files","timestamp":100}, $dispatched, ${result(5, 120)}]"""))
        assertEquals(2, t.size); val r = t[1]
        assertTrue(r.machine); assertNull("never in the owner's bubble", r.userText); assertTrue("it ends the task before it", r.startsTask)
        assertTrue(r.result.contains("There are 42 files.")); assertFalse("no path of the agent", r.result.contains("/.hermes/")); assertFalse(r.result.contains("ASYNC DELEGATION"))
        assertFalse("its result is there", t[0].helperOut)
    }
    /** As Hermes writes it (proof, section 1): only what the helpers said is shown. */
    @Test fun onlyWhatTheHelpersSaidIsShown() {
        val raw = "[ASYNC DELEGATION BATCH COMPLETE — deleg_5438d630]\nA background fan-out unit you dispatched earlier — 1 subagent(s) — has finished; integrate the result.\n\nDispatched: 2026-12-01 03:21:40 (6s ago)\nRole: leaf   Model: m-one   Total duration: 6.38s\n\n--- ✓ TASK 1/1: count the files  (status=completed, api_calls=1, 6.26s) ---\nThere are 42 files, the config is in /root/.hermes/config.yaml.\nFull live transcript (complete tool/assistant trace): /root/.hermes/delegations/x.jsonl"
        val r = Transcript.helperResult(raw)
        assertFalse(r, r.contains("Model:") || r.contains("Dispatched") || r.contains("integrate") || r.contains("ASYNC")); assertFalse(r.contains("delegations/x.jsonl"))
        assertTrue("nothing over the only one (READ-18)", r.startsWith("There are 42 files"))
        assertTrue("what it found stays (FMT-2)", r.contains("There are 42 files, the config is in /root/.hermes/config.yaml."))
    }
    @Test fun aSentHelperIsReadAsWhatItIs() {
        val odd = """{"id":2,"role":"assistant","content":"","tool_calls":[{"id":"c1","type":"function","function":{"name":"delegate_task","arguments":"{}"}}],"timestamp":101},
          {"id":3,"role":"tool","tool_call_id":"c1","tool_name":"delegate_task","content":"{\"goals\": [\"sum {a} and \\\"b\\\"\"], \"status\": \"dispatched\", \"delegation_id\": \"deleg_77\"}","timestamp":102}"""
        val t = Transcript.turns(rows("""[{"id":1,"role":"user","content":"Go","timestamp":100}, $odd, {"id":4,"role":"user","content":"what about deleg_77?","timestamp":110}]"""))
        assertTrue("braces and quotes in a goal", t[0].helperOut); assertEquals(listOf("deleg_77"), t[0].helperIds)
        assertTrue("the owner naming it isn't its result", t[0].helperOut)
        val done = Transcript.turns(rows("""[{"id":1,"role":"user","content":"Go","timestamp":100}, ${odd.replace("dispatched", "completed")}]"""))
        assertFalse("not sent off: done at once", done[0].helperOut)
    }
    @Test fun behindTheLockNothingIsLoaded() {
        h = UiHarness("Homelab" to local); val s = chat(); show(); open(s)
        // The chat's first load began while it was on screen: let it land, or it can reach the fake after the count below
        // and look like a load behind the lock (a slow machine; it flaked so on CI).
        until { has("A helper is counting.") && local.requests.any { it.query["include_compacted"] != null } }; idle() // and its look at summarised messages
        away(); later(s)
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; idle(); val asks = local.requests.size; back(); val end = System.currentTimeMillis() + 3000; while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame(); Thread.sleep(30) }
        assertEquals("nothing while locked", 0, local.requests.drop(asks).count { "/messages" in it.path })
        compose.runOnUiThread { h.graph.lock.unlocked() }; until { hasTag("helperResult") }
    }
    @Test fun countsAreKeptForTheChatsInUseAndForgottenWithThem() {
        h = UiHarness("Homelab" to local); val st = h.graph.store
        fun note(c: Map<String, Int>, seen: Boolean = false) { var done = false; h.scope.launch { st.noteCounts(c, { false }, seen); done = true }; until { done } }
        note((1..500).associate { "agent-0/c$it" to 1 }); note(mapOf("agent-0/c1" to 1, "agent-0/new" to 1)); note(mapOf("agent-0/c1" to 2))
        assertEquals("a chat in use isn't the one that goes", setOf("agent-0/c1"), unread())
        note(mapOf("agent-0/c1" to 2), seen = true); assertEquals("seen: no longer new", emptySet<String>(), unread())
        var done = false; h.scope.launch { st.forgetCounts { it == "agent-0/c1" }; done = true }; until { done }
        note(mapOf("agent-0/c1" to 9)); assertEquals("made again with the same id: first sight", emptySet<String>(), unread())
    }
    @Test fun aProcessResultIsShownWhole() {
        val out = "Building\n--- a/file\n+++ b/file\nok"
        val t = Transcript.turns(rows("""[{"id":1,"role":"user","content":"Build it","timestamp":100}, {"id":3,"role":"user","display_kind":"process_complete","content":${JsonPrimitive(out)},"timestamp":150}]"""))
        assertEquals(out, t[1].result)
        assertEquals("without task lines only the batch line goes", "All done.", Transcript.helperResult("[ASYNC DELEGATION BATCH COMPLETE — deleg_1]\nAll done.\nFull live transcript (complete tool/assistant trace): /root/.hermes/d.jsonl"))
    }
    @Test fun findLooksAtResultsAndTheirReplies() {
        val t = Transcript.turns(rows("""[${result(1, 100)}, {"id":2,"role":"assistant","content":"So 42.","timestamp":101}]"""))
        assertEquals(1, app.talaria.ui.chat.findSpots(emptyList(), t, "42 files").size); assertEquals(1, app.talaria.ui.chat.findSpots(emptyList(), t, "So 42").size)
        assertEquals(2, app.talaria.ui.chat.countMessages(emptyList(), t))
    }
    @Test fun aCountNeverGoesBack() {
        h = UiHarness("Homelab" to local); val st = h.graph.store
        fun note(c: Map<String, Int>, seen: Boolean = false) { var done = false; h.scope.launch { st.noteCounts(c, { false }, seen); done = true }; until { done } }
        note(mapOf("agent-0/a" to 7), seen = true); note(mapOf("agent-0/a" to 5)); note(mapOf("agent-0/a" to 7))
        assertEquals("a list read before it was seen came in late: still seen", emptySet<String>(), unread())
        note(mapOf("agent-0/a" to 4), seen = true); note(mapOf("agent-0/a" to 5)); assertEquals("fewer since it was seen (compacted): one more is news", setOf("agent-0/a"), unread())
    }
    @Test fun aProcessResultIsOneToo() {
        val t = Transcript.turns(rows("""[{"id":1,"role":"user","content":"Build it","timestamp":100}, {"id":2,"role":"assistant","content":"Started.","timestamp":101}, {"id":3,"role":"user","display_kind":"process_complete","content":"Process finished with exit code 0","timestamp":150}]"""))
        assertEquals(2, t.size); assertTrue(t[1].machine); assertNull(t[1].userText); assertEquals("Process finished with exit code 0", t[1].result)
    }
    @Test fun aHelperOutIsSaidUntilItsResultIsThere() {
        val before = Transcript.turns(rows("""[{"id":1,"role":"user","content":"Count the files","timestamp":100}, $dispatched]"""))
        assertTrue(before.single().helperOut)
        val other = Transcript.turns(rows("""[{"id":1,"role":"user","content":"Count the files","timestamp":100}, $dispatched, ${result(5, 120).replace("deleg_5438d630", "deleg_ffff")}]"""))
        assertTrue("another helper's result isn't this one's", other[0].helperOut)
    }
    /** A task's own part ends at the result: a reply of the task is never looked for behind it, nor kept under it. */
    @Test fun aResultIsNoReplyOfTheTaskBeforeIt() {
        val r = rows("""[{"id":1,"role":"user","display_kind":"internal_notification","content":"Count the files","timestamp":100}, $dispatched, ${result(5, 120)}, {"id":6,"role":"assistant","content":"42 it is.","timestamp":121}]""")
        val s = RunUi("l", "agent-0", "s1", userText = "Count the files", answer = "A helper is counting.", phase = RunPhase.Done, outcome = RunPhase.Done, startedAtMs = 100_000)
        assertNull("its reply is there", AnswerCheck.unsaved(r, s, emptySet()))
        // A task that failed with words only found after the result: they aren't in its own part, so the phone keeps them.
        val cut = s.copy(answer = "42 it is.", phase = RunPhase.Failed, outcome = RunPhase.Failed)
        assertEquals("not taken from after the result", "42 it is.", AnswerCheck.unsaved(r, cut, emptySet())?.second)
    }

    // ---- on coming back ----
    private fun show() { compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("newChat") }; idle() }
    private fun open(s: FakeHermes.Session) { until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; idle() }
    private fun away() { compose.runOnUiThread { h.graph.foreground.value = false }; idle() }
    private fun back() { compose.runOnUiThread { h.graph.foreground.value = true }; idle() }
    private fun later(s: FakeHermes.Session) = with(local) { s.addMessage(msg("user", RESULT, buildJsonObject { put("display_kind", "async_delegation_complete") })) }
    private fun chat(): FakeHermes.Session = with(local) { newSession("Files").also { s -> s.addMessage(msg("user", "Count the files")); s.addMessage(msg("assistant", "A helper is counting.")) } }

    @Test fun backInTheChatItsResultShows() {
        h = UiHarness("Homelab" to local); val s = chat(); show(); open(s); assertFalse(hasTag("helperResult"))
        until { local.requests.count { "/messages" in it.path } == 2 } // opening it asks twice (its messages, and whether it has older ones that were summed up): on a slow machine that isn't over yet, and would count below
        away(); later(s); val asks = local.requests.size; back(); until { hasTag("helperResult") }
        assertTrue(has("Report from a helper")); assertFalse(has("/.hermes/")); assertTrue("one look, not a loop", local.requests.drop(asks).count { "/messages" in it.path } <= 2)
        idle(); compose.mainClock.advanceTimeBy(120_000); idle(); assertTrue("nothing on a timer", local.requests.drop(asks).count { "/messages" in it.path } <= 2)
    }
    @Test fun aChatThatGotAResultIsUnreadOnTheList() {
        h = UiHarness("Homelab" to local); val s = chat(); val other = with(local) { newSession("Other").also { it.addMessage(msg("user", "x")) } }; show(); until { hasTag("row-${s.id}") }; idle()
        assertTrue("first sight: nothing new", unread().isEmpty())
        away(); later(s); back(); until { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Unread"), useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        assertTrue(compose.onAllNodes(hasTestTag("row-${other.id}"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        open(s); until { hasTag("helperResult") }
    }
    @Test fun whatTheOwnerSeesIsNotNew() {
        h = UiHarness("Homelab" to local); val s = chat(); show(); open(s); away(); later(s); back(); until { hasTag("helperResult") }
        later(s) // and another while it's on screen: what the owner has in front of them isn't new either
        val j = h.graph.unread.counted("agent-0", listOf(app.talaria.api.SessionDto(s.id, message_count = s.messages.size))); until { j.isCompleted }
        assertFalse(chatKey("agent-0", s.id) in unread())
    }
}
