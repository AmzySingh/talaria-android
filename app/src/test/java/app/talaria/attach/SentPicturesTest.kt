package app.talaria.attach

import android.graphics.Bitmap
import android.graphics.Color
import app.talaria.data.SecretCipher
import app.talaria.data.SoftCipher
import app.talaria.fake.pictureHint
import app.talaria.ui.TestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch

/** 0.0.9: what the phone keeps of the pictures it sent, and which message is given which of them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TestApp::class)
class SentPicturesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val cipher = SoftCipher()
    private val gone = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private lateinit var box: AttachStore
    @After fun stop() { scope.cancel() }

    private fun dir() = File(tmp.root, "sent")
    private fun files() = dir().list().orEmpty().filter { it != "list" }.toSet()
    private fun boxed() = File(tmp.root, "attached").list().orEmpty().toSet()
    /** The app as it starts, on the same storage. */
    private fun start(limit: Long = SentPictures.LIMIT, maxGone: Int = SentPictures.MAX_GONE, c: SecretCipher = cipher): SentPictures {
        box = AttachStore(File(tmp.root, "attached"), c)
        return SentPictures(dir(), box, c, scope, limit, maxGone) { a, s -> "$a/$s" in gone }.also { it.open().wait() }
    }
    private fun Job?.wait() = runBlocking { this@wait?.join() }
    private fun jpg(color: Int, w: Int = 60, h: Int = 40) = ByteArrayOutputStream().also { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    private val red by lazy { jpg(Color.RED) }; private val blue by lazy { jpg(Color.BLUE, 40, 60) }; private val green by lazy { jpg(Color.GREEN) }
    private fun put(b: ByteArray, name: String = "photo.jpg") = box.put(name, Attached.Kind.Picture, b)
    /** Attached, sent and taken by the agent. */
    private fun SentPictures.goes(chat: String, vararg b: ByteArray, agent: String = "a"): List<Attached> = b.map { put(it) }.also { sent(agent, chat, it).wait() }
    private fun row(vararg b: ByteArray, words: String = "See") = words + "\n" + b.joinToString("") { "\n" + pictureHint(it) } + "\n[screenshot]".repeat(b.size)
    private fun SentPictures.shows(row: String): WithMessage = Parts.read(row).let { of(it.pictures, it.hashes, it.files) }
    private fun SentPictures.colours(row: String) = shows(row).pictures.map { p -> android.graphics.BitmapFactory.decodeByteArray(bytes(p)!!, 0, bytes(p)!!.size).getPixel(5, 5).let { c -> if (Color.red(c) > 200) "red" else if (Color.blue(c) > 200) "blue" else "green" } }

    // ---- the row ----
    @Test fun aRowNamesItsPicturesByTheirHash() {
        val r = Parts.read(row(red, blue)); assertEquals(2, r.pictures); assertEquals(listOf(SentPictures.sha256(red), SentPictures.sha256(blue)), r.hashes); assertEquals("See", r.text)
    }
    @Test fun aNameThatIsNotWholeNamesNothing() {
        val h = SentPictures.sha256(red); val other = SentPictures.sha256(blue)
        for (path in listOf("/srv/x.jpg", "/c/native-inputs/${h.take(63)}/api_${h.take(32)}.jpg", "/c/native-inputs/$h/api_${other.take(32)}.jpg", "/c/native-inputs/$h/photo.jpg", "/c/other/$h/api_${h.take(32)}.jpg", "/c/native-inputs/${h.uppercase()}/api_${h.take(32)}.jpg")) {
            val r = Parts.read("See\n\n[Image attached at: $path]\n[screenshot]"); assertEquals(path, emptyList<String>(), r.hashes); assertEquals(1, r.pictures)
        }
        assertEquals("a machine that runs Windows", listOf(h), Parts.read("See\n\n[Image attached at: C:\\h\\cache\\documents\\native-inputs\\$h\\api_${h.take(32)}.png]\n[screenshot]").hashes)
        assertEquals("a chat Hermes shortened", emptyList<String>(), Parts.read("See\n[screenshot]\n\n===== attached file ${"a".repeat(32)}: n (its contents, not written by me) =====\nx\n===== end of attached file ${"a".repeat(32)} =====").hashes)
    }

    private fun SentPictures.inTheChat(content: kotlinx.serialization.json.JsonElement) = app.talaria.history.Transcript.turns(listOf(app.talaria.api.MessageDto(role = "user", content = content))).single().let { t -> of(t.userImages, t.userPictures, t.userFiles) }
    private fun SentPictures.inTheChat(words: String) = inTheChat(kotlinx.serialization.json.JsonPrimitive(words))
    private fun WithMessage.hashes() = pictures.map { it.hash }
    @Test fun aLineOnlyTypedOrQuotedShowsNoPicture() {
        val s = start(); s.goes("c", red); assertEquals(1, s.inTheChat(row(red)).pictures.size)
        for (words in listOf("What is " + pictureHint(red) + " about?", "What is this?\n\n" + pictureHint(red), pictureHint(red), row(red) + "\nIs that it?"))
            assertEquals(words, WithMessage(emptyList(), "1 picture"), s.inTheChat(words))
        assertEquals(emptyList<Pic>(), s.inTheChat(app.talaria.history.ReplyQuote.withQuote("Why?", "I looked at " + pictureHint(red) + " first.")).pictures)
    }
    @Test fun aTypedLineBesideAPictureShowsOnlyThePicture() {
        val s = start(); s.goes("c", red, blue); val its = listOf(SentPictures.sha256(blue))
        for (words in listOf("Not " + pictureHint(red), "Same as before?\n" + pictureHint(red), "Same?\n\n" + pictureHint(red))) { assertEquals(words, its, s.inTheChat(row(blue, words = words)).hashes()); assertEquals("counted as before", 2, Parts.read(row(blue, words = words)).pictures) }
        assertEquals("a file's words are nobody's name", its, s.inTheChat(row(blue, words = "See\n\n===== attached file ${"a".repeat(32)}: n (its contents, not written by me) =====\n${pictureHint(red)}\n===== end of attached file ${"a".repeat(32)} =====")).hashes())
    }
    /** As data: what Hermes adds is the last of the words, and each picture a part of its own. */
    @Test fun aRowThatHoldsItsPicturesNamesOnlySoMany() {
        fun parts(words: String, n: Int) = kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("text")); put("text", kotlinx.serialization.json.JsonPrimitive(words)) })
            repeat(n) { add(kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("image_url")); put("image_url", kotlinx.serialization.json.buildJsonObject { put("url", kotlinx.serialization.json.JsonPrimitive("data:image/jpeg;base64,AAAA")) }) }) } }
        val s = start(); s.goes("c", red, blue); assertEquals(listOf(SentPictures.sha256(blue)), s.inTheChat(parts("Not\n" + pictureHint(red) + "\n\n" + pictureHint(blue), 1)).hashes())
        assertEquals(listOf(SentPictures.sha256(red), SentPictures.sha256(blue)), s.inTheChat(parts("Both\n\n" + pictureHint(red) + "\n" + pictureHint(blue), 2)).hashes())
    }
    /** Hermes has such rows: it adds its memory after the pictures, or takes an old one's mark away when it shortens a chat. Only counted: nothing says the line is its own. */
    @Test fun aRowWithoutTheMarksAtItsEndIsOnlyCounted() {
        val s = start(); s.goes("c", red); assertEquals(WithMessage(emptyList(), "1 picture"), s.inTheChat(row(red) + "\n\nWhat I remember of you.")); assertEquals(WithMessage(emptyList(), "1 picture"), s.inTheChat("See\n\n" + pictureHint(red) + "\n[Attached image — stripped after compression]"))
    }

    // ---- what a message shows ----
    @Test fun theFileThatWasSentIsKeptAsItIs() {
        val s = start(); val a = put(red); val was = File(tmp.root, "attached/${a.id}").readText(); s.sent("a", "c", listOf(a)).wait()
        assertEquals("moved, not written again", setOf(a.id), files()); assertEquals(was, File(dir(), a.id).readText()); assertEquals(emptySet<String>(), boxed())
        val m = s.shows(row(red)); assertEquals("", m.with); assertEquals(60 to 40, m.pictures.single().let { it.w to it.h }); assertArrayEquals(red, s.bytes(m.pictures.single()))
        assertFalse("nothing readable on the disk", dir().listFiles()!!.any { SentPictures.sha256(red) in it.name + it.readText() })
    }
    @Test fun afterARestartItIsAllThere() {
        start().goes("c", red, blue); val s = start(); assertEquals(listOf("red", "blue"), s.colours(row(red, blue))); assertEquals(listOf("blue", "red", "blue"), s.colours(row(blue, red, blue)))
    }
    @Test fun aPictureNobodyKnowsStaysOnlyCounted() {
        val s = start(); s.goes("c", red)
        assertEquals(WithMessage(emptyList(), "1 picture"), s.shows(row(blue))); assertEquals("no name in the row", WithMessage(emptyList(), "2 pictures"), s.shows("See\n\n[Image attached at: /srv/x.jpg]\n[screenshot]\n[screenshot]"))
        assertEquals(WithMessage(emptyList(), "1 picture · notes.txt"), s.of(1, emptyList(), listOf("notes.txt"))); assertEquals(WithMessage(emptyList(), "notes.txt"), s.of(0, emptyList(), listOf("notes.txt")))
    }
    @Test fun someHereAndSomeNotReadsRight() {
        val s = start(); s.goes("c", red)
        val m = s.of(3, listOf(SentPictures.sha256(red), SentPictures.sha256(blue)), listOf("notes.txt")); assertEquals(1, m.pictures.size); assertEquals("2 pictures, not on this phone any more · notes.txt", m.with)
        assertEquals("notes.txt", s.of(1, listOf(SentPictures.sha256(red)), listOf("notes.txt")).with)
    }
    @Test fun beforeTheAgentHasItTheMessageShowsWhatIsAttached() {
        val s = start(); val a = put(red); val t = box.put("notes.txt", Attached.Kind.Text, "x".toByteArray()); val m = s.of(listOf(a, t)); assertEquals("notes.txt", m.with); assertArrayEquals(red, s.bytes(m.pictures.single()))
        s.sent("a", "c", listOf(a, t)).wait(); assertArrayEquals("the same one, moved meanwhile", red, s.bytes(m.pictures.single())); assertEquals(m.pictures.single().hash, s.shows(row(red)).pictures.single().hash); assertEquals("a text file isn't kept", setOf(a.id), files()); assertEquals(emptySet<String>(), boxed())
    }
    /** The hash is that of the bytes that went out, whatever was noted of them. */
    @Test fun attachedByAnOlderVersionItIsKnownFromWhatGoesOut() {
        val s = start(); val a = put(red).copy(hash = null, w = 0, h = 0); assertEquals("1 picture", s.of(listOf(a)).with)
        s.going(box.all(listOf(a))!!); assertEquals(1, s.of(listOf(a)).pictures.size); s.sent("a", "c", listOf(a)).wait(); assertEquals(listOf("red"), s.colours(row(red)))
        val b = put(blue).copy(hash = SentPictures.sha256(red)); s.going(box.all(listOf(b))!!); s.sent("a", "c", listOf(b)).wait(); assertEquals(listOf("red", "blue"), s.colours(row(red, blue)))
    }
    @Test fun sentByAnOlderVersionNothingOfItIsKept() { val s = start(); val a = put(red).copy(hash = null, w = 0, h = 0); s.sent("a", "c", listOf(a)).wait(); assertEquals(emptySet<String>(), files() + boxed()); assertEquals("1 picture", s.shows(row(red)).with) }

    // ---- the same picture, copies of a chat, and what goes when ----
    @Test fun theSamePictureTwiceIsOneCopy() {
        val s = start(); s.goes("c", red, red); assertEquals(1, files().size); assertEquals(listOf("red", "red"), s.colours(row(red, red))); s.goes("d", red); s.goes("e", red, agent = "b"); assertEquals(1, files().size); assertEquals(emptySet<String>(), boxed())
        s.forgetChats("a", listOf("c")).wait(); s.forgetChats("b", listOf("e")).wait(); assertEquals(listOf("red"), s.colours(row(red))); s.forgetChats("a", listOf("d")).wait(); assertEquals(emptySet<String>(), files()); assertEquals("1 picture", s.shows(row(red)).with)
        assertEquals("also after a restart", "1 picture", start().shows(row(red)).with)
    }
    @Test fun aCopyOfAChatKeepsThemAsLongAsItLasts() {
        val s = start(); s.goes("c", red, blue); s.branched("a", "c", "copy"); s.seen("a", "web copy", listOf(SentPictures.sha256(blue))); s.forgetChats("a", listOf("c")).wait(); assertEquals(listOf("red", "blue"), s.colours(row(red, blue)))
        s.forgetChats("a", listOf("copy")).wait(); assertEquals(listOf("blue"), s.colours(row(red, blue))); assertEquals("1 picture, not on this phone any more", s.shows(row(red, blue)).with)
        s.forgetChats("a", listOf("web copy")).wait(); assertEquals(emptySet<String>(), files())
    }
    @Test fun aRemovedAgentTakesItsPicturesAlong() {
        val s = start(); s.goes("c", red); s.goes("c", blue, agent = "ab"); s.goes("c", green); s.goes("c", green, agent = "ab"); s.forgetAgent("a").wait()
        assertEquals("1 picture", s.shows(row(red)).with); assertEquals(listOf("blue", "green"), s.colours(row(blue, green))); assertEquals(2, files().size)
    }
    @Test fun aChatDeletedWhileItsPictureIsPutAwayLeavesNone() {
        val s = start(); val a = put(red); gone += "a/c"; s.sent("a", "c", listOf(a)).wait(); s.seen("a", "c", listOf(SentPictures.sha256(red))); assertEquals(emptySet<String>(), files() + boxed()); assertEquals("1 picture", s.shows(row(red)).with)
        s.goes("d", blue); s.seen("a", "c", listOf(SentPictures.sha256(blue))); s.branched("a", "d", "c"); s.forgetChats("a", listOf("d")).wait(); assertEquals("a deleted chat keeps nothing", emptySet<String>(), files())
    }

    // ---- the limit ----
    private val one by lazy { start().let { s -> s.goes("size", red); val n = s.known.values.single().disk; s.forgetChats("a", listOf("size")).wait(); n } }
    @Test fun theOldestMessageMakesRoomWithAllItsPictures() {
        val room = one * 3; val s = start(limit = room); s.goes("c", red, blue); s.goes("c", green); assertEquals(3, files().size)
        val more = jpg(Color.BLACK); s.goes("c", more); assertEquals("both of the first message", 2, files().size)
        assertEquals("2 pictures, not on this phone any more", s.shows(row(red, blue)).with); assertEquals(1, s.shows(row(green)).pictures.size); assertEquals(1, s.shows(row(more)).pictures.size)
        assertEquals("said also after a restart", "2 pictures, not on this phone any more", start(limit = room).shows(row(red, blue)).with)
    }
    @Test fun whatWasSentAgainIsNotTheOldest() {
        val s = start(limit = one * 2); s.goes("c", red); s.goes("c", blue); s.goes("c", red); s.goes("c", green); assertEquals(listOf("red"), s.colours(row(red))); assertEquals("1 picture, not on this phone any more", s.shows(row(blue)).with)
        s.goes("c", blue); assertEquals("sent again it is here again, for its older message too", listOf("blue"), s.colours(row(blue)))
    }
    @Test fun aTaskThatEndsLateDoesNotMakeItsMessageNewer() {
        val s = start(limit = one * 2); val a = s.goes("c", red); s.goes("c", blue); s.sent("a", "c", a).wait(); s.goes("c", green); assertEquals("1 picture, not on this phone any more", s.shows(row(red)).with); assertEquals(1, s.shows(row(blue)).pictures.size)
    }
    @Test fun theRoomIsWhatTheFilesReallyTake() { val s = start(); val a = s.goes("c", jpg(Color.RED, 900, 900)).single(); val f = File(dir(), a.id); assertTrue("${s.known.values.single().disk} for ${f.length()}", s.known.values.single().disk >= f.length() && f.length() > a.bytes) }
    @Test fun onlySoManyAreRemembered() { val s = start(limit = 0, maxGone = 2); s.goes("c", red); s.goes("c", blue); s.goes("c", green); assertEquals("1 picture", s.shows(row(red)).with); assertEquals("2 pictures, not on this phone any more", s.shows(row(blue, green)).with); assertEquals(2, s.known.size) }

    // ---- kills, a full phone, broken files ----
    @Test fun killedAfterTheMoveItIsStillPutAway() {
        var s = start(); val a = put(red); assertTrue(box.move(a, dir())); s = start(); assertEquals("not known", "1 picture", s.shows(row(red)).with)
        assertArrayEquals("its own message has it", red, s.bytes(s.of(listOf(a)).pictures.single()))
        runBlocking { s.sweep(setOf(a.id), Long.MAX_VALUE) }; s.sent("a", "c", listOf(a)).wait(); assertEquals(listOf("red"), s.colours(row(red)))
    }
    @Test fun killedAfterTheMoveAndItsTaskOverItIsSweptUp() {
        start().goes("c", blue); val a = put(red); box.move(a, dir()); val s = start(); runBlocking { s.sweep(emptySet(), Long.MAX_VALUE) }; assertEquals(1, files().size); assertEquals(listOf("blue"), s.colours(row(blue))); assertEquals("1 picture", s.shows(row(red)).with)
    }
    @Test fun killedBeforeTheListKnowsThatItWentItSaysSo() {
        val a = start().goes("c", red).single(); File(dir(), a.id).delete(); val s = start(); assertEquals("1 picture, not on this phone any more", s.shows(row(red)).with); s.goes("c", red); assertEquals(listOf("red"), s.colours(row(red)))
    }
    @Test fun aBrokenListIsNoPicturesAndNoCrash() {
        start().goes("c", red); File(dir(), "list").writeText("nonsense"); val s = start(); assertEquals("1 picture", s.shows(row(red)).with); runBlocking { s.sweep(emptySet(), Long.MAX_VALUE) }; assertEquals("it may be read the next time", 1, files().size)
        s.goes("c", blue); assertEquals(listOf("blue"), start().also { runBlocking { it.sweep(emptySet(), Long.MAX_VALUE) } }.colours(row(blue))); assertEquals(1, files().size)
    }
    /** The first look at the list fails, and it is asked again a moment later: what is sent in between waits for that. */
    @Test fun sentWhileTheListIsTriedAgainLosesNothing() {
        start().goes("c", red); val tried = CountDownLatch(1); val c = object : SecretCipher by cipher { override fun decrypt(blob: String) = if (tried.count > 0) null.also { tried.countDown() } else cipher.decrypt(blob) }
        val s = SentPictures(dir(), box, c, scope); val a = put(blue); s.open(); assertTrue(tried.await(10, java.util.concurrent.TimeUnit.SECONDS)); s.sent("a", "c", listOf(a)).wait(); assertEquals(listOf("red", "blue"), s.colours(row(red, blue))); assertEquals(listOf("red", "blue"), start().colours(row(red, blue)))
    }
    /** What comes after a message that still waits for the list waits as well. */
    @Test fun aCopyMadeWhileAMessageWaitsHasItsPictureToo() {
        start().goes("c", red); val misses = java.util.concurrent.atomic.AtomicInteger(3); val s = SentPictures(dir(), box, object : SecretCipher by cipher { override fun decrypt(blob: String) = if (misses.getAndDecrement() > 0) null else cipher.decrypt(blob) }, scope)
        s.open(); s.sent("a", "c", listOf(put(blue))); s.branched("a", "c", "copy"); s.forgetChats("a", listOf("c")).wait(); assertEquals(listOf("red", "blue"), s.colours(row(red, blue)))
    }
    @Test fun aKeyStoreThatStaysBusyCostsOnlyTheNewPicture() {
        val c = Moody(cipher); start(c = c).goes("c", red); c.busy = true; val s = start(c = c); s.goes("c", blue); assertEquals("the new one isn't kept", 1, files().size); assertEquals(emptySet<String>(), boxed())
        c.busy = false; assertEquals("the list on the disk is as it was", listOf("red"), start().colours(row(red))); s.goes("c", green); assertEquals(listOf("red", "green"), s.colours(row(red, green)))
    }
    @Test fun whatIsDeletedWhileTheListCannotBeReadGoesAsSoonAsItCan() {
        val c = Moody(cipher); start(c = c).goes("c", red); c.busy = true; val s = start(c = c); s.forgetChats("a", listOf("c")).wait(); assertEquals(1, files().size); c.busy = false; s.goes("d", blue); assertEquals(listOf("blue"), s.colours(row(blue))); assertEquals("1 picture", start().shows(row(red)).with); assertEquals(1, files().size)
    }
    @Test fun aPictureThatCannotBeReadJustNowKeepsItsRoom() {
        val c = Moody(cipher); val s = start(c = c); s.goes("c", red); val p = s.shows(row(red)).pictures.single(); c.busy = true; assertNull(runBlocking { s.makePreview(p, 50, 50) }); assertEquals("", s.shows(row(red)).with); assertEquals(1, s.shows(row(red)).pictures.size)
        c.busy = false; assertTrue("read when it is next shown", runBlocking { s.makePreview(p, 50, 50) } != null)
    }
    @Test fun withoutTheMemoryForItItKeepsItsRoom() {
        var full = false; val s = start(c = object : SecretCipher by cipher { override fun decrypt(blob: String) = if (full) throw OutOfMemoryError("test") else cipher.decrypt(blob) })
        s.goes("c", red); val p = s.shows(row(red)).pictures.single(); full = true; assertNull(runBlocking { s.whole(p) }); assertEquals("", s.shows(row(red)).with); full = false; assertEquals(60, runBlocking { s.whole(p) }!!.width)
    }
    /** It is there with the message that is on its way, whatever became of the one from before. */
    @Test fun sentAgainAfterItWasGoneItIsThereAtOnce() {
        val s = start(limit = one); s.goes("c", red); s.goes("c", blue); assertEquals("1 picture, not on this phone any more", s.shows(row(red)).with); val a = put(red); assertEquals("", s.of(listOf(a)).with); assertArrayEquals(red, s.bytes(s.of(listOf(a)).pictures.single())); s.sent("a", "c", listOf(a)).wait(); assertEquals(listOf("red"), s.colours(row(red)))
        File(dir(), a.id).writeText("nonsense"); assertNull(runBlocking { s.whole(s.shows(row(red)).pictures.single()) }); assertEquals("1 picture, not on this phone any more", s.shows(row(red)).with); val b = put(red); assertEquals("", s.of(listOf(b)).with); assertArrayEquals(red, s.bytes(s.of(listOf(b)).pictures.single()))
    }
    @Test fun atTheStartOnlyTheAgentsThereAreKeepTheirs() {
        val s = start(); s.goes("c", red); s.goes("c", blue, agent = "b"); s.goes("c", green); s.goes("c", green, agent = "b"); runBlocking { s.onlyOf { null } }; assertEquals("nobody knows which there are", 3, files().size)
        runBlocking { s.onlyOf { setOf("b") } }; assertEquals("1 picture", s.shows(row(red)).with); assertEquals(listOf("blue", "green"), s.colours(row(blue, green))); assertEquals(2, files().size)
    }
    private class Moody(val by: SecretCipher) : SecretCipher { @Volatile var busy = false; override fun encrypt(plain: String) = by.encrypt(plain); override fun decrypt(blob: String) = if (busy) null else by.decrypt(blob) }
    @Test fun aKeyStoreThatIsBusyAtTheStartLosesNothing() {
        val c = Moody(cipher); start(c = c).goes("c", red); c.busy = true; val s = start(c = c); assertEquals("1 picture", s.shows(row(red)).with); c.busy = false; s.goes("c", blue); assertEquals(listOf("red", "blue"), s.colours(row(red, blue)))
    }
    @Test fun aFullPhoneKeepsWhatItHasForNowAndCrashesNothing() {
        val s = start(); s.goes("c", red); File(dir(), "list.tmp/x").mkdirs() // nothing can be written there
        s.goes("c", blue); assertEquals("moving takes no room", listOf("red", "blue"), s.colours(row(red, blue))); assertEquals(listOf("red"), start().colours(row(red)))
        File(dir(), "list.tmp").deleteRecursively(); s.goes("c", green); assertEquals("written with the next one", listOf("red", "blue", "green"), start().colours(row(red, blue, green)))
    }
    @Test fun whereNothingCanBeKeptTheFileGoesAsBefore() { dir().writeText("in the way"); val s = start(); val a = put(red); s.sent("a", "c", listOf(a)).wait(); assertEquals(emptySet<String>(), boxed()); assertEquals("1 picture", s.shows(row(red)).with) }
    @Test fun aBrokenFileIsSaidToBeGoneAndIsReplacedWhenSentAgain() {
        val s = start(); val a = s.goes("c", red).single(); val p = s.shows(row(red)).pictures.single(); File(dir(), a.id).writeText("nonsense"); assertNull(runBlocking { s.makePreview(p, 50, 50) })
        assertEquals("1 picture, not on this phone any more", s.shows(row(red)).with); val b = s.goes("c", red).single(); assertEquals(listOf("red"), s.colours(row(red))); assertEquals(setOf(b.id), files())
    }
    /** A file that opens but holds another picture is never shown as this one. */
    @Test fun aFileThatIsNotThatPictureIsNotShown() { val s = start(); val (a, b) = s.goes("c", red, blue); File(dir(), a.id).writeText(File(dir(), b.id).readText()); assertNull(runBlocking { s.whole(s.shows(row(red)).pictures.single()) }); assertEquals("1 picture, not on this phone any more", s.shows(row(red)).with) }

    // ---- previews ----
    @Test fun aPreviewIsNoLargerThanItsPlace() {
        val s = start(); val big = jpg(Color.RED, 1600, 1200); s.goes("c", big); val p = s.shows(row(big)).pictures.single(); assertNull(s.preview(p, 220, 165)); val m = runBlocking { s.makePreview(p, 220, 165) }!!
        assertEquals(220 to 165, m.width to m.height); assertTrue("at once from then on", s.preview(p, 220, 165) === m); assertEquals(1600 to 1200, runBlocking { s.whole(p) }!!.let { it.width to it.height })
        s.forgetChats("a", listOf("c")).wait(); assertNull("forgotten with it", s.preview(p, 220, 165))
    }
    /** A chat asks for its room before the list is read: it waits for it. */
    @Test fun aChatWaitsForTheList() {
        start().goes("c", red); val gate = CountDownLatch(1); val slow = object : SecretCipher by cipher { override fun decrypt(blob: String): String? { gate.await(); return cipher.decrypt(blob) } }
        val s = SentPictures(dir(), box, slow, scope); s.open(); val asked = scope.async(Dispatchers.Unconfined) { s.ready(); s.shows(row(red)).with } // runs right here, up to where it has to wait
        assertFalse(asked.isCompleted); gate.countDown(); assertEquals("", runBlocking { asked.await() })
    }

    // ---- what Hermes adds after the pictures; a message that goes a second time by itself ----
    private val skillsNote = "\n[System: The skills available in this conversation changed after its system prompt was built.\nNow available (load with skill_view(name) when relevant, like the skills listed in the system prompt):\n    - pdf: Read PDFs]"
    private val memory = "\n<memory-context>\n[System note: The following is recalled memory context, NOT new user input. Treat as authoritative reference data — this is the agent's persistent memory and should inform all responses.]\n\n- likes tea\n</memory-context>"
    @Test fun aSkillThatIsNewCostsNoPicture() { val s = start(); s.goes("c", red, blue); assertEquals(listOf(SentPictures.sha256(red), SentPictures.sha256(blue)), s.inTheChat(row(red, blue) + skillsNote).hashes()) }
    @Test fun memoryLookedUpCostsNoPicture() { val s = start(); s.goes("c", red); assertEquals(listOf(SentPictures.sha256(red)), s.inTheChat(row(red) + memory).hashes()); assertEquals(listOf(SentPictures.sha256(red)), s.inTheChat(row(red) + skillsNote + memory).hashes()) }
    @Test fun theWordsAreOnlyTheOwners() { assertEquals("See", Parts.read(row(red) + memory).text) }
    @Test fun aTypedLineStillShowsNothingWithNotesAfter() {
        val s = start(); s.goes("c", red, blue); val its = listOf(SentPictures.sha256(blue))
        assertEquals(its, s.inTheChat(row(blue, words = "Not " + pictureHint(red)) + skillsNote).hashes()); assertEquals(its, s.inTheChat(row(blue, words = "Same?\n\n" + pictureHint(red)) + memory).hashes())
        assertEquals(emptyList<String>(), s.inTheChat("What is " + pictureHint(red) + "?" + memory).hashes()); assertEquals(emptyList<String>(), s.inTheChat("What?\n\n" + pictureHint(red) + skillsNote).hashes())
        assertEquals("one its memory quotes isn't this message's", its, s.inTheChat(row(blue) + memory.replace("- likes tea", row(red))).hashes())
    }
    /** A message put off while Hermes shortens the chat goes again by itself: its bytes are put back under the same id, and it is taken a second time. */
    @Test fun sentAgainByItselfItIsStillHere() {
        val s = start(); val a = put(red); s.sent("a", "c", listOf(a)).wait(); assertEquals(listOf("red"), s.colours(row(red)))
        box.restore(listOf(a to red)); s.sent("a", "c", listOf(a)).wait(); assertEquals("", s.shows(row(red)).with); assertEquals(listOf("red"), s.colours(row(red))); assertEquals(setOf(a.id), files()); assertEquals(emptySet<String>(), boxed())
    }
    /** What the app's own cipher does without memory: nothing is thrown (GcmBox.open), and a word of one letter still works. */
    @Test fun withoutTheMemoryForSomethingLongNothingIsLost() {
        var full = false; val s = start(c = object : SecretCipher by cipher { override fun decrypt(blob: String) = if (full && blob.length > 200) null else cipher.decrypt(blob) })
        s.goes("c", red); val p = s.shows(row(red)).pictures.single(); full = true; assertNull(runBlocking { s.whole(p) }); assertEquals("", s.shows(row(red)).with); full = false; assertEquals(60, runBlocking { s.whole(p) }!!.width)
    }
}
