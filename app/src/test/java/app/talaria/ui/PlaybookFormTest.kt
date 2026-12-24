package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import app.talaria.chat.Playbook
import app.talaria.ui.chat.MakeReusableView
import app.talaria.ui.chat.PlaybookForm
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #118 review r1: the form and the editor for a screen reader, a small phone at twice the text size, and the lock note. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h568dp-night-xhdpi", application = TestApp::class)
class PlaybookFormTest : UiTest() {
    @get:Rule override val compose = androidx.compose.ui.test.junit4.createComposeRule()
    private val pb = Playbook("pb1", "agent-0", "Slow service", listOf(Playbook.Part("Why is "), Playbook.Part("Plex", "Service", listOf("Plex", "Immich")), Playbook.Part(" slow?")))
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    private fun said(tag: String) = node(tag).config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }.orEmpty().joinToString(" ")
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); compose.mainClock.advanceTimeBy(500); compose.waitForIdle() }

    private fun show(fontScale: Float = 1f, content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { content() } }
    }

    @Test fun eachBoxIsNamedForAScreenReader() {
        show { PlaybookForm(pb, "Local", onReview = {}, onPin = {}, onDelete = {}, onClose = {}) }
        tap("other-0")
        assertEquals("Service", said("otherText-0"))
    }

    @Test fun theEditorsBoxesAreNamedAndItsWordsAreBigEnoughToTap() {
        show { MakeReusableView("Why is Plex slow? Look at the last 1 hour of logs.", "Local", false, onClose = {}) { _, _, _, _ -> } }
        assertEquals("Question name", said("reusableName"))
        tap("word-8")
        assertTrue(said("fieldName-0").contains("Name of field 1") && said("fieldName-0").contains("1"))
        assertTrue(said("fieldChoices-0").startsWith("Other choices for field 1"))
        val one = node("word-8").boundsInRoot; val dp = compose.density.density
        assertTrue("“1” is at least 44 dp each way: ${one.width / dp} x ${one.height / dp}", one.width / dp >= 43.9f && one.height / dp >= 43.9f)
    }

    /**
     * A 320 dp phone at large text: Delete is whole, beside or below Add to home screen. Three times the text: Robolectric's
     * letters are narrower than the phone's Inter (review r1 measured 269 dp for the label at twice), so twice fits here.
     */
    @Test fun bothButtonsFitOnASmallPhoneAtLargeText() {
        show(3f) { PlaybookForm(pb, "Local", onReview = {}, onPin = {}, onDelete = {}, onClose = {}) }
        compose.onNodeWithTag("deletePlaybook", useUnmergedTree = true).performScrollTo(); compose.waitForIdle()
        val dp = compose.density.density
        val del = node("deletePlaybook").boundsInRoot; val pin = node("pinPlaybook").boundsInRoot
        assertTrue("Delete has room: ${del.width / dp} dp", del.width / dp >= 44f && del.right / dp <= 320.5f)
        assertTrue("Add to home screen has room: ${pin.width / dp} dp", pin.width / dp >= 44f && pin.right / dp <= 320.5f)
    }

    @Test fun withTheAppLockOnItSaysTheShortcutsNameShows() {
        val lock = androidx.compose.runtime.mutableStateOf(false)
        show { PlaybookForm(pb, "Local", onReview = {}, onPin = {}, onDelete = {}, onClose = {}, lockOn = lock.value) }
        assertFalse(hasTag("pinLockNote"))
        compose.runOnIdle { lock.value = true }; compose.waitForIdle()
        assertTrue(hasTag("pinLockNote")); assertTrue(has("shows this question's name even while Talaria is locked"))
    }
}
