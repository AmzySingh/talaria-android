package app.talaria.ui

import app.talaria.run.send
import android.app.NotificationManager
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextEquals
import app.talaria.api.Skill
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.flow.update
import app.talaria.ui.chat.slashItems
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Stage 3: slash menu, background notices, app lock. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ExtrasTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()

    @After fun tearDown() { local.close() }

    private fun waitFor(text: String, ms: Long = 8000) = compose.waitUntil(ms) { has(text) }

    @Test fun slashFilter() {
        val skills = listOf(Skill("disk-report", "Disk usage across hosts"), Skill("deploy", "Ship it"))
        assertEquals(listOf("/disk-report", "/deploy", "/new", "/model", "/stop", "/retry", "/title", "/branch"), slashItems("/", skills).map { it.cmd })
        assertEquals(listOf("/disk-report", "/deploy"), slashItems("/d", skills).map { it.cmd })
        assertEquals(emptyList<String>(), slashItems("/disk-report all hosts", skills).map { it.cmd })
        assertEquals(emptyList<String>(), slashItems("hello /x", skills).map { it.cmd })
    }

    @Test fun slashMenuRunsBuiltInsAndInsertsSkills() {
        val s = local.newSession("Ops")
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Ops")
        compose.onNodeWithText("Ops").performClick()
        compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("composer").performTextInput("/")
        waitFor("disk-report")
        // Once the chat is loaded, what can't work in it leaves the menu, and for 0.8 s after that no tap counts.
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(); listOf("/retry", "/stop").all { compose.onAllNodes(hasTestTag("slash-$it")).fetchSemanticsNodes().isEmpty() } }
        compose.mainClock.advanceTimeBy(1000); compose.waitForIdle()
        compose.onRoot().captureRoboImage("../docs/screenshots/13-slash-menu.png")
        compose.onNodeWithTag("slash-/disk-report").performScrollTo().performClick()
        compose.onNodeWithTag("composer").assertTextEquals("/disk-report ")
        compose.onNodeWithTag("composer").performTextInput("for all hosts")
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        assertEquals("/disk-report for all hosts", local.runs.values.single().input) // sent as text
        assertEquals(s.id, local.runs.values.single().sessionId)
        local.runs.values.single().finish(output = "ok")
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(); h.graph.runs.trackers.value.isEmpty() }
        compose.onNodeWithTag("composer").performTextInput("/mod")
        compose.onNodeWithTag("slash-/model").performClick()
        waitFor("Model for this chat")
    }

    @Test fun finishedInBackgroundPostsANotice() {
        val s = local.newSession("Backups")
        val h = UiHarness("Local" to local)
        h.graph.foreground.value = false
        h.graph.keepAlive.value = true // the foreground service keeps the stream attached
        h.graph.runs.onSettled = { t -> h.graph.javaClass.getDeclaredMethod("onRunSettled", app.talaria.run.RunTracker::class.java).apply { isAccessible = true }.invoke(h.graph, t) }
        app.talaria.notify.Notifier.channels(h.context)
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val agent = h.graph.agents.value.first()
        local.onRunStarted = { run -> Thread { Thread.sleep(100); run.delta("All backups finished."); run.finish(output = "All backups finished.") }.start() }
        h.graph.runs.send(agent, s.id, "Check backups", app.talaria.run.ModelChoice(null, null, null))
        val nm = h.context.getSystemService(NotificationManager::class.java)
        until(10000) { Shadows.shadowOf(nm).allNotifications.isNotEmpty() }
        val n = Shadows.shadowOf(nm).allNotifications.single()
        assertEquals("Done · Check backups", n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
        assertEquals("Local: All backups finished.", n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
    }

    /** #56: opened out, a finished task's notice shows its reply's start, not one cut line; the working notice names the chat. */
    @Test fun aFinishedNoticeOpensOutAndTheWorkingOneNamesTheChat() {
        val s = local.newSession("Backups")
        val h = UiHarness("Local" to local)
        h.graph.foreground.value = false
        h.graph.keepAlive.value = true
        h.graph.runs.onSettled = { t -> h.graph.javaClass.getDeclaredMethod("onRunSettled", app.talaria.run.RunTracker::class.java).apply { isAccessible = true }.invoke(h.graph, t) }
        app.talaria.notify.Notifier.channels(h.context)
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val agent = h.graph.agents.value.first()
        val reply = "Backups checked.\n\n" + (1..120).joinToString(" ") { "disk$it ok" }
        var run: FakeHermes.Run? = null
        local.onRunStarted = { run = it }
        h.graph.runs.send(agent, s.id, "Check backups", app.talaria.run.ModelChoice(null, null, null))
        until(10000) { run != null && h.graph.runs.states.value.any { it.runId != null } }
        val working = h.graph.working().title
        assertTrue(working, working.startsWith("Working · ") && working.length > "Working · ".length)
        // A task waiting on the owner (parked, or after a restart) isn't working: as the service counts.
        h.graph.runs.trackers.value.single().let { t -> t.javaClass.getDeclaredField("_state").apply { isAccessible = true }.let { f -> @Suppress("UNCHECKED_CAST") (f.get(t) as kotlinx.coroutines.flow.MutableStateFlow<app.talaria.run.RunUi>).update { it.copy(parked = true) } } }
        until(5000) { h.graph.runs.states.value.single().parked }
        assertEquals("Talaria", h.graph.working().title)
        h.graph.runs.trackers.value.single().let { t -> t.javaClass.getDeclaredField("_state").apply { isAccessible = true }.let { f -> @Suppress("UNCHECKED_CAST") (f.get(t) as kotlinx.coroutines.flow.MutableStateFlow<app.talaria.run.RunUi>).update { it.copy(parked = false) } } }
        run!!.finish(output = reply)
        val nm = h.context.getSystemService(NotificationManager::class.java)
        until(10000) { Shadows.shadowOf(nm).allNotifications.isNotEmpty() }
        val big = Shadows.shadowOf(nm).allNotifications.single().extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(big, big.startsWith("Local: Backups checked.\ndisk1 ok") && big.endsWith("…") && big.length in 500..608)
    }

    @Test fun beforeTheLockSettingIsKnownNothingShowsAndNobodyIsAskedToUnlock() {
        local.newSession("Secret chat")
        val h = UiHarness("Local" to local)
        h.graph.lock.known.value = false
        h.graph.locked.value = true
        var unlockCalls = 0
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, onUnlock = { unlockCalls++ }) } }
        compose.mainClock.advanceTimeBy(1000)
        assertTrue(!has("Secret chat") && !has("Talaria is locked"))
        assertEquals(0, unlockCalls)
        h.graph.locked.value = false
        h.graph.lock.known.value = true
        waitFor("Secret chat")
        assertEquals(0, unlockCalls)
    }

    @Test fun lockedAppShowsOnlyTheLockScreen() {
        local.newSession("Secret chat")
        val h = UiHarness("Local" to local)
        h.graph.locked.value = true
        var unlockCalls = 0
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, onUnlock = { unlockCalls++ }) } }
        waitFor("Talaria is locked")
        assertTrue(!has("Secret chat"))
        compose.onNodeWithTag("unlock").performClick()
        assertTrue(unlockCalls >= 2) // once on show, once on tap
        h.graph.locked.value = false
        waitFor("Secret chat")
    }
}
