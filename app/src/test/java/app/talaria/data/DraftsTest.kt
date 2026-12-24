package app.talaria.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DraftsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ds by lazy { PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) { File(tmp.root, "d.preferences_pb") } }
    private val store by lazy { AppStore(ds, SoftCipher()) }
    private val agents = mutableSetOf("a", "b")
    private fun drafts(scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)) = Drafts(store, scope, { it in agents }, debounceMs = 10)
    private fun saved(cond: (Map<String, ChatDraft>) -> Boolean) = runBlocking { withTimeout(5000) { while (!cond(store.drafts())) delay(10) } }
    private fun until(cond: () -> Boolean) = runBlocking { withTimeout(5000) { while (!cond()) delay(10) } }

    /** Saved drafts that can't be read at a start are read again: what was saved arrives, and nothing waits on it for ever (a send does). */
    @Test fun draftsThatCantBeReadYetAreReadAgain() {
        runBlocking { store.setDrafts(mapOf("a/s" to ChatDraft("saved"))) }
        val fails = java.util.concurrent.atomic.AtomicInteger(1)
        val flaky = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data = kotlinx.coroutines.flow.flow<androidx.datastore.preferences.core.Preferences> { if (fails.getAndDecrement() > 0) throw java.io.IOException("busy") else emitAll(ds.data) }
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = ds.updateData(transform)
        }
        val d = Drafts(AppStore(flaky, SoftCipher()), CoroutineScope(SupervisorJob() + Dispatchers.IO), { it in agents }, debounceMs = 10)
        runBlocking { withTimeout(15_000) { d.loaded() } }
        assertEquals("saved", d["a/s"].text)
    }

    @Test fun survivesARestartAndClearsWhenEmptied() {
        val d = drafts()
        d.setText("a/s1", "half a thought")
        d.update("a/s1") { it.copy(answers = listOf(SavedAnswer("q", 1, "my answer", sending = true))) }
        saved { it["a/s1"]?.answers?.size == 1 }
        val again = drafts()
        until { again["a/s1"].text == "half a thought" }
        assertEquals(SavedAnswer("q", 1, "my answer"), again["a/s1"].answers.single()) // an unconfirmed answer comes back as text
        again.update("a/s1") { ChatDraft() }
        saved { it.isEmpty() }
    }

    @Test fun typingBeforeTheSavedDraftsArriveKeepsBoth() {
        runBlocking { store.setDrafts(mapOf("a/s" to ChatDraft("saved"))) }
        val gate = kotlinx.coroutines.test.TestScope()
        val d = drafts(CoroutineScope(SupervisorJob() + kotlinx.coroutines.test.StandardTestDispatcher(gate.testScheduler)))
        d.setText("a/s", "typed")
        until { gate.testScheduler.advanceUntilIdle(); d["a/s"].text == "saved\n\ntyped" }
    }

    /** Removed, but the agent list doesn't say so yet: what was on its way for it (a late keystroke, an answer that wasn't taken) puts nothing back. */
    @Test fun aRemovedAgentsDraftsDontComeBackBeforeTheListSaysSo() {
        val d = drafts()
        d.setText("a/s1", "secret"); d.setText("b/s2", "kept"); saved { it.size == 2 }
        runBlocking { d.forgetAgent("a") { store.removeAgent("a") } } // "a" is still in the agent list
        d.setText("a/s1", "late keystroke")
        assertEquals(Drafts.Moved.Changed, runBlocking { d.move("a/s1") { it.copy(text = "back in the box") } })
        d.setText("b/s2", "kept 2"); saved { it["b/s2"]?.text == "kept 2" }
        assertEquals(setOf("b/s2"), runBlocking { store.drafts().keys }); assertEquals("", d["a/s1"].text)
    }

    @Test fun removingAnAgentDropsItsDraftsForGood() {
        val d = drafts()
        d.setText("a/s1", "secret"); d.setText("b/s2", "kept"); d.setText(Drafts.newChat("a"), "new secret")
        saved { it.size == 3 }
        runBlocking { d.forgetAgent("a") { store.removeAgent("a") } }
        saved { it.keys == setOf("b/s2") }
        agents -= "a"
        d.setText("a/s1", "late keystroke"); d.setText("b/s2", "kept 2")
        saved { it["b/s2"]?.text == "kept 2" }
        assertEquals(setOf("b/s2"), runBlocking { store.drafts().keys })
    }

    @Test fun aDeletedChatNeverGetsItsDraftBack() {
        val d = drafts()
        d.setText("a/s1", "x")
        saved { it.isNotEmpty() }
        d.forgetChat("a/s1")
        saved { it.isEmpty() }
        d.setText("a/s1", "late"); d.setText("a/s2", "y")
        saved { it.keys == setOf("a/s2") }
    }

    @Test fun movingNeverOverwrites() {
        val d = drafts()
        d.setText(Drafts.newChat("a"), "mine"); d.setText(Drafts.newChat("b"), "theirs")
        d.move(Drafts.newChat("a"), Drafts.newChat("b"))
        assertEquals("theirs\n\nmine", d[Drafts.newChat("b")].text)
        assertTrue(d[Drafts.newChat("a")].isEmpty)
    }
}
