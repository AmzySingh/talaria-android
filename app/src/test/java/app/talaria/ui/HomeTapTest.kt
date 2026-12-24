package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.home.HomeFace
import app.talaria.run.ModelChoice
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.12.3 (OUT-4): the widget and the tasks tile open what they announce, whatever screen was last open. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class HomeTapTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var nav: Navigator
    private lateinit var store: HeldStore
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    /** Long enough for what must not happen: the main thread goes on meanwhile (what is unread is read on another one). */
    private fun settle() { val end = System.currentTimeMillis() + 1_500; until { System.currentTimeMillis() > end }; compose.waitForIdle() }
    private fun show(vararg over: Screen, restartOf: UiHarness? = null, first: () -> Unit = {}) {
        h = UiHarness("Local" to local, "Cloud" to cloud, restartOf = restartOf, wrap = { HeldStore(it).also { s -> store = s } }); nav = Navigator(Screen.List); over.forEach(nav::push); first()
        compose.setContent { backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher; TalariaTheme { TalariaRoot(h.graph, nav = nav) } }; compose.waitForIdle()
    }
    private fun task(s: FakeHermes.Session): FakeHermes.Run {
        val before = local.runs.size
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "restart nginx", ModelChoice(null, null, null))) }
        until { local.runs.size > before && h.graph.runs.states.value.count { it.runId != null } > before }
        return local.latestRun()
    }
    private fun unread(agent: String, s: FakeHermes.Session) = h.write { setUnread(chatKey(agent, s.id), true) }
    private fun tap(face: HomeFace) { compose.runOnUiThread { tapHome(h, face) }; compose.waitForIdle() }
    /** Both agents count their chats alike, so by the agent too. */
    private fun inChat(s: FakeHermes.Session) = (nav.current as? Screen.Chat)?.let { it.session?.id == s.id && it.agentId == if (cloud.sessions[s.id] === s) "agent-1" else "agent-0" } == true
    private val asks = HomeFace(private = false, needYou = 1); private val reads = HomeFace(private = false, toRead = 1)

    @Test fun oneThingIsThatChatFromAnyScreen() {
        val web = local.newSession("Web server"); show(Screen.Settings); task(web).approval("a1", "sudo systemctl restart nginx", "Restart it.")
        tap(asks); until { inChat(web) }; assertFalse("not a list of one", hasTag("tasksTitle")); assertEquals("Back goes to the list", 2, nav.stack.size)
    }
    @Test fun oneToReadIsThatChat() {
        val disks = cloud.newSession("Disk space"); show(Screen.Settings, Screen.Colours); unread("agent-1", disks)
        tap(reads); until { inChat(disks) }; assertEquals("agent-1", (nav.current as Screen.Chat).agentId)
    }
    @Test fun severalWithOneThatWorksAreTheSheetWithWhatIsToReadLast() {
        val web = local.newSession("Web server"); val disks = cloud.newSession("Disk space"); show(); until { has("Disk space") }; compose.runOnUiThread { nav.push(Screen.Settings) }; settle(); unread("agent-1", disks); task(web)
        tap(HomeFace(private = false, working = 1, toRead = 1)); until { hasTag("tasksTitle") && hasTag("readyToRead") && has("Disk space") }
        val row = "ready-${disks.id}"; val task = "task-${h.graph.runs.states.value.single().localId}"
        fun top(t: String) = compose.onNodeWithTag(t, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertTrue(top(task) < top("readyToRead") && top("readyToRead") < top(row))
        compose.onNodeWithTag(row, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); until { inChat(disks) }; settle(); assertFalse(hasTag("tasksTitle"))
    }
    @Test fun severalOnlyToReadAreTheListOfAllAgents() {
        val web = local.newSession("Web server"); val disks = cloud.newSession("Disk space"); show(); until { hasTag("filter-Local") && has("Web server") }
        compose.onNodeWithTag("filter-Local").performClick(); settle(); compose.runOnUiThread { nav.push(Screen.Jobs(null)) }; settle(); unread("agent-0", web); unread("agent-1", disks)
        tap(HomeFace(private = false, toRead = 2)); until { nav.current == Screen.List && hasTag("newChat") && has("Disk space") && has("Web server") }
        assertFalse(hasTag("tasksTitle")); assertEquals(1, nav.stack.size)
    }
    /** What it said has gone since: the list, never a screen that has nothing to do with it, nor an empty sheet. */
    @Test fun whatHasGoneSinceIsNoDeadEnd() {
        local.newSession("Web server"); show(Screen.Settings); tap(asks); until { nav.current == Screen.List && hasTag("newChat") }; settle(); assertFalse(hasTag("tasksTitle"))
    }
    /** "Nothing new" only opens the app, as it was left; but what is new by then is opened. */
    @Test fun nothingNewLeavesTheAppAsItWas() {
        val web = local.newSession("Web server"); show(Screen.Settings); tap(HomeFace(private = false)); settle(); assertEquals(Screen.Settings, nav.current)
        unread("agent-0", web); tap(HomeFace(private = false)); until { inChat(web) }
    }
    /** Locked, it says nothing and says so to nobody: after the unlock it goes to the same. */
    @Test fun lockedItIsUnlockedFirst() {
        val web = local.newSession("Web server"); show(Screen.Settings); task(web).approval("a1", "sudo systemctl restart nginx", "Restart it.")
        compose.runOnIdle { h.graph.locked.value = true }; tap(HomeFace.GENERIC); settle(); assertEquals("nothing behind the lock", Screen.Settings, nav.current); assertFalse(h.graph.tasksOpen.value)
        compose.runOnIdle { h.graph.locked.value = false }; until { inChat(web) }
    }
    /** Nor does the screen under the lock change: neither the list nor the sheet comes before the unlock. */
    @Test fun lockedTheListAndTheSheetWaitToo() {
        val web = local.newSession("Web server"); val disks = cloud.newSession("Disk space"); show(Screen.Settings); unread("agent-0", web); unread("agent-1", disks)
        compose.runOnIdle { h.graph.locked.value = true }; tap(HomeFace.GENERIC); settle(); assertEquals("the list waits", Screen.Settings, nav.current)
        compose.runOnIdle { h.graph.locked.value = false }; until { nav.current == Screen.List && hasTag("newChat") }
        task(web); compose.runOnIdle { h.graph.locked.value = true }; tap(HomeFace.GENERIC); settle(); assertFalse("the sheet waits", h.graph.tasksOpen.value)
        compose.runOnIdle { h.graph.locked.value = false }; until { hasTag("tasksTitle") && hasTag("readyToRead") }
    }
    /** The app starts for this tap: the tasks of before are listed first. */
    @Test fun aTapThatStartsTheAppFindsTheTaskOfBefore() {
        val web = local.newSession("Web server"); val first = UiHarness("Local" to local, "Cloud" to cloud)
        fun soon(what: String, cond: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError("not in time: $what"); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(10) } }
        soon("the agents") { first.graph.agents.value.size == 2 }
        first.graph.runs.begin(first.graph.runs.prepare(first.graph.agents.value[0], web.id, "restart nginx", ModelChoice(null, null, null)))
        soon("it is kept") { kotlinx.coroutines.runBlocking { first.graph.store.activeRuns() }.any { it.runId != null } }
        show(Screen.Settings, restartOf = first) { tapHome(h, HomeFace(private = false, working = 1)) }; until { inChat(web) }
    }
    /** A job being written is still there, as after a tap on a notice. */
    @Test fun aJobBeingWrittenIsKept() {
        val web = local.newSession("Web server"); show(Screen.Jobs("agent-0")); until { hasTag("newJob") }; compose.onNodeWithTag("newJob").performClick(); until { hasTag("jobName") }
        compose.onNodeWithTag("jobName").performScrollTo().performTextReplacement("Disk check"); unread("agent-0", web)
        tap(reads); until { inChat(web) }; compose.runOnUiThread { nav.push(Screen.Jobs("agent-0")) }; until { hasTag("jobName") }; assertTrue(has("Disk check"))
    }

    /** The chat it announces is in front already: it stays as it is, with what is open in it. */
    @Test fun theChatInFrontIsLeftAsItIs() {
        val web = local.newSession("Web server"); show(); until { has("Web server") }; val chat = Screen.Chat("agent-0", app.talaria.api.SessionDto(web.id)); compose.runOnUiThread { nav.push(chat) }; until { hasTag("composer") }
        task(web).approval("a1", "sudo systemctl restart nginx", "Restart it."); until { hasTag("approvalCard") }
        tap(asks); until { h.graph.homeRequest.value == null }; settle(); assertTrue("the very same screen", nav.current === chat); assertEquals(2, nav.stack.size)
        compose.runOnIdle { h.graph.tasksOpen.value = true }; until { hasTag("tasksTitle") }; tap(asks); until { !hasTag("tasksTitle") }; assertTrue("it isn't left under the sheet", nav.current === chat)
    }

    private fun typed(field: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(field)))
    private fun value(field: String) = typed(field).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun form(edit: String? = null) { show(Screen.Agents, Screen.AgentEdit(edit)); until { hasTag("saveAgent") } }
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; compose.waitForIdle() }
    /** The form is under the screen in front, and the next Back is it. */
    private fun under(form: Screen) = assertEquals("under what the tap opened", listOf(Screen.List, Screen.Agents, form), nav.stack.dropLast(1))
    /** At once, not when it is drawn next: the tap can come before that. */
    private fun known() = assertTrue("the screen has what is typed", (nav.current as Screen.AgentEdit).form?.halfTyped == true)
    private fun backTo(form: Screen) { back(); assertEquals("Back is the form", form, nav.current); until { hasTag("saveAgent") } }
    /** A half-typed agent form isn't lost, its key neither: the chat goes over it, and Back is the form. */
    @Test fun anAgentBeingAddedIsUnderTheChat() {
        val web = local.newSession("Web server"); val disks = cloud.newSession("Disk space"); form(); unread("agent-0", web)
        typed("fieldName").performTextReplacement("Workshop"); typed("fieldUrl").performTextReplacement("https://workshop.example.ts.net"); typed("fieldKey").performTextReplacement("a-key-0123456789"); known()
        tap(reads); until { inChat(web) }; under(Screen.AgentEdit(null))
        // Another tap from that chat: the form is still the way back.
        until { runBlocking { h.graph.store.unread.first() }.isEmpty() }; unread("agent-1", disks); tap(reads); until { inChat(disks) }; under(Screen.AgentEdit(null)); backTo(Screen.AgentEdit(null))
        assertEquals("Workshop", value("fieldName")); assertEquals("https://workshop.example.ts.net", value("fieldUrl")); assertEquals("a-key-0123456789", (nav.current as Screen.AgentEdit).form?.key); assertEquals("and it is in the box, hidden", "•".repeat(16), value("fieldKey"))
        back(); assertEquals(Screen.Agents, nav.current)
    }
    @Test fun anAgentBeingChangedIsUnderTheListToo() {
        val web = local.newSession("Web server"); val disks = cloud.newSession("Disk space"); form("agent-0"); unread("agent-0", web); unread("agent-1", disks)
        typed("fieldName").performTextReplacement("Workshop"); known(); repeat(2) { tap(HomeFace(private = false, toRead = 2)); until { h.graph.homeRequest.value == null && nav.current == Screen.List && hasTag("newChat") }; under(Screen.AgentEdit("agent-0")) }
        backTo(Screen.AgentEdit("agent-0")); assertEquals("Workshop", value("fieldName"))
    }
    /** Side by side too: a chat tapped in the list, the next one in its place, and that one archived from the list beside it. */
    @Test @Config(qualifiers = "w900dp-h600dp-night-xhdpi") fun besideTheListTheFormStaysUnderToo() {
        val web = local.newSession("Web server"); val disks = local.newSession("Disk space"); form("agent-0"); unread("agent-0", web); unread("agent-0", disks)
        typed("fieldName").performTextReplacement("Workshop"); known(); tap(HomeFace(private = false, toRead = 2)); until { nav.current == Screen.List && hasTag("row-${web.id}") && hasTag("row-${disks.id}") }
        for (s in listOf(web, disks)) { compose.onNodeWithTag("row-${s.id}").performClick(); until { inChat(s) }; under(Screen.AgentEdit("agent-0")) }
        compose.onNodeWithTag("row-${disks.id}").performTouchInput { longClick() }; until { has("Archive") }; compose.onNodeWithText("Archive").performClick()
        until { nav.current !is Screen.Chat }; assertEquals("the list, as without a form", Screen.List, nav.current); under(Screen.AgentEdit("agent-0"))
        backTo(Screen.AgentEdit("agent-0")); assertEquals("Workshop", value("fieldName"))
    }
    /** The chat goes over a form whose Save still checks the agent: nothing is saved, and the form says so when it is gone back to. */
    @Test fun aSaveTheTapCutsOffIsSaid() {
        val web = local.newSession("Web server"); val third = FakeHermes().apply { healthDelayMs = 5_000 }
        try {
            form(); unread("agent-0", web); typed("fieldName").performTextReplacement("Workshop"); typed("fieldUrl").performTextReplacement(third.baseUrl); typed("fieldKey").performTextReplacement(third.apiKey); compose.waitForIdle()
            compose.onNodeWithTag("saveAgent").performClick(); until { has("Checking…") }; tap(reads); until { inChat(web) }; under(Screen.AgentEdit(null))
            settle(); assertEquals("not saved", 2, h.graph.agents.value.size); third.healthDelayMs = 0
            back(); until { has("Couldn't save it. Try again.") }; assertEquals(Screen.AgentEdit(null), nav.current); assertEquals("Workshop", value("fieldName"))
            compose.onNodeWithTag("saveAgent").performClick(); until { h.graph.agents.value.size == 3 && nav.current == Screen.Agents }; settle(); assertEquals("added once", 3, h.graph.agents.value.size)
        } finally { third.close() }
    }
    /** That agent's settings opened from the chat over its half-typed form: that very form, not an empty second one. */
    @Test fun theHalfTypedFormIsTheOneThatOpens() {
        val web = local.newSession("Web server"); form("agent-0"); val begun = nav.current; unread("agent-0", web); typed("fieldName").performTextReplacement("Workshop"); known(); tap(reads); until { inChat(web) }
        compose.runOnUiThread { nav.push(Screen.AgentEdit("agent-0")) }; until { hasTag("saveAgent") }; compose.waitForIdle()
        assertTrue("the one begun", nav.current === begun); assertEquals("Workshop", value("fieldName")); assertEquals("only once", 1, nav.stack.count { it is Screen.AgentEdit })
        back(); assertTrue("Back is the chat it was opened from", inChat(web))
    }
    @Test fun aFormNothingWasTypedInJustCloses() {
        val web = local.newSession("Web server"); form("agent-0"); unread("agent-0", web); tap(reads); until { inChat(web) }; assertEquals(2, nav.stack.size)
    }
    /** Saved just as the tap comes: that form isn't gone back to, or one more Save would add the agent twice. */
    @Test fun aFormBeingSavedIsntKept() {
        val web = local.newSession("Web server"); val third = FakeHermes(); val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        try {
            form(); unread("agent-0", web); typed("fieldName").performTextReplacement("Workshop"); typed("fieldUrl").performTextReplacement(third.baseUrl); typed("fieldKey").performTextReplacement(third.apiKey); compose.waitForIdle()
            store.gate = gate; compose.onNodeWithTag("saveAgent").performClick(); until { h.graph.agents.value.size == 3 && store.held > 0 }; tap(reads); until { inChat(web) }
            store.gate = null; gate.complete(Unit); settle(); assertTrue("not under the chat", nav.stack.none { it is Screen.AgentEdit }); assertEquals(3, h.graph.agents.value.size)
        } finally { gate.complete(Unit); third.close() }
    }
    /** The same by the Quick note tile, which opens over the form: Back is an empty form, not one that adds the agent again. */
    @Test fun aFormBeingSavedIsEmptyAfterTheQuickNoteTile() {
        val third = FakeHermes(); val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        try {
            form(); typed("fieldName").performTextReplacement("Workshop"); typed("fieldUrl").performTextReplacement(third.baseUrl); typed("fieldKey").performTextReplacement(third.apiKey); compose.waitForIdle()
            store.gate = gate; compose.onNodeWithTag("saveAgent").performClick(); until { h.graph.agents.value.size == 3 && store.held > 0 }
            compose.runOnUiThread { h.graph.captureRequest.value = Any() }; until { hasTag("captureNote") }
            store.gate = null; gate.complete(Unit); settle(); back(); until { hasTag("saveAgent") }
            assertTrue("nothing left to save again", compose.onAllNodes(hasText("Workshop")).fetchSemanticsNodes().isEmpty()); assertEquals(3, h.graph.agents.value.size)
        } finally { gate.complete(Unit); third.close() }
    }
}
