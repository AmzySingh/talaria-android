package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val NARROW = "w320dp-h640dp-night-xhdpi"

/** #193 (1.12.0): the chat list as drawn (its top, one chip for each agent, NOW and what its rows say), and #197's failed-job sign. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ChatListNowTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var nav: Navigator
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    private val quick = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    /** The phone's running clock, for the half hour between two looks at an agent's jobs. */
    private var clock = 10_000_000L
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun settle(ms: Long = 1_000) { compose.waitForIdle(); compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; compose.waitForIdle() }
    private val both get() = arrayOf("Local" to local, "Cloud" to cloud)

    private fun show(vararg agents: Pair<String, FakeHermes> = both, scale: Float = 1f, locked: Boolean = false, restartOf: UiHarness? = null, store: (HeldStore) -> Unit = {}) {
        h = UiHarness(*agents, timing = quick, restartOf = restartOf, wrap = { HeldStore(it).also(store) }); nav = Navigator(Screen.List)
        h.graph.elapsed = { clock }
        if (locked) h.graph.locked.value = true
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        }
        if (!locked) until { hasTag("newChat") && agents.indices.all { i -> h.graph.health.status.value["agent-$i"]?.reach?.let { it != app.talaria.ui.agents.Reach.Checking } == true } }
        settle()
    }

    /** Ids of our own: two agents made in the same second give theirs the same, and a row is looked for by its chat's id. */
    private var ids = 0
    private fun chat(title: String, on: FakeHermes = local, ago: Double = 0.0, pinned: Boolean = false) = on.newSession(title, "chat_${++ids}").also { it.lastActive = System.currentTimeMillis() / 1000.0 - ago; it.pinned = pinned }

    /** A task in [s], followed by the app, started as a send would start it. */
    private fun task(s: FakeHermes.Session, on: FakeHermes = local, text: String = "do it"): FakeHermes.Run {
        val before = on.runs.size; val agent = h.graph.agents.value[if (on === local) 0 else 1]
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(agent, s.id, text, ModelChoice(null, null, null))) }
        until { on.runs.size > before && h.graph.runs.states.value.any { it.sessionId == s.id && it.runId != null } }
        return on.latestRun()
    }
    private fun row(s: FakeHermes.Session): SemanticsNodeInteraction = compose.onNodeWithTag("row-${s.id}")
    private fun top(s: FakeHermes.Session) = row(s).fetchSemanticsNode().boundsInRoot.top
    private fun texts(s: FakeHermes.Session) = row(s).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
    /** What the row's second line says. */
    private fun says(s: FakeHermes.Session) = if (hasTag("row-${s.id}")) texts(s).getOrNull(2).orEmpty() else ""
    private fun spoken(s: FakeHermes.Session) = row(s).fetchSemanticsNode().config.let { c -> (c.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + c[SemanticsProperties.Text].map { it.text }).joinToString(" | ") }
    private fun jobReads(f: FakeHermes) = f.requests.count { it.method == "GET" && it.path == "/api/jobs" }
    private fun failedJob(id: String, name: String, on: FakeHermes = local, at: String = "2026-12-21T06:00:00+00:00") =
        on.addJob(id, name, extra = buildJsonObject { put("last_run_at", at); put("last_status", "error"); put("last_error", "disk full") })
    private fun listReads() = listOf(local, cloud).sumOf { f -> f.requests.count { it.method == "GET" && it.path == "/api/sessions" } }
    /** Until no refresh is going on: a pull during one is ignored. */
    private fun quiet() { do { val n = listReads(); repeat(3) { Thread.sleep(50); until { true }; settle(500) } } while (listReads() != n) }
    /** Pulls the list down to refresh it, and sees that it did. */
    private fun pull() {
        quiet(); val before = listReads(); compose.onNodeWithTag("chatList").performTouchInput { swipe(topCenter, bottomCenter, durationMillis = 400) }
        until { listReads() > before }; quiet()
    }
    /** A finger put down on a section's name and kept there: on a row it would be a long press. */
    private fun finger(on: String) {
        val y = compose.onNodeWithText(on).fetchSemanticsNode().boundsInRoot.center.y - compose.onNodeWithTag("chatList").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("chatList").performTouchInput { down(0, Offset(centerX, y)) }
    }
    private fun lift() { compose.onNodeWithTag("chatList").performTouchInput { up(0) }; settle(1_500) }

    /** 0.0.3: a chat with nothing to say under its name has no empty line there: the name stands in the middle of a row as high as the others. */
    @Test fun aChatWithoutAPreviewHasNoEmptyLine() {
        val bare = chat("Just a name", ago = 60.0); val full = chat("With words", ago = 120.0).also { with(local) { it.addMessage(msg("user", "Look at the logs")) }; it.lastActive = System.currentTimeMillis() / 1000.0 - 120 }
        show(); until { hasTag("row-${bare.id}") && says(full) == "Look at the logs" }
        val b = row(bare).fetchSemanticsNode().boundsInRoot; val name = compose.onNodeWithText("Just a name", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertFalse("${texts(bare)}", texts(bare).any { it.isBlank() }); assertEquals("in the middle", b.center.y, name.center.y, 2f)
        assertEquals("as high as the others", row(full).fetchSemanticsNode().boundsInRoot.height, b.height, 2f); assertTrue(spoken(bare), "Local" in spoken(bare))
    }

    // ---- 1. the top ----

    @Test fun theTopLineHoldsScheduledSearchAndAMenuInWords() {
        chat("Notes"); show()
        val line = listOf(compose.onNodeWithText("Chats"), compose.onNodeWithTag("openScheduled"), compose.onNodeWithTag("openSearch"), compose.onNodeWithTag("listMenu")).map { it.assertIsDisplayed().getBoundsInRoot() }
        line.zipWithNext().forEach { (a, b) -> assertTrue("side by side: $line", a.right <= b.left && a.top < b.bottom && b.top < a.bottom) }
        line.drop(1).forEach { assertTrue("a touch target: $it", (it.right - it.left).value >= 48f && (it.bottom - it.top).value >= 48f) }
        val jobs = compose.onNodeWithTag("openScheduled").fetchSemanticsNode().config
        assertEquals("a clock that says what it is", listOf("Scheduled"), jobs[SemanticsProperties.ContentDescription]); assertFalse("and no word on screen", SemanticsProperties.Text in jobs)
        assertFalse("no search box until it is asked for", hasTag("search"))
        for (old in listOf("projects", "openCollected", "agentDots", "status-Local")) assertFalse(old, hasTag(old))
        compose.onNodeWithTag("listMenu").performClick(); compose.waitForIdle()
        val items = listOf("Projects", "Saved", "Agents", "App settings").map { compose.onNodeWithTag("menu-$it", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("in this order", items.sorted(), items)
    }

    @Test fun eachMenuItemOpensItsScreen() {
        show()
        for ((item, screen) in listOf("Projects" to Screen.Projects, "Agents" to Screen.Agents, "App settings" to Screen.Settings)) { compose.fromListMenu(item); assertEquals(screen, nav.current); back() }
        compose.fromListMenu("Saved"); assertTrue(nav.current is Screen.Collected)
    }

    @Test fun searchOpensAcrossTheTopLineAndClosesAgain() {
        val a = chat("Disk space"); val b = chat("Backup report"); show()
        compose.openListSearch(); compose.onNodeWithTag("search").assertIsFocused()
        assertFalse("in place of the top line", hasTag("openScheduled") || hasTag("listMenu"))
        compose.onNodeWithTag("search").performTextInput("disk"); until { !hasTag("row-${b.id}") }; assertTrue(hasTag("row-${a.id}"))
        compose.onNodeWithTag("closeSearch").performClick(); until { hasTag("row-${b.id}") }; assertTrue(hasTag("openScheduled") && !hasTag("search"))
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("back"); until { !hasTag("row-${a.id}") }
        back(); until { hasTag("row-${a.id}") && hasTag("row-${b.id}") }; assertFalse(hasTag("search")); assertEquals("Back closed only that", Screen.List, nav.current)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun onANarrowPhoneOnlyTheClockIsLeftOfScheduled() {
        show()
        assertFalse("the clock only", has("Scheduled")); assertEquals("Scheduled", compose.onNodeWithTag("openScheduled").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        val menu = compose.onNodeWithTag("listMenu").getBoundsInRoot(); assertTrue("$menu", menu.right.value <= 320.5f)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun atTwiceTheTextOnANarrowPhoneNothingIsCutOff() {
        failedJob("aaaaaaaaaaa1", "Backup"); val s = chat("Rotate the API keys of every service"); show(scale = 2f)
        task(s).approval("a1", "systemctl restart nginx", "Restart nginx", timeoutS = 300)
        until { has("1 failed") && says(s).startsWith("Needs your approval") }
        for (n in listOf(compose.onNodeWithText("Chats"), compose.onNodeWithTag("openScheduled"), compose.onNodeWithTag("openSearch"), compose.onNodeWithTag("listMenu"), compose.onNodeWithTag("newChat"), row(s))) {
            val b = n.assertIsDisplayed().getBoundsInRoot(); assertTrue("$b", b.left.value >= -0.5f && b.right.value <= 320.5f)
        }
        val list = compose.onNodeWithTag("chatList").getBoundsInRoot(); assertTrue("room for chats: $list", (list.bottom - list.top).value >= 200f)
        val pill = compose.onNodeWithTag("openScheduled").getBoundsInRoot(); val search = compose.onNodeWithTag("openSearch").getBoundsInRoot(); assertTrue("$pill $search", pill.right <= search.left)
    }

    // ---- 2 and 5. one chip for each agent ----

    @Test fun oneChipForEachAgentSaysItsTroubleInWords() {
        chat("Notes"); cloud.reachable = false; show()
        compose.onNodeWithTag("filter-Local").assertIsDisplayed(); assertEquals("Local", compose.onNodeWithTag("filter-Local").fetchSemanticsNode().config[SemanticsProperties.Text].single().text)
        until { has("Cloud · offline") }
        chosen(compose.onNodeWithText("All"), true); chosen(compose.onNodeWithTag("filter-Local"), false)
        assertTrue("its mark, not a dot", compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(hasTestTag("filter-Local")), useUnmergedTree = true).fetchSemanticsNodes().any { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("mark-") == true })
        cloud.reachable = true; cloud.refuseAll = 401; pull(); until { has("Cloud · key rejected") }
    }

    /** A quick check says nothing: a chip that changes for a moment would only draw the eye. */
    @Test fun checkingIsSaidOnlyOnceItTakesAMoment() {
        val a = app.talaria.data.AgentConfig("a", "Cloud", "http://10.0.0.1:8642", 0xFF5EEAD4)
        var how by androidx.compose.runtime.mutableStateOf(app.talaria.ui.agents.Reach.Checking)
        compose.setContent { TalariaTheme { app.talaria.ui.list.AgentChips(listOf(a), app.talaria.ui.common.Signatures.of(listOf(a)), mapOf("a" to app.talaria.ui.agents.AgentStatus(how)), null) {} } }
        settle(1_500); assertFalse(has("checking")); settle(1_000); assertTrue(has("Cloud · checking…"))
        how = app.talaria.ui.agents.Reach.Online; settle(100); assertFalse(has("checking"))
    }

    @Test fun anAgentChosenSaysHowItIsAndTheNewChatIsWithIt() {
        val s = chat("Rotate API keys", cloud); chat("Notes"); show(); task(s, cloud)
        assertFalse(hasTag("agentLine"))
        compose.onNodeWithTag("filter-Cloud").performClick(); settle()
        until { compose.onAllNodes(hasTestTag("agentLine") and hasText("Cloud is online · 1 working")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("newChat").fetchSemanticsNode().config[SemanticsProperties.Text].let { assertEquals("New chat with Cloud", it.joinToString { t -> t.text }) }
        compose.onNodeWithTag("agentDetails").performClick(); until { compose.onAllNodes(hasTestTag("agentStatus"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }; back(); settle()
        compose.onNodeWithTag("newChat").performClick(); until { nav.current is Screen.Chat }
        assertEquals("agent-1", (nav.current as Screen.Chat).agentId)
    }

    @Test fun aSingleAgentHasOneStatusChipAndNoFilter() {
        val s = chat("Notes"); show("Local" to local)
        compose.onNodeWithTag("status-Local").assertIsDisplayed(); assertFalse(hasTag("filter-Local")); assertFalse(has("New chat with"))
        assertTrue("its name isn't on every row, but is heard", texts(s).none { "Local" in it } && "Local" in spoken(s))
        compose.onNodeWithTag("status-Local").performClick(); until { has("Scheduled jobs") }
    }

    /** 0.0.3: the mark alone says whose chat it is; a screen reader hears the name on every row, whatever is shown. */
    @Test fun everyRowSaysItsAgentToAScreenReaderAndShowsItsMark() {
        val a = chat("Notes"); val b = chat("Weather", cloud); val busy = chat("Disk space", cloud); show(); task(busy, cloud); until { says(busy).startsWith("Working") }
        fun row(s: FakeHermes.Session, name: String) { assertEquals(name, spoken(s).substringBefore(" | ")); assertFalse("${texts(s)}", texts(s).any { name in it })
            assertEquals("its mark", 1, compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(hasTestTag("row-${s.id}")), useUnmergedTree = true).fetchSemanticsNodes().count { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("mark-") == true }) }
        row(a, "Local"); row(b, "Cloud"); row(busy, "Cloud")
        compose.onNodeWithTag("filter-Cloud").performClick(); until { !hasTag("row-${a.id}") }; row(b, "Cloud"); row(busy, "Cloud")
        compose.onNodeWithText("All").performClick(); compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("weather"); until { !hasTag("row-${a.id}") && hasTag("row-${b.id}") }; row(b, "Cloud")
    }

    // ---- 3 and 4. NOW, and its rows ----

    @Test fun nowGathersWhatIsGoingOnAndEachRowSaysHowItWent() {
        val pinned = chat("Fleet review", pinned = true); val quiet = chat("Draft reply", cloud)
        val waits = chat("Web server"); val fails = chat("API keys", cloud); val done = chat("Disk space"); val works = chat("ACL tidy-up"); val asks = chat("Which drive", cloud)
        show()
        assertFalse("nothing is going on", has("Now")); assertFalse("a quiet row has its agent's mark", texts(quiet).any { "Cloud" in it }); assertTrue(spoken(quiet).startsWith("Cloud | "))
        val w = task(works); w.toolStart("c1", "terminal", "tailscale status")
        task(waits).approval("a1", "systemctl restart nginx", "Restart nginx", timeoutS = 300)
        task(asks, cloud).clarify("q1", "Which drive?", listOf("NVMe", "HDD"))
        task(fails, cloud).finish(status = "failed", error = "HTTP 503: overloaded")
        task(done).finish(output = "## **/var** is 91% full\n\nMostly old builds.")
        until { says(done).startsWith("Finished") && says(fails).startsWith("Couldn't finish") && says(waits).startsWith("Needs") && says(asks).startsWith("Has") && says(works).endsWith("status") }; settle()
        assertEquals("Needs your approval · Restart nginx", says(waits)); assertTrue(texts(waits)[1], texts(waits)[1] in listOf("4 min left", "5 min left"))
        assertEquals("Has a question · Which drive?", says(asks))
        assertEquals("Couldn't finish · The model isn't answering", says(fails))
        assertEquals("Finished · /var is 91% full", says(done))
        assertEquals("Working · Running tailscale status", says(works)); assertTrue(texts(works)[1], Regex("\\d+:\\d\\d").matches(texts(works)[1]))
        assertTrue(has("Now"))
        val order = listOf(waits, asks, fails, done, works, pinned, quiet)
        assertEquals("waiting, couldn't finish, finished, working, then the rest", order.map { it.title }, order.sortedBy { top(it) }.map { it.title })
        order.forEach { assertEquals("once: ${it.title}", 1, compose.onAllNodes(hasTestTag("row-${it.id}")).fetchSemanticsNodes().size) }
        for (s in listOf(waits, done, works)) assertTrue("the agent is heard: ${spoken(s)}", "Local" in spoken(s)); assertTrue("Cloud" in spoken(fails))
        assertFalse("the bar would only repeat them", hasTag("needsYouList"))
        // Read: it is a chat like any other again.
        row(done).performClick(); until { hasTag("composer") }; back(); until { hasTag("row-${done.id}") && !says(done).startsWith("Finished") }; settle()
        assertTrue(top(done) > top(pinned))
    }

    // ---- #145: what ran out while the owner was away ----

    private fun missed(on: FakeHermes, commands: Int = 1) = (1..commands).flatMap { on.heldRows("rm -rf build$it", on.heldTerminal(FakeHermes.Held.Missed), "", "c$it").take(2) } + on.msg("assistant", "Left as it was.")

    @Test fun whatTheOwnerMissedIsSaidOnTheRowUntilTheChatIsOpened() {
        val done = chat("Backup check"); val two = chat("Disk space"); val asked = chat("Photo library", cloud); val denied = chat("Old logs", cloud); show()
        task(two).finish(output = "Left as it was.", transcript = missed(local, 2))
        task(asked, cloud).finish(output = "I left both.", transcript = cloud.askedRows("timed_out", "Red or blue?" to "unanswered") + cloud.msg("assistant", "I left both."))
        task(denied, cloud).finish(output = "Skipped.", transcript = cloud.heldRows("rm x", cloud.heldTerminal(FakeHermes.Held.Denied), "Skipped."))
        task(done).finish(output = "All fine.")
        until { says(done).startsWith("Finished") && says(denied).startsWith("Finished") && says(two).startsWith("You") && says(asked).startsWith("You") }; settle()
        assertEquals("You missed 2 approvals · Left as it was.", says(two)); assertEquals("You missed a question · I left both.", says(asked)); assertEquals("Finished · Skipped.", says(denied))
        assertTrue("above what finished, though that is newer", maxOf(top(two), top(asked)) < minOf(top(done), top(denied)))
        assertTrue(spoken(two), "Local" in spoken(two) && "Unread" in spoken(two)); assertTrue(spoken(asked), "Cloud" in spoken(asked))
        val sent = local.requests.count { it.method == "POST" }; row(two).performClick(); until { hasTag("composer") && hasTag("missedCard") }
        assertEquals("a tap only opens it", sent, local.requests.count { it.method == "POST" })
        back(); until { hasTag("row-${two.id}") && !says(two).startsWith("You") }; settle(); assertTrue("the other is still to be read", says(asked).startsWith("You"))
    }

    @Test fun aBrowserScriptThatRanOutIsSaidOnTheRow() {
        val s = chat("Status page"); show(); task(s).finish(output = "Left as it was.", transcript = local.heldRows("print(page_text())", local.heldBrowser(missed = true), "Left as it was.", tool = "browser_exec"))
        until { says(s).isNotEmpty() && !says(s).startsWith("Working") }; settle(); assertEquals("You missed an approval · Left as it was.", says(s))
    }

    private fun closed(old: UiHarness) { old.graph.runs.trackers.value.forEach { it.cancel() }; old.graph.runScope.cancel(); old.scope.cancel() }

    /** Mine ended well with the app closed; then another client asked the same words, and that one missed an approval. */
    @Test fun whatAnotherTaskInTheSameWordsMissedIsntSaidOfThisOne() {
        val s = chat("Disk space"); h = UiHarness(*both, timing = quick); val old = h
        until { old.graph.agents.value.size == 2 }; val run = task(s, text = "continue"); closed(old); run.finish(output = "All fine.")
        fun later(r: kotlinx.serialization.json.JsonObject, by: Int) = kotlinx.serialization.json.JsonObject(r + ("timestamp" to kotlinx.serialization.json.JsonPrimitive(System.currentTimeMillis() / 1000.0 + by)))
        with(local) { s.addMessage(later(msg("user", "continue"), 1800)); missed(local).forEach { s.addMessage(later(it, 1801)) } }
        show(restartOf = old); until { says(s).let { " · " in it && !it.startsWith("Working") } }; assertEquals("Finished · All fine.", says(s))
    }

    /** The same, but mine was so long that its own question is above what is read. */
    @Test fun norWhenItsOwnQuestionIsFurtherUp() {
        val s = chat("Disk space"); h = UiHarness(*both, timing = quick); val old = h
        until { old.graph.agents.value.size == 2 }; val run = task(s, text = "continue"); closed(old)
        val steps = with(local) { (1..55).flatMap { listOf(toolCallMsg("s$it", "terminal", "{\"command\": \"ls $it\"}"), toolResultMsg("s$it", "terminal", "ok")) } + msg("assistant", "All fine.") }
        run.finish(output = "All fine.", transcript = steps)
        fun later(r: kotlinx.serialization.json.JsonObject, by: Int) = kotlinx.serialization.json.JsonObject(r + ("timestamp" to kotlinx.serialization.json.JsonPrimitive(System.currentTimeMillis() / 1000.0 + by)))
        with(local) { s.addMessage(later(msg("user", "continue"), 1800)); missed(local).forEach { s.addMessage(later(it, 1801)) } }
        show(restartOf = old); until { says(s).let { " · " in it && !it.startsWith("Working") } }; assertEquals("Finished · All fine.", says(s))
    }

    /** It ran out and ended while the app was closed: known as soon as the app is back, without opening the chat, and still after the next start. */
    @Test fun whatWasMissedWhileTheAppWasClosedIsSaidAtTheNextStart() {
        val s = chat("Disk space"); h = UiHarness(*both, timing = quick); val old = h
        until { old.graph.agents.value.size == 2 }; val run = task(s); closed(old)
        run.finish(output = "Left as it was.", transcript = missed(local)); show(restartOf = old)
        until { says(s) == "You missed an approval · Left as it was." }
        fun stored() = h.folder.walk().first { it.name == "prefs.preferences_pb" }.readBytes().toString(Charsets.ISO_8859_1)
        until { "approvals" in stored() }; assertFalse("what was to run isn't kept", "rm -rf" in stored())
        // The next task says how it went itself.
        task(s, text = "again").finish(output = "All fine."); until { says(s) == "Finished · All fine." }
    }

    @Test @Config(qualifiers = NARROW) fun atTwiceTheTextWhatWasMissedIsReadableWhole() {
        val s = chat("Rotate the API keys of every service"); show(scale = 2f); task(s).finish(output = "Left as it was.", transcript = missed(local, 2)); until { says(s).startsWith("You missed") }; settle()
        val laid = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithTag("doing-${s.id}", useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(laid)
        val shown = laid.single(); assertTrue("cut after ${shown.getLineEnd(shown.lineCount - 1, visibleEnd = true)}", shown.lineCount == 2 && shown.getLineEnd(1, visibleEnd = true) >= "You missed 2 approvals".length)
    }

    @Test fun aStoppedTaskSaysSoAndOneMarkedByHandStaysInItsPlace() {
        val a = chat("First"); val b = chat("Second", ago = 5.0); val c = chat("Third", ago = 10.0); show()
        row(c).performTouchInput { longClick() }; until { has("Mark as unread") }; compose.onNodeWithText("Mark as unread").performClick(); settle()
        assertFalse(has("Now")); assertTrue(top(a) < top(b) && top(b) < top(c))
        task(b).finish(status = "cancelled"); until { says(b) == "Stopped" }; settle()
        assertTrue(top(b) < top(a) && top(a) < top(c))
    }

    /** How it ended is still known after the app was closed, and its words are never on the phone in the clear. */
    @Test fun howItEndedSurvivesARestartAndIsKeptEncrypted() {
        val s = chat("Disk space"); h = UiHarness(*both, timing = quick); val old = h
        until { old.graph.agents.value.size == 2 }; task(s).finish(output = "The marker line zebra.")
        fun stored() = old.folder.walk().first { it.name == "prefs.preferences_pb" }.readBytes().toString(Charsets.ISO_8859_1)
        until { "Finished" in stored() }; assertFalse("in the clear", "zebra" in stored())
        show(restartOf = old); until { says(s) == "Finished · The marker line zebra." }
        row(s).performClick(); until { hasTag("composer") && "Finished" !in stored() }; back(); until { hasTag("row-${s.id}") }; settle(); assertFalse(says(s).startsWith("Finished"))
    }

    // ---- "Mark as read" ----

    private fun notices(): Set<String?> = org.robolectric.Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java)).allNotifications.mapTo(HashSet()) { it.extras.getString(android.app.Notification.EXTRA_TITLE) }
    private fun mayPost() { org.robolectric.Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); app.talaria.notify.Notifier.channels(h.context) }
    private fun say(title: String, s: FakeHermes.Session, tag: String? = null, about: String? = null) = app.talaria.notify.Notifier.notice(h.context, app.talaria.notify.Notifier.CH_DONE, title, "x", "agent-0", s.id, tag = tag, about = about)
    private fun menu(s: FakeHermes.Session, item: String) { row(s).performTouchInput { longClick() }; until { has(item) }; compose.onNodeWithText(item).performClick(); settle() }
    private fun dot(s: FakeHermes.Session) = "Unread" in spoken(s)

    @Test fun markAsReadDoesWhatOpeningDoesAndNoMore() {
        val s = chat("Disk space", ago = 100.0); val other = chat("Notes", ago = 50.0); show(); mayPost()
        task(s).finish(output = "All good."); until { says(s) == "Finished · All good." && dot(s) && app.talaria.data.chatKey("agent-0", s.id) in h.graph.news.value.endings }; settle(1_500)
        say("Done · Disk space", s); say("Done beside a question", s, tag = app.talaria.notify.Notifier.ENDED); say("Done · Notes", other); say("Message not sent", s, tag = app.talaria.notify.Notifier.UNSENT)
        assertTrue(top(s) < top(other)); val asked = local.requests.size
        row(s).performTouchInput { longClick() }; until { has("Mark as read") }; assertFalse(has("Mark as unread")); compose.onNodeWithText("Mark as read").performClick(); settle(1_500)
        until { !dot(s) && !says(s).startsWith("Finished") }; until { h.graph.news.value.let { it.unread.isEmpty() && it.endings.isEmpty() } }
        assertEquals("its end is taken back, nothing else", setOf<String?>("Done · Notes", "Message not sent"), notices())
        settle(1_500); assertTrue("back in its own place", !has("Now") && hasTag("chatList") && hasTag("row-${s.id}")); assertEquals("only its message count is asked of the agent", listOf("GET /api/sessions/${s.id}"), local.requests.drop(asked).map { "${it.method} ${it.path}" })
        row(s).performTouchInput { longClick() }; until { has("Mark as unread") }; assertFalse(has("Mark as read"))
    }

    /** Read is read: the task ended in front of the list, which had counted its messages before; the list read again brings nothing back. */
    @Test fun markAsReadStaysWhenTheListIsReadAgain() {
        val s = chat("Disk space", ago = 100.0); show(); mayPost(); val run = task(s); pull()
        run.finish(output = "All good."); until { dot(s) && app.talaria.data.chatKey("agent-0", s.id) in h.graph.news.value.endings }; settle(1_500)
        until { h.graph.runs.trackers.value.isEmpty() }
        menu(s, "Mark as read"); until { !dot(s) }; Quiet.pass(1_000); settle(1_500); assertFalse(dot(s)); pull(); settle(1_500); assertFalse(dot(s))
    }

    /** What comes after that is news again, as after opening it. */
    @Test fun aLaterMessageFromElsewhereIsUnreadAgain() {
        val s = chat("Disk space", ago = 100.0); show(); mayPost(); task(s).finish(output = "All good."); until { dot(s) }; settle(1_500)
        until { h.graph.runs.trackers.value.isEmpty() }; pull(); assertTrue(dot(s))
        menu(s, "Mark as read"); until { !dot(s) }; Quiet.pass(700); settle(1_500)
        with(local) { s.messages += msg("user", "from the desktop"); s.messages += msg("assistant", "an answer") }; s.lastActive = System.currentTimeMillis() / 1000.0
        pull(); Quiet.pass(700); settle(1_500); assertTrue(dot(s))
    }

    /** An earlier task's end is read; the approval that waits meanwhile, its notice and its place are as they were. */
    @Test fun markAsReadLeavesWhatWaitsAlone() {
        val s = chat("Web server"); show(); mayPost(); val run = task(s); run.approval("a1", "rm -rf /srv/tmp", "Delete old files", timeoutS = 600)
        until { says(s).startsWith("Needs your approval") }; h.write { setUnread(app.talaria.data.chatKey("agent-0", s.id), true) }; until { dot(s) }
        // The end of another task of the chat, said beside it; and the answer to a Deny that didn't get through, which stands in the chat's own place.
        say("Its approval", s, tag = app.talaria.notify.Notifier.approvalTag("a1", 1), about = "x|a1|1"); say("Done beside it", s, tag = app.talaria.notify.Notifier.ENDED)
        menu(s, "Mark as read"); until { !dot(s) }
        assertEquals(setOf<String?>("Its approval"), notices()); assertTrue(says(s), says(s).startsWith("Needs your approval")); assertTrue(has("Now"))
        assertEquals(1, h.graph.runs.states.value.single { it.sessionId == s.id }.prompts.size)
        say("It isn't known whether it was denied", s); h.write { setUnread(app.talaria.data.chatKey("agent-0", s.id), true) }; until { dot(s) }
        menu(s, "Mark as read"); until { !dot(s) }; assertEquals(setOf<String?>("It isn't known whether it was denied"), notices())
    }

    /** #57: beside the list the chat stays open, unlike with "Mark as unread". */
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun markAsReadDoesntCloseTheChatBesideTheList() {
        val s = chat("Web server"); show(); row(s).performClick(); until { hasTag("composer") }; settle(); Quiet.pass(700) // opening it has been taken as read by then
        h.write { setUnread(app.talaria.data.chatKey("agent-0", s.id), true) }; until { dot(s) }
        menu(s, "Mark as read"); until { !dot(s) }; assertTrue(hasTag("composer")); assertTrue(nav.current is Screen.Chat)
    }

    @Test fun moreThanSixFoldBehindShowMore() {
        val all = (1..8).map { chat("Task $it") }; show(); all.forEach { task(it).finish(output = "Done $it") }
        until { compose.onAllNodes(hasTestTag("nowMore")).fetchSemanticsNodes().isNotEmpty() && has("Show 2 more") }
        compose.onNodeWithTag("nowMore").performClick(); settle(); assertFalse(hasTag("nowMore"))
        compose.onNodeWithTag("chatList").performTouchInput { swipeUp() }; settle(); all.forEach { if (!hasTag("row-${it.id}")) { compose.onNodeWithTag("chatList").performTouchInput { swipeDown() }; settle() }; assertTrue(hasTag("row-${it.id}")) }
    }

    // ---- rows never move under a finger ----

    @Test fun nothingMovesUnderAFinger() {
        val a = chat("First"); val b = chat("Second", ago = 5.0); val c = chat("Third", ago = 10.0); show()
        val before = listOf(a, b, c).map { top(it) }
        compose.onNodeWithTag("chatList").performTouchInput { down(0, Offset(centerX, centerY)) }
        task(c); until { says(c).startsWith("Working") }; settle(3_000)
        assertEquals("while it is down: what it says changes, where it is doesn't", before, listOf(a, b, c).map { top(it) })
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("chatList").performTouchInput { up(0) }; compose.mainClock.advanceTimeBy(300)
        assertEquals("nor just after", before, listOf(a, b, c).map { top(it) })
        compose.mainClock.autoAdvance = true; settle(1_500)
        assertTrue("then it goes to NOW", top(c) < top(a) && has("Now"))
    }

    /** The bar over the list brings room of its own along: that too waits for the finger. */
    @Test fun theBarDoesntPushTheRowsUnderAFinger() {
        val a = chat("First"); val away = chat("Elsewhere", cloud); show(); compose.onNodeWithTag("filter-Local").performClick(); settle()
        val before = top(a); compose.onNodeWithTag("chatList").performTouchInput { down(0, Offset(centerX, centerY)) }
        task(away, cloud); settle(3_000); assertEquals("it comes while the finger is down", before, top(a))
        compose.onNodeWithTag("chatList").performTouchInput { up(0) }; settle(1_500); assertTrue(hasTag("needsYouList")); assertTrue("then there is room for it", top(a) > before)
        compose.onNodeWithTag("chatList").performTouchInput { down(0, Offset(centerX, centerY)) }; val with = top(a)
        cloud.latestRun().finish(output = "Done"); until { h.graph.runs.quietStates.value.none { !it.synced } }; settle(3_000); assertEquals("nor when it goes", with, top(a))
        compose.onNodeWithTag("chatList").performTouchInput { up(0) }; settle(1_500); assertEquals(before, top(a))
    }

    // Nor does anything above them, or a row above, get taller: large text, where one word more takes one line more.

    @Test @Config(qualifiers = NARROW) fun aFailedJobFoundDoesntPushTheRowsUnderAFinger() {
        val a = chat("First"); local.addJob("aaaaaaaaaaa1", "Backup"); show(scale = 1.3f); until { jobReads(local) == 1 && jobReads(cloud) == 1 }; quiet()
        val before = top(a); finger("Today")
        failedJob("aaaaaaaaaaa2", "Report"); clock += 31 * 60_000; compose.runOnUiThread { h.graph.scope.launch { h.graph.failedJobs.look() } }
        until { jobReads(local) == 2 }; settle(3_000); assertEquals("found while the finger is down", before, top(a))
        lift(); until { has("1 failed") }; settle(); assertTrue("then it takes a line of its own: the test is about something", top(a) > before)
    }

    @Test @Config(qualifiers = NARROW) fun theAgentsLineDoesntPushTheRowsUnderAFinger() {
        val a = chat("First", cloud); val b = chat("Second", cloud, ago = 5.0); show(scale = 2f); compose.onNodeWithTag("filter-Cloud").performClick(); settle(1_500)
        fun line() = compose.onNodeWithTag("agentLine").getBoundsInRoot().let { it.bottom - it.top }
        val before = top(a); val low = line(); finger("Today"); task(b, cloud); settle(3_000); assertEquals(before, top(a))
        lift(); assertTrue(has("1 working")); assertTrue("it takes more lines", line() > low)
    }

    @Test @Config(qualifiers = NARROW) fun aBarOfTwoLinesDoesntPushTheRowsUnderAFinger() {
        val a = chat("First"); val one = chat("One", cloud); val two = chat("Two", cloud); show(scale = 2f); compose.onNodeWithTag("filter-Local").performClick(); settle(1_500)
        task(one, cloud); val asks = task(two, cloud); until { has("2 working") }; settle(1_500)
        val before = top(a); finger("Today"); asks.approval("a1", "systemctl restart nginx", "Restart nginx"); until { has("1 needs you") }; settle(3_000); assertEquals(before, top(a))
        lift(); assertTrue("then it has room for both lines", top(a) > before)
    }

    @Test @Config(qualifiers = NARROW) fun aRowThatHasMoreToSayDoesntPushTheNextUnderAFinger() {
        val a = chat("First"); val b = chat("Second", ago = 5.0); show(scale = 2f); task(a).approval("a1", "systemctl restart nginx", "Restart nginx"); until { says(a).startsWith("Needs") }; settle(1_500)
        val before = top(b); finger("Now"); local.reachable = false; local.dropAllConnections(); until { says(a) == "Needed your approval when last seen" }; settle(3_000); assertEquals(before, top(b))
        lift(); assertTrue("then it is as high as it needs", top(b) > before)
    }

    // A row left swiped open holds the list too, and for as long as it is left so: what needs the owner comes over it then.

    private fun soon(cond: () -> Boolean) { repeat(100) { if (cond()) return; until { true }; Thread.sleep(30); settle(100) }; assertTrue("in time", cond()) }
    private fun swipeOpen(s: FakeHermes.Session) { quiet(); row(s).performTouchInput { swipe(centerRight, centerLeft, durationMillis = 300) }; soon { hasTag("swipeArchive") }; settle(1_500) }

    @Test fun aTaskThatNeedsTheOwnerShowsOverARowLeftOpen() {
        val a = chat("First"); val b = chat("Second", ago = 5.0); val away = chat("Elsewhere", cloud); show(); compose.onNodeWithTag("filter-Local").performClick(); settle(1_500)
        swipeOpen(b); val before = listOf(a, b).map { top(it) }
        val run = task(away, cloud); settle(2_000); assertFalse("one that only works can wait", hasTag("needsYouList"))
        run.approval("a1", "systemctl restart nginx", "Restart nginx"); soon { hasTag("needsYouList") }
        assertTrue(has("1 needs you")); assertEquals("no row moves", before, listOf(a, b).map { top(it) }); assertTrue("the row stays open", hasTag("swipeArchive"))
        compose.onNodeWithTag("needsYouList").performClick(); until { hasTag("tasksTitle") }
    }
    @Test fun oneFarDownTheListToo() {
        val all = (0 until 25).map { chat("Chat $it", ago = it * 60.0) }; show(); swipeOpen(all[1]); val before = top(all[0])
        val seen = task(all[2]); seen.approval("a1", "ls", "List"); until { says(all[2]).startsWith("Needs") }; settle(2_000); assertFalse("its own row says so", hasTag("needsYouList"))
        task(all[20]).approval("a2", "ls", "List"); soon { hasTag("needsYouList") }; assertEquals(before, top(all[0]))
    }
    /** With a finger on the list nothing comes under it, open row or not. */
    @Test fun notWhileAFingerIsOnIt() {
        val a = chat("First"); val away = chat("Elsewhere", cloud); show(); compose.onNodeWithTag("filter-Local").performClick(); settle(1_500); swipeOpen(a)
        compose.onNodeWithTag("swipeArchive").performTouchInput { down(0, center) }
        task(away, cloud).approval("a1", "ls", "List"); until { h.graph.runs.states.value.any { it.prompts.isNotEmpty() } }; settle(2_000); assertFalse(hasTag("needsYouList"))
        compose.onNodeWithTag("swipeArchive").performTouchInput { cancel() }; soon { hasTag("needsYouList") }
    }

    /** Held, the list doesn't show the next page: it isn't asked for the one after that. */
    @Test fun aHeldListAsksForOnePageOnly() {
        val all = (0 until 150).map { chat("Chat $it", ago = it * 60.0) }; repeat(3) { chat("Old $it", cloud, ago = 100 * 86_400.0 + it) }; show(); quiet()
        fun pages() = local.requests.count { it.path == "/api/sessions" && it.query["offset"] != "0" }
        assertEquals(0, pages()); finger("Today"); compose.onNodeWithTag("chatList").performScrollToIndex(28)
        until { pages() == 1 }; repeat(6) { Thread.sleep(50); settle(500) }; assertEquals("while the finger is down", 1, pages())
        lift(); compose.onNodeWithTag("chatList").performScrollToIndex(36); until { hasTag("row-${all[36].id}") }
    }

    /** The button grows with an agent's long name: the last chat can still be scrolled clear of it. */
    @Test @Config(qualifiers = NARROW) fun theLastChatIsClearOfTheNewChatButton() {
        val all = (1..12).map { chat("Chat $it", ago = it.toDouble()) }; show("Homelab Agent" to local, "Cloud" to cloud, scale = 2f)
        compose.onNodeWithTag("filter-Homelab Agent").performClick(); settle(); assertTrue(has("New chat with Homelab Agent"))
        until { runCatching { compose.onNodeWithTag("chatList").performScrollToIndex(12) }.isSuccess }; settle() // once the chats are there to scroll to
        val last = row(all.last()).fetchSemanticsNode().boundsInRoot; val button = compose.onNodeWithTag("newChat").fetchSemanticsNode().boundsInRoot
        assertTrue("$last $button", last.height > 0 && last.bottom <= button.top)
    }

    @Test fun scrolledDownYourPlaceStays() {
        val all = (0 until 25).map { chat("Chat $it", ago = it.toDouble()) }; show()
        compose.onNodeWithTag("chatList").performTouchInput { swipeUp(startY = 900f, endY = 300f, durationMillis = 800) }; settle(2_000)
        val under = compose.onNodeWithTag("chatList").fetchSemanticsNode().boundsInRoot.top
        val seen = all.filter { hasTag("row-${it.id}") && row(it).fetchSemanticsNode().boundsInRoot.let { b -> b.bottom > under && b.height > 0 } }
        val first = seen.first(); val rest = seen.drop(1).take(4); val before = rest.map { top(it) }; assertTrue("scrolled: ${first.title}", first != all[0])
        // One from further down, and the very first one in view: both go up to NOW, and the others stay where they are.
        task(all.last()); task(first); until { h.graph.runs.quietStates.value.size == 2 }; settle(2_000)
        assertFalse("it went to the top", hasTag("row-${first.id}"))
        assertEquals("what was being read didn't move", before, rest.map { top(it) })
    }

    // ---- the bar ----

    @Test fun theBarComesBackWhenItsRowsArePassedOrFilteredAway() {
        val s = chat("Web server"); (1..25).forEach { chat("Chat $it", ago = it.toDouble()) }; chat("Cloud chat", cloud); show()
        task(s).approval("a1", "systemctl restart nginx", "Restart nginx"); until { says(s).startsWith("Needs your approval") }; settle()
        assertFalse("its row says it", hasTag("needsYouList"))
        compose.onNodeWithTag("filter-Cloud").performClick(); settle(); until { hasTag("needsYouList") }; assertTrue(has("1 needs you"))
        val bar = compose.onNodeWithTag("needsYouList").getBoundsInRoot(); val header = compose.onNodeWithText("Today").getBoundsInRoot(); assertTrue("it covers nothing at the top: $bar $header", bar.bottom <= header.top)
        compose.onNodeWithText("All").performClick(); settle(); until { !hasTag("needsYouList") }
        val somewhere = { compose.onNodeWithTag("chatList").fetchSemanticsNode().boundsInRoot }; val list = somewhere()
        compose.onNodeWithTag("chatList").performTouchInput { swipeUp() }; settle(); until { hasTag("needsYouList") }; assertEquals("over the list, which doesn't move", list, somewhere())
        repeat(6) { if (hasTag("needsYouList")) { compose.onNodeWithTag("chatList").performTouchInput { swipeDown(startY = 300f, endY = 1_200f) }; settle() } }; assertFalse(hasTag("needsYouList"))
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("Chat 3"); until { hasTag("needsYouList") }
        compose.onNodeWithTag("needsYouList").performClick(); until { hasTag("tasksTitle") }
    }

    // ---- 6. a scheduled job that failed (OUT-2) ----

    @Test fun aFailedJobShowsUntilScheduledIsOpened() {
        (1..15).forEach { chat("Chat $it", ago = it.toDouble()) }; failedJob("aaaaaaaaaaa1", "Backup"); cloud.addJob("bbbbbbbbbbb1", "Digest"); show()
        until { has("1 failed") && jobReads(cloud) == 1 }
        val said = compose.onNodeWithTag("openScheduled").fetchSemanticsNode().config
        assertEquals("heard: Scheduled, 1 failed", listOf("Scheduled", "1 failed"), said[SemanticsProperties.ContentDescription] + said[SemanticsProperties.Text].map { it.text })
        assertEquals("one look at each", listOf(1, 1), listOf(jobReads(local), jobReads(cloud)))
        clock += 29 * 60_000; pull(); compose.runOnUiThread { h.graph.returns.value += 1 }; quiet()
        assertEquals("not again within half an hour", listOf(1, 1), listOf(jobReads(local), jobReads(cloud)))
        failedJob("bbbbbbbbbbb2", "Report", cloud); clock += 60_000; pull(); until { jobReads(cloud) == 2 }; until { has("2 failed") }
        assertEquals(listOf(2, 2), listOf(jobReads(local), jobReads(cloud)))
        compose.onNodeWithTag("openScheduled").performClick(); until { hasTag("jobList") && has("Backup") }; settle(); back()
        until { hasTag("openScheduled") && !has("failed") } // seen
        // It fails again later: that is news.
        local.setJob("aaaaaaaaaaa1", buildJsonObject { put("last_run_at", "2026-12-22T06:00:00+00:00") }); clock += 31 * 60_000; pull(); until { has("1 failed") }
    }

    /** Back from Scheduled before the phone has saved that it was seen, with a failure at each agent: both count as seen. */
    @Test fun aFailedJobIsSeenAlsoWhenScheduledIsLeftAtOnce() {
        failedJob("aaaaaaaaaaa1", "Backup"); failedJob("bbbbbbbbbbb1", "Digest", cloud); var store: HeldStore? = null; show(store = { store = it }); until { has("2 failed") }; quiet()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); store!!.gate = gate
        compose.onNodeWithTag("openScheduled").performClick(); until { !hasTag("openScheduled") && store!!.held > 0 }; settle(200); back()
        store!!.gate = null; gate.complete(Unit)
        until { hasTag("openScheduled") && !has("failed") }
    }

    @Test fun aLookThatFailsSaysNothingAndNoneIsMadeWhileLocked() {
        failedJob("aaaaaaaaaaa1", "Backup"); failedJob("bbbbbbbbbbb1", "Digest", cloud); cloud.jobsStatus = 500; show(locked = true)
        until { h.graph.agents.value.size == 2 }; settle(3_000); assertEquals("nothing is asked behind the lock", listOf(0, 0), listOf(jobReads(local), jobReads(cloud)))
        compose.runOnUiThread { h.graph.locked.value = false }; until { hasTag("newChat") && jobReads(cloud) == 1 && has("1 failed") }; settle()
        assertFalse(has("couldn't")); assertEquals(listOf(1, 1), listOf(jobReads(local), jobReads(cloud)))
    }
}
