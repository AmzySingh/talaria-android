package app.talaria.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PinStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cipher = SoftCipher()
    private lateinit var ds: DataStore<Preferences>
    private lateinit var store: AppStore
    private lateinit var pins: PinStore
    private lateinit var dir: File
    @After fun close() { scope.cancel() }
    private suspend fun setup() {
        ds = PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "prefs.preferences_pb") }
        store = AppStore(ds, cipher)
        for (id in listOf("a", "b")) store.upsertAgent(AgentConfig(id, id, "https://$id.example", 0), null)
        dir = File(tmp.root, "pins"); pins = PinStore(dir, cipher, store, scope)
    }
    private fun pin(board: String = "Home infrastructure", text: String = "Backup on blue drive") = BoardPin(board = board, sessionId = "s1", turn = "t1", text = text, savedAtMs = 100, days = 30)
    private suspend fun refused(block: suspend () -> Unit) {
        try { block(); fail("must refuse") } catch (_: IllegalArgumentException) { } catch (_: IOException) { }
    }
    @Test fun namesTextAndSourcesAreEncryptedAndReadByANewStore() = runBlocking {
        setup(); val p = pin(text = "| Disk | Size |\n|---|---|\n| blue | 4 TB |\n\n- [ ] Keep two copies")
        pins.save("a", p)
        assertEquals(listOf(p), PinStore(dir, cipher, store, scope).cards("a"))
        val bytes = dir.listFiles()!!.joinToString { it.readText() }
        for (word in listOf(p.board, "Disk", "4 TB", "copies", "sessionId", "savedAtMs")) assertFalse(word, bytes.contains(word))
    }
    @Test fun removedAgentsAreSweptIncludingUnreadableCopiesAndLateWritesRefused() = runBlocking {
        setup(); pins.save("a", pin()); val other = pin("Other", "another agent's words"); pins.save("b", other)
        val aFile = dir.listFiles()!!.single { cipher.decrypt(it.readText())!!.contains("blue drive") }; aFile.writeText("unreadable")
        store.removeAgent("a"); pins.prune()
        assertFalse(aFile.exists()); assertEquals(listOf(other), pins.cards("b"))
        refused { pins.save("a", pin()) }; assertTrue(pins.cards("a").isEmpty())
        // Startup cleanup also handles a crash immediately after removal.
        val orphan = File(dir, "orphan"); orphan.writeText("encrypted orphan")
        PinStore(dir, cipher, store, scope).prune(); assertFalse(orphan.exists())
    }
    @Test fun removalWatcherCleansWithoutAnyScreenBeingOpen() = runBlocking {
        setup(); pins.save("a", pin()); assertTrue(dir.listFiles()!!.isNotEmpty())
        store.removeAgent("a")
        withTimeout(5000) { while (dir.listFiles()!!.isNotEmpty()) delay(10) }
    }
    @Test fun namedBoardsKeepTheirOrderAndCanMoveAndRemoveOneCard() = runBlocking {
        setup(); val one = pin(); val two = pin("Shopping"); val three = pin(text = "second Home card")
        pins.save("a", one); pins.save("a", two); pins.save("a", three)
        pins.moveUp("a", three.id)
        assertEquals(listOf(three, two, one), pins.cards("a"))
        pins.remove("a", three.id); assertEquals(listOf(two, one), pins.cards("a"))
        assertTrue(pins.cards("b").isEmpty())
    }
    @Test fun freshnessIsOptionalAndChangesAtTheExactDayWithoutCheckingAnything() {
        val p = pin()
        assertFalse(p.due(100 + 30 * BoardPin.DAY_MS - 1)); assertTrue(p.due(100 + 30 * BoardPin.DAY_MS))
        assertFalse(p.copy(days = null).due(Long.MAX_VALUE))
        val request = p.copy(text = "@file:/private and @url:https://example.com").followUp()
        assertTrue(request.contains("still current")); assertTrue(request.startsWith("[Replying to"))
        assertFalse(request.contains("@file:")); assertFalse(request.contains("@url:"))
    }
    // ---- 0.0.10 (KEEP-8): Still right ----
    private val day = BoardPin.DAY_MS
    private suspend fun written(json: String): File { pins.save("a", pin()); return dir.listFiles()!!.single().also { it.writeText(cipher.encrypt(json)) } }
    /** As 0.0.9 wrote it, with one from a version that isn't known in it. */
    private val old = """[{"id":"later","shape":2},{"id":"p1","board":"Home","sessionId":"s1","turn":"t1","text":"Backup on blue drive","savedAtMs":1000,"days":30},{"id":"p2","board":"","sessionId":"s1","turn":"t2","text":"No reminder","savedAtMs":2000}]"""
    @Test fun whatAnOlderVersionSavedOpensUnchangedUntilTheTap() = runBlocking {
        setup(); val f = written(old); val raw = f.readText(); val all = pins.cards("a")
        assertEquals(listOf(BoardPin("p1", "Home", "s1", "t1", "Backup on blue drive", 1000, 30), BoardPin("p2", "", "s1", "t2", "No reminder", 2000)), all); assertEquals("nothing is written by reading", raw, f.readText())
        val now = 1000 + 31 * day; assertTrue(all[0].due(now)); val c = pins.stillRight("a", all[0], now)!!
        assertEquals(listOf(all[0].copy(checkedAtMs = now), all[1]), pins.cards("a")); assertEquals("when it was saved stays", 1000L, pins.cards("a")[0].savedAtMs)
        val json = cipher.decrypt(f.readText())!!; assertTrue("what can't be read is kept: $json", """{"id":"later","shape":2}""" in json); assertEquals("only one says it was checked", 1, json.split("checkedAtMs").size - 1)
        assertTrue(pins.undo("a", c)); assertEquals("exactly as it was", cipher.decrypt(raw), cipher.decrypt(f.readText()))
    }
    @Test fun checkedItsDaysCountFromThen() {
        val p = pin(); val now = 100 + 45 * day; val c = p.copy(checkedAtMs = now); assertFalse(c.due(now)); assertEquals(now + 30 * day, c.dueAt(now)); assertFalse(c.due(now + 30 * day - 1)); assertTrue(c.due(now + 30 * day)); assertNull(c.copy(days = null).dueAt(now))
    }
    /** The clock set back, a little or a lot: never due for ever, nor quiet until a day that was never right. */
    @Test fun aClockSetBackIsSurvived() = runBlocking {
        setup(); val real = 100 + 60 * day; val ahead = real + 4000 * day; val p = pin(); pins.save("a", p)
        val c = pins.stillRight("a", p, ahead)!!.now; assertFalse("set back a little", c.due(ahead - 60_000)); assertTrue("a check years ahead isn't believed", c.due(real))
        val again = pins.stillRight("a", c, real)!!.now; assertEquals(real, again.checkedAtMs); assertFalse(again.due(real)); assertTrue(again.due(real + 30 * day)); val before = pins.stillRight("a", again, 5)!!.now; assertFalse("set back before it was saved", before.due(5)); assertFalse(before.due(Long.MIN_VALUE + 5000 * day))
    }
    @Test fun aSecondTapAndAnUndoThatCameTooLateChangeNothing() = runBlocking {
        setup(); val p = pin(); val other = pin(text = "other"); pins.save("a", p); pins.save("a", other); val c = pins.stillRight("a", p, 40 * day)!!; assertNull("tapped twice", pins.stillRight("a", p, 41 * day)); assertNull("no reminder, nothing to check", pins.stillRight("a", BoardPin("x", "", "s", "t", "x", 1), 1))
        pins.details("a", p.id, "Router", 7); assertFalse(pins.undo("a", c)); assertEquals(listOf(p.copy(board = "Router", days = 7, checkedAtMs = 40 * day), other), pins.cards("a"))
        pins.remove("a", p.id); assertFalse(pins.undo("a", c)); assertEquals(listOf(other), pins.cards("a"))
    }
    /** Undo of a second check brings back the first one, not "never checked"; and a move in the list is no change of it. */
    @Test fun undoBringsBackTheCheckBefore() = runBlocking {
        setup(); val p = pin(); val q = pin(text = "above"); pins.save("a", q); pins.save("a", p); val one = pins.stillRight("a", p, 40 * day)!!.now; val two = pins.stillRight("a", one, 80 * day)!!; pins.moveUp("a", p.id); assertTrue(pins.undo("a", two)); assertEquals(listOf(one, q), pins.cards("a"))
    }
    @Test fun aCheckThatCannotBeWrittenChangesNothing() = runBlocking {
        setup(); val p = pin(); pins.save("a", p); val f = dir.listFiles()!!.single(); val raw = f.readText(); File(dir, f.name + ".tmp").mkdirs()
        File(File(dir, f.name + ".tmp"), "in the way").writeText("x"); refused { pins.stillRight("a", p, 40 * day) }; assertEquals(raw, f.readText()); assertEquals(listOf(p), pins.cards("a"))
    }
    @Test fun invalidInputsAndFullBoardsNeverSilentlyLoseCopies() = runBlocking {
        setup()
        refused { pins.save("a", pin("x".repeat(81))) }; refused { pins.save("a", pin().copy(days = 0)) }
        refused { pins.save("a", pin().copy(days = 3651)) }; refused { pins.save("a", pin(text = "x".repeat(20_001))) }
        repeat(100) { pins.save("a", pin(text = "copy $it")) }
        refused { pins.save("a", pin()) }; assertEquals(100, pins.cards("a").size)
    }
    @Test fun aDamagedOrWrongKeyCopyIsKeptAndNeverOverwrittenAsEmpty() = runBlocking {
        setup(); pins.save("a", pin()); val f = dir.listFiles()!!.single(); val old = f.readText()
        val locked = PinStore(dir, SoftCipher(), store, scope)
        refused { locked.save("a", pin()) }; assertEquals(old, f.readText())
        f.writeText("damaged"); refused { pins.save("a", pin()) }; assertEquals("damaged", f.readText())
    }
    @Test fun simultaneousSavesKeepBothCopies() = runBlocking {
        setup(); val one = pin(); val two = pin(text = "other answer")
        coroutineScope { launch { pins.save("a", one) }; launch { pins.save("a", two) } }
        assertEquals(setOf(one, two), pins.watch("a").first().toSet())
    }
    @Test fun repeatedSaveOfTheSamePinDoesNotDuplicateTheCard() = runBlocking {
        setup(); val same = pin()
        coroutineScope { launch { pins.save("a", same) }; launch { pins.save("a", same) } }
        assertEquals(listOf(same), pins.cards("a"))
    }
    @Test fun unreadableAgentListDoesNotDeletePinboards() = runBlocking {
        setup(); pins.save("a", pin())
        val saved = dir.listFiles()!!.single(); val raw = saved.readText()
        ds.edit { it[stringPreferencesKey("agents_v1")] = "[{\"id\":1" }
        pins.prune()
        assertTrue("unreadable agent list must keep pinboards", saved.exists())
        assertEquals(raw, saved.readText())
        // Legitimate removal of the last agent still cleans every board.
        store.upsertAgent(AgentConfig("a", "a", "https://a.example", 0), null)
        store.removeAgent("a"); pins.prune()
        assertFalse(saved.exists())
    }
    @Test fun unrelatedStoreWritesDoNotTriggerPruneOrRedecrypt() = runBlocking {
        setup()
        var decrypts = 0
        val counting = object : SecretCipher {
            override fun encrypt(plain: String) = cipher.encrypt(plain)
            override fun decrypt(stored: String): String? { decrypts++; return cipher.decrypt(stored) }
        }
        val dir2 = File(tmp.root, "pins-watch").apply { mkdirs() }
        val startupOrphan = File(dir2, "startup-orphan"); startupOrphan.writeText("x")
        val watched = PinStore(dir2, counting, store, scope)
        // Wait for startup prune to finish before probing unrelated writes.
        withTimeout(5000) { while (startupOrphan.exists()) delay(10) }
        watched.save("a", pin())
        val emissions = mutableListOf<List<BoardPin>>()
        val job = launch(Dispatchers.IO) { watched.watch("a").collect { emissions += it } }
        withTimeout(3000) { while (emissions.isEmpty()) delay(10) }
        val decryptsBefore = decrypts; val emissionsBefore = emissions.size
        // A no-op prune must not signal an update or make an open sheet re-decrypt.
        watched.prune()
        delay(100)
        assertEquals("no-op prune must not re-decrypt", decryptsBefore, decrypts)
        assertEquals("no-op prune must not re-emit watch", emissionsBefore, emissions.size)
        // Unrelated DataStore writes must not trigger prune or re-decrypt.
        val probe = File(dir2, "unrelated-write-probe"); probe.writeText("x")
        store.setDrafts(mapOf("a/s1" to ChatDraft("typing")))
        store.setUnread("a/s1", true)
        store.setLastAgent("a")
        delay(200)
        assertTrue("draft/unread writes must not trigger prune", probe.exists())
        assertEquals("unrelated writes must not re-decrypt", decryptsBefore, decrypts)
        assertEquals("unrelated writes must not re-emit watch", emissionsBefore, emissions.size)
        // Actual agent removal does trigger the watcher and cleans up.
        store.removeAgent("b")
        withTimeout(5000) { while (probe.exists()) delay(10) }
        job.cancel()
    }
    @Test fun oversizedSerializedSaveIsRefusedWithoutCorruptingExistingBoard() = runBlocking {
        setup()
        val heavy = "\u0001".repeat(19_999) + "x"
        repeat(24) { pins.save("a", pin(text = heavy)) }
        val saved = dir.listFiles()!!.single()
        val before = saved.readText()
        val expected = PinStore(dir, cipher, store, scope).cards("a")
        assertEquals(24, expected.size)
        refused { pins.save("a", pin(text = heavy)) }
        assertEquals(before, saved.readText())
        assertEquals(expected, PinStore(dir, cipher, store, scope).cards("a"))
    }
    /** #195: one copy this version can't read (a later one's, or damaged) hides nothing else, and every write keeps it as it was. */
    @Test fun oneUnreadableCopyHidesNothingAndIsNeverDropped() = runBlocking {
        setup(); val one = pin(); val two = pin(text = "other answer"); pins.save("a", one); pins.save("a", two)
        val f = dir.listFiles()!!.single(); val odd = """{"id":"later","shape":[1,2]}"""
        f.writeText(cipher.encrypt(cipher.decrypt(f.readText())!!.replaceFirst("[", "[$odd,")))
        assertEquals(listOf(one, two), pins.cards("a"))
        val three = pin(text = "a third"); pins.save("a", three); pins.remove("a", one.id); pins.moveUp("a", three.id)
        assertEquals(listOf(three, two), pins.cards("a"))
        assertTrue("kept as it was", odd in cipher.decrypt(f.readText())!!)
    }
    // ---- 1.12.1 (#195, KEEP-9): saved at once, details afterwards ----

    /** Saved with no group, and the same words of the same chat only once, however often and however close together it is tapped. */
    @Test fun theSameWordsFromTheSameChatAreSavedOnce() = runBlocking {
        setup(); val first = pin("").copy(days = null); val got = java.util.Collections.synchronizedList(mutableListOf<BoardPin>())
        coroutineScope { repeat(6) { i -> launch { got += pins.save("a", first.copy(id = "tap$i", turn = "t$i"), once = true) } } }
        val there = pins.cards("a").single(); assertEquals("each tap is told of the one copy", setOf(there), got.toSet())
        pins.save("a", first.copy(id = "part", text = "blue drive"), once = true); pins.save("a", first.copy(id = "other", sessionId = "s2"), once = true)
        assertEquals("other words, or another chat's, are another copy", 3, pins.cards("a").size)
        // Saved already: nothing is written, so a full phone or a full list refuses nothing.
        repeat(97) { pins.save("a", pin(text = "copy $it")) }
        assertEquals(there, pins.save("a", first.copy(id = "again"), once = true)); refused { pins.save("a", pin(text = "one more"), once = true) }
        val f = dir.listFiles()!!.single(); File(dir, f.name + ".tmp/x").mkdirs()
        assertEquals(there, pins.save("a", first.copy(id = "again"), once = true)); assertEquals(100, pins.cards("a").size)
    }
    /** Review r1: a reply saved as it was streamed, then from the history (trimmed there, its markers taken out), is one copy. */
    @Test fun oneReplySavedLiveAndFromTheHistoryIsOneCopy() = runBlocking {
        setup(); val live = pin("", "\n\nParis \uE200cite\uE202turn1\uE201 is big.\n"); pins.save("a", live, once = true)
        assertEquals(live, pins.save("a", live.copy(id = "2", turn = "h", text = "Paris is big."), once = true)); assertEquals(listOf(live), pins.cards("a"))
        pins.save("a", live.copy(id = "3", text = "Paris is small."), once = true); assertEquals(2, pins.cards("a").size)
    }
    /** The group and the reminder afterwards: nothing else of the copy changes, no other copy does, and it stays encrypted. */
    @Test fun detailsChangeOnlyTheGroupAndTheReminder() = runBlocking {
        setup(); val one = pin("").copy(days = null); val two = pin(text = "other answer"); pins.save("a", one); pins.save("a", two)
        pins.details("a", one.id, "  Router  ", 14)
        assertEquals(listOf(one.copy(board = "Router", days = 14), two), PinStore(dir, cipher, store, scope).cards("a"))
        assertFalse(dir.listFiles()!!.single().readText().contains("Router"))
        refused { pins.details("a", one.id, "x".repeat(81), null) }; refused { pins.details("a", one.id, "", 0) }
        pins.details("a", one.id, "", null); assertEquals(listOf(one, two), pins.cards("a"))
        pins.remove("a", one.id)
        val said = try { pins.details("a", one.id, "Router", 14); "" } catch (e: IllegalArgumentException) { e.message }
        assertEquals("This saved answer has been removed.", said); assertEquals("not brought back", listOf(two), pins.cards("a"))
    }
    /** Review r1: a write the phone refuses (full) is said in plain words, never the system's own or a path; what was saved stays. */
    @Test fun aWriteThePhoneRefusesIsSaidPlainlyAndLosesNothing() = runBlocking {
        setup(); val one = pin(); val two = pin(text = "other answer"); pins.save("a", one); pins.save("a", two)
        File(dir, dir.listFiles()!!.single().name + ".tmp/x").mkdirs() // the file it writes first can't be opened
        for (write in listOf<suspend () -> Unit>({ pins.save("a", pin(text = "a third")) }, { pins.remove("a", one.id) }, { pins.moveUp("a", two.id) })) {
            val said = try { write(); fail("must be refused"); "" } catch (e: IOException) { e.message }
            assertEquals("Couldn't save that change. Is the phone full?", said)
        }
        assertEquals(listOf(one, two), pins.cards("a"))
    }
}
