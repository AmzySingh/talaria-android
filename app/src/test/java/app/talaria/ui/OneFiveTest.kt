package app.talaria.ui

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.talaria.Share
import app.talaria.SharedText
import app.talaria.Tailscale
import app.talaria.api.ApiException
import app.talaria.data.AgentConfig
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Conn
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.run.Timing
import app.talaria.run.asksOwner
import app.talaria.run.rowWords
import app.talaria.ui.chat.findWords
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetworkCapabilities

/** 1.5: what waits for you, share, search, Tailscale, drafts, edit and ask again, and what is hidden. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class OneFiveTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(100, 100))
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    @Before fun vpnOn() = networks(wifi = true, vpn = true)
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasLabel(l: String) = compose.onAllNodes(hasContentDescription(l)).fetchSemanticsNodes().isNotEmpty()
    override fun until(ms: Long, cond: () -> Boolean) = try { compose.waitUntil(ms) { ShadowLooper.idleMainLooper(); cond() } } catch (e: Throwable) { System.err.println("SCREEN " + texts()); throw e }
    private fun texts() = compose.onRoot(useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun tap(text: String) { compose.onNodeWithText(text).performClick(); idle() }
    private fun tapTag(tag: String) { compose.onNodeWithTag(tag).performClick(); idle() }

    /** What the phone's network looks like. */
    private fun networks(wifi: Boolean, vpn: Boolean) {
        val shadow = Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)); shadow.clearAllNetworks()
        fun add(id: Int, transport: Int) { val n = org.robolectric.shadows.ShadowNetwork.newInstance(id); shadow.addNetwork(n, null)
            shadow.setNetworkCapabilities(n, ShadowNetworkCapabilities.newInstance().also { Shadows.shadowOf(it).addTransportType(transport) }) }
        if (wifi) add(0, NetworkCapabilities.TRANSPORT_WIFI) // 0: the one Robolectric calls active
        if (vpn) add(102, NetworkCapabilities.TRANSPORT_VPN)
        shadow.setDefaultNetworkActive(wifi)
    }

    private fun list(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), fontScale: Float = 1f) {
        h = UiHarness(*agents, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") && h.graph.health.status.value.size == agents.size }; idle()
    }
    private fun open(s: FakeHermes.Session) { until { hasTag("row-${s.id}") }; idle(); tapTag("row-${s.id}"); until { hasTag("composer") }; idle() }
    private fun back() { compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; idle() }
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick() }
    private fun ask(text: String): FakeHermes.Run { val n = local.runs.size; type(text); until { local.runs.size > n && hasTag("liveLine") }; return local.latestRun() }
    private fun chat(title: String, vararg turns: Pair<String, String>) = with(local) { newSession(title).also { s -> turns.forEach { (q, a) -> s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) } } }
    private fun box() = h.graph.drafts[Drafts.newChat("agent-0")].text

    // ---- 1: what a task waits for, on its row ----

    private val run = RunUi("l", "agent-0", "s", userText = "x", phase = RunPhase.Running)
    private val prompt = app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Approval, "p1", 1, "ls")
    @Test fun rowWordsSayWhatItWaitsFor() {
        assertEquals("Working · 0 steps", rowWords(run, "Local"))
        val ask = run.copy(phase = RunPhase.WaitingApproval, prompts = listOf(prompt))
        assertEquals("Needs your approval · Local", rowWords(ask, "Local")); assertTrue(asksOwner(ask))
        assertEquals("Has a question · Local", rowWords(ask.copy(phase = RunPhase.WaitingAnswer), "Local"))
        // the connection lost: it may be answered already, but it isn't working (DEC-12)
        ask.copy(conn = Conn.Reconnecting).let { assertEquals("Needed your approval when last seen", rowWords(it, "Local")); assertEquals("Had a question when last seen", rowWords(it.copy(phase = RunPhase.WaitingAnswer), "Local")); assertFalse(asksOwner(it)) }
        // not confirmed: no prompt held, being stopped
        for (s in listOf(ask.copy(prompts = emptyList()), ask.copy(stopping = true), run.copy(prompts = listOf(prompt)))) { assertEquals("Working · 0 steps", rowWords(s, "Local")); assertFalse(asksOwner(s)) }
        assertTrue(asksOwner(ask.copy(conn = Conn.CaughtUp(2))))
    }
    /** Two tasks in one chat: the one that waits for the owner is never hidden by the other. */
    @Test fun aWaitingTaskIsNeverHiddenByAnotherOne() {
        val ask = run.copy(localId = "a", phase = RunPhase.WaitingApproval, prompts = listOf(prompt)); val done = run.copy(localId = "d", phase = RunPhase.Done)
        for (o in listOf(run, done)) { assertEquals(ask, app.talaria.run.rowTask(listOf(ask, o))); assertEquals(ask, app.talaria.run.rowTask(listOf(o, ask))) }
        assertEquals(run, app.talaria.run.rowTask(listOf(run, done))); assertNull(app.talaria.run.rowTask(emptyList()))
        val over = ask.copy(phase = RunPhase.Done); assertEquals("over: nothing waits", run, app.talaria.run.rowTask(listOf(over, run)))
    }
    @Test fun theRowSaysItAndGoesBackToWorking() {
        val s = chat("Web server", "Hi" to "Hello"); list(); open(s); val r = ask("go"); r.approval("a1", "ls", "List"); until { hasTag("approvalCard") }; back()
        until { has("Needs your approval · List") }; assertFalse(has("Working ·"))
        r.let { local.dropAllConnections() }; local.reachable = false; until { has("Needed your approval when last seen") }; assertFalse(has("Needs your approval")); assertFalse(has("Working ·"))
        local.reachable = true; until(20_000) { has("Needs your approval · List") }
    }
    @Test fun aQuestionToo() {
        val s = chat("Web server", "Hi" to "Hello"); list(); open(s); ask("go").clarify("c1", "Which?", listOf("A", "B")); until { hasTag("questionCard") || has("Which?") }; back()
        until { has("Has a question · Which?") }
    }

    // ---- 5: Draft ----

    @Test fun aRowSaysDraftAndApprovalWins() {
        val s = chat("Web server", "Hi" to "Hello"); val o = chat("Other", "Hi" to "Hello"); list(); until { hasTag("row-${s.id}") }; assertFalse(has("Draft"))
        h.graph.drafts.setText(chatKey("agent-0", s.id), "half a thought"); until { hasTag("draft-${s.id}") }; assertFalse(hasTag("draft-${o.id}")); assertFalse("no excerpt", has("half a thought"))
        h.graph.drafts.setText(chatKey("agent-0", s.id), "  "); until { !hasTag("draft-${s.id}") }
        // an answer kept for a question isn't ordinary typing
        h.graph.drafts.update(chatKey("agent-0", o.id)) { it.copy(answers = listOf(app.talaria.data.SavedAnswer("c", 1, "mine"))) }; idle(); assertFalse(hasTag("draft-${o.id}"))
        open(s); val r = ask("go"); compose.onNodeWithTag("composer").performTextInput("later"); r.approval("a1", "ls", "List"); until { hasTag("approvalCard") }; back()
        until { has("Needs your approval") }; assertFalse(hasTag("draft-${s.id}"))
        r.finish(output = "Done."); until(15_000) { hasTag("draft-${s.id}") }
    }

    // ---- 3: search ----

    /** "words1x": each word is looked for by itself, so "words1 here" would find "words10 here" too (IDEA-5). */
    private fun many(n: Int, from: FakeHermes = local) = repeat(n) { i -> with(from) { newSession("Chat $i").also { it.addMessage(msg("user", "words${i}x here")); it.lastActive = 1_000.0 + i } } }
    private fun search(t: String) { if (!hasTag("search")) compose.openListSearch(); compose.onNodeWithTag("search").performTextClearance(); compose.onNodeWithTag("search").performTextInput(t); idle() }
    private fun pages() = local.requests.count { it.path == "/api/sessions" && (it.query["offset"]?.toInt() ?: 0) > 0 }
    @Test fun searchLooksAtTheFirstMessageToo() {
        chat("Server", "Why is the router slow?" to "x"); chat("Other", "Hi" to "x"); list(); until { has("Other") }
        search("ROUTER"); until { !has("Other") }; until { has("Server") && has("Searched all 2 chats.") }
        search("nothing"); until { has("No chats match so far.") && has("Searched all 2 chats.") }
    }
    @Test fun olderChatsAreSearchedOnePagePerTap() {
        many(95); list(); until { has("Chat 94") }; idle(); val n = pages()
        search("words70x here"); until { hasTag("row-${local.sessions.values.first { it.title == "Chat 70" }.id}") }
        search("words5x here"); until { has("No chats match so far.") }; idle(); assertEquals("nothing loads by itself", n, pages()); assertTrue(has("Searched the newest 30 chats.")); assertFalse(has("Searched all"))
        tapTag("searchOlder"); until { has("Searched the newest 60 chats.") }; idle(); assertEquals(n + 1, pages()); assertTrue(has("No chats match so far."))
        tapTag("searchOlder"); until { has("Searched the newest 90 chats.") }; tapTag("searchOlder"); until { has("Chat 5") && has("Searched all 95 chats.") }; assertFalse(hasTag("searchOlder")); assertEquals(n + 3, pages())
    }
    @Test fun aFailedPageIsNotPassedOffAsSearched() {
        many(40); list(); until { has("Chat 39") }; search("words1x here"); local.morePagesFail = true; until { hasTag("searchOlder") }; tapTag("searchOlder"); until { hasTag("moreFailed") }
        assertTrue(has("Searched the newest 30 chats.")); local.morePagesFail = false; tapTag("moreFailed"); until { has("Searched all 40 chats.") && has("Chat 1") }
    }
    @Test fun anUnreachableAgentIsNamed() {
        chat("Server", "Hi" to "x"); cloud.reachable = false; list("Local" to local, "Cloud" to cloud); until { has("Server") && has("Cloud is unreachable") }
        search("zzz"); until { has("Searched 1 saved or loaded chat. Cloud couldn't be reached.") }; assertFalse(has("Searched all"))
        tapTag("filter-Local"); until { has("Searched all 1 chat.") }
        chosen(compose.onNodeWithTag("filter-Local"), true); chosen(compose.onNodeWithTag("filter-Cloud"), false) // 1.9.5: the agent chips are a group
    }
    @Test fun onlyTheAgentInViewIsSearchedFurther() {
        many(40); many(40, cloud); list("Local" to local, "Cloud" to cloud); until { has("Chat 39") }; tapTag("filter-Local"); search("words1x here"); until { hasTag("searchOlder") }; tapTag("searchOlder"); until { has("Searched all 40 chats.") }
        assertTrue(cloud.requests.none { it.path == "/api/sessions" && (it.query["offset"]?.toInt() ?: 0) > 0 })
    }
    @Test fun tryingAgainAsksOnlyTheAgentInView() {
        many(40); many(40, cloud); list("Local" to local, "Cloud" to cloud); until { has("Chat 39") }; tapTag("filter-Local"); search("words1x here"); local.morePagesFail = true; until { hasTag("searchOlder") }; tapTag("searchOlder"); until { hasTag("moreFailed") }
        // the other agent's failure is not this one's
        tapTag("filter-Cloud"); until { !hasTag("moreFailed") && hasTag("searchOlder") }; tapTag("filter-Local"); until { hasTag("moreFailed") }; local.morePagesFail = false; tapTag("moreFailed"); until { has("Searched all 40 chats.") }
        assertTrue(cloud.requests.none { it.path == "/api/sessions" && (it.query["offset"]?.toInt() ?: 0) > 0 })
    }
    /** At the end of the list before the first refresh is over (a slow health check): the next page still comes by itself. */
    @Test fun theNextPageComesAlthoughTheEndWasReachedEarly() {
        many(45); local.healthDelayMs = 1500; h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Chat 44") }; compose.onNodeWithTag("chatList").performScrollToIndex(29); idle(); assertEquals(0, pages()); until { pages() > 0 }
    }

    // ---- 3: find in chat ----

    private fun find(t: String) { compose.onNodeWithTag("findText").performTextClearance(); compose.onNodeWithTag("findText").performTextInput(t); idle() }
    private fun openFind(words: String) { compose.openFindBar(words); idle() }
    @Test fun findStepsThroughTheTurns() {
        val long = (1..60).joinToString("\n\n") { "Paragraph $it about something else." }
        val s = chat("Web server", "About the router" to long, "Second" to "Nothing here.", "Third" to "The ROUTER is fine.", "Fourth" to long); list(); open(s); until { has("Fourth") }
        val before = local.requests.size; openFind("router"); assertFalse("the box makes room", hasTag("composer"))
        find("router"); until { has("1 of 2 in all 8 messages.") }; compose.onNodeWithText("The ROUTER is fine.", substring = true).assertIsDisplayed()
        tapTag("findNext"); until { has("2 of 2") }; compose.onNodeWithText("About the router").assertIsDisplayed()
        tapTag("findNext"); assertTrue(has("2 of 2")); tapTag("findPrevious"); until { has("1 of 2") }; compose.onNodeWithText("Third").assertIsDisplayed()
        find("zebra"); until { has("No match in all 8 messages.") }
        assertEquals("the agent isn't asked", before, local.requests.size); assertTrue(runBlocking { h.graph.store.drafts() }.isEmpty())
        tapTag("findClose"); until { hasTag("composer") }; assertFalse(hasTag("findWords"))
    }
    @Test fun findNeverClaimsMoreThanWasLoaded() {
        // What was asked of the agent, not counting #56's look at whether a compaction summarised earlier messages (one at the start).
        fun asked() = local.requests.count { it.query["include_compacted"] == null }
        val s = chat("Long", *(1..40).map { "question $it." to "reply $it." }.toTypedArray()); list(); open(s); until { has("reply 40.") }; openFind("reply 40."); idle()
        val quiet = asked(); find("question 27."); until { has("1 of 1 in the newest ") }; repeat(5) { ShadowLooper.idleMainLooper(); idle(); Thread.sleep(50) }; assertEquals("at the top of what is loaded, and still nothing loads by itself", quiet, asked())
        find("question 2."); until { has("No match in the newest ") }; assertFalse(has("in all")); val n = asked(); idle(); assertEquals(n, asked())
        var taps = 0; while (hasTag("findOlder") && taps < 9) { val was = asked(); tapTag("findOlder"); taps++; until { asked() == was + 1 }; until { !has("No match") || hasTag("findOlder") || !has("newest") }; idle(); assertEquals("one page per tap", was + 1, asked()) }
        assertTrue("$taps", taps in 1..3); until { has("1 of 1 in all 80 messages.") }; compose.onNode(hasText("question 2.") and hasTestTag("userBubble")).assertIsDisplayed()
    }
    /** A page can start in the middle of a long task: with its question loaded, the match in it is still the one shown. */
    @Test fun olderMessagesDoNotMoveTheMatchShown() {
        val s = local.newSession("Long"); val short = (1..20).map { "Question $it" to "Line.\n\n".repeat(6) }
        with(local) {
            s.addMessage(msg("user", "The first zebra")); s.addMessage(msg("assistant", "Seen."))
            s.addMessage(msg("user", "A long task")); repeat(75) { s.addMessage(toolCallMsg("c$it", "terminal", "{\"command\": \"ls $it\"}")); s.addMessage(toolResultMsg("c$it", "terminal", "ok")) }; s.addMessage(msg("assistant", "The task's zebra."))
            for ((q, a) in short + ("Newest" to "The newest zebra.")) { s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) }
        }
        list(); open(s); until { has("The newest zebra.") }; openFind("zebra"); until { has("1 of 1 in the newest ") }
        tapTag("findOlder"); until { has("1 of 2 in the newest ") }; tapTag("findNext"); until { has("2 of 2 in the newest ") }
        tapTag("findOlder"); until { has("of 3 in all ") }; assertTrue(texts(), has("2 of 3 in all "))
        tapTag("findNext"); until { has("3 of 3 in all ") }; compose.onNodeWithText("The first zebra").assertIsDisplayed()
    }
    @Test fun aChatThatCouldNotBeReadIsNotSearched() {
        val s = chat("Web server", "Hi" to "Hello"); list(); until { hasTag("row-${s.id}") }; local.reachable = false; local.dropAllConnections(); open(s); until(15_000) { has("Can't") }
        // 0.0.5: nothing to find, so the button is off; the pinch still opens the screen, which is honest about it.
        compose.onNodeWithTag("openFind").assertIsNotEnabled()
        compose.onNodeWithTag("conversation").performTouchInput { pinch(Offset(centerX, centerY - 300f), Offset(centerX, centerY - 40f), Offset(centerX, centerY + 300f), Offset(centerX, centerY + 40f), 300) }; until { hasTag("chatFind") }
        compose.onNodeWithTag("chatFind").performTextInput("hello"); until { has("This chat couldn't be loaded, so nothing was searched.") }; assertFalse(has("in all"))
    }
    @Test fun findWordsAreHonest() {
        assertEquals("Loading this chat…", findWords(0, 0, 0, hasOlder = false, saved = false, loading = true))
        assertEquals("No match in the 4 messages loaded so far.", findWords(0, 0, 4, hasOlder = false, saved = false, loading = true))
        assertEquals("No match in the newest 12 messages.", findWords(0, 0, 12, hasOlder = true, saved = false))
        assertEquals("No match in all 1 message.", findWords(0, 0, 1, hasOlder = false, saved = false))
        assertEquals("No match in the 12 messages saved on this phone.", findWords(0, 0, 12, hasOlder = false, saved = true))
        assertEquals("2 of 3 in the newest 12 messages.", findWords(3, 1, 12, hasOlder = true, saved = false))
        // 0.0.5: the list has them all, none of them "the one shown".
        assertEquals("3 found in the newest 12 messages.", findWords(3, null, 12, hasOlder = true, saved = false))
        assertEquals("1 found in the 4 messages saved on this phone.", findWords(1, null, 4, hasOlder = true, saved = true))
        assertEquals("1 found in the 4 messages loaded so far.", findWords(1, null, 4, hasOlder = false, saved = false, failed = true))
        assertEquals("No match in all 1 message.", findWords(0, null, 1, hasOlder = false, saved = false))
    }
    @Test fun aPromptStaysInReachWhileFinding() {
        val s = chat("Web server", "Hi" to "Hello"); list(); open(s); val r = ask("go"); openFind("Hello"); r.approval("a1", "ls", "List"); until { hasTag("approvalCard") }; compose.onNodeWithTag("choice-deny").assertIsDisplayed()
    }

    // ---- 2: share ----

    private fun share(text: CharSequence?, type: String? = "text/plain", action: String = Intent.ACTION_SEND, flags: Int = 0) = Share.read(Intent(action).setType(type).addFlags(flags).apply { if (text != null) putExtra(Intent.EXTRA_TEXT, text) })
    @Test fun onlyPlainTextIsRead() {
        assertEquals(SharedText("https://example.com"), share(" https://example.com\n")); assertEquals(SharedText("a"), share("a", "TEXT/PLAIN; charset=utf-8"))
        assertNull(share("a", action = Intent.ACTION_MAIN)); assertNull(share("a", flags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)); assertNull(Share.read(null))
        for (t in listOf("text/html", "image/png", "*/*", null)) assertEquals("$t", SharedText(""), share("a", t)) // words only with what says it is plain text
        assertEquals(SharedText(""), share(null)); assertEquals(SharedText(""), share(" \u0000\n "))
        assertEquals(SharedText(""), Share.read(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, 7)))
    }
    @Test fun untrustedTextIsCleanedAndCapped() {
        assertEquals("a\nb\tcd", Share.clean("a\r\nb\tc\u0000\u0007‮⁦d").text)
        assertEquals(SharedText("x".repeat(Share.MAX)), Share.clean("x".repeat(Share.MAX)))
        val cut = Share.clean("x".repeat(Share.MAX - 1) + "😀 more"); assertTrue(cut.cut); assertEquals(Share.MAX - 1, cut.text.length)
    }
    /** Hermes's own patterns (agent/context_references.py, 0.23.5): none of them may match what another app shared. */
    @Test fun commandsForTheAgentAreSwitchedOff() {
        val hermes = listOf(Regex("""(?<![\p{L}\p{N}_/])@(?:(?:diff|staged)\b|(?:file|folder|git|url):\S+)"""), Regex("""(?<![\p{L}\p{N}_/])@[a-zA-Z][a-zA-Z0-9_-]*:\S+"""))
        for (t in listOf("@file:notes.txt", "see @file:\"a b\" now", "```\n@folder:.\n```", "x\n@url:http://h/", "(@git:3)", "@diff", "@staged.", "a @diff, b", "@@file:x", "\u2060@file:x", "@\u202Efile:x", "@\u0000file:x", "@issue:12", "é @url:x", "-@file:x", "@file:a @file:b", "@File:x", "@my_plug-in:v", "@file:\n@url:y", "@file:\"q\"", "@file:'q'", "@file:`q`", "@\u200Bfile:x", "@\u200B\u200Ddiff",
            "\u0007@file:x", "/\u0000 @file:x", "@\r\n@file:x")) {
            val s = Share.clean(t); assertTrue("$t -> ${s.text}", hermes.none { it.containsMatchIn(s.text) }); assertTrue(t, s.defused)
        }
        for (t in listOf("me@example.com", "git@github.com:a/b", "user@host:path", "@sam look", "@different", "a / b @ 3", "https://x/@file:y", "email: a@diff.com", "\uFF20file:x", "@file\uFF1Ax", "@DIFF", "@diffs", "@9:x", "@file x", "@file", "ends in @")) assertEquals(SharedText(t), Share.clean(t))
        assertEquals("@ file:a", Share.clean("@file:a").text)
        // what is already in the box can't become half of one: there is always an empty line in between, on either side
        for (mine in listOf("ends in @", "@file", "@file:", "@", "look at @git:")) for (theirs in listOf("file:x", ":x", "x", "diff", "`x`", "\"x\"", "file:", "@")) {
            val safe = Share.clean(theirs).text
            for (all in listOf(Drafts.joined(mine, safe), Drafts.joined(safe, mine))) assertTrue("$mine + $theirs", hermes.sumOf { it.findAll(all).count() } <= hermes.sumOf { it.findAll(mine).count() + it.findAll(safe).count() })
        }
        // cut first, then switched off: no half command at the end
        assertTrue(hermes.none { it.containsMatchIn(Share.clean("x".repeat(Share.MAX - 8) + " @file:abc").text) })
    }
    /** In the box it is the owner's text: not changed again by a restart, by typing, or on the way out. A leading slash does nothing by itself. */
    @Test fun whatIsInTheBoxIsWhatIsSent() {
        list(); h.graph.drafts.setText(Drafts.newChat("agent-0"), "mine @file"); h.graph.shared.value = Share.clean("@file:a and more"); until { hasTag("shareSheet") }; tapTag("share-agent-0"); tap("Add it"); until { hasTag("composer") }
        val want = "mine @file\n\n@ file:a and more"; assertEquals(want, box()); until { runBlocking { h.graph.store.drafts() }[Drafts.newChat("agent-0")]?.text == want }
        val again = UiHarness("Local" to local, restartOf = h, timing = timing); until { again.graph.drafts[Drafts.newChat("agent-0")].text == want }
        compose.onNodeWithTag("composer").performTextInput(" @file:own"); val mine = box(); assertTrue(mine, "@file:own" in mine); compose.onNodeWithTag("send").performClick(); until { local.runs.size == 1 }; assertEquals(mine, local.latestRun().input)
    }
    @Test fun aSharedSlashDoesNothingByItself() {
        list(); val posts = local.requests.count { it.method == "POST" }; h.graph.shared.value = Share.clean("/stop"); until { hasTag("shareSheet") }; tapTag("share-agent-0"); until { hasTag("composer") }; Thread.sleep(200); idle()
        assertEquals("/stop", box()); assertEquals(posts, local.requests.count { it.method == "POST" })
    }
    @Test fun itSaysThatTheyAreSwitchedOff() { list(); h.graph.shared.value = Share.clean("@file:a"); until { hasTag("shareSheet") }; assertTrue(has("They are switched off.")); tapTag("share-agent-0"); until { hasTag("composer") }; assertEquals("@ file:a", box()) }
    // #55: into a chat you're already having
    @Test fun sharedTextCanGoIntoARecentChat() {
        val s = chat("Web server", "Why is the disk full?" to "The logs grew.")
        list(); until { has("Web server") }; val posts = local.requests.count { it.method == "POST" }
        h.graph.shared.value = SharedText("the log line"); until { hasTag("shareSheet") }
        tapTag("share-chat-agent-0-${s.id}"); until { hasTag("composer") }
        compose.onNodeWithTag("composer").assertTextEquals("the log line")
        until { has("The logs grew.") } // that chat is open
        assertNull(h.graph.shared.value); Thread.sleep(200); idle()
        assertEquals("nothing is sent", posts, local.requests.count { it.method == "POST" })
    }
    @Test fun aRecentChatsDraftIsAskedAbout() {
        val s = chat("Web server", "Why is the disk full?" to "The logs grew.")
        list(); until { has("Web server") }
        val key = app.talaria.data.chatKey("agent-0", s.id); h.graph.drafts.setText(key, "mine")
        h.graph.shared.value = SharedText("theirs"); until { hasTag("shareSheet") }
        tapTag("share-chat-agent-0-${s.id}"); until { has("Add it to your draft?") }; assertEquals("mine", h.graph.drafts[key].text)
        tap("Add it"); until { hasTag("composer") }; assertEquals("mine\n\ntheirs", h.graph.drafts[key].text)
    }
    @Test fun theThreeMostRecentChatsAreOffered() {
        val chats = (1..4).map { i -> chat("Chat $i", "q$i" to "a$i").also { it.lastActive = 1_800_000_000.0 + i * 1000 } }
        list(); until { has("Chat 4") }
        h.graph.shared.value = SharedText("x"); until { hasTag("shareSheet") }
        assertEquals(listOf(false, true, true, true), chats.map { hasTag("share-chat-agent-0-${it.id}") })
    }
    @Test fun recentChatsAreMergedAcrossAgents() {
        val a1 = chat("Old one", "q" to "a").also { it.lastActive = 1_800_000_100.0 }
        val a2 = chat("Newest", "q" to "a").also { it.lastActive = 1_800_000_900.0 }
        val b1 = with(cloud) { newSession("Cloud chat").also { s -> s.addMessage(msg("user", "q")); s.addMessage(msg("assistant", "a")); s.lastActive = 1_800_000_500.0 } }
        val b2 = with(cloud) { newSession("Cloud older").also { s -> s.addMessage(msg("user", "q")); s.addMessage(msg("assistant", "a")); s.lastActive = 1_800_000_050.0 } }
        list("Local" to local, "Cloud" to cloud); until { has("Cloud chat") && has("Newest") }
        h.graph.shared.value = SharedText("x"); until { hasTag("shareSheet") }
        assertTrue(hasTag("share-chat-agent-0-${a2.id}") && hasTag("share-chat-agent-1-${b1.id}") && hasTag("share-chat-agent-0-${a1.id}"))
        assertFalse("only the 3 last touched", hasTag("share-chat-agent-1-${b2.id}"))
    }
    /** Shared into the chat that's open: it stays as it is (no reload), and the text is in its box. */
    @Test fun theOpenChatStaysOpen() {
        val s = chat("Web server", "Why is the disk full?" to "The logs grew.")
        list(); until { has("Web server") }; tap("Web server"); until { has("The logs grew.") }; idle()
        val loads = local.requests.count { "/messages" in it.path }
        h.graph.shared.value = SharedText("the log line"); until { hasTag("shareSheet") }
        tapTag("share-chat-agent-0-${s.id}"); until { !hasTag("shareSheet") }; idle(); Thread.sleep(300); idle()
        compose.onNodeWithTag("composer").assertTextEquals("the log line")
        assertEquals("not loaded again", loads, local.requests.count { "/messages" in it.path })
    }

    @Test fun sharedTextLandsInANewChatsBoxAndNothingIsSent() {
        list("Local" to local, "Cloud" to cloud); val posts = local.requests.count { it.method == "POST" }; h.graph.shared.value = SharedText("https://example.com/a"); until { hasTag("shareSheet") }; assertTrue(has("https://example.com/a"))
        tapTag("share-agent-0"); until { hasTag("composer") }; compose.onNodeWithTag("composer").assertTextEquals("https://example.com/a"); assertNull(h.graph.shared.value); assertFalse(hasTag("shareSheet"))
        until { runBlocking { h.graph.store.drafts() }[Drafts.newChat("agent-0")]?.text == "https://example.com/a" }
        Thread.sleep(200); idle(); assertEquals(posts, local.requests.count { it.method == "POST" }); assertTrue(cloud.requests.none { it.method == "POST" })
        assertTrue("nothing is fetched", local.requests.none { "example" in it.path })
    }
    @Test fun aDraftIsNeverReplaced() {
        list(); h.graph.drafts.setText(Drafts.newChat("agent-0"), "mine"); h.graph.shared.value = SharedText("theirs"); until { hasTag("shareSheet") }; tapTag("share-agent-0")
        until { has("Add it to your draft?") }; assertEquals("mine", box()); tap("Cancel"); until { hasTag("shareSheet") }; assertEquals("mine", box())
        tapTag("share-agent-0"); until { has("Add it to your draft?") }; tap("Add it"); until { hasTag("composer") }; assertEquals("mine\n\ntheirs", box()); assertNull(h.graph.shared.value)
    }
    @Test fun itWaitsForTheAppLock() {
        list(); h.graph.locked.value = true; idle(); h.graph.shared.value = SharedText("secret words"); idle(); assertFalse(hasTag("shareSheet")); assertFalse(has("secret words")); assertEquals("", box()); assertEquals("secret words", h.graph.shared.value!!.text)
        h.graph.locked.value = false; until { hasTag("shareSheet") }
        // locked while it is open, or while it asks
        h.graph.locked.value = true; until { !hasTag("shareSheet") }; h.graph.locked.value = false; until { hasTag("shareSheet") }
    }
    @Test fun withoutTextOrAgentsItSaysSo() {
        list(); h.graph.locked.value = true; h.graph.shared.value = SharedText(""); repeat(5) { ShadowLooper.idleMainLooper(); idle(); Thread.sleep(50) }; assertEquals("behind the lock even this waits", SharedText(""), h.graph.shared.value); h.graph.locked.value = false
        until { has("can be shared.") }; assertNull(h.graph.shared.value); assertFalse(hasTag("shareSheet"))
        h.write { removeAgent("agent-0") }; until { h.graph.agents.value.isEmpty() }; h.graph.shared.value = SharedText("", files = listOf("content://x/1")); until { has("Add an agent first") }; assertNull(h.graph.shared.value)
        // 1.11.1 (#118, review r1): text can still be kept in Collected with no agent: the sheet offers only that, and the share waits.
        h.graph.shared.value = SharedText("x"); until { hasTag("shareKeep") }; assertFalse(hasTag("share-agent-0")); assertEquals(SharedText("x"), h.graph.shared.value)
    }
    @Test fun aNewerShareIsNotLostToAnOlderOnesAnswer() {
        list(); h.graph.shared.value = SharedText("one"); until { hasTag("shareSheet") }; h.graph.shared.value = SharedText("two"); until { has("two") }; tapTag("share-agent-0"); until { hasTag("composer") }; assertEquals("two", box())
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun shareFitsASmallScreenWithHugeText() {
        list("AtomGPU Agent with a long name" to local, "Cloud" to cloud, fontScale = 2f); h.graph.shared.value = SharedText("A long text that somebody shared. ".repeat(40), cut = true); until { hasTag("shareSheet") }
        compose.onNodeWithTag("share-agent-1").performScrollTo().assertIsDisplayed().performClick(); until { hasTag("composer") }
    }

    // ---- 4: Tailscale ----

    @Test fun offOnlyWhenThereIsANetworkAndNoVpn() {
        networks(wifi = true, vpn = false); assertTrue(Tailscale.off(ctx))
        networks(wifi = true, vpn = true); assertFalse("some VPN is on", Tailscale.off(ctx))
        networks(wifi = false, vpn = false); assertFalse("no network: the phone can't tell", Tailscale.off(ctx))
        networks(wifi = true, vpn = false); Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)).setDefaultNetworkActive(false); assertFalse("none in use", Tailscale.off(ctx))
        networks(wifi = true, vpn = false); Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)).addNetwork(org.robolectric.shadows.ShadowNetwork.newInstance(103), null); assertFalse("one the phone says nothing about", Tailscale.off(ctx))
    }
    private val agent = AgentConfig("a", "Local", "http://x", 0xFF5EEAD4)
    private fun words(e: Throwable, off: Boolean) = ChatActions.errorText(agent, ApiException(ApiException.Kind.Network, cause = e), off)
    @Test fun onlyWhatAskedAboutTailscaleSaysItIsOff() {
        val asks = listOf(java.net.UnknownHostException("x"), java.net.SocketTimeoutException("x"))
        for (e in asks) { assertTrue("Is Tailscale on?" in words(e, false)); assertEquals("Tailscale is off, so Local can't be reached.", words(e, true)) }
        for (e in listOf(javax.net.ssl.SSLException("x"), java.net.ConnectException("Connection refused"))) assertEquals(words(e, false), words(e, true))
        assertEquals("Local rejected the key.", ChatActions.errorText(agent, ApiException(ApiException.Kind.Unauthorized), true))
    }
    private fun startedActivity() = Shadows.shadowOf(ctx as android.app.Application).nextStartedActivity
    @Test fun theListSaysItAndOpensTheStore() {
        chat("Server", "Hi" to "x"); networks(wifi = true, vpn = false); local.reachable = false; list(); until { has("Tailscale is off, so Local can't be reached, and no chats are saved on this phone.") }
        tapTag("openTailscale"); assertEquals("market://details?id=com.tailscale.ipn", startedActivity().dataString)
    }
    @Test fun withChatsSavedTheListSaysThatToo() {
        chat("Server", "Hi" to "x"); list(); until { has("Server") }
        networks(wifi = true, vpn = false); local.reachable = false; compose.runOnUiThread { h.graph.returns.value += 1 }
        until { has("Tailscale is off, so Local can't be reached. Showing saved chats.") }
    }
    @Test fun itOpensTailscaleItselfWhenInstalled() {
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(Tailscale.PACKAGE)
        Shadows.shadowOf(ctx.packageManager).addActivityIfNotPresent(android.content.ComponentName(Tailscale.PACKAGE, "x.Main")); Shadows.shadowOf(ctx.packageManager).addIntentFilterForActivity(android.content.ComponentName(Tailscale.PACKAGE, "x.Main"), android.content.IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        assertTrue(launch.`package` != null && Tailscale.open(ctx)); assertEquals(Tailscale.PACKAGE, startedActivity().component?.packageName)
    }
    @Test fun withAVpnOnTheListStaysAsItWas() { local.reachable = false; list(); until { has("Local is unreachable, and no chats are saved on this phone.") }; assertFalse(hasTag("openTailscale")) }
    /** The chat's model is known, so the message goes out and may have arrived. */
    @Test fun aFailedSendSaysItTooAndRetryStays() {
        val s = chat("Web server", "Hi" to "Hello").also { it.model = "anthropic/claude-sonnet-5-5" }; list(); open(s); until { has("claude-sonnet-5-5") }
        failsWithoutTailscale(); assertTrue("no 'it keeps working' about a message that isn't confirmed", has("It may have arrived. Trying again can't send it twice."))
    }
    /** #204: the agent hasn't said the chat's model yet, so nothing has left: that is what it says. */
    @Test fun oneThatNeverLeftSaysThatAndRetryStays() {
        val s = chat("Web server", "Hi" to "Hello"); local.sessionDelayMs = 20_000; list(); open(s); assertTrue(has("This chat's model"))
        failsWithoutTailscale(); assertTrue(has("Your message is kept here.")); assertFalse(has("may have arrived")); assertTrue(local.requests.none { it.method == "POST" && it.path == "/v1/runs" })
    }
    private fun failsWithoutTailscale() {
        networks(wifi = true, vpn = false); local.reachable = false; local.dropAllConnections(); type("go"); until(15_000) { hasTag("errorCard") }
        until { has("Tailscale is off, so Local can't be reached.") }; assertTrue(hasTag("openTailscale")); assertTrue(has("Try again"))
    }
    @Test fun jobsSayItToo() {
        networks(wifi = true, vpn = false); local.reachable = false; h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { app.talaria.ui.jobs.JobsScreen(h.graph, "agent-0") {} } }
        until(15_000) { has("Tailscale is off, so Local can't be reached.") }; assertTrue(hasTag("openTailscale")); assertTrue(has("Try again"))
    }
    /** SCR-16: the same among all agents, with one button for them all. */
    @Test fun allAgentsJobsSayItTooWithOneButton() {
        networks(wifi = true, vpn = false); local.reachable = false; cloud.reachable = false; h = UiHarness("Local" to local, "Cloud" to cloud, timing = timing); compose.setContent { TalariaTheme { app.talaria.ui.jobs.JobsScreen(h.graph, null) {} } }
        until(15_000) { has("Local. Is Tailscale on?") || has("Local can't be reached") }; idle()
        until(15_000) { has("Tailscale is off, so Local can't be reached.") && has("Tailscale is off, so Cloud can't be reached.") }
        assertEquals(1, compose.onAllNodes(hasTestTag("openTailscale")).fetchSemanticsNodes().size)
    }
    @Test fun aToastNeverTakesAnUndoAway() {
        networks(wifi = true, vpn = false); val t = app.talaria.ui.common.Toaster(); val e = ApiException(ApiException.Kind.Network)
        ChatActions.showError(ctx, t, agent, e); assertEquals("Open Tailscale", t.pending?.action); t.dismiss(t.pending!!.id)
        t.show("Archived", "Undo") {}; ChatActions.showError(ctx, t, agent, e); assertEquals("Undo", t.pending?.action); assertEquals("Tailscale is off, so Local can't be reached.", t.plain?.text)
    }

    // ---- 6: edit and ask again ----

    private val label = "Ask again: puts your question back in the message box to change"
    @Test fun theExactTextGoesIntoTheEmptyBoxAndTheOwnerSends() {
        val q = "  Why is it slow?\n\n- one\n- two"; val s = chat("Web server", q to "Because."); list(); open(s); until { has("Because.") }; assertFalse(hasLabel("Send again")); val n = local.runs.size
        compose.onNodeWithContentDescription(label).performClick(); idle(); assertEquals(q, h.graph.drafts[chatKey("agent-0", s.id)].text); assertEquals(n, local.runs.size)
        compose.onNodeWithTag("send").performClick(); until { local.runs.size == n + 1 }
    }
    @Test fun withSomethingInTheBoxItAsksFirst() {
        val s = chat("Web server", "First" to "Because."); list(); open(s); until { has("Because.") }; compose.onNodeWithTag("composer").performTextInput("mine"); val key = chatKey("agent-0", s.id)
        compose.onNodeWithContentDescription(label).performClick(); until { has("Add it to the box?") }; assertEquals("mine", h.graph.drafts[key].text); tap("Cancel"); assertEquals("mine", h.graph.drafts[key].text)
        compose.onNodeWithContentDescription(label).performClick(); until { has("Add it to the box?") }; tap("Add it"); assertEquals("mine\n\nFirst", h.graph.drafts[key].text); assertTrue(local.runs.isEmpty())
    }
    @Test fun itIsHiddenWhileATaskOrAQuestionIsActive() {
        val s = chat("Web server", "First" to "Because."); list(); open(s); until { hasLabel(label) }; val r = ask("go"); until { !hasLabel(label) }
        r.clarify("c1", "Which?", listOf("A", "B")); until { has("Which?") }; assertFalse(hasLabel(label)); r.finish(output = "Done."); until(15_000) { hasLabel(label) && has("Done.") }
    }
    @Test fun imagesAreSaidToBeMissing() {
        val s = local.newSession("Pics"); with(local) { s.addMessage(kotlinx.serialization.json.buildJsonObject { put("role", kotlinx.serialization.json.JsonPrimitive("user")); put("content", kotlinx.serialization.json.buildJsonArray {
            add(kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("text")); put("text", kotlinx.serialization.json.JsonPrimitive("What is this?")) })
            add(kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("image_url")); put("image_url", kotlinx.serialization.json.JsonPrimitive("x")) }) }) }); s.addMessage(msg("assistant", "A cat.")) }
        list(); open(s); until { has("A cat.") }; compose.onNodeWithContentDescription(label).performClick(); until { has("What was attached isn't included.") }; assertEquals("What is this?", h.graph.drafts[chatKey("agent-0", s.id)].text)
    }
    @Test fun aFailureKeepsItsOwnRetryOnly() {
        val s = chat("Web server", "First" to "Because."); list(); open(s); val r = ask("go"); r.delta("Half."); until { has("Half.") }; r.finish("failed", output = "", usage = null, error = "boom", transcript = emptyList()); until(15_000) { hasTag("errorCard") }; idle()
        assertTrue(has("Send again")); assertEquals("only the earlier, answered one", 1, compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().size)
    }

    @Test fun neitherDoesAFailureThatIsInTheHistory() {
        val s = chat("Web server", "First" to "Because."); list(); open(s); val r = ask("go"); r.delta("Half."); until { has("Half.") }; r.finish("failed", output = "Half.", usage = null, error = "boom"); until(15_000) { hasTag("errorCard") && h.graph.runs.trackers.value.isEmpty() }; idle()
        assertTrue(has("Half.")); assertEquals(1, compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().size)
    }
    /** Reopened, a failed turn has only Hermes's own line about it left: still not an answered question. */
    @Test fun aReopenedFailedTurnHasNoEdit() {
        val s = local.newSession("Failed"); with(local) { s.addMessage(msg("user", "First")); s.addMessage(msg("assistant", "Because.")); s.addMessage(msg("user", "Second")); s.addMessage(msg("assistant", "Half of")); s.addMessage(msg("assistant", "It failed.", kotlinx.serialization.json.buildJsonObject { put("finish_reason", kotlinx.serialization.json.JsonPrimitive("error")); put("display_kind", kotlinx.serialization.json.JsonPrimitive("failed_turn")) })) }
        list(); open(s); until { has("Half of") && hasTag("notice") }; assertEquals(1, compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().size)
    }

    /** A helper's result is a user row in Hermes's records (proven, background-results-proof): never sent as the owner's words. */
    @Test fun aHelpersResultIsNeverTheOwnersMessage() {
        val s = local.newSession("Helper"); with(local) { s.addMessage(msg("user", "My question")); s.addMessage(msg("assistant", "On it.")); s.addMessage(msg("user", "[ASYNC DELEGATION BATCH COMPLETE] /srv/log", kotlinx.serialization.json.buildJsonObject { put("display_kind", kotlinx.serialization.json.JsonPrimitive("async_delegation_complete")) })); s.addMessage(msg("assistant", "The helper is done.")) }
        list(); open(s); until { has("The helper is done.") }; assertEquals("no edit under it", 1, compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().size)
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id)); until { m.history.size == 4 }; assertEquals("My question", m.lastUserText())
        type("/retry"); until { local.runs.size == 1 }; assertEquals("My question", local.latestRun().input)
    }

    // ---- 7: tidy ----

    private fun settings() { h = UiHarness("Local" to local, "Cloud" to cloud, timing = timing) }
    private fun showSettings() { compose.setContent { TalariaTheme { app.talaria.ui.settings.SettingsScreen(h.graph, onBack = {}) } }; until { has("Storage") || has("STORAGE") || has("Notifications") || has("NOTIFICATIONS") }; idle() }
    @Test fun noPushSettings() { settings(); showSettings(); assertFalse(hasTag("push-agent-0")); assertFalse(has("ntfy")); assertTrue("no Turn on button", compose.onAllNodes(hasText("Turn on")).fetchSemanticsNodes().isEmpty()); assertTrue(has("keeps a quiet notification")) }

    // ---- small screens ----

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun findFitsASmallScreenWithHugeText() {
        val s = chat("Web server", *(1..40).map { "question $it." to "reply $it." }.toTypedArray()); list(fontScale = 2f); open(s); until { has("reply 40.") }; openFind("reply"); find("question")
        until { hasTag("findWords") }; for (t in listOf("findNext", "findPrevious", "findClose", "findText", "findWords", "findOlder")) compose.onNodeWithTag(t).assertIsDisplayed()
        assertTrue(compose.onNodeWithTag("findText").fetchSemanticsNode().boundsInRoot.width >= 80)
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun rowsAndSearchFitASmallScreenWithHugeText() {
        many(40); list(fontScale = 2f); until { has("Chat 39") }; val s = local.sessions.values.first { it.title == "Chat 39" }; h.graph.drafts.setText(chatKey("agent-0", s.id), "x"); until { hasTag("draft-${s.id}") }
        assertTrue(compose.onNodeWithTag("draft-${s.id}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width > 40)
        search("zzz"); until { hasTag("searchOlder") }; compose.onNodeWithTag("searchOlder").performScrollTo().assertIsDisplayed()
    }
}
