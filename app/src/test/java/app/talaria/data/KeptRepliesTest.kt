package app.talaria.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class KeptRepliesTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir: File = Files.createTempDirectory("kept").toFile()
    private val store = AppStore(PreferenceDataStoreFactory.create(scope = scope) { File(dir, "p.preferences_pb") }, SoftCipher())
    private val r = KeptReply("go", 1, "The disk is fine.", "7")
    @After fun tearDown() { scope.cancel() }
    private suspend fun KeptReplies.has(chat: String): Boolean { repeat(100) { if (of(chat).isNotEmpty()) return true; delay(10) }; return false }

    @Test fun savedWhenItReturnsAndLoadedAgain() = runBlocking {
        KeptReplies(store, scope).save("a/s", "t", r)
        assertEquals(mapOf("a/s|t" to r), store.keptReplies())
        assertTrue(KeptReplies(store, scope).has("a/s"))
    }

    @Test fun aDeletedChatNeverComesBack() = runBlocking {
        KeptReplies(store, scope).save("a/s", "t", r); KeptReplies(store, scope).save("a/s2", "t", r)
        val k = KeptReplies(store, scope); k.drop("a/s") // at once: perhaps not loaded yet
        k.save("a/s", "late", r); k.set("a/s", "later", r); k.save("a/s2", "x", r)
        assertEquals(emptyMap<String, KeptReply>(), k.of("a/s"))
        repeat(100) { if (store.keptReplies().keys == setOf("a/s2|t", "a/s2|x")) return@repeat; delay(10) }
        assertEquals(setOf("a/s2|t", "a/s2|x"), store.keptReplies().keys)
        assertEquals(emptyMap<String, KeptReply>(), KeptReplies(store, scope).also { it.has("a/s2") }.of("a/s"))
    }

    @Test fun aRemovedAgentNeverComesBackHoweverLateTheWrite() = runBlocking {
        val k = KeptReplies(store, scope)
        val writes = List(40) { i -> async(Dispatchers.IO) { delay(i.toLong() % 7); k.save("a/s", "t$i", r) } }
        delay(3); k.forgetAgent("a") { store.removeAgent("a") }; writes.awaitAll(); k.save("a/s", "late", r); k.save("ab/s", "t", r)
        assertEquals(setOf("ab/s|t"), store.keptReplies().keys); assertEquals(emptyMap<String, KeptReply>(), k.of("a/s"))
    }

    @Test fun onlyTheNewest20() = runBlocking {
        val k = KeptReplies(store, scope); repeat(25) { k.save("a/s", "t$it", r) }
        assertEquals((5..24).map { "a/s|t$it" }, store.keptReplies().keys.toList())
    }
}
