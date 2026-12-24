package app.talaria.ui

import android.graphics.Insets
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.ui.common.DialogAnswers
import app.talaria.ui.common.Field
import app.talaria.ui.common.FieldDialog
import app.talaria.ui.common.TextInputDialog
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/** #216: a box with a field keeps to the room the keyboard leaves. A field in a window of its own never lets Compose come to rest here, so the clock is driven by hand. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-night-xhdpi", fontScale = 2f, application = TestApp::class)
class FieldDialogTest {
    @get:Rule val compose = createComposeRule()
    private val dialog get() = ShadowDialog.getLatestDialog()!!
    private val root get() = dialog.window!!.decorView
    private fun frames(n: Int = 20) = repeat(n) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper() }
    private fun open(content: @Composable () -> Unit) { compose.mainClock.autoAdvance = false; compose.setContent { TalariaTheme { content() } }; frames() }
    private fun node(which: (SemanticsNode) -> Boolean): SemanticsNode {
        fun views(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
        return views(root).firstNotNullOf { it as? ViewRootForTest }.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).first(which)
    }
    private fun named(label: String) = node { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }
    /** The keyboard over the lowest [px] of the screen, as Android tells the window. */
    private fun keyboard(px: Int) { compose.runOnUiThread { root.dispatchApplyWindowInsets(WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, px)).setVisible(WindowInsets.Type.ime(), px > 0).build()) }; frames() }
    private fun touch(x: Float, y: Float) {
        for (a in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val t = android.os.SystemClock.uptimeMillis(); compose.runOnUiThread { val e = android.view.MotionEvent.obtain(t, t, a, x, y, 0); dialog.dispatchTouchEvent(e); e.recycle() }; frames(3)
        }
    }

    @Test fun theLastButtonCanBeBroughtAboveTheKeyboardAndComesBackDown() {
        open { FieldDialog("Which one?", {}) { repeat(3) { Field("Field $it", "", {}) }; DialogAnswers("Save", {}, {}) } }
        keyboard(740); val free = 1280 - 740
        val box = node { it.config.getOrNull(SemanticsActions.ScrollBy) != null }
        assertTrue("${box.boundsInWindow}", box.boundsInWindow.bottom <= free && box.boundsInWindow.height > 300)
        compose.runOnUiThread { box.config[SemanticsActions.ScrollBy].action!!(0f, 5000f) }; frames(60)
        val save = named("Save").boundsInWindow; assertTrue("$save", save.height >= 72 && save.bottom <= free)
        keyboard(0); assertTrue("${node { it.config.getOrNull(SemanticsActions.ScrollBy) != null }.boundsInWindow}", node { it.config.getOrNull(SemanticsActions.ScrollBy) != null }.boundsInWindow.bottom > free)
    }

    /** A phone on its side with a tall keyboard: the margins give way, so that something of the box still shows. */
    @Test fun whereLittleIsFreeTheBoxHasNearlyAllOfIt() {
        open { FieldDialog("Which one?", {}) { repeat(3) { Field("Field $it", "", {}) }; DialogAnswers("Save", {}, {}) } }
        keyboard(1280 - 80); val box = node { it.config.getOrNull(SemanticsActions.ScrollBy) != null }.boundsInWindow
        assertTrue("$box", box.height >= 68 && box.bottom <= 80)
    }

    /** What the fault came from: a window that followed the box's size, and that Android moved for the keyboard. */
    @Test fun aChatsNameIsAskedInAWindowOfTheWholeScreen() {
        val said = mutableListOf<String>(); open { TextInputDialog("Rename chat", " Disks ", "Save", { said += it }, {}) }
        val a = dialog.window!!.attributes
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT to ViewGroup.LayoutParams.MATCH_PARENT, a.width to a.height)
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, a.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
        compose.runOnUiThread { named("Save").config[SemanticsActions.OnClick].action!!() }; assertEquals(listOf("Disks"), said)
    }
    @Test fun noNameNoSave() { open { TextInputDialog("Rename chat", "", "Save", {}, {}) }; assertTrue(named("Save").config.contains(SemanticsProperties.Disabled)) }

    @Test fun aTapBesideTheBoxClosesItAndOneOnItDoesnt() {
        var closed = 0; open { FieldDialog("Which one?", { closed++ }) { Field("A field", "", {}) } }
        val title = named("Which one?").boundsInWindow
        touch(title.left + 4, title.top - 8); assertEquals("on the box itself", 0, closed)
        touch(320f, 60f); assertEquals("beside it", 1, closed)
    }
    /** "Which pages?" waits for an answer: nothing can be sent meanwhile, so a stray tap mustn't give one. */
    @Test fun unlessTheBoxNeedsAnAnswer() {
        var closed = 0; open { FieldDialog("Which one?", { closed++ }, tapOutside = false) { Field("A field", "", {}) } }
        touch(320f, 60f); assertEquals(0, closed)
        touch(-50f, 300f); assertEquals("outside its window", 0, closed)
    }
}
