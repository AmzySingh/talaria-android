package app.talaria.home

import android.app.Application
import android.service.quicksettings.Tile
import androidx.test.core.app.ApplicationProvider
import app.talaria.MainActivity
import app.talaria.data.AgentConfig
import app.talaria.data.AppSettings
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.TestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** 1.11.1 (#118): the Quick Settings tile opens the review inbox. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = TestApp::class)
class TasksTileTest {
    private val ctx: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settings = MutableStateFlow(AppSettings(appLock = false))
    @After fun tearDown() { HomeSurfaces.live = null; scope.cancel() }

    private fun app(states: List<RunUi>, unread: Set<String> = emptySet()) {
        HomeSurfaces(ctx, scope, MutableStateFlow(states), MutableStateFlow(unread), MutableStateFlow(listOf(AgentConfig("a", "Local", "http://x", 0L))), settings, draw = true)
        ShadowLooper.idleMainLooper()
    }
    private val asking = RunUi("q", "a", "s1", runId = "r", userText = "restart nginx", phase = RunPhase.WaitingApproval, startedAtMs = 1,
        prompts = listOf(app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Approval, "p", 1, receivedAtMs = 2)))

    private fun tile(): Pair<TasksTile, Tile> {
        val service = Robolectric.buildService(TasksTile::class.java).create().get()
        service.onStartListening()
        return service to service.qsTile
    }
    private fun tapped(service: TasksTile) = run { service.onClick(); shadowOf(ctx).nextStartedActivity }

    @Test fun itSaysWhatWaitsAndOpensTheTasksSheet() {
        app(listOf(asking), unread = setOf("a/s2"))
        val (service, tile) = tile()
        assertEquals("Talaria", tile.label); assertEquals("1 needs you", tile.subtitle); assertEquals(Tile.STATE_ACTIVE, tile.state)
        val i = tapped(service)
        assertEquals(MainActivity::class.java.name, i.component?.className)
        assertNull("no chat in it (OUT-4)", i.extras)
        assertEquals("its own action, never a notice's (review r1)", HomeSurfaces.ACTION_HOME_TASKS, i.action)
    }

    /** What Android 14 and later are handed: Robolectric has no Quick Settings service to take a PendingIntent. */
    class Recording : TasksTile() {
        var handed: android.app.PendingIntent? = null
        override fun startCollapsing(pending: android.app.PendingIntent) { handed = pending }
        var redraws = 0
        override fun askRedraw() { redraws++ }
    }

    /** Seen on Android 16: after a tap Android goes on listening and passes no request on, so the tile kept "1 needs you", also with the app lock on. */
    @Test fun whileAndroidListensItFollowsWhatIsTrueByItself() {
        app(listOf(asking)); val (service, tile) = tile(); assertEquals("1 needs you", tile.subtitle)
        settings.value = AppSettings(appLock = true); ShadowLooper.idleMainLooper()
        assertEquals("Talaria", tile.label); assertNull(tile.subtitle); assertEquals(Tile.STATE_INACTIVE, tile.state)
        service.onStopListening(); settings.value = AppSettings(appLock = false); ShadowLooper.idleMainLooper()
        assertNull("no more once it stopped: Android asks it then", tile.subtitle)
    }

    /** Seen on Android 14: a tile just added stood there "Unavailable" until something in the app changed. */
    @Test fun justAddedItAsksToBeDrawn() {
        val service = Robolectric.buildService(Recording::class.java).create().get()
        service.onTileAdded(); assertEquals(1, service.redraws)
    }

    /** Review r1: Android 14 and later (what Android 14 and 16 phones run) open it through a PendingIntent. */
    @Test @Config(sdk = [34]) fun fromAndroid14ItOpensTheTasksSheetThroughAPendingIntent() {
        app(listOf(asking))
        val service = Robolectric.buildService(Recording::class.java).create().get()
        service.onClick()
        val pending = service.handed ?: throw AssertionError("no PendingIntent handed over")
        assertTrue("immutable", pending.isImmutable)
        assertNull("not the Intent form", shadowOf(ctx).nextStartedActivity)
        val i = shadowOf(pending).savedIntent
        assertEquals(MainActivity::class.java.name, i.component?.className)
        assertEquals(HomeSurfaces.ACTION_HOME_TASKS, i.action)
    }

    /** On Android 14+, a locked tap hands the PendingIntent straight to startActivityAndCollapse rather than nesting inside unlockAndRun. */
    @Test @Config(sdk = [34]) fun fromAndroid14LockedPhoneHandsPendingIntentDirectly() {
        app(listOf(asking))
        val service = Robolectric.buildService(Recording::class.java).create().get()
        shadowOf(service).setLocked(true)
        service.onClick()
        assertTrue("did not nest inside unlockAndRun on API 34+", service.isLocked)
        val pending = service.handed ?: throw AssertionError("no PendingIntent handed over")
        assertTrue("immutable", pending.isImmutable)
        val i = shadowOf(pending).savedIntent
        assertEquals(MainActivity::class.java.name, i.component?.className)
        assertEquals(HomeSurfaces.ACTION_HOME_TASKS, i.action)
    }

    /** Review r1: on a locked phone the tap goes through Android's unlock first (unlockAndRun), then opens the sheet. */
    @Test fun onALockedPhoneItAsksForThePhonesUnlockFirst() {
        app(listOf(asking))
        val (service, _) = tile()
        shadowOf(service).setLocked(true)
        val i = tapped(service)
        assertFalse("unlockAndRun was asked (it unlocks)", service.isLocked)
        assertEquals(HomeSurfaces.ACTION_HOME_TASKS, i.action)
    }

    @Test fun withNothingRunningItSaysWhatIsToRead() {
        app(emptyList(), unread = setOf("a/s2"))
        val (service, tile) = tile()
        assertEquals("1 to read", tile.subtitle)
        val i = tapped(service)
        assertEquals("a tap goes to that chat (OUT-4)", HomeSurfaces.ACTION_HOME_TASKS, i.action)
    }

    @Test fun withTheAppLockOnOnlyTalaria() {
        settings.value = AppSettings(appLock = true)
        app(listOf(asking), unread = setOf("a/s2"))
        val (service, tile) = tile()
        assertEquals("Talaria", tile.label); assertNull(tile.subtitle); assertEquals(Tile.STATE_INACTIVE, tile.state)
        tapped(service).let { assertEquals("nothing but the app (behind its lock)", HomeSurfaces.ACTION_HOME, it.action); assertNull(it.extras) }
    }
}
