package app.talaria.home

import android.app.Application
import android.appwidget.AppWidgetManager
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.talaria.MainActivity
import app.talaria.R
import app.talaria.data.AgentConfig
import app.talaria.data.AppSettings
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.TestApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** 1.11.1 (#118): the home-screen widget as a launcher shows it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class HomeWidgetTest {
    private val ctx: Application = ApplicationProvider.getApplicationContext()
    private val busy = HomeFace(private = false, needYou = 1, working = 1, toRead = 2)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @After fun tearDown() { HomeSurfaces.live = null; scope.cancel() }

    private fun show(rv: RemoteViews): View = rv.apply(ctx, FrameLayout(ctx))
    private fun texts(v: View): List<String> = if (v is ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else listOfNotNull((v as? TextView)?.takeIf { it.visibility == View.VISIBLE }?.text?.toString())
    private fun View.text(id: Int) = findViewById<TextView>(id)?.takeIf { it.visibility == View.VISIBLE }?.text?.toString()
    private fun View.shown(id: Int) = findViewById<View>(id).visibility == View.VISIBLE
    private fun opened(face: HomeFace) = shadowOf(HomeWidget.open(ctx, face)).savedIntent

    @Test fun wideItSaysWhatWaitsAndATapOpensTheTasks() {
        val v = show(HomeWidget.views(ctx, busy, HomeWidget.Size.Medium))
        assertEquals("1 needs you", v.text(R.id.widgetHeadline))
        assertEquals("2 to read · 1 working", v.text(R.id.widgetDetail))
        // OUT-7: gold is for what needs the owner, nothing else.
        val gold = 0xFFFFD700.toInt(); fun colour(w: View, id: Int) = w.findViewById<TextView>(id).currentTextColor
        assertEquals(gold, colour(v, R.id.widgetHeadline)); assertTrue(colour(v, R.id.widgetDetail) != gold)
        assertTrue(colour(show(HomeWidget.views(ctx, HomeFace(private = false, toCheck = 1, toRead = 2), HomeWidget.Size.Medium)), R.id.widgetHeadline) != gold)
        assertTrue(v.shown(R.id.widgetWingsOpen)); assertFalse(v.shown(R.id.widgetWingsFolded))
        assertEquals(busy.spoken, v.contentDescription)
        for (id in listOf(R.id.widgetHeadline, R.id.widgetDetail)) // one TalkBack stop: the words aren't read again on their own (review r1)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, v.findViewById<View>(id).importantForAccessibility)
        assertTrue("the whole widget is the button", v.hasOnClickListeners())
        val i = opened(busy)
        assertEquals(MainActivity::class.java.name, i.component?.className)
        assertNull("no chat in it, nor any words of one (OUT-4)", i.extras)
        assertEquals("its own action, never a notice's", HomeSurfaces.ACTION_HOME_TASKS, i.action)
    }

    @Test fun narrowOnlyTheWings() {
        assertEquals(HomeWidget.Size.Tiny, HomeWidget.sizeFor(40)); assertEquals(HomeWidget.Size.Tiny, HomeWidget.sizeFor(109))
        assertEquals(HomeWidget.Size.Medium, HomeWidget.sizeFor(110)); assertEquals("size not known yet", HomeWidget.Size.Medium, HomeWidget.sizeFor(0))
        val v = show(HomeWidget.views(ctx, busy, HomeWidget.Size.Tiny))
        assertEquals(emptyList<String>(), texts(v))
        assertTrue(v.shown(R.id.widgetWingsOpen)); assertFalse(v.shown(R.id.widgetWingsFolded))
        assertEquals("TalkBack still hears what waits", busy.spoken, v.contentDescription)
    }

    @Test fun withTheAppLockOnOnlyAGenericLauncher() {
        // Counts a private face could carry are never drawn.
        for (face in listOf(HomeFace.GENERIC, HomeFace(private = true, needYou = 2, working = 1, toRead = 3))) {
            for (size in HomeWidget.Size.entries) {
                val v = show(HomeWidget.views(ctx, face, size))
                val words = texts(v)
                assertTrue("$size: $words", words == listOf("Talaria") || words.isEmpty())
                assertFalse(v.shown(R.id.widgetWingsOpen)); assertTrue(v.shown(R.id.widgetWingsFolded))
                assertEquals("Talaria", v.contentDescription)
            }
            val i = opened(face)
            assertNull(i.extras); assertEquals("it doesn't say that something waits", HomeSurfaces.ACTION_HOME, i.action)
        }
    }

    @Test fun nothingNewFoldsTheWings() {
        val working = show(HomeWidget.views(ctx, HomeFace(private = false, working = 2), HomeWidget.Size.Medium))
        assertEquals("one line, not twice (review r1)", listOf("2 working"), texts(working)); assertTrue("an agent at work opens it too (VIS-14)", working.shown(R.id.widgetWingsOpen))
        assertEquals(HomeSurfaces.ACTION_HOME_TASKS, opened(HomeFace(private = false, working = 2)).action)
        val quiet = show(HomeWidget.views(ctx, HomeFace(private = false), HomeWidget.Size.Medium))
        assertEquals(listOf("Nothing new"), texts(quiet)); assertTrue(quiet.shown(R.id.widgetWingsFolded))
        assertEquals(HomeSurfaces.ACTION_HOME, opened(HomeFace(private = false)).action)
    }

    @Test fun placedWidgetsAreRedrawnEachAtItsOwnSize() {
        val manager = AppWidgetManager.getInstance(ctx); val shadow = shadowOf(manager)
        val wide = shadow.createWidget(HomeWidget::class.java, R.layout.home_widget)
        val narrow = shadow.createWidget(HomeWidget::class.java, R.layout.home_widget)
        manager.updateAppWidgetOptions(narrow, Bundle().apply { putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 60) })
        HomeWidget.drawAll(ctx, busy)
        assertEquals("1 needs you", shadow.getViewFor(wide).text(R.id.widgetHeadline))
        assertNull(shadow.getViewFor(narrow).findViewById<View>(R.id.widgetHeadline))
        assertTrue(shadow.getViewFor(narrow).shown(R.id.widgetWingsOpen))
        HomeWidget.drawAll(ctx, HomeFace.GENERIC)
        assertEquals(listOf("Talaria"), texts(shadow.getViewFor(wide)))
    }

    @Test fun aNewlyPlacedWidgetShowsWhatTheAppShowsNowAndGenericBeforeThat() {
        val manager = AppWidgetManager.getInstance(ctx); val shadow = shadowOf(manager)
        val before = shadow.createWidget(HomeWidget::class.java, R.layout.home_widget)
        assertEquals("no app graph yet: generic", listOf("Talaria"), texts(shadow.getViewFor(before)))
        val states = MutableStateFlow(listOf(RunUi("w", "a", "s1", runId = "r", userText = "x", phase = RunPhase.Running, startedAtMs = 1)))
        val settings = MutableSharedFlow<AppSettings>(replay = 1)
        HomeSurfaces(ctx, scope, states, MutableStateFlow(emptySet()), MutableStateFlow(listOf(AgentConfig("a", "Local", "http://x", 0L))), settings, draw = true)
        settings.tryEmit(AppSettings(appLock = false)); ShadowLooper.idleMainLooper()
        assertEquals("the app redraws those already placed", "1 working", shadow.getViewFor(before).text(R.id.widgetHeadline))
        val after = shadow.createWidget(HomeWidget::class.java, R.layout.home_widget)
        assertEquals("1 working", shadow.getViewFor(after).text(R.id.widgetHeadline))
        settings.tryEmit(AppSettings(appLock = true)); ShadowLooper.idleMainLooper()
        assertEquals("the lock turned on: generic at once", listOf("Talaria"), texts(shadow.getViewFor(before)))
        assertEquals(listOf("Talaria"), texts(shadow.getViewFor(after)))
    }

    /** Review r1: Android's own update and resize draw the app's placed widgets only, never ids another app names. */
    @Test fun anUpdateOrAResizeDrawsOnlyItsOwnPlacedWidgets() {
        val manager = AppWidgetManager.getInstance(ctx); val shadow = shadowOf(manager)
        val placed = shadow.createWidget(HomeWidget::class.java, R.layout.home_widget)
        HomeSurfaces(ctx, scope, MutableStateFlow(emptyList()), MutableStateFlow(setOf("a/s1")), MutableStateFlow(listOf(AgentConfig("a", "Local", "http://x", 0L))), MutableStateFlow(AppSettings(appLock = false)), draw = false)
            .also { HomeSurfaces.live = it }
        ShadowLooper.idleMainLooper()
        val forged = intArrayOf(424242, 424243)
        HomeWidget().onUpdate(ctx, manager, forged)
        assertEquals("the update from anyone draws the placed one with the face now", "1 to read", shadow.getViewFor(placed).let { it.findViewById<TextView>(R.id.widgetHeadline).text.toString() })
        for (id in forged) assertNull("never a widget it doesn't have", runCatching { shadow.getViewFor(id) }.getOrNull())
        manager.updateAppWidgetOptions(placed, Bundle().apply { putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 60) })
        HomeWidget().onAppWidgetOptionsChanged(ctx, manager, placed, manager.getAppWidgetOptions(placed))
        assertNull("resized narrow: the wings alone", shadow.getViewFor(placed).findViewById<View>(R.id.widgetHeadline))
    }

    /** No lock-screen surface can show it, and Android never wakes the app to update it. */
    @Test fun itIsForTheHomeScreenOnlyAndNeverWakesOnATimer() {
        val p = ctx.resources.getXml(R.xml.home_widget)
        while (p.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) p.next()
        val ns = "http://schemas.android.com/apk/res/android"
        assertEquals("home_screen only", android.appwidget.AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN, p.getAttributeIntValue(ns, "widgetCategory", -1))
        assertEquals(0, p.getAttributeIntValue(ns, "updatePeriodMillis", -1))
    }
}
