package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.chat.Playbook
import app.talaria.data.BoardPin
import app.talaria.data.Drafts
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 1.12.0 (#195, KEEP-2 steps 1 and 2): Saved, one screen for notes, answers from every agent, and questions to ask again. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi", application = TestApp::class)
class SavedUiTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var nav: Navigator
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    private val shown = mutableStateOf<Pair<UiHarness, Navigator>?>(null)
    @After fun tearDown() { local.close(); cloud.close() }

    private val day = BoardPin.DAY_MS
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun settle(ms: Long = 300) { compose.mainClock.advanceTimeBy(800); compose.quiet(ms) }
    private fun tapTag(t: String) { compose.onNodeWithTag(t).performClick(); settle(100) }
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; settle(100) }
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    private fun put(harness: UiHarness) { h = harness; nav = Navigator(Screen.List); shown.value = h to nav }
    private fun app(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local, "Cloud" to cloud), fontScale: Float = 1f, harness: UiHarness = UiHarness(*agents)) {
        put(harness)
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                shown.value!!.let { (h, nav) -> androidx.compose.runtime.key(h) { TalariaTheme { TalariaRoot(h.graph, nav = nav) } } }
            }
        }
        until { hasTag("newChat") }; settle()
    }
    private fun answer(agent: String, text: String, board: String = "Home", ageDays: Int = 0, days: Int? = null, session: String = "s1") =
        BoardPin(board = board, sessionId = session, turn = "t", text = text, savedAtMs = System.currentTimeMillis() - ageDays * day - 60_000, days = days).also { p -> apart { h.graph.pins.save(agent, p) } }
    private fun question(id: String, agent: String, name: String) =
        apart { h.graph.store.savePlaybook(Playbook(id, agent, name, listOf(Playbook.Part("Why is "), Playbook.Part("Plex", "Service", listOf("Plex", "Immich")), Playbook.Part(" slow?")))) }
    private fun openSaved() { compose.fromListMenu("Saved"); until { hasTag("collected") }; settle() }
    private fun openAnswers() { openSaved(); tapTag("savedTab-Answers"); until { hasTag("savedAnswers") } }
    private fun open(p: BoardPin) { tapTag("savedAnswer-${p.id}"); until { hasTag("savedAnswerView") } }
    private fun words(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    private fun top(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top
    private fun posts() = (local.requests + cloud.requests).count { it.method == "POST" }
    private fun saved(agent: String) = apart { h.graph.pins.cards(agent) }

    @Test fun threeTabsSayHowMuchIsInEach() {
        app()
        apart { h.graph.collected.addNote("one"); h.graph.collected.addNote("two") }
        answer("agent-0", "Backup is on the blue drive."); answer("agent-1", "Port list for web-1"); answer("agent-1", "Supplier prices")
        question("q1", "agent-0", "Slow service")
        openSaved(); until { words("savedTab-Answers").size == 2 && words("savedTab-Questions").size == 2 }
        assertEquals(listOf(listOf("Notes", "2"), listOf("Answers", "3"), listOf("Questions", "1")), listOf("Notes", "Answers", "Questions").map { words("savedTab-$it") })
        for (t in listOf("Notes", "Answers", "Questions")) {
            val n = compose.onNodeWithTag("savedTab-$t").assertHeightIsAtLeast(48.dp)
            chosen(n, t == "Notes"); assertEquals(Role.Tab, n.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        }
        assertEquals("side by side, as drawn", 1, listOf("Notes", "Answers", "Questions").map { top("savedTab-$it") }.distinct().size)
        assertTrue("Notes is as Collected was", hasTag("captureNote") && has("7 days left"))
        tapTag("savedTab-Answers"); assertFalse(hasTag("captureNote")); chosen(compose.onNodeWithTag("savedTab-Answers"), true)
        tapTag("savedTab-Notes"); assertTrue(has("7 days left"))
    }

    @Test fun answersOfAllAgentsDueFirstThenNewest() {
        app()
        val old = answer("agent-0", "What each VM is for", ageDays = 20)
        val due = answer("agent-1", "# Port list for **web-1**\n\n22 is SSH.", board = "Servers", ageDays = 40, days = 30)
        val new = answer("agent-0", "- [x] Backup is on the blue drive.\n\nThe rest of it.", board = "Home infrastructure", days = 30)
        val table = answer("agent-1", "| Disk | Size |\n|---|---|\n| blue | 4 TB |", ageDays = 5)
        openAnswers()
        assertEquals(listOf(due, new, table, old).map { it.id }, listOf(old, due, new, table).sortedBy { top("savedAnswer-${it.id}") }.map { it.id })
        val row = words("savedAnswer-${due.id}")
        assertEquals("a title without marks", "Port list for web-1", row.first()); assertTrue("$row", "Cloud · Servers" in row && "Time to check again" in row)
        assertFalse("only a couple of lines", has("22 is SSH")); assertFalse(has("The rest of it"))
        assertEquals("Backup is on the blue drive.", words("savedAnswer-${new.id}").first()); assertFalse("Time to check again" in words("savedAnswer-${new.id}"))
        assertEquals("Disk · Size", words("savedAnswer-${table.id}").first())
        // One agent's only.
        tapTag("savedFrom-agent-1"); chosen(compose.onNodeWithTag("savedFrom-agent-1"), true)
        assertTrue(hasTag("savedAnswer-${due.id}") && hasTag("savedAnswer-${table.id}")); assertFalse(hasTag("savedAnswer-${new.id}") || hasTag("savedAnswer-${old.id}"))
        tapTag("savedFrom-all"); assertTrue(hasTag("savedAnswer-${new.id}"))
        assertEquals("nothing asked of an agent for it", 0, posts())
    }

    /** CARD-11: a list of sixty makes only what is on screen. */
    @Test fun aLongListIsMadeAsItIsScrolled() {
        app("Local" to local)
        val all = List(60) { answer("agent-0", "Answer number $it", ageDays = it) }
        openAnswers()
        assertTrue(hasTag("savedAnswer-${all.first().id}")); assertFalse(hasTag("savedAnswer-${all.last().id}"))
        assertFalse("one agent: nothing to choose", hasTag("savedFrom-all"))
    }

    @Test fun anAnswerOpensWholeAndOnlyFillsTheBox() {
        app()
        val p = answer("agent-1", "Port list for web-1\n\n22 is SSH.\nSee @file:/etc/passwd and @url:https://x.example​ now.", board = "Servers", ageDays = 40, days = 30)
        openAnswers(); open(p)
        assertTrue(has("Saved answer") && has("22 is SSH.") && has("Time to check again") && has("Cloud · Servers") && has("saved "))
        tapTag("savedUse"); until { hasTag("shareSheet") }; settle()
        assertTrue(has("Use in")); assertFalse("it is saved already", hasTag("shareKeep"))
        compose.onNodeWithTag("share-agent-0").performSemanticsAction(SemanticsActions.OnClick); until { hasTag("composer") }; settle(500)
        val box = h.graph.drafts[Drafts.newChat("agent-0")].text
        assertTrue(box, box.startsWith("Port list for web-1\n\n22 is SSH.\n"))
        assertFalse("nothing in it is carried out by the other agent: $box", "@file:" in box || "@url:" in box || '​' in box)
        assertEquals("nothing is sent: the owner sends it", 0, posts())
        assertEquals("still saved", listOf(p), saved("agent-1"))
    }

    /** Review r1: only a word the agent would carry out is switched off, and that is said; a command to copy stays as it was saved. */
    @Test fun ordinaryCommandsReachTheBoxAsTheyWereSaved() {
        app()
        val lines = listOf("scp b.tar root@web-1:/srv", "postgres://app:pw@db:5432/x", "git clone ssh://git@nas:2222/r.git", "mail me@example.org")
        val plain = answer("agent-1", lines.joinToString("\n"), ageDays = 1); val both = answer("agent-1", lines.first() + "\nsee @file:/etc/passwd")
        openAnswers(); open(both); tapTag("savedUse"); until { hasTag("shareSheet") }; settle()
        assertTrue("it is said", has("They are switched off."))
        compose.onNodeWithTag("share-agent-0").performSemanticsAction(SemanticsActions.OnClick); until { hasTag("composer") }; settle(500)
        assertEquals(lines.first() + "\nsee @ file:/etc/passwd", h.graph.drafts[Drafts.newChat("agent-0")].text)
        back(); until { hasTag("newChat") }; openSaved(); until { hasTag("savedAnswers") }; open(plain); tapTag("savedUse"); until { hasTag("shareSheet") }; settle()
        assertFalse("nothing to switch off", has("switched off"))
        compose.onNodeWithTag("share-agent-1").performSemanticsAction(SemanticsActions.OnClick); until { hasTag("composer") }; settle(500)
        assertEquals(lines.joinToString("\n"), h.graph.drafts[Drafts.newChat("agent-1")].text); assertEquals(0, posts())
    }

    @Test fun itsChatOpensOverSavedAndBackIsWhereYouWere() {
        val s = with(cloud) { newSession("Web server").also { it.addMessage(msg("user", "Which ports?")); it.addMessage(msg("assistant", "Port 22 and 443.")) } }
        app()
        val p = answer("agent-1", "Port list for web-1", session = s.id)
        openAnswers(); open(p)
        tapTag("savedOpenChat"); until { has("Port 22 and 443.") }; settle()
        assertTrue((nav.current as Screen.Chat).isFor("agent-1", s.id))
        back(); until { hasTag("savedAnswerView") }; assertTrue(has("Port list for web-1"))
        back(); until { hasTag("savedAnswers") }; assertFalse(hasTag("savedAnswerView"))
        back(); until { hasTag("newChat") }
        assertEquals(0, posts())
    }

    // ---- 0.0.10 (KEEP-8) ----
    private fun dayOf(ms: Long) = java.time.format.DateTimeFormatter.ofPattern("d MMM").format(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()))
    @Test fun stillRightCountsItsDaysFromNowAndCanBeUndone() {
        app(); val p = answer("agent-0", "Backup is on the blue drive.", ageDays = 40, days = 30); val fresh = answer("agent-0", "Not due.", ageDays = 1, days = 30)
        openAnswers(); open(fresh); assertFalse("only on one that is due", hasTag("savedStillRight")); back(); until { hasTag("savedAnswers") }
        open(p); compose.onNodeWithTag("savedStillRight").assertHeightIsAtLeast(48.dp); tapTag("savedStillRight"); until { hasTag("toastAction") }; settle()
        val now = saved("agent-0").first(); assertEquals(p.copy(checkedAtMs = now.checkedAtMs), now); assertTrue(System.currentTimeMillis() - now.checkedAtMs!! in 0..60_000)
        assertTrue(has("Checked. Due again on ${dayOf(now.checkedAtMs!! + 30 * day)}") && has(" · checked ${dayOf(now.checkedAtMs!!)}")); assertFalse(has("Time to check again") || hasTag("savedStillRight"))
        compose.onNodeWithText("Undo").performClick(); until { hasTag("savedStillRight") }; settle(); assertEquals(p, saved("agent-0").first()); assertTrue(has("Time to check again")); assertFalse(has("checked ")); assertEquals(0, posts())
    }
    /** The open list waits for the next date, and that one counts from the check. */
    @Test fun aCheckedOneTurnsDueWhileTheListIsOpen() {
        app(); val p = BoardPin(board = "Home", sessionId = "s1", turn = "t", text = "Backup is on the blue drive.", savedAtMs = System.currentTimeMillis() - 40 * day, days = 30, checkedAtMs = System.currentTimeMillis() - 30 * day + 12_000)
        apart { h.graph.pins.save("agent-0", p) }; openAnswers(); until { hasTag("savedAnswer-${p.id}") }; assertFalse(has("Time to check again"))
        until(40_000) { compose.mainClock.advanceTimeBy(500); has("Time to check again") }
    }
    @Test fun anUndoThatCameTooLateSaysSo() {
        app(); val p = answer("agent-0", "Backup is on the blue drive.", ageDays = 40, days = 30); openAnswers(); open(p); tapTag("savedStillRight"); until { hasTag("toastAction") }; settle()
        apart { h.graph.pins.details("agent-0", p.id, "Router", 7) }; compose.onNodeWithText("Undo").performClick(); until { has("It has been changed since, so it stays as it is.") }; assertEquals("Router" to 7, saved("agent-0").single().let { it.board to it.days }); assertNotNull(saved("agent-0").single().checkedAtMs)
    }
    @Test fun aCheckThatFailsSaysSoAndChangesNothing() {
        app(); val p = answer("agent-0", "Backup is on the blue drive.", ageDays = 40, days = 30); openAnswers(); open(p); val f = File(h.folder, "pinboards").listFiles()!!.single(); val raw = f.readText(); File(f.path + ".tmp/in").mkdirs()
        tapTag("savedStillRight"); until { has("Couldn't save that change. Is the phone full?") }; assertEquals(raw, f.readText()); assertTrue(hasTag("savedStillRight") && has("Time to check again")); assertFalse(has("Checked."))
    }
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun theDaysAreNeverCut() {
        app(fontScale = 2f); val p = answer("agent-0", "Backup is on the blue drive.", board = "Home infrastructure in the cellar", ageDays = 400, days = 30); openAnswers(); open(p); reach("savedStillRight").performClick(); until { saved("agent-0").single().checkedAtMs != null }; settle()
        val line = compose.onNode(hasText(" · checked ", substring = true)).fetchSemanticsNode(); val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); line.config[SemanticsActions.GetTextLayoutResult].action!!(out)
        assertFalse("${line.boundsInRoot}", out.single().hasVisualOverflow); assertTrue(line.boundsInRoot.right <= 640)
    }

    @Test fun removingAsksFirst() {
        app()
        val p = answer("agent-0", "Backup is on the blue drive."); val other = answer("agent-1", "Port list for web-1")
        openAnswers(); open(p)
        tapTag("savedRemove"); until { has("Remove this saved answer?") }; settle()
        assertEquals("one tap removes nothing", listOf(p), saved("agent-0"))
        compose.onNodeWithText("Cancel").performClick(); settle(); assertEquals(listOf(p), saved("agent-0"))
        tapTag("savedRemove"); until { has("Remove this saved answer?") }; settle()
        compose.onNode(hasText("Remove") and hasAnyAncestor(isDialog())).performClick()
        until { hasTag("savedAnswers") && !hasTag("savedAnswer-${p.id}") }
        assertTrue(saved("agent-0").isEmpty()); assertEquals(listOf(other), saved("agent-1")); assertTrue(hasTag("savedAnswer-${other.id}"))
    }

    @Test fun aQuestionOpensItsFormWithItsOwnAgent() {
        app()
        question("q1", "agent-0", "Slow service"); question("q2", "agent-1", "Check the cloud")
        openSaved(); tapTag("savedTab-Questions"); until { hasTag("savedQuestion-q2") }
        assertTrue("newest first", top("savedQuestion-q2") < top("savedQuestion-q1")); assertTrue("Cloud" in words("savedQuestion-q2"))
        tapTag("savedQuestion-q2"); until { hasTag("playbook") }; settle()
        assertTrue(has("For Cloud") && has("Check the cloud"))
        compose.onNodeWithTag("reviewRequest").performScrollTo().performClick(); until { !hasTag("playbook") }; settle()
        assertEquals("Why is Plex slow?", h.graph.drafts[Drafts.newChat("agent-1")].text); assertEquals(0, posts())
        back(); until { hasTag("savedQuestions") }
    }

    @Test fun itOpensOnTheTabLastUsedAlsoAfterARestart() {
        app(); answer("agent-0", "Backup is on the blue drive.")
        openAnswers(); back(); until { hasTag("newChat") }
        openSaved(); until { hasTag("savedAnswers") }
        // The tile: Notes, ready to type; and that isn't the tab last used.
        back(); until { hasTag("newChat") }
        compose.runOnUiThread { h.graph.captureRequest.value = Any() }; until { hasTag("captureNote") }; settle()
        compose.onNodeWithTag("captureNote").assertIsFocused()
        until { apart { h.rawStore.savedTab.first() } == "Answers" }
        val again = UiHarness(restartOf = h)
        compose.runOnIdle { put(again) }; until { hasTag("newChat") }; settle()
        openSaved(); until { hasTag("savedAnswers") }
    }

    /** The tile tapped while an answer is open in Saved: a note can be typed at once. */
    @Test fun theTileTappedOverAnAnswerIsReadyForANote() {
        app(); val p = answer("agent-0", "Backup is on the blue drive.")
        openAnswers(); open(p)
        compose.runOnUiThread { h.graph.captureRequest.value = Any() }; until { hasTag("captureNote") }; settle()
        compose.onNodeWithTag("captureNote").assertIsFocused(); chosen(compose.onNodeWithTag("savedTab-Notes"), true)
        assertEquals("not a second one", 1, nav.stack.count { it is Screen.Collected })
    }

    @Test fun oneAgentsUnreadableFileHidesNothingElse() {
        app()
        val lost = answer("agent-1", "Port list for web-1")
        val file = File(h.folder, "pinboards").listFiles()!!.single(); file.writeText("damaged")
        val p = answer("agent-0", "Backup is on the blue drive.")
        question("q1", "agent-0", "Slow service")
        openAnswers()
        assertTrue(hasTag("savedAnswer-${p.id}")); assertFalse(hasTag("savedAnswer-${lost.id}"))
        assertTrue("it is said", has("Some answers saved from Cloud couldn't be read. They have been kept."))
        assertEquals("damaged", file.readText()); assertTrue("it may be the phone's key store, for a moment", hasTag("savedAgain"))
        tapTag("savedTab-Questions"); assertTrue(hasTag("savedQuestion-q1"))
    }

    /** Review r1: a copy, or a note, this version can't read is said and hides nothing; reading it again can't help, so that isn't offered. */
    @Test fun oneUnreadableRecordIsSaidAndHidesNothing() {
        var cipher: app.talaria.data.SecretCipher? = null
        app(harness = UiHarness("Local" to local, "Cloud" to cloud, wrapCipher = { c -> cipher = c; c }))
        fun damage(dir: String) { val f = File(h.folder, dir).listFiles()!!.single { it.isFile }; f.writeText(cipher!!.encrypt(cipher!!.decrypt(f.readText())!!.replaceFirst("[", "[{\"id\":\"later\",\"kind\":\"Voice\"},"))) }
        val p = answer("agent-0", "Backup is on the blue drive."); damage("pinboards")
        apart { h.graph.collected.addNote("Which fan fits") }; damage("collected")
        openSaved(); until { has("Which fan fits") }
        assertTrue("it is said", has("Some notes couldn't be read. They have been kept.")); assertEquals(listOf("Notes", "1"), words("savedTab-Notes"))
        compose.onNodeWithTag("captureNote").performTextInput("and a new one"); tapTag("captureSave"); until { words("savedTab-Notes") == listOf("Notes", "2") }
        tapTag("savedTab-Answers"); until { hasTag("savedAnswer-${p.id}") }
        assertTrue(has("Some answers saved from Local couldn't be read. They have been kept.")); assertFalse(hasTag("savedAgain"))
    }

    /** Review r1: a question whose agent isn't there (a write cut short, an older version's) is left out, and the others show. */
    @Test fun aQuestionWithoutItsAgentIsLeftOut() {
        var kept: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>? = null
        app(harness = UiHarness("Local" to local, "Cloud" to cloud, wrap = { d -> kept = d; d }))
        question("q1", "agent-0", "Slow service"); question("q2", "agent-1", "Check the cloud")
        val key = androidx.datastore.preferences.core.stringPreferencesKey("playbooks_v1")
        apart { kept!!.updateData { p -> p.toMutablePreferences().also { it[key] = it[key]!!.replace("agent-1", "agent-9") } } }
        openSaved(); tapTag("savedTab-Questions"); until { hasTag("savedQuestion-q1") }
        assertFalse(hasTag("savedQuestion-q2")); assertEquals(listOf("Questions", "1"), words("savedTab-Questions"))
    }

    @Test fun nothingOfItShowsBehindTheAppLock() {
        app(); val p = answer("agent-0", "Backup is on the blue drive.")
        openAnswers(); open(p); tapTag("savedRemove"); until { has("Remove this saved answer?") }; settle()
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle()
        assertFalse(has("blue drive") || has("Remove this saved answer?") || has("Saved answer"))
        back(); compose.runOnUiThread { h.graph.lock.unlocked() }; settle()
        assertTrue("Back on the lock screen closed nothing", hasTag("savedAnswerView"))
        // Nor a list of titles; and the tile waits for the unlock.
        compose.onNodeWithText("Cancel").performClick(); settle(); back(); until { hasTag("savedAnswers") }
        compose.runOnUiThread { h.graph.locked.value = true; h.graph.captureRequest.value = Any() }; settle()
        assertFalse(has("blue drive")); assertNotNull(h.graph.captureRequest.value)
        assertEquals(listOf(p), saved("agent-0"))
    }

    @Test fun aRemovedAgentsAnswersAndQuestionsGo() {
        app()
        val gone = answer("agent-1", "Port list for web-1"); val stays = answer("agent-0", "Backup is on the blue drive."); question("q1", "agent-1", "Check the cloud")
        openAnswers(); tapTag("savedFrom-agent-1"); open(gone)
        apart { h.graph.removeAgent("agent-1") }
        until { hasTag("savedAnswer-${stays.id}") }; settle(); assertFalse(has("Port list")); assertEquals(listOf("Answers", "1"), words("savedTab-Answers"))
        tapTag("savedTab-Questions"); assertTrue(has("No saved questions yet."))
    }

    @Test fun emptyTabsSayHowToFillThem() {
        app(); openSaved(); assertTrue(has("No notes yet."))
        tapTag("savedTab-Answers"); assertTrue(has("tap More, then Save answer")); tapTag("savedTab-Questions"); assertTrue(has("tap More, then Save this question"))
    }

    /** Scrolled a step at a time until all of it shows, or fails: performScrollTo never came to rest here, and took all the memory. */
    private fun reach(tag: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        val node = compose.onNodeWithTag(tag)
        repeat(40) {
            val n = node.fetchSemanticsNode(); if (n.boundsInRoot.height >= n.size.height) return node
            compose.onNode(hasScrollAction() and hasAnyDescendant(hasTestTag(tag))).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 300f) }; settle(20)
        }
        throw AssertionError("$tag can't be scrolled into view: ${node.fetchSemanticsNode().boundsInRoot}")
    }

    /** Everything can be reached and tapped on a small phone with the largest text. */
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun aSmallPhoneWithLargeText() {
        app(fontScale = 2f)
        val p = answer("agent-0", "Backup is on the blue drive. " + "More of it. ".repeat(80), board = "Home infrastructure in the cellar", ageDays = 400, days = 30)
        openAnswers()
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (t in listOf("savedTab-Notes", "savedTab-Answers", "savedTab-Questions", "savedAnswer-${p.id}")) {
            val b = compose.onNodeWithTag(t).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
            assertTrue("$t $b in $screen", b.left >= 0 && b.right <= screen.right && b.top >= 0 && b.bottom <= screen.bottom)
        }
        open(p)
        for (t in listOf("savedUse", "savedOpenChat", "savedRemove")) {
            val b = reach(t).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
            assertTrue("$t $b", b.right <= screen.right && b.bottom <= screen.bottom)
        }
    }

    /** Sideways with the keyboard up, the note and Save have the room; the tabs come back with it down. */
    @Test @Config(qualifiers = "w740dp-h360dp-land-xhdpi") fun sidewaysTheTabsStepAsideForTyping() {
        app(); openSaved(); assertTrue(hasTag("savedTab-Notes"))
        keyboard(380); until { !hasTag("savedTab-Notes") }
        val bottom = compose.onNodeWithTag("captureNote").fetchSemanticsNode().boundsInRoot
        assertTrue("$bottom", bottom.height > 0); compose.onNodeWithTag("captureNote").performTextInput("half a thought")
        keyboard(0); until { hasTag("savedTab-Notes") }; assertTrue(has("half a thought"))
    }
    private fun keyboard(bottom: Int) {
        val view = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        compose.runOnUiThread {
            val insets = androidx.core.view.WindowInsetsCompat.Builder().setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, bottom))
                .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), bottom > 0).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        compose.waitForIdle()
    }

    /** What is said on screen, by a screen reader, in notices, on tiles and shortcuts: one word for one place. */
    @Test fun noOldWordsAreLeft() {
        val old = Regex("\\b(?:[Cc]ollected|[Pp]inboards?|[Pp]laybooks?|[Rr]eusable|[Bb]oards?)\\b|\\bpins?\\b|\\b[Pp]in (?:to|answer)\\b|\\bOpen source chat\\b|\\bfaded card\\b")
        val said = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")
        val bad = File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> l.trim().let { !it.startsWith("*") && !it.startsWith("//") && !it.startsWith("/**") } }.flatMap { (n, l) ->
                said.findAll(l.replace(Regex("(?<![:\"])//.*| /\\*.*"), "")).map { it.groupValues[1] }
                    // A name the code uses for itself (a tag, a file, a key) has no space and no capital first. Get more's line is about
                    // pinning a chat to the top of the list, which is still called that.
                    .filter { w -> old.containsMatchIn(w.replace(Regex("\\$\\{[^}]*\\}?"), "")) && (' ' in w || w.first().isUpperCase()) && w != "Hold a chat to rename, pin or mark it unread" }.map { "${f.name}:${n + 1} $it" }
            }
        }.toList() + File("src/main/res/values/strings.xml").readLines().filter { "<string" in it && old.containsMatchIn(it) }
        assertEquals(emptyList<String>(), bad)
    }
}
