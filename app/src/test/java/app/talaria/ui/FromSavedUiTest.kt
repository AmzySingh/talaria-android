package app.talaria.ui

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.Share
import app.talaria.SharedText
import app.talaria.attach.Attached
import app.talaria.attach.Limits
import app.talaria.chat.Playbook
import app.talaria.data.BoardPin
import app.talaria.data.Collected
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.send
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** 1.12.1 (#195, KEEP-6): "+" in a chat, then "From Saved": what is ticked goes in the box and is attached. Nothing is ever sent from there. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class FromSavedUiTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun settle(ms: Long = 200) { compose.mainClock.advanceTimeBy(800); val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end }; compose.waitForIdle() }
    private fun tapTag(t: String) { compose.onNodeWithTag(t).performClick(); settle(100) }
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; settle(100) }
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    private fun picture(): ByteArray = ByteArrayOutputStream().also { Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    private fun posts() = (local.requests + cloud.requests).count { it.method == "POST" }
    private val new = Drafts.newChat("agent-0")
    private fun box(key: String = new) = h.graph.drafts[key]

    private fun app(fontScale: Float = 1f, wrapCipher: (app.talaria.data.SecretCipher) -> app.talaria.data.SecretCipher = { it }) {
        h = UiHarness("Local" to local, "Cloud" to cloud, wrapCipher = wrapCipher)
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } }
        }
        until { hasTag("newChat") }; settle()
    }
    private fun note(text: String): String = apart { h.graph.collected.addNote(text); h.graph.collected.load().last().id }
    private fun photo(): String = apart { h.graph.collected.addPhoto(picture()); h.graph.collected.load().last().id }
    private fun answer(agent: String, text: String, ageDays: Int = 0) = BoardPin(board = "Home", sessionId = "s1", turn = "t", text = text, savedAtMs = System.currentTimeMillis() - ageDays * BoardPin.DAY_MS - 60_000).also { p -> apart { h.graph.pins.save(agent, p) } }
    private fun question(id: String, agent: String, name: String, first: String = "Why is ") =
        apart { h.graph.store.savePlaybook(Playbook(id, agent, name, listOf(Playbook.Part(first), Playbook.Part("Plex", "Service", listOf("Plex", "Immich")), Playbook.Part(" slow?")))) }
    private fun newChat() { compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; settle() }
    private fun fromSaved() {
        compose.onNodeWithContentDescription("Attach").performClick(); until { has("From Saved") }; settle()
        compose.onNodeWithText("From Saved").performScrollTo().performClick(); until { hasTag("fromSaved") }; settle()
    }
    private fun tab(name: String) = tapTag("savedTab-$name")
    private fun ticked(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On

    /** The picture: its words, its three tabs, ticks from two of them, "Add 2 to this chat"; both in the box, in order, below what was typed. */
    @Test fun whatIsTickedGoesInTheBoxBelowWhatWasTypedAndNothingIsSent() {
        app(); val n = note("Which fan fits?"); val other = note("milk"); val a = answer("agent-1", "Port list for web-1\n\n22 is SSH.")
        newChat(); compose.onNodeWithTag("composer").performTextInput("Look at this:"); settle()
        compose.onNodeWithContentDescription("Attach").performClick(); until { has("From Saved") }; settle()
        for (line in listOf("Photos", "Camera", "File (PDF, document or text)", "From Saved")) assertTrue(line, has(line))
        compose.onNodeWithText("From Saved").performClick(); until { hasTag("fromSaved") }; settle()
        assertTrue(has("Add from Saved")); assertFalse("nothing ticked, nothing to add", hasTag("fromSavedAdd"))
        until { compose.onNodeWithTag("savedTab-Answers").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().size == 2 }
        tapTag("collected-$n"); compose.onNodeWithTag("fromSavedAdd").assertTextEquals("Add 1 to this chat").assertHeightIsAtLeast(48.dp)
        tab("Answers"); until { hasTag("fromSaved-${a.id}") }; tapTag("fromSaved-${a.id}"); compose.onNodeWithTag("fromSavedAdd").assertTextEquals("Add 2 to this chat")
        assertEquals("said as a tick box", Role.Checkbox, compose.onNodeWithTag("fromSaved-${a.id}").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        tab("Notes"); assertTrue("still ticked", ticked("collected-$n")); assertFalse(ticked("collected-$other"))
        tapTag("fromSavedAdd"); until { !hasTag("fromSaved") }; settle(400)
        assertEquals("Look at this:\n\nWhich fan fits?\n\nPort list for web-1\n\n22 is SSH.", box().text)
        assertEquals("nothing is sent: the owner sends it", 0, posts())
        assertEquals("all of it is still in Saved", 2 to 1, h.graph.collected.items.value!!.size to apart { h.graph.pins.cards("agent-1") }.size)
        // Next time nothing is ticked from before.
        fromSaved(); assertFalse(hasTag("fromSavedAdd")); assertFalse(ticked("collected-$n")); back(); assertFalse(hasTag("fromSaved")); assertTrue(hasTag("composer"))
    }

    /** In a chat there is already, not only a new one: its own box. A photo is attached there, made small and encrypted like any other. */
    @Test fun aPhotoIsAttachedToTheChatItIsOpenIn() {
        val s = with(local) { newSession("Media").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Plex is fine.")) } }
        app(); val p = photo(); val n = note("the back of it")
        compose.onNodeWithText("Media").performClick(); until { has("Plex is fine.") }; settle()
        fromSaved(); tapTag("collected-$p"); tapTag("collected-$n"); tapTag("fromSavedAdd")
        val key = chatKey("agent-0", s.id); until { box(key).files.size == 1 && h.graph.importer.busy(key) == 0 }; settle()
        assertEquals("the back of it", box(key).text); assertEquals(Attached.Kind.Picture, box(key).files.single().kind); assertTrue(box(key).files.single().bytes in 1..Limits.PICTURE_BYTES)
        assertTrue("no other box", box().isEmpty); assertEquals(0, posts())
    }

    /** Two taps before the screen is drawn again add it once. */
    @Test fun addTappedTwiceAddsOnce() {
        app(); val n = note("only once"); val p = photo(); newChat(); fromSaved(); tapTag("collected-$n"); tapTag("collected-$p")
        twoTapsAtOnce(compose.onNodeWithTag("fromSavedAdd")); until { box().files.isNotEmpty() && h.graph.importer.busy(new) == 0 }; settle(500)
        assertEquals("only once", box().text); assertEquals(1, box().files.size)
    }

    /** Past a message's limits: said, and it stays unticked; what was ticked stays. Never cut. */
    @Test fun whatDoesNotFitIsSaidAndStaysUnticked() {
        app(); val long = note("x".repeat(Collected.MAX_TEXT - 10)); val n = note("a dozen more letters"); val p = photo()
        compose.runOnUiThread { h.graph.drafts.update(new) { d -> d.copy(files = List(Limits.PICTURES) { Attached("f$it", "f$it.jpg", Attached.Kind.Picture, 1_000) }) } }
        newChat(); fromSaved(); tapTag("collected-$long"); assertTrue(ticked("collected-$long"))
        tapTag("collected-$n"); assertTrue(has("That's too much text for one message.")); assertFalse(ticked("collected-$n")); assertTrue(ticked("collected-$long"))
        compose.onNodeWithTag("fromSavedAdd").assertTextEquals("Add 1 to this chat"); settle(2500)
        tapTag("collected-$p"); until { has("At most 10 pictures fit in one message.") }; assertFalse("ten are attached already", ticked("collected-$p"))
        tapTag("fromSavedAdd"); until { !hasTag("fromSaved") }; assertEquals("whole", Collected.MAX_TEXT - 10, box().text.length); assertEquals(Limits.PICTURES, box().files.size)
    }

    // ---- review r1 ----

    private fun at(o: androidx.compose.ui.geometry.Offset) { compose.onRoot().performTouchInput { click(o) }; settle(800) }
    private fun b(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    /** BLOCKER: a tap that misses "Add 1 to this chat" by a hair fell through to Send under it. Nothing of the chat is there for a screen reader either. */
    @Test fun aTapBesideAddNeverSends() {
        app(); val n = note("fan"); newChat(); compose.onNodeWithTag("composer").performTextInput("not yet"); settle()
        val send = b("send"); fromSaved(); tapTag("collected-$n"); val add = b("fromSavedAdd"); assertTrue("Send is under it: $send, $add", send.top < add.top && send.center.x < add.right)
        for (t in listOf("send", "composer", "picker")) assertTrue("$t isn't read out", compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isEmpty())
        for (y in listOf(add.top - 1f, add.top - 8f)) at(androidx.compose.ui.geometry.Offset(send.center.x, y))
        assertEquals("nothing may be sent from here", 0, posts()); assertEquals("not yet", box().text); assertTrue(hasTag("fromSaved") && ticked("collected-$n"))
    }
    private fun attach() = compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Attach")).fetchSemanticsNodes().isNotEmpty()
    /** The same with a task working: Stop is under it. While one runs there is no way in here (1.12.5, Stop stands where + was), but one can begin behind the open sheet. */
    @Test fun aTapBesideAddNeverStopsATask() {
        app(); val n = note("fan"); newChat(); compose.onNodeWithTag("composer").performTextInput("go"); settle(); tapTag("send"); until { local.runs.isNotEmpty() && hasTag("stop") }; settle()
        val stop = b("stop"); assertFalse("no way in while a task runs", attach()); val first = local.latestRun(); first.finish("completed", output = "Done."); until { attach() }; settle()
        fromSaved(); tapTag("collected-$n"); val add = b("fromSavedAdd"); assertTrue("Stop is under it: $stop, $add", stop.top < add.top)
        h.graph.runs.send(h.graph.agents.value.first { it.name == "Local" }, first.sessionId, "and now", app.talaria.run.ModelChoice(null, null, null)); until { local.runs.size == 2 }; settle(); val before = posts()
        at(androidx.compose.ui.geometry.Offset(stop.center.x, add.top - 8f)); assertEquals(before, posts()); assertFalse(local.requests.any { "stop" in it.path }); assertTrue(hasTag("fromSaved"))
        back(); until { hasTag("stop") } // it was there all the time
    }
    /** Nor do the titles of this list and of a question's form open the picker under them. */
    @Test fun aTapOnATitleOpensNothing() {
        app(); val n = note("fan"); question("q1", "agent-0", "Slow service"); newChat(); val picker = b("picker").center; fromSaved(); tapTag("collected-$n"); at(picker)
        assertTrue("still there", hasTag("fromSaved") && ticked("collected-$n")); tab("Questions"); until { hasTag("savedQuestion-q1") }; tapTag("savedQuestion-q1"); until { hasTag("playbook") }; settle()
        at(picker); assertTrue("the form too", hasTag("playbook"))
    }

    /** What is in the box counts: said, unticked, and what was typed is never cut. A question that doesn't fit stays on its form, as it was filled in. */
    @Test fun whatIsInTheBoxCounts() {
        app(); val n = note("twenty letters, about"); question("q1", "agent-0", "Slow service"); val typed = "x".repeat(Share.MAX - 10)
        compose.runOnUiThread { h.graph.drafts.setText(new, typed) }; newChat(); fromSaved(); tapTag("collected-$n")
        assertTrue(has("That's too much text for one message, with what is in the box.")); assertFalse(ticked("collected-$n")); assertFalse(hasTag("fromSavedAdd")); compose.mainClock.advanceTimeBy(5_000)
        tab("Questions"); until { hasTag("savedQuestion-q1") }; tapTag("savedQuestion-q1"); until { hasTag("playbook") }; settle(); compose.onNodeWithTag("reviewRequest").performScrollTo().performClick(); settle()
        assertTrue(has("That's too much text for one message, with what is in the box.")); assertTrue("still on its form", hasTag("playbook")); assertEquals(typed, box().text)
        // Ticked, then the box filled meanwhile (a message put back in it): not added, and not called ticked.
        back(); compose.mainClock.advanceTimeBy(5_000); compose.runOnUiThread { h.graph.drafts.setText(new, "") }; settle(); tab("Notes"); tapTag("collected-$n"); compose.runOnUiThread { h.graph.drafts.setText(new, typed) }; settle(); tapTag("fromSavedAdd")
        assertTrue(hasTag("fromSaved")); assertFalse(ticked("collected-$n")); assertTrue(has("with what is in the box.")); assertFalse("nothing is ticked any more", has("still ticked")); assertEquals(typed, box().text)
    }

    /** Back from a question's form, the answers are read again: until they are, a ticked one isn't dropped, by Add or by another tick. */
    @Test fun answersStillBeingReadStayTicked() {
        val gate = java.util.concurrent.atomic.AtomicReference(java.util.concurrent.CountDownLatch(0))
        app { inner -> object : app.talaria.data.SecretCipher { override fun encrypt(plain: String) = inner.encrypt(plain); override fun decrypt(blob: String): String? { gate.get().await(20, java.util.concurrent.TimeUnit.SECONDS); return inner.decrypt(blob) } } }
        val n = note("stays"); val m = note("later"); val a = answer("agent-1", "Port list"); question("q1", "agent-0", "Slow service"); newChat(); fromSaved(); tapTag("collected-$n")
        tab("Answers"); until { hasTag("fromSaved-${a.id}") }; tapTag("fromSaved-${a.id}"); tab("Questions"); until { hasTag("savedQuestion-q1") }; tapTag("savedQuestion-q1"); until { hasTag("playbook") }; settle()
        gate.set(java.util.concurrent.CountDownLatch(1))
        try {
            back(); until { hasTag("fromSaved") }; settle(); tab("Notes"); tapTag("collected-$m"); compose.onNodeWithTag("fromSavedAdd").assertTextEquals("Add 3 to this chat").performClick(); settle(); assertTrue("not half of it", box().text.isEmpty() && hasTag("fromSaved"))
        } finally { gate.get().countDown() }
        tab("Answers"); until { hasTag("fromSaved-${a.id}") }; settle(); assertTrue(ticked("fromSaved-${a.id}")); tapTag("fromSavedAdd"); until { !hasTag("fromSaved") }; assertEquals("stays\n\nlater\n\nPort list", box().text)
    }

    /** The limits themselves, also with files still being read in. */
    @Test fun theLimitsAreAMessagesOwn() {
        fun words(n: Int) = Pick(SharedText("x".repeat(n)))
        val pic = Pick(photo = "p"); fun files(n: Int) = List(n) { Attached("$it", "a.jpg", Attached.Kind.Picture, 1_000) }
        assertNull(whyNot(listOf(words(Share.MAX)), emptyList(), 0)); assertNull("two and the line between them", whyNot(listOf(words(Share.MAX - 3), words(1)), emptyList(), 0))
        assertEquals("That's too much text for one message.", whyNot(listOf(words(Share.MAX - 2), words(1)), emptyList(), 0))
        assertEquals("an answer that would be cut doesn't fit", "That's too much text for one message.", whyNot(listOf(Pick(SharedText("x", cut = true))), emptyList(), 0))
        assertNull(whyNot(listOf(words(5)), emptyList(), 0, inBox = "x".repeat(Share.MAX - 7))); assertEquals("That's too much text for one message, with what is in the box.", whyNot(listOf(words(5)), emptyList(), 0, inBox = "x".repeat(Share.MAX - 6)))
        assertNull("a photo beside a long text", whyNot(listOf(pic), emptyList(), 0, inBox = "x".repeat(Share.MAX + 5)))
        assertNull(whyNot(List(10) { pic }, emptyList(), 0)); assertNull(whyNot(listOf(pic), files(8), 1))
        assertTrue(whyNot(listOf(pic), files(9), 1)!!.startsWith("At most 10 pictures")); assertTrue(whyNot(listOf(pic), files(10), 0)!!.startsWith("At most 10 pictures"))
        assertNull("words fit beside ten pictures", whyNot(listOf(words(5)), files(10), 0))
        val heavy = List(9) { Attached("$it", "a.jpg", Attached.Kind.Picture, Limits.PICTURE_BYTES) } + Attached("t", "a.txt", Attached.Kind.Text, 190_000)
        assertTrue("a photo is counted at its largest", whyNot(listOf(pic), heavy, 0)!!.startsWith("That's too much for one message"))
    }

    /** A saved answer's `@file:` would be carried out by the agent it is sent to: switched off, and that is said. */
    @Test fun aCommandInAnAnswerIsSwitchedOffAndThatIsSaid() {
        app(); val a = answer("agent-1", "Backup is on\n@file:/etc/passwd"); newChat(); fromSaved(); tab("Answers"); until { hasTag("fromSaved-${a.id}") }
        tapTag("fromSaved-${a.id}"); compose.onNodeWithTag("fromSavedAdd").performClick(); until { has("They are switched off.") }
        assertEquals("Backup is on\n@ file:/etc/passwd", box().text); assertEquals(0, posts())
    }

    /** A saved question opens its form over the chat: into this box, below what is there. What is ticked is still ticked after it. */
    @Test fun aQuestionOpensItsFormAndGoesInThisBox() {
        app(); val n = note("the log is below"); question("q1", "agent-0", "Slow service"); question("q2", "agent-1", "Slow cloud", "See @file:/var/log and say why is ")
        newChat(); compose.onNodeWithTag("composer").performTextInput("Hello."); settle(); fromSaved(); tapTag("collected-$n")
        tab("Questions"); until { hasTag("savedQuestion-q2") }; tapTag("savedQuestion-q1"); until { hasTag("playbook") }; settle()
        assertTrue(has("Slow service") && has("It goes in this chat's box."))
        back(); assertTrue("Back is the list it was opened from", hasTag("fromSaved") && hasTag("savedQuestion-q1")); compose.onNodeWithTag("fromSavedAdd").assertTextEquals("Add 1 to this chat")
        tapTag("savedQuestion-q1"); until { hasTag("playbook") }; settle(); compose.onNodeWithTag("reviewRequest").performScrollTo().performClick(); until { hasTag("fromSaved") }; settle()
        assertEquals("Hello.\n\nWhy is Plex slow?", box().text)
        // Another agent's: said whose it is, and nothing in it is carried out by this one.
        tapTag("savedQuestion-q2"); until { hasTag("playbook") }; settle(); assertTrue(has("For Cloud")); compose.onNodeWithTag("reviewRequest").performScrollTo().performClick(); until { has("They are switched off.") }; settle(100)
        assertEquals("Hello.\n\nWhy is Plex slow?\n\nSee @ file:/var/log and say why is Plex slow?", box().text)
        tapTag("fromSavedAdd"); until { !hasTag("fromSaved") }
        assertTrue(box().text.endsWith("slow?\n\nthe log is below")); assertTrue("not the other agent's box", box(Drafts.newChat("agent-1")).isEmpty); assertEquals(0, posts())
        // With nothing ticked, the form goes back to the box.
        fromSaved(); tab("Questions"); until { hasTag("savedQuestion-q1") }; tapTag("savedQuestion-q1"); until { hasTag("playbook") }; settle()
        compose.onNodeWithTag("reviewRequest").performScrollTo().performClick(); until { !hasTag("playbook") }; settle(); assertFalse(hasTag("fromSaved"))
    }

    /** One that goes meanwhile (its week ended, or removed) is no longer ticked, and never half added. */
    @Test fun whatHasGoneIsNotAdded() {
        app(); val gone = note("gone"); val a = answer("agent-0", "Backup is on the blue drive."); val n = note("stays"); newChat(); fromSaved()
        tapTag("collected-$gone"); tapTag("collected-$n"); tab("Answers"); until { hasTag("fromSaved-${a.id}") }; tapTag("fromSaved-${a.id}"); compose.onNodeWithTag("fromSavedAdd").assertTextEquals("Add 3 to this chat")
        apart { h.graph.collected.remove(setOf(gone)); h.graph.pins.remove("agent-0", a.id) }
        until { compose.onAllNodes(hasText("Add 1 to this chat")).fetchSemanticsNodes().isNotEmpty() }; settle(); assertTrue(has("No saved answers yet."))
        tapTag("fromSavedAdd"); until { !hasTag("fromSaved") }; assertEquals("stays", box().text)
    }

    /** Behind the app lock nothing of it shows, and Back closes nothing; nothing of the chat below is read out while it is open. */
    @Test fun itCoversTheChatAndTheAppLockCoversIt() {
        val s = with(local) { newSession("Media").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Plex is fine.")) } }; assertTrue(s.id.isNotEmpty())
        app(); val n = note("the router's code"); compose.onNodeWithText("Media").performClick(); until { has("Plex is fine.") }; settle(); fromSaved(); tapTag("collected-$n")
        assertFalse("covered", has("Plex is fine."))
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle()
        assertFalse(has("the router's code") || has("Add from Saved")); back(); compose.runOnUiThread { h.graph.lock.unlocked() }; settle()
        assertTrue(hasTag("fromSaved") && ticked("collected-$n")); compose.onNode(hasContentDescription("Back to the chat")).performClick(); settle()
        assertTrue(has("Plex is fine.") && !hasTag("fromSaved")); assertTrue("Back adds nothing", box(chatKey("agent-0", s.id)).isEmpty)
    }

    /** Nothing saved yet: each tab says how to fill it. It opens on the tab Saved was last on, and doesn't change that. */
    @Test fun emptyTabsAndTheTabItOpensOn() {
        app(); h.graph.savedTab = SavedTab.Answers; newChat(); fromSaved(); chosen(compose.onNodeWithTag("savedTab-Answers"), true); until { has("tap More, then Save answer") }
        tab("Questions"); until { has("tap More, then Save this question") }; tab("Notes"); until { has("No notes yet.") }; assertFalse("no capture here", hasTag("captureNote"))
        assertEquals(SavedTab.Answers, h.graph.savedTab); assertFalse(hasTag("fromSavedAdd"))
    }

    private fun allReachable() {
        val n = note("The code for the router in the cellar"); val a = answer("agent-0", "Backup is on the blue drive. " + "More of it. ".repeat(80)); question("q1", "agent-0", "Slow service")
        newChat(); fromSaved(); val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        fun inView(tag: String) { val b = compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot; assertTrue("$tag $b in $screen", b.height > 40 && b.left >= 0 && b.right <= screen.right && b.bottom <= screen.bottom) }
        fun reach(tag: String) { compose.onNodeWithTag("fromSavedList").performScrollToNode(hasTestTag(tag)); settle(50) }
        fun open(name: String) { if (!hasTag("savedTab-$name")) reach("savedTab-$name"); inView("savedTab-$name"); tab(name); settle() }
        reach("collected-$n"); inView("collected-$n"); tapTag("collected-$n"); inView("fromSavedAdd")
        open("Answers"); until { h.graph.collected.items.value != null }; reach("fromSaved-${a.id}"); tapTag("fromSaved-${a.id}"); inView("fromSavedAdd"); compose.onNodeWithTag("fromSavedAdd").assertTextEquals("Add 2 to this chat")
        open("Questions"); reach("savedQuestion-q1"); inView("savedQuestion-q1"); open("Notes")
        tapTag("fromSavedAdd"); until { !hasTag("fromSaved") }; assertTrue(box().text.startsWith("The code for the router in the cellar\n\nBackup"))
    }
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun aSmallPhoneWithLargeText() { app(fontScale = 2f); allReachable() }
    @Test @Config(qualifiers = "w740dp-h360dp-land-xhdpi") fun sideways() { app(); allReachable() }
}
