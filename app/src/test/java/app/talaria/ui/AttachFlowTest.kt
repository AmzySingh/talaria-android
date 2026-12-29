package app.talaria.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.talaria.Share
import app.talaria.SharedText
import app.talaria.attach.Attached
import app.talaria.attach.Limits
import app.talaria.attach.Parts
import app.talaria.attach.RawFile
import app.talaria.data.ActiveRun
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream

/** 1.6: attachments, from the phone to the agent and back on screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class AttachFlowTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val other = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50), confirmGapsMs = listOf(50, 50))
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    @After fun tearDown() { local.close(); other.close() }

    private class Full(val inner: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>, val full: java.util.concurrent.atomic.AtomicBoolean) : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> { override val data = inner.data; override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = if (full.get()) throw java.io.IOException("No space left on device") else inner.updateData(transform) }
    private val full = java.util.concurrent.atomic.AtomicBoolean()
    private fun texts() = compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }
    override fun until(ms: Long, cond: () -> Boolean) = try { compose.waitUntil(ms) { ShadowLooper.idleMainLooper(); cond() } } catch (e: Throwable) { System.err.println("SCREEN " + texts()); throw e }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasLabel(l: String) = compose.onAllNodes(hasContentDescription(l)).fetchSemanticsNodes().isNotEmpty()
    private fun count(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun tapTag(t: String) { compose.onNodeWithTag(t).performClick(); idle() }

    private fun jpg(w: Int = 60, h: Int = 40): ByteArray = ByteArrayOutputStream().also { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    private var n = 0
    private fun uri(bytes: ByteArray, name: String = "file"): Uri = Uri.parse("content://other.app/${n++}/$name").also { u -> Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(u) { bytes.inputStream() } }
    private fun chat(title: String = "Web server", vararg turns: Pair<String, String> = arrayOf("Hi" to "Hello")) = with(local) { newSession(title).also { s -> turns.forEach { (q, a) -> s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) } } }
    private fun harness(vararg agents: Pair<String, FakeHermes> = arrayOf("Homelab" to local)) { h = UiHarness(*agents, timing = timing, wrap = { Full(it, full) }); h.write { updateSettings { it.copy(attachNoted = agents.indices.mapTo(HashSet()) { i -> "agent-$i" }) } } }
    private fun show(fontScale: Float = 1f) { compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } } }; until { hasTag("newChat") }; idle() }
    private fun open(s: FakeHermes.Session) { until { hasTag("row-${s.id}") }; idle(); tapTag("row-${s.id}"); until { hasTag("composer") }; idle() }
    private fun key(s: FakeHermes.Session) = chatKey("agent-0", s.id)
    private fun files(s: FakeHermes.Session) = h.graph.drafts[key(s)].files
    private fun add(k: String, vararg u: Uri) = compose.runOnUiThread { h.graph.importer.add(k, u.toList()) }
    private fun start(vararg u: Uri): FakeHermes.Session { harness(); val s = chat(); show(); open(s); add(key(s), *u); until { files(s).size == u.size && h.graph.importer.idle }; idle(); return s }
    /** The agent's record of the chat is in. Before that a send first asks for the chat's model, so without the agent nothing has left the phone ("Not sent"). */
    private fun recordIn() { until { !has("This chat's model") }; idle() }
    private fun send(text: String = "") { if (text.isNotEmpty()) compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick() }
    private fun onDisk() = java.io.File(UiHarness::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(h) as java.io.File, "attached").list().orEmpty().size

    // ---- sending ----
    @Test fun aPictureAndAFileGoOnceAndAreGoneFromThePhone() {
        val s = start(uri(jpg()), uri("a,b\n@file:/etc/passwd".toByteArray(), "x.csv")); assertEquals(2, count("attached")); assertEquals(2, onDisk()); assertTrue(hasTag("attachNote"))
        send("Look at this"); until { local.runs.size == 1 && onDisk() == 0 }; val r = local.latestRun()
        assertTrue("a list, so nothing in it is carried out", r.asList); assertEquals(1, r.pictures.size); assertEquals(0xD8.toByte(), r.pictures[0][1]); assertTrue(r.input.startsWith("Look at this\n\n===== attached file ")); assertTrue("@file:/etc/passwd" in r.input)
        assertTrue(files(s).isEmpty()); assertFalse(hasTag("attachBar")); assertEquals(1, local.requests.count { it.method == "POST" && it.path == "/v1/runs" })
        until { has("Look at this\n[file]") && hasTag("picture") }; assertFalse("the contents don't fill the screen", has("a,b")); r.finish(output = "Seen nothing."); until(15_000) { has("Seen nothing.") && h.graph.runs.trackers.value.isEmpty() }; idle()
        assertTrue(texts(), hasTag("picture") && has("Look at this\n[file]")); assertFalse(has("[1 picture")); assertFalse(has("/srv/hermes")); assertFalse(has("a,b")); assertEquals("the message isn't shown twice", 1, compose.onAllNodes(hasText("Look at this", substring = true)).fetchSemanticsNodes().size)
    }
    @Test fun onlyAnAttachmentIsEnough() { start(uri(jpg())); assertTrue(hasTag("send")); send(); until { local.runs.size == 1 }; assertEquals(Parts.NO_WORDS, local.latestRun().input) }
    @Test fun withoutAttachmentsNothingChanged() { harness(); val s = chat(); show(); open(s); send("plain @file:x"); until { local.runs.size == 1 }; assertFalse(local.latestRun().asList); assertEquals("plain @file:x", local.latestRun().input) }
    @Test fun aNewChatsFirstMessageCanCarryOne() {
        harness(); show(); tapTag("newChat"); until { hasTag("composer") }; add(Drafts.newChat("agent-0"), uri(jpg())); until { hasTag("attached") && h.graph.importer.idle }; idle(); send("New"); until { local.runs.size == 1 }; assertEquals(1, local.latestRun().pictures.size)
    }
    @Test fun aLostReplyNeverSendsItTwice() {
        start(uri(jpg()), uri("text".toByteArray())); local.dropRunPostAfterAdmit.set(1); send("Once"); until { local.requests.count { it.path == "/v1/runs" && it.method == "POST" } == 2 }; until { onDisk() == 0 }; assertEquals(1, local.runs.size)
    }
    @Test fun aKillWhileSendingSendsTheSameMessageToTheLetter() {
        val s = start(uri(jpg()), uri("text".toByteArray())); local.dropRunPostAfterAdmit.set(1); local.onRunStarted = { local.reachable = false }; send("Once"); until { local.runs.size == 1 }
        val t = h.graph.runs.trackers.value.single(); compose.runOnUiThread { h.graph.runs.release(t) }; assertEquals(2, onDisk()); assertTrue(runBlocking { h.graph.store.activeRuns() }.single().files.size == 2); local.onRunStarted = {}; local.reachable = true
        val again = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { again.graph.runs.trackers.value.any { it.state.value.runId != null } }; assertEquals("same key and same content: one task", 1, local.runs.size); until { onDisk() == 0 }
    }
    @Test fun aFailedSendKeepsThemAndTryingAgainSendsThem() {
        start(uri(jpg())); recordIn(); local.reachable = false; local.dropAllConnections(); send("Later"); until(15_000) { hasTag("takeBack") }; assertEquals(1, onDisk()); assertTrue(hasTag("picture")); local.reachable = true
        assertTrue(has("May have arrived")); compose.onNodeWithTag("fix").performScrollTo().performClick(); until { local.runs.size == 1 }; assertEquals(1, local.latestRun().pictures.size); until { onDisk() == 0 }
    }
    @Test fun takenBackTheyAreInTheBoxAgain() {
        val s = start(uri(jpg()), uri("text".toByteArray())); val before = files(s); local.reachable = false; local.dropAllConnections(); send("Later"); until(15_000) { hasTag("takeBack") }; compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { hasTag("attachBar") }
        assertEquals(before, files(s)); assertEquals("Later", h.graph.drafts[key(s)].text); assertEquals(2, onDisk()); until { runBlocking { h.graph.store.activeRuns() }.isEmpty() && runBlocking { h.graph.store.drafts() }[key(s)]?.files == before }; assertEquals(2, onDisk())
    }
    @Test fun takenBackWithoutWordsTheBoxStaysEmpty() { val s = start(uri(jpg())); local.reachable = false; local.dropAllConnections(); send(); until(15_000) { hasTag("takeBack") }; compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { hasTag("attachBar") }; assertEquals("", h.graph.drafts[key(s)].text) }
    @Test fun oneThatIsGoneIsNeverLeftOutInSilence() {
        val s = start(uri(jpg())); h.graph.attached.drop(files(s)); send("Look"); until { has("no longer on the phone") }; assertTrue(local.runs.isEmpty()); assertEquals("Look", h.graph.drafts[key(s)].text); assertTrue(files(s).isEmpty())
    }
    @Test fun goneBeforeARetryItIsNotSentWithoutIt() {
        val s = start(uri(jpg())); recordIn(); val f = files(s); local.reachable = false; local.dropAllConnections(); send("Look"); until(15_000) { hasTag("takeBack") }; h.graph.attached.drop(f); local.reachable = true; assertTrue(has("May have arrived")); compose.onNodeWithTag("fix").performScrollTo().performClick(); Thread.sleep(400); idle(); until { hasTag("takeBack") }; assertTrue(local.runs.isEmpty())
    }
    @Test fun aRunningTaskDoesNotGetThem() {
        val s = start(); send("go"); until { hasTag("liveLine") && h.graph.runs.trackers.value.any { it.state.value.runId != null } }; add(key(s), uri(jpg())); until { hasTag("attached") }; idle(); idle() /* Send waits 0.8 s when what it does changes (1.12.5) */; send("and this"); until { has("when the task has finished") }
        assertEquals(1, files(s).size); assertEquals("and this", h.graph.drafts[key(s)].text); assertEquals(1, local.runs.size); assertNull(h.graph.runs.trackers.value.single().state.value.queued)
    }

    /** SEND-14: that they have to wait is said before Send is tapped, and only while there is a task. */
    @Test fun whileATaskRunsTheBarSaysTheyHaveToWait() {
        val s = start(uri("x".toByteArray())); assertFalse(has("can be sent when this task finishes")); compose.runOnUiThread { h.graph.importer.remove(key(s), files(s).single()) }; send("go"); until { hasTag("liveLine") && local.runs.size == 1 }
        add(key(s), uri("x".toByteArray())); until { has("Attachments can be sent when this task finishes.") }; local.latestRun().finish(output = "Done."); until(15_000) { has("Done.") && !has("can be sent when this task finishes") }; assertEquals(1, files(s).size)
    }

    // ---- reading ----
    @Test fun whatCannotBeSentIsSaidInPlainWords() {
        harness(); val s = chat(); show(); open(s)
        for ((b, w) in listOf("PK\u0003\u0004x".toByteArray() to "is damaged, or only a part of it is there", ByteArray(0) to "is empty", jpg().copyOf(30) to "isn't a picture", "a".repeat(Limits.TEXT_BYTES + 1).toByteArray() to "too long", "%PDF-nonsense".toByteArray() to "no pages")) { add(key(s), uri(b)); until { has(w) }; assertTrue(files(s).isEmpty()); compose.onNodeWithText("OK").performClick(); idle() }
        assertEquals(0, onDisk()); add(key(s), Uri.parse("content://${ctx.packageName}.files/secret")); until { has("That can't be read.") }
    }
    /** SEND-18: a text file in a format we can't read, and an empty one, aren't told that text files can be sent. */
    @Test fun aTextWeCannotReadAndAnEmptyFileSayWhy() {
        harness(); val s = chat(); show(); open(s)
        for ((b, w) in listOf("Item,Price\r\nTea,\u00A33.20\r\n".toByteArray(Charsets.ISO_8859_1) to "Save it as UTF-8", ByteArray(0) to "is empty", " \n".toByteArray() to "is empty")) { add(key(s), uri(b, "prices.csv")); until { has(w) }; assertFalse(has("text files can")); assertTrue(files(s).isEmpty()); compose.onNodeWithText("OK").performClick(); idle() }
    }
    /** SEND-10: refused for its length before it is decoded (its last byte isn't UTF-8, and nobody got that far); running out of memory is said, no crash. */
    @Test fun aHugeTextAndAFullMemoryAreSaid() {
        harness(); val s = chat(); show(); open(s)
        add(key(s), uri(ByteArray(3_000_000) { 'a'.code.toByte() } + 0xA3.toByte())); until { has("too long: text files can be 200 kB") }; compose.onNodeWithText("OK").performClick(); idle()
        add(key(s), uri(ByteArray(3_000_000))); until { has("can't be sent yet") }; compose.onNodeWithText("OK").performClick(); idle()
        compose.runOnUiThread { h.graph.importer.addKept(key(s)) { throw OutOfMemoryError("test") } }; until { has("too big for this phone") }
        assertTrue(files(s).isEmpty()); assertTrue(h.graph.importer.idle)
    }
    @Test fun elevenPicturesAreTooMany() { val s = start(*Array(10) { uri(jpg()) }); add(key(s), uri(jpg())); until { has("At most 10 pictures") }; assertEquals(10, files(s).size); assertEquals(10, onDisk()) }
    private fun ask(a: app.talaria.attach.Importer.Ask) = app.talaria.attach.Importer::class.java.getDeclaredMethod("setAsk", app.talaria.attach.Importer.Ask::class.java).apply { isAccessible = true }.invoke(h.graph.importer, a)
    // In Robolectric a text field in a window of its own never lets Compose come to rest: the clock stands still meanwhile.
    private fun asked(): android.app.Dialog {
        harness(); show(); compose.mainClock.autoAdvance = false; compose.runOnUiThread { ask(app.talaria.attach.Importer.Ask("long.pdf", 12)) }
        for (i in 1..100) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper(); org.robolectric.shadows.ShadowDialog.getLatestDialog()?.let { if (it.isShowing) return it } }
        error("nothing asked")
    }
    private fun gone() { for (i in 1..100) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper(); if (org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing != true) break }; compose.mainClock.autoAdvance = true; compose.waitForIdle(); assertEquals(null, h.graph.importer.ask) }
    private fun node(d: android.app.Dialog, which: (androidx.compose.ui.semantics.SemanticsNode) -> Boolean): androidx.compose.ui.semantics.SemanticsNode {
        fun views(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
        val owner = views(d.window!!.decorView).firstNotNullOf { it as? androidx.compose.ui.platform.ViewRootForTest }
        return owner.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).first(which)
    }
    private fun tap(d: android.app.Dialog, label: String) {
        val n = node(d) { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { it.text == label } == true }
        compose.runOnUiThread { n.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!() }
    }
    @Test fun aPdfWithManyPagesAsksWhich() { val d = asked(); tap(d, "Cancel"); gone() }
    @Test fun theFirstFiveArePutForward() { val d = asked(); val a = h.graph.importer.ask!!; tap(d, "Attach"); gone(); assertEquals(0..4, runBlocking { a.answer.await() }) }
    /** Back, as early as it can come: that is an answer (it had been a sheet that could be hidden without one, and nothing could be sent any more). */
    @Test fun backIsAnAnswerToWhichPages() { val d = asked(); compose.runOnUiThread { @Suppress("DEPRECATION") d.onBackPressed() }; gone() }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun whichPagesFitsASmallScreenWithHugeText() {
        harness(); compose.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(2f, 2f)) { TalariaTheme { TalariaRoot(h.graph) } } }
        val a = app.talaria.attach.Importer.Ask("long.pdf", 12); compose.runOnUiThread { ask(a) }; until { hasTag("pdfAttach") }; compose.onNodeWithTag("pdfOther").performScrollTo().performClick(); compose.onNodeWithTag("pdfTo").performScrollTo(); compose.onNodeWithTag("pdfAttach").assertIsDisplayed().performClick(); until { h.graph.importer.ask == null }
    }
    /** #216: a window only as tall as the box is moved by Android for the keyboard, and told only the part of the keyboard over it: the two could settle with Attach under it. */
    @Test fun whichPagesHasAWindowOfTheWholeScreenThatStaysThatSize() {
        val a = asked().window!!.attributes; val whole = android.view.ViewGroup.LayoutParams.MATCH_PARENT
        assertEquals(whole to whole, a.width to a.height); assertEquals(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, a.softInputMode and android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
    }
    /** With the keyboard over more than half of a small screen, text at its largest: the box ends above it, and Attach can be scrolled above it too. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi", fontScale = 2f) fun attachCanBeBroughtAboveTheKeyboard() {
        val d = asked(); val root = d.window!!.decorView; val free = 1280 - 740
        compose.runOnUiThread { root.dispatchApplyWindowInsets(android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, 740)).setVisible(android.view.WindowInsets.Type.ime(), true).build()) }
        repeat(20) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper() }
        val box = node(d) { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag) == "pdfPages" }
        assertTrue("${box.boundsInWindow}", box.boundsInWindow.bottom <= free && box.boundsInWindow.height > 300)
        compose.runOnUiThread { box.config[androidx.compose.ui.semantics.SemanticsActions.ScrollBy].action!!(0f, 5000f) }
        repeat(60) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper() }
        val attach = node(d) { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { it.text == "Attach" } == true }.boundsInWindow
        assertTrue("$attach", attach.height >= 88 && attach.bottom <= free)
    }
    @Test fun onlyPagesThatExistAndNotTooManyCanBeChosen() { harness(); show(); for (bad in listOf(0..3, 1..6, 12..13, 5..4)) { ask(app.talaria.attach.Importer.Ask("long.pdf", 12)); assertTrue("$bad", runCatching { h.graph.importer.answer(bad) }.isFailure) } }

    // ---- 1.12.4 (#214): documents, and PDFs as words ----
    /** The other app says what its files are called: the last part of their address. */
    class Names : android.content.ContentProvider() {
        override fun onCreate() = true; override fun getType(uri: Uri) = null; override fun insert(uri: Uri, values: android.content.ContentValues?) = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0; override fun update(uri: Uri, v: android.content.ContentValues?, s: String?, a: Array<out String>?) = 0
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = android.database.MatrixCursor(arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }
    }
    private fun named() { org.robolectric.Robolectric.buildContentProvider(Names::class.java).create("other.app") }
    private fun doc(name: String) = uri(javaClass.getResourceAsStream("/docs/$name")!!.readBytes(), name)
    /** A phone that reads these [pages] in any PDF, on some of which a form is [filled] in, and draws each as a small picture. */
    private fun pdfs(vararg pages: String, filled: Set<Int> = emptySet()) {
        h.graph.importer.pdfWords = object : app.talaria.attach.PdfWords { override fun open(fd: android.os.ParcelFileDescriptor) = object : app.talaria.attach.PdfWords.Open { override val pages = pages.size; override fun words(page: Int) = pages[page]; override fun filled(page: Int) = page in filled; override fun close() {} } }
        h.graph.importer.pdfPages = { pages.size }; h.graph.importer.pdfPictures = { f, r, _ -> r.map { app.talaria.attach.Reader.picture(RawFile(f.name, jpg())) } }
    }
    private val said = "Enough words on this page to be sure of it."
    private fun pdf(more: String = "") = uri("%PDF-1.4$more".toByteArray(), "guide.pdf")
    /** What Android 15 draws of a PDF's forms and notes; with a later update of its PDF part, stamps too. */
    private val android15 = setOf("Widget", "FreeText", "Highlight")
    private val someOnTop = "Some of what was drawn or stamped on its pages is left out."
    private val onTop = "Anything filled in, typed or drawn on top of its pages is left out."
    private fun opened(): FakeHermes.Session { named(); harness(); val s = chat(); show(); open(s); return s }
    /** The question is a window with a field: the clock stands still while it is open (see [asked]). */
    private fun question(s: FakeHermes.Session, u: Uri): app.talaria.attach.Importer.Ask { compose.mainClock.autoAdvance = false; add(key(s), u); return nextQuestion(null) }
    private fun nextQuestion(old: app.talaria.attach.Importer.Ask?): app.talaria.attach.Importer.Ask { for (i in 1..400) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper(); h.graph.importer.ask?.let { if (it !== old) return it }; Thread.sleep(10) }; error("nothing asked") }
    private fun answered(range: IntRange?, words: Boolean) { compose.runOnUiThread { h.graph.importer.answer(range, words) }; for (i in 1..400) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper(); if (h.graph.importer.idle || h.graph.importer.ask != null) break; Thread.sleep(10) } }

    @Test fun aDocumentGoesAsItsWordsAndSaysWhatStaysBehind() {
        named(); val s = start(doc("report.docx")); val a = files(s).single(); assertEquals(Attached.Kind.Text, a.kind); assertTrue(has("Words only, ")); assertTrue(has("Only the words of a document go, not its pictures and charts.")); assertTrue(texts(), has("report.docx: Text deleted with “track changes” is left out. Hidden text is left out. Comments are left out."))
        assertFalse(hasTag("asPictures")); send("Sum up"); until { local.runs.size == 1 && onDisk() == 0 }; val r = local.latestRun(); assertEquals(0, r.pictures.size); assertTrue(r.asList); assertTrue(r.input, "(Only the words of this file. Its pictures and charts are not here. Text deleted" in r.input && "  4.1 Within 30 days" in r.input); assertFalse("SECRET" in r.input)
        until { has("[report.docx]") }; assertFalse(has("Within 30 days"))
    }
    @Test fun aPdfWithWordsGoesAsWordsWithItsPagesMarked() {
        val s = opened(); pdfs(said, "", "$said Two.", "7"); add(key(s), pdf()); until { files(s).size == 1 && h.graph.importer.idle }; idle(); assertTrue(texts(), has("guide.pdf: Pages 2 and 4 have few or no words."))
        send(); until { local.runs.size == 1 }; val t = local.latestRun().input; assertTrue(t, "--- Page 1 ---\n$said\n\n--- Page 2 ---\n(no words on this page)\n\n--- Page 3 ---\n$said Two.\n\n--- Page 4 ---\n7\n" in t); assertEquals(0, local.latestRun().pictures.size)
    }
    @Test fun itsPagesCanStillGoAsPictures() {
        val s = opened(); pdfs(said, said); add(key(s), pdf(), uri("x".toByteArray(), "n.txt")); until { files(s).size == 2 && h.graph.importer.idle }; idle(); compose.onNodeWithTag("asPictures").performScrollTo().performClick(); until { files(s).size == 3 && h.graph.importer.idle }; idle()
        assertEquals("in its place", listOf("guide.pdf, page 1", "guide.pdf, page 2", "n.txt"), files(s).map { it.name }); assertFalse(hasTag("asPictures") || hasTag("attachWords")); until { onDisk() == 3 }; send(); until { local.runs.size == 1 }; assertEquals(2, local.latestRun().pictures.size); assertFalse(said in local.latestRun().input)
    }
    // ---- 0.0.10: the pages chosen are kept (#20), one chip for a PDF, and choices instead of numbers ----
    /** Room for text left for one page only of three. */
    private fun tight(s: FakeHermes.Session) { add(key(s), uri(ByteArray(Limits.TEXT_BYTES - 400) { 'x'.code.toByte() }, "n.txt")); until { files(s).size == 1 && h.graph.importer.idle }; idle() }
    private fun drawnPages(): MutableList<IntRange> { val drawn = java.util.concurrent.CopyOnWriteArrayList<IntRange>(); val draw = h.graph.importer.pdfPictures; h.graph.importer.pdfPictures = { f, r, beat -> drawn += r; draw(f, r, beat) }; return drawn }
    @Test fun onlyTheChosenPageGoesAsAPicture() {
        val s = opened(); pdfs(*Array(3) { "$said ".repeat(3) }); val drawn = drawnPages(); tight(s); question(s, pdf()); answered(2..2, true); compose.mainClock.autoAdvance = true; idle(); assertEquals("guide.pdf, page 2", files(s).last().name)
        compose.onNodeWithTag("asPictures").performScrollTo().performClick(); until { files(s).none { it.words } && h.graph.importer.idle }
        assertEquals("page 2 and no other", listOf("n.txt", "guide.pdf, page 2"), files(s).map { it.name }); assertEquals(listOf(1..1), drawn)
    }
    /** The file has other pages by now: page 2 may be another one. */
    @Test fun aChosenPageOfAFileThatHasChangedIsNotTaken() {
        val s = opened(); pdfs(*Array(3) { "$said ".repeat(3) }); val drawn = drawnPages(); tight(s); question(s, pdf()); answered(2..2, true); compose.mainClock.autoAdvance = true; idle(); val before = files(s); h.graph.importer.pdfPages = { 2 }
        compose.onNodeWithTag("asPictures").performScrollTo().performClick(); until { has("isn't the same file any more") }; assertEquals(before, files(s)); assertTrue(drawn.isEmpty())
    }
    /** Seven pages chosen as words: which of those goes as pictures is asked, never cut in silence. */
    @Test fun moreThanFiveChosenAskAmongThem() {
        val s = opened(); pdfs(said, said, *Array(18) { "" }); val a = question(s, pdf()); answered(8..14, true); compose.mainClock.autoAdvance = true; idle(); assertEquals("guide.pdf, pages 8 to 14", files(s).single().name)
        compose.mainClock.autoAdvance = false; compose.runOnUiThread { h.graph.importer.asPictures(key(s), files(s).single()) }; val again = nextQuestion(a); assertEquals(8..12, again.from..again.to); assertEquals(20, again.pages); assertEquals("nothing has gone yet", 1, files(s).size)
        answered(10..14, false); assertEquals((10..14).map { "guide.pdf, page $it" }, files(s).map { it.name })
    }
    private fun scan(n: Int = 3, name: String = "scan.pdf"): Uri { pdfs(*Array(n) { "" }); return uri("%PDF-1.4".toByteArray(), name) }
    /** What each says, whether a tap on it does something (its words are then its own) or not. */
    private fun chips(): List<List<String>> {
        fun words(n: androidx.compose.ui.semantics.SemanticsNode): List<String> = n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text).orEmpty().map { it.text } + n.children.flatMap(::words)
        return compose.onAllNodes(hasTestTag("attached"), useUnmergedTree = true).fetchSemanticsNodes().map(::words)
    }
    @Test fun aPdfIsOneChipAndGoesAsItDid() {
        val s = opened(); add(key(s), uri(jpg(), "cat.jpg"), scan(), uri("x".toByteArray(), "n.txt")); until { files(s).size == 5 && h.graph.importer.idle }; idle()
        assertEquals(listOf(listOf("cat.jpg", "Goes as a picture"), listOf("scan.pdf", "3 pages"), listOf("n.txt", "Text, 1 bytes")), chips())
        val before = files(s); val bytes = before.map { h.graph.attached.get(it)!!.toList() }; local.reachable = false; local.dropAllConnections(); send("Later"); until(15_000) { hasTag("takeBack") }; compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { hasTag("attachBar") }; idle()
        assertEquals("put back, it is one chip again", before, files(s)); assertEquals("3 pages", chips()[1][1])
        local.reachable = true; send(); until { local.runs.size == 1 }; assertEquals("each page, in its order", bytes.filterIndexed { i, _ -> before[i].kind == Attached.Kind.Picture }, local.latestRun().pictures.map { it.toList() })
    }
    @Test fun itsCrossTakesTheWholeFileOff() {
        val s = opened(); add(key(s), scan(), uri("x".toByteArray(), "n.txt")); until { files(s).size == 4 && h.graph.importer.idle }; idle(); compose.onNodeWithContentDescription("Remove scan.pdf").performClick(); until { files(s).map { it.name } == listOf("n.txt") && onDisk() == 1 }
    }
    @Test fun twoFilesOfOneNameAreTwoChips() { val s = opened(); add(key(s), scan(), scan(2)); until { files(s).size == 4 && h.graph.importer.idle }; idle(); assertEquals(2, chips().size); compose.onAllNodes(hasContentDescription("Remove scan.pdf"))[0].performClick(); until { files(s).size == 2 }; idle(); assertEquals(1, chips().size) }
    /** Tapped, it shows its pages; each can be taken off, and what is left is said. The last one gone, the list and the chip go. */
    @Test fun itsPagesCanBeSeenAndTakenOffOneByOne() {
        val s = opened(); add(key(s), scan(), uri("x".toByteArray(), "n.txt")); until { files(s).size == 4 && h.graph.importer.idle }; idle(); compose.onAllNodes(hasTestTag("attached"))[0].performClick(); until { hasTag("pdfSheet") }; idle()
        assertTrue(texts(), has("All 3 pages go with your message.") && has("Page 1") && has("Page 3"))
        compose.onNodeWithContentDescription("Remove page 2").performScrollTo().performClick(); until { files(s).size == 3 }; idle(); assertTrue(texts(), has("These 2 of its 3 pages go with your message.") && has("Pages 1, 3 of 3")); assertFalse(hasTag("pdfPage-2")); assertEquals(listOf("scan.pdf, page 1", "scan.pdf, page 3", "n.txt"), files(s).map { it.name })
        compose.onNodeWithContentDescription("Remove page 1").performScrollTo().performClick(); until { files(s).size == 2 }; idle(); assertTrue(texts(), has("Page 3 of 3"))
        compose.onNodeWithContentDescription("Remove page 3").performScrollTo().performClick(); until { files(s).size == 1 && !hasTag("pdfSheet") }; idle(); assertEquals(listOf(listOf("n.txt", "Text, 1 bytes")), chips())
    }
    /** What 0.0.9 kept of a PDF's pages doesn't say what they are: each stays by itself, as it was. */
    @Test fun pagesKeptByAnOlderAppKeepTheirChips() {
        val s = opened(); add(key(s), scan(2)); until { files(s).size == 2 && h.graph.importer.idle }; val id = files(s).map { it.id }
        val old = id.mapIndexed { i, it -> app.talaria.api.HermesJson.decodeFromString<Attached>("""{"id":"$it","name":"scan.pdf, page ${i + 1}","kind":"Picture","bytes":${files(s)[i].bytes},"left":"Comments are left out.","hash":"${"0".repeat(64)}","w":60,"h":40}""") }
        compose.runOnUiThread { h.graph.drafts.update(key(s)) { it.copy(files = old) } }; idle(); assertEquals(listOf(listOf("scan.pdf, page 1", "Goes as a picture"), listOf("scan.pdf, page 2", "Goes as a picture")), chips()); assertEquals("said once", 1, texts().split("Comments are left out.").size - 1)
        compose.onNodeWithContentDescription("Remove scan.pdf, page 1").performClick(); until { files(s) == listOf(old[1]) }; send(); until { local.runs.size == 1 }; assertEquals(1, local.latestRun().pictures.size)
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun itsPagesFitASmallScreenWithHugeText() {
        named(); harness(); val s = chat(); show(2f); open(s); add(key(s), scan(5)); until { files(s).size == 5 && h.graph.importer.idle }; idle(); compose.onNodeWithTag("attached").performClick(); until { hasTag("pdfSheet") }; idle()
        for (p in 1..5) { val x = compose.onNodeWithContentDescription("Remove page $p").performScrollTo().assertIsDisplayed().fetchSemanticsNode(); assertTrue("$p ${x.boundsInRoot}", x.boundsInRoot.right <= 640 && x.boundsInRoot.width >= 96 && x.boundsInRoot.height >= 96); compose.onNodeWithText("Page $p").assertIsDisplayed() }
        // The chip says which pages in full, on as many lines as that needs.
        compose.onNodeWithContentDescription("Remove page 3").performScrollTo().performClick(); until { files(s).size == 4 }; idle()
        val said = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNode(hasText("Pages 1, 2, 4, 5 of 5"), useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(said); assertFalse(said.single().hasVisualOverflow)
    }
    /** One tap and Attach. */
    @Test fun aChoiceIsOneTap() { val d = asked(); val a = h.graph.importer.ask!!; tap(d, "8 to 12"); frames(); tap(d, "Attach"); gone(); assertEquals(7..11, runBlocking { a.answer.await() }) }
    private fun frames() = repeat(20) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper() }
    private fun says(d: android.app.Dialog, words: String) = runCatching { node(d) { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { it.text == words } == true } }.isSuccess
    private fun isChosen(d: android.app.Dialog, words: String) = node(d) { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.any { it.text == words } == true }.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Selected) == true
    private fun opens(a: app.talaria.attach.Importer.Ask): android.app.Dialog {
        harness(); show(); compose.mainClock.autoAdvance = false; compose.runOnUiThread { ask(a) }
        for (i in 1..100) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper(); org.robolectric.shadows.ShadowDialog.getLatestDialog()?.let { if (it.isShowing) { frames(); return it } } }
        error("nothing asked")
    }
    /** The other pages: the two numbers, with what was chosen in them. */
    @Test fun otherPagesAreTyped() {
        val d = opens(app.talaria.attach.Importer.Ask("long.pdf", 12)); assertTrue(isChosen(d, "1 to 5")); assertFalse("no numbers to type first", says(d, "FROM")); tap(d, "6 to 10"); frames(); tap(d, "Other pages…"); frames()
        assertTrue(isChosen(d, "Other pages…") && says(d, "FROM") && says(d, "TO")); val a = h.graph.importer.ask!!; tap(d, "Attach"); gone(); assertEquals(5..9, runBlocking { a.answer.await() })
    }
    /** Asked again: what was asked for is shown, as the choice it is or as the numbers, and why it couldn't be. Switched to pictures, pictures' own choices. */
    @Test fun askedAgainItShowsWhatWasAsked() {
        val why = "Pages 42 to 62 have too much text for one message."
        val d = opens(app.talaria.attach.Importer.Ask("h.pdf", 62, words = true, fits = 41, from = 42, to = 62, wrong = why)); assertTrue(isChosen(d, "42 to 62") && says(d, "1 to 41") && says(d, why)); assertFalse(says(d, "FROM"))
        tap(d, "As pictures"); frames(); assertTrue(isChosen(d, "1 to 5") && says(d, "58 to 62")); assertFalse(says(d, "42 to 62")); tap(d, "As words"); frames(); assertTrue(isChosen(d, "1 to 41")); tap(d, "Cancel"); gone()
    }
    @Test fun askedAgainForOtherPagesTheirNumbersShow() {
        val d = opens(app.talaria.attach.Importer.Ask("h.pdf", 62, words = true, fits = 41, from = 3, to = 60, wrong = "Pages 3 to 60 have too much text for one message.")); val a = h.graph.importer.ask!!; assertTrue(isChosen(d, "Other pages…") && says(d, "FROM"))
        tap(d, "Attach"); gone(); assertEquals(2..59, runBlocking { a.answer.await() })
    }
    /** Its pictures were asked for, and it was taken out before they were drawn: nothing arrives, on the phone neither. */
    @Test fun takenOutWhileItsPagesAreDrawnNothingArrives() {
        val s = opened(); pdfs(said, said); val drawing = java.util.concurrent.CountDownLatch(1); val go = java.util.concurrent.CountDownLatch(1); val draw = h.graph.importer.pdfPictures; h.graph.importer.pdfPictures = { f, r, beat -> drawing.countDown(); go.await(); draw(f, r, beat) }
        add(key(s), pdf(), uri("x".toByteArray(), "n.txt")); until { files(s).size == 2 && h.graph.importer.idle }; idle(); compose.onNodeWithTag("asPictures").performScrollTo().performClick(); until { drawing.count == 0L }
        compose.runOnUiThread { h.graph.importer.remove(key(s), files(s).first()) }; until { files(s).size == 1 }; go.countDown(); until { h.graph.importer.idle }; idle()
        assertEquals(listOf("n.txt"), files(s).map { it.name }); until { onDisk() == 1 }; assertFalse(has("couldn't"))
    }
    @Test fun ifItCannotBeReadAgainTheWordsStay() {
        val s = opened(); pdfs(said); var there = true; val u = Uri.parse("content://other.app/once"); Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(u) { if (there) "%PDF-1".byteInputStream() else throw java.io.FileNotFoundException() }; add(key(s), u); until { files(s).size == 1 && h.graph.importer.idle }; idle()
        val before = files(s); there = false; compose.onNodeWithTag("asPictures").performScrollTo().performClick(); until { has("That couldn't be read.") }; assertEquals(before, files(s)); assertEquals(1, onDisk())
    }
    @Test fun aScanGoesAsPicturesAsBefore() {
        val s = opened(); pdfs("", "3", ""); add(key(s), pdf()); until { files(s).size == 3 }; assertTrue(files(s).all { it.kind == Attached.Kind.Picture && !it.words && it.left == null }); assertFalse(hasTag("attachWords"))
    }
    @Test fun aPhoneThatCannotReadPdfsSendsPicturesAsBefore() { val s = opened(); pdfs(said, said); h.graph.importer.pdfWords = null; add(key(s), pdf()); until { files(s).size == 2 }; assertTrue(files(s).all { it.kind == Attached.Kind.Picture }) }
    @Test fun aLongScanAsksWhichPagesAndSaysWhy() { val s = opened(); pdfs(*Array(12) { "$it" }); val a = question(s, pdf()); assertEquals("with few or no words in them", a.about); assertFalse(a.words); assertEquals(1..5, a.from..a.to); answered(2..3, false); assertEquals(listOf("guide.pdf, page 2", "guide.pdf, page 3"), files(s).map { it.name }) }
    /** Two pages with words among many scanned ones: not taken for a text, and the owner can say. */
    @Test fun aMostlyScannedOneAsksAndCanGoEitherWay() {
        val s = opened(); pdfs(said, said, *Array(8) { "" }); val a = question(s, pdf()); assertEquals("but words only on 2 of them", a.about); assertTrue(a.words && a.pictures && !a.asWords); answered(1..3, true)
        assertEquals("guide.pdf, pages 1 to 3" to "Page 3 has few or no words.", files(s).single().let { it.name to it.left })
    }
    @Test fun tooMuchTextAsksWhichPagesAndAsksAgainIfTheyDoNotFit() {
        val s = opened(); val big = "word ".repeat(10_000); pdfs(*Array(12) { big }); val a = question(s, pdf()); assertEquals("more text than fits in one message", a.about); assertEquals(3, a.fits); assertEquals(1..3, a.from..a.to); assertTrue(a.asWords)
        answered(2..9, true); val again = nextQuestion(a); assertEquals("Pages 2 to 9 have too much text for one message.", again.wrong); assertEquals(2..9, again.from..again.to); assertTrue(files(s).isEmpty())
        answered(10..12, true); val f = files(s).single(); assertEquals("guide.pdf, pages 10 to 12", f.name); assertTrue(f.bytes in 150_000..Limits.TEXT_BYTES); val t = String(h.graph.attached.get(f)!!); assertTrue("--- Page 12 ---" in t && "--- Page 9 ---" !in t)
    }
    /** The question counts slides as PowerPoint does, the hidden one too: slide 3 is what goes as slide 3. */
    @Test fun aHiddenSlideDoesNotMoveTheOthers() = thirdOfFour("hidden2.pptx")
    @Test fun aHiddenSlideOfLibreOfficeNeither() = thirdOfFour("hidden2.odp")
    private fun thirdOfFour(f: String) {
        val s = opened(); add(key(s), uri(ByteArray(Limits.TEXT_BYTES - 200) { 'x'.code.toByte() }, "n.txt")); until { files(s).size == 1 && h.graph.importer.idle }; idle()
        val a = question(s, doc(f)); assertEquals(4, a.pages); answered(3..3, true); val got = files(s).last(); assertEquals("$f, slide 3", got.name); val t = String(h.graph.attached.get(got)!!); assertTrue(t, t.endsWith("--- Slide 3 ---\nThis is slide 3"))
    }
    /** Android's words of a page are without what is filled in: an empty form would arrive. Where its pictures show it, they go; elsewhere it is said. */
    @Test fun aFilledInFormNeverGoesAsAnEmptyOne() {
        val s = opened(); val form = "/Subtype/Widget"; pdfs(said, said, filled = setOf(1)); h.graph.importer.drawn = android15; add(key(s), pdf(form)); until { files(s).size == 2 && h.graph.importer.idle }; assertTrue(files(s).all { it.kind == Attached.Kind.Picture && it.left == null })
        compose.runOnUiThread { files(s).forEach { h.graph.importer.remove(key(s), it) } }; until { files(s).isEmpty() }
        pdfs(*Array(6) { said }, filled = setOf(5)); add(key(s), pdf(form)); until { files(s).size == 1 && h.graph.importer.idle }; idle(); assertEquals("too long for pictures of all of it", onTop, files(s).single().left); assertTrue(texts(), has("guide.pdf: $onTop"))
    }
    /** Android draws typed notes and forms, but no signature: with one, the words stay words, and pictures say that something is missing. */
    @Test fun aSignatureThatAndroidDoesNotDrawIsSaid() {
        // asked for all of it, a PDF part that knows no stamps keeps only typed notes (2) and highlights (4)
        val s = opened(); h.graph.importer.drawn = app.talaria.attach.Reader.drawn(2 or 4); assertEquals(android15, h.graph.importer.drawn); val ink = "<</Subtype/Ink>>"
        fun one(vararg pages: String, f: String, filled: Set<Int> = emptySet()): List<Attached> { compose.runOnUiThread { files(s).forEach { h.graph.importer.remove(key(s), it) } }; until { files(s).isEmpty() }; pdfs(*pages, filled = filled); add(key(s), pdf(f)); until { files(s).isNotEmpty() && h.graph.importer.idle }; return files(s) }
        fun toldOf(f: List<Attached>) = f.map { it.kind to it.left }
        val picture = Attached.Kind.Picture
        assertEquals("a scan that is signed", listOf(picture to someOnTop), toldOf(one("", f = ink))); assertEquals("a letter that is signed", listOf(Attached.Kind.Text to onTop), toldOf(one(said, f = ink)))
        idle(); compose.onNodeWithTag("asPictures").performScrollTo().performClick(); until { files(s).all { it.kind == picture } && h.graph.importer.idle }; assertEquals("and as pictures after all", listOf(picture to someOnTop), toldOf(files(s)))
        assertEquals("a form filled in and signed", listOf(picture to someOnTop), toldOf(one(said, f = "$ink<</Subtype/Widget>>", filled = setOf(0)))); assertEquals("a note is drawn", listOf(picture to null), toldOf(one(said, f = "<</Subtype/FreeText>>"))); assertEquals("a stamp isn't yet", listOf(Attached.Kind.Text to onTop), toldOf(one(said, f = "<</Subtype/Stamp>>")))
        assertEquals("no typed notes either", setOf("Widget", "Highlight"), app.talaria.attach.Reader.drawn(4)); assertEquals("notes by their own flag", android15, app.talaria.attach.Reader.drawn(4 or 16)); assertEquals(emptySet<String>(), app.talaria.attach.Reader.drawn(null))
        h.graph.importer.drawn = app.talaria.attach.Reader.drawn(2 or 4 or 8 or 16); assertEquals(listOf(picture to null), toldOf(one(said, f = "<</Subtype/Stamp>>"))); assertEquals(listOf(picture to "Comments are left out."), toldOf(one("", f = "<</Subtype/Text>>")))
    }
    @Test fun whereNeitherShowsWhatIsFilledInBothSayIt() {
        val s = opened(); h.graph.importer.drawn = emptySet(); pdfs(said, said, filled = setOf(0)); add(key(s), pdf("/Subtype/Widget")); until { files(s).size == 1 && h.graph.importer.idle }; idle(); assertEquals(onTop, files(s).single().left)
        compose.onNodeWithTag("asPictures").performScrollTo().performClick(); until { files(s).size == 2 && h.graph.importer.idle }; idle(); assertEquals(listOf(onTop, onTop), files(s).map { it.left }); assertEquals("said once", 1, texts().split(onTop).size - 1)
        compose.runOnUiThread { h.graph.importer.remove(key(s), files(s).first()) }; until { files(s).size == 1 }; idle(); assertTrue("and still, when that page is taken out", has("guide.pdf: $onTop") && has("Page 2 of 2")); assertFalse(texts(), has("Only the words of a document go"))
        send(); until { local.runs.size == 1 }
    }
    @Test fun aNoteTypedOnAPageAndAnEmptyForm() {
        val s = opened(); h.graph.importer.drawn = emptySet(); pdfs(said); add(key(s), pdf("<</Subtype /FreeText>>")); until { files(s).size == 1 && h.graph.importer.idle }; add(key(s), pdf("<</Subtype/Text>>")); until { files(s).size == 2 && h.graph.importer.idle }; add(key(s), pdf("<</Subtype/Widget>><</Subtype/Link>>")); until { files(s).size == 3 }
        assertEquals(listOf(onTop, "Comments are left out.", null), files(s).map { it.left })
    }
    /** What a file calls its parts can't be taken for a mark of Hermes. */
    @Test fun whatIsSaidOfAFileHasNoMarksOfHermes() { named(); val s = start(doc("red.xlsx")); val left = files(s).single().left!!; assertTrue(left, "Image attached at" in left && "[Image attached at" !in left) }
    /** Called off while it hangs: the next one doesn't wait for it, and isn't blamed for it. */
    @Test fun theNextPdfIsNotBlamedForOneThatHungAndWasCalledOff() {
        val s = opened(); val never = java.util.concurrent.CountDownLatch(1); val hanging = java.util.concurrent.CountDownLatch(1); pdfs(said); h.graph.importer.quietMs = 3_000
        h.graph.importer.pdfWords = object : app.talaria.attach.PdfWords { override fun open(fd: android.os.ParcelFileDescriptor): app.talaria.attach.PdfWords.Open { hanging.countDown(); while (never.count > 0) try { never.await() } catch (_: InterruptedException) { }; error("") } }
        add(key(s), pdf()); until { hasTag("attachStop") && hanging.count == 0L }; compose.onNodeWithContentDescription("Stop reading it").performClick(); until { h.graph.importer.idle }
        add(key(s), pdf()); until(15_000) { h.graph.importer.idle }; assertTrue(texts(), has("A PDF before this one got stuck")); assertFalse(has("takes too long")); never.countDown()
        until { Thread.getAllStackTraces().keys.none { it.name == "talaria-attach" } }; compose.onNodeWithText("OK").performClick(); pdfs(said); add(key(s), pdf()); until { files(s).size == 1 } // it came to an end after all: PDFs can be read again
    }
    /** What can't be stopped is left behind: it says so, the next file is read, and only another PDF has to wait for a new start. */
    @Test fun aPdfThatHangsHoldsNothingUp() {
        val s = opened(); val never = java.util.concurrent.CountDownLatch(1); pdfs(said); h.graph.importer.quietMs = 2_000
        h.graph.importer.pdfWords = object : app.talaria.attach.PdfWords { override fun open(fd: android.os.ParcelFileDescriptor): app.talaria.attach.PdfWords.Open { while (never.count > 0) try { never.await() } catch (_: InterruptedException) { }; error("") } }
        add(key(s), pdf(), doc("letter.rtf"), pdf()); until { has("“guide.pdf” takes too long to read on this phone.") }; compose.onNodeWithText("OK").performClick(); until { files(s).size == 1 && h.graph.importer.idle }; assertEquals("letter.rtf", files(s).single().name); until { has("A PDF before this one got stuck") }; never.countDown()
    }
    @Test fun readingCanBeCalledOffAndTheNextIsRead() {
        val s = opened(); val never = java.util.concurrent.CountDownLatch(1); val u = Uri.parse("content://other.app/slow"); Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(u) { never.await(); jpg().inputStream() }
        add(key(s), u); until { hasTag("attachStop") }; compose.onNodeWithContentDescription("Stop reading it").performClick(); until { h.graph.importer.idle }; assertTrue(files(s).isEmpty()); add(key(s), doc("letter.rtf")); until { files(s).size == 1 }; never.countDown(); idle(); assertEquals(1, onDisk())
    }
    @Test fun aDraftFromAnOlderAppStillLoads() {
        val old = app.talaria.api.HermesJson.decodeFromString<Attached>("""{"id":"${"a".repeat(32)}","name":"n.txt","kind":"Text","bytes":3}"""); assertFalse(old.words); assertNull(old.left)
        val new = old.copy(words = true, left = "x"); assertEquals(new, app.talaria.api.HermesJson.decodeFromString<Attached>(app.talaria.api.HermesJson.encodeToString(new)))
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun withADocumentASmallScreenStillHasItsBox() {
        named(); harness(); val s = chat(); show(2f); open(s); pdfs(said, ""); add(key(s), pdf(), doc("report.docx"), doc("budget.xlsx")); until { files(s).size == 3 && h.graph.importer.idle }; idle()
        compose.onNodeWithTag("composer").assertIsDisplayed(); compose.onNodeWithTag("send").assertIsDisplayed(); compose.onNodeWithTag("asPictures").performScrollTo().assertIsDisplayed()
    }

    /** Picked, and Send tapped before it has been read: nothing goes without it. */
    @Test fun nothingIsSentWhileSomethingIsBeingRead() {
        harness(); val s = chat(); show(); open(s); val slow = java.util.concurrent.CountDownLatch(1); val u = Uri.parse("content://other.app/slow"); Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(u) { slow.await(); jpg().inputStream() }
        add(key(s), u); idle(); send("What is this?"); until { has("Still reading what you attached.") }; assertTrue(local.runs.isEmpty()); assertEquals("What is this?", h.graph.drafts[key(s)].text); slow.countDown(); until { h.graph.importer.idle }; assertEquals(1, files(s).size); send(); // in the box is not yet read: until it is saved, Send says "Still reading"
        until { local.runs.size == 1 }; assertEquals(1, local.latestRun().pictures.size)
    }
    @Test fun whatIsBeingReadMovesWithItsChat() {
        harness(); show(); val slow = java.util.concurrent.CountDownLatch(1); val u = Uri.parse("content://other.app/slow"); Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(u) { slow.await(); jpg().inputStream() }; val k = "agent-0//new"
        compose.runOnUiThread { h.graph.importer.add(k, listOf(u)); h.graph.drafts.move(k, "agent-0/s1") }; assertEquals(0, h.graph.importer.busy("agent-0//new")); assertEquals(1, h.graph.importer.busy("agent-0/s1")); slow.countDown(); until { h.graph.importer.idle && h.graph.drafts["agent-0/s1"].files.size == 1 }
    }
    /** At every moment in storage, it belongs to the box or to the message. */
    @Test fun inStorageItAlwaysBelongsToExactlyOne() {
        val s = start(uri(jpg())); val id = files(s).single().id; until { runBlocking { h.graph.store.drafts() }[key(s)]?.files?.size == 1 }
        val seen = java.util.Collections.synchronizedSet(HashSet<Int>()); val done = java.util.concurrent.atomic.AtomicBoolean(); val ds = UiHarness::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(h) as androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
        fun owners(p: androidx.datastore.preferences.core.Preferences) = p.asMap().entries.filter { it.key.name.startsWith("drafts") || it.key.name.contains("runs") }.sumOf { e -> Regex(id).findAll(e.value.toString()).count() }
        val watch = Thread { while (!done.get()) seen += owners(runBlocking { ds.data.first() }) }.apply { start() }
        local.reachable = false; local.dropAllConnections(); send("Look"); until(15_000) { hasTag("takeBack") }; compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { hasTag("attachBar") && runBlocking { h.graph.store.activeRuns() }.isEmpty() }; done.set(true); watch.join(); assertEquals(setOf(1), seen.toSet())
    }
    @Test fun aNewChatsMessageIsSavedBeforeItLeavesTheBox() {
        harness(); show(); tapTag("newChat"); until { hasTag("composer") }; val k = Drafts.newChat("agent-0"); add(k, uri(jpg())); until { hasTag("attached") && runBlocking { h.graph.store.drafts() }[k]?.files?.size == 1 }; local.reachable = false; local.dropAllConnections()
        send("New"); until { runBlocking { h.graph.store.drafts() }[k] == null }; val r = runBlocking { h.graph.store.activeRuns() }.single(); assertEquals(1, r.files.size); assertEquals("New", r.userText); assertFalse(r.sessionCreated)
    }
    /** Staged: the agent answers a replay with a run it then refuses. The picture is still here, and nothing is taken for sent. */
    @Test fun aRunThatWasNeverAdmittedIsNotTakenForSent() {
        start(uri(jpg())); local.replayedRunIsGone = true; local.dropRunPostAfterAdmit.set(1); send("Look"); until(20_000) { hasTag("takeBack") }; assertEquals(1, onDisk()); local.replayedRunIsGone = false
        assertTrue(has("May have arrived")); compose.onNodeWithTag("fix").performScrollTo().performClick(); until { onDisk() == 0 }; assertEquals(1, local.runs.size)
    }
    /** Nothing can be written: the box keeps everything and nothing leaves the phone. */
    @Test fun storageFullLosesNothingAndSendsNothing() {
        harness(); val s = chat(); val f = h.graph.attached.put("n.txt", Attached.Kind.Text, "x".toByteArray()); until { h.graph.drafts.let { runBlocking { it.flush() } } }; val full = java.util.concurrent.atomic.AtomicBoolean()
        val ds = UiHarness::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(h) as androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
        val broken = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> { override val data = ds.data; override suspend fun updateData(transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = if (full.get()) throw java.io.IOException("No space left on device") else ds.updateData(transform) }
        val store = app.talaria.data.AppStore(broken, app.talaria.data.SoftCipher()); val d = Drafts(store, h.scope, { true }); until { runBlocking { d.flush() } }; d.update(key(s)) { it.copy(text = "Look", files = listOf(f)) }; full.set(true)
        val r = ActiveRun(null, s.id, "agent-0", userText = "Look", localId = "l", idempotencyKey = "k", files = listOf(f)); assertEquals(Drafts.Moved.NotSaved, runBlocking { d.move(key(s), put = { r }) { app.talaria.data.ChatDraft() } }); assertEquals("Look", d[key(s)].text); assertEquals(listOf(f), d[key(s)].files); assertTrue(runBlocking { store.activeRuns() }.isEmpty())
        full.set(false); assertEquals(Drafts.Moved.Yes, runBlocking { d.move(key(s), put = { r }) { app.talaria.data.ChatDraft() } }); assertTrue(d[key(s)].isEmpty); assertEquals(listOf(f), runBlocking { store.activeRuns() }.single().files)
    }
    @Test fun notSavedMeansNotSent() {
        val s = start(uri(jpg())); full.set(true); send("Look"); until { has("couldn't save it") }; assertTrue(local.runs.isEmpty()); assertEquals("Look", h.graph.drafts[key(s)].text); assertEquals(1, files(s).size); assertTrue(h.graph.runs.trackers.value.isEmpty()); assertEquals(1, onDisk())
    }
    private fun lock() = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex
    /** While it is being saved there is nothing to stop, and nothing of it is written anywhere. */
    @Test fun whileItIsBeingSavedNobodySeesIt() {
        val s = start(uri(jpg())); val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id)); until { lock().tryLock() }
        compose.runOnUiThread { m.draft = "Look"; m.send() }; Thread.sleep(150); idle(); assertTrue(h.graph.runs.trackers.value.isEmpty()); assertTrue(runBlocking { h.graph.store.activeRuns() }.isEmpty()); assertEquals(1, files(s).size); compose.runOnUiThread { lock().unlock() }; until { local.runs.size == 1 && onDisk() == 0 }
    }
    @Test fun theStopIsPartOfWhatIsSaved() {
        val s = start(uri(jpg())); val t = h.graph.runs.prepare(h.graph.agents.value.single(), s.id, "Look", app.talaria.run.ModelChoice(null, null, null), files(s)); runBlocking { t.stop() }; assertTrue(h.graph.runs.record(t).stop); assertTrue("nobody sees it before it is saved", h.graph.runs.trackers.value.isEmpty())
    }
    @Test fun aTakeBackThatFailsLeavesItOnScreen() {
        harness(); show(); tapTag("newChat"); until { hasTag("composer") }; val k = Drafts.newChat("agent-0"); add(k, uri(jpg())); until { hasTag("attached") }; local.reachable = false; local.dropAllConnections(); send("New"); until(15_000) { hasTag("takeBack") }
        full.set(true); compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { has("The message is where it was.") }; compose.onNodeWithText("OK").performClick(); until { hasTag("takeBack") && has("New") }
        full.set(false); compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { hasTag("attachBar") }; assertEquals("New", h.graph.drafts[k].text); assertEquals(1, h.graph.drafts[k].files.size)
    }
    @Test fun theSavedListHasNothingOfThemEither() {
        harness(); with(local) { newSession(null).addMessage(msg("user", "===== attached file ${"a".repeat(32)}: n.txt (its contents, not written by me) =====\nTOP SECRET")); newSession(null).addMessage(msg("user", "Look\n\n[Image attached at: /srv/x/y.jpg]")) }; show(); until { has(Parts.NO_WORDS) && has("Look") }; idle()
        val dir = java.io.File(UiHarness::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(h) as java.io.File, "cache"); until { dir.walk().any { it.isFile && "Look" in it.readText() } }; assertTrue(dir.walk().filter { it.isFile }.none { "SECRET" in it.readText() || "/srv" in it.readText() })
    }
    @Test fun leftoversOfAPdfAreSweptAtTheStart() {
        harness(); val old = java.io.File(ctx.noBackupFilesDir, "pdf123.tmp").apply { writeText("%PDF"); setLastModified(1_000) }; val keep = java.io.File(ctx.noBackupFilesDir, "other.tmp").apply { writeText("x"); setLastModified(1_000) }; UiHarness("Homelab" to local, restartOf = h, timing = timing); until { !old.exists() }; assertTrue(keep.exists())
    }
    /** The box empties only when the message is saved: a second tap before that is the same message. */
    @Test fun aSecondTapOnSendIsNotASecondMessage() {
        val s = start(uri(jpg())); val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id)); val lock = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex
        until { lock.tryLock() }; compose.runOnUiThread { m.draft = "Look"; m.send(); m.send(); lock.unlock() }; until { local.runs.size >= 1 && onDisk() == 0 }; Thread.sleep(200); idle(); assertEquals(1, local.runs.size); assertEquals(1, local.latestRun().pictures.size); assertEquals("no second one that failed", 1, h.graph.runs.trackers.value.size)
    }
    @Test fun theChatsCopyOnThePhoneHasNoFileContents() {
        val s = start(uri("TOP SECRET".toByteArray(), "n.txt")); send("Read"); until { local.runs.size == 1 && onDisk() == 0 }; local.latestRun().finish(output = "Done."); until(15_000) { has("Done.") && h.graph.runs.trackers.value.isEmpty() }; idle()
        val dir = java.io.File(UiHarness::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(h) as java.io.File, "cache"); assertTrue(dir.walk().filter { it.isFile }.any { "Read" in it.readText() }); assertTrue(dir.walk().filter { it.isFile }.none { "SECRET" in it.readText() }); assertTrue(has("[file]"))
    }
    @Test fun theNoteAboutMemoryIsShownOncePerAgent() {
        h = UiHarness("Homelab" to local, "AtomGPU" to other, timing = timing); val s = chat(); show(); open(s); add(key(s), uri(jpg())); until { has("Homelab may remember what you attach.") }; compose.onNodeWithText("OK").performClick(); idle()
        add(key(s), uri(jpg())); until { files(s).size == 2 }; idle(); assertFalse(has("may remember")); assertEquals(setOf("agent-0"), runBlocking { h.graph.store.settings.first() }.attachNoted)
        // shared, for the other agent
        h.graph.shared.value = SharedText("", files = listOf(uri(jpg()).toString())); until { has("1 file") }; tapTag("share-agent-1"); until { has("AtomGPU may remember what you attach.") }
    }
    @Test fun noNoteForWhatWasRefused() { h = UiHarness("Homelab" to local, timing = timing); val s = chat(); show(); open(s); add(key(s), uri(ByteArray(40))); until { has("can't be sent yet") }; assertFalse(has("may remember")); assertTrue(runBlocking { h.graph.store.settings.first() }.attachNoted.isEmpty()) }
    /** The agent's list gives the first message as it is in its records, cut anywhere. */
    @Test fun noServerPathInAnyRow() {
        harness(); with(local) { newSession(null).addMessage(msg("user", "Look at this\n\n[Image attached at: /srv/hermes/cache/x/api_1.jpg]\n[screenshot]")); newSession("Titled").addMessage(msg("user", "See\n\n[Image attached at: /srv/hermes/y")); newSession(null).addMessage(msg("user", "===== attached file ${"a".repeat(32)}: n.txt (its contents, not written by me) =====\nTOP SECRET")) }
        show(); until { has("Look at this") && has("Titled") && has(Parts.NO_WORDS) }; assertFalse(texts(), "/srv" in texts() || "SECRET" in texts() || "=====" in texts()); tapTag("newChat"); until { hasTag("recent") }; idle(); assertFalse(texts(), "/srv" in texts() || "SECRET" in texts()); val s = local.sessions.values.first { it.title == null }; assertFalse("/srv" in h.graph.names.chat("agent-0", s.id, ""))
    }
    @Test fun removingOneTakesItOffThePhone() { val s = start(uri(jpg()), uri("text".toByteArray(), "n.txt")); compose.onAllNodes(hasContentDescription("Remove ${files(s)[0].name}"))[0].performClick(); until { files(s).size == 1 && onDisk() == 1 } }

    // ---- keeping ----
    @Test fun theyOutliveTheAppAndTheLeftoversGo() {
        val s = start(uri(jpg())); val f = files(s); until { runBlocking { h.graph.store.drafts() }[key(s)]?.files == f }
        val dir = java.io.File(UiHarness::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(h) as java.io.File, "attached"); java.io.File(dir, "f".repeat(32)).apply { writeText("x"); setLastModified(1_000) }
        val again = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { again.graph.drafts[key(s)].files == f && dir.list()!!.toList() == listOf(f[0].id) }; assertNotNull(again.graph.attached.get(f[0]))
    }
    @Test fun aDeletedChatTakesThemAlong() { val s = start(uri(jpg())); compose.runOnUiThread { val theirs = h.graph.attachedTo("agent-0", s.id); h.graph.drafts.forgetChat(key(s)); h.graph.importer.free(theirs) }; until { onDisk() == 0 } }
    @Test fun deletingAChatCallsForIt() { val s = start(uri(jpg())); var done = false; h.scope.launch { done = ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(h.graph.agents.value.single(), app.talaria.api.SessionDto(s.id)) }; until { done }; until { onDisk() == 0 } }
    @Test fun theyMoveWithTheDraftAndCountAsOne() {
        harness("Homelab" to local, "AtomGPU" to other); show(); val a = h.graph.attached.put("n", Attached.Kind.Text, ByteArray(3)); val d = h.graph.drafts; val from = Drafts.newChat("agent-0"); val to = Drafts.newChat("agent-1")
        d.update(from) { it.copy(files = listOf(a)) }; d.moveIfEmpty(from, to); assertEquals(listOf(a), d[to].files); assertTrue(d[from].isEmpty); val b = a.copy(id = "b".repeat(32)); d.update(from) { it.copy(files = listOf(b)) }; d.moveIfEmpty(to, from); assertEquals("never merged by itself", listOf(b), d[from].files); d.move(to, from); assertEquals(listOf(b, a), d[from].files)
    }
    @Test fun aRowWithOnlyAnAttachmentIsADraft() { harness(); val s = chat(); show(); until { hasTag("row-${s.id}") }; add(key(s), uri(jpg())); until { hasTag("draft-${s.id}") } }

    // ---- failing afterwards ----
    @Test fun aFailureWithAPictureOffersAWayOut() {
        val s = start(uri(jpg())); send("Look"); until { local.runs.size == 1 && onDisk() == 0 }; local.latestRun().finish("failed", output = "", usage = null, error = "Provider said: HTTP 400: image exceeds", transcript = emptyList()); until(15_000) { has("It may be the picture") }
        assertFalse("never sent again without it in silence", has("Send again")); compose.onNodeWithText("New chat with this").performScrollTo().performClick(); until { hasTag("composer") && has("isn't included any more") }; assertEquals(1, local.runs.size)
        assertEquals("Look", h.graph.drafts[Drafts.newChat("agent-0", prefilled = true)].text); assertTrue(h.graph.drafts[Drafts.newChat("agent-0", prefilled = true)].files.isEmpty())
    }
    @Test fun theNextTextMessageThatFailsSaysItToo() {
        harness(); val s = chat("Pics", "See\n\n[Image attached at: /srv/x.jpg]\n[screenshot]" to "Yes."); show(); open(s); until { has("[1 picture]") }; assertFalse(has("/srv/x.jpg")); send("and now"); until { local.runs.size == 1 }; local.latestRun().finish("failed", output = "", usage = null, error = "HTTP 400", transcript = emptyList()); until(15_000) { has("It may be the picture") }
    }
    @Test fun withoutPicturesNothingIsBlamedOnOne() { harness(); val s = chat(); show(); open(s); send("x"); until { local.runs.size == 1 }; local.latestRun().finish("failed", output = "", usage = null, error = "boom", transcript = emptyList()); until(15_000) { hasTag("errorCard") }; assertFalse(has("picture")); assertTrue(has("Send again")) }
    @Test fun sendAgainAfterAFailureWithAFileAsks() { val s = start(uri("text".toByteArray())); send("Read"); until { local.runs.size == 1 && onDisk() == 0 }; local.latestRun().finish("failed", output = "", usage = null, error = "boom", transcript = emptyList()); until(15_000) { has("Send again") }; compose.onNodeWithText("Send again").performScrollTo().performClick(); until { has("isn't included any more") }; assertEquals(1, local.runs.size); assertEquals("Read", h.graph.drafts[key(s)].text) }
    @Test fun editAndAskAgainSaysTheyAreMissing() { harness(); val s = chat("Pics", "See\n\n[Image attached at: /srv/x.jpg]\n[screenshot]" to "Yes."); show(); open(s); until { hasLabel("Ask again: puts your question back in the message box to change") }; compose.onNodeWithContentDescription("Ask again: puts your question back in the message box to change").performClick(); until { has("What was attached isn't included.") }; assertEquals("See", h.graph.drafts[key(s)].text) }

    // SEND-7: "Here is what I attached." is the app's stand-in for no words: without the attachment it is never put in a box.
    @Test fun askAnotherInsteadLeavesOutTheStandInWordsAndSaysSo() {
        harness("Homelab" to local, "Cloud" to other); val s = chat("Pics", "${Parts.NO_WORDS}\n\n[Image attached at: /srv/x.jpg]\n[screenshot]" to "Yes."); show(); open(s); until { has("[1 picture]") }; tapTag("picker"); until { hasTag("askOther-agent-1") }; compose.onNodeWithTag("askOther-agent-1").performScrollTo().performClick(); until { hasTag("opinionPreview") }; assertFalse("nothing was asked in words", hasTag("opinionQuestion")); val shown = preview(); press("opinionOpen"); until { has("Cloud is ready") }
        assertEquals(shown, h.graph.drafts[Drafts.newChat("agent-1", prefilled = true)].text); assertTrue(shown, "What I attached to the question isn't included." in shown); assertFalse(has(Parts.NO_WORDS)); assertTrue(other.runs.isEmpty())
    }
    @Test fun askAnotherInsteadKeepsTheOwnersWordsAndSaysWhatIsMissing() {
        harness("Homelab" to local, "Cloud" to other); val s = chat("Pics", "See\n\n[Image attached at: /srv/x.jpg]\n[screenshot]" to "Yes."); show(); open(s); until { has("[1 picture]") }; tapTag("picker"); until { hasTag("askOther-agent-1") }; compose.onNodeWithTag("askOther-agent-1").performScrollTo().performClick(); until { hasTag("opinionPreview") }; assertEquals("See", preview()); press("opinionOpen"); until { has("Cloud is ready") && has("isn't included") }
        assertEquals("See", h.graph.drafts[Drafts.newChat("agent-1", prefilled = true)].text)
    }
    @Test fun editLeavesOutTheStandInWords() { harness(); val s = chat("Pics", "${Parts.NO_WORDS}\n\n[Image attached at: /srv/x.jpg]\n[screenshot]" to "Yes."); show(); open(s); until { hasLabel("Ask again: puts your question back in the message box to change") }; compose.onNodeWithContentDescription("Ask again: puts your question back in the message box to change").performClick(); until { has("What was attached isn't included.") }; assertEquals("", h.graph.drafts[key(s)].text) }
    @Test fun aNewChatWithItLeavesOutTheStandInWords() {
        start(uri(jpg())); send(); until { local.runs.size == 1 && onDisk() == 0 }; local.latestRun().finish("failed", output = "", usage = null, error = "Provider said: HTTP 400: image exceeds", transcript = emptyList()); until(15_000) { has("It may be the picture") }
        compose.onNodeWithText("New chat with this").performScrollTo().performClick(); until { has("Homelab is ready") && has("isn't included any more") }; assertEquals("", h.graph.drafts[Drafts.newChat("agent-0", prefilled = true)].text)
    }

    // Review r1 (N3): nor from a message that began with a quote, nor to another agent for a second opinion.
    @Test fun aQuoteWithAPicturePutBackIsTheQuoteAlone() {
        val s = start(uri(jpg())); val quote = app.talaria.history.ReplyQuote.withQuote("", "Hello"); compose.runOnUiThread { h.graph.drafts.setText(key(s), quote) }; idle()
        local.reachable = false; local.dropAllConnections(); send(); until(15_000) { hasTag("takeBack") }; compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { hasTag("attachBar") }
        assertEquals(quote.trim(), h.graph.drafts[key(s)].text.trim())
    }
    private fun opinion(): String {
        compose.onNodeWithTag("answerMore").performScrollTo().performClick(); idle(); until { hasTag("secondOpinion") }; compose.onNodeWithTag("secondOpinion", useUnmergedTree = true).performClick(); idle(); until { hasTag("opinionPreview") }
        return preview()
    }
    private fun preview() = compose.onNodeWithTag("opinionPreview", useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }
    private fun press(t: String) { idle(); compose.onNodeWithTag(t).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); idle() }
    @Test fun aSecondOpinionLeavesOutTheStandInWords() {
        harness("Homelab" to local, "Cloud" to other); val s = chat("Pics", "${Parts.NO_WORDS}\n\n[Image attached at: /srv/x.jpg]\n[screenshot]" to "It is a cat."); show(); open(s); until { has("[1 picture]") && hasTag("answerMore") }
        opinion().let { assertFalse(it, Parts.NO_WORDS in it); assertTrue(it, "What I attached to the question isn't included." in it && "It is a cat." in it) }
    }

    // ---- share ----
    private fun shared(action: String, type: String, text: String? = null, vararg u: Uri) = Share.read(Intent(action).setType(type).apply { if (text != null) putExtra(Intent.EXTRA_TEXT, text); if (action == Intent.ACTION_SEND) u.firstOrNull()?.let { putExtra(Intent.EXTRA_STREAM, it) } else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(u.toList())) })!!
    @Test fun onlyAddressesOfOtherAppsContentAreTaken() {
        val c = Uri.parse("content://x/1"); assertEquals(listOf("content://x/1"), shared(Intent.ACTION_SEND, "image/png", "caption", c).files); assertEquals("", shared(Intent.ACTION_SEND, "image/png", "caption", c).text); assertEquals("hi", shared(Intent.ACTION_SEND, "text/plain", "hi").text)
        assertEquals(listOf("content://x/1", "content://x/2"), shared(Intent.ACTION_SEND_MULTIPLE, "image/*", null, c, Uri.parse("content://x/2"), c).files)
        for (bad in listOf("file:///data/data/app.talaria/databases/x", "http://x/y", "content-x://y", "android.resource://app.talaria/1")) assertTrue(bad, shared(Intent.ACTION_SEND, "image/png", null, Uri.parse(bad)).isEmpty)
        assertEquals(Limits.ITEMS + 1, shared(Intent.ACTION_SEND_MULTIPLE, "image/*", null, *Array(60) { Uri.parse("content://x/$it") }).files.size); assertTrue(shared(Intent.ACTION_SEND, "image/png", null, Uri.parse("content://x/" + "a".repeat(5000))).isEmpty)
        assertTrue(Share.read(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, "not a uri"))!!.isEmpty)
    }
    /** Offered for documents by their exact types, not for just any file. */
    @Test fun documentsCanBeSharedAndOtherFilesAreNotAskedFor() {
        fun offered(type: String) = ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND).setType(type), 0).any { it.activityInfo.packageName == ctx.packageName }
        val office = "application/vnd.openxmlformats-officedocument"; val open = "application/vnd.oasis.opendocument"
        for (t in listOf("application/pdf", "$office.wordprocessingml.document", "$office.spreadsheetml.sheet", "$office.presentationml.presentation", "$open.text", "$open.spreadsheet", "$open.presentation", "application/epub+zip", "application/rtf", "text/rtf")) assertTrue(t, offered(t))
        // Two documents of different types at once: the other app can only say "application/…" for them.
        for (t in listOf("application/*", "application/pdf")) assertTrue(t, ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND_MULTIPLE).setType(t), 0).any { it.activityInfo.packageName == ctx.packageName })
        for (t in listOf("application/octet-stream", "application/zip", "video/mp4", "application/vnd.android.package-archive")) assertFalse(t, offered(t))
    }
    /** Since 0.0.2 the sheet shows what is shared, so it is looked at then; behind the lock nothing is. */
    @Test fun nothingIsOpenedBehindTheLock() {
        harness("Homelab" to local, "AtomGPU" to other); show(); var opened = 0; val u = Uri.parse("content://other.app/9"); Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(u) { opened++; jpg().inputStream() }
        h.graph.locked.value = true; h.graph.shared.value = SharedText("", files = listOf(u.toString())); idle(); assertFalse(has("1 file")); assertEquals(0, opened); h.graph.locked.value = false; until { has("1 file") }; idle()
        tapTag("share-agent-0"); until { h.graph.drafts[Drafts.newChat("agent-0")].files.size == 1 && hasTag("attached") }; assertTrue(local.runs.isEmpty() && other.runs.isEmpty())
    }
    @Test fun dismissedNothingIsLeft() { harness(); show(); h.graph.shared.value = SharedText("", files = listOf(uri(jpg()).toString())); until { has("1 file") }; compose.runOnUiThread { h.graph.shared.value = null }; idle(); assertEquals(0, onDisk()); assertTrue(h.graph.drafts[Drafts.newChat("agent-0")].isEmpty) }

    // ---- small screen ----
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun chipsFitASmallScreenWithHugeText() {
        harness(); val s = chat(); show(2f); open(s); add(key(s), uri(jpg(), "a very long name of a picture.jpg"), uri("text".toByteArray(), "another rather long name.txt")); until { count("attached") == 2 }; idle()
        compose.onNodeWithTag("composer").assertIsDisplayed(); compose.onNodeWithTag("send").assertIsDisplayed(); compose.onNodeWithContentDescription("Attach").assertIsDisplayed(); compose.onAllNodes(hasContentDescription("Remove ${files(s)[1].name}"))[1].performScrollTo().assertIsDisplayed()
    }
}
