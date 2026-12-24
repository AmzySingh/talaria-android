package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #184, #193: Projects is in the menu at the top; agent filter chips get the full row width unclipped. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ChatListProjectsLayoutTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness

    @After fun tearDown() {
        local.close()
        cloud.close()
    }

    private fun settle(ms: Long = 800) {
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun show(vararg agents: Pair<String, FakeHermes>, fontScale: Float = 1f) {
        h = UiHarness(*agents)
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                TalariaTheme { TalariaRoot(h.graph) }
            }
        }
        until { hasTag("newChat") && h.graph.health.status.value.size == agents.size }
        settle()
    }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()

    private fun overlaps(a: DpRect, b: DpRect): Boolean {
        val ox = a.left.value < b.right.value - 0.5f && b.left.value < a.right.value - 0.5f
        val oy = a.top.value < b.bottom.value - 0.5f && b.top.value < a.bottom.value - 0.5f
        return ox && oy
    }

    private fun assertNoOverflow(text: String) {
        val layouts = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { n ->
            n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.let { a ->
                mutableListOf<TextLayoutResult>().also { a.action!!(it) }.singleOrNull()
            }
        }
        assertTrue("Expected text layout for '$text'", layouts.isNotEmpty())
        assertTrue(
            "'$text' overflowed: $layouts",
            layouts.none { it.didOverflowHeight || (it.didOverflowWidth && it.size.width >= it.layoutInput.constraints.maxWidth) },
        )
    }

    @Test
    fun agentFilterChipsFitUnclippedOnPortraitAndProjectsIsInTheMenu() {
        show("Homelab Agent" to local, "AtomGPU Agent" to cloud)

        // Unclipped bounds: getBoundsInRoot() is already cut to the scrolling row, so it can't see clipping.
        val allChip = compose.onNodeWithText("All").assertIsDisplayed().getUnclippedBoundsInRoot()
        val homelabChip = compose.onNodeWithTag("filter-Homelab Agent").assertIsDisplayed().getUnclippedBoundsInRoot()
        val gpuChip = compose.onNodeWithTag("filter-AtomGPU Agent").assertIsDisplayed().getUnclippedBoundsInRoot()
        for ((name, node) in listOf("All" to compose.onNodeWithText("All"),
            "Homelab Agent" to compose.onNodeWithTag("filter-Homelab Agent"),
            "AtomGPU Agent" to compose.onNodeWithTag("filter-AtomGPU Agent"))) {
            val clipped = node.getBoundsInRoot()
            val full = node.getUnclippedBoundsInRoot()
            assertEquals("$name chip is clipped ($clipped vs $full)", (full.right - full.left).value, (clipped.right - clipped.left).value, 0.5f)
        }
        // All three filter chips fit completely unclipped inside the 390 dp portrait width.
        assertTrue("All chip bounds: $allChip", allChip.left.value >= 0f && allChip.right.value <= 390.5f)
        assertTrue("Homelab Agent chip bounds: $homelabChip", homelabChip.left.value >= allChip.right.value && homelabChip.right.value <= 390.5f)
        assertTrue("AtomGPU Agent chip bounds: $gpuChip", gpuChip.left.value >= homelabChip.right.value && gpuChip.right.value <= 390.5f)
        assertNoOverflow("All")
        assertNoOverflow("Homelab Agent")
        assertNoOverflow("AtomGPU Agent")

        // Projects is in the menu above them (#193); opening it asks the agents for nothing.
        val menu = compose.onNodeWithTag("listMenu").assertIsDisplayed().getBoundsInRoot()
        assertTrue("$menu over $gpuChip", menu.bottom.value <= gpuChip.top.value + 0.5f && menu.right.value <= 390.5f)
        assertTrue((local.requests + cloud.requests).none { it.method == "POST" })
        compose.fromListMenu("Projects")
        until { has("New project") }
    }

    @Test
    fun projectsIsHiddenWithSingleAgent() {
        show("Homelab Agent" to local)
        compose.onNodeWithTag("listMenu").performClick(); compose.waitForIdle()
        fun offered(item: String) = compose.onAllNodes(hasTestTag("menu-$item"), useUnmergedTree = true).fetchSemanticsNodes().size
        assertEquals(listOf(0, 1, 1, 1), listOf("Projects", "Saved", "Agents", "App settings").map(::offered))
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun topStaysUncrowdedAt320dpAnd2xFontScale() {
        show("Homelab Agent" to local, "AtomGPU Agent" to cloud, fontScale = 2.0f)
        val items = listOf("title" to compose.onNodeWithText("Chats"), "scheduled" to compose.onNodeWithTag("openScheduled"), "search" to compose.onNodeWithTag("openSearch"), "menu" to compose.onNodeWithTag("listMenu"))
            .map { (n, node) -> n to node.assertIsDisplayed().getBoundsInRoot() }
        val allChip = compose.onNodeWithText("All").assertIsDisplayed().getBoundsInRoot()
        for ((name, b) in items) {
            assertTrue("$name out of 320dp bounds: $b", b.left.value >= 0f && b.right.value <= 320.5f)
            assertTrue("$name must stay above the chips ($b vs $allChip)", b.bottom.value <= allChip.top.value + 0.5f)
            if (name != "title") assertTrue("$name touch target >= 48dp: $b", (b.right - b.left).value >= 48f && (b.bottom - b.top).value >= 48f)
        }
        for (i in items.indices) for (j in i + 1 until items.size) assertFalse("${items[i]} overlaps ${items[j]}", overlaps(items[i].second, items[j].second))
        assertNoOverflow("Chats")
        compose.onNodeWithTag("newChat").assertIsDisplayed()
        val listBounds = compose.onNodeWithTag("chatList").getBoundsInRoot()
        assertTrue("Chat list keeps usable height: $listBounds", (listBounds.bottom - listBounds.top).value >= 150f)
    }
}
