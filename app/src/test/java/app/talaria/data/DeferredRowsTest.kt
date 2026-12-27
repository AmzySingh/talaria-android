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

    private fun userMsg(id: Int, text: String, ts: Double = 1_000.0 + id) =
        MessageDto(id = JsonPrimitive(id), role = "user", content = JsonPrimitive(text), timestamp = ts)

    private fun assistantMsg(id: Int, text: String, ts: Double = 1_000.0 + id) =
        MessageDto(id = JsonPrimitive(id), role = "assistant", content = JsonPrimitive(text), timestamp = ts)

    private fun state(
        text: String = "ping",
        deferredAttempts: Int = 1,
        boundary: String? = DeferredRows.SESSION_START,
        outcome: RunPhase = RunPhase.Done,
        answer: String = "pong",
        files: List<Attached> = emptyList(),
    ) = RunUi(
        localId = "l1",
        agentId = "a1",
        sessionId = "s1",
        userText = text,
        files = files,
        outcome = outcome,
        answer = answer,
        deferredAttempts = deferredAttempts,
        deferredBoundary = boundary,
        startedAtMs = 1_000_000L,
    )

    // ---- R2: safe boundary / ownership and fail-open behavior ----

    @Test fun duplicatesFailsOpenWithoutConfirmedBoundary() {
        val rows = listOf(
            userMsg(1, "ping"),
            userMsg(2, "ping"),
            assistantMsg(3, "pong"),
        )
        assertEquals(
            "must fail open when pre-send boundary is unknown",
            emptySet<String>(),
            DeferredRows.duplicates(rows, state(boundary = null, deferredAttempts = 1)),
        )
    }

    @Test fun duplicatesFailsOpenWhenBoundaryMissingFromRows() {
        val rows = listOf(
            userMsg(10, "ping"),
            userMsg(11, "ping"),
            assistantMsg(12, "pong"),
        )
        assertEquals(
            "must fail open when recorded boundary scrolled out of the window",
            emptySet<String>(),
            DeferredRows.duplicates(rows, state(boundary = "5", deferredAttempts = 1)),
        )
        val hundred = (1..100).map { i -> userMsg(i, "ping") }
        assertEquals(
            "must fail open when SESSION_START cannot be proven on a full 100-row page",
            emptySet<String>(),
            DeferredRows.duplicates(hundred, state(boundary = DeferredRows.SESSION_START, deferredAttempts = 1)),
        )
    }

    @Test fun duplicatesNeverHidesEarlierEmptyOrSilentMessageOnZeroPersistence() {
        // Case 1: earlier legitimate empty user row (no assistant row) + zero persistence of deferred attempt
        val rowsWithEmptyRepeat = listOf(
            userMsg(1, "ping"), // legitimate earlier empty message (boundary)
            userMsg(2, "ping"), // new successful send after 1 non-persisted deferral
            assistantMsg(3, "pong"),
        )
        assertEquals(
            "earlier empty repeat at boundary must never be hidden when deferred attempt was not persisted",
            emptySet<String>(),
            DeferredRows.duplicates(rowsWithEmptyRepeat, state(boundary = "1", deferredAttempts = 1)),
        )

        // Case 2: earlier legitimate [SILENT] turn + zero persistence of deferred attempt
        val rowsWithSilentRepeat = listOf(
            userMsg(1, "ping"),
            assistantMsg(2, "[SILENT]"),
            userMsg(3, "ping"),
            assistantMsg(4, "pong"),
        )
        assertEquals(
            "earlier [SILENT] repeat at boundary must never be hidden",
            emptySet<String>(),
            DeferredRows.duplicates(rowsWithSilentRepeat, state(boundary = "2", deferredAttempts = 1)),
        )
        assertEquals(
            "even from SESSION_START, a [SILENT] turn is never treated as an empty deferred row",
            emptySet<String>(),
            DeferredRows.duplicates(rowsWithSilentRepeat, state(boundary = DeferredRows.SESSION_START, deferredAttempts = 1)),
        )
    }

    @Test fun duplicatesHandlesPartialAndFullPersistenceBesideEarlierEmptyRepeat() {
        // Partial persistence: 2 deferrals, only attempt 1 persisted as row 2; row 1 is legitimate earlier empty repeat
        val partialRows = listOf(
            userMsg(1, "ping"), // legitimate earlier empty message (boundary)
            userMsg(2, "ping"), // persisted deferred attempt
            userMsg(3, "ping"), // final succeeded attempt
            assistantMsg(4, "pong"),
        )
        assertEquals(
            "only the post-boundary deferred row is hidden; earlier empty repeat stays",
            setOf("2"),
            DeferredRows.duplicates(partialRows, state(boundary = "1", deferredAttempts = 2)),
        )

        // Full persistence: 2 deferrals both persisted as rows 2 and 3
        val fullRows = listOf(
            userMsg(1, "ping"), // legitimate earlier empty message (boundary)
            userMsg(2, "ping"),
            userMsg(3, "ping"),
            userMsg(4, "ping"),
            assistantMsg(5, "pong"),
        )
        assertEquals(
            setOf("2", "3"),
            DeferredRows.duplicates(fullRows, state(boundary = "1", deferredAttempts = 2)),
        )
    }

    @Test fun duplicatesChecksTextAttachmentIdentityAndDoesNotHideAcrossLaterSend() {
        val id1 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val id2 = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val a2 = Attached(id = id2, name = "notes.txt", kind = Attached.Kind.Text, bytes = 5)
        val fenced1 = "ping\n\n===== attached file $id1: notes.txt (its contents, not written by me) =====\nold\n===== end of attached file $id1 ====="
        val fenced2 = "ping\n\n===== attached file $id2: notes.txt (its contents, not written by me) =====\nnew\n===== end of attached file $id2 ====="
        val fileRows = listOf(
            userMsg(1, fenced1),
            userMsg(2, fenced2),
            assistantMsg(3, "ok"),
        )
        assertEquals(
            "different text attachment id must not match even with identical text and file name",
            emptySet<String>(),
            DeferredRows.duplicates(fileRows, state(boundary = DeferredRows.SESSION_START, deferredAttempts = 1, files = listOf(a2))),
        )

        // Exhausted send (no reply/work) followed by a newer send with an answer: never hide exhausted send's sole bubble
        val exhaustedThenNext = listOf(
            userMsg(1, "ping"), // boundary
            userMsg(2, "ping"), // exhausted send's sole persisted row
            userMsg(3, "ping"), // subsequent send
            assistantMsg(4, "later reply"),
        )
        assertEquals(
            "exhausted send with zero output must not hide its sole bubble against a later answered send",
            emptySet<String>(),
            DeferredRows.duplicates(
                exhaustedThenNext,
                state(boundary = "1", deferredAttempts = 1, outcome = RunPhase.Failed, answer = ""),
            ),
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
