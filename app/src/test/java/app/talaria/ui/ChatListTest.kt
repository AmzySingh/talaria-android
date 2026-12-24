package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** §5.2: swipe a row for Archive and Delete; every agent on its chip at the top. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ChatListTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    @After fun tearDown() { local.close(); cloud.close() }

    private fun count(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size
    private fun waitFor(text: String) = compose.waitUntil(8000) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); has(text) }
    private fun settle(ms: Long = 800) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }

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
        settle()
        return list
    }

    private fun row(s: FakeHermes.Session) = compose.onNodeWithTag("row-${s.id}")
    private fun swipeOpen(s: FakeHermes.Session) { row(s).performTouchInput { swipeLeft(durationMillis = 300) }; settle() }
    private fun isOpen() = count("swipeArchive") == 1 && count("swipeDelete") == 1
    private fun isClosed() = count("swipeArchive") == 0 && count("swipeDelete") == 0

    @Test fun aSwipeOnlyReveals() {
        val (a) = chats()
        assertTrue(isClosed())
        row(a).performTouchInput { swipeLeft(durationMillis = 60) } // as long and fast as it gets
        settle()
        assertTrue(isOpen())
        compose.onRoot().captureRoboImage("../docs/screenshots/20-swipe-row.png")
        settle(3000)
        assertTrue(local.sessions.containsKey(a.id) && !a.archived && has("Chat 0"))
        assertTrue(local.requests.none { it.method == "PATCH" || it.method == "DELETE" })
    }

    @Test fun aSmallNudgeSpringsBack() {
        val (a) = chats()
        row(a).performTouchInput { swipe(centerRight, centerRight.copy(x = centerRight.x - 90f), durationMillis = 1500) }
        settle()
        assertTrue(isClosed())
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
        settle()
        assertTrue(isClosed())
    }

    @Test fun deleteButtonAsksFirstAndCancelKeepsTheChat() {
        val (a) = chats()
        swipeOpen(a)
        compose.onNodeWithTag("swipeDelete").performClick()
        waitFor("Delete this chat?")
        compose.onNodeWithText("Cancel").performClick()
        settle()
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
        settle()
        assertTrue(isClosed())
        swipeOpen(a)
        compose.onNodeWithTag("swipeDelete").performClick()
        waitFor("Delete this chat?")
        compose.onNodeWithText("Delete").performClick()
        settle()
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
        settle()
        assertTrue(isClosed() && count("composer") == 0)
        row(a).performClick()
        compose.waitUntil(5000) { count("composer") == 1 }
    }

    @Test fun touchingElsewhereScrollingAndBackCloseIt() {
        val all = chats(25)
        swipeOpen(all[0])
        compose.onNodeWithText("Chats").performTouchInput { down(center); up() }
        settle(); assertTrue(isClosed())
        swipeOpen(all[0])
        compose.onNodeWithTag("chatList").performTouchInput { swipeUp(durationMillis = 300) }
        settle(); assertTrue(isClosed())
        swipeOpen(all.drop(5).first { c -> compose.onAllNodes(hasTestTag("row-${c.id}")).fetchSemanticsNodes().any { it.boundsInRoot.center.y in 500f..1200f } })
        compose.runOnUiThread { backs.onBackPressed() }
        settle(); assertTrue(isClosed())
        assertTrue(count("chatList") == 1)
    }

    @Test fun searchingAndRefreshingCloseIt() {
        val (a) = chats()
        swipeOpen(a)
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("Chat")
        settle(); assertTrue(isClosed())
        swipeOpen(a)
        compose.onNodeWithTag("chatList").performTouchInput { swipe(topCenter, bottomCenter, durationMillis = 400) } // pull to refresh still works
        settle()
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
        settle()
        assertEquals("b", state.openKey)
        compose.runOnIdle { order.clear(); order.addAll(listOf("b", "c", "a")) }
        settle()
        assertTrue(isOpen())
        val button = compose.onNodeWithTag("swipeArchive").fetchSemanticsNode().boundsInRoot
        val rowB = compose.onNodeWithTag("row-b").fetchSemanticsNode().boundsInRoot
        assertEquals(rowB.top, button.top, 1f)
        compose.onNodeWithTag("swipeArchive").performClick()
        assertEquals(listOf("b"), archived)
    }

    @Test fun longPressAndScreenReaderActionsOfferTheSameTwo() {
        val (a) = chats()
        row(a).performTouchInput { longClick() }
        waitFor("Rename")
        listOf("Pin", "Archive", "Delete…").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText("Archive").performClick()
        compose.waitUntil(5000) { a.archived }
    }

    @Test fun screenReaderActionsWorkOnAClosedRow() {
        val (a) = chats()
        val actions = row(a).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)!!
        assertEquals(listOf("Archive", "Delete"), actions.map { it.label })
        compose.runOnUiThread { actions[1].action() }
        waitFor("Delete this chat?")
        assertTrue(local.sessions.containsKey(a.id))
    }

    // ---- header ----

    /** #193: a chip for each agent, its name whole, by a swipe if they don't all fit; its trouble is said on it. */
    @Test fun longNamesShowInFullOnTheirChips() {
        show("Homelab Agent" to local, "AtomGPU Agent" to cloud); waitFor("AtomGPU Agent"); settle()
        for (n in listOf("Homelab Agent", "AtomGPU Agent")) compose.onNodeWithTag("filter-$n").assertIsDisplayed()
        compose.onRoot().captureRoboImage("../docs/screenshots/21-header-long-names.png")
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun manyAgentsAreAllThere() {
        val names = (1..14).map { "Agent number $it" }
        show(*names.map { it to local }.toTypedArray(), fontScale = 1.6f); waitFor("Agent number 1"); settle()
        val row = compose.onNode(androidx.compose.ui.test.hasScrollToIndexAction() and hasTestTag("chatList").not())
        names.forEachIndexed { i, n -> row.performScrollToIndex(i + 1); compose.waitUntil(5_000) { ShadowLooper.idleMainLooper(); runCatching { compose.onNodeWithTag("filter-$n").assertIsDisplayed() }.isSuccess } }
        compose.onNodeWithTag("listMenu").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun aNarrowPhoneWithLargeTextStillShowsTheWholeTop() {
        show("Homelab Agent" to local, "AtomGPU Agent" to cloud, fontScale = 1.6f); waitFor("Homelab Agent"); settle()
        val title = compose.onNodeWithText("Chats").fetchSemanticsNode().boundsInRoot
        val rest = listOf("openScheduled", "openSearch", "listMenu").map { compose.onNodeWithTag(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        assertTrue("$title $rest", title.right <= rest[0].left || title.bottom <= rest[0].top)
        rest.zipWithNext().forEach { (a, b) -> assertTrue("$rest", a.right <= b.left) }; assertTrue(rest.last().right <= 641f)
        compose.onRoot().captureRoboImage("../docs/screenshots/22-header-narrow-large-text.png")
    }
}
