package app.talaria

import android.app.Dialog
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager.LayoutParams
import android.view.inspector.WindowInspector
import android.widget.FrameLayout
import android.widget.PopupWindow
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/** §9: the real activity on its way to the list of recent apps, as Android tells it: its word, then not on top, still resumed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TalariaApp::class)
class RecentsCoverTest {
    private val app get() = ApplicationProvider.getApplicationContext<TalariaApp>()
    private fun lock(on: Boolean, afterS: Int = 30) {
        val t = Thread { runBlocking { app.graph.store.updateSettings { it.copy(appLock = on, lockAfterS = afterS) } } }.apply { start() }
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end && (t.isAlive || !app.graph.lock.known.value || app.graph.lock.mayBeOn != on)) { ShadowLooper.idleMainLooper(); Thread.sleep(20) }
        assertEquals(on, app.graph.lock.mayBeOn); if (on) app.graph.lock.unlocked()
    }
    @After fun asItWas() = lock(false) // the storage outlives the test
    private fun open(): ActivityController<MainActivity> = Robolectric.buildActivity(MainActivity::class.java).setup().topActivityResumed(true).also { idle() }
    private fun idle(ms: Long = 40) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun says(why: String?) { app.sendBroadcast(Intent("android.intent.action.CLOSE_SYSTEM_DIALOGS").apply { why?.let { putExtra("reason", it) } }); ShadowLooper.idleMainLooper() }
    /** Straight to the list. */
    private fun ActivityController<MainActivity>.toTheList() { says("recentapps"); topActivityResumed(false); windowFocusChanged(false); idle() }
    private fun ActivityController<MainActivity>.back() { topActivityResumed(true); windowFocusChanged(true) }
    private val MainActivity.content get() = findViewById<View>(android.R.id.content)
    private fun MainActivity.tap(): Boolean {
        val t = SystemClock.uptimeMillis(); fun e(a: Int) = MotionEvent.obtain(t, t, a, 5f, 5f, 0)
        return cover.takes(e(MotionEvent.ACTION_DOWN)).also { assertEquals("the whole touch", it, cover.takes(e(MotionEvent.ACTION_UP))) }
    }

    @Test fun lockOffNothingIsEverCovered() {
        lock(false); val c = open(); c.toTheList()
        assertFalse(c.get().cover.covered); assertFalse(c.get().cover.on); assertFalse(c.get().tap()); assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, c.get().content.importantForAccessibility)
    }

    @Test fun coveredAtAndroidsWordAndBackAsItWas() {
        lock(true); val c = open(); val a = c.get(); assertFalse(a.cover.on)
        says("recentapps"); assertTrue("before anything else is told", a.cover.on)
        assertEquals("a screen reader finds nothing", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, a.content.importantForAccessibility)
        c.topActivityResumed(false); c.windowFocusChanged(false); idle(60_000); assertTrue("as long as the list is there", a.cover.on)
        c.back(); assertFalse(a.cover.on); assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, a.content.importantForAccessibility)
        assertFalse("straight back isn't time away", app.graph.locked.value)
        says("recentapps"); assertTrue("and again", a.cover.on)
    }

    /** The shade, the unlock prompt (the focus goes), the photo picker, the share sheet, a permission (onPause), the power menu, Home: not the list. */
    @Test fun nothingElseCovers() {
        lock(true); val c = open(); val a = c.get()
        c.windowFocusChanged(false); idle(); assertFalse("the shade", a.cover.on); c.windowFocusChanged(true)
        c.topActivityResumed(false); c.pause(); c.windowFocusChanged(false); idle(); assertFalse("a picker", a.cover.on); c.resume(); c.back()
        c.topActivityResumed(false); idle(); assertFalse("the other app side by side is used", a.cover.on); c.back()
        for (why in listOf(null, "globalactions", "homekey", "assist")) { says(why); assertFalse("$why", a.cover.on) }
    }

    @Test fun everyOtherWindowToo() {
        lock(true); val c = open(); val a = c.get()
        val dialog = Dialog(a).apply { setContentView(FrameLayout(a)); show() }; val menu = PopupWindow(FrameLayout(a), 90, 90).apply { showAtLocation(a.window.decorView, 0, 0, 0) }; idle()
        val d = dialog.window!!.decorView; val m = menu.contentView.rootView
        fun untouchable(v: View) = (v.layoutParams as LayoutParams).flags and LayoutParams.FLAG_NOT_TOUCHABLE != 0
        val read = listOf(d, m).map { it.importantForAccessibility }; c.toTheList()
        for (v in listOf(d, m)) { assertEquals(0f, v.alpha); assertEquals("an unseen window would get no focus", 1f, (v.layoutParams as LayoutParams).alpha); assertTrue(untouchable(v)); assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, v.importantForAccessibility) }
        val late = Dialog(a).apply { setContentView(FrameLayout(a)); show() }; idle(); assertEquals("one that opens meanwhile", 0f, late.window!!.decorView.alpha)
        c.back()
        for (v in listOf(d, m, late.window!!.decorView)) { assertEquals(1f, v.alpha); assertTrue("a second tap on the card", untouchable(v)); assertNotEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, v.importantForAccessibility) }
        assertTrue("nor what is under them", a.tap()); c.toTheList(); c.back() // to the list again before they take touches again: not dead afterwards
        assertTrue("the chat under them a moment later", a.cover.on)
        idle(330); assertTrue("until they surely take it", a.tap()); idle(400); assertFalse(a.tap())
        for (v in listOf(d, m, late.window!!.decorView)) { assertFalse(untouchable(v)); assertNotEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, v.importantForAccessibility) }
        assertEquals("read as before", read, listOf(d, m).map { it.importantForAccessibility })
        assertTrue("still open", dialog.isShowing && menu.isShowing)
        assertFalse(a.cover.on)
        late.dismiss(); menu.dismiss(); dialog.dismiss()
    }

    /** What a menu that closed just before leaves on the card is under it: our own window is the last one, over all. */
    @Test fun aWindowOfOurOwnLiesOverThemAll() {
        lock(true); val c = open(); val a = c.get(); val dialog = Dialog(a).apply { setContentView(FrameLayout(a)); show() }; idle()
        fun windows() = WindowInspector.getGlobalWindowViews().filter { it.isAttachedToWindow }
        val before = windows(); c.toTheList(); val lid = (windows() - before).single(); val how = lid.layoutParams as LayoutParams
        assertEquals(LayoutParams.TYPE_APPLICATION, how.type); assertEquals(1f, lid.alpha); assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, lid.importantForAccessibility)
        for (f in listOf(LayoutParams.FLAG_NOT_FOCUSABLE, LayoutParams.FLAG_NOT_TOUCHABLE, LayoutParams.FLAG_SECURE)) assertTrue("$f", how.flags and f != 0)
        c.back(); assertEquals("seen through at once", 0f, lid.alpha); idle(400); assertEquals("and away", before, windows())
        c.toTheList(); c.back(); c.toTheList(); idle(400); assertEquals("one, also at once again", 1f, (windows() - before).single().alpha)
        c.pause().stop(); assertEquals("not left behind", before, windows()); dialog.dismiss()
    }

    /** A busy phone: the app is stopped before the new window was ever drawn, and Android doesn't call it attached yet. */
    @Test fun stoppedBeforeOurWindowWasDrawnLeavesNoneBehind() {
        lock(true); val c = open(); val before = WindowInspector.getGlobalWindowViews().toList()
        c.get().cover.hide(); assertEquals("it is there", 1, (WindowInspector.getGlobalWindowViews() - before).size)
        c.pause().stop(); idle(1_000); assertEquals("not left behind", before, WindowInspector.getGlobalWindowViews().toList())
    }

    /** A second tap on the card reaches the app: nothing that couldn't be seen yet takes it. */
    @Test fun theFirstMomentBackTakesNoTouch() {
        lock(true); val c = open(); val a = c.get(); assertFalse(a.tap())
        c.toTheList(); assertTrue(a.tap()); c.back(); assertTrue("not seen yet", a.tap()); idle(400); assertFalse(a.tap())
    }

    @Test fun aTurnAndAScreenMadeAgainStayCovered() {
        lock(true); val c = open(); c.toTheList()
        c.configurationChange(android.content.res.Configuration(c.get().resources.configuration).apply { orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE; val w = screenWidthDp; screenWidthDp = screenHeightDp; screenHeightDp = w })
        assertTrue("turned", c.get().cover.on)
        val kept = android.os.Bundle(); c.saveInstanceState(kept).pause().stop().destroy()
        val again = Robolectric.buildActivity(MainActivity::class.java).create(kept).start().restoreInstanceState(kept).resume(); idle(); assertTrue("made again", again.get().cover.on)
        again.visible(); again.windowFocusChanged(true); idle(3_000); assertTrue("not told that it's on top", again.get().cover.on)
        again.back(); assertFalse(again.get().cover.on)
    }

    /** The list may not come at all: then the app stays on top. */
    @Test fun itNeverStaysCovered() {
        lock(true); val c = open(); val a = c.get(); c.windowFocusChanged(true)
        says("recentapps"); idle(3_500); assertTrue("it may be late", a.cover.on); idle(1_000); assertFalse("still on top, with the focus", a.cover.on)
        says("recentapps"); idle(); c.windowFocusChanged(false); idle(8_000); assertTrue("before Android 14: the list is there, and the app on top", a.cover.on)
        c.windowFocusChanged(true); idle(200); assertFalse("and gone again", a.cover.on)
        c.toTheList(); c.pause().stop(); c.start().resume(); assertFalse("really left, and back", a.cover.on)
    }

    private fun focus(v: View) = ReflectionHelpers.callInstanceMethod<Any>(v.parent, "windowFocusChanged", ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true))

    /** Seen on Android 14: the finger held the card for 2 s before the focus went, and the picture was back on it. */
    @Test fun aSlowPhonesLateFocusUncoversNothing() {
        lock(true); val c = open(); val a = c.get(); c.windowFocusChanged(true)
        val picture = Dialog(a).apply { setContentView(FrameLayout(a)); show() }; idle(); val v = picture.window!!.decorView; focus(v); idle(); assertTrue("the picture has the focus", v.hasWindowFocus())
        says("recentapps"); c.topActivityResumed(false); assertEquals(0f, v.alpha)
        idle(5_000); assertEquals("still held", 0f, v.alpha); assertTrue(a.cover.on)
        c.back(); idle(200); assertEquals(1f, v.alpha); assertFalse(a.cover.on); picture.dismiss()
    }

    /** The swipe's first touch closes a menu, which hands the focus to the main window: before or after Android says that the app isn't on top. */
    @Test fun aMenuThatClosesUnderTheSwipeUncoversNothing() {
        lock(true); val c = open(); val a = c.get()
        for (topGoesFirst in listOf(true, false)) {
            c.windowFocusChanged(false); idle(); says("recentapps"); assertTrue(a.cover.on)
            if (topGoesFirst) c.topActivityResumed(false)
            c.windowFocusChanged(true); idle(); assertTrue("the list is coming, top goes first: $topGoesFirst", a.cover.on)
            c.topActivityResumed(false); idle(5_000); assertTrue(a.cover.on); c.windowFocusChanged(false); idle(60_000); assertTrue(a.cover.on)
            c.back(); assertFalse(a.cover.on); idle(400)
        }
    }

    /** Home from the list, or another app: it was away, and locks by its time as before. */
    @Test fun leavingFromTheListLocksAsBefore() {
        lock(true, afterS = 0); val c = open(); c.toTheList(); c.pause().stop(); idle(500); c.start().resume(); c.back(); idle()
        assertTrue("at once", app.graph.locked.value); assertFalse(c.get().cover.on)
        lock(true, afterS = 300); c.toTheList(); c.pause().stop(); idle(500); c.start().resume(); c.back(); assertFalse("five minutes", app.graph.locked.value)
    }
}
