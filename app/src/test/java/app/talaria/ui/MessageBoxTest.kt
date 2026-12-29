package app.talaria.ui

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import app.talaria.chat.ChatModel
import app.talaria.data.SavedAnswer
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlinx.coroutines.launch
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowInputMethodManager
import org.robolectric.shadows.ShadowLooper

/** Android's own part: how often the keyboard was told to start afresh, because the words changed without it, and how often to go. */
@Implements(InputMethodManager::class)
class ToldAfresh : ShadowInputMethodManager() {
    @Implementation public override fun restartInput(view: View) { times++ }
    @Implementation public override fun hideSoftInputFromWindow(token: android.os.IBinder?, flags: Int): Boolean { gone++; return super.hideSoftInputFromWindow(token, flags) }
    companion object { var times = 0; var gone = 0 }
}

/**
 * The message box and the draft behind it, which never differ. Typed here as a phone's keyboard does, over its connection to the box: words that
 * are still underlined, words reported twice, the cursor put elsewhere.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class, shadows = [ToldAfresh::class, NoMagnifier::class])
class MessageBoxTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var sid: String
    private val nav = Navigator(Screen.List)
    private val shown = mutableStateOf<UiHarness?>(null)
    /** The phone lies on its side. */
    private var turned by mutableStateOf(false)
    private val restore by lazy { StateRestorationTester(compose) }
    private val says = "Remove the old images"
    @Before fun setUp() { ToldAfresh.times = 0; ToldAfresh.gone = 0 }
    @After fun tearDown() { local.close() }

    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun passes(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end } }
    private fun still() { compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle(); passes(200); compose.waitForIdle() }
    private fun onMain(f: () -> Unit) { compose.runOnUiThread(f); compose.waitForIdle() }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun rect(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }
    private val key get() = chatKey("agent-0", sid)
    private val model get() = h.graph.runs.shownBy(key).filterIsInstance<ChatModel>().first()
    private fun draft() = h.graph.drafts[key].text
    private fun field() = compose.onNodeWithTag("composer").fetchSemanticsNode().config
    private fun box() = field()[SemanticsProperties.EditableText].text
    private fun cursor() = field()[SemanticsProperties.TextSelectionRange]
    private fun focused() = field()[SemanticsProperties.Focused]
    private fun inputs() = local.runs.values.map { it.input }
    private fun put(text: String) = onMain { h.graph.drafts.setText(key, text) }
    /** The box and the draft hold [words], with the cursor at [at]. */
    private fun holds(words: String, at: TextRange = TextRange(words.length), why: String = "") { assertEquals("the box $why", words, box()); assertEquals("the draft $why", words, draft()); assertEquals("the cursor $why", at, cursor()) }

    private fun open(vararg answers: String = arrayOf("Hello. Most of it is old build images."), suggest: Boolean = false, undo: Boolean = false, tap: Boolean = true) {
        sid = with(local) { newSession("Web server").also { s -> answers.forEach { s.addMessage(msg("user", "Why is it full?")); s.addMessage(msg("assistant", it)) } } }.id
        h = UiHarness("Local" to local, timing = Timing(undoMs = 1500, answerGapsMs = listOf(100, 200, 400), endedGapsMs = listOf(100)))
        if (suggest) { h.write { updateSettings { it.copy(suggestNext = true) } }; until { h.graph.suggestNext.value } }
        if (undo) { h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend } }
        show(); enter(tap)
    }
    private fun show() {
        shown.value = h
        restore.setContent {
            val conf = android.content.res.Configuration(LocalConfiguration.current).apply { if (turned) { screenWidthDp = 844; screenHeightDp = 390; orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE } }
            CompositionLocalProvider(LocalConfiguration provides conf) { Box(if (turned) Modifier.height(390.dp) else Modifier) { shown.value?.let { now -> key(now) { TalariaTheme { TalariaRoot(now.graph, nav = nav) } } } } }
        }
    }
    private fun enter(tap: Boolean = true) { until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") && has("old build images") }; still(); if (tap) touch() }
    private fun touch() { compose.onNodeWithTag("composer").performClick(); compose.waitForIdle(); assertEquals(true, focused()) }

    // ---- a phone's keyboard ----

    private var line: InputConnection? = null
    private var since = 0
    private val about = EditorInfo()
    private fun view() = (compose.onNodeWithTag("composer").fetchSemanticsNode().root as ViewRootForTest).view
    /** What the keyboard does at one time, on the main thread. Told to start afresh, it takes a new line to the box first, as Android does. */
    private fun keyboard(then: () -> Unit = {}, does: InputConnection.() -> Unit) {
        val v = view()
        compose.runOnUiThread { if (line == null || since != ToldAfresh.times) { since = ToldAfresh.times; line = v.onCreateInputConnection(about) }; line!!.does(); then() }
        compose.waitForIdle()
    }
    private fun writes(vararg words: String) = words.forEach { w -> keyboard { for (n in 1..w.length) setComposingText(w.take(n), 1); commitText(w, 1) } }

    @Test fun whatTheKeyboardWritesIsTheDraftAtOnce() {
        open()
        keyboard({ assertEquals("before anything is drawn", "hel", draft()) }) { setComposingText("hel", 1) }; holds("hel")
        keyboard({ assertEquals("hello", draft()) }) { setComposingText("hello", 1) }; holds("hello")
        keyboard({ assertEquals("hello ", draft()) }) { commitText("hello ", 1) }; holds("hello ")
        keyboard { setComposingRegion(0, 5) }; holds("hello ")
        keyboard { setComposingText("Hallo", 1); finishComposingText() }; holds("Hallo ", TextRange(5))
        keyboard { setSelection(6, 6); commitText("all\nof you", 1) }; holds("Hallo all\nof you")
        keyboard { deleteSurroundingText(4, 0) }; holds("Hallo all\nof")
        keyboard { beginBatchEdit(); deleteSurroundingText(2, 0); commitText("and", 1); setSelection(0, 5); endBatchEdit() }; holds("Hallo all\nand", TextRange(0, 5))
        keyboard { assertEquals("Hallo", getSelectedText(0).toString()); assertEquals(" all", getTextAfterCursor(4, 0).toString()); commitText("Hi", 1) }; holds("Hi all\nand", TextRange(2))
        assertTrue(inputs().isEmpty())
    }
    @Test fun typingInTheMiddleStaysThere() {
        open(); writes("Hello world"); keyboard { setSelection(5, 5) }; holds("Hello world", TextRange(5))
        keyboard { commitText(",", 1) }; holds("Hello, world", TextRange(6)); still(); holds("Hello, world", TextRange(6), "a moment later")
        keyboard { setComposingText(" big", 1) }; keyboard { setComposingText(" bigger", 1) }; holds("Hello, bigger world", TextRange(13))
        compose.onNodeWithTag("composer").performKeyInput { pressKey(Key.Backspace) }; compose.waitForIdle(); holds("Hello, bigge world", TextRange(12))
        compose.onNodeWithTag("composer").performKeyInput { pressKey(Key.DirectionLeft); pressKey(Key.A) }; compose.waitForIdle(); holds("Hello, biggae world", TextRange(12))
    }
    /** Everything but the owner's own typing. */
    @Test fun wordsOfTheAppPutTheCursorAtTheEnd() {
        open(); writes("restart nginx"); fun inside() { keyboard { setSelection(3, 3) }; assertEquals(TextRange(3), cursor()) }
        inside(); put("restart nginx, please"); holds("restart nginx, please")
        inside(); onMain { model.addSpoken(null, "and the logs") }; holds("restart nginx, please and the logs")
        inside(); onMain { h.graph.drafts.update(key) { it.copy(answers = listOf(SavedAnswer("gone", 1, "8443"))) }; model.ownWords.useAsMessage(h.graph.drafts[key].answers.single()) }; holds("restart nginx, please and the logs\n\n8443")
        inside(); onMain { model.continueFromHere() }; assertEquals(box(), draft()); assertEquals(TextRange(draft().length), cursor())
        val all = draft(); writes("!"); holds("$all!"); inside(); put(""); holds(""); writes("ok"); holds("ok")
    }
    /** An underlined word was never taken in twice, nor lost, when the app writes next to it. */
    @Test fun anUnderlinedWordAndWordsOfTheApp() {
        open(); keyboard { setComposingText("rest", 1) }; onMain { model.addSpoken(null, "nginx") }; holds("rest nginx"); keyboard { setComposingText(" now", 1) }; keyboard { commitText(" now", 1) }; holds("rest nginx now")
    }
    @Test fun aSkillFromTheMenu() {
        open(); writes("/"); until { hasTag("slashMenu") }; onMain { model.draft = "/deploy " }; holds("/deploy "); writes("web"); holds("/deploy web"); assertFalse(hasTag("slashMenu"))
    }

    // ---- Send ----

    private fun send() = compose.onNodeWithTag("send").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
    @Test fun sentTheBoxStaysEmptyThoughTheKeyboardSaysTheWordsAgain() {
        open(); keyboard { commitText("restart ", 1); setComposingText("nginx", 1) }; val send = send(); val before = ToldAfresh.times
        val old = line!!; compose.runOnUiThread { send(); old.setComposingText("nginx", 1); old.finishComposingText() }; compose.waitForIdle()
        until { inputs().isNotEmpty() }; holds(""); assertEquals("the keyboard starts afresh", before + 1, ToldAfresh.times); still(); holds("", why = "a moment later"); assertEquals(listOf("restart nginx"), inputs())
        writes("ok"); holds("ok"); assertEquals(1, inputs().size)
    }
    /** No word underlined: it still has to forget them. */
    @Test fun alsoWithAWordThatIsDone() {
        open(); keyboard { commitText("restart nginx ", 1) }; val before = ToldAfresh.times; tap("send"); until { inputs().isNotEmpty() }; holds(""); assertTrue("the keyboard starts afresh", ToldAfresh.times > before); assertEquals(listOf("restart nginx"), inputs())
    }
    /** Compose tells the keyboard itself then: not a second time. */
    @Test fun withAWordStillUnderlinedItIsToldOnce() {
        open(); keyboard { commitText("restart ", 1); setComposingText("nginx", 1) }; val before = ToldAfresh.times; tap("send"); until { inputs().isNotEmpty() }; still(); holds(""); assertEquals(before + 1, ToldAfresh.times); writes("ok"); holds("ok"); assertEquals("typing never does", before + 1, ToldAfresh.times)
    }
    @Test fun whileItWaitsForUndoNothingChangesIt() {
        open(undo = true); writes("restart nginx"); keyboard { setSelection(7, 7) }; assertEquals(true, field()[SemanticsProperties.IsEditable]); tap("send"); assertTrue(hasTag("undoSend"))
        assertEquals("read only", false, field()[SemanticsProperties.IsEditable]); assertFalse(SemanticsActions.SetText in field()); assertFalse(SemanticsActions.PasteText in field())
        compose.onNodeWithTag("composer").performKeyInput { pressKey(Key.A); pressKey(Key.Backspace); pressKey(Key.Enter); withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }; compose.waitForIdle()
        holds("restart nginx", TextRange(7)); tap("undoSend"); holds("restart nginx", TextRange(7)); assertEquals(true, field()[SemanticsProperties.IsEditable])
        writes(","); holds("restart, nginx", TextRange(8)); passes(2000); assertTrue("nothing went", inputs().isEmpty())
        tap("send"); until { inputs().isNotEmpty() }; holds(""); assertEquals(listOf("restart, nginx"), inputs())
    }
    @Test fun enterIsANewLineAndCtrlEnterSendsOnce() {
        open(); writes("one", "two"); keyboard { setSelection(3, 3) }
        compose.onNodeWithTag("composer").performKeyInput { pressKey(Key.Enter) }; compose.waitForIdle(); holds("one\ntwo", TextRange(4)); keyboard { commitText("\n", 1) }; holds("one\n\ntwo", TextRange(5)); assertTrue(inputs().isEmpty())
        compose.onNodeWithTag("composer").performKeyInput { keyDown(Key.CtrlLeft); keyDown(Key.Enter); advanceEventTime(1_500); keyUp(Key.Enter); keyUp(Key.CtrlLeft) }; until { inputs().isNotEmpty() }; still(); holds(""); assertEquals(listOf("one\n\ntwo"), inputs())
    }
    /** Ctrl+Z, whatever it brings back: it is the draft too, and never sent by itself. */
    @Test fun whatIsTakenBackByKeyIsTheDraftToo() {
        open(); writes("restart", " nginx"); fun z() { this.z(); assertEquals(box(), draft()) }
        z(); assertTrue("it does take back: ${box()}", box().length < 13); repeat(2) { z() }; put("other words"); z(); writes("!"); assertEquals(box(), draft()); z(); assertTrue(inputs().isEmpty())
    }

    private fun z() { ctrl(android.view.KeyEvent.KEYCODE_Z); still() }
    private fun again() { ctrl(android.view.KeyEvent.KEYCODE_Z, android.view.KeyEvent.META_SHIFT_ON or android.view.KeyEvent.META_SHIFT_LEFT_ON); ctrl(android.view.KeyEvent.KEYCODE_Y); still() }
    /** What was sent, or put there by the app, is no step of the owner's typing: it can't bring back a message that went, or words of another box. */
    @Test fun ctrlZNeverReachesOverWhatTheAppWrote() {
        open(); writes("restart", " nginx"); tap("send"); until { inputs().isNotEmpty() }; still(); holds(""); repeat(2) { z(); holds("") }; again(); holds("", why = "nor forwards")
        writes("/dep"); onMain { model.draft = "/deploy " }; z(); holds("/deploy "); writes("web"); holds("/deploy web"); repeat(3) { z() }; holds("/deploy ", why = "only the owner's own")
        onMain { model.addSpoken(null, "now") }; val spoken = draft(); z(); holds(spoken); put("other words"); z(); again(); holds("other words"); assertEquals(1, inputs().size)
    }
    @Test fun norOverTheSuggestion() { open(reply, suggest = true); until { hasTag("suggestion") }; writes("no"); keyboard { deleteSurroundingText(2, 0) }; until { hasTag("suggestion") }; keyboard { commitText(" ", 1) }; holds(says); repeat(3) { z() }; holds(says) }
    /** The key comes in the same moment, before the box is drawn again. */
    @Test fun norBeforeTheBoxIsDrawnAgain() { open(); writes("hello"); val v = view(); compose.runOnUiThread { h.graph.drafts.setText(key, "picked "); line!!.commitText("x", 1); v.dispatchKeyEvent(held(android.view.KeyEvent.KEYCODE_Z)) }; still(); holds("picked "); z(); holds("picked ") }
    @Test fun ctrlZStillTakesBackTheOwnersOwn() {
        open(); writes("restart nginx"); keyboard { deleteSurroundingText(6, 0) }; holds("restart"); z(); holds("restart nginx", field()[SemanticsProperties.TextSelectionRange])
        again(); assertEquals("and does it again", "restart", box()); assertEquals("restart", draft())
    }

    // ---- another agent, another chat, words that come late ----

    @Test fun anotherAgentsBoxHasItsOwnWords() {
        val cloud = FakeHermes(); try {
            local.newSession("Web server").also { with(local) { it.addMessage(msg("user", "Why?")); it.addMessage(msg("assistant", "Because.")) } }
            h = UiHarness("Local" to local, "Cloud" to cloud); show(); until { hasTag("newChat") && h.graph.agents.value.size == 2 }
            val one = app.talaria.data.Drafts.newChat("agent-0"); val two = app.talaria.data.Drafts.newChat("agent-1")
            compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; still(); touch(); val m = nav.modelFor(nav.current as Screen.Chat) { error("not open") }; if (m.agentId != "agent-0") { onMain { m.pickAgent("agent-0") }; still() }; onMain { h.graph.drafts.setText(two, "for Cloud") }
            fun both(a: String, b: String) { assertEquals(a, h.graph.drafts[one].text); assertEquals(b, h.graph.drafts[two].text) }
            keyboard { commitText("for ", 1); setComposingText("Local", 1) }; both("for Local", "for Cloud"); onMain { m.pickAgent("agent-1") }; assertEquals("for Cloud", box()); assertEquals(TextRange(9), cursor()); still(); z(); assertEquals("for Cloud", box()); both("for Local", "for Cloud")
            writes("!"); both("for Local", "for Cloud!"); onMain { m.pickAgent("agent-0") }; still(); z(); assertEquals("for Local", box()); both("for Local", "for Cloud!")
        } finally { cloud.close() }
    }
    @Test fun anotherChatsBoxHasItsOwnWords() {
        val other = with(local) { newSession("Backups").also { it.addMessage(msg("user", "Why?")); it.addMessage(msg("assistant", "Because of old build images.")) } }.id
        open(); keyboard { commitText("for the ", 1); setComposingText("server", 1) }; onMain { nav.reset(Screen.List) }; line = null; until { has("Backups") }; compose.onNodeWithText("Backups").performClick(); until { hasTag("composer") && has("Because of") }; still(); touch()
        assertEquals("", box()); z(); assertEquals("", box()); writes("for these"); assertEquals("for these", h.graph.drafts[chatKey("agent-0", other)].text); assertEquals("for the server", draft())
        onMain { nav.reset(Screen.List) }; line = null; enter(); keyboard { setSelection(14, 14) }; holds("for the server"); z(); holds("for the server"); assertEquals("for these", h.graph.drafts[chatKey("agent-0", other)].text)
    }
    /** Storage that takes its time with the drafts, and with nothing else. */
    private class Late(val inner: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>, val gate: kotlinx.coroutines.CompletableDeferred<Unit>) : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
        override val data = kotlinx.coroutines.flow.flow { if (Thread.currentThread().stackTrace.any { it.methodName == "drafts" }) gate.await(); inner.data.collect { emit(it) } }
    }
    @Test fun aDraftThatComesLateFromStorage() {
        open(); writes("saved before"); passes(1000); val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); h = UiHarness("Local" to local, restartOf = h, wrap = { Late(it, gate) }); line = null; compose.runOnUiThread { nav.reset(Screen.List); shown.value = h }; compose.waitForIdle(); enter()
        assertFalse("not here yet", h.graph.drafts.loaded); assertEquals("", box()); keyboard { commitText("and ", 1); setComposingText("now", 1) }; holds("and now"); gate.complete(Unit); until { h.graph.drafts.loaded }; compose.waitForIdle()
        holds("saved before\n\nand now"); writes(" too"); holds("saved before\n\nand now too"); repeat(3) { z() }; holds("saved before\n\nand now"); assertTrue(inputs().isEmpty())
    }

    // ---- a key in the very moment the app writes, before the box is drawn again ----

    @Test fun theAppsWordsStand() {
        open(); writes("hello"); compose.runOnUiThread { h.graph.drafts.setText(key, "picked "); line!!.commitText("x", 1) }; compose.waitForIdle(); holds("picked "); writes("one"); holds("picked one")
    }
    /** Enter of a real keyboard, all at one time with letters before and after it: it picks for the words as they are now, and what follows comes behind what it picked. */
    @Test fun enterPicksForTheLettersJustTyped() {
        local.skills = listOf("ab-one" to "The first", "ac-two" to "The second"); open(); writes("/a"); until { hasTag("slash-/ac-two") }; still(); val v = view()
        val enter = android.view.KeyEvent(0L, 0L, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0, 0, 3, 0, android.view.KeyEvent.FLAG_FROM_SYSTEM, android.view.InputDevice.SOURCE_KEYBOARD)
        compose.runOnUiThread { line!!.commitText("c", 1); assertTrue("the menu's", v.dispatchKeyEventPreIme(enter)); assertEquals("/ac-two ", draft()); v.onCreateInputConnection(about)!!.commitText("web", 1) }; compose.waitForIdle()
        holds("/ac-two web"); repeat(3) { z() }; holds("/ac-two "); assertTrue(inputs().isEmpty())
    }
    @Test fun aSendThatWaitsForUndoStaysAsItWas() {
        open(undo = true); writes("restart nginx"); val send = send(); compose.runOnUiThread { send(); line!!.commitText("x", 1) }; compose.waitForIdle(); assertTrue(hasTag("undoSend")); tap("undoSend"); holds("restart nginx"); assertTrue(inputs().isEmpty())
    }
    @Test fun whatIsTakenBackAndSentAtOnce() {
        open(); writes("restart nginx"); keyboard { deleteSurroundingText(6, 0) }; holds("restart"); val send = send(); var seen = ""
        press(android.view.KeyEvent.KEYCODE_Z); compose.runOnUiThread { seen = line!!.getTextBeforeCursor(100, 0).toString() + line!!.getTextAfterCursor(100, 0); send() }; until { inputs().isNotEmpty() }
        assertEquals("it does take back", "restart nginx", seen); assertEquals(listOf(seen), inputs()); still(); holds("")
    }

    /** A letter held with Ctrl, which on a phone writes nothing (Robolectric's keyboard gives it the letter). */
    private fun ctrl(code: Int, with: Int = 0) { press(code, with); compose.waitForIdle() }
    private fun held(code: Int, with: Int = 0) = object : android.view.KeyEvent(0, 0, ACTION_DOWN, code, 0, META_CTRL_ON or META_CTRL_LEFT_ON or with) { override fun getUnicodeChar() = 0 }
    private fun press(code: Int, with: Int = 0) {
        compose.onNodeWithTag("composer").performKeyPress(androidx.compose.ui.input.key.KeyEvent(held(code, with)))
    }

    // ---- Space ----

    private val reply = "Hello. Most of it is old build images.\n\n```talaria-card\nnext: $says\n```"
    @Test fun aKeyboardsSpaceTakesTheSuggestion() {
        open(reply, suggest = true); until { hasTag("suggestion") }; keyboard({ assertEquals(says, draft()) }) { commitText(" ", 1) }; holds(says); keyboard { commitText(" ", 1) }; holds("$says ")
        keyboard { commitText("now", 1) }; holds("$says now"); passes(1500); assertTrue(inputs().isEmpty())
    }
    @Test fun aSwipedOrSpokenWordDoesNot() {
        open(reply, suggest = true); until { hasTag("suggestion") }
        for (w in listOf(" hello", " hello and good morning", "  ")) {
            keyboard { commitText(w, 1) }; holds(w); compose.onNodeWithTag("composer").performTextClearance(); compose.waitForIdle(); holds("")
            keyboard { setComposingText(w, 1) }; holds(w); keyboard { commitText(w, 1) }; holds(w); compose.onNodeWithTag("composer").performTextClearance(); compose.waitForIdle(); holds(""); assertTrue(hasTag("suggestion"))
        }
    }

    // ---- what the keyboard and a screen reader are told ----

    @Test fun whatKindOfFieldItIs() {
        open(); keyboard { }
        assertEquals("words, on several lines, a capital at the start of a sentence, corrected", EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT, about.inputType)
        assertTrue("Enter is Enter", about.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0)
        val caps = EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES; keyboard { assertTrue(getCursorCapsMode(caps) != 0); commitText("Done. ", 1); assertTrue(getCursorCapsMode(caps) != 0); commitText("and", 1); assertEquals(0, getCursorCapsMode(caps)) }
        val f = field(); assertEquals(listOf("Message"), f[SemanticsProperties.ContentDescription]); assertEquals("Done. and", f[SemanticsProperties.EditableText].text)
        compose.onNodeWithTag("composer").performTextReplacement("said by a screen reader"); compose.waitForIdle(); holds("said by a screen reader"); compose.onNodeWithTag("composer").performTextInputSelection(TextRange(0, 4)); holds("said by a screen reader", TextRange(0, 4))
        compose.onNodeWithTag("composer").performTextInput("read"); compose.waitForIdle(); holds("read by a screen reader", TextRange(4))
    }
    @Test fun paste() {
        open(); (h.context.getSystemService(android.content.ClipboardManager::class.java)).setPrimaryClip(android.content.ClipData.newPlainText("", "two\nlines")); writes("one ")
        compose.onNodeWithTag("composer").performSemanticsAction(SemanticsActions.PasteText); until { box() != "one " }; holds("one two\nlines")
        ctrl(android.view.KeyEvent.KEYCODE_A); ctrl(android.view.KeyEvent.KEYCODE_V); until { box() == "two\nlines" }; holds("two\nlines"); assertTrue(inputs().isEmpty())
    }

    private var dropped = android.content.ClipData.newPlainText("", "dropped")
    private fun drag(v: View, action: Int, x: Float, y: Float) = compose.runOnUiThread {
        val make = android.view.DragEvent::class.java.declaredMethods.filter { it.name == "obtain" }.maxBy { it.parameterCount }.apply { isAccessible = true }; var at = 0
        v.dispatchDragEvent(make.invoke(null, *make.parameterTypes.map { t -> when (t) {
            Int::class.java -> if (at++ == 0) action else 0
            Float::class.java -> when (at++) { 1 -> x; 2 -> y; else -> 0f }
            Boolean::class.java -> false
            android.content.ClipDescription::class.java -> dropped.description
            android.content.ClipData::class.java -> dropped.takeIf { action == android.view.DragEvent.ACTION_DROP }
            else -> null
        } }.toTypedArray()) as android.view.DragEvent)
    }
    /** From another app beside this one: the box takes paste and typing only. */
    @Test fun nothingIsDroppedIntoIt() {
        open(); writes("mine"); val c = rect("composer").center; val v = view()
        val picture = android.net.Uri.parse("content://other.app/1/file"); var opened = false; org.robolectric.Shadows.shadowOf(h.context.contentResolver).registerInputStreamSupplier(picture) { opened = true; ByteArray(0).inputStream() }
        for (d in listOf(dropped, android.content.ClipData("", arrayOf("image/png"), android.content.ClipData.Item(picture)))) {
            dropped = d; drag(v, 1, c.x, c.y); drag(v, 5, 0f, 0f); drag(v, 2, c.x, c.y); compose.waitForIdle(); drag(v, 3, c.x, c.y); drag(v, 4, 0f, 0f); still(); holds("mine"); assertFalse(opened); assertTrue(h.graph.importer.idle && h.graph.drafts[key].files.isEmpty()); assertFalse("no word about it", has("can be pasted"))
        }
    }

    // ---- answers ----

    @Test fun anAnswerHasItsOwnWords() {
        open(); writes("check it"); tap("send"); until { inputs().isNotEmpty() && h.graph.runs.trackers.value.any { it.state.value.runId != null } }; val r = local.latestRun()
        r.clarify("q1", "Which port?", emptyList()); until { has("Which port?") }; still(); assertEquals(listOf("Your answer"), field()[SemanticsProperties.ContentDescription]); touch(); still()
        fun answer() = h.graph.drafts[key].answers.singleOrNull()?.text.orEmpty()
        fun gives(w: String, at: Int = w.length) { assertEquals(w, box()); assertEquals(w, answer()); assertEquals(TextRange(at), cursor()); assertEquals("", draft()) }
        ctrl(android.view.KeyEvent.KEYCODE_Z); still(); assertEquals("the message's words don't come back here", "", box())
        line = null; keyboard({ assertEquals("84", answer()) }) { setComposingText("84", 1) }; gives("84"); keyboard { commitText("8443", 1); setSelection(2, 2) }; keyboard { commitText("4", 1) }; gives("84443", 3)
        onMain { model.addSpoken(model.answering, "please") }; gives("84443 please"); writes("!")
        put("a message"); still(); assertEquals("an answer begun keeps the box", "84443 please!", box())
        tap("send"); until { local.answers.isNotEmpty() }; assertEquals("84443 please!", local.answers.single().third); r.settle("q1"); until { !has("Which port?") }; still(); line = null; holds("a message"); assertEquals(listOf("Message"), field()[SemanticsProperties.ContentDescription])
        touch(); still(); writes("."); holds("a message.")
    }

    // ---- the box, small and large ----

    @Test fun smallAndLargeAreOneBox() {
        open(); writes("Hello world"); keyboard { setSelection(2, 5) }; val first = line; val told = ToldAfresh.times; ToldAfresh.gone = 0
        for (size in listOf("deskGrip", "deskGrip", "writingHalf", "writingClosed")) { tap(size); still(); holds("Hello world", TextRange(2, 5), size); assertEquals(size, true, focused()) }
        tap("deskGrip"); keyboard { commitText("y", 1) }; holds("Hey world", TextRange(3)); tap("writingClosed"); still(); holds("Hey world", TextRange(3)); keyboard { commitText(",", 1) }; holds("Hey, world", TextRange(4))
        assertTrue("one keyboard all along, never told to go", first === line && ToldAfresh.times == told && ToldAfresh.gone == 0)
    }
    private val density get() = compose.density.density
    @Test fun sixLinesAtMostAndAllOfTheRoomWhenOpen() {
        open(); put((1..6).joinToString("\n")); val six = rect("composerTextContent").height; assertEquals(6 * 22 * density, six, 12f); put((1..60).joinToString("\n")); assertEquals(six, rect("composerTextContent").height, 1f); put("1\n2"); assertEquals(2 * 22 * density, rect("composerTextContent").height, 6f)
        put((1..60).joinToString("\n")); tap("deskGrip"); still(); assertTrue("${rect("composerTextContent")}", rect("composerTextContent").height > six * 1.5f); tap("deskGrip"); still(); assertTrue(rect("composerTextContent").height > six * 3)
    }
    /** Where the cursor is drawn, from the top of the room for the words; null: not in sight. */
    private fun drawnCursor(): Float? {
        repeat(20) {
            val r = rect("composerTextContent"); val p = compose.onRoot().captureToImage().toPixelMap(); fun gold(c: Color) = kotlin.math.abs(c.red - T.gold.red) + kotlin.math.abs(c.green - T.gold.green) + kotlin.math.abs(c.blue - T.gold.blue) < 0.05f
            for (x in (r.left.toInt() - 4) until r.right.toInt()) { val ys = (r.top.toInt() until r.bottom.toInt()).filter { gold(p[x, it]) }; if (ys.size > 10 * density) return ys.first() - r.top }
            compose.mainClock.advanceTimeBy(130); compose.waitForIdle()
        }
        return null
    }
    @Test fun theCursorIsAlwaysInSight() {
        open(); put((1..40).joinToString("\n") { "line $it" }); val low = 5 * 22 * density
        assertEquals("the app's words: their end", low, drawnCursor()!!, 6 * density); keyboard { setSelection(0, 0) }; assertEquals("at the start", 0f, drawnCursor()!!, 6 * density)
        writes("x"); assertTrue(drawnCursor() != null); keyboard { setSelection(120, 120); commitText("y", 1) }; assertTrue(drawnCursor() != null); tap("deskGrip"); still(); assertTrue("in half the screen", drawnCursor() != null); tap("writingClosed"); still(); assertTrue("and in the box again", drawnCursor() != null)
        keyboard { setSelection(draft().length, draft().length); commitText("\nend", 1) }; assertEquals(low, drawnCursor()!!, 6 * density)
    }
    /** Something is written at the lower end of the room. */
    private fun endInSight(): Boolean { val r = rect("composerTextContent"); val p = compose.onRoot().captureToImage().toPixelMap(); return (r.bottom.toInt() - 40 until r.bottom.toInt()).any { y -> (r.left.toInt() until r.left.toInt() + 60).any { x -> p[x, y].let { it.red + it.green + it.blue > 1.8f } } } }
    private val endsLow = "first" + "\n".repeat(30) + "MMMMMMMM"
    /** Not tapped yet: a long draft shows where it goes on. */
    @Test fun aLongDraftShowsItsEnd() { open(tap = false); put(endsLow); still(); assertEquals(false, focused()); assertTrue("written by the app", endInSight()); onMain { nav.reset(Screen.List) }; enter(tap = false); assertEquals(endsLow, box()); assertTrue("as the chat is opened", endInSight()) }

    private fun drag(byDp: Float) { compose.onNodeWithTag("composer").performTouchInput { val x = 40f; val y = center.y; down(Offset(x, y)); repeat(10) { moveBy(Offset(0f, byDp * density / 10)); advanceEventTime(16) }; up() }; still() }
    /** A slide that starts on the words: there is nothing to scroll, so it is the box that is pulled. */
    @Test fun aSlideOnShortWordsPullsTheBox() { open(); writes("Hello"); drag(-80f); assertTrue("up", hasTag("writingDesk")); drag(80f); assertFalse("and down", hasTag("writingDesk")); holds("Hello"); put(""); drag(-80f); assertTrue("also on the empty box", hasTag("writingDesk")) }
    /** With more words than room it moves them. */
    @Test fun aSlideOnLongWordsScrollsThem() { open(); put(endsLow); assertTrue(endInSight()); drag(100f); assertFalse("scrolled", endInSight()); assertFalse(hasTag("writingDesk")); holds(endsLow) }
    /** The home swipe, the notifications: the phone takes the finger away, and it pulled nothing. */
    @Test fun aSlideThePhoneTakesAwayPullsNothing() {
        open(); writes("Hello"); compose.onNodeWithTag("composer").performTouchInput { down(Offset(40f, center.y)); repeat(10) { moveBy(Offset(0f, -10 * density)); advanceEventTime(16) }; cancel() }; still(); assertFalse(hasTag("writingDesk")); holds("Hello")
        drag(-80f); assertTrue("the next one does", hasTag("writingDesk"))
    }
    /** Tapped twice and held, the slide selects, over several lines too. */
    @Test fun aSecondTapThatSlidesSelects() {
        open(); put("one\ntwo\nthree\nfour\nfive"); still(); val line = 22 * density
        compose.onNodeWithTag("composerTextContent", useUnmergedTree = true).performTouchInput { val at = Offset(12f, line / 2); down(at); advanceEventTime(40); up(); advanceEventTime(80); down(at); advanceEventTime(40); repeat(12) { moveBy(Offset(0f, 3.5f * line / 12)); advanceEventTime(16) }; up() }
        still(); assertFalse("not pulled", hasTag("writingDesk")); assertTrue("${cursor()}", cursor().min == 0 && cursor().max >= 13); passes(600); drag(-80f); assertTrue("a slide of its own pulls", hasTag("writingDesk"))
    }
    @Test fun aWaitingSendIsNotPulled() { open(undo = true); writes("Hello"); val send = send(); compose.runOnUiThread { send() }; compose.waitForIdle(); assertTrue(hasTag("undoSend")); drag(-80f); assertFalse(hasTag("writingDesk")); if (hasTag("undoSend")) tap("undoSend") }

    // ---- away and back ----

    @Test fun theAppClosedByThePhone() {
        open(); writes("half a"); keyboard { setComposingText(" thought", 1) }; passes(1500); h = UiHarness("Local" to local, restartOf = h); line = null; compose.runOnUiThread { nav.reset(Screen.List); shown.value = h }; compose.waitForIdle(); enter()
        assertEquals("half a thought", box()); assertEquals("half a thought", draft()); keyboard { setSelection(14, 14) }; writes("!"); holds("half a thought!"); assertTrue(inputs().isEmpty())
    }
    @Test fun theScreenTurned() {
        open(); keyboard { commitText("Hello wide ", 1); setComposingText("world", 1); finishComposingText(); setSelection(2, 5) }
        for (side in listOf(true, false)) { compose.runOnUiThread { turned = side }; still(); holds("Hello wide world", TextRange(2, 5)); assertEquals(true, focused()) }
        keyboard { commitText("y", 1) }; holds("Hey wide world", TextRange(3))
    }
    /** Android makes the screen anew (another text size, say). */
    @Test fun theScreenMadeAnew() {
        open(); keyboard { commitText("Hello wide ", 1); setComposingText("world", 1) }; restore.emulateSavedInstanceStateRestore(); line = null; until { hasTag("composer") }; still(); holds("Hello wide world"); touch(); keyboard { setSelection(16, 16) }; writes("!"); holds("Hello wide world!"); assertTrue(inputs().isEmpty())
    }
    @Test fun twentyThousandLetters() {
        open(); val long = "The quick brown fox jumps over it. ".repeat(572).take(20_000); put(long); holds(long); keyboard { setSelection(10_000, 10_000) }; writes("abc"); holds(long.take(10_000) + "abc" + long.drop(10_000), TextRange(10_003))
        // About 10 ms on a desk machine. Half of them have to be 20 times as slow before this fails.
        val took = List(21) { val t = System.nanoTime(); keyboard { commitText("d", 1) }; (System.nanoTime() - t) / 1_000_000 }.sorted(); assertTrue("ms for a letter: $took", took[10] < 200); keyboard { deleteSurroundingText(21, 0) }
        tap("send"); until { inputs().isNotEmpty() }; holds(""); assertEquals(20_003, inputs().single().length)
    }

    // ---- Ctrl+Z in the very frame the app writes
    private fun ctrlZNow(before: () -> Unit) { val v = view(); compose.runOnUiThread { before(); v.dispatchKeyEvent(held(android.view.KeyEvent.KEYCODE_Z)) } }
    @Test fun sentAndTakenBackAtOnceItDoesNotComeBackByCtrlY() {
        open(); keyboard { commitText("restart nginx", 1) }; val send = send(); ctrlZNow { send() }; until { inputs().isNotEmpty() }; still(); again(); ctrl(android.view.KeyEvent.KEYCODE_Y); holds(""); assertEquals(listOf("restart nginx"), inputs())
    }
    @Test fun norDoOtherWordsTheAppTookAway() {
        open(); keyboard { commitText("abc", 1) }; ctrlZNow { h.graph.drafts.setText(key, "") }; still(); ctrl(android.view.KeyEvent.KEYCODE_Y); still(); holds("")
    }
    @Test fun aLetterAfterThatIsNotPutBehindWhatWasSent() {
        open(); keyboard { commitText("restart nginx", 1) }; val send = send(); val v = view()
        compose.runOnUiThread { send(); line!!.commitText("x", 1); v.dispatchKeyEvent(held(android.view.KeyEvent.KEYCODE_Z)); line!!.commitText("y", 1) }; until { inputs().isNotEmpty() }; still()
        assertFalse(draft(), "restart" in draft()); assertEquals(draft(), box())
    }
    @Test fun aSendThatWaitsForUndoIsNotChangedByCtrlZ() {
        open(undo = true); keyboard { commitText("restart nginx", 1) }; keyboard { deleteSurroundingText(6, 0) }; val send = send(); ctrlZNow { send() }; compose.waitForIdle(); holds("restart")
        passes(2500); until { inputs().isNotEmpty() }; assertEquals(listOf("restart"), inputs())
    }
    /** Both boxes are empty, so nothing is written as the agent changes. */
    @Test fun whatWasTypedAndDeletedForAnotherAgentDoesNotComeBack() {
        val cloud = FakeHermes(); try {
            h = UiHarness("Local" to local, "Cloud" to cloud); show(); until { hasTag("newChat") && h.graph.agents.value.size == 2 }
            compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; still(); touch(); val m = nav.modelFor(nav.current as Screen.Chat) { error("not open") }; if (m.agentId != "agent-0") { onMain { m.pickAgent("agent-0") }; still() }
            keyboard { commitText("for Local", 1) }; keyboard { deleteSurroundingText(9, 0) }; assertEquals("", box()); onMain { m.pickAgent("agent-1") }; still(); z()
            assertEquals("", box()); assertEquals("", h.graph.drafts[app.talaria.data.Drafts.newChat("agent-1")].text)
        } finally { cloud.close() }
    }
    @Test fun wordsPutBackBehindOnesStillUnderlinedAreNoStepOfTheirs() {
        open(); keyboard { commitText("one ", 1); setComposingText("two", 1) }; keyboard { setSelection(1, 1) }; val scope = h.graph.scope
        compose.runOnUiThread { scope.launch { h.graph.drafts.putBack({ key }, "gone words") } }; until { "gone" in draft() }; compose.waitForIdle()
        holds("one two\n\ngone words"); repeat(3) { z() }; again(); holds("one two\n\ngone words"); writes("!"); holds("one two\n\ngone words!"); z(); holds("one two\n\ngone words")
    }
}
