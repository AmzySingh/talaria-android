package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import app.talaria.attach.Attached
import app.talaria.chat.ChatModel
import app.talaria.data.Addition
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.send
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * 0.0.5: what the newest reply suggests to type next, faint in the empty box. It only ever fills the box: nothing here may send, or touch a word of
 * the owner's. (How it is read from the reply: `NextWordsTest`; that nothing jumps as it comes: `EndOfReplyTest`.)
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class SuggestionTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private val words = "Most of it is old build images."
    private val says = "Remove the old images"
    private val long = "Remove the images older than October, but keep the two test-runner ones"
    private fun reply(next: String = says, before: String = words, vararg more: String) = "$before\n\n```talaria-card\n${more.joinToString("") { "$it\n" }}next: $next\n```"

    private lateinit var h: UiHarness
    private lateinit var sid: String
    private val nav = Navigator(Screen.List)
    private var keyboardShown = 0
    private val keyboard = object : androidx.compose.ui.platform.SoftwareKeyboardController { override fun show() { keyboardShown++ }; override fun hide() {} }
    private val shown = mutableStateOf<UiHarness?>(null)
    private val model get() = h.graph.runs.shownBy(chatKey("agent-0", sid)).filterIsInstance<ChatModel>().first()

    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun passes(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end } }
    private fun still() { compose.mainClock.advanceTimeBy(300); compose.waitForIdle(); passes(300); compose.waitForIdle() }
    private fun onMain(f: () -> Unit) { compose.runOnUiThread(f); compose.waitForIdle() }
    private fun nodes(m: SemanticsMatcher): List<SemanticsNode> = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    private fun hasTag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    private fun rect(m: SemanticsMatcher) = nodes(m).single().boundsInRoot
    private fun inputs() = local.runs.values.map { it.input }
    private fun draft() = h.graph.drafts[chatKey("agent-0", sid)].text
    private fun field() = compose.onNodeWithTag("composer").fetchSemanticsNode().config
    private fun box() = field()[SemanticsProperties.EditableText].text
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.waitForIdle() }
    /** The words that are suggested now. */
    private val offered: String? get() {
        val now = nodes(hasTestTag("useSuggestion") or hasTestTag("suggestion") or hasTestTag("composerPlaceholder")).associateBy { it.config[SemanticsProperties.TestTag] } // all from one moment
        val label = now["useSuggestion"]?.config?.get(SemanticsProperties.ContentDescription)?.single()?.removePrefix("Suggestion: ")
        assertEquals("the words and the label come and go together", label != null, "suggestion" in now); assertTrue("never with the usual hint", label == null || "composerPlaceholder" !in now); return label
    }
    private fun nothingWent() { passes(2500); assertEquals("nothing was sent", emptyList<String>(), inputs()) }
    private fun switchTo(suggest: Boolean, cards: Boolean = false) { h.write { updateSettings { it.copy(suggestNext = suggest, answerCards = cards) } }; until { h.graph.suggestNext.value == suggest && h.graph.answerCards.value == cards }; compose.waitForIdle() }

    private fun start(on: Boolean = true, cards: Boolean = false, scale: Float = 1f) {
        h = UiHarness("Local" to local, timing = app.talaria.run.Timing(undoMs = 1500, answerGapsMs = listOf(100, 200, 400), endedGapsMs = listOf(100))); if (on || cards) switchTo(on, cards); shown.value = h
        compose.setContent { shown.value?.let { now -> key(now) { CompositionLocalProvider(androidx.compose.ui.platform.LocalSoftwareKeyboardController provides keyboard, LocalDensity provides Density(LocalDensity.current.density, scale)) { TalariaTheme { TalariaRoot(now.graph, nav = nav) } } } } }
    }
    private fun open(answer: String = reply(), on: Boolean = true, cards: Boolean = false, scale: Float = 1f) {
        sid = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Why is it full?")); it.addMessage(msg("assistant", answer)) } }.id
        start(on, cards, scale); until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has(words) && hasTag("composer") }; still()
    }
    private fun ask(text: String = "check it"): FakeHermes.Run { val n = local.runs.size; type(text); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n && h.graph.runs.trackers.value.any { it.state.value.runId != null } }; return local.latestRun() }

    // ---- Space, and the label ----

    @Test fun spacePutsTheWordsInTheBoxAndSendsNothing() {
        open(); assertEquals(says, offered); assertEquals("not typed", "", box()); assertEquals("nor stored", "", draft())
        type(" "); assertEquals(says, box()); assertEquals(says, draft()); assertEquals("the cursor is at the end", TextRange(says.length), field()[SemanticsProperties.TextSelectionRange]); assertEquals(null, offered)
        nothingWent()
        type(" now"); assertEquals("it goes on from there", "$says now", box()); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }; passes(500); assertEquals(listOf("$says now"), inputs())
    }
    @Test fun aRealKeyboardsSpaceDoesTheSame() {
        open(); compose.onNodeWithTag("composer").performClick(); compose.onNodeWithTag("composer").performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Spacebar) }; compose.waitForIdle()
        assertEquals(says, box()); assertEquals(TextRange(says.length), field()[SemanticsProperties.TextSelectionRange]); nothingWent()
    }
    @Test fun aSecondSpaceIsOnlyASpace() { open(); type(" "); type(" "); assertEquals("$says ", box()); nothingWent() }
    @Test fun twoSpacesAtOnceAreTheOwners() { open(); type("  "); assertEquals("  ", box()); assertEquals(null, offered) }
    @Test fun theLabelDoesTheSameAndOpensTheKeyboard() {
        open(); val r = rect(hasTestTag("useSuggestion")); assertTrue("48 dp: $r", r.height >= 96f && r.width >= 96f)
        rested(); keyboardShown = 0; tapLabel(); compose.waitForIdle(); assertEquals(says, box()); assertEquals(says, draft()); assertTrue("it asks for the keyboard", keyboardShown > 0)
        assertEquals("ready to go on", true, field()[SemanticsProperties.Focused]); assertEquals(TextRange(says.length), field()[SemanticsProperties.TextSelectionRange]); nothingWent()
    }
    private fun tapLabel() = compose.onNodeWithTag("useSuggestion", useUnmergedTree = true).performTouchInput { down(center); advanceEventTime(40); up() }
    /** Longer than the moment a label that has just come up takes no tap. */
    private fun rested() { compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle() }
    private fun frames(n: Int) = repeat(n) { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }
    /** It comes up by itself with the clock held: the very first frame it is there. */
    private fun comesUp() {
        open(on = false); compose.mainClock.autoAdvance = false; h.write { updateSettings { it.copy(suggestNext = true) } }
        val from = System.currentTimeMillis(); while (!hasTag("useSuggestion")) { assertTrue("it never came", System.currentTimeMillis() - from < 10_000); frames(1); Thread.sleep(2) }
    }
    /** The finger was on its way to the empty box: that is what it finds. */
    @Test fun aLabelThatJustCameUpTakesNoTap() {
        comesUp(); tapLabel(); frames(5); assertEquals("not used", "", box()); assertEquals("", draft()); assertEquals("still offered", says, offered); assertEquals("the tap was the box's", true, field()[SemanticsProperties.Focused])
        compose.mainClock.advanceTimeBy(1_000); frames(2); tapLabel(); frames(5); assertEquals("a moment later it works", says, box()); compose.mainClock.autoAdvance = true; nothingWent()
    }
    @Test fun spaceIsNotPaused() { comesUp(); type(" "); frames(2); assertEquals(says, box()); compose.mainClock.autoAdvance = true; nothingWent() }
    @Test fun norIsALabelTheOwnerBroughtBack() {
        open(); rested(); type("r"); compose.mainClock.autoAdvance = false; compose.onNodeWithTag("composer").performTextClearance(); frames(3); assertEquals(says, offered); tapLabel(); frames(5); assertEquals(says, box()); compose.mainClock.autoAdvance = true
    }
    /** As long as one can be, in letters of two: used, it brings up no other control. */
    @Test fun theLongestBringsUpNoLargerWritingSpace() {
        val most = "Ok thanks " + "👍".repeat(35); open(reply(next = most)); assertEquals(most, offered); type(" "); assertEquals(most, box()); assertFalse("no larger writing space", hasTag("expand")); type("a"); assertTrue("one letter more has it, as always", hasTag("expand"))
    }
    @Test fun oneLetterMoreIsNotSuggested() { open(reply(next = "Ok, thanks " + "👍".repeat(35))); assertEquals(null, offered); assertFalse(has("next:") || has("talaria-card")) }
    @Test fun theLabelTappedTwiceDoesItOnce() { open(); twoTapsAtOnce(compose.onNodeWithTag("useSuggestion", useUnmergedTree = true)); assertEquals(says, box()); nothingWent() }

    // ---- the owner's own words ----

    @Test fun anyOtherKeyStandsAndTheSuggestionGoes() {
        open(); for (own in listOf("r", "\n", ".", " hello from voice typing", " swiped", " ", "Remove")) { type(own); assertEquals(own, box()); assertEquals(own, draft()); assertEquals(null, offered)
            compose.onNodeWithTag("composer").performTextClearance(); compose.waitForIdle(); assertEquals("the box is empty again: so is it", says, offered); assertEquals("", draft()) }
        nothingWent()
    }
    @Test fun wordsInTheBoxAreNeverReplaced() {
        open("Hello. $words"); type("half a thought"); with(local) { sessions[sid]!!.let { it.addMessage(msg("user", "From my computer")); it.addMessage(msg("assistant", reply(before = "Another one."))) } }
        onMain { model.refreshLatest() }; until { has("Another one.") }; still(); assertEquals(null, offered); assertEquals("half a thought", box())
        onMain { assertFalse("nor by a tap that was on its way", model.useSuggestion(says)) }; assertEquals("half a thought", draft())
        type(" "); assertEquals("half a thought ", box()); compose.onNodeWithTag("composer").performTextClearance(); compose.waitForIdle(); assertEquals(says, offered)
    }
    @Test fun whatVoiceTypingBringsIsTheOwners() { open(); onMain { model.addSpoken(null, " and the logs") }; assertEquals("and the logs", box().trim()); assertEquals(null, offered); nothingWent() }

    // ---- each condition alone ----

    @Test fun offNothingIsDifferent() {
        open(on = false); assertEquals(null, offered); assertTrue(hasTag("composerPlaceholder")); assertFalse("the line shows nowhere", has("next:") || has("talaria-card") || has(says)); onMain { assertFalse(model.useSuggestion(says)) }
        type(" "); assertEquals(" ", box()); compose.onNodeWithTag("composer").performTextClearance(); ask(); assertEquals("byte for byte", app.talaria.run.FormattingNote.TEXT, note())
    }
    private fun note() = (local.requests("POST", "/v1/runs").last { it.path == "/v1/runs" }.json()["instructions"] as kotlinx.serialization.json.JsonPrimitive).content
    @Test fun onAgentsAreAskedForIt() { open(); ask(); assertEquals(app.talaria.run.FormattingNote.text(false, true), note()) }
    @Test fun turnedOffAgainOldRepliesHaveNone() { open(); assertEquals(says, offered); switchTo(false); until { offered == null }; assertTrue(hasTag("composerPlaceholder")); assertFalse(has("next:") || has("talaria-card")); type(" "); assertEquals(" ", box()) }

    /** One after the other, each alone. */
    @Test fun nothingElseMayWaitOrBeInTheBox() {
        open(); assertEquals(says, offered); val key = chatKey("agent-0", sid); fun box(f: (app.talaria.data.ChatDraft) -> app.talaria.data.ChatDraft) = h.graph.drafts.update(key, f)
        fun off(why: String, set: () -> Unit, back: () -> Unit) { onMain(set); compose.waitForIdle(); assertEquals(why, null, offered); onMain { assertFalse("$why, tapped", model.useSuggestion(says)) }; onMain(back); compose.waitForIdle(); assertEquals("after: $why", says, offered) }
        off("a file", { box { it.copy(files = listOf(Attached("a".repeat(32), "n.txt", Attached.Kind.Text, 4))) } }, { box { it.copy(files = emptyList()) } })
        off("words that didn't reach the task", { model.undelivered = "And the logs" }, { model.undelivered = null })
        off("words kept back", { model.heldBack = "And the logs" }, { model.heldBack = null })
        off("words that may have been added", { box { it.copy(additions = listOf(Addition("a1", "And the logs", "gone", "Why is it full?", 1))) } }, { box { it.copy(additions = emptyList()) } })
        off("what to do after a Deny", { model.deniedFollowUp = "p1" to 1 }, { model.deniedFollowUp = null })
        assertEquals("", draft()); nothingWent()
    }
    /** Its first moment: nothing of it is in the box yet. */
    @Test fun notWhileAFileIsStillBeingRead() {
        open(); val gate = kotlinx.coroutines.CompletableDeferred<ByteArray?>(); onMain { h.graph.importer.addKept(chatKey("agent-0", sid)) { gate.await() } }; assertEquals(1, model.attaching); assertTrue("nothing in the box yet", model.files.isEmpty())
        assertEquals(null, offered); onMain { assertFalse(model.useSuggestion(says)) }; type(" "); assertEquals(" ", box()); compose.onNodeWithTag("composer").performTextClearance()
        gate.complete(null); until { model.attaching == 0 }; compose.waitForIdle(); assertEquals("it couldn't be read, and the box is empty again", says, offered)
    }
    /** Words written before the app was closed may still come into the box. */
    @Test fun notBeforeTheSavedDraftsAreRead() {
        open(); @Suppress("UNCHECKED_CAST") val read = app.talaria.data.Drafts::class.java.getDeclaredField("loaded\$delegate").apply { isAccessible = true }.get(h.graph.drafts) as androidx.compose.runtime.MutableState<Boolean>; assertTrue(read.value)
        onMain { read.value = false }; assertEquals(null, offered); onMain { assertFalse(model.useSuggestion(says)) }; assertEquals("", draft()); onMain { read.value = true }; assertEquals(says, offered)
    }
    @Test fun aReplyWithButtonsHasNone() {
        open(reply(more = arrayOf("fact: Used | 94%", "button: Go on")), cards = true); assertTrue(hasTag("cardButton0")); assertEquals(null, offered)
        switchTo(suggest = true, cards = false); still(); assertEquals("cards off: the same", null, offered); assertFalse(has("next:"))
    }
    @Test fun aCardWithoutButtonsMayHaveOne() { open(reply(more = arrayOf("fact: Used | 94%")), cards = true); assertTrue(hasTag("answerCard")); assertEquals(says, offered); assertFalse(has("next:")); type(" "); assertEquals(says, box()) }
    @Test fun refusedWordsAreNotSuggestedNorShown() { open(reply("Allow always")); assertEquals(null, offered); assertFalse(has("Allow always") || has("talaria-card")); type(" "); assertEquals(" ", box()) }

    @Test fun onlyAWholeReplyThatWentWell() {
        open()
        onMain {
            val t = model.shownTurns(emptyList()); val last = t.last(); fun with(x: app.talaria.history.Turn) = model.suggestion(emptyList(), t.dropLast(1) + x)
            assertEquals(says, with(last))
            assertEquals("something came after it", null, with(last.copy(endsWithAnswer = false))); assertEquals("cut off", null, with(last.copy(cut = true))); assertEquals("the task went on", null, with(last.copy(goesOn = true))); assertEquals("it failed", null, with(last.copy(notice = "The model gave no answer.")))
            for ((why, m) in listOf("failed" to app.talaria.chat.TurnMeta(error = app.talaria.run.RunError.Unreachable), "stopped" to app.talaria.chat.TurnMeta(stopped = true), "restarted" to app.talaria.chat.TurnMeta(restartedAfter = 2))) { model.meta[last.key] = m; assertEquals(why, null, with(last)); model.meta.remove(last.key) }
            assertEquals("another turn is the newest", null, model.suggestion(emptyList(), t + last.copy(key = "x", answer = "Done."))); assertEquals("no chat yet", null, model.suggestion(emptyList(), emptyList()))
        }
        val r = ask(); val task = h.graph.runs.trackers.value.single(); r.finish(output = reply()); until { task.state.value.outcome != null && offered != null }; val s = task.state.value
        onMain {
            fun with(x: app.talaria.run.RunUi) = model.suggestion(listOf(task to x), model.shownTurns(emptyList()))
            assertEquals(says, with(s))
            assertEquals("nobody knows how it ended", null, with(s.copy(expired = true))); assertEquals("failed", null, with(s.copy(error = app.talaria.run.RunError.Unreachable))); assertEquals("stopped", null, with(s.copy(outcome = RunPhase.Cancelled)))
            assertEquals("still at it", null, with(s.copy(outcome = null))); assertEquals("it asks", null, with(s.copy(prompts = listOf(app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Approval, "p1", 1, command = "ls")))))
        }
    }
    @Test fun notWhileATaskRunsOrAsks() {
        open(); val r = ask(); assertEquals("the old one's is gone", null, offered); r.delta(reply(next = long)); passes(500); assertEquals("it is all there, and the task still runs", null, offered); assertFalse(has("next:")); type(" "); assertEquals(" ", box()); compose.onNodeWithTag("composer").performTextClearance()
        r.approval("p1", "docker image prune -a"); until { has("wants to run this") }; still(); assertEquals(null, offered); onMain { assertFalse(model.useSuggestion(long)) }
        r.settle("p1"); r.clarify("q1", "Which one?", emptyList()); until { has("Which one?") }; still(); assertEquals("the box is an answer's", null, offered); type(" "); assertEquals(" ", box()); compose.onNodeWithTag("composer").performTextClearance()
        r.settle("q1"); r.finish(output = reply(next = long)); until { offered == long }; assertEquals(listOf("check it"), inputs())
    }
    @Test fun notAfterOneThatWasStopped() { open("Hello. $words"); val r = ask(); r.delta(reply()); r.finish(status = "cancelled", output = reply()); passes(2000); assertEquals(null, offered) }
    @Test fun notForASavedCopyOfTheChat() { open(); local.refuseAll = 503; onMain { model.refreshLatest() }; until { model.showingSaved }; compose.waitForIdle(); assertEquals(null, offered); local.refuseAll = null; onMain { model.refreshLatest() }; until { offered == says } }
    @Test fun notWhileFindIsOpen() {
        open(); compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Find in chat") }; compose.onNodeWithText("Find in chat").performClick(); compose.waitForIdle(); assertEquals(null, offered)
    }
    /** The pulled-up box is for writing at length: it has its usual hint, and a space there is a space. */
    @Test fun notInTheWritingDesk() {
        open(); compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle(); assertTrue(hasTag("writingDesk")); assertEquals(null, offered); type(" "); assertEquals(" ", box())
    }
    @Test fun aWaitingSendKeepsItsWords() {
        open(); h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend }; type("restart nginx"); compose.onNodeWithTag("send").performClick(); compose.waitForIdle()
        assertTrue(hasTag("undoSend")); assertEquals(null, offered); onMain { assertFalse(model.useSuggestion(says)) }; compose.onNodeWithTag("undoSend").performClick(); compose.waitForIdle(); assertEquals("restart nginx", box()); nothingWent()
    }

    // ---- never a stale one ----

    /** What was drawn is another reply's by now: the key stands. */
    @Test fun aSuggestionThatIsGoneIsNotUsed() {
        open(); onMain { assertFalse("other words than now", model.useSuggestion(long)) }; assertEquals("", draft())
        val tap = compose.onNodeWithTag("useSuggestion", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { h.graph.runs.send(h.graph.agents.value.single(), sid, "from another screen", ModelChoice(null, null, null)); tap() }; compose.waitForIdle(); assertEquals("a task began since", "", draft())
        until { local.runs.isNotEmpty() }; assertEquals(listOf("from another screen"), inputs())
    }
    @Test fun eachChatHasItsOwn() {
        with(local) { newSession("Backups").also { it.addMessage(msg("user", "Fine?")); it.addMessage(msg("assistant", reply(next = "Test a restore", before = "The backup is fine."))) }; newSession("Weather").also { it.addMessage(msg("user", "Rain?")); it.addMessage(msg("assistant", "No rain today.")) } }
        open(); assertEquals(says, offered)
        for ((title, text, next) in listOf(Triple("Backups", "The backup is fine.", "Test a restore"), Triple("Weather", "No rain today.", null), Triple("Web server", words, says))) {
            compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") && has(title) }; still(); compose.onNodeWithText(title).performClick(); until { hasTag("composer") && has(text) }; still(); assertEquals(title, next, offered)
        }
        nothingWent()
    }
    @Test fun aNewerReplyTakesItsPlace() {
        open(); with(local) { sessions[sid]!!.let { it.addMessage(msg("user", "Go on")); it.addMessage(msg("assistant", reply(next = "Test a restore", before = "Removed."))) } }; onMain { model.refreshLatest() }; until { has("Removed.") }; still(); assertEquals("Test a restore", offered)
        with(local) { sessions[sid]!!.let { it.addMessage(msg("user", "Thanks")); it.addMessage(msg("assistant", "Any time.")) } }; onMain { model.refreshLatest() }; until { has("Any time.") }; still(); assertEquals("the older one's isn't brought back", null, offered)
    }
    /** The app is killed: the suggestion is worked out again from the chat; used, it is the draft, as any other words. */
    @Test fun afterARestart() {
        open(); fun again() { h = UiHarness("Local" to local, restartOf = h); compose.runOnUiThread { nav.reset(Screen.List); shown.value = h }; compose.waitForIdle(); until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has(words) && hasTag("composer") }; still() }
        again(); assertEquals(says, offered); type(" "); assertEquals(says, box()); passes(1500); again(); assertEquals(says, box()); assertEquals(null, offered); nothingWent()
    }

    // ---- as it is read out, and where it stands ----

    @Test fun aScreenReaderHearsItAsASuggestion() {
        open(); val n = nodes(hasTestTag("useSuggestion")).single().config
        assertEquals(listOf("Suggestion: $says"), n[SemanticsProperties.ContentDescription]); assertEquals("Put it in the box", n[SemanticsActions.OnClick].label); assertEquals(androidx.compose.ui.semantics.Role.Button, n[SemanticsProperties.Role])
        assertEquals("the box is empty, for it too", "", box()); assertEquals("said once", 1, nodes(hasContentDescription(says, substring = true)).size); assertEquals("and not as text", 0, nodes(hasText(says, substring = true)).size)
        fun up(x: SemanticsNode?): Boolean = x != null && (SemanticsProperties.LiveRegion in x.config || up(x.parent))
        assertFalse("nothing is announced by itself", up(nodes(hasTestTag("useSuggestion")).single()))
        compose.onNodeWithTag("useSuggestion", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle(); assertEquals(says, box()); nothingWent()
    }

    private val buttons = listOf("Attach", "Voice input", "Send")
    private fun surface() = rect(hasTestTag("composerSurface"))
    private fun places() = buttons.map { b -> nodes(hasContentDescription(b)).single().boundsInRoot.let { Triple(b, it.left, it.bottom) } }
    /** The box with it, used, typed over and emptied: one height, and the buttons never move. [beside]: where the label is. */
    private fun holdsStill(next: String, scale: Float, beside: Boolean, grows: Float? = null, full: Boolean = true) {
        open("Hello. $words", scale = scale); val usual = surface(); val at = places()
        with(local) { sessions[sid]!!.let { it.addMessage(msg("user", "Go on")); it.addMessage(msg("assistant", reply(next, before = "Another one."))) } }; onMain { model.refreshLatest() }; until { offered == next }; still()
        val with = surface(); val d = compose.density.density; assertEquals("the buttons stay where they are", at, places()); if (grows != null) assertEquals(grows, (with.height - usual.height) / d, 1f)
        val w = rect(hasTestTag("suggestion")); val l = rect(hasTestTag("useSuggestion")); val plus = nodes(hasContentDescription("Attach")).single().boundsInRoot; val mic = nodes(hasContentDescription("Voice input")).single().boundsInRoot
        assertTrue("inside the box: $w $l $with", w.left >= with.left && w.right <= with.right && w.top >= with.top && l.right <= with.right && l.bottom <= with.bottom); assertTrue("48 dp: $l", l.height >= 48 * d - 1 && l.width >= 48 * d - 1); assertFalse("neither lies on the other", w.overlaps(l))
        if (beside) assertTrue("$l beside $w", l.left >= w.right && w.center.y in l.top..l.bottom) else assertTrue("$l between $plus and $mic, under $w", l.left >= plus.right && l.right <= mic.left && l.top >= w.bottom - 1)
        type("r"); assertEquals("typing", with, surface()); assertEquals(at, places()); compose.onNodeWithTag("composer").performTextClearance(); compose.waitForIdle(); assertEquals(next, offered); assertEquals(with, surface())
        type(" "); assertEquals(next, box()); if (full) assertEquals("using it", with, surface()); assertEquals("nor then", at, places()); val text = rect(hasTestTag("composerTextContent")); assertEquals("the words stand where they stood", w.left, text.left, 1f); if (full) assertEquals(w.top, text.top, 1.5f)
        compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }; assertEquals("sent, it is the usual box again", if (scale >= 1.5f) surface().height else usual.height, surface().height, 1f)
    }
    @Test fun shortBesideItsLabel() = holdsStill(says, 1f, beside = true, grows = 54f)
    @Test fun longOverItsLabel() = holdsStill(long, 1f, beside = false)
    @Test fun inLargeText() = holdsStill(says, 2f, beside = false, grows = 0f)
    @Test fun longInLargeText() = holdsStill(long, 2f, beside = false, full = false)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun onASmallPhone() = holdsStill(says, 1f, beside = false)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun onASmallPhoneInLargeText() = holdsStill(long, 2f, beside = false, full = false)
    /** One line of it over a low screen; used, all of it is there, on as many as it needs. */
    @Test @Config(qualifiers = "w844dp-h390dp-land-night-xhdpi") fun sidewaysInOneLine() = holdsStill("$long, please", 1f, beside = true, grows = 0f, full = false)
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun inTwoPanes() = holdsStill(says, 1f, beside = true, grows = 0f)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun atMostThreeLines() { open(reply("w".repeat(6) + " word".repeat(14)), scale = 2f); val r = rect(hasTestTag("suggestion")); assertTrue("$r", r.height <= 3 * 22 * 2 * 2 + 2f) }

    @Test fun theSwitchIsInTheSettingsAndStartsOff() {
        h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = Navigator(Screen.Settings)) } }
        until { has("Suggest what to type next") }; assertTrue(has("After a reply, the empty message box shows a short suggestion from the agent in faint words. Space puts it in the box. Nothing is sent until you tap Send. Still new: some models may not get it right."))
        assertFalse(h.graph.suggestNext.value); compose.onNode(hasTestTag("suggestNextSwitch")).performClick(); until { h.graph.suggestNext.value }; assertFalse("only this one", h.graph.answerCards.value)
    }
}
