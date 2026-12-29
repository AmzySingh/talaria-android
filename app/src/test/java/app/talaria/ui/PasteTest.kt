package app.talaria.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextRange
import app.talaria.attach.Attached
import app.talaria.attach.Parts
import app.talaria.chat.ChatModel
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** Android's own part: what the keyboard lends the app to read one picture, asked for and given back. */
@Implements(InputContentInfo::class)
class Lent {
    @Implementation fun requestPermission() { asked.incrementAndGet() }
    @Implementation fun releasePermission() { given.incrementAndGet() }
    companion object { val asked = AtomicInteger(); val given = AtomicInteger(); val out get() = asked.get() - given.get() }
}

/** WRITE-13: a picture pasted into the message box, or put there by the keyboard: attached as one from + is, and nothing else happens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class, shadows = [Lent::class])
class PasteTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var store: HeldStore
    private lateinit var sid: String
    private lateinit var other: String
    private val nav = Navigator(Screen.List)
    @Before fun setUp() { Lent.asked.set(0); Lent.given.set(0) }
    @After fun tearDown() { slow.countDown(); local.close() }

    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun passes(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end } }
    private fun still() { compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle(); passes(200); compose.waitForIdle() }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun tap(t: String) { compose.onNodeWithTag(t, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }
    private val key get() = chatKey("agent-0", sid)
    private val model get() = h.graph.runs.shownBy(key).filterIsInstance<ChatModel>().first()
    private fun draft() = h.graph.drafts[key].text
    private fun files(of: String = key) = h.graph.drafts[of].files
    private fun field() = compose.onNodeWithTag("composer").fetchSemanticsNode().config
    private fun box() = field()[SemanticsProperties.EditableText].text
    private fun put(text: String) { compose.runOnUiThread { h.graph.drafts.setText(key, text) }; compose.waitForIdle() }
    private fun inputs() = local.runs.values.map { it.input }

    private fun open(undo: Boolean = false) {
        fun chat(title: String) = with(local) { newSession(title).also { s -> s.addMessage(msg("user", "Why is it full?")); s.addMessage(msg("assistant", "Old build images.")) } }.id
        sid = chat("Web server"); other = chat("Backups")
        h = UiHarness("Local" to local, timing = Timing(undoMs = 1500, answerGapsMs = listOf(100, 200, 400), endedGapsMs = listOf(100)), wrap = { HeldStore(it).also { s -> store = s } })
        h.write { updateSettings { it.copy(attachNoted = setOf("agent-0")) } }
        if (undo) { h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend } }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        enter("Web server"); touch()
    }
    private fun enter(title: String) { until { has(title) }; compose.onNodeWithText(title).performClick(); until { hasTag("composer") && has("Old build images.") }; still() }
    private fun touch() { compose.onNodeWithTag("composer").performClick(); compose.waitForIdle(); assertEquals(true, field()[SemanticsProperties.Focused]) }

    // ---- what other apps hand over ----

    private val png = ByteArrayOutputStream().also { Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    private var n = 0
    private val opened = AtomicInteger()
    private fun uri(at: String = "content://other.app/${n++}/file", stream: () -> InputStream): Uri = Uri.parse(at).also { u -> Shadows.shadowOf(h.context.contentResolver).registerInputStreamSupplier(u) { opened.incrementAndGet(); stream() } }
    private fun uri(bytes: ByteArray) = uri { bytes.inputStream() }
    private val slow = CountDownLatch(1)
    /** One that comes from far away: nothing of it before [slow]. */
    private fun slowly() = uri { object : InputStream() { val s = png.inputStream(); override fun read(): Int { slow.await(); return s.read() }; override fun read(b: ByteArray, off: Int, len: Int): Int { slow.await(); return s.read(b, off, len) } } }
    private fun clip(vararg items: ClipData.Item, type: String = "image/png") = ClipData(ClipDescription("", arrayOf(type)), items[0]).also { c -> items.drop(1).forEach { c.addItem(it) } }
    private fun copied(c: ClipData) = h.context.getSystemService(ClipboardManager::class.java).setPrimaryClip(c)
    private fun copied(u: Uri, type: String = "image/png") = copied(clip(ClipData.Item(u), type = type))
    /** Paste in the box's menu, which a screen reader has too. */
    private fun paste() { compose.onNodeWithTag("composer").performSemanticsAction(SemanticsActions.PasteText); compose.waitForIdle() }
    private fun ctrlV() {
        val down = object : android.view.KeyEvent(0, 0, ACTION_DOWN, KEYCODE_V, 0, META_CTRL_ON or META_CTRL_LEFT_ON) { override fun getUnicodeChar() = 0 }
        compose.onNodeWithTag("composer").performKeyPress(androidx.compose.ui.input.key.KeyEvent(down)); compose.waitForIdle()
    }
    private val about = EditorInfo()
    private fun line(): InputConnection { val v: View = (compose.onNodeWithTag("composer").fetchSemanticsNode().root as ViewRootForTest).view; return compose.runOnUiThread<InputConnection> { v.onCreateInputConnection(about)!! } }
    private fun InputConnection.gives(u: Uri, type: String = "image/png") = commitContent(InputContentInfo(u, ClipDescription("", arrayOf(type))), InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
    /** The keyboard's own picture (a screenshot, a sticker), taken by the app in any case: it says itself why it can't have one. */
    private fun keyboard(u: Uri, type: String = "image/png") { val l = line(); compose.runOnUiThread { assertTrue(l.gives(u, type)) }; compose.waitForIdle() }
    private fun attached(many: Int = 1) { until { files().size == many && h.graph.importer.idle }; compose.waitForIdle() }
    /** Nothing attached or being read, nothing sent, and what the keyboard lent is back. */
    private fun nothing(words: String = "") { still(); assertTrue(files().isEmpty()); assertTrue(h.graph.importer.idle); assertEquals(0, Lent.out); assertEquals(words, draft()); assertFalse(hasTag("attachBar")) }

    // ---- a picture ----

    @Test fun pastedItIsAttachedAndTheWordsStay() {
        open(); put("Look here"); copied(uri(png)); still(); assertEquals("never looked at by itself", 0, opened.get())
        val l = line(); compose.runOnUiThread { l.setSelection(4, 4) }; paste(); attached()
        val a = files().single(); assertEquals("Pasted picture", a.name); assertEquals(Attached.Kind.Picture, a.kind); assertTrue(has("Pasted picture") && has("Goes as a picture"))
        assertEquals("drawn anew, a JPEG", 0xD8.toByte(), h.graph.attached.get(a)!![1])
        assertEquals("Look here", box()); assertEquals("Look here", draft()); assertEquals(TextRange(4), field()[SemanticsProperties.TextSelectionRange]); still(); assertTrue("never sent by itself", inputs().isEmpty())
        ctrlV(); attached(2); assertEquals("Look here", box())
        compose.onNodeWithTag("send").performClick(); until { local.runs.size == 1 }; val r = local.latestRun(); assertEquals("Look here", r.input); assertEquals(2, r.pictures.size); until { files().isEmpty() && draft().isEmpty() }
    }
    @Test fun theKeyboardsOwnIsAttachedAndItsPermissionGivenBack() {
        open(); keyboard(uri(png)); attached(); assertEquals("Pasted picture", files().single().name); assertEquals(1, Lent.asked.get()); assertEquals("once", 1, Lent.given.get()); assertEquals("", draft())
        assertTrue("the keyboard is told it can", about.contentMimeTypes.orEmpty().any { it == "image/*" || it == "*/*" })
        compose.onNodeWithTag("send").performClick(); until { local.runs.size == 1 }; assertEquals(Parts.NO_WORDS, local.latestRun().input); assertEquals(1, local.latestRun().pictures.size)
    }
    @Test fun severalAtOnceAndNeverMoreThanTen() {
        open(); copied(clip(*Array(3) { ClipData.Item(uri(png)) })); paste(); attached(3)
        copied(clip(*Array(7) { ClipData.Item(uri(png)) })); paste(); attached(10); keyboard(uri(png)); until { has("At most 10 pictures") }; assertEquals(10, files().size); assertEquals(0, Lent.out)
    }

    // ---- words, and other things ----

    @Test fun wordsWithAPictureGoInAlone() {
        open(); put("See: "); copied(clip(ClipData.Item("a caption", null, uri(png)), type = "text/plain")); paste(); until { box() != "See: " }; assertEquals("See: a caption", box()); nothing("See: a caption")
        copied(clip(ClipData.Item(uri(png)), ClipData.Item(" and"), ClipData.Item("more"))); paste(); until { box().endsWith("and") }; nothing("See: a caption and"); assertEquals(0, opened.get())
    }
    /** An app that writes no words beside its picture has only given a picture. */
    @Test fun emptyWordsAreNone() { open(); copied(clip(ClipData.Item("", null, uri(png)))); paste(); attached(); assertEquals("", draft()) }
    @Test fun itIsJudgedByWhatItIs() {
        open(); copied(uri(png), "text/plain"); paste(); attached()
        compose.runOnUiThread { model.detach(files().single()) }; compose.waitForIdle()
        for ((b, type) in listOf("%PDF-1.7 and so on, for a while longer".toByteArray() to "image/png", "Only words, though they are said to be a picture".toByteArray() to "image/jpeg", ByteArray(0) to "image/png", ByteArray(500) { 7 } to "video/mp4")) {
            keyboard(uri(b), type); until { has("Only pictures can be pasted. Use + for files.") }; compose.onNodeWithText("OK").performClick(); nothing()
            copied(uri(b), type); paste(); until { has("Only pictures can be pasted. Use + for files.") }; compose.onNodeWithText("OK").performClick(); nothing()
        }
        copied(clip(ClipData.Item(Uri.parse("https://example.org/a.png")), type = "text/uri-list")); paste(); until { has("Only pictures can be pasted. Use + for files.") }; compose.onNodeWithText("OK").performClick(); nothing()
    }
    /** A picture to its owner, though not one that is taken: never told that it is none. */
    @Test fun aBmpOrATiffIsCalledAPicture() {
        open(); val bmp = "BM".toByteArray() + byteArrayOf(70, 0, 0, 0, 0, 0, 0, 0, 54, 0, 0, 0, 40, 0, 0, 0) + ByteArray(60) { 1 }
        for (b in listOf(bmp, bmp.copyOf(20), "II*\u0000".toByteArray() + ByteArray(60) { 8 }, "MM\u0000*".toByteArray() + ByteArray(60) { 8 })) { keyboard(uri(b), "image/bmp"); until { has("pictures can be pasted") || has("kind of picture") }; assertTrue(has("This kind of picture can't be attached. Try JPEG or PNG.")); compose.onNodeWithText("OK").performClick(); nothing() }
        keyboard(uri("BMW and Mini, all of the prices of this year".toByteArray())); until { has("Only pictures can be pasted. Use + for files.") }; compose.onNodeWithText("OK").performClick(); nothing()
    }
    /** Its start says what it is: a long film isn't read to its end first. */
    @Test fun aBigFileIsRefusedAtItsStart() {
        open(); var read = 0L; val film = object : InputStream() { override fun read() = 7; override fun read(b: ByteArray, off: Int, len: Int): Int { b.fill(7, off, off + len); read += len; return len } }
        keyboard(uri { film }, "video/mp4"); until { has("Only pictures can be pasted. Use + for files.") }; nothing(); assertTrue("$read", read < 1_000_000)
    }
    @Test fun ourOwnFilesStayRefused() {
        open(); val own = h.context.packageName
        for (at in listOf("content://$own.camera/camera/x.jpg", "content://0@$own.files/secret", "content://a@0@$own.camera/camera/x.jpg")) { keyboard(uri(at) { png.inputStream() }); until { has("That can't be read.") }; compose.onNodeWithText("OK").performClick(); nothing() }
        copied(uri("file:///data/data/$own/files/x.png") { png.inputStream() }); paste(); still(); assertTrue(files().isEmpty()); assertEquals("none was opened", 0, opened.get())
    }
    @Test fun whatCannotBeReadIsGivenBackToo() { open(); keyboard(uri { throw java.io.IOException("gone") }); until { has("That couldn't be read.") }; compose.onNodeWithText("OK").performClick(); nothing() }

    // ---- not now ----

    @Test fun anAnswerTakesNone() {
        open(); put("go"); tap("send"); until { h.graph.runs.trackers.value.any { it.state.value.runId != null } }; local.latestRun().clarify("q1", "Which port?", emptyList()); until { has("Which port?") }; still(); touch(); still()
        keyboard(uri(png)); until { has("A picture can't go with an answer.") }; nothing(); copied(uri(png)); paste(); nothing(); assertEquals(0, opened.get())
        copied(ClipData.newPlainText("", "8443")); paste(); until { box() == "8443" }; assertEquals("8443", h.graph.drafts[key].answers.single().text); nothing()
    }
    /** The question is there, the box is not drawn anew yet. */
    @Test fun aQuestionThatHasJustComeTakesNone() {
        open(); put("go"); tap("send"); until { h.graph.runs.trackers.value.any { it.state.value.runId != null } }; still(); touch(); val l = line(); val u = uri(png); val r = local.latestRun()
        r.clarify("q1", "Which port?", emptyList()); var asked = false
        until { compose.runOnUiThread { if (!asked && model.answering != null) { asked = true; l.gives(u) }; asked } }
        until { has("Which port?") }; nothing(); assertTrue(h.graph.drafts[key].answers.isEmpty())
    }
    @Test fun aSendThatWaitsForUndoTakesNone() {
        open(undo = true); put("restart nginx"); val l = line(); val send = compose.onNodeWithTag("send").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!; val u = uri(png)
        compose.runOnUiThread { send(); l.gives(u) }; compose.waitForIdle(); assertTrue(has("Wait until your message has gone, or tap Undo.")); assertTrue(files().isEmpty()); assertEquals(0, Lent.out); assertEquals("restart nginx", draft())
        until { inputs().isNotEmpty() }; assertEquals("it went as it was", listOf("restart nginx"), inputs()); assertTrue(local.latestRun().pictures.isEmpty()); until { draft().isEmpty() }; nothing()
    }
    @Test fun aSendBeingPlacedTakesNone() {
        open(); put("restart nginx"); store.gate = kotlinx.coroutines.CompletableDeferred(); tap("send"); until { model.placing }
        copied(uri(png)); paste(); until { has("Wait until your message has gone, or tap Undo.") }; assertTrue(files().isEmpty()); assertTrue(h.graph.importer.idle); store.gate!!.complete(Unit); store.gate = null
        until { inputs().isNotEmpty() }; assertEquals(listOf("restart nginx"), inputs()); assertTrue(local.latestRun().pictures.isEmpty()); until { draft().isEmpty() }; nothing()
    }
    @Test fun lockedNothingIsTaken() {
        open(); val l = line(); val u = uri(png); copied(ClipData.newPlainText("", "words")); compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true; l.gives(u) }; compose.waitForIdle()
        compose.runOnUiThread { h.graph.lock.unlocked() }; until { hasTag("composer") }; nothing(); assertEquals(0, opened.get())
    }

    // ---- while it is being read ----

    @Test fun sendWaitsForIt() {
        open(); put("What is this?"); keyboard(slowly()); until { hasTag("attachStop") }; tap("send"); until { has("Still reading what you attached.") }; still(); assertTrue("not without it", inputs().isEmpty()); assertEquals("What is this?", draft()); assertEquals("still lent", 1, Lent.out)
        slow.countDown(); attached(); assertEquals(0, Lent.out); assertTrue(inputs().isEmpty()); tap("send"); until { local.runs.size == 1 }; assertEquals("What is this?", local.latestRun().input); assertEquals(1, local.latestRun().pictures.size)
    }
    @Test fun itGoesToTheChatItWasPastedIn() {
        open(); keyboard(slowly()); until { hasTag("attachStop") }; compose.runOnUiThread { nav.reset(Screen.List) }; enter("Backups"); assertFalse(hasTag("attachBar")); slow.countDown(); attached()
        assertTrue(files(chatKey("agent-0", other)).isEmpty()); assertFalse(hasTag("attachBar")); assertEquals(0, Lent.out)
    }
    @Test fun aQuestionMeanwhileDoesNotGetIt() {
        open(); put("go"); tap("send"); until { h.graph.runs.trackers.value.any { it.state.value.runId != null } }; still(); touch(); keyboard(slowly()); until { hasTag("attachStop") }
        local.latestRun().clarify("q1", "Which port?", emptyList()); until { hasTag("ownWords") }; still(); tap("ownWords"); until { field()[SemanticsProperties.ContentDescription] == listOf("Your answer") }; still()
        slow.countDown(); attached(); assertEquals("", box()); compose.runOnUiThread { model.ownWords.setAnswer(model.answering!!, "8443") }; still(); tap("send"); until { local.answers.isNotEmpty() }
        assertEquals("8443", local.answers.single().third); assertEquals("with the message, not with the answer", 1, files().size); assertEquals(0, Lent.out); assertEquals(1, local.runs.size)
    }
    @Test fun calledOffItIsGivenBack() { open(); keyboard(slowly()); until { hasTag("attachStop") }; tap("attachStop"); until { h.graph.importer.idle && Lent.out == 0 }; slow.countDown(); nothing() }
    @Test fun twoThatWaitForEachOtherAreBothGivenBack() { open(); keyboard(slowly()); keyboard(uri(png)); until { h.graph.importer.busy(key) == 2 }; assertEquals(2, Lent.out); tap("attachStop"); until { h.graph.importer.idle && Lent.out == 0 }; slow.countDown(); nothing() }

    /** An app that sends a byte now and then, always soon enough: it holds up nothing for ever, and the next one is read. */
    @Test fun aTrickleHoldsNothingUp() {
        open(); h.graph.importer.wholeMs = 1_000; var left = 1_500
        keyboard(uri { object : InputStream() { override fun read() = throw UnsupportedOperationException(); override fun read(b: ByteArray, off: Int, len: Int): Int { if (left-- <= 0) return -1; Thread.sleep(5); b[off] = if (left >= 1_500 - png.size) png[1_499 - left] else 0; return 1 } } })
        until { h.graph.importer.busy(key) == 1 }; copied(uri(png)); paste(); attached()
        assertTrue(has("The other app didn't finish sending it.")); still(); assertEquals("only the second", 1, files().size); assertEquals(1, Lent.asked.get()); assertEquals("given back, once", 1, Lent.given.get())
    }

    /** As with one from +: it stays in the box until the task has finished, and that is said. */
    @Test fun whileATaskRunsItWaits() {
        open(); put("go"); tap("send"); until { hasTag("liveLine") && h.graph.runs.trackers.value.any { it.state.value.runId != null } }; still(); touch(); keyboard(uri(png)); attached(); until { has("Attachments can be sent when this task finishes.") }
        assertEquals(1, local.runs.size); local.latestRun().finish(output = "Done."); until(15_000) { has("Done.") && !has("can be sent when this task finishes") }; assertEquals(1, files().size)
    }
}
