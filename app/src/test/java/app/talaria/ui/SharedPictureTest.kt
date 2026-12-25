package app.talaria.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import app.talaria.SharedText
import app.talaria.data.Captured
import app.talaria.data.Collected
import app.talaria.data.Drafts
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.fakes.RoboCursor
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** 0.0.2 (OUT-13): shared pictures: the sheet says which they are, and they can go to Saved: all of them or none. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class SharedPictureTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule() // as on a phone: what is read elsewhere is shown from the main thread
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5_000) { System.currentTimeMillis() >= end } }
    private fun kept() = apart { h.graph.collected.load() }
    private fun photoFiles() = File(h.folder, "collected").walkTopDown().count { it.isFile && it.name != "list" }

    private fun jpeg(w: Int = 60, hh: Int = 40): ByteArray = ByteArrayOutputStream().also { Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    /** With what a camera writes in it. */
    private fun fromACamera(): ByteArray { val j = jpeg(); val x = "Exif\u0000\u0000SECRETPLACE 51.5N".toByteArray(Charsets.ISO_8859_1); val len = x.size + 2
        return j.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), len.toByte()) + x + j.copyOfRange(2, j.size) }
    private val broken = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(400) { 7 }
    private val opened = AtomicInteger()
    private var n = 0
    private fun uri(bytes: ByteArray, name: String? = "photo.jpg", before: () -> Unit = {}): String {
        val u = Uri.parse("content://other.app/${n++}"); val r = Shadows.shadowOf(h.context.contentResolver)
        r.registerInputStreamSupplier(u) { opened.incrementAndGet(); before(); bytes.inputStream() }
        if (name != null) r.setCursor(u, RoboCursor().apply { setColumnNames(listOf(OpenableColumns.DISPLAY_NAME)); setResults(arrayOf(arrayOf<Any>(name))) })
        return u.toString()
    }
    private fun app(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local)) {
        h = UiHarness(*agents); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag(if (agents.isEmpty()) "firstRunStart" else "newChat") }; idle()
    }
    private fun share(vararg files: String, text: String = "") = compose.runOnUiThread { h.graph.shared.value = SharedText(text, files = files.toList()) }
    private fun keep() { compose.onNodeWithTag("shareKeep").performScrollTo().performClick(); compose.waitForIdle() }

    @Test fun aSharedPictureIsNamedShownAndKept() {
        app(); share(uri(fromACamera())); until { has("photo.jpg") && hasTag("sharePicture") && hasTag("shareKeep") }
        assertFalse(has("1 file"))
        keep(); until { h.graph.shared.value == null }
        val c = kept().single(); assertEquals(Captured.Kind.Photo, c.kind)
        val b = apart { h.graph.collected.photoBytes(c.id) }!!
        assertEquals("a JPEG of its own", 0xD8.toByte(), b[1]); assertFalse("nothing the camera wrote", "SECRETPLACE" in String(b, Charsets.ISO_8859_1))
        assertEquals(60, BitmapFactory.decodeByteArray(b, 0, b.size).width)
        assertTrue("in no chat's box", h.graph.drafts[Drafts.newChat("agent-0")].isEmpty); assertTrue(local.runs.isEmpty())
        // and it is found again where the message says
        idle(); compose.fromListMenu("Saved"); until { hasTag("collected-${c.id}") }
    }
    @Test fun severalSayHowManyMoreAndAreAllKept() {
        app(); share(uri(jpeg()), uri(jpeg(), "b.png"), uri(jpeg(), "c.png")); until { has("photo.jpg and 2 more") && hasTag("shareKeep") }
        keep(); until { h.graph.shared.value == null }; assertEquals(3, kept().size); assertEquals(3, photoFiles())
    }
    @Test fun oneThatCannotBeReadKeepsNoneAndSaysWhich() {
        app(); share(uri(jpeg()), uri(broken, "torn.jpg")); until { hasTag("shareKeep") }
        keep(); until { has("“torn.jpg” isn't a picture this phone can read.") }; idle()
        assertEquals(0, kept().size); assertEquals(0, photoFiles()); assertNotNull("the share is still there", h.graph.shared.value); assertTrue(hasTag("shareKeep") && hasTag("share-agent-0"))
    }
    @Test fun aFullSavedKeepsNoneAndTheShareStays() {
        app(); apart { repeat(Collected.MAX_PHOTOS - 1) { h.graph.collected.addPhoto(jpeg()) } }
        share(uri(jpeg()), uri(jpeg(), "b.jpg")); until { hasTag("shareKeep") }
        keep(); until { has("Saved holds 10 photos at most and has 9.") }; idle()
        assertEquals(9, kept().size); assertEquals(9, photoFiles()); assertNotNull(h.graph.shared.value)
    }
    @Test fun onlyPicturesAreOfferedToSaved() {
        app(); share(uri(jpeg()), uri("%PDF-1.7 and so on".toByteArray(), "paper.pdf")); until { has("photo.jpg and 1 more") && hasTag("sharePicture") }; idle()
        assertFalse(hasTag("shareKeep")); assertTrue(hasTag("share-agent-0"))
    }
    @Test fun behindTheLockNothingIsOpenedOrShown() {
        app(); compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; idle()
        share(uri(jpeg())); idle(); settle(500); assertEquals(0, opened.get()); // reading happens on another thread: time enough for it to be seen
        assertFalse(has("photo.jpg")); assertFalse(hasTag("shareKeep"))
        compose.runOnUiThread { h.graph.lock.unlocked() }; until { has("photo.jpg") && hasTag("shareKeep") }
    }
    /** The second picture is being read for Saved, and stays so until [then] has been done to the sheet. */
    private fun whileSaving(then: () -> Unit) {
        app(); val gate = CountDownLatch(1); val reading = CountDownLatch(1); var hold = false
        share(uri(jpeg()), uri(jpeg(), "slow.jpg") { if (hold) { reading.countDown(); gate.await() } }); until { hasTag("shareKeep") && hasTag("sharePicture") }
        hold = true; keep(); until { reading.count == 0L }; assertTrue(has("Saving…"))
        try { then(); until { h.graph.shared.value == null } } finally { hold = false; gate.countDown() }
        until { h.graph.importer.saving == null }; idle()
        assertEquals(0, kept().size); assertEquals(0, photoFiles())
    }
    /** Closed as the owner does it: none is in Saved, also not later. */
    @Test fun dismissedHalfwayNothingIsKept() {
        whileSaving { compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss), useUnmergedTree = true).performSemanticsAction(SemanticsActions.Dismiss) }
        assertTrue("in no chat's box", h.graph.drafts[Drafts.newChat("agent-0")].isEmpty)
    }
    /** Sent to a chat after all: there, once, and not in Saved as well. */
    @Test fun aChatChosenHalfwayGetsThemAndSavedDoesNot() {
        whileSaving { compose.onNodeWithTag("share-agent-0").performScrollTo().performClick() }
        until { h.graph.drafts[Drafts.newChat("agent-0")].files.size == 2 && h.graph.importer.idle }; idle()
        assertEquals(2, h.graph.drafts[Drafts.newChat("agent-0")].files.size); assertTrue(local.runs.isEmpty())
    }
    /** The app locks itself meanwhile: the owner asked, so it is still kept, once, and nothing shows over the lock. */
    @Test fun lockedMeanwhileItIsKeptOnce() {
        app(); val gate = CountDownLatch(1); var hold = false; val reading = CountDownLatch(1)
        share(uri(jpeg(), before = { if (hold) { reading.countDown(); gate.await() } })); until { hasTag("shareKeep") && hasTag("sharePicture") }
        hold = true; keep(); until { reading.count == 0L }
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; idle(); assertFalse(has("photo.jpg"))
        gate.countDown(); until { h.graph.importer.saving == null }; assertEquals(1, kept().size); assertNull(h.graph.shared.value)
    }
    @Test fun aPictureCanBeKeptBeforeAnyAgentIsAdded() {
        app(*emptyArray<Pair<String, FakeHermes>>()); share(uri(jpeg())); until { has("Add an agent to send it to a chat") && hasTag("shareKeep") }
        keep(); until { h.graph.shared.value == null }; assertEquals(1, kept().size)
    }
    @Test fun aDocumentStillNeedsAnAgent() {
        app(*emptyArray<Pair<String, FakeHermes>>()); share(uri("%PDF-1.7".toByteArray(), "paper.pdf")); until { h.graph.shared.value == null }; assertEquals(0, kept().size)
    }
}
