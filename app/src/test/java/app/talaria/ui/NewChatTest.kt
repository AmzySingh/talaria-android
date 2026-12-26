package app.talaria.ui

import app.talaria.run.send
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import app.talaria.data.Drafts
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import app.talaria.ui.agents.AgentStatus
import app.talaria.ui.agents.Reach
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** §5.3: a new chat opens ready to type, with the agent choice in sight. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class NewChatTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private var keyboardShown = 0
    private lateinit var h: UiHarness
    private val nav = Navigator(Screen.List)
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long = 700) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private val keyboard = object : SoftwareKeyboardController { override fun show() { keyboardShown++ }; override fun hide() {} }

    private fun start(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local, "Cloud" to cloud), fontScale: Float = 1f, wrap: (DataStore<Preferences>) -> DataStore<Preferences> = { it }) {
        h = UiHarness(*agents, wrap = wrap)
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard, LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph, nav) } }
        }
        until { hasTag("newChat") && h.graph.health.status.value.size == agents.size }
        settle()
    }
    private fun newChat() { compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; settle() }
    private fun chosen(i: Int) { compose.onNodeWithTag("choose-agent-$i").assertIsSelected(); compose.onNodeWithTag("choose-agent-${1 - i}").assertIsNotSelected() }
    private fun choose(i: Int) { compose.onNodeWithTag("choose-agent-$i").performClick(); settle() }
    private fun box(t: String) = compose.onNodeWithTag("composer").assertTextEquals(t)
    private fun type(t: String) = compose.onNodeWithTag("composer").performTextInput(t)
    private fun back() { compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; settle() }
    private fun filter(name: String) { compose.onNodeWithTag("filter-$name").performClick(); settle() }
    private fun draft(i: Int) = h.graph.drafts[Drafts.newChat("agent-$i")].text
    private fun setDraft(i: Int, t: String) = compose.runOnIdle { h.graph.drafts.setText(Drafts.newChat("agent-$i"), t) }

    // ---- which agent ----

    @Test fun theHomeFilterDecides() { start(); filter("Cloud"); newChat(); chosen(1); until { has("Cloud is ready") } }

    @Test fun theFilterBeatsAnotherAgentsUnsentTextAndTheLastUsed() {
        start(); setDraft(0, "waiting on local") // Local was also used last
        filter("Cloud"); newChat()
        chosen(1); box("")
        assertEquals("waiting on local", draft(0))
    }

    @Test fun onAllItIsTheLastUsed() { start(); newChat(); chosen(0) }

    @Test fun onAllAnUnsentNewChatStillWins() { start(); setDraft(1, "waiting on cloud"); newChat(); chosen(1); box("waiting on cloud") }

    @Test fun aFilterOnARemovedAgentCountsAsAll() {
        with(local) { newSession("A local chat") }
        start(); filter("Cloud")
        until { !has("A local chat") }
        h.write { removeAgent("agent-1") }
        until { h.graph.agents.value.size == 1 }
        until { has("A local chat") }
        newChat()
        until { has("Local is ready") }; assertFalse(hasTag("agentChoice")) // one agent: nothing to choose
    }

    @Test fun askOtherInsteadKeepsItsAgentWhateverTheFilter() {
        with(local) { newSession("A local chat").also { it.addMessage(msg("user", "Original")); it.addMessage(msg("assistant", "Reply")) } }
        start(); filter("Local")
        until { has("A local chat") }
        compose.onNodeWithText("A local chat").performClick(); until { has("Reply") }
        compose.onNodeWithTag("picker").performClick(); until { has("Ask Cloud instead") }
        compose.onNodeWithText("Ask Cloud instead").performClick(); until { hasTag("opinionOpen") }; settle(); compose.onNodeWithTag("opinionOpen").performClick(); until { has("Cloud is ready") }; settle()
        chosen(1); box("Original")
    }

    // ---- typed text follows the choice ----

    @Test fun textMovesAlongWhenTheOtherAgentHasNone() { start(); newChat(); type("hello"); choose(1); chosen(1); box("hello"); assertEquals("", draft(0)); choose(0); box("hello") }

    @Test fun anEmptyBoxShowsTheOtherAgentsText() { start(); setDraft(1, "for cloud"); filter("Local"); newChat(); box(""); choose(1); box("for cloud"); choose(0); box("for cloud"); assertEquals("", draft(1)) } // and then it's the only text, so it moves

    @Test fun twoTextsStayWithTheirOwnAgent() {
        start(); setDraft(0, "for local"); setDraft(1, "for cloud"); filter("Local"); newChat()
        box("for local"); choose(1); box("for cloud"); type("!"); choose(0); box("for local"); choose(1)
        assertTrue(draft(1).contains("for cloud") && draft(1).contains("!") && !draft(1).contains("local"))
        assertEquals("for local", draft(0))
        assertTrue(local.runs.isEmpty() && cloud.runs.isEmpty())
    }

    @Test fun neitherHasText() { start(); newChat(); choose(1); box(""); choose(0); box("") }

    @Test fun anOlderUnsentQuestionIsNotMixedIn() {
        start(); compose.runOnIdle { h.graph.drafts.setText(Drafts.newChat("agent-1", prefilled = true), "older question"); h.graph.drafts.setText(Drafts.newChat("agent-1"), "own text") }
        filter("Cloud"); newChat()
        box("own text")
        assertEquals("older question", h.graph.drafts[Drafts.newChat("agent-1", prefilled = true)].text)
    }

    @Test fun sendGoesToTheChosenAgentOnlyAndTheChipsGo() {
        start()
        h.write { updateAgent("agent-1") { it.copy(lastModel = "anthropic/claude-haiku-5-5", lastProvider = "openrouter", lastEffort = "high") } }
        until { h.graph.agents.value[1].lastEffort == "high" }
        newChat(); type("for the cloud"); choose(1)
        compose.onNodeWithTag("send").performClick()
        until { cloud.runs.isNotEmpty() }
        assertEquals("for the cloud", cloud.runs.values.single().input)
        assertTrue(local.runs.isEmpty() && local.requests.none { it.method == "POST" && it.path.startsWith("/api/sessions") })
        val lock = cloud.requests.first { it.path.endsWith("/model") }.json()
        assertEquals("anthropic/claude-haiku-5-5", lock["model"].str()) // the model follows the agent
        assertFalse("the level picked in another chat doesn't come along (WRITE-3)", "high" in lock["model_options"].toString())
        until { !hasTag("agentChoice") }
    }

    @Test fun thePillStaysInStep() {
        start(); newChat()
        compose.onNodeWithTag("picker").performClick(); until { hasTag("agent-agent-1") }
        until { h.graph.models.options.value["agent-0"] != null }; settle() // the list makes the sheet taller: the row moves
        compose.onNodeWithTag("agent-agent-1").performClick()
        until { compose.onAllNodes(hasTestTag("agent-agent-1") and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().isNotEmpty() }; settle()
        compose.onNodeWithText("Done").performClick(); settle()
        chosen(1)
        until { has("Cloud is ready") }
    }

    @Test fun anExistingChatHasNoChips() { with(local) { newSession("A local chat") }; start(); until { has("A local chat") }; compose.onNodeWithText("A local chat").performClick(); until { hasTag("composer") }; settle(); assertFalse(hasTag("agentChoice")) }

    @Test fun anUnreachableAgentSaysSoAndCanBePicked() {
        cloud.reachable = false
        start(); newChat()
        until { has("Unreachable") }
        choose(1); chosen(1)
    }

    // ---- ready to type ----

    @Test fun theKeyboardOpensOnceForANewChat() {
        start(); newChat()
        compose.onNodeWithTag("composer").assertIsFocused(); assertEquals(1, keyboardShown)
        compose.onNodeWithTag("picker").performClick(); until { hasTag("agent-agent-1") }
        compose.onNodeWithText("Done").performClick(); settle()
        compose.onNodeWithTag("composer").assertIsNotFocused(); assertEquals(1, keyboardShown) // not again after a sheet
        back(); newChat(); assertEquals(2, keyboardShown) // a new new chat
    }

    @Test fun notAgainWhenReturningToTheScreen() {
        start(); newChat(); assertEquals(1, keyboardShown)
        choose(1); assertEquals(1, keyboardShown) // nor when switching agent
        compose.runOnIdle { nav.push(Screen.AgentEdit("agent-0")) }; until { hasTag("fieldKey") }
        compose.runOnIdle { nav.pop() }; until { hasTag("composer") }; settle()
        assertEquals(1, keyboardShown); compose.onNodeWithTag("composer").assertIsNotFocused()
    }

    @Test fun notBehindTheLockScreen() {
        start()
        compose.runOnIdle { h.graph.locked.value = true; nav.push(Screen.Chat("agent-0", null)) }
        settle()
        assertEquals(0, keyboardShown)
        compose.runOnIdle { h.graph.locked.value = false }
        until { hasTag("composer") }; settle()
        assertEquals(0, keyboardShown); compose.onNodeWithTag("composer").assertIsNotFocused()
    }

    @Test fun anExistingChatDoesNotRaiseTheKeyboard() {
        with(local) { newSession("A local chat") }; start(); until { has("A local chat") }
        compose.onNodeWithText("A local chat").performClick(); until { hasTag("composer") }; settle()
        assertEquals(0, keyboardShown); compose.onNodeWithTag("composer").assertIsNotFocused()
    }

    // ---- fitting ----

    @Test @Config(qualifiers = "w360dp-h420dp-night-xhdpi") // about what is left with the keyboard up
    fun recentChatsNeverCoverTheChoiceOrTheBox() {
        val now = System.currentTimeMillis() / 1000.0
        repeat(4) { i -> local.newSession("Recent chat $i").lastActive = now - 60 * i - 60 }
        start("Homelab Agent" to local, "AtomGPU Agent" to cloud); newChat()
        compose.onRoot().captureRoboImage("../docs/screenshots/30-new-chat-keyboard.png")
        val empty = compose.onNodeWithTag("emptyState").fetchSemanticsNode()
        val chips = compose.onNodeWithTag("agentChoice").fetchSemanticsNode().boundsInRoot
        val boxB = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
        assertTrue("${empty.boundsInRoot} $chips $boxB", empty.boundsInRoot.bottom <= chips.top + 1 && chips.bottom <= boxB.top + 1)
        compose.onNodeWithTag("choose-agent-0").assertIsDisplayed(); compose.onNodeWithTag("composer").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun manyLongNamesScrollAndLargeTextStillFits() {
        val names = (1..6).map { "A rather long agent name $it" }
        start(*names.map { it to local }.toTypedArray(), fontScale = 1.6f)
        h.graph.agents.value
        setDraft(5, "last one"); newChat() // the chosen chip is the last: it scrolls into view
        compose.onNodeWithTag("choose-agent-5").assertIsSelected().assertIsDisplayed()
        // Its status may change between the drawing and the look at it: the chip then says the new one a frame later.
        until { compose.onNodeWithTag("choose-agent-5").fetchSemanticsNode().config.let { c -> (c[SemanticsProperties.Text].map { it.text } + c.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString() }.let { "A rather long agent name 6" in it && app.talaria.ui.agents.statusWord(h.graph.health.status.value["agent-5"]) in it } }
        compose.onRoot().captureRoboImage("../docs/screenshots/31-new-chat-large-text.png")
    }

    /** 0.0.3: "Online" is only heard; every other word about an agent is there to read, on its one line. */
    @Test fun everyStatusButOnlineCanBeSeenAndEachIsHeard() {
        val a = app.talaria.data.AgentConfig("agent-0", "Local", "http://100.64.0.7:8642", 0xFF5EEAD4); val b = a.copy(id = "agent-1", name = "Cloud")
        var how by androidx.compose.runtime.mutableStateOf<AgentStatus?>(null)
        compose.setContent { TalariaTheme { app.talaria.ui.chat.AgentChoice(listOf(a, b), listOfNotNull(how?.let { "agent-1" to it }).toMap() + ("agent-0" to AgentStatus(Reach.Online)), "agent-0") {} } }
        val all = listOf(null, AgentStatus(Reach.Online), AgentStatus(Reach.Online, rechecking = true), AgentStatus(Reach.Unreachable), AgentStatus(Reach.Unreachable, tailscaleOff = true), AgentStatus(Reach.KeyRejected), AgentStatus(Reach.KeyUnreadable), AgentStatus(Reach.Checking))
        val words = all.map { s -> how = s; settle()
            val word = app.talaria.ui.agents.reachLine(b, s).short; val c = compose.onNodeWithTag("choose-agent-1").fetchSemanticsNode().config
            val seen = c[SemanticsProperties.Text].map { it.text }; val heard = seen + c.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            assertEquals("$s: $seen", if (word == "Online") listOf("Cloud") else listOf("Cloud", word), seen); assertTrue("$s: $heard", heard.any { word in it })
            chosen(compose.onNodeWithTag("choose-agent-1"), false); chosen(compose.onNodeWithTag("choose-agent-0"), true); word }
        assertEquals(setOf("Online", "Checking…", "Unreachable", "Tailscale is off", "Key rejected", "Couldn't read the key on this phone"), words.toSet())
    }

    @Test fun theAgentsStandInTheMiddleOnOneLineWhileTheyFit() {
        start(); newChat(); until { has("Local is ready") }
        val (l, r) = (0..1).map { compose.onNodeWithTag("choose-agent-$it").getBoundsInRoot() }
        assertEquals("as much room on both sides", l.left.value, 390f - r.right.value, 1f); assertTrue("$l $r", l.left.value > 40f && l.right <= r.left)
        for (b in listOf(l, r)) assertEquals("one line, and a finger high", 48f, (b.bottom - b.top).value, 0.5f)
    }

    /** The wing over the question, both in the middle; it says nothing to a screen reader. */
    private fun wing() = compose.onNode(hasTestTag("wings") and hasAnyAncestor(hasTestTag("emptyState")), useUnmergedTree = true).fetchSemanticsNode()
    @Test fun theWelcomeStandsInTheMiddle() {
        chat(local, "Fleet review", 60); start(); newChat(); until { recents().size == 1 }
        val at = listOf(wing().boundsInRoot) + listOf("What shall we work on?", "Local is ready").map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot } + compose.onNodeWithTag("recent").fetchSemanticsNode().boundsInRoot
        at.zipWithNext().forEach { (a, b) -> assertTrue("$at", a.bottom <= b.top) }
        for (i in listOf(0, 1, 3)) assertEquals("$at", 390f, at[i].center.x, 2f)
        assertTrue(SemanticsProperties.HideFromAccessibility in wing().config)
        assertTrue("a finger high", at[3].height >= 96f && at[3].width < 700f)
    }
    @Test @Config(qualifiers = "w360dp-h340dp-night-xhdpi") fun withTheKeyboardUpTheWingGoesFirst() {
        chat(local, "Fleet review", 60); start(); newChat(); until { recents().size == 1 }
        assertFalse("no room for it", wing().layoutInfo.isPlaced)
        compose.onNodeWithText("What shall we work on?").assertIsDisplayed(); compose.onNodeWithTag("recent").performScrollTo().assertIsDisplayed()
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun atTwiceTheTextAllOfTheWelcomeCanBeReached() = reachesAll()
    @Test @Config(qualifiers = "w740dp-h360dp-land-night-xhdpi") fun sidewaysToo() = reachesAll()
    private fun reachesAll() {
        cloud.reachable = false; chat(cloud, "Move the photo backup to the new network drive", 60)
        start(fontScale = 2f); until { h.graph.health.status.value["agent-1"]?.reach == Reach.Unreachable }; newChat(); choose(1); until { has("Can't reach Cloud.") }
        val room = compose.onNodeWithTag("emptyState").fetchSemanticsNode().boundsInRoot; val choice = compose.onNodeWithTag("agentChoice").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("$room $choice", room.bottom <= choice.top + 1); compose.onNodeWithTag("composer").assertIsDisplayed()
        fun fix() = compose.onNodeWithTag("reachFix").fetchSemanticsNode().let { n -> n.boundsInRoot.height to n.size.height }
        repeat(6) { if (fix().first < fix().second * 0.8f) { compose.onRoot().performTouchInput { swipe(Offset(centerX, room.bottom - 4), Offset(centerX, room.top + 4), 300) }; settle(1_000) } }
        assertTrue("the button can be reached: ${fix()} in $room", fix().first >= fix().second * 0.8f)
    }

    // ---- pick up where you left off ----

    private val now = System.currentTimeMillis() / 1000.0
    private fun chat(f: FakeHermes, title: String, ago: Int) = f.newSession(title).also { it.lastActive = now - ago }
    private fun recents() = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("recent row") { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith("recent-") == true })
        .fetchSemanticsNodes().map { n -> n.config[SemanticsProperties.Text].map { it.text }.let { assertEquals("Carry on", it[0]); it[1] } }

    @Test fun carryOnIsTheChosenAgentsLatestChat() {
        chat(local, "L old", 400); chat(local, "L newest", 60); chat(local, "L pinned but older", 300).pinned = true; chat(local, "L second", 120); chat(cloud, "C only", 90)
        start(); newChat(); until { recents().isNotEmpty() } // its list may still be on its way
        assertEquals(listOf("L newest"), recents())
        compose.onRoot().captureRoboImage("../docs/screenshots/32-pick-up.png")
        choose(1); until { recents() == listOf("C only") }
        choose(0); assertEquals(listOf("L newest"), recents())
    }
    /** An agent chosen before its list is in shows none yet, and then its own, by itself. */
    @Test fun theyComeWhenItsListDoes() {
        chat(local, "L only", 60); chat(cloud, "C only", 90); cloud.listDelayMs = 3_000
        start(); newChat(); choose(1); assertEquals(emptyList<String>(), recents())
        until { recents() == listOf("C only") }
    }

    @Test fun archivedDeletedAndHiddenChatsAreLeftOut() {
        val a = chat(local, "Archived here", 60); val d = chat(local, "Deleted here", 70); chat(local, "Kept", 80)
        start(); until { hasTag("row-${a.id}") }
        compose.onNodeWithTag("row-${a.id}").performTouchInput { longClick() }; until { has("Rename") }; compose.onNodeWithText("Archive").performClick(); until { a.archived }
        compose.onNodeWithTag("row-${d.id}").performTouchInput { longClick() }; until { has("Rename") }; compose.onNodeWithText("Delete…").performClick(); until { has("Delete this chat?") }
        compose.onNodeWithText("Delete").performClick(); until { !local.sessions.containsKey(d.id) }; until { !hasTag("row-${d.id}") }
        newChat()
        assertEquals(listOf("Kept"), recents())
    }

    @Test fun openingOneSendsNothingAndKeepsTheUnsentText() {
        val s = chat(local, "Earlier chat", 60)
        start(); newChat(); type("half a thought")
        until { hasTag("recent-${s.id}") } // its list may still be on its way
        compose.onNodeWithTag("recent-${s.id}").performClick(); until { compose.onAllNodes(hasTestTag("emptyState")).fetchSemanticsNodes().isEmpty() && hasTag("composer") }; settle()
        box(""); assertTrue(local.runs.isEmpty() && local.steers.isEmpty())
        assertEquals("half a thought", draft(0))
        back(); newChat(); box("half a thought")
    }

    @Test fun noneIsJustTheQuestion() { start(); newChat(); assertFalse(hasTag("recent")); assertTrue(has("What shall we work on?")) }

    @Test fun theyCostNoRequests() {
        repeat(3) { chat(local, "Chat $it", 60 + it) }
        local.healthDelayMs = 400; start()
        // The start asks too, and can be slow. The list alone makes an agent "ready", so that isn't the end of its check.
        fun asked(path: String) = local.requests.any { it.path == path }
        until { asked("/v1/capabilities") && asked("/api/jobs") }
        do { val n = local.requests.size; Thread.sleep(300); until { true }; settle(500) } while (local.requests.size != n)
        val before = local.requests.size
        newChat(); settle(1500)
        val extra = local.requests.drop(before).map { it.path }
        assertTrue(extra.toString(), extra.all { it == "/api/model/options" || it == "/v1/skills" }) // what a new chat always asked for
    }

    @Test fun offlineTheyComeFromThePhone() {
        val s = with(local) { chat(local, "Saved chat", 60).also { it.addMessage(msg("user", "q")); it.addMessage(msg("assistant", "saved reply")); it.lastActive = now - 60 } }
        start(); until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { has("saved reply") }; back()
        local.reachable = false; local.dropAllConnections()
        newChat(); assertEquals(listOf("Saved chat"), recents())
        compose.onNodeWithTag("recent-${s.id}").performClick(); until(15_000) { has("saved reply") && hasTag("savedPill") }
    }

    @Test fun aRunningTaskIsMarkedAndTitlesArePlain() {
        val s = chat(local, "A \u202Etitle\nover lines " + "long ".repeat(80), 60)
        start(); h.graph.runs.send(h.graph.agents.value[0], s.id, "go", app.talaria.run.ModelChoice(null, null, null))
        until { local.runs.isNotEmpty() }; newChat()
        until { has("Working · 0 steps") }
        val t = recents().single(); assertFalse('\u202E' in t || '\n' in t); assertTrue(t.length <= 200)
        local.runs.values.single().finish(output = "ok"); until { !has("Working ·") }
    }

    @Test fun oneThatWaitsForTheOwnerSaysSo() {
        val s = chat(local, "Web server", 60)
        start(); h.graph.runs.send(h.graph.agents.value[0], s.id, "go", app.talaria.run.ModelChoice(null, null, null)); until { local.runs.isNotEmpty() }
        local.runs.values.single().approval("a1", "systemctl restart nginx", "Restart nginx"); newChat()
        until { hasTag("recent-${s.id}") && compose.onNodeWithTag("recent-${s.id}").fetchSemanticsNode().config[SemanticsProperties.Text].any { it.text.startsWith("Needs your approval") } }
    }

    @Test fun theLockHidesThem() {
        chat(local, "Private title", 60); start(); newChat(); until { has("Private title") }
        compose.runOnIdle { h.graph.locked.value = true }; settle(); assertFalse(has("Private title"))
    }

    // ---- adding another agent ----

    private fun field(tag: String) = compose.onNode(hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))))
    /** The Address field opens with "https://" already typed in it, and typing lands in front of that: clear it first. */
    private fun fill(tag: String, v: String) { field(tag).performTextClearance(); field(tag).performTextInput(v) }

    /** Storage whose news reaches the screens late, as on a busy phone: a fresh read still gets what is saved. */
    private class Late(private val inner: DataStore<Preferences>) : DataStore<Preferences> {
        @Volatile var late = false
        override val data = inner.data.onEach { if (late) kotlinx.coroutines.delay(600) }
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = inner.updateData(transform)
    }

    @Test fun addingAnotherAgentKeepsTheLastUsedOneForTheNextNewChat() {
        var late: Late? = null
        start("Local" to local, wrap = { Late(it).also { s -> late = s } }) // one agent, and it is the one used last
        compose.runOnIdle { nav.push(Screen.AgentEdit(null)) }; until { hasTag("fieldUrl") }
        fill("fieldName", "Cloud"); fill("fieldUrl", cloud.baseUrl); fill("fieldKey", cloud.apiKey); settle()
        late!!.late = true
        compose.onNodeWithTag("saveAgent").performClick()
        until { h.graph.agents.value.size == 2 }; until { hasTag("newChat") }; settle()
        assertEquals("agent-0", runBlocking { h.graph.store.lastAgentId.first() }) // adding one does not make it the one used last
        newChat(); compose.onNodeWithTag("choose-agent-0").assertIsSelected()
    }

    @Test fun theFirstAgentAddedBecomesTheOneUsedLast() {
        h = UiHarness(); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("firstRunStart") }; compose.onNodeWithTag("firstRunStart").performClick(); until { hasTag("fieldUrl") }
        fill("fieldName", "Local"); fill("fieldUrl", local.baseUrl); fill("fieldKey", local.apiKey); settle()
        compose.onNodeWithTag("saveAgent").performClick()
        until { h.graph.agents.value.size == 1 }
        until { runBlocking { h.graph.store.lastAgentId.first() } == h.graph.agents.value.single().id } // the only one saved becomes the one used last
        assertEquals("nothing was sent to it", emptyMap<String, Int>(), runBlocking { h.graph.store.agentUses.first() })
    }
}
