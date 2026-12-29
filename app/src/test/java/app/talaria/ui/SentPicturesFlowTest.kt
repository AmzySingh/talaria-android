package app.talaria.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.talaria.api.SessionDto
import app.talaria.attach.Parts
import app.talaria.data.SecretCipher
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch

/** 0.0.9: the pictures you sent stay visible: the right one at the right message, and nothing moves for them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class SentPicturesFlowTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes(); private val other = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50), confirmGapsMs = listOf(50, 50), compressRetryMs = listOf(200L))
    @After fun tearDown() { gate?.countDown(); listGate?.countDown(); local.close(); other.close() }

    /** While it is there, no picture's file can be read: they are the only long ones. */
    @Volatile private var gate: CountDownLatch? = null
    @Volatile private var asked = 0
    private inner class Slow(val by: SecretCipher) : SecretCipher by by { override fun decrypt(blob: String): String? { if (blob.length > LONG) { asked++; gate?.await() }; return by.decrypt(blob).also { if (it?.startsWith("{\"pictures\"") == true) listGate?.await() } } }
    /** While it is there, the list of them isn't read. */
    @Volatile private var listGate: CountDownLatch? = null

    private fun FakeHermes.Session.says(role: String, words: String) { val s = this; with(local) { s.addMessage(msg(role, words)) } }
    private fun nodes(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes()
    private fun hasTag(t: String) = nodes(t).isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    /** Of one colour, with noise in a corner so that its file is long. */
    private fun jpg(color: Int, w: Int = 900, hi: Int = 300): ByteArray = ByteArrayOutputStream().also { o ->
        val r = java.util.Random(color.toLong()); val b = Bitmap.createBitmap(w, hi, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        for (x in 0 until w / 4) for (y in 0 until hi / 4) b.setPixel(x, y, r.nextInt() or (0xFF shl 24)); b.compress(Bitmap.CompressFormat.JPEG, 95, o)
    }.toByteArray()
    private val red by lazy { jpg(android.graphics.Color.RED) }; private val blue by lazy { jpg(android.graphics.Color.BLUE) }; private val green by lazy { jpg(android.graphics.Color.GREEN) }
    private var n = 0
    private fun uri(bytes: ByteArray): Uri = Uri.parse("content://other.app/${n++}/p").also { u -> Shadows.shadowOf(ApplicationProvider.getApplicationContext<Context>().contentResolver).registerInputStreamSupplier(u) { bytes.inputStream() } }

    private var shown by mutableStateOf<UiHarness?>(null)
    private var font by mutableStateOf(1f)
    private fun start(vararg agents: Pair<String, FakeHermes> = arrayOf("Homelab" to local)): FakeHermes.Session {
        val s = local.newSession("Web server"); h = UiHarness(*agents, timing = timing, wrapCipher = { Slow(it) }); h.write { updateSettings { it.copy(attachNoted = agents.indices.mapTo(HashSet()) { i -> "agent-$i" }) } }
        shown = h; compose.setContent { shown?.let { now -> key(now) { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, font)) { TalariaTheme { TalariaRoot(now.graph) } } } } }
        open(s); return s
    }
    private fun open(s: FakeHermes.Session) { until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; idle() }
    private fun back() { compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; idle() }
    /** The app was killed and opened again on the same storage. */
    private fun restart(s: FakeHermes.Session, before: () -> Unit = {}) { val old = h; compose.runOnUiThread { shown = null }; idle(); old.graph.runs.trackers.value.forEach { it.cancel() }; h = UiHarness("Homelab" to local, restartOf = old, timing = timing, wrapCipher = { Slow(it) }); before(); compose.runOnUiThread { shown = h }; open(s) }
    private fun attach(s: FakeHermes.Session, vararg b: ByteArray) { compose.runOnUiThread { h.graph.importer.add(chatKey("agent-0", s.id), b.map { uri(it) }) }; until { h.graph.drafts[chatKey("agent-0", s.id)].files.size == b.size && h.graph.importer.idle }; idle() }
    private fun press(words: String = "") { if (words.isNotEmpty()) compose.onNodeWithTag("composer").performTextInput(words); compose.onNodeWithTag("send").performClick() }
    private fun send(s: FakeHermes.Session, words: String, vararg b: ByteArray): FakeHermes.Run { if (b.isNotEmpty()) attach(s, *b); val before = local.runs.size; press(words); until { local.runs.size > before }; return local.latestRun() }
    /** Once the question is in the chat: the test's agent writes it a moment after the task can be seen here, and an answer before it would be the wrong way round. */
    private fun FakeHermes.Run.done(answer: String = "Seen.") { until { local.sessions[sessionId]!!.messages.lastOrNull()?.get("role").str() == "user" }; delta(answer); finish(output = answer); until(15_000) { h.graph.runs.trackers.value.isEmpty() }; idle() }
    private fun kept() = java.io.File(h.folder, "sent").list().orEmpty().count { it != "list" && it != "list.tmp" }
    private fun attached() = java.io.File(h.folder, "attached").list().orEmpty().size
    private fun colour(c: Color) = if (c.red > 0.8f && c.green < 0.3f) "red" else if (c.blue > 0.8f && c.red < 0.3f) "blue" else if (c.green > 0.8f && c.red < 0.3f) "green" else "none"
    /** What is really drawn in each that is on the screen, from top to bottom and left to right. */
    private fun colours(tag: String = "picture"): List<String> = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).let { all -> all.fetchSemanticsNodes().withIndex().filter { (_, n) -> n.boundsInRoot.height > 4 }.sortedWith(compareBy({ it.value.boundsInRoot.top }, { it.value.boundsInRoot.left })).map { (i, _) -> all[i].captureToImage().toPixelMap().let { p -> colour(p[p.width * 3 / 5, p.height / 2]) } } }
    private fun drawn(vararg c: String) = until { colours() == c.toList() }
    /** Of the lowest: a chat is laid out from its end. */
    private fun place(t: String): Rect = nodes(t).maxBy { it.boundsInRoot.top }.boundsInRoot
    private fun dp(px: Float) = px / 2

    // ---- how it looks ----
    @Test fun aSentPictureIsThereAtOnceAndStaysWhereItIs() {
        val s = start(); send(s, "hi").done("Hello."); val run = send(s, "Look at this", red); until { hasTag("picture") }; drawn("red")
        assertFalse(has("[1 picture")); assertEquals("its own shape", 220 to 73, place("picture").let { dp(it.width).toInt() to dp(it.height).toInt() }); assertTrue("above its words", place("picture").bottom < place("userBubble").top)
        run.delta("Seen."); until { has("Seen.") }; idle(); val at = place("picture"); val words = place("userBubble"); run.finish(output = "Seen.")
        until(15_000) { assertEquals("one all the time", listOf("red"), colours()); h.graph.runs.trackers.value.isEmpty() }; idle()
        drawn("red"); assertEquals("the saved row takes its place without moving it", at.size, place("picture").size); assertEquals(words.top - at.bottom, place("userBubble").top - place("picture").bottom, 0.6f)
        assertFalse(has("[1 picture")); until { attached() == 0 && kept() == 1 }; restart(s); drawn("red"); assertFalse(has("[1 picture"))
    }
    @Test fun severalAreARowOfThreeAndTheLastSaysHowManyMore() {
        val s = start(); send(s, "", red, blue, green, jpg(android.graphics.Color.WHITE), jpg(android.graphics.Color.GRAY)).done(); assertEquals(3, nodes("picture").size); until { colours().take(2) == listOf("red", "blue") }
        val all = nodes("picture").map { it.boundsInRoot }; assertEquals(1, all.map { it.top }.distinct().size); all.forEach { assertEquals(96f, dp(it.width), 0.6f); assertEquals(96f, dp(it.height), 0.6f) }
        assertEquals("+2", nodes("picture").last().let { compose.onNode(hasTestTag("pictureMore"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].single().text })
        for (i in 1..3) compose.onNode(hasContentDescription("Picture $i of 5")).assertExists(); assertFalse("no empty bubble", hasTag("userBubble")); assertFalse(has(Parts.NO_WORDS)); assertFalse(has("[5 pictures"))
    }
    @Test fun aFilesNameStaysInTheBubble() {
        val s = start(); val run = send(s, "Both", red, "a,b".toByteArray()); drawn("red"); fun words() = compose.onNodeWithTag("userBubble", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        val live = words(); assertTrue(live, live.startsWith("Both\n[") && "picture" !in live); run.done(); assertEquals(live, words()); drawn("red")
    }
    @Test fun onAChatFromBeforeNothingChanged() {
        val s = start(); s.says("user", "See\n\n" + app.talaria.fake.pictureHint(red) + "\n[screenshot]"); s.says("assistant", "Yes."); back(); open(s); until { has("See\n[1 picture]") }; assertFalse(hasTag("picture"))
    }
    @Test fun whatHadToMakeRoomIsSaidToBeGone() {
        val s = start(); send(s, "Look", red).done(); val f = java.io.File(h.folder, "sent").listFiles()!!.single { it.name != "list" }; f.delete(); restart(s); until { has("Look\n[1 picture, not on this phone any more]") }; assertFalse(hasTag("picture"))
    }
    @Config(qualifiers = "w320dp-h640dp-notnight-xhdpi")
    @Test fun onANarrowPhoneWithLargeTextItFits() {
        font = 2f; val s = start(); send(s, "Look", red, blue, green, jpg(android.graphics.Color.GRAY)).done(); val all = nodes("picture").map { it.boundsInRoot }; assertEquals(3, all.size)
        all.forEach { assertTrue("$it", it.left >= 0 && dp(it.right) <= 320 && dp(it.width) >= 48f) }; assertEquals("a row", 1, all.map { it.top }.distinct().size); send(s, "One", blue).done(); assertTrue(dp(place("picture").width) <= 220f && dp(place("picture").height) <= 220.5f)
    }

    /** The saved copy of the chat and the agent's own rows both wait: neither may first say "1 picture" and then move. */
    @Test fun theChatWaitsUntilItKnowsWhichPicturesAreHere() {
        val s = start(); send(s, "See", red).done(); until { kept() == 1 }; listGate = CountDownLatch(1); val asked = local.requests("GET", "/api/sessions/${s.id}/messages").size; restart(s) { h.graph.sent.readyMs = 60_000 }
        until { local.requests("GET", "/api/sessions/${s.id}/messages").size > asked }; Quiet.pass(800) { compose.waitForIdle(); assertFalse(has("[1 picture")); assertFalse(has("See")) }; listGate!!.countDown(); drawn("red"); assertFalse(has("[1 picture"))
    }

    // ---- the right one at the right message ----
    @Test fun aLineTypedInTheWordsShowsNoPicture() {
        val s = start(); val run = send(s, "See", red); run.done("One."); until { kept() == 1 }; s.says("user", "What is " + app.talaria.fake.pictureHint(run.pictures.single())); s.says("assistant", "Two."); back(); open(s); until { has("Two.") && has("What is\n[1 picture]") }; idle(); drawn("red"); assertEquals(1, nodes("picture").size)
    }
    @Test fun theSameWordsTwiceEachWithItsOwnPicture() { val s = start(); send(s, "See", red).done("One."); send(s, "See", blue).done("Two."); drawn("red", "blue"); restart(s); drawn("red", "blue") }
    @Test fun theSamePictureTwiceIsAtBoth() { val s = start(); send(s, "See", red).done("One."); send(s, "And now", red).done("Two."); drawn("red", "red"); until { kept() == 1 && attached() == 0 } }
    @Test fun anotherPlaceInTheChatChangesNothing() {
        val s = start(); send(s, "See", red).done("One."); send(s, "See", blue).done("Two."); val rows = s.messages.toList(); s.messages.clear(); (rows.drop(2) + rows.take(2)).forEach { r -> s.says(r["role"].str()!!, r["content"].str()!!) }; restart(s); drawn("blue", "red")
    }
    @Test fun aChatThatWasShortenedOnlyCounts() {
        val s = start(); send(s, "See", red).done(); val part = kotlinx.serialization.json.Json.parseToJsonElement("""[{"type":"text","text":"See"},{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,AAAA"}}]"""); s.messages.replaceAll { m -> if ("native-inputs" in m.toString()) kotlinx.serialization.json.JsonObject(m + ("content" to part)) else m }; restart(s); until { has("See\n[1 picture]") }; assertFalse(hasTag("picture"))
    }
    @Test fun askedAgainWithoutItTheNewMessageHasNone() {
        val s = start(); send(s, "See", red).done(); compose.onNodeWithContentDescription("Ask again: puts your question back in the message box to change").performClick(); until { has("What was attached isn't included.") }; idle(); val before = local.runs.size; press(); until { local.runs.size > before }; local.latestRun().done("Again."); drawn("red"); assertEquals(1, nodes("picture").size)
    }
    @Test fun aQueuedMessageHasNoneOfThem() {
        val s = start(); val run = send(s, "See", red); drawn("red"); assertTrue(h.queue(h.graph.runs.trackers.value.single(), "and then")); run.finish(output = "Seen."); until(15_000) { local.runs.size == 2 }; local.latestRun().done("Then."); drawn("red"); restart(s); drawn("red")
    }
    @Test fun aSendThatFailedShowsItAndSoDoesTheRetry() {
        val s = start(); until { !has("This chat's model") }; idle(); attach(s, red); local.reachable = false; local.dropAllConnections(); press("Later"); until(15_000) { hasTag("takeBack") }; drawn("red"); assertEquals("still to be sent", 1, attached()); assertEquals(0, kept())
        local.reachable = true; compose.onNodeWithTag("fix").performScrollTo().performClick(); until { local.runs.size == 1 }; local.latestRun().done(); drawn("red"); until { attached() == 0 && kept() == 1 }
    }
    @Test fun takenBackNothingIsKept() {
        val s = start(); until { !has("This chat's model") }; idle(); attach(s, red); local.reachable = false; local.dropAllConnections(); press("Later"); until(15_000) { hasTag("takeBack") }; compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { hasTag("attachBar") }; assertFalse(hasTag("picture")); assertEquals(0, kept()); assertEquals("in the box", 1, attached())
    }
    @Test fun undoneNothingIsKept() {
        val s = start(); h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend }; attach(s, red); press("Look"); until { hasTag("undoSend") }; compose.onNodeWithTag("undoSend").performClick(); idle(); assertTrue(local.runs.isEmpty()); assertEquals(0, kept()); assertEquals(1, attached()); assertFalse(hasTag("picture"))
    }
    @Test fun aLostAnswerStillKeepsItOnce() { val s = start(); attach(s, red); local.dropRunPostAfterAdmit.set(1); press("Once"); until { local.requests.count { it.path == "/v1/runs" && it.method == "POST" } == 2 }; local.latestRun().done(); drawn("red"); until { attached() == 0 && kept() == 1 }; assertEquals(1, local.runs.size) }
    @Test fun aNewChatsFirstMessageKeepsItsPicture() {
        start(); back(); compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; compose.runOnUiThread { h.graph.importer.add(app.talaria.data.Drafts.newChat("agent-0"), listOf(uri(red))) }; until { hasTag("attached") && h.graph.importer.idle }; idle(); press("New"); until { local.runs.size == 1 }; local.latestRun().done(); drawn("red"); until { kept() == 1 }
    }

    // ---- what goes when ----
    @Test fun aCopyOfTheChatKeepsThem() {
        val s = start(); send(s, "See", red).done(); press("/branch"); until { local.sessions.size == 2 }; until { has("Chat copied") }; val copy = local.sessions.values.single { it.id != s.id }; until { h.graph.sent.known.values.single().chats.size == 2 }
        var ok = false; h.scope.launch { ok = ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(h.graph.agents.value.single(), SessionDto(s.id)) }; until { ok && h.graph.sent.known.values.single().chats == listOf(chatKey("agent-0", copy.id)) }; assertEquals(1, kept()); restart(copy); drawn("red")
    }
    /** Its rows aren't read yet, or don't name them on the page that was. */
    @Test fun aCopyThatWasNeverReadKeepsThemToo() {
        val s = start(); send(s, "See", red).done(); s.messages.removeAll { "native-inputs" in it.toString() }; press("/branch"); until { local.sessions.size == 2 }; val copy = local.sessions.values.single { it.id != s.id }; until { chatKey("agent-0", copy.id) in h.graph.sent.known.values.single().chats }
    }
    @Test fun aDeletedChatTakesThemAlong() { val s = start(); send(s, "See", red).done(); until { kept() == 1 }; back(); var ok = false; h.scope.launch { ok = ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(h.graph.agents.value.single(), SessionDto(s.id)) }; until { ok && kept() == 0 }; assertTrue(h.graph.sent.known.isEmpty()) }
    @Test fun aChatDeletedElsewhereTakesThemAlong() { val s = start(); send(s, "See", red).done(); until { kept() == 1 }; back(); local.sessions.remove(s.id); compose.runOnUiThread { h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", s.id) }; until { kept() == 0 } }
    @Test fun aRemovedAgentTakesThemAlong() { val s = start("Homelab" to local, "Cloud" to other); send(s, "See", red).done(); until { kept() == 1 }; back(); var gone: Boolean? = null; h.scope.launch { gone = h.graph.removeAgent("agent-0") }; until { gone == true && kept() == 0 } }

    private fun deleted(d: SessionDto): Boolean { var ok: Boolean? = null; h.scope.launch { ok = ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(h.graph.agents.value.first(), d) }; until { ok != null }; return ok!! }
    private fun archived(d: SessionDto): Boolean { var ok: Boolean? = null; h.scope.launch { ok = ChatActions(h.graph, app.talaria.ui.common.Toaster()).close(h.graph.agents.value.first(), d) {} }; until { ok != null }; return ok!! }
    /** What was asked of the pictures before this is done. */
    private fun settled() { kotlinx.coroutines.runBlocking { h.graph.sent.forgetChats("agent-0", listOf("nobody's")).join() } }
    @Test fun aShortenedCopyDeletedLeavesTheOriginalItsPictures() {
        val s = start(); send(s, "See", red).done(); until { kept() == 1 }; val copy = local.newSession("Copy, shortened"); assertTrue(deleted(SessionDto(copy.id, parent_session_id = s.id, lineageRootId = "the-copy"))); settled(); assertEquals(1, kept())
        val tip = local.newSession("Shortened"); assertTrue(deleted(SessionDto(tip.id, parent_session_id = "x", lineageRootId = s.id))); settled(); assertEquals("its first part is the same chat", 0, kept())
    }
    /** Only the agent's word that the chat is gone takes its pictures: they are nowhere else. */
    @Test fun another404LeavesThem() {
        val s = start(); send(s, "See", red).done(); until { kept() == 1 }; back(); val d = SessionDto(s.id)
        for (code in listOf("proxy", "not_found")) { local.strange404 = code; archived(d); settled(); assertEquals(code, 1, kept()) }
        for (code in listOf("proxy", "not_found")) { local.strange404 = code; assertTrue("gone from the phone, as before", deleted(d)); settled(); assertEquals(code, 1, kept()) }
    }
    @Test fun archivedOrDeletedWhenItIsGoneAlreadyTheyGoToo() {
        val s = start(); val s2 = local.newSession("Other"); send(s, "See", red).done(); until { kept() == 1 }; back(); open(s2); send(s2, "See", blue).done(); until { kept() == 2 }; back()
        local.goneSinceListed += listOf(s.id, s2.id); assertTrue(archived(SessionDto(s.id))); settled(); assertEquals(1, kept()); assertTrue(deleted(SessionDto(s2.id))); settled(); assertEquals(0, kept())
    }
    @Test fun aShortenedChatDeletedElsewhereTakesThoseFromBeforeAlong() {
        val s = start(); send(s, "See", red).done(); until { kept() == 1 }; val tip = local.newSession("Shortened").also { it.lineageRootId = s.id }; back(); until { h.graph.cache.knownSessions("agent-0")?.any { it.id == tip.id && it.lineageRootId == s.id } == true }
        local.goneSinceListed += tip.id; compose.runOnUiThread { h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", tip.id) }; until { kept() == 0 }
    }
    /** Left behind by a kill, and swept up at the start after the agents were looked at. */
    private fun leftover() = java.io.File(h.folder, "sent/${"0".repeat(32)}").apply { writeText("x"); setLastModified(1_000) }
    @Test fun killedWhileAnAgentIsRemovedTheyGoAtTheNextStart() {
        val s = start("Homelab" to local, "Cloud" to other); send(s, "See", red).done(); until { kept() == 1 }; h.write { removeAgent("agent-0") }; val left = leftover(); val old = h; compose.runOnUiThread { shown = null }; idle()
        h = UiHarness("Cloud" to other, restartOf = old, timing = timing); until { !left.exists() }; assertEquals(0, kept())
    }
    @Test fun agentsThatCannotBeReadLoseNothing() {
        val s = start(); send(s, "See", red).done(); until { kept() == 1 }; val left = leftover(); val old = h; compose.runOnUiThread { shown = null }; idle()
        h = UiHarness("Homelab" to local, restartOf = old, timing = timing, wrap = { d -> kotlinx.coroutines.runBlocking { d.updateData { p -> p.toMutablePreferences().apply { this[androidx.datastore.preferences.core.stringPreferencesKey("agents_v1")] = "nonsense" } } }; d }); until { !left.exists() }; assertEquals(1, kept())
    }

    // ---- nothing moves ----
    private fun long(s: FakeHermes.Session) { for (i in 1..8) { s.says("user", "q$i"); s.says("assistant", "Answer $i.\n\n" + "A line of it.\n\n".repeat(4)) } }
    private fun places() = compose.onAllNodes(hasTestTag("userBubble"), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot } + nodes("picture").map { it.boundsInRoot }
    @Test fun atTheEndNothingMovesWhenAPictureIsRead() {
        val s = start(); long(s); send(s, "See", red).done(); gate = CountDownLatch(1); asked = 0; restart(s); until { asked > 0 }; idle(); val before = places(); assertEquals(1, nodes("picture").size); assertEquals("room, nothing in it yet", listOf("none"), colours())
        gate!!.countDown(); drawn("red"); idle(); assertEquals(before, places())
    }
    @Test fun readingFurtherUpWhileAnAnswerComesNothingMoves() {
        val s = start(); send(s, "See", red).done("First.\n\n" + "A line of it.\n\n".repeat(30)); gate = CountDownLatch(1); asked = 0; restart(s); val run = send(s, "more"); run.delta("Coming "); until { has("Coming") }; idle()
        fun inView() = nodes("picture").any { it.boundsInRoot.height > 100 }
        repeat(20) { if (!inView()) { compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; idle() } }; until { asked > 0 && inView() }; idle(); val before = places(); run.delta("and more. ".repeat(60)); idle(); assertEquals(before, places())
        gate!!.countDown(); drawn("red"); idle(); assertEquals(before, places()); run.done("Coming " + "and more. ".repeat(60)); assertEquals(listOf("red"), colours())
    }

    // ---- the lock ----
    @Test fun aPreviewIsReadOnlyOnceUnlockedAndThenDrawnAtOnce() {
        h = UiHarness("Homelab" to local, wrapCipher = { Slow(it) }); val files = listOf(red).map { h.graph.attached.put("p", app.talaria.attach.Attached.Kind.Picture, it) }; val pictures = h.graph.sent.of(files).pictures
        val open = app.talaria.ui.chat.OpenPictures(h.graph.sent); var locked by mutableStateOf(true); var twice by mutableStateOf(false)
        compose.setContent { CompositionLocalProvider(app.talaria.ui.common.LocalLocked provides locked) { TalariaTheme { androidx.compose.foundation.layout.Column { app.talaria.ui.chat.MessagePictures(pictures, open); if (twice) app.talaria.ui.chat.MessagePictures(pictures, open) } } } }
        Quiet.pass(500) { compose.waitForIdle() }; assertEquals(0, asked); assertEquals(listOf("none"), colours()); locked = false; drawn("red"); locked = true; drawn("none"); locked = false; drawn("red")
        compose.mainClock.autoAdvance = false; twice = true; compose.mainClock.advanceTimeByFrame(); if (nodes("picture").size < 2) compose.mainClock.advanceTimeByFrame(); assertEquals("in its first frame: no blink when a message moves to the history", listOf("red", "red"), colours())
    }
    @Test fun behindTheLockNoneIsReadOrShown() {
        val s = start(); send(s, "See", red).done(); drawn("red"); compose.onNodeWithTag("picture").performClick(); until { hasTag("pictureFull") }
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; until { !hasTag("pictureFull") }; idle(); assertFalse("red" in colours()); compose.runOnUiThread { h.graph.lock.unlocked() }; until { colours("pictureWhole") == listOf("red") }
    }
    @Test fun openedBehindTheLockItIsReadOnlyAfterwards() {
        val s = start(); send(s, "See", red).done(); back(); compose.runOnUiThread { shown = null }; idle(); val old = h; asked = 0; h = UiHarness("Homelab" to local, restartOf = old, timing = timing, wrapCipher = { Slow(it) })
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true; shown = h; h.graph.openRequest.value = app.talaria.AppGraph.OpenRequest("agent-0", s.id) }; Quiet.pass(800) { compose.waitForIdle() }; assertEquals(0, asked); compose.runOnUiThread { h.graph.lock.unlocked() }; drawn("red")
    }

    // ---- full screen ----
    private fun count() = compose.onNodeWithTag("pictureCount", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].single().text
    @Test fun fullScreenTheNextIsASwipeAway() {
        val s = start(); send(s, "See", red, blue, green).done(); drawn("red", "blue", "green"); compose.onNode(hasContentDescription("Picture 2 of 3")).performClick(); until { hasTag("pictureFull") && colours("pictureWhole") == listOf("blue") }; assertEquals("2 of 3", count())
        compose.onNodeWithTag("pictureFull").performTouchInput { swipeLeft() }; idle(); until { count() == "3 of 3" && colours("pictureWhole") == listOf("green") }; compose.onNodeWithTag("pictureClose").performSemanticsAction(SemanticsActions.OnClick); until { !hasTag("pictureFull") }; drawn("red", "blue", "green")
    }
    /** What an app that Android closed in the background finds again. */
    @Test fun openPicturesComeBackWhereTheyWere() {
        h = UiHarness("Homelab" to local); val files = listOf(red, blue).map { h.graph.attached.put("p", app.talaria.attach.Attached.Kind.Picture, it) }; val pictures = h.graph.sent.of(files).pictures; h.graph.sent.sent("agent-0", "s", files); until { h.graph.sent.known.size == 2 }
        val again = androidx.compose.ui.test.junit4.StateRestorationTester(compose); lateinit var o: app.talaria.ui.chat.OpenPictures
        again.setContent { o = app.talaria.ui.chat.rememberOpenPictures(h.graph.sent); TalariaTheme { app.talaria.ui.chat.FullScreenPictures(o) } }; compose.runOnUiThread { o.open(pictures, 1) }; until { colours("pictureWhole") == listOf("blue") }
        again.emulateSavedInstanceStateRestore(); until { colours("pictureWhole") == listOf("blue") }; assertEquals("2 of 2", count())
        h.graph.sent.forgetChats("agent-0", listOf("s")); until { !hasTag("pictureFull") } // deleted meanwhile
    }
    @Test fun oneAloneIsNotCountedAndBackClosesIt() {
        val s = start(); send(s, "See", red).done(); compose.onNode(hasContentDescription("Picture")).performClick(); until { colours("pictureWhole") == listOf("red") }; assertEquals("", count()); assertFalse(has("Share")); assertFalse(has("Save"))
        compose.onNodeWithTag("pictureWhole").performTouchInput { doubleClick() }; idle(); assertEquals("closer", "red", colours("pictureWhole").single())
        compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; until { !hasTag("pictureFull") }; assertTrue(hasTag("composer"))
    }

    private companion object { const val LONG = 20_000 }

    @Test fun putOffWhileTheChatIsShortenedItStaysVisible() {
        val s = start(); val first = send(s, "See", red); drawn("red"); until { kept() == 1 && attached() == 0 }
        first.finish(status = "failed", output = CompressingRetryTest.COMPRESSING_MSG, usage = null, error = null, transcript = emptyList(), partial = true)
        until(15_000) { local.runs.size == 2 }; until { kept() == 1 && attached() == 0 }; settled(); idle(); assertFalse(has("not on this phone any more")); drawn("red")
    }
    @Test fun aSkillThatIsNewCostsNoPictureInTheChat() {
        val s = start(); send(s, "See", red).done(); drawn("red")
        s.messages.replaceAll { m -> if ("native-inputs" in m.toString()) kotlinx.serialization.json.JsonObject(m + ("content" to kotlinx.serialization.json.JsonPrimitive(m["content"].str() + "\n[System: The skills available in this conversation changed after its system prompt was built.\nNo longer available: pdf]"))) else m }
        val asked = local.requests("GET", "/api/sessions/${s.id}/messages").size; restart(s); until { local.requests("GET", "/api/sessions/${s.id}/messages").size > asked }; Quiet.pass(800) { compose.waitForIdle() }; assertFalse(has("[1 picture")); assertFalse(has("[screenshot]")); drawn("red")
    }
}
