package app.talaria

import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import app.talaria.ui.theme.Look
import app.talaria.ui.theme.Palettes
import app.talaria.ui.theme.T
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** The real activity in the real app: the first frame's window, and the phone changing while it's open. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TalariaApp::class, qualifiers = "notnight")
class MainActivityColoursTest {
    @After fun back() { T.palette = Palettes.NightGold }
    private val app get() = ApplicationProvider.getApplicationContext<TalariaApp>()

    /** Chosen and left at once: what is shown without a screen, and the next first frame, are in the new colours. */
    @Test fun withNoScreenOpenTheLookStillChanges() {
        app; ShadowLooper.idleMainLooper()
        val t = Thread { runBlocking { app.graph.store.updateSettings { it.copy(look = Look(Look.Mode.Dark, dark = Palettes.Laurel)) } } }.apply { start() }
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end && (t.isAlive || T.palette != Palettes.Laurel)) { ShadowLooper.idleMainLooper(); Thread.sleep(20) }
        assertEquals(Palettes.Laurel, T.palette)
        // the storage outlives the test: as it was
        val u = Thread { runBlocking { app.graph.store.updateSettings { it.copy(look = Look()) } } }.apply { start() }; while (u.isAlive || T.palette != Palettes.Marble) { ShadowLooper.idleMainLooper(); Thread.sleep(20) }
    }
    @Test fun theActivityWearsTheLook() {
        assertEquals("known before any activity", Palettes.Marble, T.palette)
        RuntimeEnvironment.setQualifiers("+night"); app.onConfigurationChanged(app.resources.configuration)
        assertEquals("the phone changed with no screen open", Palettes.NightGold, T.palette)
        val c = Robolectric.buildActivity(MainActivity::class.java).create()
        fun window() = (c.get().window.decorView.background as ColorDrawable).color
        fun light() = WindowCompat.getInsetsController(c.get().window, c.get().window.decorView).isAppearanceLightStatusBars
        assertEquals("before the first frame", Palettes.NightGold.bg.toArgb(), window()); assertEquals(false, light())
        c.start().resume().visible(); ShadowLooper.idleMainLooper()
        val t = Thread { runBlocking { app.graph.store.updateSettings { it.copy(look = Look(Look.Mode.Light, light = Palettes.Daylight)) } } }.apply { start() }
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end && (t.isAlive || window() != Palettes.Daylight.bg.toArgb())) { ShadowLooper.idleMainLooper(); Thread.sleep(20) }
        assertEquals("chosen while open", Palettes.Daylight.bg.toArgb(), window()); assertEquals(true, light()); assertEquals(Palettes.Daylight, T.palette)
    }
}
