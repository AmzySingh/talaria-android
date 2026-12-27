package app.talaria.ui

import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import app.talaria.fake.FakeHermes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** WRITE-12: the "/" menu lists skills first, and no command that surely can't work. HAND-13: its keys, from a real keyboard only. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class SlashMenuTest : WriteBoxTest() {
    init { local.skills = listOf("backup-check" to "Check the backups", "disk-report" to "What fills the disks") }
    private val asked: (FakeHermes.Session) -> Unit = { s -> with(local) { s.addMessage(msg("user", "Which disk is full?")); s.addMessage(msg("assistant", "The first one.")) } }

    private fun rows() = nodes(androidx.compose.ui.test.SemanticsMatcher("a row of the menu") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("slash-") == true })
    private fun listed() = rows().map { it.config[SemanticsProperties.TestTag].removePrefix("slash-") }
    /** The history may still be on its way, and until it is here nothing is sure. */
    private fun lists(what: List<String>) { runCatching { until(8_000) { listed() == what } }; assertEquals(what, listed()); idle() }
    private fun marked() = rows().filter { it.config.getOrNull(SemanticsProperties.StateDescription) == "Selected" }.map { it.config[SemanticsProperties.TestTag].removePrefix("slash-") }.singleOrNull()
    private fun put(t: String) { compose.onNodeWithTag("composer").performTextClearance(); type(t) }
    private fun menu(t: String = "/") { put(t); until { hasTag("slashMenu") }; if (t == "/") until { "/disk-report" in listed() }; idle() }

    private fun event(action: Int, code: Int, repeat: Int = 0, meta: Int = 0, real: Boolean = true) = androidx.compose.ui.input.key.KeyEvent(
        KeyEvent(0L, 0L, action, code, repeat, meta, if (real) 3 else -1, 0, if (real) KeyEvent.FLAG_FROM_SYSTEM else KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE, InputDevice.SOURCE_KEYBOARD))
    private fun down(code: Int, repeat: Int = 0, meta: Int = 0, real: Boolean = true) = compose.onNodeWithTag("composer").performKeyPress(event(KeyEvent.ACTION_DOWN, code, repeat, meta, real))
    private fun press(code: Int, meta: Int = 0, real: Boolean = true) { down(code, 0, meta, real); if (hasTag("composer")) compose.onNodeWithTag("composer").performKeyPress(event(KeyEvent.ACTION_UP, code, 0, meta, real)); idle() }

    // ---- what is listed ----

    @Test fun aChatWithoutAMessageListsWhatCanWork() {
        local.newSession("Web server"); h = UiHarness("Local" to local, timing = timing); show(); until { hasTag("newChat") }; idle(); tap("newChat"); until { hasTag("composer") }; idle()
        menu(); lists(listOf("/backup-check", "/disk-report", "/new", "/model"))
        val tops = nodes(androidx.compose.ui.test.hasText("Skills")).single().boundsInRoot.top to nodes(androidx.compose.ui.test.hasText("Commands")).single().boundsInRoot.top
        assertTrue("skills first $tops", tops.first < tops.second)
        // Typed in full they are still the app's own, with the same answer as ever; the menu says it before.
        for ((command, words) in listOf("/stop" to "Nothing is running", "/title" to "Send a message first", "/Branch" to "Send a message first", "/retry" to "Nothing to send again")) {
            menu(command); assertEquals(command, emptyList<String>(), listed()); assertTrue(command, has(words)); assertFalse(command, has("No matching command"))
            send(); until { box() == "" && has(words) }; idle(); settle(300)
        }
        menu("/nothing"); assertTrue(has("No matching command"))
        assertTrue("nothing went to the agent", local.runs.isEmpty())
    }

    @Test fun aChatWithAMessageListsAllButStopUntilATaskRuns() {
        chat(prepare = asked); menu(); lists(listOf("/backup-check", "/disk-report", "/new", "/model", "/retry", "/title", "/branch"))
        put("Go on"); send(); until { live()?.runId != null }; idle()
        menu(); lists(listOf("/backup-check", "/disk-report", "/new", "/model", "/stop", "/retry", "/title", "/branch"))
        compose.onNodeWithTag("slash-/stop").performScrollTo().performClick(); until { posts("/stop") == 1 }
    }

    /** Its whole history is here and holds none of the owner's messages: only then /retry goes. */
    @Test fun retryIsNotListedWithNothingOfTheOwnersInTheChat() { chat { s -> with(local) { s.addMessage(msg("assistant", "Good morning.")) } }; until { has("Good morning.") }; menu(); lists(listOf("/backup-check", "/disk-report", "/new", "/model", "/title", "/branch")) }

    /** Still loading, or it couldn't be read: not sure, so the commands stay. */
    @Test fun notSureTheCommandStays() {
        val held = java.util.concurrent.CountDownLatch(1); local.messagesHeld.set(held)
        chat { s -> with(local) { s.addMessage(msg("assistant", "Good morning.")) } }
        menu(); assertTrue("loading", "/retry" in listed())
        local.reachable = false; held.countDown(); local.dropAllConnections(); until { !has("Good morning.") && has("Web server") }; settle(600)
        menu(); assertTrue("not read", "/retry" in listed()); menu("/retry"); assertFalse(has("Nothing to send again")); assertTrue(local.runs.isEmpty())
    }

    /** The task ends with the menu open: /stop goes and the rows move. A tap on its way then does nothing; a moment later one works. */
    @Test fun aRowThatSlidesUnderAFingerIsNotHit() {
        val run = working(); menu(); assertTrue("/stop" in listed())
        compose.mainClock.autoAdvance = false; run.finish(output = "Moved.")
        val end = System.currentTimeMillis() + 10_000; while ("/stop" in listed() && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame(); Thread.sleep(3) }
        assertFalse("/stop" in listed())
        compose.onNodeWithTag("slash-/backup-check").performClick(); down(KeyEvent.KEYCODE_ENTER); compose.mainClock.advanceTimeByFrame()
        assertEquals("not that tap, nor that Enter", "/", box())
        compose.mainClock.autoAdvance = true; idle(); compose.onNodeWithTag("slash-/backup-check").performClick(); idle(); assertEquals("/backup-check ", box())
    }

    // What stands under the menu moves its rows too, with the list as it was.
    private fun row(c: String) = compose.onNodeWithTag("slash-$c").fetchSemanticsNode().boundsInRoot
    private fun frames(n: Int = 1) = repeat(n) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame(); Thread.sleep(3) }
    /** After [change], a finger on its way to where [aimed] stood comes down in the first frame in which [hit] is there instead: the words stay, and nothing goes. Once all stands still a tap works again. */
    private fun slides(aimed: String, hit: String?, change: () -> Unit) {
        val at = row(aimed).center; val words = box(); val stops = posts("/stop"); compose.mainClock.autoAdvance = false; change()
        val end = System.currentTimeMillis() + 10_000
        fun there() = if (hit != null) row(hit).contains(at) else !row(aimed).contains(at)
        while (!there() && System.currentTimeMillis() < end) frames(); assertTrue("the rows moved", there())
        val finger = hit?.let { at } ?: row(aimed).center
        compose.onRoot().performTouchInput { down(finger); up() }; down(KeyEvent.KEYCODE_ENTER); frames(3)
        compose.mainClock.autoAdvance = true; settle(); assertEquals("not that tap, nor that Enter", words, box()); assertEquals(stops, posts("/stop"))
        idle(); compose.onNodeWithTag("slash-$aimed").performScrollTo().performClick(); idle()
        if (aimed == "/model") until { has("Model for this chat") } else assertEquals("$aimed ", box())
    }
    @Test fun anApprovalThatPushesTheMenuUpPutsNoStopUnderAFinger() { val run = working(); menu(); slides("/model", "/stop") { run.approval("a1", "sudo reboot", "Reboot.") } }
    @Test fun aTaskThatEndsMovesRowsThatStayTheSame() {
        local.skills = listOf("release-notes" to "Writes them", "restart-check" to "Looks after a restart"); val run = working(); menu("/re"); until { listed().size == 3 }; idle()
        slides("/release-notes", null) { run.finish(output = "Moved.") }
    }
    /** The owner's own letters move the rows as well, and the choices for a task may come with the first: a tap right after is theirs. */
    @Test fun theOwnersOwnTypingHoldsNothing() {
        working(); menu(); put(""); compose.mainClock.autoAdvance = false; compose.onNodeWithTag("composer").performTextInput("/d"); frames(15)
        compose.onNodeWithTag("slash-/disk-report").performClick(); frames(3); assertEquals("/disk-report ", box())
    }

    // ---- its keys ----

    @Test fun enterOnAHalfTypedCommandPicksItAndSendsNothing() {
        chat(prepare = asked); menu("/mo"); assertNull("no mark before a key", marked()); press(KeyEvent.KEYCODE_ENTER)
        until { has("Model for this chat") }; assertTrue(local.runs.isEmpty())
    }

    @Test fun upAndDownMoveAndTabPicks() {
        chat(prepare = asked); menu(); assertNull(marked()); put("")
        press(KeyEvent.KEYCODE_SLASH); if (box().isEmpty()) type("/"); until { "/disk-report" in listed() }; idle(); assertEquals("typed on a real keyboard: marked from the start", "/backup-check", marked()); put(""); menu(); assertNull(marked())
        press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals("/backup-check", marked()); press(KeyEvent.KEYCODE_DPAD_UP); assertEquals("/backup-check", marked())
        press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals("/disk-report", marked())
        repeat(9) { press(KeyEvent.KEYCODE_DPAD_DOWN) }; assertEquals("/branch", marked()); compose.onNodeWithTag("slash-/branch").assertIsDisplayed()
        type("d"); assertEquals("other words: the top match", "/disk-report", marked())
        // Held down it is no new line in the box, nor a second pick.
        down(KeyEvent.KEYCODE_TAB); down(KeyEvent.KEYCODE_TAB, repeat = 1); down(KeyEvent.KEYCODE_TAB, repeat = 2); idle(); assertEquals("/disk-report ", box()); assertTrue(local.runs.isEmpty())
    }

    /** /retry sends at once: by a key it is only put in the box, however often. Ctrl+Enter sends it, as ever. */
    @Test fun aKeyOnlyPutsRetryInTheBox() {
        chat(prepare = asked); menu("/re"); assertEquals("a skill that only holds the letters is listed", listOf("/disk-report", "/retry"), listed()); press(KeyEvent.KEYCODE_ENTER); assertEquals("/retry", box()); press(KeyEvent.KEYCODE_ENTER); settle(500); assertEquals("/retry", box()); assertTrue(local.runs.isEmpty())
        press(KeyEvent.KEYCODE_ENTER, meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON); until { local.runs.isNotEmpty() }; assertEquals("Which disk is full?", local.latestRun().input)
    }

    @Test fun escClosesTheMenuUntilTheWordsChange() {
        chat(prepare = asked); menu("/d"); press(KeyEvent.KEYCODE_ESCAPE); assertFalse(hasTag("slashMenu")); assertEquals("/d", box()); assertTrue(hasTag("composer"))
        type("i"); assertTrue(hasTag("slashMenu")); press(KeyEvent.KEYCODE_ESCAPE); put("/d"); assertTrue(hasTag("slashMenu"))
    }

    /** A command typed in full is the one Enter means, also where a skill begins the same; one that isn't listed says why, and goes nowhere. */
    @Test fun enterOnACommandTypedInFullIsThatCommand() {
        local.skills = listOf("stop-services" to "Stops them", "model-check" to "Checks them")
        chat(prepare = asked); menu("/stop"); until { "/stop-services" in listed() }; idle(); assertTrue(has("Nothing is running")); press(KeyEvent.KEYCODE_ENTER); until { box() == "" }; assertTrue(has("Nothing is running"))
        menu("/model"); press(KeyEvent.KEYCODE_ENTER); until { has("Model for this chat") }; assertTrue(local.runs.isEmpty())
    }

    /** What an on-screen keyboard sends is typing, as before: it picks nothing. With Shift neither. */
    @Test fun theKeysOfAnOnScreenKeyboardAreNotTheMenus() {
        chat(prepare = asked); menu("/mo"); press(KeyEvent.KEYCODE_ENTER, real = false); assertFalse(has("Model for this chat")); assertEquals("/mo\n", box())
        menu("/mo"); press(KeyEvent.KEYCODE_ENTER, meta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON); assertFalse(has("Model for this chat")); assertTrue(local.runs.isEmpty())
    }

    /** The focus stays in the box: one spot that is always there says the row Up or Down came to. */
    @Test fun upAndDownSayTheRow() {
        fun said() = nodes(androidx.compose.ui.test.hasTestTag("slashSaid")).single().config.also { assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, it[SemanticsProperties.LiveRegion]) }.getOrNull(SemanticsProperties.ContentDescription)?.single()
        chat(prepare = asked); menu(); assertNull(said())
        press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals("/backup-check, Check the backups", said()); press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals("/disk-report, What fills the disks", said())
        type("n"); assertNull("typing says nothing", said())
    }

    /** Held down on /new, Enter is no new line in the new chat's box. */
    @Test fun aKeyHeldOnNewWritesNothingInTheNewChat() {
        chat(prepare = asked); menu("/new"); down(KeyEvent.KEYCODE_ENTER); until { box() == "" && !has("Which disk is full?") }; idle()
        down(KeyEvent.KEYCODE_ENTER, repeat = 1); down(KeyEvent.KEYCODE_ENTER, repeat = 2); idle(); assertEquals("", box())
    }

    // ---- how it looks: 320 dp, twice the text ----
    @Test @Config(qualifiers = "w320dp-h568dp-night-xhdpi") fun atTwiceTheTextTheMarkedRowIsSeen() {
        chat(scale = 2f, prepare = asked); menu(); repeat(4) { press(KeyEvent.KEYCODE_DPAD_DOWN) }; assertEquals("/model", marked()); compose.onNodeWithTag("slash-/model").assertIsDisplayed()
        assertTrue(rows().all { it.size.height >= 96 })
    }
}
