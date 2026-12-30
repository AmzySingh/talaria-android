package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.Config

/** #159: job results and other apps' chats: lists of their own, read only, and "Continue in Talaria", which never ends an original unsaid. */
class OtherChatsTest : UiTest() {
    private lateinit var nav: Navigator
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher

    private fun now() = System.currentTimeMillis() / 1000.0
    private var ids = 0
    /** [ended]: how it ended; null: still open there. */
    private fun chat(title: String, source: String, ended: String?, on: FakeHermes = local, ago: Double = 60.0, answer: String = "Answer of $title") = with(on) {
        newSession(title, "other_${++ids}").also { s ->
            s.source = source; s.addMessage(msg("user", "Question of $title")); s.addMessage(msg("assistant", answer))
            s.lastActive = now() - ago; s.endReason = ended; s.endedAt = if (ended == null) null else now() - ago
        }
    }
    private fun show(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), scale: Float = 1f) {
        h = UiHarness(*agents); nav = Navigator(Screen.List); started = h to nav
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { TalariaTheme { started?.let { (h, nav) -> androidx.compose.runtime.key(h) { TalariaRoot(h.graph, nav = nav) } } } }
        }
        until { hasTag("newChat") }
    }
    private var started by androidx.compose.runtime.mutableStateOf<Pair<UiHarness, Navigator>?>(null)
    /** The app closed and started again: the same storage, nothing in memory. */
    private fun restart(vararg agents: Pair<String, FakeHermes>) {
        compose.runOnUiThread { started = null }; compose.waitForIdle()
        h = UiHarness(*agents, restartOf = h); nav = Navigator(Screen.List)
        compose.runOnUiThread { started = h to nav }; until { hasTag("newChat") }
    }
    private fun back() { compose.runOnUiThread { backs.onBackPressed() }; compose.waitForIdle() }
    private fun jobs() = compose.fromListMenu("Job results")
    private fun others() = compose.fromListMenu("Other Hermes chats")
    private fun lists(f: FakeHermes = local) = f.requests.filter { it.method == "GET" && it.path == "/api/sessions" && it.query["source"] != "api_server" }
    private fun forks(f: FakeHermes = local) = f.requests.filter { it.method == "POST" && it.path.endsWith("/fork") }
    private fun writes(f: FakeHermes = local) = f.requests.filter { it.method != "GET" }
    private fun read(s: FakeHermes.Session) { until { hasTag("other-${s.id}") }; compose.onNodeWithTag("other-${s.id}").performClick(); until { has("Answer of ${s.title}") } }
    private fun tapContinue() { until { hasTag("continueHere") }; compose.onNodeWithTag("continueHere").performClick() }
    /** A step at a time until it shows, or fails: performScrollToNode can go on for ever (as in SavedUiTest). */
    private fun reach(list: String, what: SemanticsMatcher) {
        repeat(80) {
            if (compose.onAllNodes(what).fetchSemanticsNodes().any { it.boundsInRoot.height > 0 }) return
            compose.onNodeWithTag(list).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 300f) }; quiet(20)
        }
        throw AssertionError("not reached: ${what.description}")
    }
    private fun inChat() = nav.current is Screen.Chat && hasTag("composer")
    private fun quiet(ms: Long = 400) { val end = System.currentTimeMillis() + ms; until { System.currentTimeMillis() > end } }

    /** Local has about 34,000 of them. */
    @Test fun aHugeListIsReadAPageAtATime() {
        val t = now()
        repeat(34_000) { i -> local.newSession("Run $i", "cron_$i").also { it.source = "cron"; it.lastActive = t - i * 60; it.endedAt = t - i * 60; it.endReason = "cron_complete" } }
        show(); assertEquals("nothing is asked before it is opened", 0, lists().size)
        jobs(); until { hasTag("other-cron_0") }; quiet()
        assertEquals("one page", listOf("0" to "30"), lists().map { it.query["offset"] to it.query["limit"] })
        assertTrue(lists().all { it.query["source"] == "cron" })
        reach("otherList", hasTestTag("otherMore")); quiet()
        assertEquals("the end of the list asks for nothing by itself", 1, lists().size)
        compose.onNodeWithTag("otherMore").performClick(); until { lists().size == 2 }; quiet()
        reach("otherList", hasTestTag("other-cron_59"))
        assertEquals("one more", 2, lists().size); assertTrue(lists().all { it.query["limit"]!!.toInt() <= 35 })
        assertFalse("no count that isn't known", has("34,000") || has("34000"))
        assertTrue(writes().isEmpty())
    }

    @Test fun theyStayOutOfChatsAndOffThePhone() {
        val s = chat("Secret nightly report", "cron", "cron_complete"); chat("Mine", "api_server", null)
        show(); until { has("Mine") }; assertFalse(has("Secret nightly report"))
        jobs(); read(s)
        assertFalse("read only", hasTag("composer") || hasTag("send"))
        back(); assertTrue("back to the list of them", hasTag("other-${s.id}")); back(); until { hasTag("newChat") }; quiet()
        assertFalse(has("Secret nightly report"))
        assertTrue("no unread mark", h.graph.news.value.unread.isEmpty())
        assertTrue("nothing changed on the agent", writes().isEmpty())
        val kept = h.folder.walkTopDown().filter { it.isFile }.filter { f -> f.readBytes().toString(Charsets.ISO_8859_1).let { "Secret nightly report" in it } }.toList()
        assertTrue("nothing of it is saved: $kept", kept.isEmpty())
    }

    /** #221 */
    @Test fun theirMessagesSayWhenTheyWereSentAndReceived() {
        val at = java.time.LocalDateTime.of(2020, 12, 22, 14, 5).atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
        val s = local.newSession("Nightly", "other_t").also { s ->
            s.source = "cli"; s.lastActive = now() - 60; s.endReason = "cli_close"; s.endedAt = now() - 60
            for ((role, words, t) in listOf(Triple("user", "Question of Nightly", at), Triple("assistant", "Answer of Nightly", at + 120)))
                with(local) { s.addMessage(msg(role, words, kotlinx.serialization.json.JsonObject(mapOf("timestamp" to kotlinx.serialization.json.JsonPrimitive(t))))) }
        }
        android.provider.Settings.System.putString(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver, android.provider.Settings.System.TIME_12_24, "24")
        show(); others(); read(s)
        assertTrue(has("Sent 22 Dec 2020, 14:05")); assertTrue(has("Received 22 Dec 2020, 14:07"))
        assertEquals("one listener for the whole chat, not one for every message", 1, org.robolectric.Shadows.shadowOf(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()).registeredReceivers.count { it.intentFilter.hasAction(android.content.Intent.ACTION_TIME_TICK) })
    }

    @Test fun otherAppsChatsAreNamedPlainlyNewestFirstPerAgent() {
        repeat(210) { i -> chat("Run $i", "cron", "cron_complete", ago = i.toDouble()) } // more than Hermes gives at once: they hide all else
        val term = chat("From the shell", "cli", "cli_close", ago = 5_000.0); val tg = chat("From the phone", "telegram", null, ago = 4_000.0)
        val odd = chat("From elsewhere", "zork", null, cloud, ago = 4_500.0)
        chat("Hidden helper", "kanban", null, ago = 1.0)
        local.platforms = listOf("api_server", "telegram")
        show("Local" to local, "Cloud" to cloud); others()
        until { listOf(term, tg, odd).all { hasTag("other-${it.id}") } }
        val at = listOf(tg, odd, term).map { compose.onNodeWithTag("other-${it.id}").getUnclippedBoundsInRoot().top.value }
        assertEquals("newest first", at.sorted(), at)
        assertTrue(has("Local · Terminal")); assertTrue(has("Local · Telegram")); assertTrue("as the agent names it", has("Cloud · zork"))
        assertFalse(has("Run 0")); assertFalse(has("Hidden helper"))
        compose.onNodeWithTag("filter-Cloud").performClick(); compose.waitForIdle()
        assertTrue(hasTag("other-${odd.id}")); assertFalse(hasTag("other-${tg.id}"))
    }

    /** Cloud's one old result belongs under Local's second page: it waits for that. And a refresh reads the newest again. */
    @Test fun nothingOlderIsShownBeforeWhatBelongsAboveIt() {
        val runs = List(40) { i -> chat("Run $i", "cron", "cron_complete", ago = 60.0 * (i + 1)) }
        val old = chat("Old cloud run", "cron", "cron_complete", cloud, ago = 100_000.0)
        show("Local" to local, "Cloud" to cloud); jobs(); until { hasTag("other-${runs[0].id}") && lists(cloud).isNotEmpty() }
        reach("otherList", hasTestTag("otherMore")); assertFalse("not yet: ten of Local's come first", hasTag("other-${old.id}"))
        compose.onNodeWithTag("otherMore").performClick(); until { lists().size == 2 }
        reach("otherList", hasTestTag("other-${old.id}")); assertFalse("the end", hasTag("otherMore"))
        val fresh = chat("Fresh run", "cron", "cron_complete", ago = 1.0)
        quiet(); assertEquals("not by itself", 2, lists().size)
        compose.onNodeWithTag("otherRefresh").performClick(); until { lists().size == 3 }
        compose.onNodeWithTag("otherList").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(0) }; until { hasTag("other-${fresh.id}") }
    }

    @Test fun oneThatEndedIsCopiedAndLeftAsItIs() {
        val s = chat("Old shell chat", "cli", "cli_close"); val ended = s.endedAt
        show(); others(); read(s)
        assertTrue(has("The original stays as it is")); assertFalse(hasTag("composer"))
        tapContinue(); until { inChat() }
        assertEquals(1, forks().size); assertEquals("cli_close", s.endReason); assertEquals(ended, s.endedAt)
        val copy = local.sessions.values.single { it.parentId == s.id }
        assertEquals("the phone's own id", copy.id, forks().single().json()["id"]?.jsonPrimitive?.content)
        assertTrue((nav.current as Screen.Chat).isFor("agent-0", copy.id))
        back(); until { hasTag("openCopy") }; assertFalse("no second copy is offered", hasTag("continueHere"))
        compose.onNodeWithTag("openCopy").performClick(); until { inChat() }
        assertEquals(1, forks().size)
    }

    @Test fun oneStillOpenIsEndedOnlyAfterItWasSaid() {
        val s = chat("Phone chat", "telegram", null)
        show(); others(); read(s)
        assertTrue("said before the tap", has("Still open in Telegram") && has("marks the original as ended"))
        tapContinue(); until { has("your next message there starts a new chat") }
        assertEquals(0, forks().size)
        compose.onNodeWithText("Cancel").performClick(); quiet()
        assertEquals("not ended, not copied", 0, forks().size); assertNull(s.endedAt)
        tapContinue(); until { has("Copy and end it") }
        compose.onNodeWithText("Copy and end it").performClick(); until { inChat() }
        assertEquals(1, forks().size); assertEquals("branched", s.endReason)
    }

    /** The list may be an hour old: the chat had ended then, and was taken up again since. */
    @Test fun oneOpenedAgainSinceIsAskedAbout() {
        val s = chat("Reopened", "cli", "cli_close")
        show(); others(); read(s)
        s.endedAt = null; s.endReason = null
        tapContinue(); until { has("Copy and end it") }
        assertEquals(0, forks().size); assertNull(s.endedAt)
    }

    @Test fun aRunAtWorkIsNotOffered() {
        val s = chat("Backup run", "cron", null); val again = chat("Digest run", "cron", "cron_complete", ago = 90.0)
        show(); jobs(); until { has("Not finished yet") }; read(s)
        assertTrue(has("hasn't finished yet")); assertFalse(hasTag("continueHere"))
        back(); read(again); again.endedAt = null
        tapContinue(); until { !hasTag("continueHere") }; quiet()
        assertFalse(has("Copy and end it")); assertEquals("never ended while at work", 0, forks().size)
    }

    @Test fun aLostAnswerNeverMakesASecondCopy() {
        val s = chat("Phone chat", "cli", "cli_close")
        show(); others(); read(s)
        local.forkDropsReply.set(1); local.looksLostAfterFork = 9
        tapContinue(); until { has("may have been made") }
        local.sessionGetDropsReply.set(0)
        compose.onNodeWithText("OK").performClick(); until { !has("may have been made") }
        tapContinue(); until { inChat() }
        assertEquals("posted once", 1, forks().size)
        assertEquals("one copy", 1, local.sessions.values.count { it.parentId == s.id })
        assertTrue((nav.current as Screen.Chat).isFor("agent-0", forks().single().json()["id"]!!.jsonPrimitive.content))
    }

    @Test fun twoTapsMakeOneCopy() {
        val s = chat("Shell chat", "cli", "cli_close")
        show(); others(); read(s); until { hasTag("continueHere") }
        twoTapsAtOnce(compose.onNodeWithTag("continueHere")); until { inChat() }; quiet()
        assertEquals(1, forks().size)
    }

    /** Locked while the copy is made: it opens only after the unlock. */
    @Test fun nothingOpensBehindTheLock() {
        val s = chat("Shell chat", "cli", "cli_close")
        show(); others(); read(s)
        local.sessionDelayMs = 500; tapContinue()
        compose.runOnUiThread { h.graph.locked.value = true }
        until { forks().size == 1 }; quiet(800)
        assertFalse("not opened behind the lock", nav.current is Screen.Chat)
        compose.runOnUiThread { h.graph.locked.value = false }; until { inChat() }
        assertEquals(1, forks().size)
    }

    /** Left and opened again while the agent takes its time: it is still the same copy that is on its way. */
    @Test fun leftAndOpenedAgainItIsStillOneCopy() {
        val s = chat("Shell chat", "cli", "cli_close")
        show(); others(); read(s)
        local.sessionDelayMs = 3_000; tapContinue()
        back(); quiet(700); read(s) // later than the first by more than making the copy takes
        if (hasTag("continueHere")) tapContinue()
        until { forks().isNotEmpty() }; quiet(4_000)
        assertEquals(1, forks().size); assertFalse("it wasn't asked for here: nothing jumps open", nav.current is Screen.Chat)
        until { hasTag("openCopy") }
    }

    /** Back in Chats before the answer comes: the copy is there at once, and the original knows it. */
    @Test fun leftBeforeTheAnswerTheCopyIsInChatsAndRemembered() {
        val s = chat("Old result", "cron", "cron_complete", ago = 2_000_000.0); repeat(31) { chat("Newer $it", "api_server", null, ago = 60.0 * (it + 1)) }
        show(); jobs(); read(s)
        local.sessionDelayMs = 1_000; tapContinue()
        back(); back(); until { hasTag("newChat") }; until { forks().size == 1 }; local.sessionDelayMs = 0
        val copy = local.sessions.values.single { it.parentId == s.id }.id
        jobs(); read(s); until { hasTag("openCopy") }; assertFalse(hasTag("continueHere"))
        local.morePagesFail = true // not only once older chats are loaded
        back(); back(); until { hasTag("chatList") }; reach("chatList", hasTestTag("row-$copy")); local.morePagesFail = false
        jobs(); read(s); until { hasTag("openCopy") }
        compose.onNodeWithTag("openCopy").performClick(); until { inChat() }
        assertEquals(1, forks().size)
    }

    /** The copy of an old chat stands far down in Chats, by its messages' date: the phone itself knows it, also after a restart. */
    @Test fun aCopyIsRememberedAfterARestart() {
        val s = chat("Old result", "cron", "cron_complete", ago = 2_000_000.0); repeat(31) { chat("Newer $it", "api_server", null, ago = 60.0 * (it + 1)) }
        show(); jobs(); read(s); tapContinue(); until { inChat() }
        restart("Local" to local); jobs(); read(s); until { hasTag("openCopy") }; assertFalse(hasTag("continueHere"))
        compose.onNodeWithTag("openCopy").performClick(); until { inChat() }
        assertEquals(1, forks().size); assertTrue((nav.current as Screen.Chat).isFor("agent-0", local.sessions.values.single { it.parentId == s.id }.id))
    }

    /** The original is three weeks old, and [newer] chats of Talaria's own are newer. Its copy's id, back in Chats. */
    private fun oldCopy(newer: Int): String {
        val s = chat("Old result", "cron", "cron_complete", ago = 2_000_000.0); repeat(newer) { chat("Newer $it", "api_server", null, ago = 60.0 * (it + 1)) }
        show("Local" to local); jobs(); read(s); tapContinue(); until { inChat() }
        back(); back(); back(); until { hasTag("chatList") }
        return local.sessions.values.single { it.parentId == s.id }.id
    }
    /** Scrolled down as far as the list goes without older ones, it is nowhere. */
    private fun nowhere(id: String) = repeat(22) {
        assertFalse(hasTag("row-$id")); compose.onNodeWithTag("chatList").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 300f) }; quiet(20)
    }

    private fun listReads() = local.requests.count { it.method == "GET" && it.path == "/api/sessions" && it.query["source"] == "api_server" && it.query["offset"] == "0" }

    /** The list was left while an answer from before the deletion was still on its way: coming back, it is read once more. */
    @Test fun aListLeftWhileItIsReadIsReadAgain() {
        val copy = oldCopy(newer = 3); reach("chatList", hasTestTag("row-$copy")); quiet(1_000)
        val reads = listReads(); jobs(); local.listDelayMs = 3_000; back(); until { listReads() > reads }; quiet(200)
        local.sessions.remove(copy); local.listDelayMs = 0; jobs(); back(); until { hasTag("chatList") }
        until { !hasTag("row-$copy") }
    }

    /** The answer to a rename has no date of the last message: the copy's place is still further down, not reached yet. */
    @Test fun aRenamedCopyStaysInChats() {
        local.morePagesFail = true; local.activityOnlyInLists = true
        val copy = oldCopy(newer = 31); reach("chatList", hasTestTag("row-$copy")); quiet(500)
        compose.runOnUiThread { ChatActions(h.graph, app.talaria.ui.common.Toaster()).titleTyped(h.graph.agents.value[0], app.talaria.api.SessionDto(copy), "Renamed copy", "") }
        until { local.sessions[copy]?.title == "Renamed copy" }; quiet(500)
        val reads = listReads(); jobs(); back(); until { listReads() > reads }; quiet(500)
        compose.onNodeWithTag("chatList").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(0) }; until { has("Newer 0") }
        reach("chatList", hasTestTag("row-$copy")); assertTrue(has("Renamed copy"))
    }

    /** Deleted elsewhere before the list was ever read with it: the agent's whole list proves that it isn't there. */
    @Test fun aCopyGoneBeforeTheListWasReadLeavesChats() {
        val s = chat("Old result", "cron", "cron_complete", ago = 2_000_000.0); chat("Newer", "api_server", null)
        show(); jobs(); read(s); tapContinue(); until { inChat() }
        val copy = local.sessions.values.single { it.parentId == s.id }.id; local.sessions.remove(copy)
        back(); back(); back(); until { hasTag("chatList") }; until { !hasTag("row-$copy") }; quiet(500); assertFalse(hasTag("row-$copy"))
    }

    /** Archived here, its place not reached: a new screen (the text size changed) doesn't bring it back. */
    @Test fun anArchivedCopyStaysAway() {
        local.morePagesFail = true
        val copy = oldCopy(newer = 31); reach("chatList", hasTestTag("row-$copy"))
        var done = false
        compose.runOnUiThread { h.scope.launch { done = ChatActions(h.graph, app.talaria.ui.common.Toaster()).close(h.graph.agents.value[0], app.talaria.api.SessionDto(copy)) {} } }
        until { done }
        compose.runOnUiThread { started = null }; compose.waitForIdle()
        nav = Navigator(Screen.List); compose.runOnUiThread { started = h to nav }; until { has("Newer 0") }; quiet(1_000)
        nowhere(copy)
    }

    /** The agent is another machine now: the old one's copy isn't in its list. */
    @Test fun atAnotherAddressTheCopyIsGone() {
        local.morePagesFail = true; cloud.morePagesFail = true
        val copy = oldCopy(newer = 31); reach("chatList", hasTestTag("row-$copy"))
        repeat(31) { chat("Other $it", "api_server", null, cloud, ago = 60.0 * (it + 1)) }
        h.graph.agents.value[0].let { a -> h.write { upsertAgent(a.copy(baseUrl = cloud.baseUrl), cloud.apiKey) } }
        until { h.graph.agents.value[0].baseUrl == cloud.baseUrl }; jobs(); back()
        until { cloud.requests.any { it.path == "/api/sessions" && it.query["source"] == "api_server" } }; quiet(500)
        // The list keeps its place, far down: the newest are at its top.
        compose.onNodeWithTag("chatList").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(0) }; until { has("Other 0") }
        nowhere(copy)
    }

    /** Deleted elsewhere: said, and a new one can be made. */
    @Test fun aCopyThatIsGoneCanBeMadeAgain() {
        val s = chat("Shell chat", "cli", "cli_close")
        show(); others(); read(s); tapContinue(); until { inChat() }
        local.sessions.remove(local.sessions.values.single { it.parentId == s.id }.id)
        back(); until { hasTag("openCopy") }; compose.onNodeWithTag("openCopy").performClick()
        until { has("The copy is no longer on Local") }; until { hasTag("continueHere") }
        tapContinue(); until { inChat() }; assertEquals(2, forks().size)
    }

    /** Side by side with the list too, Back from the copy goes to the original. */
    @Test @Config(qualifiers = "w900dp-h600dp-night-xhdpi") fun onAWideScreenBackGoesToTheOriginal() {
        val s = chat("Shell chat", "cli", "cli_close")
        show(); others(); read(s); tapContinue(); until { inChat() }
        back(); until { hasTag("openCopy") }; assertTrue(has("Answer of Shell chat")); assertFalse(hasTag("continueHere"))
        compose.onNodeWithTag("openCopy").performClick(); until { inChat() }; assertEquals(1, forks().size)
    }

    /** On the list and above the open chat, as its messages' own times are. */
    @Test fun itsTimeIsAsThePhoneIsSet() {
        val zone = java.util.TimeZone.getDefault()
        try {
            val t = anHourAgoInTheAfternoon(); val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
            android.provider.Settings.System.putString(app.contentResolver, android.provider.Settings.System.TIME_12_24, "12")
            val s = chat("Shell chat", "cli", "cli_close"); s.lastActive = t.toEpochSecond().toDouble()
            show(); others(); until { hasTag("other-${s.id}") }; assertTrue("on the list", has(t.said("h:mm a")))
            read(s); assertTrue("above the chat", has(" · " + t.said("h:mm a"))); assertFalse(has(t.said("HH:mm")))
        } finally { java.util.TimeZone.setDefault(zone) }
    }

    /** Asked for when the job ends: no need to leave and come back. */
    @Test fun aRunAtWorkCanBeLookedAtAgain() {
        val s = chat("Backup run", "cron", null, ago = 40 * 86_400.0); local.activityOnlyInLists = true
        val used = app.talaria.ui.list.ChatListModel.timeLabel(s.lastActive)
        show(); jobs(); read(s); until { hasTag("lookAgain") }
        compose.onNodeWithTag("lookAgain").performClick(); until { has("still hasn't finished") }; assertFalse(hasTag("continueHere"))
        assertTrue("still dated by its last use: $used", has("Local · Scheduled job · $used"))
        with(local) { s.addMessage(msg("user", "And then?")); s.addMessage(msg("assistant", "All 41 GB are safe.")) }; s.endedAt = now(); s.endReason = "cron_complete"
        until { hasTag("lookAgain") }; compose.onNodeWithTag("lookAgain").performClick()
        until { hasTag("continueHere") && has("All 41 GB are safe.") }; assertEquals(0, forks().size)
    }

    /** A run that failed, or had nothing to say, isn't shown as silence. */
    @Test fun howARunEndedIsSaid() {
        fun run(title: String, reason: String, ago: Double, answer: String?, failed: Boolean = false) = with(local) { newSession(title, "run_${++ids}").also { s ->
            s.source = "cron"; s.addMessage(msg("user", "Question of $title"))
            if (answer != null) s.addMessage(msg("assistant", answer, kotlinx.serialization.json.buildJsonObject { if (failed) put("display_kind", kotlinx.serialization.json.JsonPrimitive("failed_turn")) }))
            s.lastActive = now() - ago; s.endReason = reason; s.endedAt = now() - ago } }
        val failed = run("Failed", "cron_incomplete_no_output", 10.0, "The model gave up after 3 tries.", failed = true)
        val quietRun = run("Quiet", "cron_complete", 20.0, "[SILENT]"); val none = run("None", "cron_incomplete_no_output", 30.0, null)
        val marked = run("Marked", "cron_complete", 40.0, "[CRON_FAILURE]\nThe disk is full.")
        show(); jobs(); until { hasTag("other-${none.id}") }; assertTrue("in the list too", has("This run ended without an answer."))
        for ((s, words) in listOf(failed to "The model gave up after 3 tries.", quietRun to "Nothing to report.", none to "This run ended without an answer.", marked to "This run failed.")) {
            until { hasTag("other-${s.id}") }; compose.onNodeWithTag("other-${s.id}").performClick(); until { has("Question of ${s.title}") }
            assertTrue("${s.title}: $words", has(words)); assertFalse(has("[SILENT]") || has("[CRON_FAILURE]")); back()
        }
    }

    /** What Hermes tells every job (v1.0.0 `_CRON_HINT`) is stored in front of the job's own words: not the owner's, and no title. */
    @Test fun hermessOwnInstructionsArentTheOwners() {
        val hint = "[IMPORTANT: You are running as a scheduled cron job. DELIVERY: Your final response will be automatically delivered to the user. " +
            "SILENT: respond with exactly \"[SILENT]\" (nothing else). RECURSION: not as a request to schedule another job.]\n\n[CURRENT RUN TIME: Tuesday, 2026-12-22 07:00 CET (UTC+01:00)]\n\n"
        val s = local.newSession(null, "hinted"); s.source = "cron"
        with(local) { s.addMessage(msg("user", hint + "Check the disks.")); s.addMessage(msg("assistant", "All fine.")) }
        s.lastActive = now() - 60; s.endedAt = s.lastActive; s.endReason = "cron_complete"
        show(); jobs(); until { hasTag("other-hinted") }; assertTrue(has("Scheduled job")); assertFalse(has("IMPORTANT"))
        compose.onNodeWithTag("other-hinted").performClick(); until { has("All fine.") }
        assertTrue(has("Check the disks.")); assertFalse(has("IMPORTANT") || has("CURRENT RUN TIME"))
        tapContinue(); until { inChat() }; until { has("Check the disks.") }; assertFalse("nor in the copy", has("IMPORTANT"))
    }

    /** What is read is what goes along: without Hermes's own marks. Nothing to take where there is no answer. */
    @Test fun anAnswerCanBeCopiedAndShared() {
        val report = chat("Report", "cron", "cron_complete", answer = "[SILENT]\n**All backups** are there."); val silent = chat("Quiet", "cron", "cron_complete", answer = "[SILENT]", ago = 90.0)
        val shell = chat("Shell chat", "cli", "cli_close")
        show(); jobs(); until { hasTag("other-${report.id}") }; compose.onNodeWithTag("other-${report.id}").performClick(); until { hasTag("copyAnswer") }; compose.waitForIdle()
        fun copied() = h.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
        fun shared(): String? {
            @Suppress("DEPRECATION") val sent = org.robolectric.Shadows.shadowOf(h.context).nextStartedActivity.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
            return sent.getStringExtra(android.content.Intent.EXTRA_TEXT)
        }
        compose.onNodeWithContentDescription("Copy answer").performClick(); compose.waitForIdle(); assertEquals("**All backups** are there.", copied()); assertTrue(has("Copied"))
        compose.onNodeWithContentDescription("Share answer").performClick(); compose.waitForIdle(); assertEquals("**All backups** are there.", shared())
        assertFalse("nothing is saved from here", hasTag("pin")); assertTrue(writes().isEmpty())
        back(); until { hasTag("other-${silent.id}") }; compose.onNodeWithTag("other-${silent.id}").performClick(); until { has("Nothing to report.") }; assertFalse(hasTag("copyAnswer") || hasTag("share"))
        back(); back(); others(); read(shell); compose.onNodeWithContentDescription("Copy answer").performClick(); compose.waitForIdle(); assertEquals("Answer of Shell chat", copied())
    }

    /** On the line of the time where there is room, at its far side; else above it. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun copyAndShareInLargeText() {
        val s = local.newSession("Nightly", "other_l").also { s ->
            s.source = "cli"; s.lastActive = now() - 60; s.endReason = "cli_close"; s.endedAt = now() - 60
            for (role in listOf("user", "assistant")) with(local) { s.addMessage(msg(role, "Answer of Nightly", kotlinx.serialization.json.buildJsonObject { put("timestamp", kotlinx.serialization.json.JsonPrimitive(now())) })) }
        }
        show(scale = 2f); others(); until { hasTag("other-${s.id}") }; compose.onNodeWithTag("other-${s.id}").performClick(); until { hasTag("otherChat") }; reach("otherChat", hasContentDescription("Share answer")); compose.waitForIdle()
        val copy = compose.onNodeWithContentDescription("Copy answer").fetchSemanticsNode().boundsInRoot; val share = compose.onNodeWithContentDescription("Share answer").fetchSemanticsNode().boundsInRoot
        val time = compose.onNodeWithTag("receivedAt", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        for (b in listOf(copy, share)) assertTrue("$b", b.left >= 0 && b.right <= 640 && b.width >= 96)
        assertTrue("$copy $share $time", share.left >= copy.right - 1 && time.right <= 640 && (time.left >= share.right - 1 || time.top >= share.bottom - 1))
    }

    @Test fun aRemovedAgentsChatsGo() {
        val s = chat("Cloud shell chat", "cli", "cli_close", cloud); val mine = chat("Local shell chat", "cli", "cli_close")
        show("Local" to local, "Cloud" to cloud); others(); until { hasTag("other-${mine.id}") }; read(s)
        compose.runOnUiThread { h.graph.scope.launch { h.graph.removeAgent("agent-1") } }
        until { h.graph.agents.value.size == 1 }; until { hasTag("other-${mine.id}") }
        assertFalse(has("Cloud shell chat")); assertFalse(hasTag("continueHere"))
    }

    @Test fun anAgentThatCantBeReadIsSaidAndAskedAgain() {
        val mine = chat("Local run", "cron", "cron_complete"); val s = chat("Cloud run", "cron", "cron_complete", cloud)
        cloud.refuseAll = 401
        show("Local" to local, "Cloud" to cloud); jobs(); until { hasTag("other-${mine.id}") && hasTag("otherProblem-Cloud") }
        assertTrue(has("Cloud rejected the key"))
        cloud.refuseAll = null
        compose.onNodeWithTag("otherTry-Cloud").performClick(); until { hasTag("other-${s.id}") }
        assertFalse(hasTag("otherProblem-Cloud"))
    }

    @Test @Config(qualifiers = "w320dp-h480dp-night-xhdpi") fun largeTextOnANarrowPhone() {
        val s = chat("A chat with a rather long title from the terminal", "local", null)
        show(scale = 2f); others(); until { hasTag("other-${s.id}") }
        reach("otherList", hasTestTag("other-${s.id}")); compose.onNodeWithTag("other-${s.id}").performClick()
        until { hasTag("continueHere") }
        val b = compose.onNodeWithTag("continueHere").getUnclippedBoundsInRoot()
        assertTrue("$b", b.left.value >= 0 && b.right.value <= 320.5f && (b.bottom - b.top).value >= 48f)
        assertTrue(compose.onNodeWithTag("continueHere").fetchSemanticsNode().config[SemanticsProperties.Text].any { "Continue in Talaria" in it.text })
        reach("otherChat", hasText("Answer of", substring = true)) // the chat isn't lost behind it
    }
}
