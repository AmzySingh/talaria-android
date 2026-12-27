package app.talaria.ui

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import app.talaria.fake.FakeHermes
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.chat.StepOutputSheet
import app.talaria.ui.list.ChatListModel
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** #56, the tidy-up: small things that each make the app a little plainer to use. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class TidyUpTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun show(): UiHarness {
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }
        return h
    }

    /** A date from an earlier year says which year; this year's don't. */
    @Test fun anOlderDateSaysItsYear() {
        val now = ZonedDateTime.of(2026, 12, 4, 10, 0, 0, 0, ZoneOffset.UTC).toInstant()
        fun at(y: Int, m: Int, d: Int) = ZonedDateTime.of(y, m, d, 9, 0, 0, 0, ZoneOffset.UTC).toEpochSecond().toDouble()
        assertFalse(ChatListModel.timeLabel(at(2026, 1, 12), now, ZoneOffset.UTC).contains("2026"))
        assertTrue(ChatListModel.timeLabel(at(2025, 1, 12), now, ZoneOffset.UTC).endsWith("2025"))
        assertTrue(ChatListModel.timeLabel(at(2025, 12, 1), now, ZoneOffset.UTC).endsWith("2025"))
    }

    /** The chats' search empties and closes with one tap (#193: the box itself opens from the top line). */
    @Test fun theSearchBoxClearsWithOneTap() {
        local.newSession("Disk space on ci-1"); local.newSession("Backup report"); show(); until { has("Backup report") }
        compose.openListSearch()
        compose.onNodeWithTag("search").performTextInput("disk"); until { !has("Backup report") }
        compose.onNodeWithTag("closeSearch").performClick(); until { has("Backup report") }
        assertFalse(hasTag("search"))
    }

    private fun clip(h: UiHarness) = (h.context.getSystemService(android.content.ClipboardManager::class.java)).primaryClip?.getItemAt(0)?.text?.toString()
    private fun chatWithHistory(): UiHarness {
        val s = local.newSession("Disk space on ci-1")
        with(local) { s.addMessage(msg("user", "Why is ci-1 running out of disk?")); s.addMessage(msg("assistant", "**/var** is 91% full.\n\n```sh\ndu -sh /var\n```")) }
        val h = show(); until { has("Disk space on ci-1") }
        compose.onNodeWithText("Disk space on ci-1").performClick(); until { has("91% full") }
        return h
    }

    /** TalkBack can copy exactly what you sent, without a permanent button. */
    @Test fun yourMessageCopiesWithItsAccessibilityAction() {
        val h = chatWithHistory()
        val actions = compose.onNodeWithTag("userBubble").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
        compose.runOnUiThread { actions.single { it.label == "Copy message" }.action() }; until { has("Copied") }
        assertEquals("Why is ci-1 running out of disk?", clip(h))
    }

    /** The chat's menu copies all of it, each message after who said it. */
    @Test fun theWholeChatCopiesFromTheMenu() {
        val h = chatWithHistory()
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Copy whole chat") }
        compose.onNodeWithText("Copy whole chat").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); until { has("Copied 2 messages") }
        assertEquals("You:\nWhy is ci-1 running out of disk?\n\nLocal:\n**/var** is 91% full.\n\n```sh\ndu -sh /var\n```", clip(h))
    }

    private fun titled(name: String) = compose.onAllNodes(hasTestTag("chatTitle") and hasText(name, substring = name.isEmpty()), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** A chat shows its title at the top; renamed or cleared somewhere else, a look back at it says so. */
    @Test fun theTitleAtTheTopFollowsHermes() {
        val s = local.newSession("Disk space on ci-1"); val h = show(); until { has("Disk space on ci-1") }
        compose.onNodeWithText("Disk space on ci-1").performClick(); until { titled("") }
        assertTrue(titled("Disk space on ci-1"))
        s.title = "Disk space, all servers"; h.graph.returns.value += 1 // renamed elsewhere; the app comes back
        until { titled("Disk space, all servers") }
        s.title = null; h.graph.returns.value += 1 // cleared elsewhere
        until { !titled("") }
    }

    /** The models' search box (many models) empties with one tap too. */
    @Test fun theModelSearchClearsWithOneTap() {
        local.modelLists = listOf((1..20).map { "openrouter/model-$it" })
        local.newSession("Disk space on ci-1"); show(); until { has("Disk space on ci-1") }
        compose.onNodeWithText("Disk space on ci-1").performClick(); until { hasTag("picker") }
        compose.onNodeWithTag("picker").performClick(); until { hasTag("modelSearch") }
        assertFalse(hasTag("clearModelSearch"))
        compose.onNodeWithTag("modelSearch").performTextInput("model-7"); until { hasTag("clearModelSearch") && !has("model-12") }
        compose.onNodeWithTag("clearModelSearch").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        until { !hasTag("clearModelSearch") && has("model-12") }
    }

    /** A long helper result: Copy takes all of it; opened, it can close again. */
    @Test fun aHelperResultCopiesAndClosesAgain() {
        val words = "Disk report. " + (1..60).joinToString(" ") { "server-$it ok" }
        val s = local.newSession("Disk check")
        with(local) {
            s.addMessage(msg("user", "Check every server"))
            s.addMessage(msg("assistant", "A helper is on it."))
            s.addMessage(msg("user", "[ASYNC DELEGATION BATCH COMPLETE — deleg_0a1b2c3d]\nA background unit has finished.\n\n--- TASK 1/1: check the servers (status=completed) ---\n$words",
                kotlinx.serialization.json.buildJsonObject { put("display_kind", kotlinx.serialization.json.JsonPrimitive("async_delegation_complete")) }))
        }
        val h = show(); until { has("Disk check") }
        compose.onNodeWithText("Disk check").performClick(); until { hasTag("helperResult") }
        compose.onNodeWithTag("copyHelper").performClick(); until { has("Copied") }
        assertTrue("all of it", clip(h)!!.contains("server-60 ok"))
        assertFalse(hasTag("helperLess"))
        compose.onNodeWithText("Disk report.", substring = true).performClick(); until { hasTag("helperLess") }
        compose.onNodeWithTag("helperLess").performClick(); until { !hasTag("helperLess") }
    }

    /** "Mark as unread" from the list's long press, and from the chat's menu: the row says Unread. */
    @Test fun aChatCanBeMarkedUnreadAgain() {
        local.newSession("Disk space on ci-1"); val b = local.newSession("Backup report"); show(); until { has("Backup report") }
        assertFalse(compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Unread")).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("row-${b.id}").performTouchInput { longClick() }; until { has("Mark as unread") }
        compose.onNodeWithText("Mark as unread").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        until { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Unread")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Disk space on ci-1").performClick(); until { hasTag("composer") }
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Mark as unread") }
        compose.onNodeWithText("Mark as unread").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        until { hasTag("newChat") && compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Unread")).fetchSemanticsNodes().size == 2 }
    }

    /** Marked unread just as a reply finishes: the look that follows it, answering late, doesn't take the mark away. */
    @Test fun aLateLookDoesntUnmarkIt() {
        val s = local.newSession("Disk space on ci-1"); var run: FakeHermes.Run? = null; local.onRunStarted = { run = it }
        show(); until { has("Disk space on ci-1") }
        compose.onNodeWithText("Disk space on ci-1").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { run != null }
        val looks = { local.requests.count { it.method == "GET" && it.path == "/api/sessions/${s.id}" } }
        val before = looks(); local.sessionDelayMs = 2_000; run!!.finish(output = "All done.")
        until { has("All done.") && looks() > before } // the look after the reply is on its way
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Mark as unread") }
        compose.onNodeWithText("Mark as unread").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        until { hasTag("newChat") && compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Unread")).fetchSemanticsNodes().size == 1 }
        Thread.sleep(2_500); until { true }
        assertEquals("still unread", 1, compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Unread")).fetchSemanticsNodes().size)
    }

    /** The / menu's line for /branch says all of it on a phone: it isn't cut. */
    @Test fun branchSaysItEndsThisChat() {
        val line = app.talaria.ui.chat.BUILT_IN_ITEMS.first { it.cmd == "/branch" }.desc
        assertEquals("Copy chat, end this one", line)
    }

    /** Reply actions keep 48 dp targets. */
    @Test fun repliesButtonsMeetThe48dpFloor() {
        chatWithHistory()
        for (label in listOf("Copy answer", "More reply actions", "Ask again: puts your question back in the message box to change")) {
            val n = compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(label)).fetchSemanticsNodes().first()
            val dp = with(androidx.compose.ui.unit.Density(n.layoutInfo.density.density)) { n.size.height.toDp().value to n.size.width.toDp().value }
            assertTrue("$label is $dp", dp.first >= 47.5f && dp.second >= 47.5f)
        }
    }

    /** With app lock on the window is secure, and a sheet opened over it is too (Compose's own dialogs take it). */
    @Test fun aSheetOverASecureWindowIsSecure() {
        chatWithHistory()
        val act = (compose as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activity
        compose.runOnUiThread { act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Rename") }
        val d = org.robolectric.shadows.ShadowDialog.getLatestDialog()!!
        assertTrue("the sheet's window is secure", d.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    /** With app lock on, Settings offers how long away before it asks again; the choice is kept. */
    @Test fun theLockDelayIsChosenInSettings() {
        val h = UiHarness("Local" to local)
        h.write { updateSettings { it.copy(appLock = true) } }
        h.graph.lock.unlocked()
        compose.setContent { TalariaTheme { app.talaria.ui.settings.SettingsScreen(h.graph, onBack = {}, onConfirm = { it() }) } }
        until { hasTag("lockAfter-300") }
        val was = kotlinx.coroutines.runBlocking { h.graph.store.settings.first().lockAfterS }
        chosen(compose.onNodeWithTag("lockAfter-$was"), true); chosen(compose.onNodeWithTag("lockAfter-300"), false)
        compose.onNodeWithTag("lockAfter-300").performClick()
        until { kotlinx.coroutines.runBlocking { h.graph.store.settings.first().lockAfterS } == 300 }
        compose.waitForIdle(); chosen(compose.onNodeWithTag("lockAfter-300"), true); chosen(compose.onNodeWithTag("lockAfter-$was"), false)
    }

    /** A switch tapped just before leaving: the phone is still saving it when the screen goes. */
    @Test fun leavingSettingsAtOnceKeepsTheChoice() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); var slow = false; val asked = java.util.concurrent.atomic.AtomicInteger()
        val h = UiHarness("Local" to local, wrap = { inner -> object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
            override suspend fun updateData(transform: suspend (t: androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences): androidx.datastore.preferences.core.Preferences {
                if (slow) { asked.incrementAndGet(); gate.await() }
                return inner.updateData(transform)
            }
        } })
        h.write { updateSettings { it.copy(appLock = true, answerCards = false) } }; h.graph.lock.unlocked()
        val open = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent { TalariaTheme { if (open.value) app.talaria.ui.settings.SettingsScreen(h.graph, onBack = {}, onConfirm = { it() }) } }
        until { hasTag("lockAfter-300") }; compose.waitForIdle()
        slow = true
        compose.onNodeWithTag("answerCardsSwitch").performClick(); compose.onNodeWithTag("appLockSwitch").performClick(); until { asked.get() >= 2 }
        compose.runOnUiThread { open.value = false }; compose.waitForIdle(); gate.complete(Unit)
        until { kotlinx.coroutines.runBlocking { h.rawStore.settings.first() }.let { it.answerCards && !it.appLock } }
    }

    /** Weakening the lock (off, or a longer wait) asks for the phone's own lock first; not given, nothing changes. Tightening doesn't ask. */
    @Test fun weakeningTheLockAsksFirst() {
        val h = UiHarness("Local" to local)
        h.write { updateSettings { it.copy(appLock = true, lockAfterS = 30) } }
        h.graph.lock.unlocked()
        val asked = java.util.Collections.synchronizedList(mutableListOf<() -> Unit>())
        compose.setContent { TalariaTheme { app.talaria.ui.settings.SettingsScreen(h.graph, onBack = {}, onConfirm = { asked += it }) } }
        until { hasTag("lockAfter-300") }
        compose.onNodeWithTag("lockAfter-300").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("appLockSwitch").performClick(); compose.waitForIdle()
        Thread.sleep(300); compose.waitForIdle()
        val now = kotlinx.coroutines.runBlocking { h.graph.store.settings.first() }
        assertEquals("both asked first", 2, asked.size); assertTrue("still on", now.appLock); assertEquals("still 30 s", 30, now.lockAfterS)
        compose.onNodeWithTag("lockAfter-0").performClick() // tighter: no asking
        until { kotlinx.coroutines.runBlocking { h.graph.store.settings.first().lockAfterS } == 0 }
        assertEquals(2, asked.size)
        compose.runOnUiThread { asked[1]() } // given: off
        until { !kotlinx.coroutines.runBlocking { h.graph.store.settings.first().appLock } }
    }

    /** Find marks the words where they're shown, in replies and in your own messages. */
    @Test fun findMarksTheWords() {
        chatWithHistory()
        compose.openFindBar("is"); compose.mainClock.advanceTimeBy(600)
        until {
            compose.onAllNodes(hasText("is", substring = true, ignoreCase = true), useUnmergedTree = true).fetchSemanticsNodes().count { n ->
                n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { t -> t.spanStyles.any { it.item.background != androidx.compose.ui.graphics.Color.Unspecified && t.text.substring(it.start, it.end).equals("is", ignoreCase = true) } } == true
            } >= 2 // the question ("Why is…") and the reply ("…is 91% full")
        }
    }

    /** A chat a compaction summarised: at the start of what's live, the whole chat (earlier messages too) can be read on its own page. */
    @Test fun earlierSummarisedMessagesCanBeShown() {
        val s = local.newSession("Long chat")
        with(local) {
            s.addMessage(msg("user", "The very first question")); s.addMessage(msg("assistant", "The very first answer"))
            s.addMessage(msg("user", "Summary of the earlier conversation")); s.addMessage(msg("user", "And now?")); s.addMessage(msg("assistant", "Now this."))
            repeat(2) { s.compacted.add(s.messages.removeAt(0)) } // what the compaction summarised: in the display view only
        }
        show(); until { has("Long chat") }
        compose.onNodeWithText("Long chat").performClick(); until { has("Now this.") }
        until { hasTag("showCompacted") }
        assertFalse(has("The very first question"))
        compose.onNodeWithTag("showCompacted").performClick()
        until { hasTag("wholeChat") && has("The very first question") && has("The very first answer") }

    }

    /** A chat nothing was summarised in offers nothing. */
    @Test fun nothingSummarisedOffersNothing() {
        val s = local.newSession("Short chat")
        with(local) { s.addMessage(msg("user", "Hi")); s.addMessage(msg("assistant", "Hello.")) }
        show(); until { has("Short chat") }
        compose.onNodeWithText("Short chat").performClick(); until { has("Hello.") }
        Thread.sleep(500); until { true }
        assertFalse(hasTag("showCompacted"))
    }

    /** A long chat's whole view pages back as it's scrolled up: the oldest summarised message comes. */
    @Test fun theWholeChatPagesBack() {
        val s = local.newSession("Very long chat")
        with(local) {
            (1..40).forEach { s.addMessage(msg(if (it % 2 == 1) "user" else "assistant", "old message $it")) }
            s.addMessage(msg("user", "Latest question")); s.addMessage(msg("assistant", "Latest answer."))
            repeat(40) { s.compacted.add(s.messages.removeAt(0)) }
        }
        show(); until { has("Very long chat") }
        compose.onNodeWithText("Very long chat").performClick(); until { has("Latest answer.") }
        until { hasTag("showCompacted") }; compose.onNodeWithTag("showCompacted").performClick()
        until { hasTag("wholeChat") }
        // Older pages come as the top is reached; the last says it's the start (a load cancelled as the spinner took its place never did).
        until(10_000) { runCatching { compose.onNodeWithTag("wholeChat").performScrollToKey("more") }; has("The start of the chat") }
        assertTrue(has("old message 1"))
        assertEquals("each page asked for once", 2, local.requests.count { it.query["include_compacted"] != null && it.query["limit"] == "30" })
    }
}
