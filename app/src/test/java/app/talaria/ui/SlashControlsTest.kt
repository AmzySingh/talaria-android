package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.api.Skill
import app.talaria.ui.chat.BUILT_IN_ITEMS
import app.talaria.ui.chat.SlashItem
import app.talaria.ui.chat.SlashMenu
import app.talaria.ui.chat.slashItems
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h568dp-mdpi", application = TestApp::class)
class SlashControlsTest {
    @get:Rule val compose = createComposeRule()

    private fun readable(scale: Float) {
        val skill = SlashItem("/a-very-long-skill-name-that-cannot-take-the-whole-row", "Check every host and explain the result in full.", "Skill")
        var picked: SlashItem? = null
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                TalariaTheme { SlashMenu(BUILT_IN_ITEMS.filter { it.cmd in listOf("/retry", "/branch") } + skill) { picked = it } }
            }
        }
        compose.onNodeWithText("Commands").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("Skills").performScrollTo().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("Command").assertDoesNotExist()
        for (item in BUILT_IN_ITEMS.filter { it.cmd in listOf("/retry", "/branch") } + skill) {
            compose.onNodeWithText(item.desc, useUnmergedTree = true).performScrollTo()
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(item.desc, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse("Full description is visible: ${item.cmd}", layouts.single().hasVisualOverflow)
            assertTrue("Description wraps", layouts.single().lineCount > 1)
            val row = compose.onNodeWithTag("slash-${item.cmd}").fetchSemanticsNode()
            assertTrue(row.size.height >= 48)
            assertEquals(Role.Button, row.config[SemanticsProperties.Role])
            val name = compose.onNodeWithText(item.cmd, useUnmergedTree = true).fetchSemanticsNode()
            assertTrue("The name leaves room for the description", name.size.width < row.size.width * 0.45f)
            compose.onNodeWithTag("slash-${item.cmd}").performClick()
            assertEquals(item, picked)
        }
    }

    @Test fun descriptionsAndSectionHeadersAtOneAndAHalfText() = readable(1.5f)
    @Test fun descriptionsAndBoundedSkillAtTwiceText() = readable(2f)

    private fun filtered(draft: String, heading: String?, item: String?) {
        val items = slashItems(draft, listOf(Skill("disk-report", "Report disk space")))
        compose.setContent { TalariaTheme { SlashMenu(items) {} } }
        for (label in listOf("Commands", "Skills")) {
            if (label == heading) compose.onNodeWithText(label).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            else compose.onNodeWithText(label).assertDoesNotExist()
        }
        if (item != null) {
            compose.onNodeWithTag("slash-$item").assertIsDisplayed()
            compose.onNodeWithText("No matching command").assertDoesNotExist()
            assertEquals(listOf(item), items.map { it.cmd })
        } else {
            assertTrue(items.isEmpty())
            compose.onNodeWithText("No matching command").assertIsDisplayed()
        }
    }

    @Test fun commandsOnlyHasNoSkillsHeading() = filtered("/r", "Commands", "/retry")
    @Test fun skillsOnlyHasNoCommandsHeading() = filtered("/d", "Skills", "/disk-report")
    @Test fun noMatchesHasNeitherHeading() = filtered("/missing", null, null)

    /** SEND-17: a skill is found by any part of its name; those that begin with it come first. One letter only matches beginnings. */
    @Test fun aSkillIsFoundByAnyPartOfItsName() {
        val skills = listOf(Skill("code-review", "Reads a change"), Skill("review-notes", "Reads notes"))
        assertEquals(listOf("/review-notes", "/code-review"), slashItems("/Review", skills).map { it.cmd })
        assertEquals("skills first", listOf("/review-notes", "/retry"), slashItems("/r", skills).map { it.cmd })
    }

    /** WRITE-12: skills first. The word of a command of the app's stays the app's, listed or not: no skill of that name offers to send it. */
    @Test fun aSkillNeverTakesACommandsWord() {
        val skills = listOf(Skill("Stop", "Something else"), Skill("stop-services", "Stops them"))
        assertEquals(listOf("/stop-services", "/stop"), slashItems("/s", skills).map { it.cmd })
        assertEquals(listOf("/stop-services"), slashItems("/stop", skills, hidden = setOf("/stop")).map { it.cmd })
    }

    @Test fun theMenuLeavesRoomForTheDraftAndBothButtons() {
        val fake = FakeHermes()
        try {
            fake.newSession("Controls")
            val h = UiHarness("Local" to fake)
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    TalariaTheme { Box(Modifier.height(400.dp)) { TalariaRoot(h.graph) } }
                }
            }
            compose.waitUntil(8_000) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                compose.onAllNodesWithText("Controls").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Controls").performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithTag("composer").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("composer").performTextInput("/")
            compose.onNodeWithTag("slashMenu").assertIsDisplayed()
            for (label in listOf("Send", "Voice input")) {
                val button = compose.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode()
                assertTrue("Full button is reachable", button.boundsInRoot.height >= 48 && button.boundsInRoot.width >= 48)
            }
            assertTrue("A full-size draft stays reachable", compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot.height >= 48)
            compose.onNodeWithText("Copy chat, end this one", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        } finally { fake.close() }
    }
}
