package app.talaria.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.data.ActiveRun
import app.talaria.data.chatKey
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** #196, WRITE-2: while a task runs, one row says when a message goes, and the choice is only ever for the words and the task it was made for. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class WriteLaterTest : WriteBoxTest() {
    private val three = listOf("Add now", "When it's done", "If it succeeds")
    private fun clock() = hasTag("sendsLater")

    @Test fun oneRowAndAClockOnSend() {
        working(); assertEquals("nothing typed, nothing to choose", emptyList<String>(), chips())
        type("Then the logs"); assertEquals(three, chips()); assertEquals("Add now", chosenChip()); assertFalse(clock()); assertNull(sendSays())
        three.forEach { compose.onNodeWithText(it).assertHeightIsAtLeast(48.dp) }
        pick("If it succeeds"); assertEquals("If it succeeds", chosenChip()); assertTrue(clock()); assertEquals("If it succeeds", sendSays())
        pick("When it's done"); assertEquals("When it's done", chosenChip()); assertTrue(clock()); assertEquals("When it's done", sendSays())
        send(); until { live()?.queued == "Then the logs" }; assertTrue(has("When it's done: Then the logs")); assertFalse(live()!!.queuedIfOk); assertEquals(0, posts("/steer"))
    }
    /** With something waiting there are two, whatever that one waits for; every send goes back to "Add now". */
    @Test fun withSomethingWaiting() {
        val run = working(); type("Then the logs"); pick("If it succeeds"); send(); until { live()?.queued != null }; idle()
        assertTrue(has("If it succeeds: Then the logs")); type("and the disks"); assertEquals(listOf("Add now", "Add to what's waiting"), chips()); assertEquals("Add now", chosenChip()); assertFalse(clock())
        pick("Add to what's waiting"); assertEquals("Add to what's waiting", chosenChip()); assertTrue(clock()); assertEquals("Add to what's waiting", sendSays())
        send(); until { live()?.queued == "Then the logs\n\nand the disks" }; assertTrue("by the first one's rule", live()!!.queuedIfOk); idle()
        type("Now this"); assertEquals("Add now", chosenChip()); send(); until { local.steers.isNotEmpty() }; assertEquals(listOf("Now this"), local.steers.toList())
        run.finish("failed", error = "boom"); until { hasTag("heldCard") }; assertTrue(has("Not sent: the task didn't succeed")); assertEquals(1, local.runs.size)
    }
    /** Not accepted yet, a task can't take anything in: there is no "now" to choose, and Send says so. */
    @Test fun beforeTheTaskIsAcceptedItGoesAfterIt() {
        chat(); local.runRepliesHeld = true; type("Move the photos"); send(); until { live() != null }; idle(); type("Then the logs")
        assertEquals(three, chips()); assertFalse(canAddNow()); assertEquals("When it's done", chosenChip()); assertTrue(clock()); assertEquals("When it's done", sendSays())
        val places = three.map(::place); pick("If it succeeds"); local.runRepliesHeld = false; until { canAddNow() }; assertEquals("none moves under a finger", places, three.map(::place)); assertEquals("If it succeeds", chosenChip())
        local.ignoreStop = true; idle(); tap("stop"); until { live()?.stopping == true && !canAddNow() }; assertEquals("nor when it is stopped", places, three.map(::place)); assertEquals("If it succeeds", chosenChip())
    }
    private fun canAddNow() = androidx.compose.ui.semantics.SemanticsProperties.Disabled !in compose.onNodeWithText("Add now").fetchSemanticsNode().config
    private fun place(chip: String) = compose.onNodeWithText(chip).fetchSemanticsNode().boundsInRoot
    /** Draws frame by frame until [there], then [then] taps, [frames] later; then time goes on. */
    private fun soonAfter(frames: Int = 6, there: () -> Boolean, then: () -> Unit) {
        val end = System.currentTimeMillis() + 15_000
        while (!there() && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame(); Thread.sleep(3) }
        assertTrue(there()); repeat(frames) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }; then(); compose.mainClock.advanceTimeByFrame(); compose.mainClock.autoAdvance = true
    }
    private fun tapSend() { compose.onNodeWithTag("send").performClick() }

    // ---- what Send does changes by itself: not under a finger on its way ----

    /** Accepted with nothing chosen, "When it's done" becomes "Add now": the words don't go into the task with that tap. */
    @Test fun theClockGoesAsTheTaskIsAccepted() {
        chat(); local.runRepliesHeld = true; type("Move the photos"); send(); until { live() != null }; idle(); type("Then the logs"); assertTrue(clock()); compose.mainClock.autoAdvance = false
        local.runRepliesHeld = false; soonAfter(there = { !clock() }) { tapSend() }; settle(); assertEquals(0, posts("/steer")); assertEquals("Then the logs", box()); assertEquals("Add now", chosenChip())
        send(); until { local.steers.isNotEmpty() }; assertEquals("a moment later it does what it says", listOf("Then the logs"), local.steers.toList())
    }
    /** The task it was to wait for never went: the clock goes, and the same tap starts nothing. */
    @Test fun theClockGoesAsTheTaskFailsToGo() {
        chat(); local.runRepliesHeld = true; type("Move the photos"); send(); until { live() != null }; idle(); type("Then the logs"); pick("If it succeeds"); compose.mainClock.autoAdvance = false; val before = local.runs.size
        local.reachable = false; local.dropAllConnections(); soonAfter(there = { !clock() }) { local.reachable = true; local.runRepliesHeld = false; tapSend() }; settle(); assertEquals(before, local.runs.size); assertEquals("Then the logs", box()); assertFalse(hasTag("heldCard"))
    }
    /** With something waiting the next task follows at once: a second change ends the pause of the first no sooner. */
    @Test fun thePauseHoldsWhenTheNextTaskFollowsAtOnce() {
        val run = working(); type("Then the logs"); pick("When it's done"); send(); until { live()?.queued != null }; idle(); type("and the disks"); pick("Add to what's waiting"); assertTrue(clock())
        compose.mainClock.autoAdvance = false; run.finish(output = "Moved."); soonAfter(frames = 1, there = { live()?.let { it.userText == "Then the logs" && it.runId != null } == true && chosenChip() == "Add now" }) { tapSend() }
        settle(); assertEquals("and the disks", box()); assertEquals(0, posts("/steer")); assertNull(live()?.queued)
    }
    /** What stands in the row becomes something else (words were sent to wait from another screen): that tap chooses nothing. */
    @Test fun aChipThatTookAnothersPlaceWaitsAMoment() {
        working(); type("Then the logs"); val at = place("When it's done"); compose.mainClock.autoAdvance = false; h.queue(trackers().single(), "elsewhere")
        soonAfter(there = { "Add to what's waiting" in chips() }) { assertEquals(at.topLeft, place("Add to what's waiting").topLeft); compose.onNodeWithText("Add to what's waiting").performClick() }
        idle(); assertEquals("Add now", chosenChip()); pick("Add to what's waiting")
    }

    // ---- the words, their choice and their task ----

    /** The first one waits for a success that didn't come. A new message isn't under that rule, and doesn't wait with it. */
    @Test fun aNewMessageAfterAFailureIsntGluedToTheOneThatWaited() {
        val run = working(); type("Then restart nginx"); pick("If it succeeds"); send(); until { live()?.queued != null }; idle()
        local.messagesDelayMs = 3_000; run.finish("failed", error = "boom"); until { live() == null }; idle()
        type("Look at the other disk"); assertFalse("drawn as a new message", clock()); assertEquals(emptyList<String>(), chips()); send(); until { local.runs.size == 2 }; assertTrue(trackers().any { it.state.value.outcome != null && !it.state.value.synced }); local.messagesDelayMs = 0
        until { hasTag("heldCard") }; assertEquals("Then restart nginx", runBlocking { h.rawStore.held(chatKey("agent-0", sid)) }); assertEquals(listOf("Move the photos", "Look at the other disk"), local.runs.values.map { it.input }.sortedByDescending { it.length }.sortedBy { it != "Move the photos" })
    }
    /** Words that wait in the box until the last task is closed: tapped again the app says what they wait for, and they go once. */
    @Test fun whatWaitsForTheLastTaskToCloseSaysSo() {
        val says = ChatModel.SENDS_ONCE_CLOSED; val run = working(); type("first"); pick("If it succeeds"); send(); until { live()?.queued == "first" }; idle()
        local.messagesDelayMs = 4_000; run.finish(output = "", usage = null, transcript = emptyList()); until { live() == null }; idle()
        type("Look at the logs"); send(); idle(); assertEquals("Look at the logs", box()); assertFalse("an ordinary end is short", has(says)); send(); until { has(says) }; assertFalse(has("Nothing was sent")); local.messagesDelayMs = 0
        until { local.runs.size == 2 && box() == "" }; settle(); assertEquals(listOf("Look at the logs"), local.runs.values.map { it.input } - "Move the photos"); assertEquals("first", runBlocking { h.rawStore.held(chatKey("agent-0", sid)) })
    }
    /** WRITE-13: a picture pasted meanwhile would have changed what was sent, and nothing would go. */
    @Test fun noPictureIsPastedToWhatWaitsForTheLastTaskToClose() {
        val run = working(); type("first"); pick("If it succeeds"); send(); until { live()?.queued == "first" }; idle()
        local.messagesDelayMs = 4_000; run.finish(output = "", usage = null, transcript = emptyList()); until { live() == null }; idle(); type("Look at the logs"); send(); idle(); assertEquals("Look at the logs", box())
        val png = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(60, 40, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(); val u = android.net.Uri.parse("content://other.app/1")
        org.robolectric.Shadows.shadowOf(h.context.contentResolver).registerInputStreamSupplier(u) { png.inputStream() }
        h.context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData(android.content.ClipDescription("", arrayOf("image/png")), android.content.ClipData.Item(u)))
        fun paste() { compose.onNodeWithTag("composer").performSemanticsAction(SemanticsActions.PasteText); compose.waitForIdle() }
        paste(); until { said().isNotEmpty() || draft().files.isNotEmpty() }; assertEquals("no Undo is there", listOf(ONCE_CLOSED), said()); assertTrue("not attached", draft().files.isEmpty() && h.graph.importer.idle); assertEquals("Look at the logs", box()); local.messagesDelayMs = 0
        until { local.runs.size == 2 && box() == "" }; settle(); assertFalse(has("Nothing was sent")); assertEquals(listOf("Look at the logs"), local.runs.values.map { it.input } - "Move the photos")
        paste(); until { draft().files.size == 1 }
    }
    /** After a restart that can take as long as the agent is out of reach: said at once. */
    @Test fun afterARestartWhatWaitsSaysSoAtOnce() {
        val run = working(); type("first"); pick("If it succeeds"); send(); until { live()?.queued == "first" }; idle()
        run.status = "unknown"; run.streamGone = true; local.dropAllConnections(); until(20_000) { live()?.lost == true }; idle()
        type("Look at the logs"); send(); until { has(ChatModel.SENDS_ONCE_CLOSED) }
        until(20_000) { local.runs.size == 2 && box() == "" }; assertEquals("Look at the logs", local.latestRun().input); assertEquals("first", runBlocking { h.rawStore.held(chatKey("agent-0", sid)) })
    }
    /** The app has given up on closing that task: Send tapped again has it closed after all, and the words go once. */
    @Test fun sendTappedAgainClosesItAfterAll() {
        fun tries() = posts("/resolve-unknown")
        val run = working(); type("first"); pick("If it succeeds"); send(); until { live()?.queued == "first" }; idle(); local.closeRefused.set(1_000)
        run.status = "unknown"; run.streamGone = true; local.dropAllConnections(); until(20_000) { live()?.lost == true }; idle()
        type("Look at the logs"); send(); until { tries() >= 2 }; send(); until(30_000) { tries() == 20 }; settle(1_500); assertEquals("tapped while it tried: no more for that", 20, tries()); assertEquals("Look at the logs", box()); assertEquals(1, local.runs.size)
        local.closeRefused.set(0); send(); until(20_000) { local.runs.size == 2 && box() == "" }; settle(); assertEquals(21, tries()); assertEquals(listOf("Look at the logs"), local.runs.values.map { it.input } - "Move the photos"); assertEquals("first", runBlocking { h.rawStore.held(chatKey("agent-0", sid)) })
    }
    private fun picture(): android.net.Uri {
        val png = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(60, 40, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        return android.net.Uri.parse("content://other.app/${System.nanoTime()}").also { u -> org.robolectric.Shadows.shadowOf(h.context.contentResolver).registerInputStreamSupplier(u) { png.inputStream() } }
    }
    private fun pastePicture() {
        h.context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData(android.content.ClipDescription("", arrayOf("image/png")), android.content.ClipData.Item(picture())))
        compose.onNodeWithTag("composer").performSemanticsAction(SemanticsActions.PasteText); compose.waitForIdle()
    }
    private fun rewrite(words: String) { compose.onNodeWithTag("composer").performTextClearance(); if (words.isNotEmpty()) type(words); idle() }
    /** "Look at the logs" was sent and waits in the box for a task from before a restart, which the app can't close and has given up on. */
    private fun givenUp() {
        val run = working(); type("first"); pick("If it succeeds"); send(); until { live()?.queued == "first" }; idle(); local.closeRefused.set(1_000)
        run.status = "unknown"; run.streamGone = true; local.dropAllConnections(); until(20_000) { live()?.lost == true }; idle()
        type("Look at the logs"); send(); until(30_000) { posts("/resolve-unknown") == 20 }; settle(1_500); assertEquals("Look at the logs", box())
    }
    /** WRITE-13: nobody sends those words any more once the box is empty, or holds others. */
    @Test fun aBoxWithOtherWordsThanTheWaitingOnesTakesAPicture() {
        givenUp(); rewrite(""); pastePicture(); until { draft().files.size == 1 || said().isNotEmpty() }; assertEquals("emptied: ${said()}", 1, draft().files.size)
        compose.onNodeWithContentDescription("Remove Pasted picture").performClick(); until { draft().files.isEmpty() }; idle()
        type("Look at the disks"); pastePicture(); until { draft().files.size == 1 || said().isNotEmpty() }; assertEquals("written anew: ${said()}", 1, draft().files.size); assertEquals("Look at the disks", box()); assertEquals(1, local.runs.size)
    }
    private val ONCE_CLOSED = "Your message goes once the last task is closed. To attach something now, empty the box."
    private fun said() = listOf("Wait until your message has gone", "Your message hasn't gone yet", ONCE_CLOSED).filter(::has)
    /** With the same words still there it says what helps: Send again. Then they go, without the picture, and the next one is taken. */
    @Test fun givenUpItSaysToSendAgain() {
        givenUp(); pastePicture(); until { has("Your message hasn't gone yet. Tap Send again, or empty the box.") }; assertTrue(draft().files.isEmpty() && h.graph.importer.idle)
        local.closeRefused.set(0); send(); until(20_000) { local.runs.size == 2 && box() == "" }; settle(); assertEquals(listOf("Look at the logs"), local.runs.values.map { it.input } - "Move the photos"); assertTrue(local.latestRun().pictures.isEmpty())
        pastePicture(); until { draft().files.size == 1 }
    }
    /** It says "Keep this chat open": left and opened again, nobody sends those words but the owner. */
    @Test fun aChatThatWasLeftTakesAPicture() {
        givenUp(); compose.onNodeWithContentDescription("Back to chats").performClick(); idle(); openChat(); assertEquals("Look at the logs", box())
        pastePicture(); until { draft().files.size == 1 || said().isNotEmpty() }; assertEquals("${said()}", 1, draft().files.size); assertEquals("Look at the logs", box())
    }
    // ---- a file, by whatever way, while a sent message still waits in the box: it would change that message, and nothing would go

    /** A task from before a restart, with something behind it that goes only if it succeeds, and the agent out of reach: what is sent now waits for as long as that lasts. */
    private fun lostTask() {
        val run = working(); h.write { updateSettings { it.copy(attachNoted = setOf("agent-0")) } }; type("first"); pick("If it succeeds"); send(); until { live()?.queued == "first" }; idle()
        local.closeRefused.set(1_000); run.status = "unknown"; run.streamGone = true; local.dropAllConnections(); until(20_000) { live()?.lost == true }; idle()
    }
    private fun waits() { lostTask(); type("Look at the logs"); send(); idle(); assertEquals("Look at the logs", box()); assertEquals(1, local.runs.size) }
    /** The app has let go of that task: nothing more is asked for it, neither by the tries under way nor by a new one. */
    @Test fun aTaskThatIsLetGoIsNotClosedAnyMore() {
        fun tries() = posts("/resolve-unknown")
        waits(); until { tries() >= 2 }; val t = trackers().first { it.state.value.lost }; assertTrue(t.closes)
        compose.runOnUiThread { t.cancel() }; Quiet.pass(300); val had = tries(); assertTrue(had < 20)
        Quiet.pass(1_500); assertEquals("no request follows", had, tries()); assertFalse(t.closes)
        compose.runOnUiThread { t.closeRestarted() }; Quiet.pass(700); assertEquals("nor by asking again", had, tries()); assertFalse(t.closes)
    }
    private fun model() = h.graph.runs.shownBy(chatKey("agent-0", sid)).filterIsInstance<ChatModel>().first()
    /** The agent closes that task now: the message goes, once, as it was written and with nothing else. */
    private fun goes() {
        local.closeRefused.set(0); until(20_000) { local.runs.size == 2 && box() == "" }; settle(); assertFalse(has("Nothing was sent"))
        assertEquals(listOf("Look at the logs"), local.runs.values.map { it.input } - "Move the photos"); assertTrue(local.latestRun().pictures.isEmpty())
    }
    private fun refused(what: String) { until { said().isNotEmpty() || draft().files.isNotEmpty() || hasTag("attachStop") }; assertTrue(what, draft().files.isEmpty() && h.graph.importer.idle); assertEquals("Look at the logs", draft().text) }
    private fun plus() { compose.onNodeWithContentDescription("Attach").performClick(); idle() }

    @Test fun plusSaysToWaitWhileAMessageWaitsInTheBox() {
        waits(); plus(); assertFalse("nothing to choose from", has("From Saved")); refused("+"); goes()
        local.latestRun().finish(output = "They are fine."); until { hasTag("composer") && nodes(androidx.compose.ui.test.hasContentDescription("Attach")).isNotEmpty() }; idle(); idle(); plus(); assertTrue(has("From Saved"))
    }
    /** Out of reach that can take days: there is no Undo, and what helps is said, by whatever way. */
    @Test fun outOfReachItSaysToEmptyTheBox() {
        lostTask(); local.reachable = false; local.dropAllConnections(); type("Look at the logs"); send(); idle(); assertFalse(hasTag("undoSend"))
        plus(); assertEquals("+", listOf(ONCE_CLOSED), said()); assertFalse(has("tap Undo")); assertFalse(has("From Saved"))
        share("a caption"); tap(row); until { hasTag("notice") }; assertFalse(has("tap Undo")); assertTrue("share", nodes(hasTestTag("notice")).single().let { ONCE_CLOSED in allTexts(it) }); stays()
        compose.runOnUiThread { h.graph.shared.value = null }; idle(); rewrite(""); settle(4_000); plus(); assertTrue("empty, it takes one", has("From Saved")); assertEquals(emptyList<String>(), said()); assertEquals(1, local.runs.size)
    }
    /** Send was tapped as the picker opened. Files are still on the phone and are picked again: that is said. */
    @Test fun whatWasPickedBeforeSendDoesNotStopTheMessage() {
        waits(); compose.runOnUiThread { model().attach(listOf(picture())) }; refused("files"); assertTrue(has("Then pick it again.")); goes()
    }
    /** The camera's photo is nowhere else: in the box at once, and saved. The message has changed: it doesn't go by itself, and says so. */
    @Test fun theCamerasPhotoIsInTheBoxAtOnceAndSaved() {
        waits(); val f = photo(); compose.runOnUiThread { model().attachPhoto(f) }; settle(); assertEquals(listOf("photo.jpg"), draft().files.map { it.name }); assertEquals("Look at the logs", draft().text); assertFalse(f.exists())
        killed(); assertEquals("after a restart", listOf("photo.jpg"), draft().files.map { it.name }); assertEquals("Look at the logs", box()); assertEquals(1, local.runs.size)
    }
    @Test fun withThePhotoTheWaitingMessageDoesNotGoByItself() {
        waits(); val f = photo(); compose.runOnUiThread { model().attachPhoto(f) }; until { draft().files.size == 1 }
        local.closeRefused.set(0); if (live()?.lost == true) compose.runOnUiThread { trackers().first { it.state.value.lost }.closeRestarted() }
        until(20_000) { has("Nothing was sent: the box changed meanwhile.") }; assertEquals(1, local.runs.size); assertEquals(1, draft().files.size); assertEquals("Look at the logs", box())
    }
    /** As with any other file ([AttachSendTest.theAgentIsNotSwitchedFromUnderAFile]). */
    @Test fun thePhotoStaysWithTheAgentItWasTakenFor() {
        undoMs = 60_000; local.newSession("Web server").let { sid = it.id }; h = UiHarness("Homelab" to local, "Other" to local, timing = timing); show(); until { h.graph.agents.value.size == 2 }; undoOn(); h.write { updateSettings { it.copy(attachNoted = setOf("agent-0", "agent-1")) } }
        val m = ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", null); val f = photo(); val mine = app.talaria.data.Drafts.newChat("agent-0"); val theirs = app.talaria.data.Drafts.newChat("agent-1")
        compose.runOnUiThread { h.graph.drafts.setText(theirs, "for the other agent"); m.draft = "look"; m.send(); assertTrue(m.holding != null); m.attachPhoto(f); m.pickAgent("agent-1") }
        until { h.graph.importer.idle && (h.graph.drafts[mine].files + h.graph.drafts[theirs].files).isNotEmpty() }; assertEquals(emptyList<Any>(), h.graph.drafts[theirs].files); assertEquals(1, h.graph.drafts[mine].files.size)
    }
    /** "Empty the box", then the same words again, now with a picture: that is another message, and doesn't go once the task is closed. */
    @Test fun theSameWordsWithAPictureAreNotTheWaitingMessage() {
        givenUp(); rewrite(""); pastePicture(); until { draft().files.size == 1 && h.graph.importer.idle }; idle(); type("Look at the logs"); send(); idle() // sent before the reading is over, it says that instead
        assertFalse("not promised", has(ChatModel.SENDS_ONCE_CLOSED)); assertTrue(has(ChatModel.ATTACHED_AFTER_RESTART)); assertEquals(1, draft().files.size); assertEquals("Look at the logs", box()); assertEquals(1, local.runs.size)
    }
    /** Nor while the picture is still being read: the old message doesn't go without it. */
    @Test fun theSameWordsWithAPictureStillBeingReadNeither() {
        val gate = java.util.concurrent.CountDownLatch(1); val u = android.net.Uri.parse("content://other.app/slow")
        try {
            waits(); val real = picture(); val r = org.robolectric.Shadows.shadowOf(h.context.contentResolver); val bytes = h.context.contentResolver.openInputStream(real)!!.readBytes(); r.registerInputStreamSupplier(u) { gate.await(); bytes.inputStream() }
            rewrite(""); compose.runOnUiThread { model().attach(listOf(u)) }; until { model().attaching == 1 }; compose.onNodeWithTag("composer").performTextInput("Look at the logs"); compose.waitForIdle()
            local.closeRefused.set(0); compose.runOnUiThread { trackers().first { it.state.value.lost }.closeRestarted() }
            until(20_000) { local.runs.size == 2 || has("Nothing was sent: the box changed meanwhile.") }; settle(); assertEquals("not without it", 1, local.runs.size); assertEquals("Look at the logs", box())
        } finally { gate.countDown() }
        until { draft().files.size == 1 }; assertEquals("Look at the logs", box()); assertEquals(1, local.runs.size)
    }
    /** "Keep this chat open": left, it goes neither by itself nor behind the task that carries what waited before it. */
    @Test fun leftItDoesNotGoBehindTheNextTask() {
        waits(); val run = local.latestRun(); compose.onNodeWithContentDescription("Back to chats").performClick(); idle()
        run.finish(output = "Moved."); until(20_000) { local.runs.size == 2 }; settle(2_000); assertEquals("first", local.latestRun().input); assertNull(live()?.queued); assertEquals("Look at the logs", draft().text)
        local.latestRun().finish(output = "ok"); settle(3_000); assertEquals(2, local.runs.size); assertEquals("Look at the logs", draft().text)
    }
    private fun photo() = java.io.File(java.io.File(h.context.cacheDir, "camera").apply { mkdirs() }, "${System.nanoTime()}.jpg").apply { outputStream().use { android.graphics.Bitmap.createBitmap(60, 40, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) } }
    @Test fun fromSavedNothingIsAddedMeanwhileAndTheTicksStay() {
        lostTask(); var id: String? = null; val b = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(60, 40, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val t = Thread { runBlocking { h.graph.collected.addPhoto(b); id = h.graph.collected.load().single().id } }.apply { start() }; until { !t.isAlive }
        type("Look at the logs"); plus(); compose.onNodeWithText("From Saved").performSemanticsAction(SemanticsActions.OnClick); until { hasTag("collected-$id") }; idle(); tap("collected-$id"); until { hasTag("fromSavedAdd") }
        compose.runOnUiThread { model().send() }; idle(); tap("fromSavedAdd"); refused("Saved"); assertTrue("still there, still ticked", hasTag("fromSavedAdd"))
        local.closeRefused.set(0); until(20_000) { local.runs.size == 2 && draft().text == "" }; settle(); assertEquals("Look at the logs", local.latestRun().input); assertTrue(local.latestRun().pictures.isEmpty())
        tap("fromSavedAdd"); until { draft().files.size == 1 }
    }

    private fun share(words: String) { compose.runOnUiThread { h.graph.shared.value = app.talaria.SharedText(words, files = listOf(picture().toString())) }; until { hasTag(row) }; idle() }
    private val row get() = "share-chat-agent-0-$sid"
    private fun stays() { refused("share"); assertEquals("a caption", h.graph.shared.value?.text); compose.onNodeWithText("OK").performClick(); idle(); assertTrue(hasTag(row)) }
    /** Refused, all of it is still there to be shared: the words too. */
    @Test fun aSharedFileIsRefusedMeanwhileAndCanBeSharedAgain() {
        waits(); share("a caption"); tap(row); stays(); goes(); tap(row); until { draft().files.size == 1 }; assertEquals("a caption", draft().text); assertNull(h.graph.shared.value); assertEquals(2, local.runs.size)
    }
    @Test fun aSharedFileIsRefusedWhileSendWaitsForItsUndo() {
        undoMs = 60_000; chat(); h.write { updateSettings { it.copy(attachNoted = setOf("agent-0")) } }; undoOn(); type("Look at the logs"); send(); until { hasTag("undoSend") }
        share("a caption"); tap(row); assertTrue("${said()}", has("Wait until your message has gone, or tap Undo.")); stays(); assertTrue("it still waits", model().holding != null)
        compose.runOnUiThread { model().undoSend() }; idle(); tap(row); until { has("Add it to your draft?") }; compose.onNodeWithText("Add it").performClick(); until { draft().files.size == 1 }
        assertEquals("Look at the logs\n\na caption", draft().text); assertTrue(local.runs.isEmpty())
    }
    /** The agent's answer to the last addition comes when the next message is written: its choice stays. */
    @Test fun theAnswerToTheLastAdditionDoesntTakeTheNextOnesChoice() {
        working(); local.steerDelayMs = 2_500; type("Also the logs"); send(); until { box() == "" }
        type("Then restart nginx"); pick("If it succeeds"); assertTrue(clock()); assertTrue(local.steers.isEmpty()); until { has("Added to the current task") }; settle()
        assertEquals("Then restart nginx", box()); assertEquals("If it succeeds", chosenChip()); send(); until { live()?.queued == "Then restart nginx" }; assertTrue(live()!!.queuedIfOk)
    }
    /** Sent under a clock, with nothing chosen: the task is accepted during the wait for Undo, and the words still go after it. */
    @Test fun sentUnderAClockItGoesLaterAlsoAfterTheUndoWait() {
        chat(); undoOn(); local.runRepliesHeld = true; type("Move the photos"); send(); until { live() != null }; idle()
        type("Then restart nginx"); assertTrue(clock()); assertEquals("When it's done", sendSays()); send(); until { hasTag("undoSend") }
        local.runRepliesHeld = false; until { live()?.runId != null }; until { box() == "" && !hasTag("undoSend") }; settle()
        assertEquals("added now", emptyList<String>(), local.steers.toList()); assertEquals("Then restart nginx", live()?.queued)
    }
    /** A choice tapped while "Sending in N s" shows is what happens, whichever way it goes, and it isn't left for the next message. */
    @Test fun aChoiceTappedDuringTheUndoWaitCounts() {
        fun gone() { until { box() == "" && !hasTag("undoSend") }; settle() }
        undoMs = 4_000; working(); undoOn(); type("Then restart nginx"); send(); until { hasTag("undoSend") }
        pick("When it's done"); assertTrue("still waiting", hasTag("undoSend")); gone(); assertEquals("not added", emptyList<String>(), local.steers.toList()); assertEquals("Then restart nginx", live()?.queued)
        compose.onNodeWithContentDescription("Remove queued message").performClick(); until { live()?.queued == null }; idle()
        type("Also the logs"); assertEquals("Add now", chosenChip()); pick("If it succeeds"); send(); until { hasTag("undoSend") }; pick("Add now"); assertTrue(hasTag("undoSend")); gone(); assertEquals(listOf("Also the logs"), local.steers.toList()); assertNull(live()?.queued)
        type("and the disks"); assertEquals("Add now", chosenChip()); send(); until { hasTag("undoSend") }; pick("If it succeeds"); gone(); assertTrue(live()!!.queuedIfOk)
        type("Next words"); assertEquals("not for the next", "Add now", chosenChip()); assertFalse(clock())
    }
    /** The task is accepted while a message sent as "When it's done" waits for Undo: the row goes on saying what happens. */
    @Test fun theRowSaysWhatHappensDuringTheUndoWait() {
        undoMs = 4_000; chat(); undoOn(); local.runRepliesHeld = true; type("Move the photos"); send(); until { live() != null }; idle(); type("Then the logs"); send(); until { hasTag("undoSend") }
        local.runRepliesHeld = false; until { canAddNow() }; idle(); assertTrue(hasTag("undoSend")); assertEquals("When it's done", chosenChip()); tap("undoSend"); assertEquals("Then the logs", box()); assertEquals("nothing was chosen", "Add now", chosenChip())
    }
    /** The next task asks something, and the screen hasn't drawn it yet: "Add now" was for the one before, and nothing goes past an approval. */
    @Test fun nothingGoesPastAnApprovalTheScreenHasntSeen() {
        val run = working(); type("and the disks"); local.onRunStarted = { it.approval("a1", "sudo reboot", "Reboot.") }
        late(change = { h.queue(trackers().last { it.state.value.outcome == null }, "third"); run.finish(output = "Moved.") }) { live()?.let { it.userText == "third" && it.approval != null } == true }
        until { has("Answer Homelab first. Your words are kept.") }; settle(); assertEquals(0, posts("/steer")); assertEquals("and the disks", box()); assertNull(live()?.queued)
    }
    /** A command of the app's own has nothing to choose, and its Send no clock. */
    @Test fun notForACommand() {
        working(); type("Then the logs"); pick("When it's done"); compose.onNodeWithTag("composer").performTextClearance(); type("/retry"); assertEquals(emptyList<String>(), chips()); assertFalse(clock()); assertNull(sendSays())
        type(" it once more"); assertEquals("words after it make it a message", three, chips())
    }

    // ---- the choice is never for another message ----

    @Test fun wordsTakenOutTakeTheChoiceAlong() {
        working(); type("Then the logs"); pick("If it succeeds"); compose.onNodeWithTag("composer").performTextClearance(); idle(); type("Stop that"); assertEquals("Add now", chosenChip()); assertFalse(clock())
    }
    /** The task ends between the choice and the tap: the clock goes, and Send waits a moment, as it would start a new task now. */
    @Test fun theTaskEndsBeforeTheTap() {
        val run = working(); type("Then the logs"); pick("If it succeeds"); compose.mainClock.autoAdvance = false
        run.finish("failed", error = "boom"); val end = System.currentTimeMillis() + 10_000
        while (clock() && System.currentTimeMillis() < end) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame(); Thread.sleep(3) }
        assertFalse(clock()); compose.onNodeWithTag("send").performClick(); compose.mainClock.advanceTimeByFrame(); assertEquals("not under a finger on its way", "Then the logs", box())
        compose.mainClock.autoAdvance = true; settle(); assertEquals(1, local.runs.size); assertFalse(hasTag("heldCard"))
        send(); until { local.runs.size == 2 }; assertEquals("Then the logs", local.latestRun().input); until { live()?.runId != null }; idle()
        type("And this"); assertEquals("nor for the next task", "Add now", chosenChip())
    }
    /** Tapped as it was drawn, a frame after the task failed: it was only to go if that succeeded. */
    @Test fun tappedAsTheTaskFailsItIsKeptBack() {
        val run = working(); type("Then the logs"); pick("If it succeeds")
        late(change = { run.finish("failed", error = "boom") }) { live() == null }
        until { hasTag("heldCard") }; settle(); assertEquals(1, local.runs.size); assertEquals("", box())
    }
    /** What waited goes on as a task of its own: the choice made for the one before isn't for it, and what was tapped as "later" is never put into it. */
    @Test fun theNextTaskDoesNotInheritIt() {
        val run = working(); type("Then the logs"); pick("When it's done"); send(); until { live()?.queued != null }; idle()
        type("and the disks"); pick("Add to what's waiting"); run.finish(output = "Moved."); until { local.runs.size == 2 && live()?.let { it.userText == "Then the logs" && it.runId != null } == true }; idle()
        assertEquals("and the disks", box()); assertEquals("Add now", chosenChip()); assertFalse(clock())
        pick("When it's done"); val second = local.latestRun(); late(change = { h.queue(trackers().last { it.state.value.outcome == null }, "third"); second.finish(output = "Read.") }) { live()?.let { it.userText == "third" } == true }
        try { until { live()?.queued == "and the disks" } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("box ${box()}, added ${local.steers}, runs ${local.runs.values.map { it.input }}, tasks ${trackers().map { t -> t.state.value.let { listOf(it.userText, it.runId, it.outcome, it.queued) } }}", e) }
        settle(); assertEquals(0, posts("/steer"))
    }
    /** The same with "Add now": what waited is the chat's next task, though the screen hasn't drawn it yet. Never two tasks side by side. */
    @Test fun whatIsTappedAsTheNextTaskTakesOverStartsNoSecondOne() {
        val run = working(); type("and the disks"); assertEquals("Add now", chosenChip())
        late(change = { h.queue(trackers().last { it.state.value.outcome == null }, "third"); run.finish(output = "Moved.") }) { live()?.let { it.userText == "third" } == true }
        until { live()?.queued == "and the disks" || local.steers.toList() == listOf("and the disks") }; settle(); assertEquals(2, local.runs.size); assertEquals("", box())
    }
    /** "Send again" and /retry have their own way: what is chosen for the box isn't for them, and stays for the box. */
    @Test fun wordsFromElsewhereDontTakeIt() {
        working(); val m = ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", SessionDto(sid)); until { m.activeRun(trackers()) != null }
        compose.runOnUiThread { m.draft = "Then the logs"; m.mode = ComposeMode.IfOk; m.resend("Again") }; until { local.steers.isNotEmpty() }; assertEquals(listOf("Again"), local.steers.toList())
        assertEquals(ComposeMode.IfOk, m.mode); assertEquals("Then the logs", m.draft)
    }
    /** Another screen of the chat, and the app started again: "Add now", with the words where they were. */
    @Test fun leavingTheChatOrTheAppForgetsIt() {
        working(); type("Then the logs"); pick("If it succeeds"); assertTrue(clock())
        until { runBlocking { h.rawStore.drafts() }[chatKey("agent-0", sid)]?.text == "Then the logs" }
        killed(); until { live()?.runId != null && chips().isNotEmpty() }; assertEquals("Then the logs", box()); assertEquals("Add now", chosenChip()); assertFalse(clock())
    }
    /** Undo: taken back, it is chosen still, for the words that are still there. */
    @Test fun undoKeepsWhatWasChosen() {
        working(); undoOn(); type("Then the logs"); pick("If it succeeds"); send(); until { hasTag("undoSend") }; tap("undoSend"); assertEquals("Then the logs", box()); assertEquals("If it succeeds", chosenChip()); assertTrue(clock())
    }

    // ---- 1.12.4 ----

    /** What 1.12.4 wrote down: a message queued "Only if successful" is there, and keeps its rule. */
    @Test fun aMessageQueuedBefore1125KeepsItsRule() {
        for ((rule, words) in listOf(true to "If it succeeds", false to "When it's done")) {
            val s = Json { ignoreUnknownKeys = true }.decodeFromString<ActiveRun>("""{"runId":"r1","sessionId":"s1","agentId":"agent-0","userText":"go","localId":"l1","queued":"Then the logs","queuedIfOk":$rule,"queuedChoice":{"model":"m","provider":"p","effort":"high"},"posted":true}""")
            assertEquals("Then the logs", s.queued); assertEquals(rule, s.queuedIfOk); assertEquals("high", s.queuedChoice?.effort); assertEquals(words, app.talaria.ui.chat.queuedWords(s.queuedIfOk))
        }
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun theRowFitsASmallPhoneWithHugeText() {
        working(2f); type("Then the logs"); val root = nodes(androidx.compose.ui.test.isRoot()).first().boundsInRoot
        for (c in three) { compose.onNodeWithText(c).assertHeightIsAtLeast(48.dp); val b = compose.onNodeWithText(c).fetchSemanticsNode().boundsInRoot; assertTrue("$c $b", b.left >= 0 && b.right <= root.right && b.bottom <= compose.onNodeWithTag("composerContainer").fetchSemanticsNode().boundsInRoot.top + 1) }
    }

    /** After an ordinary end nothing said to keep the chat open: left meanwhile, the message goes behind the next task as ever. */
    @Test fun leftAfterAnOrdinaryEndItStillGoes() {
        val run = working(); type("first"); pick("If it succeeds"); send(); until { live()?.queued == "first" }; idle()
        local.messagesDelayMs = 4_000; run.finish(output = "Moved."); until { live() == null }; idle(); type("Look at the logs"); send(); idle()
        assertFalse(has(ChatModel.SENDS_ONCE_CLOSED))
        compose.onNodeWithContentDescription("Back to chats").performClick(); compose.waitForIdle(); local.messagesDelayMs = 0
        until(20_000) { live()?.queued == "Look at the logs" }; assertEquals("", draft().text)
    }
}
