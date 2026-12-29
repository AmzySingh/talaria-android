package app.talaria

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager.LayoutParams
import android.view.inspector.WindowInspector
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.talaria.ui.chat.Wings
import app.talaria.ui.theme.T
import kotlin.math.roundToInt

/**
 * §9: with the app lock on, the card in the list of recent apps shows only the folded wing. Straight from the app that card is the running
 * app itself, drawn small, still resumed and not locked yet; FLAG_SECURE blanks only the picture Android takes of it later.
 *
 * The moment is Android's own word that the list is coming ([LIST]): Android 14 to 16 give it at the button and as the swipe starts,
 * before the app gets smaller, and for nothing else. The focus also goes for the notification shade and the phone's own questions, being
 * on top also to an app side by side with this one, and onPause doesn't come on this way.
 *
 * Every window of the app is hidden, whatever opened it: the main one under [RecentsCoverPage], the others (sheets, dialogs, menus, the
 * full screen picture) are drawn as nothing, and a window of our own lies over them all ([lid]). None is closed, so all is as it was once the
 * app is in front again ([show]).
 */
class RecentsCover(private val activity: Activity, /** The lock is on, or not known to be off. */ private val mayBeOn: () -> Boolean) {
    /** The main window shows the cover. */
    var on by mutableStateOf(false); private set
    /** From Android's word until the app is in front again. */
    var covered = false; private set

    private class Was(val alpha: Float, val touchable: Boolean, val read: Int)
    private val others = LinkedHashMap<View, Was>()
    private val main get() = activity.window.decorView
    private val content get() = activity.findViewById<View>(android.R.id.content)
    private val keyboard get() = activity.getSystemService(InputMethodManager::class.java)
    /** The box the keyboard was up for. */
    private var typing: View? = null
    private var hiddenAt = 0L
    /** Until then a touch reaches nothing. */
    private var eatsUntil = 0L
    private var eats = false
    private var stopped = false
    /** The other windows take touches again. */
    private var touchesBack: Runnable? = null

    /**
     * On top of the screen, as Android tells it: "no more" comes with its word that the list is coming. The focus alone says nothing: it may go
     * seconds later (a slow phone, the finger still on the card), and a menu that closes under the swipe hands it to the main window.
     */
    private var top = false
    /** No window of the app has had the focus since the word. */
    private var away = false
    fun onTop(yes: Boolean) { top = yes; if (yes) show() }

    /**
     * The same page once more as a window on top of the others. A menu closes at the swipe's first touch, just before the word comes: its window
     * is gone for the app, but Android keeps its last picture on the card until the list is left. It takes no touch, no focus, and dims nothing.
     */
    private class Lid(c: Context) : FrameLayout(c)
    private var lid: Lid? = null
    private fun lidOn() {
        if (lid != null || !main.isAttachedToWindow) return
        val gold = T.gold
        val wing = ImageView(activity).apply { setImageResource(R.drawable.widget_wings_folded); setColorFilter(gold.toArgb()) }
        val page = Lid(activity).apply { setBackgroundColor(T.bg.toArgb()); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        val dp = activity.resources.displayMetrics.density; page.addView(wing, FrameLayout.LayoutParams((56 * dp).roundToInt(), (56 * dp * 22 / 26).roundToInt(), Gravity.CENTER))
        val how = LayoutParams().apply {
            copyFrom(main.layoutParams as LayoutParams) // the system bars' look, and secure as it is
            type = LayoutParams.TYPE_APPLICATION; format = PixelFormat.TRANSLUCENT; windowAnimations = 0; title = "RecentsCover"
            flags = flags or LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE
        }
        // Without it the rest still covers: only what a closing window left behind could be seen.
        runCatching { activity.windowManager.addView(page, how); lid = page }
    }
    /** Seen through at once, and away once Android moves nothing any more: it would keep this window's last picture too. "Attached" only from its first drawing. */
    private fun lidOff(now: Boolean) {
        val page = lid ?: return; lid = null; page.alpha = 0f
        val off = Runnable { if (page.parent != null) activity.windowManager.removeViewImmediate(page) }
        if (now) off.run() else main.postDelayed(off, SETTLES_MS)
    }

    /** Not held up by the app's own drawing: while something moves, as a menu that closes, an ordinary message can wait for many frames. */
    private val atOnce = Handler.createAsync(Looper.getMainLooper())
    private val listComes = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { if (i.getStringExtra("reason") == LIST) hide() }
    }

    /** Only while the app can be seen; once stopped, the card is Android's own picture of it, a blank one. */
    fun onStart() {
        if (stopped) { stopped = false; typing = null; show() } // really left, and back (beside another app it may not be told that it's on top)
        ContextCompat.registerReceiver(activity, listComes, IntentFilter("android.intent.action.CLOSE_SYSTEM_DIALOGS"), null, atOnce, ContextCompat.RECEIVER_NOT_EXPORTED)
        if (covered) hideOthers.run()
    }
    fun onStop() { stopped = true; activity.unregisterReceiver(listComes); main.removeCallbacks(hideOthers); lidOff(true) }

    /** The list is coming. Also for a screen made again while it is there. */
    fun hide() {
        if (covered || !mayBeOn()) return
        touchesBack?.let { main.removeCallbacks(it); it.run() } // before each window's own setting is read
        covered = true; hiddenAt = SystemClock.uptimeMillis(); main.removeCallbacks(showMain); on = true; away = false
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // The keyboard is on the card too, and offers words by what is being typed.
        val typed = WindowInspector.getGlobalWindowViews().firstOrNull { it.hasWindowFocus() }
        if (typed != null && ViewCompat.getRootWindowInsets(typed)?.isVisible(WindowInsetsCompat.Type.ime()) == true) { typing = typed.findFocus(); keyboard.hideSoftInputFromWindow(typed.windowToken, 0) }
        hideOthers.run(); lidOn()
    }

    /** All the other windows, and one that opens meanwhile. */
    private val hideOthers = object : Runnable {
        override fun run() {
            if (!covered) return
            val all = WindowInspector.getGlobalWindowViews()
            val since = SystemClock.uptimeMillis() - hiddenAt; val focused = all.any { it.hasWindowFocus() }; if (!focused) away = true
            // Before Android 14 the app stays on top in the list: there the focus goes and comes back. Never gone: the list didn't come, but it
            // may be only late, so a longer wait.
            if (top && focused && since > if (away) COMES_MS else NEVER_CAME_MS) return show()
            all.forEach { w ->
                val how = w.layoutParams as? LayoutParams
                if (w === main || w is Lid || w in others || how == null || !w.isAttachedToWindow) return@forEach
                others[w] = Was(w.alpha, how.flags and LayoutParams.FLAG_NOT_TOUCHABLE == 0, w.importantForAccessibility)
                // The view, not the window: Android gives no focus to a window with an alpha of 0, and before 14 the focus is what tells of the return.
                w.alpha = 0f; w.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                if (others.getValue(w).touchable) touchable(w, false) // a touch goes to the main window, which takes none: [eats]
            }
            main.removeCallbacks(this); main.postDelayed(this, if (since < 1_000) 16 else 100)
        }
    }

    private fun touchable(w: View, yes: Boolean) {
        if (!w.isAttachedToWindow) return
        val how = w.layoutParams as LayoutParams; how.flags = if (yes) how.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv() else how.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        activity.windowManager.updateViewLayout(w, how)
    }

    /** In front again: all is where it was. */
    fun show() {
        if (!covered) return
        covered = false; val now = SystemClock.uptimeMillis(); eatsUntil = now + SETTLES_MS; main.removeCallbacks(hideOthers)
        others.forEach { (w, was) -> w.alpha = was.alpha; w.importantForAccessibility = was.read }; lidOff(false)
        val again = others.filterValues { it.touchable }.keys.toList()
        if (again.isNotEmpty()) touchesBack = Runnable { touchesBack = null; eatsUntil = SystemClock.uptimeMillis() + TAKES_MS; again.forEach { touchable(it, true) } }.also { main.postDelayed(it, SETTLES_MS) }
        // Another window first, then what is under it: else the chat would flash up before the picture that is open over it.
        if (others.isEmpty()) showMain.run() else main.postDelayed(showMain, UNDER_LATER_MS)
        others.clear()
        typing?.let { typing = null; keyboardBack(it, now) }
    }
    /** Android takes this only from a window that has the focus, which comes a moment later. */
    private fun keyboardBack(box: View, since: Long) {
        if (covered || !box.isAttachedToWindow || SystemClock.uptimeMillis() > since + COMES_MS) return
        if (box.hasWindowFocus()) keyboard.showSoftInput(box, 0) else main.postDelayed({ keyboardBack(box, since) }, 16)
    }
    private val showMain = Runnable { on = false; content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO }

    /** A touch on the main window that began on the cover, or before what is under it could be seen: nothing gets it. */
    fun takes(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) eats = covered || touchesBack != null || e.eventTime < eatsUntil
        return eats
    }

    companion object {
        const val LIST = "recentapps"
        const val COMES_MS = 1_500L
        const val NEVER_CAME_MS = 4_000L
        const val UNDER_LATER_MS = 150L
        const val SETTLES_MS = 300L
        /** Until Android has given a window its touches again: before that they would go to what is under it. */
        const val TAKES_MS = 100L
    }
}

/** The lock screen's look without its words: the folded wing on the background. */
@Composable
fun RecentsCoverPage(cover: RecentsCover) {
    if (cover.on) Box(Modifier.fillMaxSize().background(T.bg).testTag("recentsCover"), contentAlignment = Alignment.Center) { Wings(56.dp, folded = true, quiet = true) }
}
