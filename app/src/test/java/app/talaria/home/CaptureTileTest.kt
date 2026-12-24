package app.talaria.home

import android.app.Application
import android.service.quicksettings.Tile
import androidx.test.core.app.ApplicationProvider
import app.talaria.MainActivity
import app.talaria.data.AgentConfig
import app.talaria.data.AppSettings
import app.talaria.notify.Notifier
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

/** 1.11.1 (#118): the Pocket inbox's Quick Settings tile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = TestApp::class)
class CaptureTileTest {
    private val ctx: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @After fun tearDown() { HomeSurfaces.live = null; scope.cancel() }

    private fun tile(): Pair<CaptureTile, Tile> {
        val service = Robolectric.buildService(CaptureTile::class.java).create().get()
        service.onStartListening()
        return service to service.qsTile
    }
    private fun tapped(service: CaptureTile) = run { service.onClick(); shadowOf(ctx).nextStartedActivity }

    @Test fun itSaysQuickNoteAndOpensCollectedReadyToType() {
        val (service, tile) = tile()
        assertEquals("Quick note", tile.label); assertEquals("its own picture (OUT-12)", app.talaria.R.drawable.ic_tile_note, tile.icon.resId); assertNull(tile.subtitle); assertEquals(Tile.STATE_INACTIVE, tile.state)
        val i = tapped(service)
        assertEquals(MainActivity::class.java.name, i.component?.className)
        assertEquals(CaptureTile.ACTION_CAPTURE, i.action)
        assertFalse("never the tasks sheet", i.getBooleanExtra(Notifier.EXTRA_TASKS, false))
        assertNull("never a notice's chat", i.getStringExtra(Notifier.EXTRA_AGENT))
    }

    /** What the phone's own tile picker shows; the tile keeps its place in Quick Settings because its name for Android stays. */
    @Test fun theTilePickerShowsTheSamePictureAndName() {
        val info = ctx.packageManager.getServiceInfo(android.content.ComponentName(ctx, "app.talaria.home.CaptureTile"), android.content.pm.PackageManager.ComponentInfoFlags.of(0))
        assertEquals(app.talaria.R.drawable.ic_tile_note, info.icon); assertEquals("Quick note", info.loadLabel(ctx.packageManager).toString())
    }

    /** With the app lock on, and with the other tile's counts there, it still says only "Quick note". */
    @Test fun withTheAppLockOnItSaysTheSame() {
        HomeSurfaces(ctx, scope, MutableStateFlow(emptyList()), MutableStateFlow(setOf("a/s1")), MutableStateFlow(listOf(AgentConfig("a", "Local", "http://x", 0L))),
            MutableStateFlow(AppSettings(appLock = true)), draw = true)
        ShadowLooper.idleMainLooper()
        val (service, tile) = tile()
        assertEquals("Quick note", tile.label); assertEquals("its own picture (OUT-12)", app.talaria.R.drawable.ic_tile_note, tile.icon.resId); assertNull(tile.subtitle); assertEquals(Tile.STATE_INACTIVE, tile.state)
        assertEquals(CaptureTile.ACTION_CAPTURE, tapped(service).action)
    }

    /** On a locked phone the tap goes through Android's unlock first (unlockAndRun), then opens it. */
    @Test fun onALockedPhoneItAsksForThePhonesUnlockFirst() {
        val (service, _) = tile()
        shadowOf(service).setLocked(true)
        val i = tapped(service)
        assertFalse("unlockAndRun was asked (it unlocks)", service.isLocked)
        assertEquals(CaptureTile.ACTION_CAPTURE, i.action)
    }

    class Recording : CaptureTile() {
        var handed: android.app.PendingIntent? = null
        override fun startCollapsing(pending: android.app.PendingIntent) { handed = pending }
    }

    /** Android 14 and later open it through an immutable PendingIntent. */
    @Test @Config(sdk = [34]) fun fromAndroid14ThroughAPendingIntent() {
        val service = Robolectric.buildService(Recording::class.java).create().get()
        service.onClick()
        val pending = service.handed ?: throw AssertionError("no PendingIntent handed over")
        assertTrue("immutable", pending.isImmutable)
        assertNull("not the Intent form", shadowOf(ctx).nextStartedActivity)
        val i = shadowOf(pending).savedIntent
        assertEquals(MainActivity::class.java.name, i.component?.className); assertEquals(CaptureTile.ACTION_CAPTURE, i.action)
    }

    /** On Android 14+, a locked tap hands the PendingIntent straight to startActivityAndCollapse (which dismisses keyguard atomically) rather than nesting inside unlockAndRun. */
    @Test @Config(sdk = [34]) fun fromAndroid14LockedPhoneHandsPendingIntentDirectly() {
        val service = Robolectric.buildService(Recording::class.java).create().get()
        shadowOf(service).setLocked(true)
        service.onClick()
        assertTrue("did not nest inside unlockAndRun on API 34+", service.isLocked)
        val pending = service.handed ?: throw AssertionError("no PendingIntent handed over")
        assertTrue("immutable", pending.isImmutable)
        val i = shadowOf(pending).savedIntent
        assertEquals(MainActivity::class.java.name, i.component?.className); assertEquals(CaptureTile.ACTION_CAPTURE, i.action)
    }
}
