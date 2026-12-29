package app.talaria.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.talaria.api.MessageDto
import app.talaria.attach.Attached
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DeferredRowsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir: File = Files.createTempDirectory("deferred-rows").toFile()
    private val store = AppStore(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "p.preferences_pb") }, SoftCipher())

    @After fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    private fun msg(id: Int, role: String, text: String) = MessageDto(id = JsonPrimitive(id), role = role, content = JsonPrimitive(text), timestamp = 1_000.0 + id)
    private fun userMsg(id: Int, text: String) = msg(id, "user", text)
    private fun assistantMsg(id: Int, text: String) = msg(id, "assistant", text)

    private fun state(
        deferredAttempts: Int = 1,
        boundary: String? = DeferredRows.SESSION_START,
        outcome: RunPhase = RunPhase.Done,
        answer: String = "pong",
        files: List<Attached> = emptyList(),
    ) = RunUi(
        localId = "l1", agentId = "a1", sessionId = "s1", userText = "ping", files = files, outcome = outcome, answer = answer,
        deferredAttempts = deferredAttempts, deferredBoundary = boundary, startedAtMs = 1_000_000L,
    )

    /** Which repeated rows are hidden: only those this send wrote after a boundary that is proven; in doubt, nothing. */
    @Test fun duplicatesHidesOnlyWhatThisSendWroteAndFailsOpen() {
        val none = emptySet<String>()
        val repeats = listOf(userMsg(1, "ping"), userMsg(2, "ping"), assistantMsg(3, "pong"))
        assertEquals("fail open when the pre-send boundary is unknown", none, DeferredRows.duplicates(repeats, state(boundary = null)))
        assertEquals(
            "fail open when the recorded boundary scrolled out of the window", none,
            DeferredRows.duplicates(listOf(userMsg(10, "ping"), userMsg(11, "ping"), assistantMsg(12, "pong")), state(boundary = "5")),
        )
        assertEquals(
            "fail open when SESSION_START can't be proven on a full 100-row page", none,
            DeferredRows.duplicates((1..100).map { userMsg(it, "ping") }, state()),
        )
        assertEquals("an earlier empty repeat at the boundary is never hidden", none, DeferredRows.duplicates(repeats, state(boundary = "1")))
        val silent = listOf(userMsg(1, "ping"), assistantMsg(2, "[SILENT]"), userMsg(3, "ping"), assistantMsg(4, "pong"))
        assertEquals("an earlier [SILENT] repeat is never hidden", none, DeferredRows.duplicates(silent, state(boundary = "2")))
        assertEquals("even from SESSION_START a [SILENT] turn is not an empty deferred row", none, DeferredRows.duplicates(silent, state()))
        val partial = listOf(userMsg(1, "ping"), userMsg(2, "ping"), userMsg(3, "ping"), assistantMsg(4, "pong"))
        assertEquals("only the post-boundary deferred row is hidden", setOf("2"), DeferredRows.duplicates(partial, state(boundary = "1", deferredAttempts = 2)))
        val full = listOf(userMsg(1, "ping"), userMsg(2, "ping"), userMsg(3, "ping"), userMsg(4, "ping"), assistantMsg(5, "pong"))
        assertEquals(setOf("2", "3"), DeferredRows.duplicates(full, state(boundary = "1", deferredAttempts = 2)))
    }

    @Test fun duplicatesChecksTextAttachmentIdentityAndDoesNotHideAcrossLaterSend() {
        val id1 = "a".repeat(32); val id2 = "b".repeat(32)
        val a2 = Attached(id = id2, name = "notes.txt", kind = Attached.Kind.Text, bytes = 5)
        fun fenced(id: String, body: String) = "ping\n\n===== attached file $id: notes.txt (its contents, not written by me) =====\n$body\n===== end of attached file $id ====="
        assertEquals(
            "a different text attachment id must not match even with identical text and file name",
            emptySet<String>(),
            DeferredRows.duplicates(
                listOf(userMsg(1, fenced(id1, "old")), userMsg(2, fenced(id2, "new")), assistantMsg(3, "ok")),
                state(files = listOf(a2)),
            ),
        )
        // An exhausted send (no reply, no work) followed by a newer send with an answer: its sole bubble is never hidden
        val exhaustedThenNext = listOf(userMsg(1, "ping"), userMsg(2, "ping"), userMsg(3, "ping"), assistantMsg(4, "later reply"))
        assertEquals(
            "an exhausted send with zero output must not hide its sole bubble against a later answered send",
            emptySet<String>(),
            DeferredRows.duplicates(exhaustedThenNext, state(boundary = "1", outcome = RunPhase.Failed, answer = "")),
        )
    }

    // ---- R4: serialized latest-state persistence, delete safety, and startup union ----

    @Test fun concurrentAddReversedSaveOrderNeverOverwritesNewerKeys() = runBlocking {
        val chat = "agent-0/chat-1"
        val deferred = DeferredRows(store, scope)
        val aPaused = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        val pauseNext = java.util.concurrent.atomic.AtomicBoolean(true)

        deferred.beforeWrite = {
            if (pauseNext.compareAndSet(true, false)) {
                aPaused.complete(Unit)
                releaseA.await()
            }
        }

        val addA = async(Dispatchers.IO) { deferred.add(chat, setOf("row-a")) }
        aPaused.await()

        // While add A is paused after merging {row-a}, add B merges {row-a, row-b} and persists it first.
        deferred.add(chat, setOf("row-b"))
        assertEquals(setOf("row-a", "row-b"), store.deferredRows()[chat])

        // Resuming add A must write the latest in-memory set {row-a, row-b}, never stale {row-a}.
        releaseA.complete(Unit)
        addA.await()

        assertEquals(setOf("row-a", "row-b"), deferred.of(chat))
        assertEquals(setOf("row-a", "row-b"), store.deferredRows()[chat])

        // Fresh instance after restart also sees both keys.
        val restarted = DeferredRows(store, scope)
        repeat(100) { if (restarted.of(chat).size == 2) return@repeat; delay(10) }
        assertEquals(setOf("row-a", "row-b"), restarted.of(chat))
    }

    @Test fun deleteBetweenMergeAndWriteNeverRecreatesChatMetadata() = runBlocking {
        val chat = "agent-0/chat-del"
        val deferred = DeferredRows(store, scope)
        val paused = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()

        deferred.beforeWrite = {
            paused.complete(Unit)
            resume.await()
        }

        val lateAdd = async(Dispatchers.IO) { deferred.add(chat, setOf("row-a")) }
        paused.await()

        // Delete the chat while lateAdd is paused between merge and write.
        deferred.drop(chat)
        store.dropChat(chat)
        // Wait for drop's disk cleanup to finish.
        delay(50)

        // Resuming lateAdd must see the chat is gone under the write lock and write nothing.
        resume.complete(Unit)
        lateAdd.await()

        assertEquals(emptySet<String>(), deferred.of(chat))
        assertNull("deleted chat metadata must not be recreated on disk", store.deferredRows()[chat])

        val restarted = DeferredRows(store, scope)
        delay(50)
        assertEquals(emptySet<String>(), restarted.of(chat))
    }

    @Test fun dropChatDoesNotAffectSiblingChatWithSharedPrefix() = runBlocking {
        val chat1 = "agent-0/chat1"
        val chat10 = "agent-0/chat10"
        val deferred = DeferredRows(store, scope)
        deferred.add(chat1, setOf("r1"))
        deferred.add(chat10, setOf("r10"))

        deferred.drop(chat1)
        repeat(100) { if (store.deferredRows()[chat1] == null) return@repeat; delay(10) }

        assertEquals(emptySet<String>(), deferred.of(chat1))
        assertEquals(setOf("r10"), deferred.of(chat10))
        assertNull(store.deferredRows()[chat1])
        assertEquals(setOf("r10"), store.deferredRows()[chat10])
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun startupAddBeforeInitialLoadUnionsWithPersistedKeys() = runTest {
        val chat = "agent-0/chat-startup"
        store.addDeferredRows(chat, setOf("old-key"))

        val dispatcher = StandardTestDispatcher(testScheduler)
        val startupScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            // Construct DeferredRows: init coroutine is queued on dispatcher and has NOT loaded yet.
            val deferred = DeferredRows(store, startupScope)
            // Add a new key before startup load runs.
            deferred.add(chat, setOf("new-key"))
            advanceUntilIdle()

            assertEquals("in-memory map must union old persisted key with new key", setOf("old-key", "new-key"), deferred.of(chat))
            assertEquals("disk must keep both old persisted key and new key", setOf("old-key", "new-key"), store.deferredRows()[chat])
        } finally {
            startupScope.cancel()
        }
    }

    /** What was saved can't be read just then: a new key joins it, and doesn't take its place. */
    @Test fun aKeyAddedWhileTheSavedOnesCannotBeReadJoinsThem() = runBlocking {
        val chat = "agent-0/chat-unread"; store.addDeferredRows(chat, setOf("old-key"))
        @Suppress("UNCHECKED_CAST") val ds = AppStore::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(store) as androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
        val unreadable = AppStore(object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data = kotlinx.coroutines.flow.flow<androidx.datastore.preferences.core.Preferences> { throw java.io.IOException("busy") }
            override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = ds.updateData(transform)
        }, SoftCipher())
        DeferredRows(unreadable, scope).add(chat, setOf("new-key"))
        assertEquals(setOf("old-key", "new-key"), store.deferredRows()[chat])
    }
}
