package app.talaria.notify

import android.app.Notification
import app.talaria.chat.ModelCatalog
import app.talaria.run.RunError
import app.talaria.run.Why
import app.talaria.ui.chat.errorWords
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #197, OUT-6 and OUT-9: a failure's notice says why, as its card does; and what may be read of each notice on a locked phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = app.talaria.TalariaApp::class)
class NoticeWordsTest : NoticeTest() {

    // ---- OUT-6 ----

    /** The card's heading, without its full stop. */
    private fun heading(e: RunError?) = errorWords(e!!, "Homelab", ModelCatalog.limit(h.graph.models.options.value["agent-0"], "openrouter")).first.removeSuffix(".")

    @Test fun everyFailureSaysWhyInTheWordsOfItsCard() {
        away()
        val said = mapOf(
            Why.Limit to "HTTP 429: The usage limit has been reached", Why.PerMinute to "Rate limit exceeded: requests per minute", Why.Throttled to "HTTP 429: too many requests",
            Why.Credit to "HTTP 402: Insufficient credits", Why.SignIn to "Codex auth is missing access_token. Run x", Why.BadKey to "HTTP 401: Incorrect API key provided",
            Why.Plan to "HTTP 403: plan does not include it", Why.Gone to "HTTP 404: The model `x` does not exist or you do not have access to it.", Why.Refused to "content_policy_blocked: HTTP 400: flagged",
            Why.Compressing to "concurrent compression", Why.TooLong to "This conversation has grown too long for gpt-5.5.", Why.CutOff to "peer closed connection without sending complete message body",
            Why.Down to "HTTP 503: Service unavailable.", Why.Restarted to "gateway shutdown", Why.Empty to null, Why.Unknown to "It broke in /srv/agent/secret.py",
        )
        assertEquals(Why.entries.toSet(), said.keys)
        for ((why, text) in said) {
            val (t, run) = running(ask = "do $why")
            if (why == Why.Empty) run.finish(output = "", transcript = emptyList()) else run.finish("failed", output = "", usage = null, error = text, transcript = emptyList())
            until("$why said") { "Couldn't finish · do $why" in titles() }
            val e = t.state.value.error as RunError.Failed; assertEquals(why, e.why)
            val n = titled("do $why"); val head = heading(e)
            // Unknown: the card's heading only says that it couldn't finish, and the agent's own error stays in the chat.
            assertEquals("$why", if (why == Why.Unknown) "Homelab" else if (head.startsWith("Homelab ")) head else "Homelab: $head", n.text())
            if (text != null) assertFalse("$why: never the agent's own words", text in n.extras.toString())
            assertFalse(n.extras.toString(), "secret.py" in n.extras.toString()); assertFalse("a failure sounds", n.quiet())
        }
        assertEquals("Homelab: The model's limit is reached", titled("do Limit").text())
        assertEquals("the agent is named once", "Homelab is signed out of its model", titled("do SignIn").text())
    }

    /** The agent says whose limit it is: the card names it, and so does the notice. */
    @Test fun aLimitNamesTheSameServiceAsTheCard() {
        away(); home.modelLimit = buildJsonObject { put("scope", "provider") }
        h.scope.launch { h.graph.models.load("agent-0", refresh = true) }; until("the agent's limits") { ModelCatalog.limit(h.graph.models.options.value["agent-0"], "openrouter") != null }
        val (t, run) = running(); run.finish("failed", output = "", usage = null, error = "HTTP 429: The usage limit has been reached", transcript = emptyList()); until("said") { active().isNotEmpty() }
        assertEquals("Homelab: OpenRouter's limit is reached", only().text()); assertEquals("Homelab: " + heading(t.state.value.error), only().text())
    }

    @Test fun theReasonComesBeforeTheStartOfTheReply() {
        away(); val (t, run) = running(); run.delta("The first half"); until("some words") { t.state.value.answer == "The first half" }
        run.finish("failed", output = "", usage = null, error = "peer closed connection without sending complete message body", transcript = emptyList()); until("said") { active().isNotEmpty() }
        assertEquals("Homelab: The reply was cut off\nThe first half", only().text())
        assertEquals("opened out too", only().text(), only().extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())
    }

    /** Its card is headed "Unfinished", which says no more than the notice's title: the reason under that heading. */
    @Test fun oneThatRanOutOfRoundsSaysThat() {
        away(); val (t, run) = running(); run.finish("failed", output = "Checked 3 of 5 disks so far.", exitReason = "max_iterations_reached(90/90)"); until("said") { active().isNotEmpty() }
        val reason = "It reached its limit of 90 rounds of work before it could finish"
        assertTrue(errorWords(t.state.value.error!!, "Homelab").second!!.startsWith("$reason."))
        assertEquals("Couldn't finish · check disks" to "Homelab: $reason\nChecked 3 of 5 disks so far.", only().title() to only().text())
    }

    /** An approval ran out, then nothing came: its card says that there was no reply, and so does the notice. Never "finished". */
    @Test fun anEmptyReplyThatMissedAnApprovalCouldNotFinish() {
        away(); val (t, run) = running()
        run.finish(output = "", transcript = home.heldRows("rm -rf build", home.heldTerminal(app.talaria.fake.FakeHermes.Held.Missed), "").dropLast(1)); until("said") { active().isNotEmpty() }
        assertEquals("Couldn't finish · check disks" to "Homelab: " + heading(t.state.value.error), only().title() to only().text())
        assertEquals("A task couldn't finish", only().publicVersion.title())
    }

    // ---- OUT-9 ----

    private val secrets = listOf("Homelab", "check disks", "Disks", "rm -rf", "Delete it", "limit is reached", "Which disk", "sda", "All fine", "df -h", "approval", "Stopp", "Denied", "agent-0")
    /** Everything Android could show of it: its words, buttons, ticker, sub-text, opened-out text and shortcut. */
    private fun plain(what: String, words: String, n: Notification) {
        assertEquals(what, words, n.title()); assertNull(what, n.extras.getCharSequence(Notification.EXTRA_TEXT)); assertNull(what, n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertNull(what, n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)); assertNull(what, n.extras.getCharSequence(Notification.EXTRA_TITLE_BIG)); assertNull(what, n.extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)); assertNull(what, n.extras.getCharSequence(Notification.EXTRA_INFO_TEXT))
        assertNull(what, n.tickerText); assertNull(what, n.shortcutId); assertNull(what, n.settingsText); assertNull(what, n.extras.getCharSequence(Notification.EXTRA_TEMPLATE))
        assertNull(what, n.extras.getCharSequence("android.shortCriticalText"))
    }
    private fun noSecret(what: String, n: Notification) { val all = n.extras.toString(); for (s in secrets) assertFalse("$what holds “$s”: $all", s in all) }
    private fun hides(what: String, words: String, n: Notification) {
        val open = n.publicVersion; assertNotNull("$what: nothing for a phone that hides notices", open)
        plain(what, words, open); noSecret(what, open); assertTrue("$what: no buttons", open.actions.isNullOrEmpty())
        assertEquals("$what: never marked as fit for everybody", Notification.VISIBILITY_PRIVATE, n.visibility); assertNull(what, n.shortcutId); assertNull(what, n.tickerText)
        if (Notifier.private) { plain(what, words, n); assertEquals("$what: at most Review", emptyList<String>(), n.actions.orEmpty().map { it.title.toString() } - "Review") }
        else assertFalse("$what: with the lock off it says more", n.title() == words)
    }

    private val needs = "A task needs you"; private val update = "A task has an update"
    /** Every notice the app posts, through the app itself, with the app lock on or off. */
    private fun everyNotice(lock: Boolean) {
        away(NotifyPrefs(helpers = true)); Notifier.private = lock
        var n = 0
        fun next(what: String, words: String, which: () -> Notification? = { active().singleOrNull()?.notification }) {
            until(what) { which() != null }; hides(what, words, which()!!); Notifier.cancelAll(h.context); until("cleared") { active().isEmpty() }; n++
        }
        fun ended(what: String, words: String, end: (app.talaria.fake.FakeHermes.Run) -> Unit) { val (t, r) = running(); end(r); until("$what: over") { t.state.value.synced }; next(what, words) }
        ended("finished", "A task finished") { it.finish(output = "All fine.") }
        ended("failed", "A task couldn't finish") { it.finish("failed", output = "", usage = null, error = "HTTP 429: The usage limit has been reached", transcript = emptyList()) }
        ended("empty reply", "A task couldn't finish") { it.finish(output = "", transcript = emptyList()) }
        ended("stopped: it didn't finish", update) { it.finish("cancelled", output = "", usage = null, transcript = emptyList()) }
        ended("nobody saw how it ended", update) { it.streamGone = true; it.statusGone = true; home.dropAllConnections() }
        ended("missed approval", "A task finished") { it.finish(output = "The rest.", transcript = home.heldRows("rm -rf build", home.heldTerminal(app.talaria.fake.FakeHermes.Held.Missed), "The rest.")) }

        val (t, r) = running()
        r.approval("p1", "rm -rf build", "Delete it"); next("approval", needs); r.settle("p1")
        r.approval("p2", "rm -rf build", "Delete it", timeoutS = 300); next("timed approval", needs); r.settle("p2")
        r.clarify("q1", "Which disk?", listOf("sda", "sdb")); next("question", needs); r.settle("q1"); until("nothing asked") { t.state.value.prompts.isEmpty() }
        fun helper(event: String, done: Boolean) { r.emit(event, buildJsonObject { put("preview", "count"); if (done) put("status", "completed") }); settle(300) }
        helper("subagent.start", false); helper("subagent.complete", true); next("helper finished, its task goes on", update)

        // What became of a tap. With the app lock on there is nothing to tap: from a notice posted before.
        val sid = t.state.value.sessionId!!; val id = r.id
        fun said(what: String, words: String, say: suspend () -> Unit) { h.scope.launch { say() }; next(what, words) }
        val stop = Notifier.Stop(home.baseUrl, id, "check disks", t.localId)
        said("a task to stop that is gone", update) { stopAndSay(h.context, h.graph, "agent-0", sid, Notifier.Stop(home.baseUrl, "other", "check disks")) }
        said("a request that is gone", update) { denyAndSay(h.context, h.graph, "agent-0", sid, Notifier.Deny("http://elsewhere", id, "p9", 1, "check disks")) }
        home.stopAlways = 502
        said("a Stop that didn't work", needs) { stopAndSay(h.context, h.graph, "agent-0", sid, stop) }
        home.stopAlways = null
        said("a Deny on an older version's notice", needs) { denyAndSay(h.context, h.graph, "agent-0", sid, Notifier.Deny(home.baseUrl, id, "p9", 1, "check disks")) }
        r.approval("p9", "rm -rf build"); next("one more approval", needs); home.approvalStatus.set(502)
        said("a Deny nobody knows of", needs) { denyAndSay(h.context, h.graph, "agent-0", sid, Notifier.Deny(home.baseUrl, id, "p9", 1, "check disks", asked = h.graph.prints.of(t.state.value.prompts.single()))) }
        assertEquals("it was sent", 1, home.requests.count { it.method == "POST" && it.path.endsWith("/approval") }); home.approvalStatus.set(null); r.settle("p9"); until("nothing waits") { t.state.value.prompts.isEmpty() }
        said("an answer that wasn't sent", needs) { answerAndSay(h.context, h.graph, AnswerTap("agent-0", sid, Notifier.Answer(home.baseUrl, id, "q9", 1, 0, "about", "check disks"), "", typed = false)) }
        said("a retry that was cancelled", update) { stopAndSay(h.context, h.graph, "agent-0", sid, Notifier.Stop(home.baseUrl, id, "check disks", t.localId, cancel = true)) }

        for (w in listOf(h.graph.working(), h.graph.working().copy(needsYou = true), h.graph.working().copy(tasks = true, stop = null))) {
            assertTrue("a chat is named", "check disks" in w.title)
            hides("working", "Talaria is working…", Notifier.ongoing(h.context, w)); assertTrue(Notifier.ongoing(h.context, w).publicVersion.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)); n++
        }

        home.stopAlways = 500; home.runPostDelayMs = 800
        run { val before = home.requests.count { it.path == "/v1/runs" }; val s = home.newSession("Disks").id
            val slow = h.graph.runs.prepare(h.graph.agents.value[0], s, "check disks", app.talaria.run.ModelChoice(null, null, null)).also { h.graph.runs.begin(it) }
            until("it has arrived") { home.requests.count { it.path == "/v1/runs" } > before }; h.scope.launch { slow.stop() }
            next("Stop didn't go through", needs); home.stopAlways = null; home.runPostDelayMs = 0
            home.runs.values.filter { it.sessionId == s }.forEach { it.finish(output = "All fine.") }; until("over") { slow.state.value.synced }; settle(300); Notifier.cancelAll(h.context) }

        r.status = "unknown"; r.streamGone = true; home.dropAllConnections(); next("agent restarted", needs)
        home.runPost429.set(20); h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], home.newSession("Disks").id, "check disks", app.talaria.run.ModelChoice(null, null, null)))
        next("not sent", needs); home.runPost429.set(0)
        running(); home.reachable = false; home.dropAllConnections(); next("lost touch", update) { active().firstOrNull { it.tag == Notifier.LOST }?.notification }
        assertEquals("all of them were looked at", 25, n)
    }
    @Test fun withTheAppLockOffEveryNoticeHasAVersionForALockedPhone() = everyNotice(lock = false)
    @Test fun withTheAppLockOnEveryNoticeSaysOnlyThat() = everyNotice(lock = true)

    /** The three that work: said with the app lock off, for a phone that hides them. */
    @Test fun aStopAndADenyThatWorkedSayNothingOnALockedPhone() {
        away(); home.ignoreStop = true; val (_, r) = running(); r.approval("p1", "rm -rf build", "Delete it"); until("asked") { titles().any { "Needs" in it } }
        tapDeny(denyButton(only())); until("denied") { texts() == listOf("Denied.") }; hides("Denied.", update, only()); Notifier.cancelAll(h.context)
        until("working again") { h.graph.working().stop != null }; tapStop(); until("stopping") { texts() == listOf("Stopping it.") }; hides("Stopping it.", update, only())
        r.finish("cancelled", output = "", usage = null, transcript = emptyList()); until("stopped") { titles().any { "Stopped" in it } }; hides("Stopped", update, only())
    }

    /** Until the lock's setting has been read it counts as on. */
    @Test fun notKnownYetCountsAsOn() {
        away(); val never = kotlinx.coroutines.flow.flow<app.talaria.data.AppSettings> { kotlinx.coroutines.awaitCancellation() }
        app.talaria.AppLock(never, h.scope, active = true); val (_, r) = running(); r.approval("p1", "rm -rf build", "Delete it")
        until("asked") { active().isNotEmpty() }; plain("not known yet", needs, only()); noSecretBut("not known yet", only())
    }
    /** With the lock on the notice still carries whose it is, for the app itself: nothing of that is shown. */
    private fun noSecretBut(what: String, n: Notification) { val all = n.extras.toString(); for (s in secrets - "agent-0") assertFalse("$what holds “$s”: $all", s in all) }

    /** The lock turned on with notices up: they go, and what still waits is said again in plain words. */
    @Test fun turningTheLockOnTakesTheWordsAway() {
        away(); val (_, r) = running(); r.approval("p1", "rm -rf build", "Delete it"); until("asked") { titles().any { "Needs" in it } }
        Notifier.private = true; h.graph.lock.onTurnedOn(); assertTrue(active().isEmpty())
        r.approval("p2", "df -h", "Free space"); until("both said, each by itself") { active().size == 2 }
        for (n in active().map { it.notification }) { plain("after turning it on", needs, n); noSecretBut("after turning it on", n) }
    }

    @Test fun aLockedPhoneIsOfferedNoAnswer() {
        away(); guard().setKeyguardLocked(true)
        val (_, r) = running(); r.clarify("q1", "Which disk?", listOf("sda", "sdb")); until("asked") { active().isNotEmpty() }
        assertTrue(only().actions.isNullOrEmpty()); hides("question", needs, only())
    }
}
