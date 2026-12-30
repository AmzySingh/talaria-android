package app.talaria.ui

import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import app.talaria.data.chatKey
import app.talaria.data.Drafts
import app.talaria.fake.FakeHermes
import app.talaria.Share
import app.talaria.SharedText
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** What another app shares: read as plain text, cleaned, offered to a chat or a new one, and never sent by itself. */
class ShareSheetTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private fun tap(text: String) { compose.onNodeWithText(text).performClick(); idle() }
    private fun tapTag(tag: String) { compose.onNodeWithTag(tag).performClick(); idle() }
    private fun list(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), fontScale: Float = 1f) {
        h = UiHarness(*agents, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") && h.graph.health.status.value.size == agents.size }; idle()
    }
    private fun chat(title: String, vararg turns: Pair<String, String>) = with(local) { newSession(title).also { s -> turns.forEach { (q, a) -> s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) } } }
    private fun box() = h.graph.drafts[Drafts.newChat("agent-0")].text
    private fun share(text: CharSequence?, type: String? = "text/plain", action: String = Intent.ACTION_SEND, flags: Int = 0) = Share.read(Intent(action).setType(type).addFlags(flags).apply { if (text != null) putExtra(Intent.EXTRA_TEXT, text) })
    @Test fun onlyPlainTextIsRead() {
        assertEquals("a\nb\tcd", Share.clean("a\r\nb\tc\u0000\u0007‮⁦d").text)
        assertEquals(SharedText("https://example.com"), share(" https://example.com\n")); assertEquals(SharedText("a"), share("a", "TEXT/PLAIN; charset=utf-8"))
        assertNull(share("a", action = Intent.ACTION_MAIN)); assertNull(share("a", flags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)); assertNull(Share.read(null))
        for (t in listOf("text/html", "image/png", "*/*", null)) assertEquals("$t", SharedText(""), share("a", t)) // words only with what says it is plain text
        assertEquals(SharedText(""), share(null)); assertEquals(SharedText(""), share(" \u0000\n "))
        assertEquals(SharedText(""), Share.read(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, 7)))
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
}
