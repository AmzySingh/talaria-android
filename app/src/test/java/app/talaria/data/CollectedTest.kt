package app.talaria.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** 1.11.1 (#118): the Pocket inbox's store: encrypted, a week, bounded. */
class CollectedTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cipher = SoftCipher()
    private var clock = 1_000_000_000_000L
    private val dir get() = File(tmp.root, "collected")
    private fun store() = Collected(dir, cipher, scope) { clock }
    @After fun close() { scope.cancel() }
    private fun bytesOnDisk() = dir.walkTopDown().filter { it.isFile }.map { it.readBytes() }.toList()
    private val photo = ByteArray(5_000) { (it * 31).toByte() }
    private suspend fun refused(block: suspend () -> Unit) { try { block(); fail("must refuse") } catch (_: IllegalArgumentException) { } }

    @Test fun notesLinksAndPhotosAreEncryptedAndReadByANewStore() = runBlocking {
        val c = store()
        c.addNote("Which replacement fan fits this?"); c.addLink("https://shop.example/fan-92mm"); c.addPhoto(photo)
        val again = store().load()
        assertEquals(listOf(Captured.Kind.Note, Captured.Kind.Link, Captured.Kind.Photo), again.map { it.kind })
        assertEquals("Which replacement fan fits this?", again[0].text)
        for (b in bytesOnDisk()) {
            val s = String(b, Charsets.ISO_8859_1)
            for (word in listOf("replacement fan", "shop.example", "Note", "atMs")) assertFalse(word, s.contains(word))
            assertFalse("the photo isn't on disk as it is", s.contains(String(photo.copyOfRange(0, 64), Charsets.ISO_8859_1)))
        }
        val reread = store().also { it.load() }
        assertArrayEquals(photo, reread.photoBytes(again[2].id))
        // Review r1 (codex 8): the photo's own file is sealed with the cipher, not only kept out of sight: opened with it, it is the photo.
        val files = File(dir, "photos").listFiles().orEmpty().filter { it.isFile }
        assertEquals(1, files.size)
        assertArrayEquals(photo, java.util.Base64.getDecoder().decode(cipher.decrypt(files.single().readText()) ?: error("not sealed with the cipher")))
    }

    @Test fun afterSevenDaysTheyAreGoneWithTheirPhotos() = runBlocking {
        val c = store()
        c.addNote("old"); c.addPhoto(photo)
        clock += 3 * 86_400_000L
        c.addNote("newer")
        clock += 4 * 86_400_000L // the first two are 7 days old now
        assertEquals(listOf("newer"), c.load().map { it.text })
        assertEquals("only the list is left", listOf("list"), dir.walkTopDown().filter { it.isFile }.map { it.name }.toList())
        assertEquals(3, c.load().single().daysLeft(clock))
    }

    @Test fun itIsBounded() = runBlocking {
        val c = store()
        refused { c.addNote("   ") }
        refused { c.addNote("x".repeat(Collected.MAX_TEXT + 1)) }
        repeat(Collected.MAX_PHOTOS) { c.addPhoto(photo) }
        refused { c.addPhoto(photo) }
        repeat(Collected.MAX_ITEMS - Collected.MAX_PHOTOS) { c.addNote("n$it") }
        refused { c.addNote("one more") }
        assertEquals(Collected.MAX_ITEMS, c.load().size)
    }

    /** 0.0.2 (OUT-13): several at once: all of them or none, also when the third can't be written. */
    @Test fun severalPhotosAreKeptTogetherOrNotAtAll() = runBlocking {
        var left = Int.MAX_VALUE
        val full = object : SecretCipher by cipher { override fun encrypt(plain: String): String { if (left-- <= 0) throw IOException("No space left on device"); return cipher.encrypt(plain) } }
        val c = Collected(dir, full, scope) { clock }
        c.addPhotos(listOf(photo, photo)); assertEquals(2, c.load().size)
        fun files() = File(dir, "photos").listFiles().orEmpty().count { it.isFile }
        assertEquals(2, files())
        left = 2; try { c.addPhotos(listOf(photo, photo, photo)); fail("must say so") } catch (e: IOException) { assertEquals("Couldn't keep those photos. Is the phone full?", e.message) }
        left = Int.MAX_VALUE; assertEquals(2, c.load().size); assertEquals("nothing half", 2, files())
        c.addPhotos(List(7) { photo }); refused { c.addPhotos(listOf(photo, photo)) }; refused { c.addPhotos(listOf(photo, ByteArray(0))) }
        assertEquals(9, c.load().size); assertEquals(9, files())
    }

    @Test fun anUnreadableListIsKeptAndNothingIsWrittenOverIt() = runBlocking {
        val c = store(); c.addNote("kept")
        File(dir, "list").writeText("not encrypted json")
        try { store().addNote("new"); fail() } catch (_: IOException) { }
        assertEquals("not encrypted json", File(dir, "list").readText())
    }

    @Test fun removedOnesGoWithTheirPhotos() = runBlocking {
        val c = store(); c.addNote("a"); c.addPhoto(photo)
        val p = c.load().last()
        c.remove(setOf(p.id))
        assertNull(c.photoBytes(p.id))
        assertEquals(listOf("a"), c.load().map { it.text })
        assertTrue(File(dir, "photos").listFiles().orEmpty().isEmpty())
    }

    /** Review r1 blocker: a save that would make the encrypted list too big to read again is refused; what was kept stays readable. */
    @Test fun aSaveTooBigToReadAgainIsRefusedAndTheRestStays() = runBlocking {
        val c = store()
        val big = "漢".repeat(Collected.MAX_TEXT) // allowed on its own: 20,000 characters, 3 bytes each
        var kept = 0
        while (kept < Collected.MAX_ITEMS) { try { c.addNote(big); kept++ } catch (e: IllegalArgumentException) { assertEquals("Your notes are full. Remove something first.", e.message); break } }
        assertTrue("refused before the list got too big ($kept kept)", kept < Collected.MAX_ITEMS)
        assertTrue("the file is still under the reading limit", File(dir, "list").length() <= 4_000_000L)
        assertEquals("a new store still reads them all", kept, store().load().size)
        c.remove(setOf(c.load().first().id))
        c.addNote("small one") // and there is room again
        assertEquals(kept, store().load().size)
    }

    /** Review r1: a photo is read for a share restored as the app starts (before the first read), and never once it has run out. */
    @Test fun aPhotoIsReadBeforeTheFirstReadAndNotAfterItRunsOut() = runBlocking {
        val id = store().let { it.addPhoto(photo); it.load().single().id }
        val idle = CoroutineScope(kotlinx.coroutines.Job().apply { cancel() }) // its own read at the start never runs
        val fresh = Collected(dir, cipher, idle) { clock }
        assertNull(fresh.items.value)
        assertArrayEquals(photo, fresh.photoBytes(id))
        clock += Collected.KEEP_MS
        assertNull("run out: not handed out any more", fresh.photoBytes(id))
        assertTrue("and gone from the disk", File(dir, "photos").listFiles().orEmpty().isEmpty())
        assertEquals(emptyList<Captured>(), fresh.items.value)
    }

    /** Review r1: a photo file whose time is ahead of the phone's clock (a clock set back) still goes when its item goes. */
    @Test fun aPhotoGoesWhateverItsFilesTimeSays() = runBlocking {
        val c = store(); c.addPhoto(photo)
        File(dir, "photos").listFiles()!!.forEach { it.setLastModified(System.currentTimeMillis() + 86_400_000L) }
        c.remove(setOf(c.load().single().id))
        assertTrue(File(dir, "photos").listFiles().orEmpty().isEmpty())
    }

    /** Review r1: a photo whose list couldn't be saved isn't left behind on the disk. */
    @Test fun aPhotoThatCouldNotBeSavedLeavesNothingBehind() = runBlocking {
        var refuse = false
        val flaky = object : SecretCipher { // the list is JSON ("[..."), a photo's file is Base64
            override fun encrypt(plain: String) = if (refuse && plain.startsWith("[")) throw IllegalStateException("keystore") else cipher.encrypt(plain)
            override fun decrypt(blob: String) = cipher.decrypt(blob)
        }
        val c = Collected(dir, flaky, scope) { clock }
        c.addPhoto(photo)
        refuse = true
        try { c.addPhoto(photo); fail("must not be kept") } catch (_: IOException) { }
        assertEquals("only the photo that was kept", 1, File(dir, "photos").listFiles().orEmpty().size)
        refuse = false
        assertEquals(1, c.load().size)
    }

    /**
     * #195 review r1: one thing this version can't read (a later one's, or damaged) hides and blocks nothing; it stays as it was
     * through every write, and so does its photo, also when something runs out or a save is refused.
     */
    @Test fun oneUnreadableNoteHidesNothingAndIsKeptWithItsPhoto() = runBlocking {
        val c = store(); c.addPhoto(photo); c.addNote("one"); clock += 86_400_000L; c.addNote("two")
        val list = File(dir, "list")
        val plain = cipher.decrypt(list.readText())!!; val odd = plain.replaceFirst("\"Photo\"", "\"Voice\"").also { assertTrue(it != plain) }
        val record = odd.substring(1, odd.indexOf("},{") + 1) // the photo's, first in the list
        list.writeText(cipher.encrypt(odd)); val its = File(dir, "photos").listFiles()!!.single()
        val again = store(); assertEquals(listOf("one", "two"), again.load().map { it.text })
        again.addNote("three"); again.addPhoto(photo); assertTrue(its.isFile); assertEquals(2, File(dir, "photos").listFiles()!!.size)
        refused { again.addNote("x".repeat(Collected.MAX_TEXT + 1)) }
        val three = again.load().first { it.text == "three" }; again.remove(setOf(three.id))
        clock += 6 * 86_400_000L; assertEquals(listOf("two", ""), again.load().map { it.text }) // "one" ran out
        repeat(Collected.MAX_PHOTOS - 1) { again.addPhoto(photo) }; refused { again.addPhoto(photo) }
        assertTrue("its photo is kept", its.isFile); assertTrue("kept as it was", record in cipher.decrypt(list.readText())!!)
    }

    /** #195 review r1: what the phone refuses to write (full) is said in plain words, never the system's own or a path; what was kept stays. */
    @Test fun aWriteThePhoneRefusesIsSaidPlainlyAndLosesNothing() = runBlocking {
        val c = store(); c.addNote("kept")
        suspend fun said(write: suspend () -> Unit) = try { write(); fail("must be refused"); "" } catch (e: IOException) { e.message }
        File(dir, "list.tmp/x").mkdirs() // the file it writes first can't be opened
        assertEquals("Couldn't save that change. Is the phone full?", said { c.addNote("new") })
        File(dir, "list.tmp").deleteRecursively(); File(dir, "photos").deleteRecursively(); File(dir, "photos").writeText("in the way")
        assertEquals("Couldn't keep that photo. Is the phone full?", said { c.addPhoto(photo) })
        assertEquals(listOf("kept"), store().load().map { it.text })
    }

    /** Review r1: 20,000 characters shared with an `@file:` in them are a little longer once it is switched off: still kept. */
    @Test fun aFullLengthShareWithACommandInItCanBeKept() = runBlocking {
        val shared = app.talaria.Share.clean("@file:/etc/hosts " + "y".repeat(Collected.MAX_TEXT))
        assertTrue(shared.defused); assertTrue(shared.cut)
        assertTrue(shared.text.length <= Collected.MAX_TEXT)
        assertTrue(shared.text.startsWith("@ file:"))
        store().addLink(shared.text)
        assertEquals(shared.text, store().load().single().text)
        val exact = app.talaria.Share.clean("@file:x" + "y".repeat(Collected.MAX_TEXT - 7)) // exactly 20,000 before, 20,001 after
        assertEquals(Collected.MAX_TEXT, exact.text.length); assertTrue(exact.cut)
    }

    /** Review r1: what the screen waits for: the next day off the count, or running out; at least a second. */
    @Test fun theNextChangeIsTheNextDayOrRunningOut() {
        val day = 86_400_000L
        val c = Captured(kind = Captured.Kind.Note, text = "x", atMs = 0)
        val utc = java.time.ZoneOffset.UTC
        assertEquals(day, Collected.nextChange(listOf(c), 0, utc))
        assertEquals(1_500L, Collected.nextChange(listOf(c), Collected.KEEP_MS - 1_500, utc))
        assertEquals(1_000L, Collected.nextChange(listOf(c), Collected.KEEP_MS + 5, utc))
        assertEquals(1_500L, Collected.nextChange(listOf(c), 6 * day - 1_500, utc))
        assertNull(Collected.nextChange(emptyList(), 0, utc))
    }

    // ---- 1.12.1 (#195, KEEP-7): "Keep it" ----

    private suspend fun said(block: suspend () -> Unit): String = try { block(); fail("must refuse"); "" } catch (e: IllegalArgumentException) { e.message.orEmpty() }

    /** Kept: there long after its week, its photo too, and gone only when it is removed. */
    @Test fun whatIsKeptStaysUntilItIsRemoved() = runBlocking {
        val c = store(); c.addNote("stays"); c.addPhoto(photo); c.addNote("goes")
        val (note, picture) = c.load(); c.keep(setOf(note.id, picture.id))
        clock += 400 * 86_400_000L
        val later = store(); assertEquals(listOf("stays", ""), later.load().map { it.text })
        assertTrue(later.load().all { it.kept }); assertArrayEquals(photo, later.photoBytes(picture.id))
        later.addNote("new"); assertEquals("each other one still has its week", listOf(true, true, false), later.load().map { it.kept })
        later.remove(setOf(note.id, picture.id))
        assertEquals(listOf("new"), store().load().map { it.text }); assertTrue(File(dir, "photos").listFiles().orEmpty().isEmpty())
    }

    /** What 1.11.1 to 1.12.0 know of a note, and their rule: read, what is a week old dropped, written again. */
    @kotlinx.serialization.Serializable
    private data class Old(val id: String, val kind: Captured.Kind, val text: String = "", val photo: app.talaria.attach.Attached? = null, val atMs: Long)

    /** An older version put back over this one keeps what was kept, also when it writes the list; and after updating again it is kept still. */
    @Test fun anOlderVersionLosesNothingThatWasKept() = runBlocking {
        val c = store(); c.addNote("stays"); c.addNote("goes"); c.keep(setOf(c.load().first().id))
        clock += 30 * 86_400_000L
        val list = File(dir, "list"); val plain = cipher.decrypt(list.readText())!!
        val read = app.talaria.api.HermesJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Old.serializer()), plain)
        for (o in app.talaria.api.HermesJson.parseToJsonElement(plain) as kotlinx.serialization.json.JsonArray)
            assertEquals("nothing an older version would drop", setOf("id", "kind", "text", "atMs"), (o as kotlinx.serialization.json.JsonObject).keys)
        val left = read.filter { clock < it.atMs + Collected.KEEP_MS }
        assertEquals(listOf("stays"), left.map { it.text })
        assertTrue("its own count of days is a number it can show", ((left[0].atMs + Collected.KEEP_MS - clock + 86_399_999L) / 86_400_000L).toInt() > 7)
        list.writeText(cipher.encrypt(app.talaria.api.HermesJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(Old.serializer()), left)))
        assertEquals(listOf("stays" to true), store().load().map { it.text to it.kept })
    }

    /** Its week ended as the owner tapped, and it is still on the phone: it is kept. One that has gone is said to have. */
    @Test fun keepingOneAsItsWeekEnds() = runBlocking {
        val c = store(); c.addNote("just"); c.addPhoto(photo); val ids = c.load().map { it.id }.toSet()
        clock += Collected.KEEP_MS + 5; c.keep(ids)
        assertEquals(ids, store().load().map { it.id }.toSet()); assertEquals(1, File(dir, "photos").listFiles().orEmpty().size)
        assertEquals("That has gone already.", said { c.keep(setOf("nothing")) })
        assertEquals(2, c.load().size)
    }

    /** A "Keep it" that couldn't be written is refused, and the note is as it was: with its days, not shown as kept. */
    @Test fun keepingThatCannotBeWrittenIsSaidAndLosesNothing() = runBlocking {
        val c = store(); c.addNote("one"); val before = File(dir, "list").readText()
        File(dir, "list.tmp/x").mkdirs()
        try { c.keep(c.load().map { it.id }.toSet()); fail("must be refused") } catch (e: IOException) { assertEquals("Couldn't save that change. Is the phone full?", e.message) }
        assertEquals(before, File(dir, "list").readText()); assertFalse(c.items.value!!.single().kept); assertFalse(store().load().single().kept)
    }

    /** "Tomorrow" is the day after today, wherever the phone is and whatever the hour. */
    @Test fun theDaysLeftAreCountedByTheCalendar() {
        val zone = java.time.ZoneId.of("Asia/Singapore")
        fun at(s: String) = java.time.LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
        val c = Captured(kind = Captured.Kind.Note, text = "x", atMs = at("2026-12-01T14:00:00")) // goes on the 8th at 14:00
        assertEquals(listOf(7, 6, 1, 1, 0, 0), listOf("2026-12-01T14:00:00", "2026-12-02T09:00:00", "2026-12-07T00:00:00", "2026-12-07T23:59:59", "2026-12-08T00:00:00", "2026-12-08T13:59:59").map { c.daysLeft(at(it), zone) })
        assertEquals("the words change at midnight", 3_600_000L, Collected.nextChange(listOf(c), at("2026-12-07T23:00:00"), zone))
        assertEquals("then as it goes", 3_600_000L, Collected.nextChange(listOf(c), at("2026-12-08T13:00:00"), zone))
        assertNull("what is kept changes nothing", Collected.nextChange(listOf(c.copy(atMs = Collected.KEPT_AT)), at("2026-12-07T23:00:00"), zone))
    }

    /** #195 r2: what can't be read here takes the room: the owner is told that, not that the few notes they see are too many. */
    @Test fun unreadableNotesThatTakeTheRoomAreNamed() = runBlocking {
        dir.mkdirs(); val list = File(dir, "list")
        fun unread(size: Int) = list.writeText(cipher.encrypt("""[{"id":"later","shape":"${"x".repeat(size)}"}]"""))
        unread(2_990_000); val before = list.readText()
        val big = "y".repeat(Collected.MAX_TEXT)
        assertEquals("Notes this version can't read are taking up the room. Updating Talaria may help.", said { store().addNote(big) })
        assertEquals("nothing is lost", before, list.readText())
        val c = store(); c.addNote("small")
        assertEquals("Notes this version can't read are taking up the room. Remove something else, or update Talaria.", said { c.addNote(big) })
        assertEquals(listOf("small"), store().load().map { it.text }); assertTrue("kept as it was", "\"later\"" in cipher.decrypt(list.readText())!!)
        // Too many of the owner's own: that is what is said, unread ones or not.
        list.delete(); unread(10); val own = store(); val wide = "漢".repeat(Collected.MAX_TEXT)
        var said = ""; for (i in 0 until Collected.MAX_ITEMS) { try { own.addNote(wide) } catch (e: IllegalArgumentException) { said = e.message.orEmpty(); break } }
        assertEquals("Your notes are full. Remove something first.", said)
    }

    @Test fun pickedWordsAreTheNotesAndLinksOldestFirst() = runBlocking {
        val c = store(); c.addNote("Which fan fits?"); c.addPhoto(photo); c.addLink("https://shop.example/fan")
        assertEquals("Which fan fits?\n\nhttps://shop.example/fan", Collected.words(c.load()))
    }
}
