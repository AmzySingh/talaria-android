package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** §5.2: swipe a row for Archive and Delete; every agent on its chip at the top. */
class ChatListTest : UiTest() {
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher

    private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun show(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), fontScale: Float = 1f) {
        h = UiHarness(*agents)
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } }
        }
    }

    private fun chats(n: Int = 3): List<FakeHermes.Session> {
        val now = System.currentTimeMillis() / 1000.0
        val list = (0 until n).map { i -> local.newSession("Chat $i").also { it.lastActive = now - i } }
        show()
        waitFor("Chat 0")
        compose.waitUntil(8000) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); h.graph.health.status.value["agent-0"].let { it?.reach == app.talaria.ui.agents.Reach.Online && it.version != null } } // the first refresh is over (#203: online alone comes with the first good answer)
        idle()
        return list
    }

    private fun row(s: FakeHermes.Session) = compose.onNodeWithTag("row-${s.id}")
    private fun swipeOpen(s: FakeHermes.Session) { row(s).performTouchInput { swipeLeft(durationMillis = 300) }; idle() }
    private fun isOpen() = count("swipeArchive") == 1 && count("swipeDelete") == 1
    private fun isClosed() = count("swipeArchive") == 0 && count("swipeDelete") == 0

    @Test fun aSwipeOnlyReveals() {
        val (a) = chats()
        assertTrue(isClosed())
        row(a).performTouchInput { swipe(centerRight, centerRight.copy(x = centerRight.x - 90f), durationMillis = 1500) } // a small nudge
        idle()
        assertTrue("springs back", isClosed())
        row(a).performTouchInput { swipeLeft(durationMillis = 60) } // as long and fast as it gets
        idle()
        assertTrue(isOpen())
        compose.onRoot().captureRoboImage("../docs/screenshots/20-swipe-row.png")
        idle(3000)
        assertTrue(local.sessions.containsKey(a.id) && !a.archived && has("Chat 0"))
        assertTrue(local.requests.none { it.method == "PATCH" || it.method == "DELETE" })
    }

    @Test fun archiveButtonArchivesWithUndo() {
        val (a) = chats()
        swipeOpen(a)
        compose.onNodeWithTag("swipeArchive").performClick()
        waitFor("Chat archived")
        assertTrue(a.archived && count("row-${a.id}") == 0)
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(5000) { !a.archived }
        compose.waitUntil(5000) { count("row-${a.id}") == 1 }
        idle()
        assertTrue(isClosed())
    }

    @Test fun deleteButtonAsksFirstAndCancelKeepsTheChat() {
        val (a) = chats()
        swipeOpen(a)
        compose.onNodeWithTag("swipeDelete").performClick()
        waitFor("Delete this chat?")
        compose.onNodeWithText("Cancel").performClick()
        idle()
        assertTrue(local.sessions.containsKey(a.id) && isClosed() && count("row-${a.id}") == 1)
        swipeOpen(a)
        compose.onNodeWithTag("swipeDelete").performClick()
        waitFor("Delete this chat?")
        compose.onNode(hasText("Delete") and androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasTestTag("swipeDelete").not()).performClick()
        compose.waitUntil(5000) { !local.sessions.containsKey(a.id) }
        compose.waitUntil(5000) { count("row-${a.id}") == 0 }
    }

    @Test fun aFailedArchiveOrDeleteBringsTheRowBackClosed() {
        val (a) = chats()
        swipeOpen(a)
        local.reachable = false
        compose.onNodeWithTag("swipeArchive").performClick()
        waitFor("Can't reach Local")
        compose.waitUntil(5000) { count("row-${a.id}") == 1 }
        idle()
        assertTrue(isClosed())
        swipeOpen(a)
        compose.onNodeWithTag("swipeDelete").performClick()
        waitFor("Delete this chat?")
        compose.onNodeWithText("Delete").performClick()
        idle()
        assertTrue(local.sessions.containsKey(a.id) && count("row-${a.id}") == 1 && isClosed())
    }

    @Test fun onlyOneRowIsOpen() {
        val (a, b) = chats()
        swipeOpen(a); swipeOpen(b)
        assertTrue(isOpen())
        compose.onNodeWithTag("swipeArchive").performClick()
        compose.waitUntil(5000) { b.archived }
        assertTrue(!a.archived)
    }

    @Test fun tappingTheOpenRowClosesItInsteadOfOpeningTheChat() {
        val (a) = chats()
        swipeOpen(a)
        row(a).performTouchInput { click(androidx.compose.ui.geometry.Offset(20f, centerY)) }
        idle()
        assertTrue(isClosed() && count("composer") == 0)
        row(a).performClick()
        compose.waitUntil(5000) { count("composer") == 1 }
    }

    @Test fun touchingElsewhereScrollingAndBackCloseIt() {
        val all = chats(25)
        swipeOpen(all[0])
        compose.onNodeWithText("Chats").performTouchInput { down(center); up() }
        idle(); assertTrue(isClosed())
        swipeOpen(all[0])
        compose.onNodeWithTag("chatList").performTouchInput { swipeUp(durationMillis = 300) }
        idle(); assertTrue(isClosed())
        swipeOpen(all.drop(5).first { c -> compose.onAllNodes(hasTestTag("row-${c.id}")).fetchSemanticsNodes().any { it.boundsInRoot.center.y in 500f..1200f } })
        compose.runOnUiThread { backs.onBackPressed() }
        idle(); assertTrue(isClosed())
        assertTrue(count("chatList") == 1)
    }

    @Test fun searchingAndRefreshingCloseIt() {
        val (a) = chats()
        swipeOpen(a)
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("Chat")
        idle(); assertTrue(isClosed())
        swipeOpen(a)
        compose.onNodeWithTag("chatList").performTouchInput { swipe(topCenter, bottomCenter, durationMillis = 400) } // pull to refresh still works
        idle()
        assertTrue(isClosed())
        assertTrue(local.requests.count { it.path == "/api/sessions" && it.method == "GET" } >= 2)
    }

    @Test fun aReorderKeepsTheButtonsOnTheSameChat() {
        val order = androidx.compose.runtime.mutableStateListOf("a", "b", "c")
        val archived = mutableListOf<String>()
        val state = app.talaria.ui.list.SwipeState()
        compose.setContent {
            TalariaTheme {
                androidx.compose.foundation.lazy.LazyColumn {
                    items(order.size, key = { order[it] }) { i ->
                        val k = order[i]
                        app.talaria.ui.list.SwipeRow(k, state, onArchive = { archived += k }, onDelete = {}) {
                            androidx.compose.material3.Text("Row $k", androidx.compose.ui.Modifier.fillMaxWidth().height(64.dp).testTag("row-$k"))
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("row-b").performTouchInput { swipeLeft(durationMillis = 300) }
        idle()
        assertEquals("b", state.openKey)
        compose.runOnIdle { order.clear(); order.addAll(listOf("b", "c", "a")) }
        idle()
        assertTrue(isOpen())
        val button = compose.onNodeWithTag("swipeArchive").fetchSemanticsNode().boundsInRoot
        val rowB = compose.onNodeWithTag("row-b").fetchSemanticsNode().boundsInRoot
        assertEquals(rowB.top, button.top, 1f)
        compose.onNodeWithTag("swipeArchive").performClick()
        assertEquals(listOf("b"), archived)
    }

    @Test fun longPressAndScreenReaderActionsOfferTheSameTwo() {
        val (a) = chats()
        val actions = row(a).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)!!
        assertEquals(listOf("Archive", "Delete"), actions.map { it.label })
        compose.runOnUiThread { actions[1].action() }
        waitFor("Delete this chat?")
        assertTrue(local.sessions.containsKey(a.id))
        compose.onNodeWithText("Cancel").performClick(); idle()
        row(a).performTouchInput { longClick() }
        waitFor("Rename")
        listOf("Pin", "Archive", "Delete…").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText("Archive").performClick()
        compose.waitUntil(5000) { a.archived }
    }

    // ---- header ----

    /** #193: a chip for each agent, its name whole, by a swipe if they don't all fit; its trouble is said on it. Projects is in the menu above them. */
    @Test fun longNamesShowInFullOnTheirChips() {
        show("Homelab Agent" to local, "AtomGPU Agent" to cloud); waitFor("AtomGPU Agent"); idle()
        val chips = listOf(compose.onNodeWithText("All"), compose.onNodeWithTag("filter-Homelab Agent"), compose.onNodeWithTag("filter-AtomGPU Agent"))
        // Unclipped bounds: getBoundsInRoot() is already cut to the scrolling row, so it can't see clipping.
        val full = chips.map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
        chips.zip(full).forEach { (n, f) -> val c = n.getBoundsInRoot(); assertEquals("clipped: $c vs $f", (f.right - f.left).value, (c.right - c.left).value, 0.5f) }
        assertTrue("$full", full.first().left.value >= 0f && full.last().right.value <= 390.5f && full.zipWithNext().all { (a, b) -> a.right.value <= b.left.value })
        for (t in listOf("All", "Homelab Agent", "AtomGPU Agent")) noOverflow(t)
        val menu = compose.onNodeWithTag("listMenu").assertIsDisplayed().getBoundsInRoot()
        assertTrue("$menu over ${full.last()}", menu.bottom.value <= full.last().top.value + 0.5f && menu.right.value <= 390.5f)
        compose.onRoot().captureRoboImage("../docs/screenshots/21-header-long-names.png")
        compose.fromListMenu("Projects"); until { has("New project") }
        assertTrue((local.requests + cloud.requests).none { it.method == "POST" })
    }

    @Test fun projectsIsHiddenWithSingleAgent() {
        show("Homelab Agent" to local)
        compose.onNodeWithTag("listMenu").performClick(); compose.waitForIdle()
        fun offered(item: String) = compose.onAllNodes(hasTestTag("menu-$item"), useUnmergedTree = true).fetchSemanticsNodes().size
        assertEquals(listOf(0, 1, 1, 1), listOf("Projects", "Saved", "Agents", "App settings").map(::offered))
    }

    private fun noOverflow(text: String) {
        val layouts = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { n ->
            n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.let { a -> mutableListOf<TextLayoutResult>().also { a.action!!(it) }.singleOrNull() }
        }
        assertTrue("no text layout for '$text'", layouts.isNotEmpty())
        assertTrue("'$text' overflowed: $layouts", layouts.none { it.didOverflowHeight || (it.didOverflowWidth && it.size.width >= it.layoutInput.constraints.maxWidth) })
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun manyAgentsAreAllThere() {
        val names = (1..14).map { "Agent number $it" }
        show(*names.map { it to local }.toTypedArray(), fontScale = 1.6f); waitFor("Agent number 1"); idle()
        val row = compose.onNode(androidx.compose.ui.test.hasScrollToIndexAction() and hasTestTag("chatList").not())
        names.forEachIndexed { i, n -> row.performScrollToIndex(i + 1); compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); runCatching { compose.onNodeWithTag("filter-$n").assertIsDisplayed() }.isSuccess } }
        compose.onNodeWithTag("listMenu").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun aNarrowPhoneWithLargeTextStillShowsTheWholeTop() {
        show("Homelab Agent" to local, "AtomGPU Agent" to cloud, fontScale = 1.6f); waitFor("Homelab Agent"); idle()
        val title = compose.onNodeWithText("Chats").fetchSemanticsNode().boundsInRoot
        val rest = listOf("openScheduled", "openSearch", "listMenu").map { compose.onNodeWithTag(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        assertTrue("$title $rest", title.right <= rest[0].left || title.bottom <= rest[0].top)
        rest.zipWithNext().forEach { (a, b) -> assertTrue("$rest", a.right <= b.left) }; assertTrue(rest.last().right <= 641f)
        compose.onRoot().captureRoboImage("../docs/screenshots/22-header-narrow-large-text.png")
    }
}
