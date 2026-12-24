package app.talaria.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import app.talaria.api.HermesClient
import app.talaria.api.SessionDto
import app.talaria.attach.Attached
import app.talaria.chat.ChatModel
import app.talaria.data.ActiveRun
import app.talaria.data.AppStore
import app.talaria.data.Drafts
import app.talaria.data.SoftCipher
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.RunRegistry
import app.talaria.run.Timing
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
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
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/** Where attachments meet sending (docs/SENDING.md): each of these was a fault once. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class AttachSendTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val other = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 400), confirmGapsMs = listOf(50, 50, 100, 200))
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    @After fun tearDown() { local.close(); other.close() }

    private fun settle(ms: Long = 400) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(20) } }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun jpg() = ByteArrayOutputStream().also { Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    private fun harness(vararg agents: Pair<String, FakeHermes> = arrayOf("Homelab" to local)) { h = UiHarness(*agents, timing = timing); until { h.graph.agents.value.size == agents.size } }
    private fun agent(i: Int = 0) = h.graph.agents.value[i]
    private fun file(name: String = "n.txt") = h.graph.attached.put(name, Attached.Kind.Text, "text".toByteArray())
    private fun model(s: FakeHermes.Session?, a: String = "agent-0") = ChatModel(h.graph, h.scope, Toaster(), a, s?.let { SessionDto(it.id) })
    private fun box(key: String, text: String, vararg f: Attached) = compose.runOnUiThread { h.graph.drafts.update(key) { it.copy(text = text, files = f.toList()) } }
    private fun posts(f: FakeHermes = local) = f.requests.count { it.method == "POST" && it.path == "/v1/runs" }
    private fun writing() = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as Mutex
    private fun dir() = UiHarness::class.java.getDeclaredField("dir").apply { isAccessible = true }.get(h) as File
    private fun onDisk() = File(dir(), "attached").list().orEmpty().size
    private fun slow(): Pair<Uri, CountDownLatch> { val l = CountDownLatch(1); val u = Uri.parse("content://other.app/slow${System.nanoTime()}"); Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(u) { l.await(); jpg().inputStream() }; return u to l }

    // ---- 2: Stop between a lost answer and its repeat ----
    @Test fun aStopBetweenALostAnswerAndItsRepeatStopsTheTask() {
        harness(); val s = local.newSession("x"); local.dropRunPostAfterAdmit.set(1); val f = file(); val m = model(s); box(chatKey("agent-0", s.id), "go", f); compose.runOnUiThread { m.send() }; until { local.runs.size == 1 }
        val t = h.graph.runs.trackers.value.single(); h.scope.launch { t.stop() }; until(15_000) { local.latestRun().status == "cancelled" || t.state.value.sendFailed }; assertFalse("it runs on the agent", t.state.value.sendFailed); assertEquals("cancelled", local.latestRun().status); assertEquals(1, local.runs.size)
    }
    private class Between(val inner: DataStore<Preferences>, val before: suspend () -> Unit) : DataStore<Preferences> { override val data = inner.data; override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences { before(); return inner.updateData(transform) } }
    private class Full(val inner: DataStore<Preferences>) : DataStore<Preferences> { val full = AtomicBoolean(); override val data = inner.data; override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = if (full.get()) throw IOException("No space left on device") else inner.updateData(transform) }

    // ---- 4: two screens, and Remove while it is being saved ----
    @Test fun twoScreensOfOneChatSendItOnce() {
        harness(); val s = local.newSession("x"); val f = file(); box(chatKey("agent-0", s.id), "go", f); val a = model(s); val b = model(s); until { writing().tryLock() }; compose.runOnUiThread { a.send(); b.send() }; writing().unlock(); settle(1500); assertEquals(1, local.runs.size); assertEquals(1, h.graph.runs.trackers.value.size)
    }
    @Test fun removedWhileItIsBeingSavedNothingIsSentWithoutIt() {
        harness(); val s = local.newSession("x"); val f = file(); val k = chatKey("agent-0", s.id); box(k, "go", f); val m = model(s); until { writing().tryLock() }; compose.runOnUiThread { m.send(); m.detach(f) }; writing().unlock(); settle(1000)
        assertEquals(0, posts()); assertTrue("nothing half sent is left", h.graph.runs.trackers.value.isEmpty()); assertTrue(runBlocking { h.graph.store.activeRuns() }.isEmpty()); assertEquals("go", h.graph.drafts[k].text)
    }
    /** The other screen hasn't drawn yet that it went: its cross takes off nothing that isn't in the box any more. */
    @Test fun removedOnTheOtherScreenAfterItWentItIsSentWhole() {
        harness(); val s = local.newSession("x"); val k = chatKey("agent-0", s.id); var before: suspend () -> Unit = {}
        val g = UiHarness("Homelab" to local, restartOf = h, timing = timing, wrap = { Between(it) { before() } }); until { g.graph.agents.value.isNotEmpty() && runBlocking { g.graph.drafts.flush() } }
        val f = g.graph.attached.put("n.txt", Attached.Kind.Text, "text".toByteArray()); compose.runOnUiThread { g.graph.drafts.update(k) { it.copy(text = "go", files = listOf(f)) } }
        val a = ChatModel(g.graph, g.scope, Toaster(), "agent-0", SessionDto(s.id)); val b = ChatModel(g.graph, g.scope, Toaster(), "agent-0", SessionDto(s.id)); settle(1500)
        var removed = false; before = { if (!removed && g.graph.drafts[k].files.isEmpty()) { removed = true; b.detach(f); withContext(Dispatchers.IO) { Thread.sleep(400) } } } // long enough for it to do harm
        compose.runOnUiThread { a.send() }; until { local.runs.size == 1 || g.graph.runs.trackers.value.any { it.state.value.sendFailed } } // not posts(): that counts it before the run is there
        assertTrue("the test has to get in between", removed); assertEquals(1, posts()); assertTrue("text" in local.latestRun().input)
    }
    /** Full just as it was saved: it isn't called attached, the app stays open, and the note is for the next time. */
    @Test fun aFullPhoneDoesNotCloseTheApp() {
        harness(); var full: Full? = null; val a = UiHarness("Homelab" to local, restartOf = h, timing = timing, wrap = { Full(it).also { x -> full = x } }); until { a.graph.agents.value.isNotEmpty() && runBlocking { a.graph.drafts.flush() } }
        val was = Thread.getDefaultUncaughtExceptionHandler(); var crash: Throwable? = null; Thread.setDefaultUncaughtExceptionHandler { _, e -> crash = e }
        try { full!!.full.set(true); compose.runOnUiThread { a.graph.importer.onAttached("agent-0") }; settle() } finally { Thread.setDefaultUncaughtExceptionHandler(was) }
        assertEquals(null, crash); assertTrue(runBlocking { a.graph.store.settings.first() }.attachNoted.isEmpty())
    }
    /** The phone is full: it isn't shown as attached, and that is said. */
    @Test fun whatCannotBeSavedIsNotAttached() {
        harness(); val s = local.newSession("x"); val k = chatKey("agent-0", s.id); var full: Full? = null; val a = UiHarness("Homelab" to local, restartOf = h, timing = timing, wrap = { Full(it).also { x -> full = x } }); until { a.graph.agents.value.isNotEmpty() && runBlocking { a.graph.drafts.flush() } }
        val said = mutableListOf<String>(); a.graph.importer.say = { said += it }; full!!.full.set(true); val (u, l) = slow(); compose.runOnUiThread { a.graph.importer.add(k, listOf(u)) }; l.countDown(); until { a.graph.importer.idle }
        assertEquals(emptyList<Attached>(), a.graph.drafts[k].files); assertTrue("$said", said.any { "couldn't be kept" in it }); until { onDisk() == 0 }
    }
    /** The same on a phone that is slow to answer: the file may outlive the job for a moment, and then goes. */
    @Test fun whatCannotBeSavedGoesAlsoWhenItIsSlow() {
        harness(); val s = local.newSession("x"); val k = chatKey("agent-0", s.id); var slow = false; var full: Full? = null
        val a = UiHarness("Homelab" to local, restartOf = h, timing = timing, wrap = { ds -> Full(object : DataStore<Preferences> by ds { override val data = kotlinx.coroutines.flow.flow { if (slow) withContext(Dispatchers.IO) { Thread.sleep(700) }; ds.data.collect { emit(it) } } }).also { x -> full = x } }); until { a.graph.agents.value.isNotEmpty() && runBlocking { a.graph.drafts.flush() } }
        full!!.full.set(true); slow = true; val (u, l) = slow(); compose.runOnUiThread { a.graph.importer.add(k, listOf(u)) }; l.countDown(); until { a.graph.importer.idle }
        assertEquals("not shown meanwhile", emptyList<Attached>(), a.graph.drafts[k].files); assertEquals("the slowness is really there", 1, onDisk()); until { onDisk() == 0 }
    }
    @Test fun typedWhileItIsBeingSavedIsNotLost() {
        harness(); val s = local.newSession("x"); val f = file(); val k = chatKey("agent-0", s.id); box(k, "go", f); val m = model(s); until { writing().tryLock() }; compose.runOnUiThread { m.send(); m.draft = "go and more" }; writing().unlock(); settle(1000)
        val sent = local.runs.values.joinToString { it.input }; val left = h.graph.drafts[k].text; assertTrue("sent: $sent, left: $left", "and more" in sent + left); assertEquals(0, local.runs.size.coerceAtLeast(0) - local.runs.values.count { "go" in it.input })
    }
    // ---- 5: another agent while something is being read ----
    @Test fun theAgentIsNotSwitchedFromUnderAFile() {
        harness("Homelab" to local, "AtomGPU" to other); val m = model(null); val (u, l) = slow(); compose.runOnUiThread { m.attach(listOf(u)); m.draft = "look"; m.pickAgent("agent-1"); m.send() }; settle(); l.countDown(); until { h.graph.importer.idle }; settle()
        assertEquals("nothing went without its file", 0, posts() + posts(other)); val k = Drafts.newChat(m.agentId); assertEquals(1, h.graph.drafts[k].files.size)
    }
    @Test fun noAgentGetsAFileWithoutTheNote() {
        harness("Homelab" to local, "AtomGPU" to other); val m = model(null); val k = Drafts.newChat("agent-0"); val f = file(); box(k, "", f); runBlocking { h.graph.store.updateSettings { it.copy(attachNoted = setOf("agent-0")) } }; compose.runOnUiThread { m.pickAgent("agent-1") }; settle(); val on = m.agentId
        assertTrue("${h.graph.drafts[Drafts.newChat(on)].files.size} with $on", on in runBlocking { h.graph.store.settings.first() }.attachNoted)
    }
    // ---- 7: shown once ----
    @Test fun reopenedWhileItRunsItIsShownOnce() {
        harness(); val s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "Hi")); s.addMessage(msg("assistant", "Hello")) }; box(chatKey("agent-0", s.id), "Look at this", file(), h.graph.attached.put("p.jpg", Attached.Kind.Picture, byteArrayOf(1, 2, 3)))
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("send") }; idle(); compose.onNodeWithTag("send").performClick(); until { local.runs.size == 1 && hasTag("liveLine") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("liveLine") }; settle(); idle(); assertEquals(1, compose.onAllNodes(hasText("Look at this", substring = true)).fetchSemanticsNodes().size)
    }
    // ---- 8: leftovers ----
    @Test fun putBackTheQueueComesAlong() {
        harness(); val s = local.newSession("x"); h.write { putRun(ActiveRun(null, s.id, "agent-0", userText = "first", localId = "l", idempotencyKey = "k", address = local.baseUrl, failed = true, queued = "and then")) }; val a = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { a.graph.runs.trackers.value.size == 1 && runBlocking { a.graph.drafts.flush() } }
        val m = ChatModel(a.graph, a.scope, Toaster(), "agent-0", SessionDto(s.id)); compose.runOnUiThread { m.takeBack(a.graph.runs.trackers.value.single()) }; until { a.graph.drafts[chatKey("agent-0", s.id)].text == "first\n\nand then" }
    }
    /** Accepted, but the phone was full just then: the bytes go when it is over, and nothing is left. */
    @Test fun bytesOfAnAcceptanceThatCouldNotBeSavedGoAtTheEnd() {
        harness(); val s = local.newSession("x"); val full = AtomicBoolean(); var f: Full? = null; val a = UiHarness("Homelab" to local, restartOf = h, timing = timing, wrap = { Full(it).also { x -> f = x } }); until { a.graph.agents.value.isNotEmpty() && runBlocking { a.graph.drafts.flush() } }; val k = chatKey("agent-0", s.id); val x = a.graph.attached.put("n.txt", Attached.Kind.Text, "text".toByteArray())
        compose.runOnUiThread { a.graph.drafts.update(k) { it.copy(text = "go", files = listOf(x)) } }; local.onRunStarted = { f!!.full.set(true) }; val m = ChatModel(a.graph, a.scope, Toaster(), "agent-0", SessionDto(s.id)); compose.runOnUiThread { m.send() }; until { local.runs.size == 1 && a.graph.runs.trackers.value.single().state.value.runId != null }; settle(); assertEquals(1, onDisk())
        f!!.full.set(false); local.latestRun().finish(output = "Done."); until(15_000) { onDisk() == 0 && runBlocking { a.graph.store.activeRuns() }.isEmpty() }
    }
    /** The same when what was queued takes its place. */
    @Test fun theyGoToWhenAQueuedMessageTakesItsPlace() {
        harness(); val s = local.newSession("x"); var f: Full? = null; val a = UiHarness("Homelab" to local, restartOf = h, timing = timing, wrap = { Full(it).also { x -> f = x } }); until { a.graph.agents.value.isNotEmpty() && runBlocking { a.graph.drafts.flush() } }; val x = a.graph.attached.put("n.txt", Attached.Kind.Text, "text".toByteArray())
        compose.runOnUiThread { a.graph.drafts.update(chatKey("agent-0", s.id)) { it.copy(text = "go", files = listOf(x)) } }; local.onRunStarted = { f!!.full.set(true) }; val m = ChatModel(a.graph, a.scope, Toaster(), "agent-0", SessionDto(s.id)); compose.runOnUiThread { m.send() }; until { local.runs.size == 1 && a.graph.runs.trackers.value.single().state.value.runId != null }; settle(); assertEquals(1, onDisk())
        f!!.full.set(false); val t = a.graph.runs.trackers.value.single(); h.scope.launch { t.queueWith("and then") { _, _ -> a.graph.store.moveSend(null, emptySet(), emptyMap()) } }; until { t.state.value.queued == "and then" }; local.onRunStarted = { }; local.latestRun().finish(output = "Done."); until(15_000) { local.runs.size == 2 }; until { onDisk() == 0 }
    }
    @Test fun thrownAwayTheyGo() {
        harness(); val s = local.newSession("x"); val f = file(); h.write { putRun(ActiveRun(null, s.id, "agent-0", userText = "go", localId = "l", idempotencyKey = "k", address = local.baseUrl, failed = true, files = listOf(f))) }
        val a = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { a.graph.runs.trackers.value.size == 1 }; assertEquals(1, onDisk()); a.graph.runs.discard(a.graph.runs.trackers.value.single()); until { onDisk() == 0 && runBlocking { a.graph.store.activeRuns() }.isEmpty() }
    }
    /** Gone before it ever left: that is certain. */
    @Test fun goneBeforeItEverLeftItIsCalledNotSent() {
        harness(); val s = local.newSession("x"); val f = file(); h.graph.attached.drop(listOf(f)); h.write { putRun(ActiveRun(null, s.id, "agent-0", userText = "go", startedAtMs = System.currentTimeMillis(), localId = "l", idempotencyKey = "k", address = local.baseUrl, files = listOf(f))) }
        val a = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { a.graph.runs.trackers.value.singleOrNull()?.state?.value?.sendFailed == true }; assertFalse(a.graph.runs.trackers.value.single().state.value.maybe); assertEquals(0, posts())
    }
    /** However old they are: what a box or a message refers to stays, the rest goes. */
    @Test fun theSweepKeepsWhatSomethingRefersTo() {
        harness(); val s = local.newSession("x"); val inBox = file(); val inMessage = file(); file("left over")
        h.write { putRun(ActiveRun(null, s.id, "agent-0", userText = "go", localId = "l", idempotencyKey = "k", address = local.baseUrl, failed = true, files = listOf(inMessage))) }; box(chatKey("agent-0", s.id), "", inBox); var saved = false; h.scope.launch { h.graph.drafts.loaded(); saved = h.graph.drafts.flush() }; until { saved }
        File(dir(), "attached").listFiles()!!.forEach { it.setLastModified(1_000) }; UiHarness("Homelab" to local, restartOf = h, timing = timing); until { onDisk() < 3 }; settle(); assertEquals(setOf(inBox.id, inMessage.id), File(dir(), "attached").list()!!.toSet())
    }
    /** DATA-1: a draft that can't be read (damaged, or written by a newer version) may refer to any file: nothing is swept, and the others are still there. */
    @Test fun aDraftThatCantBeReadKeepsWhatItNames() {
        harness(); val s = local.newSession("x"); val inBox = file(); val itsOwn = file(); file("left over")
        box(chatKey("agent-0", s.id), "keep me", inBox); var saved = false; h.scope.launch { h.graph.drafts.loaded(); saved = h.graph.drafts.flush() }; until { saved }
        val ds = UiHarness::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(h) as DataStore<Preferences>
        val k = androidx.datastore.preferences.core.stringPreferencesKey("drafts_v1")
        runBlocking { ds.updateData { p -> p.toMutablePreferences().also { it[k] = it[k]!!.dropLast(1) + ",\"agent-0/old\":{\"text\":\"newer\",\"files\":[{\"id\":\"${itsOwn.id}\",\"shape\":2}]}}" } } }
        File(dir(), "attached").listFiles()!!.forEach { it.setLastModified(1_000) }
        val a = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { a.graph.drafts[chatKey("agent-0", s.id)].text == "keep me" }; until { onDisk() == 2 }
        assertEquals(setOf(inBox.id, itsOwn.id), File(dir(), "attached").list()!!.toSet())
        compose.runOnUiThread { a.graph.importer.remove(chatKey("agent-0", s.id), inBox) }; until { onDisk() == 1 } // taken off: it goes at once, the damaged draft notwithstanding
    }
    /** Deleting a chat whose draft can't be read takes that draft along; what it named then goes at the next start. */
    @Test fun deletingAChatTakesItsDamagedDraftAlong() {
        harness(); val s = local.newSession("x"); val itsOwn = file()
        val ds = UiHarness::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(h) as DataStore<Preferences>
        val k = androidx.datastore.preferences.core.stringPreferencesKey("drafts_v1")
        runBlocking { ds.updateData { p -> p.toMutablePreferences().also { it[k] = "{\"${chatKey("agent-0", s.id)}\":{\"text\":\"newer\",\"files\":[{\"id\":\"${itsOwn.id}\",\"shape\":2}]}}" } } }
        var done = false; h.scope.launch { done = app.talaria.ui.ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(agent(), SessionDto(s.id)) }; until { done }
        until { runBlocking { ds.data.first()[k] }?.contains("newer") == false }
        File(dir(), "attached").listFiles()!!.forEach { it.setLastModified(1_000) }; UiHarness("Homelab" to local, restartOf = h, timing = timing); until { onDisk() == 0 }
    }
    private fun between(before: suspend () -> Unit): UiHarness { val g = UiHarness("Homelab" to local, restartOf = h, timing = timing, wrap = { Between(it, before) }); until { g.graph.agents.value.isNotEmpty() && runBlocking { g.graph.drafts.flush() } }; return g }
    /** Put back, taken off before that was saved, and then it couldn't be saved: the message still has it. */
    @Test fun removedWhilePuttingBackFailsTheMessageKeepsIt() {
        harness(); val s = local.newSession("x"); val f = file(); val k = chatKey("agent-0", s.id); h.write { putRun(ActiveRun(null, s.id, "agent-0", userText = "go", localId = "l", idempotencyKey = "k", address = local.baseUrl, failed = true, files = listOf(f))) }
        var g: UiHarness? = null; var removed = false; g = between { g?.graph?.let { x -> if (!removed && x.drafts[k].files.isNotEmpty()) { removed = true; x.importer.remove(k, f); throw IOException("No space left on device") } } }
        until { g.graph.runs.trackers.value.size == 1 }; val m = ChatModel(g.graph, g.scope, Toaster(), "agent-0", SessionDto(s.id)); compose.runOnUiThread { m.takeBack(g.graph.runs.trackers.value.single()) }; until { removed }; settle()
        assertEquals(1, g.graph.runs.trackers.value.size); assertEquals(1, onDisk()); assertTrue("not in both", g.graph.drafts[k].files.isEmpty())
    }
    /** Another screen's cross, for a box it has moved out of, and nothing can be saved: what the box has now is kept. */
    @Test fun takenOffAndMovedMeanwhileItIsKept() {
        harness(); var f: Full? = null; val g = UiHarness("Homelab" to local, restartOf = h, timing = timing, wrap = { Full(it).also { x -> f = x } }); until { g.graph.agents.value.isNotEmpty() && runBlocking { g.graph.drafts.flush() } }
        val x = file(); f!!.full.set(true); compose.runOnUiThread { g.graph.drafts.update("agent-0/s1") { it.copy(files = listOf(x)) }; g.graph.importer.remove(Drafts.newChat("agent-0"), x) }; settle(); assertEquals(1, onDisk())
    }
    /** Taken off while something else couldn't be saved: it stays off, and nothing is shown that is gone. */
    @Test fun takenOffWhileAWriteFailsItStaysOff() {
        harness(); val s = local.newSession("x"); val f = file(); val k = chatKey("agent-0", s.id); var g: UiHarness? = null; var removed = false; var now = false
        g = between { g?.graph?.let { x -> if (now && !removed) { removed = true; x.importer.remove(k, f); throw IOException("No space left on device") } } }
        compose.runOnUiThread { g.graph.drafts.update(k) { it.copy(files = listOf(f)) } }; now = true; var r: Drafts.Moved? = null; g.scope.launch { r = g.graph.drafts.move(k) { it.copy(text = "more") } }; until { r != null }; settle()
        assertEquals(Drafts.Moved.NotSaved, r); assertEquals(emptyList<Attached>(), g.graph.drafts[k].files); assertEquals("", g.graph.drafts[k].text)
    }
    /** A new chat that is left unsent shows up in the next one, and so does what is still being read into it. */
    @Test fun whatIsBeingReadFollowsALeftOverDraft() {
        harness(); val (u, l) = slow(); val from = Drafts.newChat("agent-0", prefilled = true); val to = Drafts.newChat("agent-0"); compose.runOnUiThread { h.graph.drafts.setText(from, "look"); h.graph.importer.add(from, listOf(u)) }; val m = model(null)
        compose.runOnUiThread { m.send() }; settle(); assertEquals("not without it", 0, posts()); l.countDown(); until { h.graph.importer.idle }; assertEquals("look", h.graph.drafts[to].text); assertEquals(1, h.graph.drafts[to].files.size); assertTrue(h.graph.drafts[from].isEmpty)
    }
    /** The chat gets its id just as it's saved: it is saved there, before it counts as attached. */
    @Test fun movedWhileItIsSavedItIsSavedWhereItIs() {
        harness(); val k = Drafts.newChat("agent-0"); var g: UiHarness? = null; var moved = false
        g = between { g?.graph?.let { x -> if (!moved && x.drafts[k].files.isNotEmpty()) { moved = true; x.scope.launch { x.drafts.move(k, "agent-0/s1") } } } }
        val (u, l) = slow(); compose.runOnUiThread { g.graph.importer.add(k, listOf(u)) }; l.countDown(); until { g.graph.importer.idle }; assertTrue(moved)
        assertEquals(1, g.graph.drafts["agent-0/s1"].files.size); val saved = runBlocking { g.graph.store.drafts() }; assertEquals(1, saved["agent-0/s1"]?.files?.size); assertEquals(null, saved[k])
    }
    /** Put back while the chat is being deleted: neither the message nor its bytes stay behind. */
    @Test fun putBackIntoAChatThatIsGoneLeavesNothing() {
        harness(); val s = local.newSession("x"); val f = file(); h.write { putRun(ActiveRun(null, s.id, "agent-0", userText = "go", localId = "l", idempotencyKey = "k", address = local.baseUrl, failed = true, files = listOf(f))) }
        val a = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { a.graph.runs.trackers.value.size == 1 }; val m = ChatModel(a.graph, a.scope, Toaster(), "agent-0", SessionDto(s.id)); val t = a.graph.runs.trackers.value.single()
        compose.runOnUiThread { a.graph.drafts.forgetChat(chatKey("agent-0", s.id)); m.takeBack(t) }; until { onDisk() == 0 }; until { runBlocking { a.graph.store.activeRuns() }.isEmpty() }
    }
    /** The phone is full before the last page: none of them stays, and it says what it was. */
    @Test fun halfOfAPdfIsNotKept() {
        harness(); val said = mutableListOf<String>(); h.graph.importer.say = { said += it }; val k = Drafts.newChat("agent-0"); val keep = h.graph.importer.javaClass.declaredMethods.single { it.name == "keep" }.apply { isAccessible = true }
        val d = File(dir(), "attached"); d.mkdirs(); val dead = object : AbstractList<Triple<String, Attached.Kind, ByteArray>>() { override val size = 2; var asked = 0; override fun get(index: Int) = if (index == 0 || asked++ == 0) Triple("p1", Attached.Kind.Picture, ByteArray(9)) else throw IOException("No space left on device") }
        val job = Class.forName("app.talaria.attach.Importer\$Job").declaredConstructors.first().apply { isAccessible = true }.newInstance(k); var e: Throwable? = null
        h.scope.launch { try { kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn<Any?> { c -> try { keep.invoke(h.graph.importer, job, dead, false, null, null, c) } catch (x: java.lang.reflect.InvocationTargetException) { throw x.targetException } } } catch (x: Throwable) { e = x } }
        until { e != null }; assertTrue("$e", e is app.talaria.attach.Refused); assertEquals(0, onDisk())
    }
    /** What was attached to a left-over chat doesn't end up under another question. */
    @Test fun askInsteadTakesNoOldAttachmentAlong() {
        harness(); val f = file(); val k = Drafts.newChat("agent-0", prefilled = true); box(k, "", f); val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null, prefilled = true); compose.runOnUiThread { m.prefill("What is this?") }
        assertTrue(h.graph.drafts[k].files.isEmpty()); assertEquals("What is this?", h.graph.drafts[k].text); assertEquals(listOf(f), h.graph.drafts[Drafts.newChat("agent-0")].files)
    }
    @Test fun askInsteadTwiceTakesNoOldAttachmentAlongEither() {
        harness(); val f = file(); val k = Drafts.newChat("agent-0", prefilled = true); box(k, "What is this?", f); val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null, prefilled = true); compose.runOnUiThread { m.prefill("What is this?") }
        assertTrue(h.graph.drafts[k].files.isEmpty()); assertEquals("What is this?", h.graph.drafts[k].text); assertEquals(listOf(f), h.graph.drafts[Drafts.newChat("agent-0")].files)
    }
    /** Killed seconds before this start: swept at this start. */
    @Test fun aFreshLeftOverIsSweptToo() {
        harness(); file("left over"); File(dir(), "attached").listFiles()!!.forEach { it.setLastModified(System.currentTimeMillis() - 10_000) }; UiHarness("Homelab" to local, restartOf = h, timing = timing); until { onDisk() == 0 }
    }
    @Test fun aKeyThatIsTooOldCannotBeTapped() {
        harness(); val s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "Hi")); s.addMessage(msg("assistant", "Hello")) }; h.write { putRun(ActiveRun(null, s.id, "agent-0", userText = "old one", startedAtMs = System.currentTimeMillis(), localId = "l", idempotencyKey = "k", address = local.baseUrl, posted = true, failed = true)) }
        val a = UiHarness("Homelab" to local, restartOf = h, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(a.graph) } }; until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { has("May have arrived") && has("Check the chat.") }; assertTrue(hasTag("takeBack")); assertFalse(hasTag("fix") || hasTag("sendAgain")); assertFalse(has("Not sent")); assertFalse(has("Tap to"))
    }
    /** Removing an agent that couldn't be saved: its boxes still have what they had. */
    /** Its removal couldn't be saved (a full phone): the agent, its draft and the draft's file all stay. */
    @Test fun anAgentThatCouldNotBeRemovedKeepsThem() {
        var full: Full? = null; h = UiHarness("Homelab" to local, timing = timing, wrap = { Full(it).also { x -> full = x } }); until { h.graph.agents.value.size == 1 }
        val k = Drafts.newChat("agent-0"); val f = file(); box(k, "look", f); var saved = false; h.scope.launch { h.graph.drafts.loaded(); saved = h.graph.drafts.flush() }; until { saved }
        full!!.full.set(true)
        var removed: Boolean? = null; h.scope.launch { removed = h.graph.removeAgent("agent-0") }; until { removed != null }; assertEquals(false, removed); settle()
        assertEquals(1, h.graph.agents.value.size); assertEquals(listOf(f), h.graph.drafts[k].files); assertEquals(listOf(f), runBlocking { h.graph.store.drafts()[k]!!.files }); assertEquals(1, onDisk())
    }
    /** One of a deleted chat's writes fails (its notice can't be cleared): the others are still made, its damaged draft goes. */
    @Test fun aDeletedChatsDamagedDraftGoesEvenIfItsNoticeCantBeCleared() {
        val u = androidx.datastore.preferences.core.stringPreferencesKey("undelivered_v1"); val dk = androidx.datastore.preferences.core.stringPreferencesKey("drafts_v1")
        h = UiHarness("Homelab" to local, timing = timing, wrap = { NoClearing(it, u) }); until { h.graph.agents.value.size == 1 }
        val s = local.newSession("x"); val k = chatKey("agent-0", s.id)
        val ds = UiHarness::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(h) as DataStore<Preferences>
        runBlocking { ds.updateData { p -> p.toMutablePreferences().also { it[dk] = "{\"$k\":{\"text\":\"newer\",\"files\":[{\"id\":\"${"d".repeat(32)}\",\"shape\":2}]}}"; it[u] = "{\"$k\":\"and this\"}" } } }
        var done = false; h.scope.launch { done = app.talaria.ui.ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(agent(), SessionDto(s.id)) }; until { done }
        until { runBlocking { ds.data.first()[dk] }?.contains("newer") == false }
    }
    private class NoClearing(val inner: DataStore<Preferences>, val key: Preferences.Key<String>) : DataStore<Preferences> {
        override val data = inner.data
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = inner.updateData { p -> transform(p).also { n -> if (p[key] != null && n[key] != p[key]) throw IOException("No space left on device") } }
    }
    @Test fun sharedFilesFollowTheChatThatGetsItsId() {
        harness(); val (u, l) = slow(); val k = Drafts.newChat("agent-0"); compose.runOnUiThread { h.graph.importer.add(k, listOf(u)); h.graph.drafts.move(k, "agent-0/s1") }; l.countDown(); until { h.graph.importer.idle }; assertEquals(1, h.graph.drafts["agent-0/s1"].files.size)
    }
    @Test fun anAgentRemovedWhileReadingLeavesNoFile() {
        harness("Homelab" to local, "AtomGPU" to other); val (u, l) = slow(); compose.runOnUiThread { h.graph.importer.add(Drafts.newChat("agent-0"), listOf(u)) }
        var removed: Boolean? = null; h.scope.launch { removed = h.graph.removeAgent("agent-0") }; until { removed != null }; assertEquals(true, removed)
        l.countDown(); until { h.graph.importer.idle }; compose.setContent { }; settle(); assertEquals(0, onDisk())
    }
}
