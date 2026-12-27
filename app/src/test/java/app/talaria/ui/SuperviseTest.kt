package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import app.talaria.api.Prompt
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.run.quiet
import app.talaria.ui.common.tasksWords
import app.talaria.ui.common.trackedTasks
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.10.0 (#107): all the tasks in one place, and back to the chat that was being read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class SuperviseTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var nav: Navigator
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun texts() = compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }
    override fun until(ms: Long, cond: () -> Boolean) = try { super.until(ms, cond) } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("SCREEN " + texts(), e) }
    private fun settle() { compose.quiet(400) }
    /** In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
    private fun press(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); settle() }

    private fun show() {
        h = UiHarness("Local" to local); nav = Navigator(Screen.List)
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            TalariaTheme { TalariaRoot(h.graph, nav = nav) }
        }
        until { hasTag("newChat") }
    }

    /** A task in [s], followed by the app, started as a send would start it. */
    private fun task(s: FakeHermes.Session, text: String): FakeHermes.Run {
        val before = local.runs.size
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, text, ModelChoice(null, null, null))) }
        until { local.runs.size > before && h.graph.runs.states.value.count { it.runId != null } > before }
        return local.latestRun()
    }

    /** The tasks a list row would be about: the localId of the task in [s]. */
    private fun idOf(s: FakeHermes.Session) = h.graph.runs.states.value.single { it.sessionId == s.id }.localId

    // ---- 7. all tasks in one place ----

    @Test fun waitingComesFirstAndTheOrderHolds() {
        fun t(id: String, started: Long, asked: Long? = null) = RunUi(id, "a", id, runId = "r$id", userText = "x", startedAtMs = started,
            phase = if (asked != null) RunPhase.WaitingApproval else RunPhase.Running,
            prompts = listOfNotNull(asked?.let { Prompt(Prompt.Kind.Approval, "p$id", 1, receivedAtMs = it) }))
        val list = listOf(t("new", 30), t("old", 10), t("asksLate", 20, asked = 90), t("asksEarly", 25, asked = 40), t("done", 5).copy(outcome = RunPhase.Done), t("failed", 6).copy(sendFailed = true))
        assertEquals(listOf("asksEarly", "asksLate", "old", "new"), trackedTasks(list).map { it.localId })
        assertEquals("the same order whatever order they come in", trackedTasks(list).map { it.localId }, trackedTasks(list.reversed()).map { it.localId })
        // Working on (a new step) moves nothing.
        assertEquals(trackedTasks(list).map { it.localId }, trackedTasks(list.map { if (it.localId == "old") it.copy(statusTool = "terminal") else it }).map { it.localId })
        assertEquals("2 need you · 2 working", tasksWords(trackedTasks(list)))
        assertEquals("1 working", tasksWords(listOf(t("a", 1)))); assertEquals("1 needs you", tasksWords(listOf(t("a", 1, asked = 2))))
    }

    @Test fun theBarCountsThemAndTheSheetListsThemAll() {
        val web = local.newSession("Web server"); val disks = local.newSession("Disk space")
        show()
        val working = task(disks, "check the disks"); working.toolStart("c1", "terminal", "df -h")
        val asking = task(web, "restart nginx"); asking.approval("a1", "sudo systemctl restart nginx", "Restart it.")
        // Their rows say it; searched away, the bar does (#193).
        until { has("Needs your approval") }; settle(); assertFalse(hasTag("needsYouList"))
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("zzz")
        until { has("1 needs you · 1 working") }
        compose.onNodeWithTag("needsYouList").assertHeightIsAtLeast(48.dp); assertTrue("it stands out (VIS-3)", offersToShow()) // with an icon and an outline
        compose.onNodeWithTag("needsYouList").performClick()
        until { hasTag("tasksTitle") }
        val waitingRow = "task-${idOf(web)}"; val workingRow = "task-${idOf(disks)}"
        assertTrue(hasTag(waitingRow) && hasTag(workingRow))
        val top = { tag: String -> compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top }
        assertTrue("waiting first", top(waitingRow) < top(workingRow))
        assertTrue(has("Needs your approval")); assertTrue("how long is left to answer (HOME-5)", has("up to 5 min")); assertTrue(has("Running df -h")); assertTrue(has("Local · "))
        press(waitingRow)
        until { hasTag("approvalCard") }
        assertFalse("the sheet closed", hasTag("tasksTitle"))
    }

    private fun offersToShow() = compose.onAllNodes(hasText("Show")).fetchSemanticsNodes().isNotEmpty()

    /** Nothing else is followed: no bar. One other task working: the bar says so, without gold. */
    @Test fun theBarIsOnlyThereForOtherChats() {
        val web = local.newSession("Web server"); local.newSession("Disk space")
        show()
        assertFalse(hasTag("needsYouList"))
        val run = task(web, "restart nginx"); until { has("Working") }; settle(); assertFalse("its row says it (#193)", hasTag("needsYouList"))
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("Disk"); until { hasTag("needsYouList") }; assertTrue(has("1 working")); assertFalse("quiet (VIS-3)", offersToShow())
        compose.onNodeWithTag("closeSearch").performClick(); until { has("Web server") }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; settle()
        assertFalse("not for the chat on screen", hasTag("needsYou"))
        run.finish(output = "Done."); until { has("Done.") }
    }

    @Test fun theNoticeForSeveralTasksOpensTheSheetOnceUnlocked() {
        val web = local.newSession("Web server")
        show(); task(web, "restart nginx")
        compose.runOnIdle { h.graph.locked.value = true }
        h.graph.tasksRequest.value = Any(); settle()
        assertFalse("not behind the lock", hasTag("tasksTitle"))
        compose.runOnIdle { h.graph.locked.value = false }
        until { hasTag("tasksTitle") }
        assertEquals("taken once", null, h.graph.tasksRequest.value)
    }

    // ---- 8. back to the chat that was being read ----

    /** "Notes", read from its start, with a task in "Web server" that asks for approval meanwhile. */
    private fun readingNotes(): FakeHermes.Session {
        val notes = local.newSession("Notes").also { s -> with(local) { (1..12).forEach { i -> s.addMessage(msg("user", "question $i.")); s.addMessage(msg("assistant", "reply $i.\n\n" + "A line of the reply.\n\n".repeat(6))) } } }
        notes.lastActive += 3600 // stays the latest, also once the list has heard of the other one's task
        val web = local.newSession("Web server")
        show()
        until { has("Notes") }; compose.onNodeWithText("Notes").performClick(); until { has("reply 12.") }; settle()
        repeat(20) { if (!has("question 1.")) { compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; settle() } }
        assertTrue("scrolled to the start", has("question 1."))
        task(web, "restart nginx").approval("a1", "sudo systemctl restart nginx", "Restart it.")
        until { hasTag("needsYou") }
        return notes
    }

    private fun jumpToTheOneThatWaits() {
        compose.onNodeWithTag("needsYou").performClick(); until { hasTag("tasksTitle") }
        press("task-${h.graph.runs.states.value.single().localId}")
        until { hasTag("approvalCard") }
    }

    @Test fun returnToGoesBackToTheSameSpot() {
        val notes = readingNotes(); jumpToTheOneThatWaits()
        until { hasTag("returnTo") }; assertTrue(has("Return to “Notes”"))
        compose.onNodeWithTag("returnTo").performClick(); settle()
        until { has("question 1.") }
        assertFalse("at the same spot, not the end", has("reply 12.")); assertFalse(hasTag("returnTo"))
        assertEquals("Notes is open again", notes.id, (nav.current as Screen.Chat).session?.id)
    }

    @Test fun backGoesBackToTheSameSpotToo() {
        val notes = readingNotes(); jumpToTheOneThatWaits()
        compose.runOnUiThread { backs.onBackPressed() }; settle()
        until { has("question 1.") }; assertFalse(has("reply 12."))
        assertEquals("Notes is open again", notes.id, (nav.current as Screen.Chat).session?.id)
        compose.runOnUiThread { backs.onBackPressed() }; settle()
        until { hasTag("newChat") } // and then to the list, as before
    }

    /** Only the one chat is kept: from the chat jumped to, a second jump still comes back to it, never to the one in between. */
    @Test fun onlyOneInterruptedChatIsKept() {
        readingNotes(); jumpToTheOneThatWaits()
        val disks = local.newSession("Disk space"); task(disks, "check the disks")
        until { hasTag("needsYou") }
        compose.onNodeWithTag("needsYou").performClick(); until { hasTag("tasksTitle") }
        press("task-${idOf(disks)}"); until { !hasTag("approvalCard") && has("Return to “Notes”") }
        assertEquals("the list, Notes and the chat now open", 3, nav.stack.size)
    }

    /** The control: opened from the list, a chat offers no "Return to". */
    @Test fun openedFromTheListThereIsNothingToReturnTo() {
        val web = local.newSession("Web server")
        show(); task(web, "restart nginx").approval("a1", "sudo reboot", "Reboot.")
        until { has("Needs your approval") }
        compose.runOnUiThread { h.graph.tasksOpen.value = true }; until { hasTag("tasksTitle") }
        press("task-${idOf(web)}"); until { hasTag("approvalCard") }
        assertFalse(hasTag("returnTo")); assertEquals(2, nav.stack.size)
    }

    // ---- review, round 1 ----

    /** /new (or /branch, Ask other, New chat with this) in the chat opened from the sheet: the interrupted chat is still the one to go back to. */
    @Test fun aChatInItsPlaceStillReturns() {
        val notes = readingNotes(); jumpToTheOneThatWaits()
        compose.onNodeWithTag("composer").performTextInput("/new"); compose.onNodeWithTag("send").performClick()
        until { (nav.current as? Screen.Chat)?.session == null && has("Return to “Notes”") }
        assertEquals("the list, Notes and the new chat", 3, nav.stack.size)
        compose.runOnUiThread { backs.onBackPressed() }; settle()
        until { (nav.current as? Screen.Chat)?.session?.id == notes.id }
    }

    /** Side by side: "Notes" open, then "Web server" (its task waiting for approval) from the sheet over it. */
    private fun wideJumped(): Pair<FakeHermes.Session, FakeHermes.Run> {
        val notes = local.newSession("Notes"); val web = local.newSession("Web server")
        show(); until { has("Notes") }
        compose.onNodeWithText("Notes").performClick(); until { hasTag("composer") }
        val run = task(web, "restart nginx").also { it.approval("a1", "sudo systemctl restart nginx", "Restart it.") }
        until { has("Needs your approval") }; compose.runOnUiThread { h.graph.tasksOpen.value = true }; until { hasTag("tasksTitle") }
        press("task-${idOf(web)}"); until { hasTag("approvalCard") && hasTag("returnTo") }
        assertEquals(3, nav.stack.size)
        return notes to run
    }

    private fun fromTheList(s: FakeHermes.Session, item: String) {
        compose.onNodeWithTag("row-${s.id}").performTouchInput { longClick() }; until { has(item) }
        compose.onNodeWithText(item).performClick()
    }

    /**
     * Side by side: the interrupted chat archived from the list goes from under the chat open, and with it "Return to".
     * Review round 3: after that the chat open is one like any other: the next one from the sheet goes over it.
     */
    @Test @Config(qualifiers = "w1000dp-h800dp-night-xhdpi") fun archivedFromTheListNothingIsLeftUnder() {
        val (notes, _) = wideJumped()
        fromTheList(notes, "Archive")
        until { nav.stack.size == 2 }; settle()
        assertTrue("the chat open stays", hasTag("approvalCard")); assertFalse(hasTag("returnTo"))
        val disks = local.newSession("Disk space"); task(disks, "check the disks")
        compose.runOnUiThread { h.graph.tasksOpen.value = true }; until { hasTag("tasksTitle") }
        press("task-${idOf(disks)}"); until { has("Return to “Web server”") }
        assertEquals("over it, not in its place", 3, nav.stack.size)
    }

    /** Review round 3: the chat open archived from the list beside it goes back to the chat it was opened over, not to the list. */
    @Test @Config(qualifiers = "w1000dp-h800dp-night-xhdpi") fun theChatOpenArchivedGoesBackToTheOneUnder() {
        val (notes, run) = wideJumped(); val reading = nav.stack[1]
        run.finish(output = "Restarted."); until { !hasTag("approvalCard") && has("Restarted.") }; settle()
        fromTheList(local.sessions.values.first { it.title == "Web server" }, "Archive")
        until { nav.stack.size == 2 }
        assertTrue("the very screen, so the same spot", nav.current === reading); assertEquals(notes.id, (nav.current as Screen.Chat).session?.id)
    }

    /** Review round 3: marked unread, the chat under the one open stays the way back: nothing was archived or deleted. */
    @Test @Config(qualifiers = "w1000dp-h800dp-night-xhdpi") fun markedUnreadTheWayBackStays() {
        val (notes, _) = wideJumped()
        fromTheList(notes, "Mark as unread"); settle()
        assertEquals(3, nav.stack.size); assertTrue(hasTag("returnTo") && hasTag("approvalCard"))
    }

    /** Review round 3: from the new chat in the jumped one's place, the interrupted chat itself is opened: back to it, one screen and one model. */
    @Test fun theInterruptedChatOpenedInItsPlaceIsGoneBackTo() {
        val notes = readingNotes(); val reading = nav.current
        jumpToTheOneThatWaits()
        compose.onNodeWithTag("composer").performTextInput("/new"); compose.onNodeWithTag("send").performClick()
        until { (nav.current as? Screen.Chat)?.session == null && hasTag("recent-${notes.id}") }
        compose.onNodeWithTag("recent-${notes.id}").performClick() // the latest chat, offered in the new one
        until { nav.stack.size == 2 }
        assertTrue("the very screen it was read in", nav.current === reading); assertEquals(notes.id, (nav.current as Screen.Chat).session?.id)
    }

    /** The sheet from the notice while Settings is open: the chat opens from the list, and is never twice on the stack. */
    @Test fun fromSettingsTheChatOpensFromTheList() {
        val web = local.newSession("Web server")
        show(); until { has("Web server") }
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        task(web, "restart nginx").approval("a1", "sudo reboot", "Reboot.")
        compose.runOnUiThread { nav.push(Screen.Agents); nav.push(Screen.Settings) }; settle()
        compose.runOnUiThread { h.graph.tasksRequest.value = Any() }; until { hasTag("tasksTitle") }
        press("task-${idOf(web)}"); until { hasTag("approvalCard") }
        assertEquals(listOf(Screen.List::class, Screen.Chat::class), nav.stack.map { it::class })
    }

    /** What the list, the bars and the sheet see holds still as a task polls and writes, and still says it is writing. */
    @Test fun theQuietViewHoldsStillButSaysItIsWriting() {
        val a = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running, startedAtMs = 1)
        assertEquals("a moved progress_at", a.copy(progressAt = 1.0).quiet(), a.copy(progressAt = 2.0).quiet())
        assertTrue(a.copy(progressAt = 1.0).quiet().statusProgress)
        assertEquals("more words", a.copy(answer = "Hel").quiet(), a.copy(answer = "Hello, wor").quiet())
        assertEquals("Writing the answer…", app.talaria.ui.chat.liveLineText(a.copy(answer = "Hello").quiet()))
    }
}
