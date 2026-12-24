package app.talaria.ui

import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import app.talaria.notify.Notifier
import app.talaria.ui.theme.Look
import app.talaria.ui.theme.Palettes
import app.talaria.ui.theme.T
import app.talaria.ui.theme.dressWindow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What is around the app's own drawing: the window, the phone's bars, notifications, the start. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class WindowTest {
    @After fun back() { T.palette = Palettes.NightGold }

    @Test fun theWindowAndTheBarsIconsAreTheLooks() {
        val a = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        for (p in Palettes.all + Palettes.all.reversed()) {
            a.dressWindow(Look(), p)
            assertEquals(p.bg.toArgb(), (a.window.decorView.background as ColorDrawable).color)
            val bars = WindowCompat.getInsetsController(a.window, a.window.decorView)
            assertEquals(p.name, p.light, bars.isAppearanceLightStatusBars); assertEquals(p.name, p.light, bars.isAppearanceLightNavigationBars)
        }
    }
    @Test fun notificationsHaveTheLooksAccent() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        for (p in Palettes.all) { T.palette = p; assertEquals(p.name, p.gold.toArgb(), Notifier.ongoing(ctx, Notifier.Working("x")).color) }
        org.robolectric.Shadows.shadowOf(ctx as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(ctx); T.palette = Palettes.Laurel
        Notifier.notice(ctx, Notifier.CH_DONE, "t", "x", "a", "s")
        assertEquals(Palettes.Laurel.gold.toArgb(), org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.app.NotificationManager::class.java)).allNotifications.single().color)
    }
    private fun start(night: Boolean, theme: Int) = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().let { c ->
        c.createConfigurationContext(Configuration(c.resources.configuration).apply { uiMode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO }).apply { setTheme(theme) }
            .obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground)).let { a -> a.getColor(0, 0).also { a.recycle() } }
    }
    /** Before the app can draw: the first time as the phone is, later as chosen, whatever the phone is. */
    @Test fun thePhoneStartsItInTheChosenColours() {
        assertEquals(Palettes.Marble.bg.toArgb(), start(false, app.talaria.R.style.Theme_Talaria)); assertEquals(Palettes.NightGold.bg.toArgb(), start(true, app.talaria.R.style.Theme_Talaria))
        for (m in Look.Mode.entries) for (d in Palettes.dark) for (l in Palettes.light) for (night in listOf(true, false)) Look(m, d, l).let {
            assertEquals("$m ${d.name} ${l.name} $night", it.palette(night).bg.toArgb(), start(night, app.talaria.ui.theme.startTheme(it)))
        }
    }
}
