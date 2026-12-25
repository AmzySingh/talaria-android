package app.talaria.ui

import android.app.Notification
import android.app.NotificationManager
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import app.talaria.api.SessionDto
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.notify.Notifier
import app.talaria.run.ModelChoice
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** What is new and what isn't any more: a chat left open while the app was away, and an archived chat. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class BackInFrontTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end } }
    /** From another thread: a store waited for on the main thread can hang the test. */
    private fun unread(h: UiHarness): Set<String> { var out: Set<String>? = null; Thread { out = runBlocking { h.graph.store.unread.first() } }.start(); until { out != null }; return out!! }
    private fun mark(h: UiHarness, key: String) { val w = Thread { runBlocking { h.graph.store.setUnread(key, true) } }.apply { start() }; until { !w.isAlive } }
    private fun notices(h: UiHarness) = Shadows.shadowOf(h.context.getSystemService(NotificationManager::class.java)).allNotifications.map { it.extras.getString(Notification.EXTRA_TITLE) }
    private fun run(h: UiHarness, s: FakeHermes.Session): FakeHermes.Run {
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "check disks", ModelChoice(null, null, null))) }
        until { local.runs.isNotEmpty() && h.graph.runs.states.value.any { it.runId != null } }
        return local.latestRun()
    }

    // ---- AND-3, AND-4: the chat was open when the app went away ----

    /** The chat on screen, then the app away; its task finishes and the phone says so. */
    private fun finishedWhileAway(nav: Navigator = Navigator(Screen.List), reads: HeldReads? = null): Pair<UiHarness, String> {
        val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello there.")) } }
        val h = UiHarness("Local" to local, wrap = { reads?.apply { inner = it } ?: it }); val key = chatKey("agent-0", s.id)
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav) } }
        until { compose.onAllNodes(hasText("Web server")).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnUiThread { h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", s.id) }
        until { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() && h.graph.runs.isShown(key) }
        val r = run(h, s)
        compose.runOnUiThread { h.graph.keepAlive.value = true; h.graph.foreground.value = false }
        r.finish(output = "Plenty of space.")
        until { h.graph.runs.states.value.none { !it.synced } } // all of it while away
        Notifier.notice(h.context, Notifier.CH_DONE, "Web server: done", "Plenty of space.", "agent-0", s.id)
        assertEquals(listOf("Web server: done"), notices(h))
        return h to key
    }

    /** Opened and straight back, before the phone could write it down: read all the same. */
    @Test fun aChatOpenedForAMomentIsRead() {
        val s = local.newSession("Web server"); val h = UiHarness("Local" to local); val key = chatKey("agent-0", s.id); until { h.graph.agents.value.isNotEmpty() }
        mark(h, key); assertEquals(setOf(key), unread(h))
        compose.runOnUiThread {
            val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
            app.talaria.chat.ChatModel(h.graph, screen, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id)).close()
            screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        }
        until { unread(h).isEmpty() }
    }

    @Test fun aTaskThatFinishesWhileAwayLeavesTheOpenChatUnread() {
        val (h, key) = finishedWhileAway()
        until { key in unread(h) && h.graph.home.face.value.toRead == 1 }
    }

    @Test fun backInFrontTheOpenChatIsReadAndItsNoticeGoes() {
        val (h, key) = finishedWhileAway()
        compose.runOnUiThread { h.graph.foreground.value = true }
        until { notices(h).isEmpty() }
        until { key !in unread(h) }
        until { h.graph.home.face.value.toRead == 0 }
    }

    @Test fun behindTheAppLockOnlyOnceUnlocked() {
        val (h, key) = finishedWhileAway()
        until { key in unread(h) }
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle(300)
        compose.runOnUiThread { h.graph.foreground.value = true }; settle(800)
        assertEquals("not seen yet", listOf("Web server: done"), notices(h)); assertTrue(key in unread(h))
        compose.runOnUiThread { h.graph.lock.unlocked() }
        until { notices(h).isEmpty() }
        until { key !in unread(h) }
    }

    private fun tap(h: UiHarness, sid: String) { h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", sid) }

    /** The app opens on another chat: what the phone said of the one left open hasn't been seen. */
    @Test fun anotherChatsNoticeTappedLeavesTheOpenChatsOwn() {
        val (h, key) = finishedWhileAway(); val other = local.newSession("Backups")
        until { key in unread(h) }
        compose.runOnUiThread { tap(h, other.id); h.graph.foreground.value = true }
        until { h.graph.runs.isShown(chatKey("agent-0", other.id)) }; settle(800)
        assertEquals(listOf("Web server: done"), notices(h)); assertEquals(setOf(key), unread(h))
    }

    @Test fun alsoOnceUnlocked() {
        val (h, key) = finishedWhileAway(); val other = local.newSession("Backups")
        until { key in unread(h) }
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle(300)
        compose.runOnUiThread { tap(h, other.id); h.graph.foreground.value = true }; settle(500)
        compose.runOnUiThread { h.graph.lock.unlocked() }
        until { h.graph.runs.isShown(chatKey("agent-0", other.id)) }; settle(800)
        assertEquals(listOf("Web server: done"), notices(h)); assertEquals(setOf(key), unread(h))
    }

    @Test fun itsOwnNoticeTappedItIsRead() {
        val (h, key) = finishedWhileAway()
        until { key in unread(h) }
        compose.runOnUiThread { tap(h, key.substringAfter('/')); h.graph.foreground.value = true }
        until { notices(h).isEmpty() && key !in unread(h) }
    }

    /** The working notice for several tasks: its sheet lists what runs, not what finished in the chat under it. */
    @Test fun underTheTasksSheetOnlyOnceItCloses() {
        val (h, key) = finishedWhileAway()
        until { key in unread(h) }
        compose.runOnUiThread { h.graph.tasksRequest.value = Any(); h.graph.foreground.value = true }
        until { compose.onAllNodes(hasTestTag("tasksTitle")).fetchSemanticsNodes().isNotEmpty() }; settle(800)
        assertEquals(listOf("Web server: done"), notices(h)); assertEquals(setOf(key), unread(h))
        compose.runOnUiThread { h.graph.tasksOpen.value = false }
        until { notices(h).isEmpty() && key !in unread(h) }
    }

    /** From that sheet to another chat: the one under it was never shown. */
    @Test fun fromTheTasksSheetToAnotherChatLeavesTheOpenChatsOwn() {
        val (h, key) = finishedWhileAway(); val other = local.newSession("Backups")
        until { key in unread(h) }
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], other.id, "back up", ModelChoice(null, null, null))) }
        until { h.graph.runs.states.value.any { it.sessionId == other.id && it.runId != null } }
        compose.runOnUiThread { h.graph.tasksRequest.value = Any(); h.graph.foreground.value = true }
        val row = "task-" + h.graph.runs.states.value.first { it.sessionId == other.id }.localId
        until { compose.onAllNodes(hasTestTag(row)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(row).performClick()
        until { h.graph.runs.isShown(chatKey("agent-0", other.id)) }; settle(800)
        h.graph.seen("agent-0", key.substringAfter('/'), 9); settle(300) // its own reading, asked for before, is answered only now
        assertTrue(compose.onAllNodes(hasTestTag("tasksTitle")).fetchSemanticsNodes().isEmpty())
        assertEquals(listOf("Web server: done"), notices(h)); assertEquals(setOf(key), unread(h))
    }

    /** A chat that is left stays drawn until the next frame. A reading of its own, asked for before, that is answered just then doesn't make it read. */
    private fun answeredAsItIsLeft(leave: (Navigator, Screen.Chat) -> Unit) {
        val nav = Navigator(Screen.List); val (h, key) = finishedWhileAway(nav); val other = local.newSession("Backups")
        until { key in unread(h) }
        compose.runOnUiThread { h.graph.foreground.value = true; leave(nav, Screen.Chat("agent-0", SessionDto(other.id))); h.graph.seen("agent-0", key.substringAfter('/'), 9) }
        until { h.graph.runs.isShown(chatKey("agent-0", other.id)) }; settle(300)
        assertEquals(setOf(key), unread(h))
    }
    @Test fun aReadingAnsweredAsAnotherChatTakesItsPlaceLeavesItUnread() = answeredAsItIsLeft { nav, other -> nav.reset(Screen.List); nav.push(other) }
    @Test fun aReadingAnsweredAsAnotherChatOpensOverItLeavesItUnread() = answeredAsItIsLeft { nav, other -> nav.push(other.copy(jumped = true)) }

    /** Storage whose reads, begun while [gate] is there, are only answered once it opens. */
    private class HeldReads : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
        lateinit var inner: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
        @Volatile var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override val data get() = kotlinx.coroutines.flow.flow { gate?.await(); inner.data.collect { emit(it) } }
        override suspend fun updateData(transform: suspend (t: androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = inner.updateData(transform)
    }

    /** Back in the app the phone has said what is new in the chat left open, but no frame has shown it yet, and another chat takes its place: an answer in that moment doesn't make it read. */
    @Test fun leftBeforeTheFirstFrameItIsNotRead() {
        val reads = HeldReads(); val nav = Navigator(Screen.List); val (h, key) = finishedWhileAway(nav, reads); val other = local.newSession("Backups")
        until { key in unread(h) }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); reads.gate = gate
        compose.runOnUiThread { h.graph.foreground.value = true }; settle(500) // the chat asks what is new in it, and waits
        assertTrue(h.graph.looking.isEmpty())
        compose.mainClock.autoAdvance = false // no frame from here on
        reads.gate = null; gate.complete(Unit)
        val end = System.currentTimeMillis() + 1500
        while (h.graph.looking.isEmpty() && System.currentTimeMillis() < end) { compose.mainClock.scheduler.runCurrent(); ShadowLooper.idleMainLooper(); Thread.sleep(5) }
        compose.runOnUiThread { nav.reset(Screen.List); nav.push(Screen.Chat("agent-0", SessionDto(other.id))); h.graph.seen("agent-0", key.substringAfter('/'), 9) }
        compose.mainClock.autoAdvance = true
        until { h.graph.runs.isShown(chatKey("agent-0", other.id)) }; settle(300)
        assertEquals(setOf(key), unread(h)); assertEquals(listOf("Web server: done"), notices(h))
    }

    /** As before: in front, a chat being looked at isn't news. */
    @Test fun inFrontTheOpenChatIsNotUnread() {
        val s = local.newSession("Web server"); val h = UiHarness("Local" to local); val key = chatKey("agent-0", s.id)
        until { h.graph.agents.value.isNotEmpty() }
        h.graph.runs.show(this, key)
        val r = run(h, s); r.finish(output = "Plenty of space.")
        until { h.graph.runs.states.value.none { it.outcome == null } }; settle(500)
        assertEquals(emptySet<String>(), unread(h))
    }

    // ---- DATA-2: an archived chat isn't waiting to be read ----

    private fun archive(h: UiHarness, s: FakeHermes.Session): Toaster {
        val toaster = Toaster(); var done: Boolean? = null
        compose.runOnUiThread { h.scope.launch { done = ChatActions(h.graph, toaster).close(h.graph.agents.value[0], SessionDto(s.id)) {} } }
        until { done != null }; assertEquals(true, done)
        return toaster
    }
    private fun undo(t: Toaster) { until { t.pending != null }; compose.runOnUiThread { t.pending!!.onAction!!() }; until { local.sessions.values.none { it.archived } } }

    @Test fun anArchivedChatIsNotCountedAsUnreadAndUndoBringsTheMarkBack() {
        val s = local.newSession("Old"); val h = UiHarness("Local" to local); val key = chatKey("agent-0", s.id)
        until { h.graph.agents.value.isNotEmpty() }
        mark(h, key); until { h.graph.home.face.value.toRead == 1 }
        val toaster = archive(h, s)
        until { h.graph.home.face.value.toRead == 0 }
        assertEquals(emptySet<String>(), unread(h))
        undo(toaster)
        until { unread(h) == setOf(key) }
    }

    @Test fun undoingTheArchiveOfAReadChatLeavesItRead() {
        val s = local.newSession("Old"); val h = UiHarness("Local" to local)
        until { h.graph.agents.value.isNotEmpty() }
        undo(archive(h, s)); settle(400)
        assertEquals(emptySet<String>(), unread(h))
    }

    /** "Archive anyway" while its task runs: its end doesn't put the hidden chat on the widget for ever. */
    @Test fun aTaskThatEndsInAnArchivedChatDoesNotMarkIt() {
        val s = local.newSession("Old"); val h = UiHarness("Local" to local); val key = chatKey("agent-0", s.id)
        until { h.graph.agents.value.isNotEmpty() }
        val r = run(h, s)
        val toaster = archive(h, s)
        r.finish(output = "Plenty of space.")
        until { h.graph.runs.states.value.none { it.outcome == null } }; settle(500)
        assertEquals(emptySet<String>(), unread(h)); assertEquals(0, h.graph.home.face.value.toRead)
        undo(toaster) // then it is news after all
        until { unread(h) == setOf(key) }
    }
}
