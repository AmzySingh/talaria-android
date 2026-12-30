package app.talaria.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.talaria.data.Ending
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #193: at the end of a chat, the next one to read. What it offers and when; and that nothing that is read ever moves for it, to the pixel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class NextToReadTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes(); private val pi = FakeHermes()
    private lateinit var h: UiHarness
    private val nav = Navigator(Screen.List)
    private val size = mutableStateOf<DpSize?>(null); private val fontScale = mutableStateOf(1f)
    private var ids = 0
    @After fun close() { local.close(); pi.close() }

    private fun nodes(t: String) = compose.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes()
    private fun tag(t: String) = nodes(t).isNotEmpty()
    private fun idle(ms: Long = 1000) { compose.waitForIdle(); compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    /** What an agent answers, and what is saved, has had its time. */
    private fun settle() { Quiet.pass(700); idle() }

    private fun words(name: String, parts: Int) = (listOf("$name begins here.") + (1..parts).map { "Part $it of $name. " + "More words about the servers. ".repeat(8) } + "$name ends here.").joinToString("\n\n")
    private fun chat(title: String, parts: Int = 14, on: FakeHermes = local, ago: Double = 0.0) = on.newSession(title, "chat_${++ids}").also {
        it.lastActive = System.currentTimeMillis() / 1000.0 - ago; with(on) { it.addMessage(msg("user", "Tell me about it")); it.addMessage(msg("assistant", words(title, parts))) }
    }
    private fun key(s: FakeHermes.Session) = chatKey(if (pi.sessions.containsKey(s.id)) "agent-1" else "agent-0", s.id)
    /** A task of it ended [ago] seconds ago, and nobody looked. */
    private fun ended(vararg s: FakeHermes.Session, ago: Long = 0) = h.write { s.forEachIndexed { i, it -> setEnded(key(it), Ending(Ending.How.Finished, System.currentTimeMillis() - (ago + i) * 1000, "Done.")) } }
    private fun read(s: FakeHermes.Session) { h.write { setUnread(key(s), false) }; idle() }

    private fun app(wait: Boolean = true) {
        h = UiHarness("Local" to local, "Pi" to pi, timing = app.talaria.run.Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(100, 200, 400)))
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale.value)) { TalariaTheme { Box(size.value?.let { Modifier.size(it) } ?: Modifier) { TalariaRoot(h.graph, nav = nav) } } }
        }
        if (wait) { until { tag("chatList") && (local.sessions.values + pi.sessions.values).filter { !it.archived }.all { tag("row-${it.id}") } }; settle() }
    }
    private fun open(s: FakeHermes.Session) { compose.onNodeWithTag("row-${s.id}").performClick(); until { tag("conversation") && has("${s.title} ends here.") }; settle() }

    private fun room() = nodes("conversation").single().let { it.positionInRoot.y.let { y -> y..y + it.size.height } }
    /** How much of it can be seen, in px. */
    private fun seen() = nodes("nextToRead").singleOrNull()?.boundsInRoot?.height ?: 0f
    private fun whole() = nodes("nextToRead").single().size.height.toFloat()
    private fun allInSight() = tag("nextToRead") && seen() == whole()
    private fun offered(title: String) = spoken()?.startsWith("Next to read: $title,") == true
    private fun back() { compose.onNodeWithContentDescription("Back to chats").performClick(); until { tag("chatList") && !tag("composer") }; settle() }
    private fun spoken() = compose.onAllNodesWithTag("nextToRead").fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
    /** Every text of the conversation that can be seen, and where it is, to the pixel. */
    private fun lines(): Map<String, Float> = compose.onAllNodes(hasAnyAncestor(hasTestTag("conversation")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
        .filter { it.boundsInRoot.height > 0f }.associate { it.config[SemanticsProperties.Text].joinToString { t -> t.text } to it.positionInRoot.y }
    private fun stays(why: String, act: () -> Unit) { val before = lines(); assertTrue(why, before.isNotEmpty()); act(); val now = lines(); assertEquals(why, before, now.filterKeys { it in before }) }
    private fun on(by: Float) { compose.onNodeWithTag("conversation").performTouchInput { swipe(center, center.copy(y = center.y - by), 500) }; idle() }
    private fun toTheCard() { on(500f); assertTrue("one goes on past the end to it", allInSight()) }
    private fun atItsEnd(s: FakeHermes.Session) = compose.onNodeWithText("${s.title} ends here.", substring = true).assertIsDisplayed()

    // ---- what is offered ----

    @Test fun inTheListsOrderWithHowManyMore() {
        val here = chat("Servers", ago = 500.0); val a = chat("Alpha", ago = 400.0); val b = chat("Beta", on = pi, ago = 300.0); val c = chat("Gamma", ago = 200.0)
        app(); ended(a, b, c); settle()
        val order = listOf(a, b, c).sortedBy { compose.onNodeWithTag("row-${it.id}").fetchSemanticsNode().positionInRoot.y }
        open(here); assertTrue(allInSight()); atItsEnd(here)
        assertTrue(spoken().orEmpty(), spoken()!!.startsWith("Next to read: ${order[0].title}, with ${if (order[0] === b) "Pi" else "Local"}. 2 more after this."))
        read(order[0]); assertTrue(spoken()!!, spoken()!!.startsWith("Next to read: ${order[1].title},") && "1 more after this" in spoken()!!)
        read(order[1]); assertFalse(spoken()!!, "more after this" in spoken()!!); assertTrue(offered(order[2].title!!))
        read(order[2]); assertFalse(tag("nextToRead"))
    }

    @Test fun notWhatTheOwnerMarkedNorWhatWorksNorWhatIsGone() {
        val here = chat("Servers"); val mine = chat("Marked by hand"); val away = chat("Put away"); val gone = chat("Deleted"); val busy = chat("At work")
        app(); h.write { setUnread(key(mine), true, marked = true) }; ended(here, away, gone, busy); settle()
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value.first(), busy.id, "go", app.talaria.run.ModelChoice(null, null, null))) }; until { local.runs.isNotEmpty() }
        away.archived = true; local.sessions.remove(gone.id); open(here); back(); ended(here); settle() // the list is read again
        open(here); assertFalse("nothing to offer: ${spoken()}", tag("nextToRead"))
    }

    // ---- when ----

    @Test fun notWhileSomethingRunsOrWaitsHere() {
        val here = chat("Servers"); val other = chat("Alpha"); app(); ended(other); settle(); open(here); assertTrue(allInSight())
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && tag("liveLine") }; idle()
        assertFalse(tag("nextToRead"))
        val run = local.latestRun(); run.approval("a1", "rm -rf /srv/tmp", "Delete old files", timeoutS = 600); until { tag("approvalCard") }; idle(); assertFalse(tag("nextToRead"))
        run.settle("a1"); run.delta("All good."); until { has("All good.") }; idle()
        run.finish(output = "All good."); var most = 0f; until { most = maxOf(most, seen()); tag("nextToRead") && !tag("liveLine") }; Quiet.pass(700) { most = maxOf(most, seen()) }; idle()
        assertEquals("not in sight by itself", 0f, seen()); assertEquals("nor for a moment", 0f, most); toTheCard(); assertTrue(has("All good."))
    }

    /** The hardest moment: a task ends here, and there is another one to read. All is where it would be without that, to the pixel. */
    private fun ends(parts: Int) {
        val one = chat("Servers"); val two = chat("Servers"); val other = chat("Alpha"); app()
        fun run(s: FakeHermes.Session): Map<String, Float> {
            open(s); val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n && tag("liveLine") }
            val words = words("Report", parts); val run = local.latestRun(); run.delta(words); until { has("Report begins here.") }; settle()
            run.finish(output = words); until { h.graph.runs.trackers.value.isEmpty() && !tag("liveLine") }; settle()
            return lines().filterKeys { "Work" !in it && ":" !in it } // the times differ
        }
        val without = run(one); assertFalse(tag("nextToRead")); assertTrue("$without", without.keys.any { "Report" in it || "Part" in it }); back(); read(one); ended(other); settle()
        val with = run(two); assertTrue(tag("nextToRead")); assertEquals(0f, seen()); assertEquals(without, with)
    }
    @Test fun aShortReplyThatEndsIsWhereItWouldBe() = ends(0)
    @Test fun aLongReplyThatEndsIsWhereItWouldBe() = ends(14)

    @Test fun notUnderAMissedRequestOrAMessageThatWasNotSent() {
        val here = chat("Servers", parts = 1); val other = chat("Alpha"); with(local) { heldRows("rm -rf build", heldTerminal(FakeHermes.Held.Missed), "All the rest is done.").forEach { here.addMessage(it) } }
        app(); ended(other); settle(); compose.onNodeWithTag("row-${here.id}").performClick(); until { tag("missedCard") }; settle(); assertFalse(tag("nextToRead"))
        compose.onNodeWithTag("dismissMissed", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); until { !tag("missedCard") }; until { tag("nextToRead") }; settle(); assertTrue(offered("Alpha"))
        local.reachable = false; compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until(30_000) { h.graph.runs.trackers.value.any { it.state.value.sendFailed } }; settle(); assertFalse(tag("nextToRead"))
    }

    @Test fun findPutsItAway() {
        val here = chat("Servers"); val other = chat("Alpha"); app(); ended(other); settle(); open(here); assertTrue(allInSight())
        compose.openFindBar("Part 3 of"); idle(); assertFalse(tag("nextToRead"))
    }

    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun notBesideTheList() {
        val here = chat("Servers"); val other = chat("Alpha"); app(); ended(other); settle(); open(here); assertFalse(tag("nextToRead"))
    }

    @Test fun nothingOfItBehindTheLock() {
        val here = chat("Servers"); val other = chat("Alpha"); app(); ended(other); settle()
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true; h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", here.id) }; settle()
        assertFalse(tag("nextToRead")); assertNull(spoken())
        compose.runOnUiThread { h.graph.lock.unlocked() }; until { tag("conversation") && has("Servers ends here.") }; settle(); assertTrue(allInSight() && offered("Alpha"))
    }

    /** From a notice, before the list was read: the list is asked for once, and one that is gone meanwhile is never named. */
    @Test fun fromANoticeOneThatIsGoneIsNeverNamed() {
        val here = chat("Servers"); val other = chat("Alpha"); val gone = chat("Deleted"); app(); ended(gone, other); settle(); open(here); assertTrue(offered("Deleted"))
        val first = h; local.sessions.remove(gone.id)
        first.graph.returns.value++ // away, and back
        idle(16); assertFalse("not while it isn't known", offered("Deleted")); stays("and nothing moves") { until { offered("Alpha") } }
        assertFalse(offered("Deleted")); assertTrue(allInSight()); until { h.graph.news.value.unread == setOf(key(other)) }
    }

    // ---- the tap ----

    @Test fun aTapTakesThisChatsPlace() {
        val here = chat("Servers"); val other = chat("Alpha"); app(); ended(other); settle(); open(here)
        compose.onNodeWithTag("composer").performTextInput("half a thought"); idle()
        compose.onNodeWithTag("nextToRead").performClick(); until { has("Alpha begins here.") }; settle()
        compose.onNodeWithText("Alpha begins here.", substring = true).assertIsDisplayed() // new and long: at its start, as from the list
        until { h.graph.news.value.unread.isEmpty() }; assertFalse(tag("nextToRead"))
        back(); assertTrue(nav.current is Screen.List)
        open(here); compose.onNodeWithTag("composer").assertTextContains("half a thought")
    }

    // ---- nothing that is read moves ----

    @Test fun knownBeforehandItIsThereFromTheFirstFrame() {
        val here = chat("Servers"); val other = chat("Alpha"); app(); ended(other); settle()
        compose.onNodeWithTag("row-${here.id}").performClick(); val at = mutableListOf<Float>()
        until { lines().entries.firstOrNull { "Servers ends here." in it.key }?.let { at += it.value }; allInSight() }
        Quiet.pass(700) { lines().entries.firstOrNull { "Servers ends here." in it.key }?.let { at += it.value } }
        assertEquals("the end of the reply never moved: $at", 1, at.toSet().size); assertTrue(allInSight()); atItsEnd(here)
        val card = nodes("nextToRead").single(); assertTrue("a finger's width", card.size.height >= 96); assertTrue("under the reply", card.positionInRoot.y > at.last())
    }

    @Test fun aNewLongReplyOpensAtItsStartAsWithoutIt() {
        val here = chat("Servers"); val other = chat("Alpha"); app(); ended(here, other); settle()
        open(here); compose.onNodeWithText("Servers begins here.", substring = true).assertIsDisplayed(); assertEquals(0f, seen())
        val with = lines(); back(); read(other); ended(here); settle(); open(here); assertEquals("to the pixel", with, lines())
    }
    @Test fun aNewReplyThatFitsWithItShowsBoth() {
        val here = chat("Servers", parts = 1); val other = chat("Alpha"); app(); ended(here, other); settle()
        open(here); compose.onNodeWithText("Servers begins here.", substring = true).assertIsDisplayed(); atItsEnd(here); assertTrue(allInSight())
    }

    private fun another(where: String, get: () -> Unit) {
        val here = chat("Servers"); val other = chat("Alpha"); val third = chat("Beta"); app(); open(here); get()
        stays("$where: one ends") { ended(other, ago = 5); settle() }; assertEquals("below the edge", 0f, seen()); assertTrue(tag("nextToRead"))
        stays("$where: another does") { ended(third); settle() }
        stays("$where: both were read elsewhere") { read(other); read(third); settle() }; assertFalse(tag("nextToRead"))
    }
    @Test fun atTheEndNothingMovesAsOthersEnd() = another("at the end") {}
    @Test fun scrolledUpNothingMovesAsOthersEnd() = another("scrolled up") { on(-700f) }
    @Test fun underAFingerNothingMovesAsOthersEnd() = another("a finger down") { compose.onNodeWithTag("conversation").performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(0f, 200f)) } }

    @Test fun oneInSightGoesWithoutMovingALine() {
        val here = chat("Servers"); val other = chat("Alpha"); val third = chat("Beta"); app(); ended(other, third); settle(); open(here); assertTrue(allInSight())
        val first = if (offered("Alpha")) other else third; val then = if (first === other) third else other
        // A finger is on the chat: not another name under it. Lifted, a tap has to be meant for the new one.
        compose.onNodeWithTag("conversation").performTouchInput { down(androidx.compose.ui.geometry.Offset(4f, centerY)) }; idle(50)
        stays("held") { read(first); settle() }; assertFalse("no other name under a finger", tag("nextToRead"))
        stays("let go") { compose.onNodeWithTag("conversation").performTouchInput { up() }; settle() }
        assertTrue(offered(then.title!!)); assertTrue(allInSight())
        stays("it goes") { read(then); settle() }; assertFalse(tag("nextToRead"))
        on(-400f); on(900f); atItsEnd(here); val end = lines(); back(); open(here); assertEquals("its room is given back as the reader moves", lines(), end)
    }

    /** The keyboard up and down again: the chat's end stays over the box, and everything is back where it was. */
    @Test fun theKeyboardComesAndGoes() {
        size.value = DpSize(390.dp, 844.dp)
        val here = chat("Servers"); val other = chat("Alpha"); app(); ended(other); settle(); open(here); assertTrue(allInSight()); val before = lines(); val gap = room().endInclusive - before.entries.first { "Servers ends here." in it.key }.value
        size.value = DpSize(390.dp, 530.dp); settle(); assertTrue(allInSight()); atItsEnd(here); assertEquals(gap, room().endInclusive - lines().entries.first { "Servers ends here." in it.key }.value, 0f)
        size.value = DpSize(390.dp, 844.dp); settle(); assertEquals(before, lines()); assertTrue(allInSight())
    }
    @Test fun sideways() {
        size.value = DpSize(390.dp, 844.dp)
        val here = chat("Servers"); val other = chat("Alpha"); app(); ended(other); settle(); open(here)
        size.value = DpSize(780.dp, 360.dp); settle(); assertTrue(allInSight()); atItsEnd(here)
        size.value = DpSize(390.dp, 844.dp); settle(); assertTrue(allInSight()); atItsEnd(here)
    }
    @Test fun withLargeTextOnASmallPhone() {
        size.value = DpSize(320.dp, 640.dp); fontScale.value = 2f
        val here = chat("Servers", parts = 1); val other = chat("A rather long name for a chat about the servers"); val third = chat("Beta"); app(wait = false); until { tag("chatList") && has("Servers") }; ended(third, other); settle()
        compose.runOnUiThread { nav.push(Screen.Chat("agent-0", app.talaria.api.SessionDto(id = here.id, title = "Servers"))) }; until { tag("conversation") && has("Servers ends here.") }; settle()
        toTheCard(); atItsEnd(here)
    }

    /** For a screen reader it is one button, and the chat scrolls to it as a page does. */
    @Test fun aScreenReaderGetsThere() {
        val here = chat("Servers"); val other = chat("Alpha"); app(); open(here); ended(other); settle(); assertEquals(0f, seen())
        val node = compose.onNodeWithTag("nextToRead").fetchSemanticsNode(); assertNotNull(node.config.getOrNull(SemanticsActions.OnClick)); assertEquals("Next to read: Alpha, with Local.", spoken())
        val pages = generateSequence(node.parent) { it.parent }.first { SemanticsProperties.VerticalScrollAxisRange in it.config }
        compose.runOnUiThread { pages.config[SemanticsActions.ScrollBy].action!!(0f, 400f) }; idle(); assertTrue(allInSight())
    }
}
