package app.talaria.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.fake.FakeHermes
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Phone storage that is full, or can't be read: one thing isn't saved (and says so where it can); the app never goes down. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class FullPhoneTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private class Full(val inner: DataStore<Preferences>, val full: AtomicBoolean) : DataStore<Preferences> {
        override val data = inner.data
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = if (full.get()) throw IOException("No space left on device") else inner.updateData(transform)
    }
    private val full = AtomicBoolean()
    private fun settle(ms: Long = 500) { val end = System.currentTimeMillis() + ms; compose.waitUntil(ms + 5000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); System.currentTimeMillis() >= end } }

    /** What would have crashed the app, caught: the main thread's own handler sees it. */
    private fun crashes(block: () -> Unit): List<Throwable> {
        val thrown = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val t = Thread.currentThread(); val before = t.uncaughtExceptionHandler
        t.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> thrown += e }
        try { compose.runOnUiThread(block); settle(300) } finally { t.uncaughtExceptionHandler = before }
        return thrown.toList()
    }

    @Test fun aFailedSaveInTheAppsOwnWorkIsNoCrash() {
        val h = UiHarness("Local" to local)
        assertEquals(emptyList<Throwable>(), crashes { h.graph.scope.launch { throw IOException("No space left on device") } })
    }

    @Test fun choosingTheEffortOnAFullPhoneIsNoCrash() {
        val h = UiHarness("Local" to local, wrap = { Full(it, full) })
        val s = local.newSession("x")
        val thrown = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> thrown += e })
        val m = ChatModel(h.graph, scope, Toaster(), "agent-0", SessionDto(s.id))
        settle(); full.set(true)
        compose.runOnUiThread { m.pickEffort("high") }; settle()
        assertEquals(emptyList<Throwable>(), thrown.toList())
    }

    @Test fun removingAnAgentOnAFullPhoneSaysSoAndKeepsIt() {
        val h = UiHarness("Local" to local, wrap = { Full(it, full) })
        compose.waitUntil(8000) { h.graph.agents.value.isNotEmpty() }
        full.set(true)
        var removed: Boolean? = null
        compose.runOnUiThread { h.scope.launch { removed = h.graph.removeAgent("agent-0") } } // not blocking the main thread it needs
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); removed != null }
        assertEquals(false, removed)
        assertEquals(1, runBlocking { h.graph.store.agentsNow() }.size)
    }

    /** DATA-2: what the phone keeps for it is forgotten only once storage has: after a failed removal the agent is as it was. */
    @Test fun aFailedRemovalForgetsNothing() {
        val h = UiHarness("Local" to local, wrap = { Full(it, full) })
        compose.waitUntil(8000) { h.graph.agents.value.isNotEmpty() }
        val key = app.talaria.data.chatKey("agent-0", "s1")
        compose.runOnUiThread { h.graph.drafts.setText(key, "half a thought"); h.graph.keptReplies.set(key, "t1", app.talaria.data.KeptReply("q", 1, "the reply")) }
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); runBlocking { h.rawStore.drafts()[key] != null && h.rawStore.keptReplies().isNotEmpty() } }
        full.set(true)
        var removed: Boolean? = null
        compose.runOnUiThread { h.scope.launch { removed = h.graph.removeAgent("agent-0") } }
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); removed != null }
        assertEquals(false, removed)
        assertEquals("half a thought", h.graph.drafts[key].text)
        assertEquals("the reply", h.graph.keptReplies.of(key)["t1"]?.text)
        // Room again: it works as before. A file attached and words typed for it are kept.
        full.set(false)
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val uri = android.net.Uri.parse("content://other.app/1/notes.txt").also { org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(it) { "some notes".byteInputStream() } }
        compose.runOnUiThread { h.graph.importer.add(key, listOf(uri)); h.graph.drafts.setText(key, "half a thought, and more") }
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); h.graph.importer.idle && runBlocking { h.rawStore.drafts()[key]?.let { it.files.size == 1 && it.text == "half a thought, and more" } == true } }
        val f = runBlocking { h.rawStore.drafts()[key]!!.files.single() }
        assertEquals("some notes", h.graph.attached.get(f)?.let { String(it) })
        assertEquals("the reply", runBlocking { h.rawStore.keptReplies() }.values.single().text)
    }

}
