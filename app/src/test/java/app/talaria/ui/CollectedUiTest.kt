package app.talaria.ui

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onRoot
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.launch

/** 1.11.1 (#118): the Pocket inbox: capture without an agent, keep for later, then one request into a chat's box, never sent. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class CollectedUiTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun tapTag(t: String) { compose.onNodeWithTag(t).performClick(); idle() }
    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end } }
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    private fun kept() = h.graph.collected.items.value.orEmpty()
    private fun picture(): ByteArray = ByteArrayOutputStream().also { Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    private fun app() {
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }; idle()
    }
    private fun posts() = local.requests.count { it.method == "POST" }
    private fun openCollected() { compose.fromListMenu("Saved"); until { hasTag("captureNote") && kept().all { hasTag("collected-${it.id}") } }; idle() }
    private fun bounds(t: String) = compose.onNodeWithTag(t).fetchSemanticsNode().boundsInRoot
    private fun rootHeight() = compose.onRoot().fetchSemanticsNode().size.height
    /** FileProvider keeps the folders it was first set up with, for the whole JVM: each test has its own (another test's are gone). */
    private fun freshFileProvider() = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }

    @Test fun theTileOpensCollectedReadyToTypeOnlyOnceUnlocked() {
        app()
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle(300)
        compose.runOnUiThread { h.graph.captureRequest.value = Any() }; settle(800)
        assertNotNull("not taken behind the lock", h.graph.captureRequest.value)
        compose.runOnUiThread { h.graph.lock.unlocked() }
        until { hasTag("captureNote") }; idle()
        assertNull(h.graph.captureRequest.value)
        compose.onNodeWithTag("captureNote").assertIsFocused()
    }

    @Test fun aNoteIsKeptWithNoAgentChosenAndNothingSent() {
        app()
        compose.fromListMenu("Saved"); until { hasTag("captureNote") }
        compose.onNodeWithTag("captureNote").performTextInput("Which replacement fan fits this?"); idle()
        tapTag("captureSave")
        until { kept().any { it.text == "Which replacement fan fits this?" } && has("7 days left") }
        compose.onNodeWithTag("captureNote").assertTextEquals("")
        assertEquals(Captured.Kind.Note, kept().single().kind)
        assertTrue("no draft anywhere", Drafts.newChat("agent-0").let { h.graph.drafts[it].isEmpty })
        assertEquals(0, posts())
    }

    @Test fun pickedOnesLandInTheChosenChatsBoxAndNothingIsSent() {
        app()
        apart { h.graph.collected.addNote("Which fan fits?"); h.graph.collected.addPhoto(picture()); h.graph.collected.addLink("https://shop.example/fan-92mm") }
        compose.fromListMenu("Saved"); until { kept().size == 3 && kept().all { hasTag("collected-${it.id}") } }
        kept().forEach { tapTag("collected-${it.id}") }
        tapTag("collectedUse")
        until { hasTag("shareSheet") }
        assertTrue(has("Use in")); assertTrue(has("1 photo"))
        tapTag("share-agent-0")
        val key = Drafts.newChat("agent-0")
        until { hasTag("composer") && h.graph.drafts[key].files.size == 1 }
        compose.onNodeWithTag("composer").assertTextEquals("Which fan fits?\n\nhttps://shop.example/fan-92mm")
        settle(500)
        assertEquals("nothing is sent: the owner sends it", 0, posts())
        assertEquals("Collected keeps them until they run out", 3, kept().size)
    }

    @Test fun sharedTextCanBeKeptForLater() {
        app()
        compose.runOnUiThread { h.graph.shared.value = SharedText("https://shop.example/fan-92mm") }
        until { hasTag("shareKeep") }
        tapTag("shareKeep")
        until { kept().any { it.kind == Captured.Kind.Link && it.text == "https://shop.example/fan-92mm" } }
        assertNull(h.graph.shared.value)
        assertTrue("in no chat's box", h.graph.drafts[Drafts.newChat("agent-0")].isEmpty)
    }

    @Test fun whatComesFromCollectedIsNotOfferedBackToIt() {
        app()
        compose.runOnUiThread { h.graph.shared.value = SharedText("a note", collected = emptyList()) }
        until { hasTag("shareSheet") }
        assertTrue(has("Use in")); assertTrue(!hasTag("shareKeep"))
    }

    // ---- Review round 1 ----

    /** Blocker (neon 2a, codex 4): Collected full: the share isn't dropped; the owner can pick a chat, or remove something and keep it. */
    @Test fun aShareKeptIntoAFullCollectedIsNotLost() {
        app()
        apart { repeat(Collected.MAX_ITEMS) { h.graph.collected.addNote("n$it") } }
        compose.runOnUiThread { h.graph.shared.value = SharedText("https://shop.example/fan-92mm") }
        until { hasTag("shareKeep") }
        tapTag("shareKeep")
        until { has("Saved holds ${Collected.MAX_ITEMS} notes, photos and links at most") }
        settle(300)
        assertNotNull("the share is still there", h.graph.shared.value)
        assertTrue("a chat can still be chosen", hasTag("share-agent-0") && hasTag("shareKeep"))
        apart { h.graph.collected.remove(setOf(h.graph.collected.load().first().id)) }
        tapTag("shareKeep")
        until { kept().any { it.kind == Captured.Kind.Link && it.text == "https://shop.example/fan-92mm" } }
        until { h.graph.shared.value == null }
    }

    /** Codex 6: keeping a shared link needs no agent (choosing a chat still does). */
    @Test fun sharedTextCanBeKeptBeforeAnyAgentIsAdded() {
        h = UiHarness()
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("firstRunStart") }; idle()
        compose.runOnUiThread { h.graph.shared.value = SharedText("https://shop.example/fan-92mm") }
        until { hasTag("shareKeep") }
        assertTrue(has("Add an agent to send it to a chat"))
        tapTag("shareKeep")
        until { kept().any { it.kind == Captured.Kind.Link } }
        until { h.graph.shared.value == null }
    }

    /** Codex 5: the tile tapped again while Collected is open (opened from the tray, not ready to type): ready to type, not a second one. */
    @Test fun theTileTappedWhileCollectedIsOpenMakesItReadyToType() {
        app()
        openCollected()
        compose.onNodeWithTag("captureNote").assertIsNotFocused()
        compose.runOnUiThread { h.graph.captureRequest.value = Any() }
        until { h.graph.captureRequest.value == null }; idle()
        compose.onNodeWithTag("captureNote").assertIsFocused()
        // Behind the app lock it waits, and is ready to type once unlocked.
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle(300)
        compose.runOnUiThread { h.graph.captureRequest.value = Any() }; settle(500)
        assertNotNull("not taken behind the lock", h.graph.captureRequest.value)
        compose.runOnUiThread { h.graph.lock.unlocked() }
        until { h.graph.captureRequest.value == null && hasTag("captureNote") }; idle()
        compose.onNodeWithTag("captureNote").assertIsFocused()
    }

    /** Codex 7, neon 5: a long note scrolls in its box; Save stays on the screen. */
    @Test fun aLongNoteKeepsSaveOnTheScreen() {
        app()
        openCollected()
        compose.onNodeWithTag("captureNote").performTextInput((1..120).joinToString("\n") { "line $it of a long note" }); idle()
        val save = bounds("captureSave")
        assertTrue("Save is on the screen: $save", save.height > 0 && save.bottom <= rootHeight())
        tapTag("captureSave")
        until { kept().size == 1 }
    }

    /** Neon 5: the keyboard pushes the screen up, so Use and Remove stay above it. */
    @Test fun theKeyboardDoesNotCoverTheButtons() {
        app()
        apart { h.graph.collected.addNote("Which fan fits?") }
        openCollected()
        tapTag("collected-${kept().single().id}")
        until { hasTag("collectedRemove") }
        val keyboard = 1_000
        val view = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        compose.runOnUiThread {
            val insets = androidx.core.view.WindowInsetsCompat.Builder()
                .setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, keyboard))
                .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), true).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        until { bounds("collectedRemove").bottom <= rootHeight() - keyboard }
        assertTrue(bounds("collectedUse").bottom <= rootHeight() - keyboard)
        for (t in listOf("collectedUse", "collectedKeep", "collectedRemove")) assertTrue("$t isn't squeezed: ${bounds(t)}", bounds(t).height >= 96f) // 1.12.1: Remove was, to nothing
    }

    /** Neon 5: TalkBack reads the note box's name once (the faint words in it aren't read again). */
    @Test fun theNoteBoxIsReadOutOnce() {
        app()
        openCollected()
        val named = compose.onAllNodes(hasText("Jot something down") or hasContentDescription("Jot something down"), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(1, named.size)
    }

    /** Neon 8 (nit): Save tapped twice while it is being kept keeps it once. */
    @Test fun saveTappedTwiceKeepsOne() {
        app()
        openCollected()
        compose.onNodeWithTag("captureNote").performTextInput("only once")
        compose.onNodeWithTag("captureSave").performClick()
        compose.onNodeWithTag("captureSave").performClick()
        until { kept().isNotEmpty() }; settle(800)
        assertEquals(1, kept().size)
    }

    /** Codex 3, neon 4b: what runs out goes while the screen stays open (no other read needed). */
    @Test fun whatRunsOutGoesWhileTheScreenStaysOpen() {
        app()
        apart { h.graph.collected.addNote("going soon") }
        h.graph.collected.now = { System.currentTimeMillis() + 86_400_000L }
        apart { h.graph.collected.addNote("staying") } // a day younger
        val first = kept().first()
        val later = kept().last()
        // Its week ends a second and a half from now: the store's clock is moved, the test's time isn't.
        val offset = first.atMs + Collected.KEEP_MS - System.currentTimeMillis() - 1_500
        h.graph.collected.now = { System.currentTimeMillis() + offset }
        openCollected()
        assertTrue(has("going soon"))
        settle(1_800); compose.mainClock.advanceTimeBy(2_000)
        until(15_000) { compose.mainClock.advanceTimeBy(500); !has("going soon") }
        assertTrue(kept().none { it.text == "going soon" })
        assertEquals(1, kept().size); assertEquals(later.id, kept().single().id)
    }

    /** Codex 3, neon 4b: what ran out while the app was away (the process kept) goes when it comes back, screen open or not. */
    @Test fun whatRanOutWhileAwayGoesWhenTheAppComesBack() {
        app()
        apart { h.graph.collected.addNote("old one"); h.graph.collected.addPhoto(picture()) }
        h.graph.collected.now = { System.currentTimeMillis() + Collected.KEEP_MS }
        compose.runOnUiThread { h.graph.returns.value += 1 }
        until { kept().isEmpty() }
        assertTrue("its photo is gone from the disk", File(h.folder, "collected/photos").listFiles().orEmpty().isEmpty())
    }

    /**
     * Codex 2: the phone closes the app while its camera is open; the app comes back to the list (screens aren't restored).
     * The photo still reaches Collected and its camera file goes; a cancelled photo leaves no file either.
     */
    @Test fun aPhotoTakenWhileThePhoneClosedTheAppStillReachesCollected() {
        freshFileProvider()
        var launched: Pair<Int, Uri>? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) { launched = requestCode to (input as Uri) }
        }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        h = UiHarness("Local" to local)
        val restore = StateRestorationTester(compose)
        restore.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") }; idle()
        fun shoot(): Pair<Int, File> {
            launched = null
            tapTag("capturePhoto")
            val (rc, uri) = launched ?: error("the camera wasn't asked")
            return rc to File(File(h.context.cacheDir, "camera"), uri.lastPathSegment!!).also { it.writeBytes(picture()) } // what the camera app writes
        }
        openCollected()
        val (rc, f) = shoot()
        restore.emulateSavedInstanceStateRestore() // the phone closed the app meanwhile: it comes back to the list
        until { hasTag("newChat") }; idle()
        assertFalse(hasTag("captureNote"))
        compose.runOnUiThread { registry.dispatchResult(rc, Activity.RESULT_OK, null) }
        until { kept().any { it.kind == Captured.Kind.Photo } }
        until { !f.exists() }
        openCollected()
        val (rc2, f2) = shoot()
        compose.runOnUiThread { registry.dispatchResult(rc2, Activity.RESULT_CANCELED, null) }
        until { !f2.exists() }
        assertEquals(1, kept().size)
    }

    /**
     * Review r2: the phone ends the app's process while the camera is open for over an hour; the app starts again with a new
     * graph and a new result registry (restored from the old one's saved state), and its clean-up at start runs before the
     * camera answers. The photo waiting for that answer is not cleaned up (an old one that waits for nothing is), and it is kept.
     */
    @Test fun aPhotoWaitingForTheCameraOutlivesTheCleanUpOfANewStart() {
        freshFileProvider()
        class Registry : ActivityResultRegistry() {
            var launched: Pair<Int, Uri>? = null
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) { launched = requestCode to (input as Uri) }
        }
        fun ownerOf(r: Registry) = object : ActivityResultRegistryOwner { override val activityResultRegistry = r }
        val first = Registry()
        h = UiHarness("Local" to local)
        var graph = h.graph
        var owner = ownerOf(first)
        val restore = StateRestorationTester(compose)
        restore.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TalariaTheme { TalariaRoot(graph) } } }
        until { hasTag("newChat") }; idle()
        openCollected()
        tapTag("capturePhoto")
        val (rc, uri) = first.launched ?: error("the camera wasn't asked")
        val camera = File(h.context.cacheDir, "camera")
        val f = File(camera, uri.lastPathSegment!!).also { it.writeBytes(picture()); it.setLastModified(System.currentTimeMillis() - 2 * 3_600_000L) }
        val leftOver = File(camera, "left-over.jpg").also { it.writeBytes(picture()); it.setLastModified(System.currentTimeMillis() - 2 * 3_600_000L) }
        // The process ends: a new graph on the same storage (its clean-up at start runs), a new registry from the saved state.
        val saved = android.os.Bundle().also { first.onSaveInstanceState(it) }
        val second = Registry().also { it.onRestoreInstanceState(saved) }
        val h2 = UiHarness("Local" to local, restartOf = h)
        until { !leftOver.exists() } // the clean-up at start has run
        assertTrue("the photo waiting for the camera is still there", f.exists())
        graph = h2.graph; owner = ownerOf(second); h = h2
        restore.emulateSavedInstanceStateRestore()
        until { hasTag("newChat") }; idle()
        compose.runOnUiThread { second.dispatchResult(rc, Activity.RESULT_OK, null) }
        until { kept().any { it.kind == Captured.Kind.Photo } }
        until { !f.exists() }
    }

    /**
     * Review r3: holds every IO thread (a phone busy with other reading) so the photo's read waits in the queue, and runs
     * [meanwhile] in that gap: the order the review asks for, answer → clean-up → read, with no hook in the app.
     */
    private fun withTheReadHeldBack(meanwhile: () -> Unit) {
        val extra = 4L
        val n = maxOf(64, Runtime.getRuntime().availableProcessors()) + extra.toInt() // as many as IO runs at once, and some waiting
        val started = java.util.concurrent.CountDownLatch(n); val go = java.util.concurrent.CountDownLatch(1)
        val busy = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
        repeat(n) { busy.launch { started.countDown(); go.await() } }
        try {
            val end = System.currentTimeMillis() + 10_000
            while (started.count > extra && System.currentTimeMillis() < end) Thread.sleep(10)
            assertEquals("every IO thread is busy, the rest wait", extra, started.count)
            meanwhile()
        } finally { go.countDown() }
    }

    private class Camera : ActivityResultRegistry() {
        var launched: Pair<Int, Uri>? = null
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) { launched = requestCode to (input as Uri) }
    }
    private fun ownerOf(r: Camera) = object : ActivityResultRegistryOwner { override val activityResultRegistry = r }
    private fun hoursOld(f: File, hours: Int) = f.also { it.writeBytes(picture()); it.setLastModified(System.currentTimeMillis() - hours * 3_600_000L) }

    /**
     * Review r3: on a new start (a fresh graph and registry), the camera answers, then the clean-up runs before the photo is
     * read (its file two hours old). The wait is let go only once the photo is read: it reaches Collected.
     */
    @Test fun aPhotoAnsweredBeforeTheCleanUpOfANewStartIsStillKept() {
        freshFileProvider()
        val first = Camera()
        h = UiHarness("Local" to local)
        var graph = h.graph
        var owner = ownerOf(first)
        val restore = StateRestorationTester(compose)
        restore.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) { TalariaTheme { TalariaRoot(graph) } } }
        until { hasTag("newChat") }; idle()
        openCollected()
        tapTag("capturePhoto")
        val (rc, uri) = first.launched ?: error("the camera wasn't asked")
        val f = hoursOld(File(File(h.context.cacheDir, "camera"), uri.lastPathSegment!!), 2)
        val saved = android.os.Bundle().also { first.onSaveInstanceState(it) }
        val second = Camera().also { it.onRestoreInstanceState(saved) }
        val leftOver = hoursOld(File(File(h.context.cacheDir, "camera"), "left-over.jpg"), 2)
        val h2 = UiHarness("Local" to local, restartOf = h)
        until { !leftOver.exists() } // its own clean-up at start has run
        graph = h2.graph; owner = ownerOf(second); h = h2
        restore.emulateSavedInstanceStateRestore()
        until { hasTag("newChat") }; idle()
        withTheReadHeldBack {
            compose.runOnUiThread { second.dispatchResult(rc, Activity.RESULT_OK, null) } // answered…
            app.talaria.attach.CameraFiles.sweep(h.context.cacheDir, System.currentTimeMillis()) // …a clean-up…
            assertTrue("not cleaned up between the answer and the read", f.exists())
        } // …then the read
        until { kept().any { it.kind == Captured.Kind.Photo } }
        until { !f.exists() }
    }

    /** Review r3: the same order for a chat's camera (the same hand-off): answered, a clean-up, then the read; it is attached. */
    @Test fun aChatPhotoAnsweredBeforeTheCleanUpIsStillAttached() {
        freshFileProvider()
        val camera = Camera()
        h = UiHarness("Local" to local)
        compose.setContent { CompositionLocalProvider(LocalActivityResultRegistryOwner provides ownerOf(camera)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") }; idle()
        tapTag("newChat"); until { hasTag("composer") }; idle()
        compose.onNode(hasContentDescription("Attach")).performClick(); idle()
        until { has("Camera") }
        compose.onNode(hasText("Camera")).performClick(); idle()
        val (rc, uri) = camera.launched ?: error("the camera wasn't asked")
        val f = hoursOld(File(File(h.context.cacheDir, "camera"), uri.lastPathSegment!!), 2)
        withTheReadHeldBack {
            compose.runOnUiThread { camera.dispatchResult(rc, Activity.RESULT_OK, null) }
            app.talaria.attach.CameraFiles.sweep(h.context.cacheDir, System.currentTimeMillis())
            assertTrue("not cleaned up between the answer and the read", f.exists())
        }
        val key = Drafts.newChat("agent-0")
        until { h.graph.drafts[key].files.size == 1 }
        until { !f.exists() }
        assertEquals(0, posts())
    }

    /** SCR-11: a note typed but not saved yet is still in the box when Collected is opened again, until it is saved. */
    @Test fun aNoteNotSavedYetIsStillThereAfterLeaving() {
        app(); openCollected()
        compose.onNodeWithTag("captureNote").performTextInput("Which fan fits?"); idle()
        fun leave() { compose.onNode(hasContentDescription("Back")).performClick(); until { hasTag("newChat") }; idle() }
        leave(); openCollected()
        compose.onNodeWithTag("captureNote").assertTextEquals("Which fan fits?")
        assertTrue("typed, not kept", kept().isEmpty())
        tapTag("captureSave"); until { kept().size == 1 }; idle()
        leave(); openCollected()
        compose.onNodeWithTag("captureNote").assertTextEquals("")
    }

    /** SCR-12: Remove asks first: what is kept here may be nowhere else. */
    @Test fun removeAsksFirst() {
        app()
        apart { h.graph.collected.addNote("one"); h.graph.collected.addNote("two") }
        openCollected()
        kept().forEach { tapTag("collected-${it.id}") }
        tapTag("collectedRemove"); settle(500)
        assertEquals("nothing goes at the first tap", 2, kept().size)
        assertTrue(has("Remove 2 things?") && has("can't be brought back"))
        compose.onNode(hasText("Cancel")).performClick(); settle(300); assertEquals(2, kept().size)
        tapTag("collectedRemove")
        compose.onNode(hasText("Remove") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        until { kept().isEmpty() }
    }

    // ---- 1.12.1 (#195, KEEP-7) ----

    /** The store's clock moved to just after midnight, [days] calendar days before [c]'s week ends. */
    private fun daysBefore(c: Captured, days: Long) {
        val zone = java.time.ZoneId.systemDefault()
        val at = java.time.Instant.ofEpochMilli(c.atMs + Collected.KEEP_MS).atZone(zone).toLocalDate().minusDays(days).atStartOfDay(zone).toInstant().toEpochMilli()
        val offset = at - System.currentTimeMillis(); h.graph.collected.now = { System.currentTimeMillis() + offset }
        compose.runOnUiThread { h.graph.returns.value += 1 }; settle(300)
    }

    /** "Gone tomorrow · Keep it": kept, it stays past its week; the other goes. */
    @Test fun keepItOnItsLastDayKeepsIt() {
        app(); apart { h.graph.collected.addNote("the router's code"); h.graph.collected.addNote("milk") }; openCollected()
        val (router, milk) = kept(); assertTrue(has("7 days left")); assertFalse("not in the way before", has("Keep it"))
        daysBefore(router, 3); assertTrue(has("3 days left")); assertFalse(has("Keep it"))
        daysBefore(router, 1); until { has("Gone tomorrow") && hasTag("keepIt-${router.id}") }
        val b = compose.onNodeWithTag("keepIt-${router.id}").fetchSemanticsNode(); val dp = b.layoutInfo.density.density
        assertTrue("a finger's size: ${b.size}", b.size.height / dp >= 47.9f && b.size.width / dp >= 47.9f)
        assertEquals("which one is said", 1, compose.onAllNodes(hasContentDescription("Keep it: the router's code")).fetchSemanticsNodes().size)
        tapTag("keepIt-${router.id}"); until { kept().first().kept }; settle(300)
        assertTrue(has("Kept until you remove it.") && compose.onAllNodes(hasText("Kept")).fetchSemanticsNodes().isNotEmpty()); assertFalse(hasTag("keepIt-${router.id}")); assertTrue("not picked by it", !hasTag("collectedUse"))
        daysBefore(milk, 0); until { has("Gone today") }
        h.graph.collected.now = { System.currentTimeMillis() + 30 * 86_400_000L }; compose.runOnUiThread { h.graph.returns.value += 1 }
        until { kept().size == 1 }; settle(300); assertTrue(has("the router's code") && !has("milk")); assertEquals(0, posts())
    }

    /** Any day: picked, "Keep it" beside Remove; not for what is kept already. */
    @Test fun keepItOnAnyDayForWhatIsPicked() {
        app(); apart { h.graph.collected.addNote("one"); h.graph.collected.addNote("two") }; openCollected()
        val (one, two) = kept()
        tapTag("collected-${one.id}"); compose.onNodeWithTag("collectedKeep").assertTextEquals("Keep it"); tapTag("collected-${two.id}"); compose.onNodeWithTag("collectedKeep").assertTextEquals("Keep them")
        tapTag("collectedKeep"); until { kept().all { it.kept } }; settle(300)
        assertTrue(has("Kept until you remove them.")); assertFalse("both are kept already", hasTag("collectedKeep")); assertTrue(hasTag("collectedRemove"))
    }

    /** One that couldn't be kept is said, and still says its days. */
    @Test fun keepItThatFailedSaysSo() {
        app(); apart { h.graph.collected.addNote("one") }; openCollected(); tapTag("collected-${kept().single().id}")
        File(h.folder, "collected/list.tmp/x").mkdirs()
        tapTag("collectedKeep"); until { has("Couldn't save that change. Is the phone full?") }; settle(300)
        assertFalse(has("Kept until")); assertTrue(has("7 days left")); assertFalse(kept().single().kept)
    }

    /** Small phone, the largest text: "Keep it" and its words are whole, on the screen. */
    @Test @Config(qualifiers = "w320dp-h568dp-xhdpi") fun keepItFitsASmallPhoneWithLargeText() {
        h = UiHarness("Local" to local)
        compose.setContent { val d = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, 2f)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") }; idle(); apart { h.graph.collected.addNote("The code for the router in the cellar") }
        openCollectedFar(); val id = kept().single().id; daysBefore(kept().single(), 1)
        compose.onNodeWithTag("collectedList").performScrollToNode(hasTestTag("collected-$id")); idle()
        val b = compose.onNodeWithTag("keepIt-$id").fetchSemanticsNode().boundsInRoot; val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("$b in $screen", b.height >= 48 * 2 && b.left >= 0 && b.right <= screen.right && b.bottom <= screen.bottom)
        tapTag("keepIt-$id"); until { kept().single().kept }
    }
    private fun openCollectedFar() { compose.fromListMenu("Saved"); until { hasTag("collected") && kept().size == 1 }; idle() }

    /** UX-11 */
    @Test fun theTitleIsAHeading() {
        app(); openCollected()
        assertEquals(1, compose.onAllNodes(hasText("Saved") and androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Heading)).fetchSemanticsNodes().size)
    }
}
