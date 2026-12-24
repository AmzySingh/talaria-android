package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import app.talaria.chat.CommandLines
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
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

/** #53: deny and say why, readable commands, "needs you". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ApprovalsTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800))
    @After fun tearDown() { local.close() }
    private fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun texts() = compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = try { compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("SCREEN " + texts() + " STEERS " + local.steers + " REQ " + local.requests.takeLast(12).map { it.method + " " + it.path }, e) }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onNodeWithContentDescriptionSafe(d: String) { onAllNodes(androidx.compose.ui.test.hasContentDescription(d))[0].performClick(); idle() }
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle() }

    private var keyboardShown = 0; private lateinit var inFocus: androidx.compose.ui.focus.FocusManager
    private val keyboard = object : androidx.compose.ui.platform.SoftwareKeyboardController { override fun show() { keyboardShown++ }; override fun hide() {} }
    /** The app with a keyboard that is counted. */
    private fun content() = compose.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalSoftwareKeyboardController provides keyboard) {
        inFocus = androidx.compose.ui.platform.LocalFocusManager.current; TalariaTheme { TalariaRoot(h.graph) } } }
    private fun leaveTheBox() { compose.runOnIdle { inFocus.clearFocus(force = true) }; idle(); assertFalse("the cursor has left the box", focused()) }
    private fun show() { h = UiHarness("Homelab" to local, timing = timing); content(); until { hasTag("newChat") }; idle() }
    private fun open(title: String) { until { has(title) }; compose.onNodeWithText(title).performClick(); until { hasTag("composer") }; idle() }
    private fun start(s: FakeHermes.Session): FakeHermes.Run {
        open(s.title!!); compose.onNodeWithTag("composer").performTextInput("Restart nginx"); compose.onNodeWithTag("send").performClick()
        until { local.runs.values.any { it.sessionId == s.id } }; return local.runs.values.last { it.sessionId == s.id }
    }

    // ---- deny and say why (#192: Deny, then "Write it myself") ----

    private fun denied(run: FakeHermes.Run) { run.approval("a1", "sudo systemctl restart nginx", "Restart it."); until { hasTag("approvalCard") }; idle(); tap("choice-deny"); until { hasTag("denyFollowUps") } }
    private fun focused() = compose.onNodeWithTag("composer").fetchSemanticsNode().config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Focused) { null } == true

    /** Deny, then the owner's words go from the message box as an addition (saved as typed, sent once) to the task that works again. */
    @Test fun writeItMyselfPutsTheCursorInTheBoxAndItAddsTheWords() {
        val s = local.newSession("Web server"); show(); denied(start(s))
        val before = local.requests.count { it.method == "POST" }
        leaveTheBox(); val shown = keyboardShown
        tap("denyFollowUpWrite"); until { focused() }; until { keyboardShown > shown }; assertFalse("used, then gone", hasTag("denyFollowUps"))
        assertEquals("nothing sent", before, local.requests.count { it.method == "POST" })
        compose.onNodeWithTag("composer").performTextInput("Don't restart it, just show me the logs"); compose.onNodeWithTag("send").performClick()
        until { local.steers.isNotEmpty() }; Thread.sleep(300); idle()
        assertEquals(listOf("Don't restart it, just show me the logs"), local.steers.toList()); assertEquals("no new task", 1, local.runs.size)
    }
    /** With Find open there is no box to type in: Find closes and the box comes back with the cursor in it. */
    @Test fun writeItMyselfWithFindOpen() {
        val s = local.newSession("Web server"); show(); val run = start(s)
        run.approval("a1", "sudo systemctl restart nginx", "Restart it."); until { hasTag("approvalCard") }
        compose.onNodeWithContentDescriptionSafe("Chat options"); compose.onNodeWithText("Find in chat").performSemanticsAction(SemanticsActions.OnClick); idle(); assertFalse(hasTag("composer"))
        tap("choice-deny"); until { hasTag("denyFollowUps") }; tap("denyFollowUpWrite"); until { hasTag("composer") && focused() }
    }
    /** A question still waits: the box is for its answer, so nothing about the Deny is offered until it is answered. */
    @Test fun withAQuestionWaitingNothingIsOffered() {
        val s = local.newSession("Web server"); show(); val run = start(s)
        run.clarify("q1", "Which host?", listOf("web-1", "web-2")); run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle()
        tap("choice-deny"); until { local.answers.any { it.second == "a1" } }; idle(); Thread.sleep(300); idle()
        assertFalse("not told to type now", hasTag("denyFollowUps")); until { hasTag("questionCard") }
    }

    // ---- readable commands ----

    @Test fun aLongCommandIsShownLineByLine() {
        assertEquals(listOf("cd /srv/app &&", "sudo systemctl stop nginx &&", "rm -rf /tmp/build |", "tee log.txt"), CommandLines.split("cd /srv/app && sudo systemctl stop nginx && rm -rf /tmp/build | tee log.txt"))
        assertEquals(listOf("make;", "make install ||", "echo failed"), CommandLines.split("make; make install || echo failed"))
        assertNull("quoted: as it is", CommandLines.split("echo 'a && b' && ls")?.takeIf { it.size != 2 })
        assertEquals(listOf("echo 'a && b' &&", "ls"), CommandLines.split("echo 'a && b' && ls"))
        assertNull("a here-doc: as it is", CommandLines.split("cat <<EOF > x && ls"))
        assertNull("a quote left open: as it is", CommandLines.split("ls && echo \"a && b"))
        assertNull("nothing to split", CommandLines.split("ls -la /srv"))
        assertNull("a subshell: as it is", CommandLines.split("echo $(date; uptime) && ls"))
        assertNull("a comment: as it is", CommandLines.split("echo safe # note && rm -rf /tmp/x"))
        assertNull("an expansion: as it is", CommandLines.split("echo \${VALUE:-a|b} && ls"))
        assertNull("|&: as it is", CommandLines.split("make |& tee log"))
        for (c in listOf("echo boom >| /etc/passwd && ls", "diff <(ls /a | sort) <(ls /b | sort)", "[[ -f a && -f b ]] && rm /c", "(( a && b )) && rm /c", "echo \$'a\\'b && c' && ls", "(cd /x; make) && ls"))
            assertNull("as it is: $c", CommandLines.split(c))
        val line = "sudo rm -rf /x > /dev/null && reboot; systemctl stop nginx"
        assertEquals("the risky words", listOf("sudo", "rm", "-rf", ">", "reboot", "systemctl stop"), CommandLines.risky(line).map { line.substring(it) })
        assertTrue("words inside others aren't", CommandLines.risky("format --dry-run firmware").isEmpty())
    }
    @Test fun theCardShowsItSplitAndCopiesItWhole() {
        val s = local.newSession("Web server"); show(); val run = start(s)
        val cmd = "cd /srv/app && sudo systemctl stop nginx && rm -rf /tmp/build"
        run.approval("a1", cmd, "Stop and clean."); until { hasTag("approvalCard") }
        assertTrue(has("sudo systemctl stop nginx &&")); assertFalse("not one long line", has(cmd))
        tap("copyCommand"); val clip = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.ClipboardManager::class.java)
        assertEquals(cmd, clip.primaryClip!!.getItemAt(0).text.toString())
    }

    // ---- needs you ----

    @Test fun theQuestionWaitingLongestComesFirst() {
        fun waiting(id: String, started: Long, asked: Long) = app.talaria.run.RunUi(localId = id, agentId = "agent-0", sessionId = id, userText = "x", startedAtMs = started, phase = app.talaria.run.RunPhase.WaitingApproval,
            prompts = listOf(app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Approval, "p$id", 1, receivedAtMs = asked)))
        val oldTaskNewQuestion = waiting("a", started = 1_000, asked = 9_000); val newTaskOldQuestion = waiting("b", started = 5_000, asked = 6_000)
        assertEquals("b", app.talaria.ui.common.needsYou(listOf(oldTaskNewQuestion, newTaskOldQuestion), null)!!.localId)
        assertNull("not the chat on screen", app.talaria.ui.common.needsYou(listOf(newTaskOldQuestion), app.talaria.data.chatKey("agent-0", "b")))
    }
    @Test fun aQuestionBeingStoppedOrOutOfSightDoesntCall() {
        fun waiting(stopping: Boolean = false, conn: app.talaria.run.Conn = app.talaria.run.Conn.Live) = app.talaria.run.RunUi(localId = "a", agentId = "agent-0", sessionId = "a", userText = "x", startedAtMs = 1,
            phase = app.talaria.run.RunPhase.WaitingApproval, stopping = stopping, conn = conn, prompts = listOf(app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Approval, "p", 1, receivedAtMs = 2)))
        assertTrue(app.talaria.ui.common.needsYou(listOf(waiting()), null) != null)
        assertNull("being stopped", app.talaria.ui.common.needsYou(listOf(waiting(stopping = true)), null))
        assertNull("reconnecting: it may be answered already", app.talaria.ui.common.needsYou(listOf(waiting(conn = app.talaria.run.Conn.Reconnecting)), null))
    }
    @Test fun anotherChatThatNeedsYouIsNamedAndOneTapAway() {
        val a = local.newSession("Web server"); local.newSession("Disk space"); show(); val run = start(a)
        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Back to chats"))[0].performClick(); until { hasTag("newChat") }; idle()
        run.approval("a1", "sudo reboot", "Reboot."); until { has("Needs your approval") }; idle(); assertFalse("its row says it (#193)", hasTag("needsYouList"))
        open("Disk space"); until { hasTag("needsYou") }; assertTrue(has("1 needs you"))
        // 1.10.0: the bar opens the sheet of all tasks, where the chat is named; one more tap opens it.
        tap("needsYou"); until { hasTag("tasksTitle") }; assertTrue(has("Web server"))
        tap("task-${h.graph.runs.states.value.single().localId}"); until { hasTag("approvalCard") }
        assertFalse("not about the chat on screen", hasTag("needsYou"))
    }
}
