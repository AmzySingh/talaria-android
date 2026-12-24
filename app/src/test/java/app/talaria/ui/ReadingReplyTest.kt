package app.talaria.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.markdown.LocalFindWords
import app.talaria.markdown.MarkdownView
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.run.send
import app.talaria.ui.chat.UserBubble
import app.talaria.ui.chat.WorkLog
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1.12.2 (#194), reading a reply: where it opens, chapters, a long question, the two-part button, the full-screen table, short code. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ReadingReplyTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val fake = FakeHermes()
    private lateinit var h: UiHarness
    private val fontScale = mutableStateOf(1f)
    private val size = mutableStateOf<DpSize?>(null)
    @After fun close() = fake.close()

    private fun tag(t: String) = compose.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }

    // ---- READ-1: a new long reply opens at its start ----

    private fun long(name: String, parts: Int = 14) = "$name begins here.\n\n" + (1..parts).joinToString("\n\n") { "Part $it of it. " + "More words about the servers. ".repeat(12) } + "\n\n$name ends here."
    private fun FakeHermes.Session.turn(n: String, reply: String, steps: Int = 2) = with(fake) {
        addMessage(msg("user", "Question $n"))
        repeat(steps) { i -> addMessage(toolCallMsg("$n-c$i", "terminal", """{"command": "ls $n$i"}""")); addMessage(toolResultMsg("$n-c$i", "terminal", """{"output": "x", "exit_code": 0}""")) }
        addMessage(msg("assistant", reply))
    }
    private fun chat(reply: String, steps: Int = 2) = fake.newSession("Servers").also { it.turn("one", "Answer one."); it.turn("two", reply, steps) }
    private var store: HeldStore? = null
    /** While set, what is asked of storage from now on is only answered when it opens. */
    @Volatile private var reads: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    private inner class SlowToRead(inner: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>) : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
        override val data = kotlinx.coroutines.flow.flow { reads?.await(); inner.data.collect { emit(it) } }
    }
    private fun app() {
        h = UiHarness("Local" to fake, wrap = { SlowToRead(HeldStore(it).also { s -> store = s }) })
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale.value)) { TalariaTheme { Box(size.value?.let { Modifier.size(it) } ?: Modifier) { TalariaRoot(h.graph) } } }
        }
        until { has("Servers") }; idle()
    }
    private fun unread(s: FakeHermes.Session, byHand: Boolean = false) = h.write { setUnread(chatKey("agent-0", s.id), true, marked = byHand) }
    private fun open() { compose.onNodeWithText("Servers").performClick(); until { tag("conversation") && tag("answer") }; idle() }
    private fun list() = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
    /** How far under the top of the conversation the newest reply's "Worked for" line is, in dp. */
    private fun lineAt(): Float = compose.onAllNodesWithTag("logHeader", useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.positionInRoot.y }.let { (it - list().top) / 2f }
    private fun atItsStart() = tag("logHeader") && lineAt() in -1f..24f
    private fun assertAtItsStart(name: String) {
        runCatching { until(5_000) { atItsStart() } }; idle()
        assertTrue("the worked line is at the top: ${if (tag("logHeader")) lineAt() else null} dp under it", atItsStart())
        compose.onNodeWithText("$name begins here.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("$name ends here.", substring = true).assertIsNotDisplayed()
    }
    private fun assertAtItsEnd(name: String) { idle(); compose.onNodeWithText("$name ends here.", substring = true).assertIsDisplayed(); assertFalse(tag("jumpLatest")) }

    @Test fun anUnreadLongReplyOpensAtItsWorkedLine() {
        val s = chat(long("Two")); app(); unread(s); open()
        assertAtItsStart("Two")
        assertTrue("the way to its end", tag("jumpLatest"))
        var left = setOf(""); h.write { left = unread.first() }; assertFalse("and it is read", chatKey("agent-0", s.id) in left)
    }

    @Test fun fromANoticeToo() {
        val s = chat(long("Two")); app(); unread(s)
        compose.runOnUiThread { h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", s.id) }
        until { tag("conversation") && tag("answer") }
        assertAtItsStart("Two")
    }

    @Test fun aReplyThatFitsOpensAsBefore() {
        val s = chat("Two begins here. Two ends here."); app(); unread(s); open()
        assertAtItsEnd("Two")
    }

    /** Answering it: with the keyboard up the end of a reply that fits is still over the box, where the agent asks its question. */
    private fun fitsOverTheKeyboard(new: Boolean) {
        size.value = DpSize(390.dp, 844.dp)
        val s = chat("Two begins here.\n\n" + (1..5).joinToString("\n\n") { "Part $it. " + "More words about it. ".repeat(6) } + "\n\nShall I go on? Two ends here.", steps = 0)
        app(); if (new) unread(s); open(); assertAtItsEnd("Two")
        size.value = DpSize(390.dp, 530.dp); assertAtItsEnd("Two")
        size.value = DpSize(390.dp, 844.dp); assertAtItsEnd("Two")
    }
    @Test fun anUnreadReplyThatFitsKeepsItsEndOverTheKeyboard() = fitsOverTheKeyboard(true)
    @Test fun aReadReplyThatFitsKeepsItsEndOverTheKeyboard() = fitsOverTheKeyboard(false)

    /** One that fitted and then grows past the screen itself (a picture, a table) does go to its start. */
    @Test fun aReplyThatGrowsPastTheScreenGoesToItsStart() {
        val s = chat(long("Two", parts = 2)); app(); unread(s); open(); assertAtItsEnd("Two")
        fontScale.value = 2f; idle(); assertAtItsStart("Two")
    }

    /** The phone is slow to save that the chat was read, and only then is the reply known to be new: the reader went on by then. */
    @Test fun aReaderWhoMovedBeforeItWasKnownToBeNewIsLeftAlone() {
        val s = chat(long("Two")); app(); unread(s); idle()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); store!!.gate = gate
        open(); until { store!!.held > 0 }
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown(startY = centerY, endY = centerY + 300, durationMillis = 600) }; idle()
        fun y() = compose.onNodeWithText("Two begins here.", substring = true).fetchSemanticsNode().positionInRoot.y
        val before = y(); assertFalse("somewhere else than its start", atItsStart())
        store!!.gate = null; gate.complete(Unit); arrives()
        assertEquals(before, y(), 4f)
    }

    @Test fun oneReadBeforeOrMarkedByHandOpensAsBefore() {
        val s = chat(long("Two")); app(); open()
        assertAtItsEnd("Two")
        back(); unread(s, byHand = true); idle(); open()
        assertAtItsEnd("Two")
    }

    @Test fun aReplyThatArrivesWhileTheHistoryLoads() {
        val s = chat("Two begins here. Two ends here."); app(); open(); back()
        s.turn("three", long("Three")); unread(s); fake.messagesDelayMs = 1_500
        compose.onNodeWithText("Servers").performClick()
        until { shown("Two ends here.") } // what the phone had saved shows first
        until { shown("Three begins here.") || shown("Three ends here.") }
        assertAtItsStart("Three")
        assertTrue(compose.onAllNodes(hasText("Two ends here.", substring = true)).fetchSemanticsNodes().none { it.boundsInRoot.height > 0 && it.boundsInRoot.top > list().top + 20 })
    }

    /** Forty steps are more rows than the first page: its question, and most of its steps, come with older pages. */
    @Test fun aLongTaskWhoseOlderPagesStillLoad() {
        val s = chat(long("Two"), steps = 40); app(); unread(s); open()
        until { fake.requests.count { it.path.endsWith("/messages") } > 1 }
        until { has("40 steps") }
        assertAtItsStart("Two")
    }

    /** What is drawn taller or shorter after it opened (a table, a picture, larger text) doesn't move the line away. */
    @Test fun aHeightThatChangesAfterwardsKeepsTheLineAtTheTop() {
        val s = chat(long("Two")); app(); unread(s); open(); assertAtItsStart("Two")
        for (size in listOf(1.5f, 1.2f)) { fontScale.value = size; idle(); assertAtItsStart("Two") } // taller, then shorter
    }

    @Test fun afterScrollingTheReaderIsLeftAlone() {
        val s = chat(long("Two")); app(); unread(s); open(); assertAtItsStart("Two")
        compose.onNodeWithTag("conversation").performTouchInput { swipeUp(durationMillis = 400) }; idle()
        val at = lineAtOrNull()
        assertTrue("scrolled on: $at", at == null || at < -40f)
        fontScale.value = 1.1f; idle()
        assertFalse("not taken back to the line", atItsStart())
    }

    /** Written on another device while this one is being read: the reader isn't taken to it. */
    @Test fun anotherReplyMeanwhileIsNotGoneTo() {
        val s = chat(long("Two")); app(); unread(s); open(); assertAtItsStart("Two")
        fun y() = compose.onNodeWithText("Two begins here.", substring = true).fetchSemanticsNode().positionInRoot.y
        val before = y()
        arrives() // all of it is in: from now on another reply is another one
        s.turn("three", long("Three")); val asked = asks()
        compose.runOnUiThread { h.graph.returns.value += 1 }
        until { asks() > asked }; arrives()
        compose.onNodeWithText("Two begins here.", substring = true).assertIsDisplayed()
        assertEquals(before, y(), 4f); assertThreeCame()
    }

    @Test fun aMessageSentRightAfterGoesToTheBottom() {
        val s = chat(long("Two")); app(); unread(s); open(); assertAtItsStart("Two")
        compose.onNodeWithTag("composer").performTextInput("And now?"); compose.onNodeWithTag("send").performClick()
        until { fake.runs.isNotEmpty() }; idle()
        compose.onNode(hasText("And now?") and hasTestTag("userBubble"), useUnmergedTree = true).assertIsDisplayed()
        assertFalse(tag("jumpLatest"))
    }

    @Test fun anApprovalWaitingOpensAtTheBottom() {
        val s = chat(long("Two")); app()
        h.graph.runs.send(h.graph.agents.value.single(), s.id, "Clean up", app.talaria.run.ModelChoice(null, null, null))
        until { fake.runs.isNotEmpty() }; fake.latestRun().delta(long("Live")); fake.latestRun().approval("a1", "rm -rf /srv/old", timeoutS = 300)
        until { h.graph.runs.trackers.value.any { it.state.value.prompts.isNotEmpty() } }
        unread(s); open(); until { tag("approvalCard") }; idle()
        compose.onNodeWithTag("approvalCard", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Live begins here.", substring = true).assertIsNotDisplayed()
    }

    /** Android keeps the screen as it is and only gives it another size (the manifest's configChanges). */
    @Test fun turnedOnItsSideAndBackItStaysAtItsStart() {
        size.value = DpSize(300.dp, 700.dp)
        val s = chat(long("Two")); app(); unread(s); open(); assertAtItsStart("Two")
        for (turned in listOf(DpSize(390.dp, 330.dp), DpSize(300.dp, 700.dp))) { size.value = turned; idle(); assertAtItsStart("Two") }
    }

    @Test fun turnedOnItsSideAReaderFurtherOnIsNotTakenBack() {
        size.value = DpSize(300.dp, 700.dp)
        val s = chat(long("Two")); app(); unread(s); open(); assertAtItsStart("Two")
        repeat(2) { compose.onNodeWithTag("conversation").performTouchInput { swipeUp(durationMillis = 400) }; idle() }
        assertFalse(atItsStart())
        for (turned in listOf(DpSize(390.dp, 330.dp), DpSize(300.dp, 700.dp))) { size.value = turned; idle(); assertFalse(atItsStart()); assertTrue("nor to its end", tag("jumpLatest")) }
    }

    /** The app was away with the chat open, its reader at the end: the reply that ended meanwhile starts at the top on return. */
    @Test fun backInTheAppAfterAReplyEndedMeanwhile() {
        val s = chat("Two begins here. Two ends here."); app(); open(); assertAtItsEnd("Two")
        compose.runOnUiThread { h.graph.foreground.value = false }; idle()
        s.turn("three", long("Three")); unread(s)
        compose.runOnUiThread { h.graph.returns.value += 1; h.graph.foreground.value = true }
        until { shown("Three begins here.") || shown("Three ends here.") }
        assertAtItsStart("Three")
    }

    /** The phone is slow to say that there is something new, and a reading of the chat is answered before that: still the new reply's start. */
    @Test fun backInTheAppAlsoWhenThePhoneIsSlowerThanTheAgent() {
        val s = chat("Two begins here. Two ends here."); app(); open(); assertAtItsEnd("Two"); arrives()
        compose.runOnUiThread { h.graph.foreground.value = false }; idle()
        s.turn("three", long("Three")); unread(s); val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); reads = gate
        compose.runOnUiThread { h.graph.returns.value += 1; h.graph.foreground.value = true }
        idle(); h.graph.seen("agent-0", s.id, 9); arrives() // what that reading ends with
        reads = null; gate.complete(Unit)
        until { shown("Three begins here.") || shown("Three ends here.") }
        assertAtItsStart("Three")
    }

    /** A slow agent: what was there stays at its end meanwhile. */
    @Test fun backInTheAppAlsoWhenTheAnswerTakesAWhile() {
        val s = chat("Two begins here. Two ends here."); app(); open(); assertAtItsEnd("Two"); arrives()
        compose.runOnUiThread { h.graph.foreground.value = false }; idle()
        s.turn("three", long("Three")); unread(s); fake.messagesDelayMs = 2_500
        compose.runOnUiThread { h.graph.foreground.value = true }; arrives()
        assertFalse(shown("Three begins here.")); assertAtItsEnd("Two")
        until { shown("Three begins here.") || shown("Three ends here.") }
        assertAtItsStart("Three")
    }

    /** Back in the app, the messages may be asked for just after the landing began: the reply that comes with them is the one meant. In a chat just opened it isn't. */
    @Test fun onlyBackInTheAppTheNextMessagesAreWaitedFor() {
        chat("Two."); app(); lateinit var m: app.talaria.chat.ChatModel
        compose.runOnUiThread { m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", null) }
        compose.runOnUiThread {
            m.land(back = true); m.landedOn = "Two"; m.awaited(); assertNull(m.landedOn)
            m.landedOn = "Three"; m.awaited(); assertEquals("once", "Three", m.landedOn)
            m.land(); m.landedOn = "Two"; m.awaited(); assertEquals("Two", m.landedOn)
        }
    }

    @Test fun backInTheAppAReaderFurtherUpStays() {
        val s = chat(long("Two")); app(); unread(s); open(); assertAtItsStart("Two")
        fun y() = compose.onNodeWithText("Two begins here.", substring = true).fetchSemanticsNode().positionInRoot.y
        val before = y(); val asked = asks()
        compose.runOnUiThread { h.graph.foreground.value = false }; idle()
        s.turn("three", long("Three")); unread(s)
        compose.runOnUiThread { h.graph.returns.value += 1; h.graph.foreground.value = true }
        until { asks() > asked }; arrives()
        compose.onNodeWithText("Two begins here.", substring = true).assertIsDisplayed()
        assertEquals(before, y(), 4f); assertThreeCame()
    }
    private fun asks() = fake.requests.count { it.path.endsWith("/messages") }
    /** What was just asked for is drawn, where it can't be seen. */
    private fun arrives() = repeat(10) { Thread.sleep(100); idle() }
    private fun assertThreeCame() { compose.onNodeWithTag("jumpLatest").performClick(); idle(); assertAtItsEnd("Three") }

    private fun lineAtOrNull() = if (tag("logHeader")) lineAt() else null
    private fun back() { compose.onNodeWithContentDescription("Back", substring = true).performClick(); until { has("Servers") && !tag("conversation") }; idle() }

    // ---- READ-5: chapters ----

    private var n = 0
    private fun step(label: String, status: StepStatus = StepStatus.Ok) = LogItem.Tool("s${n++}", "terminal", label, status, 1.0, "output of $label")
    private fun log(items: List<LogItem>, running: Boolean = false, failedOnly: Boolean = false) {
        val open = mutableStateMapOf<String, Boolean>()
        compose.setContent { TalariaTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            WorkLog(items, running, "Worked for 10m 4s · ${items.count { it is LogItem.Tool }} steps", null, null, true, {}, { open[it] == true }, { open[it] = open[it] != true }, foldRepeats = !running, failedOnly = failedOnly, onFailedOnly = {})
        } } }
        idle()
    }
    private val work get() = listOf(
        step("docker ps"), step("df -h"), step("uptime"),
        LogItem.Note("n1", "Containers are fine; upgrading **packages** next."),
        step("apt-get update"), step("apt-get install libssl3", StepStatus.Fail), LogItem.You("y1", "Approved: apt-get upgrade"), step("apt-get upgrade"),
        LogItem.Note("n2", "Upgrade done; checking services."),
        step("systemctl status nginx"),
    )

    @Test fun aFinishedLogReadsAsChaptersWithFailuresAndYourAnswersInSight() {
        log(work)
        for (t in listOf("Start", "3 steps", "Containers are fine; upgrading packages next.", "3 steps · 1 failed", "Upgrade done; checking services.", "1 step")) assertTrue(t, shown(t))
        for (t in listOf("docker ps", "apt-get update", "systemctl status nginx")) assertFalse(t, shown(t))
        assertTrue("the failed step", shown("apt-get install libssl3")); assertTrue("your answer", shown("Approved: apt-get upgrade"))
        compose.onNode(hasText("Containers are fine", substring = true) and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick(); idle()
        assertTrue(shown("apt-get update")); assertFalse("only that one opened", shown("docker ps"))
        val y = listOf("Start", "Containers are fine", "apt-get update", "apt-get install libssl3", "Approved:", "Upgrade done").map { t -> compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().first().positionInRoot.y }
        assertEquals("nothing moved", y.sorted(), y)
    }

    /** From the rows as Hermes saves them: a question to the owner is a step there, and stays in sight; an approval they gave leaves nothing. */
    @Test fun aSavedLogKeepsAQuestionToTheOwnerInSight() {
        val s = fake.newSession("Servers")
        with(fake) {
            s.addMessage(msg("user", "Question"))
            s.addMessage(toolCallMsg("a", "terminal", """{"command": "docker ps"}""", "Looking first.")); s.addMessage(toolResultMsg("a", "terminal", """{"output": "x", "exit_code": 0}"""))
            s.addMessage(toolCallMsg("b", "clarify", """{"questions": [{"question": "Which server first?", "choices": ["web", "db"]}]}""")); s.addMessage(toolResultMsg("b", "clarify", """{"question": "Which server first?", "choices_offered": ["web", "db"], "user_response": "web"}"""))
            s.addMessage(toolCallMsg("c", "terminal", """{"command": "apt upgrade"}""", "Now the upgrade.")); s.addMessage(toolResultMsg("c", "terminal", """{"output": "x", "exit_code": 0}"""))
            s.addMessage(msg("assistant", "All done."))
        }
        app(); open()
        compose.onNodeWithTag("logHeader", useUnmergedTree = true).performClick(); until { shown("Looking first.") }; idle()
        assertTrue(shown("Which server first?")); assertTrue(shown("Asked")); assertTrue(shown("2 steps"))
        assertFalse(shown("docker ps")); assertFalse(shown("apt upgrade"))
    }

    /** At 320 dp and twice the text the name has the row's width: its count is under it. */
    @Test fun aChaptersNameHasRoomWithLargeText() {
        val items = listOf(LogItem.Note("n1", "Containers are fine; upgrading packages next.")) + List(14) { step("ls $it", if (it == 0) StepStatus.Fail else StepStatus.Ok) } + LogItem.Note("n2", "Upgrade done.") + step("ls")
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(2f, 2f)) { TalariaTheme { Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
            WorkLog(items, false, "Worked for 10m 4s · 15 steps", null, null, true, {}, { false }, {}, foldRepeats = true, onFailedOnly = {})
        } } } }
        idle()
        val name = compose.onNode(hasText("Containers are fine", substring = true) and !hasClickAction(), useUnmergedTree = true)
        val l = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); name.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(l) }
        assertTrue("${l[0].layoutInput.constraints.maxWidth / 2} dp", l[0].layoutInput.constraints.maxWidth / 2 >= 200); assertFalse("all of it", l[0].hasVisualOverflow)
        val count = compose.onNode(hasText("14 steps · 1 failed") and !hasClickAction(), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("under it", count.top >= name.fetchSemanticsNode().boundsInRoot.bottom - 1)
    }

    /** A request nobody answered in time stays in sight as an approval does; a check that ended with "exit 1" didn't fail. */
    @Test fun aMissedRequestStaysInSightAndExitOneIsNotCountedAsFailed() {
        log(listOf(LogItem.Note("n1", "First."), step("ls"), step("rm -rf /srv/old", StepStatus.Fail).copy(why = "Timed out, not run"), LogItem.You("missed-1", "Timed out, not run"),
            LogItem.Note("n2", "Then."), step("grep x y").copy(exit = "exit 1")))
        assertTrue(shown("2 steps · 1 failed")); assertTrue(compose.onAllNodesWithText("1 step", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()); assertFalse(shown("grep x y"))
        assertTrue(shown("rm -rf /srv/old")); assertEquals("a line of its own", 1, compose.onAllNodes(hasText("Timed out, not run") and !hasTestTag("stepWhy"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun oneNoteOrATaskAtWorkOrOnlyTheFailedStepsHaveNoChapters() {
        log(work.filterNot { it.id == "n2" })
        assertFalse(shown("Start")); assertTrue(shown("docker ps"))
    }
    @Test fun aTaskAtWorkHasNoChapters() { log(work, running = true); assertFalse(shown("Start")); assertTrue(shown("docker ps")) }
    @Test fun onlyTheFailedStepsHaveNoChapters() { log(work, failedOnly = true); assertFalse(shown("Start")); assertFalse(shown("docker ps")); assertTrue(shown("apt-get install libssl3")) }

    /** In the chat: a heading tapped at the end of it stays under the finger, and steps in it open as before. */
    @Test fun aChapterOpensUnderTheFinger() {
        val s = fake.newSession("Servers").also { it.turn("one", long("One"), steps = 0) }
        with(fake) {
            s.addMessage(msg("user", "Question"))
            for (part in listOf("Looking first.", "Now the upgrade.")) repeat(5) { i ->
                s.addMessage(toolCallMsg("$part$i", "terminal", """{"command": "run $i"}""", if (i == 0) part else "")); s.addMessage(toolResultMsg("$part$i", "terminal", """{"output": "x", "exit_code": 0}"""))
            }
            s.addMessage(msg("assistant", "All done."))
        }
        app(); open()
        compose.onNodeWithTag("logHeader", useUnmergedTree = true).performClick(); until { shown("Looking first.") }; idle(); idle()
        assertFalse(shown("run 3"))
        fun y() = compose.onAllNodes(hasText("Now the upgrade.", substring = true), useUnmergedTree = true).fetchSemanticsNodes().first().positionInRoot.y
        val before = y()
        compose.onNode(hasText("Now the upgrade.", substring = true) and hasClickAction()).performClick(); idle()
        assertTrue(shown("run 3")); assertEquals(before, y(), 4f)
        compose.onNode(hasText("Now the upgrade.", substring = true) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick); idle() // "Jump to latest" may be over it
        assertFalse(shown("run 3")); assertEquals("and closes there", before, y(), 4f)
    }

    /** The log of a task at work, open, stays as it is when the task ends: its chapters come open. */
    @Test fun aLogBeingReadStaysOpenAsItsTaskEnds() {
        fake.newSession("Servers").turn("one", "Answer one.", steps = 0); app(); open()
        compose.onNodeWithTag("composer").performTextInput("Upgrade it"); compose.onNodeWithTag("send").performClick()
        until { fake.runs.isNotEmpty() }
        val run = fake.latestRun()
        for (part in listOf("Looking first.", "Now the upgrade.")) { run.delta(part); run.toolStart(part, "terminal", "run $part"); run.toolDone(part, "terminal") }
        until { h.graph.runs.trackers.value.last().state.value.log.count { it is LogItem.Tool } == 2 }; idle()
        compose.onNodeWithTag("logHeader", useUnmergedTree = true).performClick(); idle()
        val rows = with(fake) { listOf("Looking first.", "Now the upgrade.").flatMap { p -> listOf(toolCallMsg(p, "terminal", """{"command": "run $p"}""", p), toolResultMsg(p, "terminal", """{"output": "x", "exit_code": 0}""")) } + msg("assistant", "All done.") }
        run.finish(output = "All done.", transcript = rows)
        until { h.graph.runs.trackers.value.isEmpty() || h.graph.runs.trackers.value.all { it.state.value.synced } }; until { tag("chapter") }; idle()
        for (p in listOf("run Looking first.", "run Now the upgrade.")) assertTrue(p, shown(p))
    }

    // ---- READ-12: a long question folds ----

    private val find = mutableStateOf("")
    private fun question(text: String) { compose.setContent { TalariaTheme { CompositionLocalProvider(LocalFindWords provides find.value) { Column(Modifier.verticalScroll(rememberScrollState())) { UserBubble(text) } } } }; idle() }
    private val eighty = (1..80).joinToString("\n") { "line-$it-of-the-log" }

    @Test fun aLongQuestionShowsItsFirstEightLinesAndItsLastTwo() {
        question(eighty)
        for (i in listOf(1, 8, 79, 80)) assertTrue("line $i", shown("line-$i-of"))
        for (i in listOf(9, 40, 78)) assertFalse("line $i", shown("line-$i-of"))
        compose.onNodeWithText("Show all · 80 lines").assertHeightIsAtLeast(48.dp)
        // Copy takes everything, folded or not.
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes().flatMap { it.config[SemanticsActions.CustomActions] }.single { it.label == "Copy message" }.let { a -> compose.runOnUiThread { a.action() } }
        assertEquals(eighty, (h0().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString())
        compose.onNodeWithText("Show all · 80 lines").performClick(); idle()
        assertTrue(shown("line-40-of"))
        compose.onNodeWithText("Show less").performSemanticsAction(SemanticsActions.OnClick); idle()
        assertFalse(shown("line-40-of"))
    }

    /** In a chat, read to the end of the opened question: what is under "Show less" stays there. */
    @Test fun showLessLeavesTheReaderWhereTheyAre() {
        fake.newSession("Servers").also { s -> with(fake) {
            s.turn("zero", long("Zero", parts = 6)) // more than a screen above it: at the chat's first message the list ends, and the question, short again, goes to the top
            s.addMessage(msg("user", eighty)); s.addMessage(msg("assistant", long("One", parts = 12)))
            for (i in 1..3) { s.addMessage(msg("user", "Later question $i")); s.addMessage(msg("assistant", "Later answer $i. " + "Some words. ".repeat(60))) }
        } }
        app(); open()
        fun y(text: String) = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.positionInRoot?.y
        fun reach(text: String, swipe: TouchInjectionScope.() -> Unit) {
            for (i in 1..60) { if (y(text)?.let { it > list().top + 200 && it < list().bottom - 300 } == true) return; compose.onNodeWithTag("conversation").performTouchInput(swipe); idle() }
            fail("$text not reached")
        }
        reach("Show all") { swipeDown(startY = top + 50, endY = top + 350, durationMillis = 600) }
        val all = y("Show all")!!
        compose.onNodeWithText("Show all · 80 lines").performSemanticsAction(SemanticsActions.OnClick); idle(); idle()
        assertTrue("opened downwards", y("Show less")!! > all + 1_000)
        reach("Show less") { swipeUp(startY = bottom - 150, endY = bottom - 450, durationMillis = 600) }
        val before = y("One begins here.")!!
        compose.onNodeWithText("Show less").performSemanticsAction(SemanticsActions.OnClick); idle(); idle()
        assertTrue(shown("Show all")); assertEquals(before, y("One begins here.")!!, 4f)
    }
    private fun h0(): Context = androidx.test.core.app.ApplicationProvider.getApplicationContext()

    @Test fun aLongTextWithoutLineBreaksFoldsToo() {
        question((1..400).joinToString(" ") { "word$it" })
        assertTrue(shown("Show all · ")); assertTrue(shown("word1 ")); assertTrue(shown("word400")); assertFalse(shown("word200 "))
    }

    @Test fun aQuestionOfAFewLinesIsAsBefore() { question((1..12).joinToString("\n") { "line-$it-of-the-log" }); assertFalse(shown("Show all")); assertTrue(shown("line-9-of")) }

    @Test fun findOpensAQuestionWhoseMatchIsHidden() {
        question(eighty)
        find.value = "line-80-of"; idle(); assertFalse("in sight already", shown("line-40-of"))
        find.value = "line-40-of"; idle(); assertTrue(shown("line-40-of"))
        find.value = ""; idle(); assertFalse(shown("line-40-of"))
    }

    // ---- HAND-6: Outline beside Jump to latest ----

    @Test fun scrolledUpTheOutlineIsOneTapAway() {
        chat(long("Two")); app(); open()
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 400) }; until { tag("jumpLatest") }; idle()
        for (t in listOf("jumpOutline", "jumpLatest")) compose.onNodeWithTag(t).assertHasClickAction().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("jumpOutline").assertTextEquals("Outline")
        val (o, j) = listOf("jumpOutline", "jumpLatest").map { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
        assertEquals("side by side", o.top, j.top); assertTrue(o.right <= j.left + 3)
        compose.onNodeWithTag("jumpOutline").performClick(); until { tag("outline") }
    }

    @Test fun withNothingToOutlineOnlyTheJumpIsThere() {
        fake.newSession("Servers").turn("one", long("One"))
        app(); open()
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 400) }; until { tag("jumpLatest") }; idle()
        assertFalse(tag("jumpOutline"))
    }

    // ---- READ-15, EYES-13: the full-screen table ----

    private fun table(rows: Int) {
        compose.setContent { TalariaTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
            MarkdownView("| Host | CPU | Memory used | Disk free | Uptime | Notes that go on for quite a while |\n|---|---|---|---|---|---|\n" + (1..rows).joinToString("\n") { "| web-$it | 12% | 1.2 GB | 340 GB | 41d | fine |" })
        } } }
        idle(); compose.onNodeWithTag("exploreTable").performScrollTo().performClick(); idle()
    }

    @Test fun aSmallTableFullScreenSaysItsSizeAndWhatATapDoes() {
        table(5)
        assertTrue(has("5 rows · 6 columns")); assertTrue(has("Tap a heading to sort, a row to read it."))
        assertFalse(tag("tableFilter"))
        assertTrue("there is more to the right", tag("tableFade"))
        repeat(4) { compose.onNodeWithTag("ptRow-1").performTouchInput { swipeLeft() }; idle() }
        assertFalse("nothing more to the right", tag("tableFade"))
        compose.onNodeWithTag("ptRow-1").performClick(); idle(); assertTrue(tag("record-1"))
    }

    @Test fun aTableOfEightRowsKeepsItsFilter() { table(8); assertTrue(tag("tableFilter")); assertTrue(has("8 rows · 6 columns")) }

    // ---- READ-13: short code ----

    private val reply = mutableStateOf(""); private val whole = mutableStateOf(true)
    private fun code(md: String, complete: Boolean = true) { reply.value = md; whole.value = complete; compose.setContent { TalariaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { MarkdownView(reply.value, complete = whole.value) } } }; idle() }
    private fun box(m: SemanticsMatcher) = compose.onNode(m, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test fun aLineOfCodeHasNoHeader() {
        code("Run:\n\n```bash\nls -la\n```")
        assertFalse(shown("bash"))
        val c = box(hasTestTag("codeText")); val b = box(hasContentDescription("Copy code"))
        assertTrue("beside each other: $c $b", c.top < b.bottom && b.top < c.bottom && c.right <= b.left)
        compose.onNodeWithContentDescription("Copy code").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick(); idle()
        assertEquals("ls -la", (h0().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString())
    }

    @Test fun longerOrWiderCodeKeepsItsHeader() {
        code("```bash\none\ntwo\nthree\n```"); assertTrue(shown("bash"))
    }
    @Test fun oneWideLineKeepsItsHeader() { code("```bash\n${"docker run ".repeat(12)}\n```"); assertTrue(shown("bash")); assertTrue(tag("wrapCode")) }

    /** While it streams in, and as it ends, what is read above and in the block stays where it is. */
    @Test fun codeStreamingInNeverJumps() {
        code("Run:\n\n```bash\n", complete = false)
        val tops = mutableListOf<Float>(); val heights = mutableListOf<Float>()
        fun look() { idle(); if (tag("codeText")) { tops += box(hasTestTag("codeText")).top; heights += compose.onRoot().fetchSemanticsNode().children.first().boundsInRoot.height } }
        var text = "Run:\n\n```bash\n"
        for (more in listOf("ls", " -la", "\ncd /srv", "\ndf -h", "\nuptime", "\n```", "\n\nThen ", "wait.")) { text += more; reply.value = text; look() }
        whole.value = true; look()
        assertEquals("the code stays where it is", 1, tops.distinct().size)
        assertEquals("and nothing under it moves up", heights.sorted(), heights)
    }
    @Test fun aShortBlockStreamingInNeverJumps() {
        code("Run:\n\n```bash\n", complete = false)
        val tops = mutableListOf<Float>()
        var text = "Run:\n\n```bash\n"
        for (more in listOf("ls", " -la", "\n```", "\n\nThen ", "wait.")) { text += more; reply.value = text; idle(); tops += box(hasTestTag("codeText")).top }
        whole.value = true; idle(); tops += box(hasTestTag("codeText")).top
        assertEquals("the code stays where it is", 1, tops.distinct().size)
    }
}
