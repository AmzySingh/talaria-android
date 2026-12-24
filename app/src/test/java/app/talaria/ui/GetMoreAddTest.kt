package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.talaria.home.AddToPhone
import app.talaria.ui.settings.GetMoreScreen
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.12.3 (EYES-2): "Add" always ends in a plain word: added, there already, refused, or how to do it by hand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-night-xhdpi", application = TestApp::class)
class GetMoreAddTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private class Phone(var placed: Int = 0, var canPin: Boolean = true, override val asksTiles: Boolean = true) : AddToPhone {
        val asked = mutableListOf<String>(); var answer = AddToPhone.Answer.Added
        override fun widgets() = placed
        override fun askWidget() = canPin.also { asked += "widget" }
        override fun askTile(tile: AddToPhone.Tile, done: (AddToPhone.Answer) -> Unit) { asked += tile.name; done(answer) }
    }
    private fun show(p: Phone, scale: Float = 1f) = compose.setContent {
        val d = androidx.compose.ui.platform.LocalDensity.current
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, scale)) { TalariaTheme { GetMoreScreen(pickAgent = true, onBack = {}, add = p) } }
    }
    private fun said(t: String) = compose.onAllNodes(hasTestTag("$t-said"), useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.config?.get(SemanticsProperties.Text)?.joinToString { it.text }
    private fun add(t: String) { compose.onNodeWithTag(t).performScrollTo().performClick(); compose.waitForIdle() }

    @Test fun theWidgetIsAskedForAndSaysWhenItIsThere() {
        val p = Phone(); show(p); assertEquals(null, said("addWidget")); add("addWidget")
        assertEquals(listOf("widget"), p.asked); assertTrue(said("addWidget")!!, "hold an empty spot" in said("addWidget")!!)
        p.placed = 1; compose.mainClock.advanceTimeBy(1_000); until { said("addWidget") == "It’s on your home screen." }
    }
    @Test fun aHomeScreenThatCantBeAskedSaysHow() { show(Phone(canPin = false)); add("addWidget"); assertTrue(said("addWidget")!!.let { "can’t be asked" in it && "choose Widgets" in it }) }
    @Test fun oneThatIsThereAlreadySaysSo() { show(Phone(placed = 1)); assertEquals("It’s on your home screen.", said("addWidget")) }
    @Test fun aTileSaysHowItWent() {
        val p = Phone(); show(p)
        for ((a, w) in mapOf(AddToPhone.Answer.Added to "Added to your quick settings.", AddToPhone.Answer.Already to "already", AddToPhone.Answer.No to "Not added.", AddToPhone.Answer.Failed to "couldn’t be asked")) {
            p.answer = a; add("addTile-Note"); assertTrue("$a: ${said("addTile-Note")}", w in said("addTile-Note")!!)
        }
        assertEquals("the other one isn't said to be added", null, said("addTile-Tasks")); assertEquals(setOf("Note"), p.asked.toSet())
    }
    /** Before Android 13 a tile can't be asked for: how to add it is there at once, and no button that does nothing. */
    @Test fun beforeAndroid13ItSaysHow() {
        show(Phone(asksTiles = false), scale = 2f); assertTrue("“Quick note”" in said("addTile-Note")!! && "“Talaria”" in said("addTile-Tasks")!!)
        for (t in listOf("addTile-Note", "addTile-Tasks")) assertFalse(compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty())
    }
}
