package app.talaria.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

/** 0.0.12: chats started in other apps stand in the main list, by date among the rest, only to be read or continued in a copy. */
class OthersInListTest : UiTest() {
    private lateinit var nav: Navigator
    private lateinit var backs: OnBackPressedDispatcher
    private var started by mutableStateOf<Pair<UiHarness, Navigator>?>(null)
    private var ids = 0

    private fun now() = System.currentTimeMillis() / 1000.0
    private fun chat(title: String, source: String, ago: Double, on: FakeHermes = local, open: Boolean = false) = with(on) {
        newSession(title, "c_${++ids}").also { s ->
            s.source = source; s.addMessage(msg("user", "Question of $title")); s.addMessage(msg("assistant", "Answer of $title"))
            s.lastActive = now() - ago
            if (!open) { s.endedAt = now() - ago; s.endReason = "done" }
        }
    }
    private fun show(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), locked: Boolean = false) {
        h = UiHarness(*agents); nav = Navigator(Screen.List); started = h to nav
        if (locked) { h.graph.lock.known.value = true; h.graph.locked.value = true }
        compose.setContent {
            backs = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            TalariaTheme { started?.let { (h, nav) -> androidx.compose.runtime.key(h) { TalariaRoot(h.graph, nav = nav) } } }
        }
        until { hasTag("newChat") }
    }
    private fun restart(vararg agents: Pair<String, FakeHermes>) {
        compose.runOnUiThread { started = null }; compose.waitForIdle()
        h = UiHarness(*agents, restartOf = h); nav = Navigator(Screen.List)
        compose.runOnUiThread { started = h to nav }; until { hasTag("newChat") }
    }
    private fun closeSheet() { compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; until { !hasTag("otherSays") } }
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; compose.waitForIdle() }
    private fun row(s: FakeHermes.Session) = compose.onNodeWithTag("row-${s.id}")
    private fun shown(s: FakeHermes.Session) = hasTag("row-${s.id}")
    private fun top(s: FakeHermes.Session) = row(s).getUnclippedBoundsInRoot().top.value
    private fun words(s: FakeHermes.Session) = row(s).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(" ") { it.text }
    private fun hold(s: FakeHermes.Session) { row(s).performSemanticsAction(SemanticsActions.OnLongClick); until { hasTag("otherSays") }; idle() }
    private fun tapContinue() { compose.onNodeWithText("Continue in Talaria").performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }
    private fun forks(f: FakeHermes = local) = f.requests.filter { it.method == "POST" && it.path.endsWith("/fork") }
    private fun others(f: FakeHermes = local) = f.requests.filter { it.method == "GET" && it.path == "/api/sessions" && it.query["source"] != "api_server" }
    private fun lookAgain() = compose.runOnUiThread { h.graph.returns.value += 1 }
    private fun inChat() = nav.current is Screen.Chat && hasTag("composer")
    private fun scrollTo(i: Int) = compose.onNodeWithTag("chatList").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(i) }
    /** Every row on the way down, once each, from the top to the end. */
    private fun allTheWayDown(): List<String> {
        val seen = LinkedHashSet<String>()
        fun look() = compose.onAllNodes(SemanticsMatcher("a row") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("row-") == true }).fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.top }.forEach { seen += it.config[SemanticsProperties.TestTag].removePrefix("row-") }
        var same = 0
        while (same < 3) { // the end: nothing new, three times over, and nothing under way that could bring more
            val n = seen.size
            scrollTo((n - 3).coerceAtLeast(0)); idle(400); compose.quiet(3_000); idle(400) // from the last few seen: where it said that more is coming, a chat may stand by now
            look(); if (seen.size > n) same = 0 else same++
        }
        return seen.toList()
    }

    @Test fun theyStandByDateWithWhereTheyAreFrom() {
        val tg = chat("Dentist on Thursday", "telegram", 60.0, cloud); val mine = chat("Backup check", "api_server", 120.0); val desk = chat("Tidy the photo folders", "local", 180.0)
        val wa = chat("Shopping for Sunday", "whatsapp", 240.0, cloud).also { it.pinned = true }; val odd = chat("From elsewhere", "zork", 300.0)
        for (s in listOf("cron", "subagent", "kanban", "tool", "oneshot", "unknown")) chat("Not here $s", s, 10.0)
        show("Local" to local, "Cloud" to cloud); until { listOf(tg, mine, desk, wa, odd).all(::shown) }
        val at = listOf(tg, mine, desk, wa, odd).map(::top); assertEquals("newest first, Hermes's pin or not", at.sorted(), at); assertFalse(has("Pinned"))
        assertTrue(words(tg), "Telegram · Question of Dentist on Thursday" in words(tg)); assertTrue("Desktop or terminal · Question" in words(desk)); assertTrue("WhatsApp · " in words(wa)); assertTrue("zork · " in words(odd))
        assertFalse(" · " in words(mine)); assertFalse(has("Not here"))
        assertNull("nothing to archive or delete", row(tg).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))
        row(tg).performTouchInput { swipeLeft(durationMillis = 300) }; idle(); assertFalse(hasTag("swipeArchive") || hasTag("swipeDelete")); assertEquals("nor is it a tap", Screen.List, nav.current)
        assertTrue("nothing is unread", h.graph.news.value.unread.isEmpty()); assertFalse(has("Now"))
        compose.onNodeWithTag("filter-Local").performClick(); until { !shown(tg) }; assertTrue(shown(desk) && shown(mine) && !shown(wa))
        compose.onNodeWithText("All").performClick(); until { shown(tg) }
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("thursday question"); until { !shown(mine) }; assertTrue(shown(tg)); until { has("Searched all 5 chats.") }
        assertTrue("nothing was changed on an agent", (local.requests + cloud.requests).none { it.method != "GET" })
    }

    @Test fun oneOpensToBeReadAndBackIsWhereTheListWas() {
        val all = List(80) { chat("Chat $it", if (it % 2 == 0) "telegram" else "api_server", 60.0 * (it + 1)) }
        show(); until { shown(all[0]) && shown(all[1]) }
        scrollTo(30); until { shown(all[34]) }; idle(); val at = top(all[34])
        row(all[34]).performClick(); until { has("Answer of Chat 34") }; assertTrue(hasTag("continueHere")); assertFalse(hasTag("composer"))
        back(); until { shown(all[34]) }; idle(); assertEquals("where it was", at, top(all[34]), 1f); assertEquals(Screen.List, nav.current)
    }

    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun backOnATabletToo() {
        val s = chat("Phone chat", "telegram", 60.0); val mine = chat("Backup check", "api_server", 120.0)
        show(); until { shown(s) && shown(mine) }; row(mine).performClick(); until { has("Answer of Backup check") }
        row(s).performClick(); until { has("Answer of Phone chat") }; back(); until { shown(s) }; assertTrue("the chat beside the list is still open", has("Answer of Backup check"))
    }

    @Test fun holdingOneOffersToContinueAndNothingElse() {
        val s = chat("Phone chat", "telegram", 60.0, open = true); val mail = chat("Mail", "email", 90.0); val desk = chat("Desk", "local", 120.0)
        show(); until { shown(desk) }
        for ((c, from) in listOf(mail to "from email", desk to "from the terminal or desktop app", s to "from Telegram")) {
            hold(c); assertTrue(has("This chat is $from. You can read it here. To write in it, continue in a copy."))
            for (no in listOf("Rename", "Pin", "Archive", "Delete…", "Mark as unread")) assertTrue(no, compose.onAllNodesWithText(no).fetchSemanticsNodes().isEmpty())
            if (c !== s) closeSheet()
        }
        tapContinue(); until { has("Copy and end it") }; assertEquals("asked first", 0, forks().size); assertNull(s.endedAt); assertTrue(has("End the original and continue here?"))
        compose.onNodeWithText("Copy and end it").performClick(); until { inChat() }; assertEquals(1, forks().size)
        back(); until { hasTag("openCopy") }; back(); until { nav.current == Screen.List && hasTag("chatList") }
    }

    /** The copy stands for both, until it is gone or something is said in the original. The menu's screen shows the original always. */
    @Test fun aCopyStandsForBoth() {
        val s = chat("Dentist", "telegram", 600.0); val mine = chat("Backup check", "api_server", 60.0)
        show(); until { shown(s) }; hold(s); tapContinue(); until { inChat() }
        val copy = local.sessions.values.single { it.parentId == s.id }
        back(); back(); until { shown(copy) }; Quiet.pass(500); assertFalse("one row for both", shown(s))
        compose.fromListMenu("Other Hermes chats"); until { hasTag("other-${s.id}") }; back(); until { shown(copy) }
        // It goes on where it was.
        with(local) { s.addMessage(msg("user", "And Friday?")) }; s.lastActive = now() + 5; lookAgain(); until { shown(s) }; assertTrue(shown(copy))
        s.lastActive = now() - 600; lookAgain(); until { !shown(s) }
        // Deleted elsewhere.
        copy.archived = true; lookAgain(); until { shown(s) && !shown(copy) }; assertTrue(shown(mine))
        copy.archived = false; lookAgain(); until { shown(copy) && !shown(s) }
        row(copy).performTouchInput { swipeLeft(durationMillis = 300) }; idle(); compose.onNodeWithTag("swipeArchive").performClick(); until { shown(s) && !shown(copy) }
    }

    @Test fun withoutTheirAgentTheyStayInTheList() {
        val tg = chat("Dentist", "telegram", 60.0); val mine = chat("Backup check", "api_server", 120.0); val desk = chat("Photos", "local", 180.0)
        show(); until { shown(tg) && shown(mine) && shown(desk) }; Quiet.pass(500)
        local.reachable = false; restart("Local" to local); until { has("Local is unreachable. Showing saved chats.") }
        assertTrue(shown(tg) && shown(mine) && shown(desk)); assertTrue("Telegram · Question of Dentist" in words(tg)); val at = listOf(tg, mine, desk).map(::top); assertEquals(at.sorted(), at)
        val kept = h.folder.walkTopDown().filter { it.isFile }.filter { f -> "Answer of Dentist" in f.readBytes().toString(Charsets.ISO_8859_1) }.toList()
        assertTrue("never what was said in it: $kept", kept.isEmpty())
        // Gone from the agent meanwhile: gone here once it can be asked.
        local.sessions.remove(tg.id); local.reachable = true; lookAgain(); until { !shown(tg) }; Quiet.pass(500)
        local.reachable = false; restart("Local" to local); until { has("Local is unreachable") }; assertFalse(shown(tg)); assertTrue(shown(desk))
    }

    @Test fun aRemovedAgentsGoAlsoFromThePhone() {
        val theirs = chat("Cloud's secret", "telegram", 60.0, cloud); val mine = chat("Photos", "local", 180.0)
        show("Local" to local, "Cloud" to cloud); until { shown(theirs) && shown(mine) }; Quiet.pass(500)
        fun saved() = h.folder.walkTopDown().filter { it.isFile }.any { f -> "Cloud's secret" in f.readBytes().toString(Charsets.ISO_8859_1) }
        assertTrue("saved for a time without the agent", saved())
        compose.runOnUiThread { h.graph.scope.launch { h.graph.removeAgent("agent-1") } }; until { !shown(theirs) }; until { !saved() }; assertTrue(shown(mine))
    }

    @Test fun nothingIsAskedFromBehindTheAppLock() {
        val s = chat("Dentist", "telegram", 60.0); repeat(45) { chat("Mine $it", "api_server", 100.0 + it) }
        show(locked = true); until { local.requests.any { it.path == "/api/sessions" } }; Quiet.pass(800); assertEquals(0, others().size)
        compose.runOnUiThread { h.graph.locked.value = false }; until { shown(s) }; assertTrue(others().isNotEmpty())
        compose.runOnUiThread { h.graph.locked.value = true }; Quiet.pass(300); val n = others().size; lookAgain(); Quiet.pass(800); assertEquals(n, others().size)
    }

    /** On a wide screen a task's end reads the list again, also while Settings stands where the list was: not these, behind the lock. */
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun norWhileTheListIsAwayOnAWideScreen() {
        val s = chat("Dentist", "telegram", 60.0); val mine = chat("Backup check", "api_server", 120.0)
        show(); until { shown(s) && shown(mine) }; Quiet.pass(500)
        compose.runOnUiThread { nav.push(Screen.Settings) }; until { !hasTag("chatList") }
        compose.runOnUiThread { h.graph.locked.value = true }; compose.waitForIdle()
        val n = others().size
        fun own() = local.requests.count { it.path == "/api/sessions" && it.query["source"] == "api_server" }
        val read = own()
        compose.runOnUiThread { h.graph.runs.endedCount.value += 1 }; until { own() > read }; Quiet.pass(800); assertEquals(n, others().size)
    }

    /** Thousands of scheduled jobs in between, several apps, two agents: down to the end, all of it is there, in order, and no more was asked than needed. */
    @Test fun allTheWayDownNothingIsMissing() {
        repeat(1_500) { chat("Job $it", "cron", 30.0 + it * 400) }
        val all = List(70) { chat("Mine $it", "api_server", 50.0 + it * 7_000) } + List(90) { chat("Phone $it", "telegram", 40.0 + it * 5_000) } + List(20) { chat("Desk $it", "local", 70.0 + it * 25_000) } +
            List(40) { chat("Far $it", "api_server", 65.0 + it * 9_000, cloud) } + List(3) { chat("Chat $it", "discord", 99.0 + it * 100_000, cloud) }
        show("Local" to local, "Cloud" to cloud); until { all.count(::shown) > 4 }; Quiet.pass(500)
        assertEquals(all.sortedByDescending { it.lastActive }.map { it.title }, allTheWayDown().map { id -> (local.sessions[id] ?: cloud.sessions[id])!!.title })
        assertTrue("${others().size}", others().size < 25)
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("zzz"); until { has("Searched 223 saved or loaded chats.") } // an app nobody knows of may have more
    }

    /** One that can't be reached any more half-way down: the other's older chats come all the same, and nothing on screen goes. */
    @Test fun anAgentLostHalfWayHoldsNobodyUp() {
        val mine = List(90) { chat("Mine $it", "api_server", 50.0 + it * 100) }; val theirs = List(90) { chat("Phone $it", "telegram", 55.0 + it * 100, cloud) }
        repeat(270) { chat("Job $it", "cron", 56.0 + it * 33, cloud) } // so that its newest 200 aren't all it has
        show("Local" to local, "Cloud" to cloud); until { shown(mine[0]) && shown(theirs[0]) }; Quiet.pass(500)
        cloud.reachable = false
        val down = allTheWayDown().toSet(); assertTrue("all of who answers", mine.all { it.id in down }); assertTrue("and that some are missing is said", hasTag("moreFailed"))
        // Back again: nothing comes in between what is on screen; asked for, all of it is there.
        val before = mine.last().let(::top); val asked = others(cloud).size; cloud.reachable = true; lookAgain()
        until { others(cloud).size > asked }; Quiet.pass(5_000) // until that look is over: a tap during it can be lost, which is a fault of the app to mend on its own
        assertEquals(before, top(mine.last()), 1f)
        compose.onNodeWithTag("moreFailed").performClick(); until { !hasTag("moreFailed") }; assertTrue(allTheWayDown().containsAll((mine + theirs).map { it.id }))
    }

    /** The agent is back and the list is being read again just as "Tap to try again" is tapped: that reading ends first, and the tap still counts. */
    @Test fun tappedWhileTheListIsReadAgainItStillCounts() {
        val mine = List(90) { chat("Mine $it", "api_server", 50.0 + it * 100) }; val theirs = List(90) { chat("Phone $it", "telegram", 55.0 + it * 100, cloud) }
        repeat(270) { chat("Job $it", "cron", 56.0 + it * 33, cloud) }
        show("Local" to local, "Cloud" to cloud); until { shown(mine[0]) && shown(theirs[0]) }; Quiet.pass(500)
        cloud.reachable = false; allTheWayDown(); until { hasTag("moreFailed") }
        val n = others(cloud).size; cloud.othersDelayMs = 700; cloud.reachable = true; lookAgain(); until { others(cloud).size > n }
        compose.onNodeWithTag("moreFailed").performClick(); until { !hasTag("moreFailed") }; Quiet.pass(8_000)
        assertFalse("tapped once", hasTag("moreFailed")); cloud.othersDelayMs = 0
        assertTrue(allTheWayDown().containsAll((mine + theirs).map { it.id }))
    }

    /** The first start after the update: Talaria's own are saved, the others aren't yet. */
    @Test fun theOldListOpensAndTheOthersJoinIt() {
        val mine = List(12) { chat("Mine $it", "api_server", 100.0 + it * 100) }; val tg = chat("Dentist", "telegram", 450.0)
        show(); until { shown(mine[0]) && shown(tg) }; Quiet.pass(500)
        h.folder.walkTopDown().filter { it.name.startsWith("o_") }.toList().also { assertEquals(1, it.size) }.forEach { it.writeText("{ not what it") }
        local.listDelayMs = 1_500; restart("Local" to local); until { shown(mine[0]) }; assertFalse(shown(tg)); until { shown(tg) }
        assertTrue(top(mine[3]) < top(tg) && top(tg) < top(mine[4]))
    }
}
