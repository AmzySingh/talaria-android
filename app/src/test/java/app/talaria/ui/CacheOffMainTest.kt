package app.talaria.ui

import app.talaria.run.send
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.talaria.api.MessageDto
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.data.ChatCache
import app.talaria.fake.FakeHermes
import app.talaria.ui.common.Toaster
import app.talaria.ui.list.ChatListModel
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 1.9.5: the saved copy of a chat and of the list is read and written off the main thread, and what it holds comes too late
 * to replace what the agent has said meanwhile. The saved file is a pipe that gives nothing until the test lets it: read on
 * the main thread, the screen would stand still until then.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class CacheOffMainTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    /** A pipe where the cache keeps what [save] writes. It gives that only when [Pipe.release]d, or by itself after a few seconds. */
    private inner class Pipe(h: UiHarness, save: (ChatCache) -> Unit) {
        private val words: String
        val file: File
        private val released = AtomicBoolean()
        @Volatile var byItself = false; private set
        init {
            val scratch = Files.createTempDirectory("saved").toFile()
            save(ChatCache(scratch)); val f = scratch.listFiles()!!.single()
            words = f.readText(); file = File(File(h.folder, "cache"), f.name); scratch.deleteRecursively(); file.delete() // the app's own copy, if any
            assertEquals(0, ProcessBuilder("mkfifo", file.path).start().waitFor())
            Thread { Thread.sleep(3_000); if (!released.getAndSet(true)) { byItself = true; give() } }.apply { isDaemon = true }.start()
        }
        // Gone before the read ends: the app's next write makes a plain file instead of waiting on the pipe.
        private fun give() { java.io.FileOutputStream(file).use { it.write(words.toByteArray()); file.delete() } }
        fun release() { if (!released.getAndSet(true)) give() }
    }

    @Test fun aChatsSavedCopyIsReadOffTheMainThreadAndComesTooLateToReplaceTheAgents() {
        val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Fresh from the agent")) } }
        val h = UiHarness("Local" to local); until { h.graph.agents.value.isNotEmpty() }
        val pipe = Pipe(h) { it.putMessages("agent-0", s.id, listOf(MessageDto(id = JsonPrimitive(999), role = "assistant", content = JsonPrimitive("Stale from the phone")))) }
        val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id))
        until { m.history.any { it.text == "Fresh from the agent" } }
        pipe.release()
        until { pipe.file.isFile } // the agent's rows are saved after the read: it is over
        compose.waitForIdle()
        assertFalse("the saved chat was read on the main thread", pipe.byItself)
        assertEquals(listOf("Hi", "Fresh from the agent"), m.history.map { it.text })
    }

    @Test fun theListsSavedCopyIsReadOffTheMainThreadAndComesTooLateToReplaceTheAgents() {
        local.newSession("Fresh chat")
        val h = UiHarness("Local" to local); until { h.graph.agents.value.isNotEmpty() }
        val pipe = Pipe(h) { it.putSessions("agent-0", listOf(SessionDto("old", title = "Stale chat"))) }
        val list = ChatListModel(h.graph, h.scope)
        list.refresh(withHealth = false)
        until { list.rows(h.graph.agents.value).isNotEmpty() }
        pipe.release()
        until { pipe.file.isFile }
        compose.waitForIdle()
        assertFalse("the saved list was read on the main thread", pipe.byItself)
        assertEquals(listOf("Fresh chat"), list.rows(h.graph.agents.value).map { it.title })
    }

    /** Review F1: a notification's tap waits for the saved list (for the chat's title) and still opens the chat. */
    @Test fun aNotificationTapOpensTheChatAfterTheSavedListIsRead() {
        val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Hello")) } }
        val h = UiHarness("Local" to local)
        compose.setContent { app.talaria.ui.theme.TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; Thread.sleep(300); compose.waitForIdle() // the list is in, and saved
        val pipe = Pipe(h) { it.putSessions("agent-0", listOf(SessionDto(s.id, title = "Web server"))) }
        h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", s.id)
        repeat(5) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle(); Thread.sleep(50) } // frames go by while it is read
        pipe.release()
        until { compose.onAllNodes(androidx.compose.ui.test.hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(pipe.byItself)
    }

    /** Review F2: the chat is deleted on the agent, then its screen goes while the phone forgets it: it is forgotten all the same. */
    @Test fun aDeletedChatIsForgottenAlthoughItsScreenWentMeanwhile() {
        val s = local.newSession("Web server")
        val h = UiHarness("Local" to local); until { h.graph.agents.value.isNotEmpty() }
        val key = app.talaria.data.chatKey("agent-0", s.id)
        h.graph.keptReplies.set(key, "x", app.talaria.data.KeptReply("go", 1000, "The disk"))
        h.graph.cache.putMessages("agent-0", s.id, listOf(MessageDto(id = JsonPrimitive(1), role = "user", content = JsonPrimitive("go"))))
        val saved = File(h.folder, "cache").listFiles { f -> f.name.startsWith("m_") }!!.single() // goes first when the phone forgets the chat
        val pipe = Pipe(h) { it.putSessions("agent-0", listOf(SessionDto(s.id, title = "Web server"))) } // then the list is read: held there
        val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
        screen.launch { ChatActions(h.graph, Toaster()).delete(h.graph.agents.value.single(), SessionDto(s.id)) }
        until { !local.sessions.containsKey(s.id) && !saved.exists() }
        screen.cancel() // Back
        val t0 = System.nanoTime(); val gone = h.graph.cache.gone("agent-0", s.id); val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("gone() waited $ms ms behind the disk", gone && ms < 1000) // round 3: marked before the disk work, read without the lock
        pipe.release(); until { pipe.file.isFile }; compose.waitForIdle()
        assertEquals(emptyMap<String, app.talaria.data.KeptReply>(), h.graph.keptReplies.of(key))
    }

    /** Review F3: an empty saved copy, the agent out of reach: the screen says it couldn't load, not that it shows saved messages. */
    @Test fun anEmptySavedChatIsNotCalledSavedMessages() {
        val s = local.newSession("Web server"); local.messagesFail = true
        val h = UiHarness("Local" to local); until { h.graph.agents.value.isNotEmpty() }
        val pipe = Pipe(h) { it.putMessages("agent-0", s.id, emptyList()) }
        val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id))
        until { m.loadError != null }
        pipe.release(); until { m.savedRead }; compose.waitForIdle()
        assertTrue(m.loadError != null); assertFalse(m.showingSaved)
    }

    /** Review R1: a notice's chat title, and whether a chat is gone, don't wait while the cache is busy on the disk. */
    @Test fun noticesDoNotWaitForTheDisk() {
        val s = local.newSession("Web server")
        val h = UiHarness("Local" to local); until { h.graph.agents.value.isNotEmpty() }
        h.graph.cache.putSessions("agent-0", listOf(SessionDto(s.id, title = "Web server")))
        val held = java.util.concurrent.CountDownLatch(1); val done = java.util.concurrent.CountDownLatch(1)
        Thread { synchronized(h.graph.cache) { held.countDown(); done.await(5, java.util.concurrent.TimeUnit.SECONDS) } }.start()
        held.await()
        val t0 = System.nanoTime()
        val title = h.graph.names.chat("agent-0", s.id, "go")
        val gone = app.talaria.notify.gone(h.graph, "agent-0", s.id) // a Stop notice's
        val ms = (System.nanoTime() - t0) / 1_000_000
        done.countDown()
        assertTrue("waited $ms ms", ms < 1000); assertEquals("Web server", title); assertFalse(gone)
        // and after a restart the title is known again, read off the main thread
        val again = UiHarness("Local" to local, restartOf = h)
        until { again.graph.names.chat("agent-0", s.id, "go") == "Web server" }
    }

    /** Round 3: Delete is asked, the agent deletes, and the owner leaves the chat before its answer comes: it is forgotten here too. */
    @Test fun aChatLeftWhileItIsBeingDeletedIsForgottenHere() {
        val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Hello")) } }
        val h = UiHarness("Local" to local)
        val key = app.talaria.data.chatKey("agent-0", s.id)
        h.graph.keptReplies.set(key, "x", app.talaria.data.KeptReply("go", 1000, "The disk"))
        compose.setContent { app.talaria.ui.theme.TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }
        compose.onNodeWithText("Web server").performClick(); until { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Delete…") }
        compose.onNodeWithText("Delete…").performClick(); until { has("Delete this chat?") }
        local.deleteDelayMs = 1500
        compose.onNode(hasText("Delete") and hasClickAction()).performClick()
        until { !local.sessions.containsKey(s.id) } // deleted there; the answer is on its way
        compose.onNodeWithContentDescription("Back to chats").performClick() // the chat's screen goes meanwhile
        until { h.graph.keptReplies.of(key).isEmpty() }
    }

    /** Round 3: a task that ended while the app was killed: its notice at the next start names the chat, though the saved list is slow to read. */
    @Test fun aRestoredTasksNoticeNamesTheChat() {
        val s = local.newSession("Backups")
        val first = UiHarness("Local" to local); until { first.graph.agents.value.isNotEmpty() }
        val agent = first.graph.agents.value.single()
        first.graph.runs.send(agent, s.id, "Check backups", app.talaria.run.ModelChoice(null, null, null)); until { local.runs.size == 1 }
        val run = local.latestRun()
        until { kotlinx.coroutines.runBlocking { first.graph.store.activeRuns().any { it.runId != null } } }
        first.graph.runs.trackers.value.forEach { first.graph.runs.release(it) } // killed
        run.finish(output = "All backups finished.")
        val pipe = Pipe(first) { it.putSessions("agent-0", listOf(SessionDto(s.id, title = "Backups"))) }
        val again = UiHarness("Local" to local, restartOf = first)
        again.graph.foreground.value = false
        again.graph.keepAlive.value = true // the foreground service keeps the stream attached
        again.graph.runs.onSettled = { t -> again.graph.javaClass.getDeclaredMethod("onRunSettled", app.talaria.run.RunTracker::class.java).apply { isAccessible = true }.invoke(again.graph, t) }
        app.talaria.notify.Notifier.channels(again.context)
        org.robolectric.Shadows.shadowOf(again.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = again.context.getSystemService(android.app.NotificationManager::class.java)
        val end = System.currentTimeMillis() + 1500; until { System.currentTimeMillis() > end } // restored and over by now, if it doesn't wait
        pipe.release()
        until { org.robolectric.Shadows.shadowOf(nm).allNotifications.isNotEmpty() }
        assertEquals("Done · Backups", org.robolectric.Shadows.shadowOf(nm).allNotifications.single().extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
    }

    /** Round 3: the app locks while a tap's chat is looked up: it opens only once unlocked. */
    @Test fun aTapLookedUpAsTheAppLocksWaitsForTheUnlock() {
        val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Hello")) } }
        val h = UiHarness("Local" to local)
        compose.setContent { app.talaria.ui.theme.TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; Thread.sleep(300); compose.waitForIdle()
        val pipe = Pipe(h) { it.putSessions("agent-0", listOf(SessionDto(s.id, title = "Web server"))) }
        h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", s.id)
        repeat(3) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle(); Thread.sleep(50) } // it is being read
        h.graph.lock.known.value = true; h.graph.locked.value = true // the lock comes on: the screen hasn't seen it yet
        pipe.release(); Thread.sleep(300) // and the read ends
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("kept for after the unlock", "agent-0", h.graph.openRequest.value?.agentId)
        compose.waitForIdle()
        assertTrue("not opened behind the lock", compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isEmpty())
    }
}
