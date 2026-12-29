package app.talaria.notify

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import app.talaria.api.Prompt
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.run.Timing
import app.talaria.ui.TestApp
import app.talaria.ui.UiHarness
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CountDownLatch

/**
 * 1.12.0 (#159): a question answered on its notice. Once, only that question, only with the phone unlocked and the app lock off,
 * and what is said is what is known. An approval's notice never takes an answer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class AnswerNoticeTest {
    private val home = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var states: (List<RunUi>) -> Unit
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    @After fun tearDown() { LateList.asOf = null; Notifier.private = false; UiHarness.closeAll(); home.close() }

    private fun until(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("not in time: $what; shown: ${active().map { listOf(it.tag, it.notification.title(), it.notification.text(), it.notification.labels()) }}; answers: ${home.answers}")
            ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(10)
        }
    }
    private fun settle(ms: Long = 400) { app.talaria.ui.Quiet.pass(ms) }

    /** Away from the screen, its notices wired as [app.talaria.AppGraph] does when it watches the process. [follows]: its service runs. */
    private fun harness(restartOf: UiHarness? = null, follows: Boolean = true, second: FakeHermes? = null) {
        h = UiHarness("Homelab" to home, *listOfNotNull(second).map { "Cloud" to it }.toTypedArray(), restartOf = restartOf, timing = timing, inFront = false)
        val g = h.graph
        g.foreground.value = false; g.keepAlive.value = follows
        until("the agents") { g.agents.value.isNotEmpty() }
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context)
        val m = g.javaClass.getDeclaredMethod("onRunStates", List::class.java).apply { isAccessible = true }
        states = { m.invoke(g, it) }
        h.scope.launch { g.runs.states.collect { states(it) } }
        ShadowLooper.idleMainLooper()
    }
    private fun inThread(work: suspend () -> Unit) { val w = Thread { runBlocking { work() } }.apply { start() }; until("saved") { !w.isAlive } }

    private fun active() = h.context.getSystemService(NotificationManager::class.java).activeNotifications.filter { it.id != Notifier.ONGOING_ID }
    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
    private fun Notification.opened() = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
    private fun Notification.labels() = actions.orEmpty().map { it.title.toString() }
    private fun texts() = active().map { it.notification.text() }
    private fun only() = active().single().notification

    private fun running(on: FakeHermes = home, agent: Int = 0): Pair<RunTracker, FakeHermes.Run> {
        val before = on.runs.size
        val t = h.graph.runs.prepare(h.graph.agents.value[agent], on.newSession("Disks").id, "check disks", ModelChoice(null, null, null)).also { h.graph.runs.begin(it) }
        until("the task runs") { on.runs.size > before && t.state.value.runId != null }
        return t to on.latestRun()
    }
    private val hint = "\nReply \"skip\" to skip this question."
    private val yesNo = listOf("Yes (Recommended)", "No")
    /** The app away, one task asking [question] on its notice. */
    private fun asked(question: String = "Go through the bastion?$hint", choices: List<String> = yesNo, multi: Boolean = false): Pair<RunTracker, FakeHermes.Run> {
        harness(); val r = running()
        r.second.clarify("q1", question, choices, multi)
        until("asked") { active().any { "Has a question" in it.notification.title() } }
        return r
    }
    /** What Android hands over for a tap on [label], with the [words] typed. */
    private fun tapped(label: String, words: String? = null, on: Notification = only()): AnswerTap {
        val a = on.actions.first { it.title.toString() == label }
        val i = Intent(Shadows.shadowOf(a.actionIntent).savedIntent)
        if (words != null) android.app.RemoteInput.addResultsToIntent(a.remoteInputs, i, Bundle().apply { putCharSequence(Notifier.WORDS, words) })
        return AnswerTap.read(i)!!
    }
    private fun send(t: AnswerTap): Job = h.scope.launch { answerAndSay(h.context, h.graph, t) }
    private fun sent(t: AnswerTap) { val j = send(t); until("answered") { j.isCompleted }; settle(200) }
    private fun posts(on: FakeHermes = home) = on.requests.count { it.method == "POST" && (it.path.endsWith("/clarify") || it.path.endsWith("/approval")) }
    private fun kept(t: RunTracker) = h.graph.drafts[chatKey("agent-0", t.state.value.sessionId!!)].answers.map { it.promptId to it.text }
    private fun guard() = Shadows.shadowOf(h.context.getSystemService(android.app.KeyguardManager::class.java))
    private val open = " Open the chat to answer."
    private val inChat = " Your words are kept in the chat."
    private val inBox = " Your words are there, with the question."
    /** The phone's clock runs on by [ms] in a moment. */
    private fun later(ms: Long) = repeat((ms / 200).toInt()) { ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(5) }

    // ---- what is offered ----

    @Test fun aQuestionsChoicesAreButtonsWithReplyBesideThem() {
        asked()
        val n = only()
        assertEquals("Homelab: Go through the bastion?", n.text())
        assertEquals(listOf("Yes", "No", "Reply"), n.labels())
        assertEquals("Homelab: Go through the bastion?\n• Yes (recommended)\n• No", n.opened())
        assertTrue("never from a locked phone", n.actions.all { it.isAuthenticationRequired })
        assertTrue("no answers the phone made up", n.actions.none { it.allowGeneratedReplies })
        assertEquals(listOf("Your answer"), n.actions[2].remoteInputs.map { it.label.toString() })
        assertTrue(n.actions.take(2).all { it.remoteInputs.isNullOrEmpty() })
    }

    @Test fun threeButtonsAtMostAndLongChoicesAreReadInFull() {
        fun offer(vararg c: String) = answerable(Prompt(Prompt.Kind.Clarify, "q", 1, question = "Which?", choices = c.toList()), "http://a", "r", "about", "chat")!!
        fun shape(a: Notifier.Answer) = a.choices.map { it.first } to a.typed
        assertEquals(listOf("a", "b", "c") to false, shape(offer("a", "b", "c")))
        assertEquals(emptyList<String>() to true, shape(offer("a", "b", "c", "d")))
        assertEquals("\n• a\n• b\n• c\n• d", offer("a", "b", "c", "d").detail)
        val long = "Restart the whole server at once"
        assertEquals(emptyList<String>() to true, shape(offer(long, "No")))
        assertTrue(long in offer(long, "No").detail)
        assertEquals(emptyList<String>() to true, shape(offer()))
    }

    @Test fun severalChoicesAtOnceOnlyOpenTheChat() { asked(multi = true); assertEquals(emptyList<String>(), only().labels()) }

    @Test fun twoQuestionsWaitingOnlyOpenTheChat() {
        harness(); val (t, _) = running(); settle()
        fun q(id: String) = Prompt(Prompt.Kind.Clarify, id, 1, question = "Which $id?", choices = listOf("a", "b"))
        states(listOf(t.state.value.copy(prompts = listOf(q("x1"), q("x2")))))
        assertEquals("Homelab: Which x1?", only().text()); assertEquals(emptyList<String>(), only().labels())
        states(listOf(t.state.value.copy(prompts = listOf(q("x3")))))
        assertEquals("Homelab: Which x3?", only().text()); assertEquals("one is offered", listOf("a", "b", "Reply"), only().labels())
    }

    @Test fun aQuestionWithoutANumberOnlyOpensTheChat() = assertNull(answerable(Prompt(Prompt.Kind.Clarify, "q", null, question = "Which?"), "http://a", "r", "about", "chat"))

    @Test fun onALockedPhoneNothingIsOffered() {
        harness(); guard().setKeyguardLocked(true); val (_, run) = running()
        run.clarify("q1", "Which disk?", yesNo); until("asked") { active().isNotEmpty() }
        assertEquals(emptyList<String>(), only().labels()); assertFalse("• Yes" in only().opened())
        run.settle("q1"); until("gone") { active().isEmpty() }
        guard().setKeyguardLocked(false); guard().setIsDeviceLocked(true)
        run.clarify("q2", "Which disk?", yesNo); until("asked") { active().isNotEmpty() }
        assertEquals(emptyList<String>(), only().labels())
    }

    @Test fun withTheAppLockOnNothingIsOfferedOrShown() {
        harness(); Notifier.private = true; val (_, run) = running()
        run.clarify("q1", "Which disk?", yesNo); until("asked") { active().isNotEmpty() }
        assertEquals(emptyList<String>(), only().labels())
        assertFalse("Which disk" in only().extras.toString()); assertFalse("Yes" in only().extras.toString())
    }

    @Test @Config(sdk = [30, 35]) fun onlyTheReplysIntentCanBeFilledInAndAllNameTheReceiver() {
        asked()
        val shadows = only().actions.map { Shadows.shadowOf(it.actionIntent) }
        assertTrue(shadows.all { it.savedIntent.component?.className == AnswerReceiver::class.java.name && it.flags and PendingIntent.FLAG_ONE_SHOT != 0 })
        if (android.os.Build.VERSION.SDK_INT >= 31) assertEquals(listOf(false, false, true), shadows.map { it.flags and PendingIntent.FLAG_MUTABLE != 0 })
        assertEquals(listOf(true, true, false), shadows.map { it.flags and PendingIntent.FLAG_IMMUTABLE != 0 })
        assertEquals(3, shadows.map { it.savedIntent.data }.toSet().size)
        val receiver = h.context.packageManager.getReceiverInfo(android.content.ComponentName(h.context, AnswerReceiver::class.java), 0)
        assertFalse(receiver.exported)
    }

    /** Whoever fills in Reply's intent can add words to it, not make it about something else. */
    @Test fun aReplyChangedIntoSomethingElseIsNoAnswer() {
        asked()
        val a = only().actions.last(); val i = Shadows.shadowOf(a.actionIntent).savedIntent
        assertEquals("q1", AnswerTap.read(Intent(i))?.a?.promptId)
        assertNull(AnswerTap.read(Intent(i).putExtra("typed", false).putExtra("choice", "Yes (Recommended)")))
        assertNull(AnswerTap.read(Intent(i).putExtra("prompt", "q2"))); assertNull(AnswerTap.read(Intent(i).putExtra("run", "other")))
        assertNull(AnswerTap.read(Intent(i).putExtra("agent", "agent-1"))); assertNull(AnswerTap.read(Intent(i).putExtra("asked", 1)))
    }

    // ---- a question that can't be read whole ----

    @Test fun aLongQuestionOnlyOpensTheChat() {
        val long = "Shall I move the photos to the new disk, check every one of them against the old disk, tell you which ones differ, then empty the old disk, take it out of the pool and delete all of the old backups on the other disks as well?"
        val (_, run) = asked(question = long + hint)
        assertEquals(emptyList<String>(), only().labels()); assertEquals("Homelab: $long", only().opened())
        run.settle("q1"); until("gone") { active().isEmpty() }
        run.clarify("q2", "Which of these should go first?", (1..6).map { "The photos of year number $it and all that belongs to them" })
        until("asked") { active().isNotEmpty() }
        assertEquals("choices that don't fit either", emptyList<String>(), only().labels()); assertEquals("Homelab: Which of these should go first?", only().opened())
    }

    @Test fun withLargerTextLessCanBeRead() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val q = "Homelab: Shall I restart the web server now, or wait until tonight?"
        assertTrue(Notifier.readable(ctx, q)); assertTrue(Notifier.readable(ctx, "x".repeat(210))); assertFalse(Notifier.readable(ctx, "x".repeat(211)))
        assertFalse("each line counts", Notifier.readable(ctx, (1..7).joinToString("\n")))
        assertFalse("wide letters", Notifier.readable(ctx, "問".repeat(106)))
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        assertFalse(Notifier.readable(ctx, q)); assertTrue(Notifier.readable(ctx, "Homelab: Go through the bastion?"))
    }

    /** Android 14 shows the buttons on the closed notice too, with one line of the question: a longer one says there that it goes on. */
    @Test fun aQuestionThatGoesOnSaysSoInTheClosedNotice() {
        val more = "Pull down to read it all · "; val long = "Homelab: Shall I restart the web server now, or wait until tonight?"
        val (_, run) = asked(question = long.removePrefix("Homelab: ") + hint)
        assertEquals(listOf("Yes", "No", "Reply"), only().labels()); assertEquals(more + long, only().text()); assertEquals("opened, it is the question", "$long\n• Yes (recommended)\n• No", only().opened())
        fun next(id: String, question: String, choices: List<String>) { run.settle("q${id.toInt() - 1}"); until("gone") { active().isEmpty() }; run.clarify("q$id", question, choices); until("asked") { active().isNotEmpty() } }
        next("2", "Which?", listOf("a", "b", "c", "d")); assertEquals(listOf("Reply"), only().labels()); assertEquals("choices that aren't buttons", more + "Homelab: Which?", only().text())
        next("3", "Which?", listOf("a", "b")); assertEquals("a short one is as it was", "Homelab: Which?", only().text())
        org.robolectric.RuntimeEnvironment.setFontScale(2f)
        next("4", "Go through the bastion?", yesNo); assertEquals(3, only().labels().size); assertEquals("with large text less fits", more + "Homelab: Go through the bastion?", only().text())
    }

    // ---- taken back before Android lists it ----

    private fun question(id: String) = Prompt(Prompt.Kind.Clarify, id, 1, question = "Which $id?", choices = listOf("a", "b"))
    private fun late() { LateList.asOf = h.context.getSystemService(NotificationManager::class.java).activeNotifications }
    /** What is really up. */
    private fun up(): List<String> { LateList.asOf = null; return texts() }

    /** Two questions settled at the same moment: the second one's notice is posted and taken back before Android lists it. */
    @Test @Config(shadows = [LateList::class]) fun twoQuestionsSettledTogetherLeaveNoNotice() {
        harness(); val (t, _) = running(); settle(); fun now(vararg q: String) = states(listOf(t.state.value.copy(hadPrompt = true, prompts = q.map(::question))))
        now("x1", "x2"); assertEquals(listOf("Homelab: Which x1?"), texts())
        late(); now("x2"); now()
        assertEquals(emptyList<String>(), up())
    }
    @Test @Config(shadows = [LateList::class]) fun aPromptThatJoinsAtOnceTakesTheButtonsAway() {
        harness(); val (t, _) = running(); settle(); fun now(vararg q: String) = states(listOf(t.state.value.copy(hadPrompt = true, prompts = q.map(::question))))
        late(); now("x1"); now("x1", "x2")
        assertEquals(listOf("Homelab: Which x1?"), up()); assertEquals(emptyList<String>(), only().labels())
    }
    /** Every notice that is taken back by what it is about, and all of a chat's and an agent's. */
    @Test @Config(shadows = [LateList::class]) fun whateverIsTakenBackAtOnceGoes() {
        harness(); fun post(about: String?, tag: String? = null, chat: String? = "s1") = Notifier.notice(h.context, Notifier.CH_ATTENTION, "title", about, "agent-0", chat, tag = tag, about = about)
        for ((about, tag) in listOf("t|q1|1" to null, "t|a1|1" to Notifier.approvalTag("a1", 1), "unsent|t" to Notifier.UNSENT, "lost|agent-0" to Notifier.LOST)) {
            late(); post(about, tag); assertEquals(listOf(about), up()); LateList.asOf = emptyArray(); Notifier.withdraw(h.context, about = about); assertEquals("$about", emptyList<String>(), up())
        }
        late(); post("t|q1|1"); Notifier.withdraw(h.context, prefix = "t|"); assertEquals("its task is over", emptyList<String>(), up())
        late(); post("t|a1|1", Notifier.approvalTag("a1", 1)); Notifier.cancel(h.context, "agent-0", "s1"); assertEquals("the chat is opened", emptyList<String>(), up())
        late(); post("t|a1|1", Notifier.approvalTag("a1", 1)); post("done"); assertEquals("one notice for a chat", listOf("done"), up())
        late(); post("t|q1|1", chat = "s2"); Notifier.cancelAgent(h.context, "agent-0"); assertEquals("its agent is removed", listOf<String>(), up().filter { it != "done" })
    }
    @Test @Config(shadows = [LateList::class]) fun onlyWhatIsMeantIsTakenBack() {
        harness(); fun post(about: String, chat: String) = Notifier.notice(h.context, Notifier.CH_ATTENTION, "title", about, "agent-0", chat, about = about)
        post("t|q1|1", "s1"); late(); post("t|q2|1", "s1"); post("u|q1|1", "s2")
        Notifier.withdraw(h.context, about = "t|q1|1"); assertEquals("the newer question in its place stays", setOf("t|q2|1", "u|q1|1"), up().toSet())
        Notifier.withdraw(h.context, prefix = "t|"); assertEquals("another chat's stays", listOf("u|q1|1"), up())
    }
    /** Android can drop a change to a notice that comes too fast on others: what it lists is then the older one for good, and that place is still emptied. */
    @Test @Config(shadows = [LateList::class]) fun oneAndroidNeverListsIsTakenBackLaterToo() {
        harness(); fun post(about: String) = Notifier.notice(h.context, Notifier.CH_ATTENTION, "title", about, "agent-0", "s1", about = about)
        post("t|q1|1"); late(); post("t|q2|1"); Notifier.withdraw(h.context, about = "t|q1|1"); later(6_000)
        Notifier.withdraw(h.context, about = "t|q2|1"); assertEquals(emptyList<String>(), up())
    }
    /** Posted before Android closed the app: only the list knows of it. */
    @Test fun oneFromBeforeTheAppStartedIsStillTakenBack() {
        harness(); val nm = h.context.getSystemService(NotificationManager::class.java)
        nm.notify(77, Notification.Builder(h.context, Notifier.CH_ATTENTION).setSmallIcon(android.R.drawable.ic_dialog_info).setContentText("old").addExtras(Bundle().apply { putString("talaria.about", "old|q1|1") }).build())
        assertEquals(listOf("old"), texts()); Notifier.withdraw(h.context, prefix = "old|"); assertEquals(emptyList<String>(), texts())
    }

    // ---- another prompt joins it ----

    @Test fun aSecondPromptTakesTheButtonsAway() {
        val (t, run) = asked(); assertEquals(3, only().labels().size)
        run.clarify("q2", "Delete the old disk?", yesNo); until("both wait") { t.state.value.prompts.size == 2 }
        until("no buttons") { only().labels().isEmpty() }
        assertEquals("Homelab: Go through the bastion?", only().text()); assertEquals("Homelab: Go through the bastion?", only().opened())
        run.settle("q1"); until("the next") { texts() == listOf("Homelab: Delete the old disk?") }
        assertEquals("alone, it can be answered", listOf("Yes", "No", "Reply"), only().labels())
        run.approval("p1", "ls", "List"); until("an approval too") { t.state.value.prompts.size == 2 }
        until("no buttons") { only().labels().isEmpty() }
    }

    @Test fun withAnotherPromptWaitingNothingIsSent() {
        val (t, run) = asked(); val reply = tapped("Reply", "Go")
        run.clarify("q2", "Delete the old disk?", yesNo); until("both wait") { t.state.value.prompts.size == 2 }
        sent(reply)
        assertEquals(0, posts()); assertEquals(listOf("Nothing was sent.$open$inBox"), texts()); assertEquals(listOf("q1" to "Go"), kept(t))
    }

    @Test fun withAnApprovalWaitingTooNothingIsSent() {
        val (t, run) = asked(); val yes = tapped("Yes")
        run.approval("p1", "ls", "List"); until("both wait") { t.state.value.prompts.size == 2 }
        sent(yes)
        assertEquals(0, posts()); assertEquals(listOf("Nothing was sent.$open"), texts())
    }

    /** The question is still open then, and its buttons would do nothing any more. */
    @Test fun aLostAnswerTakesTheQuestionsPlaceAlsoWithAnotherWaiting() {
        val (t, run) = asked(); val yes = tapped("Yes")
        val hold = CountDownLatch(1); home.respondHeld.set(hold); home.failResponds.set(1)
        val j = send(yes); until("on its way") { posts() == 1 }
        run.clarify("q2", "Delete the old disk?", yesNo); until("both wait") { t.state.value.prompts.size == 2 }
        hold.countDown(); until("answered") { j.isCompleted }; settle()
        assertEquals(listOf(null to "It isn't known whether your answer arrived. Open the chat to check."), active().map { it.tag to it.notification.text() })
        assertEquals(emptyList<String>(), only().labels())
    }

    // ---- sent once, to that question ----

    @Test fun aChoiceGoesBackExactlyAsOffered() {
        val (_, run) = asked()
        sent(tapped("Yes"))
        assertEquals(listOf(Triple(run.id, "q1", "Yes (Recommended)")), home.answers.toList())
        assertEquals(1, posts())
        assertEquals("Your answer was sent.", only().text()); assertEquals(emptyList<String>(), only().labels())
    }

    @Test fun wordsTypedGoBackAndAreNotKept() {
        val (t, run) = asked(choices = emptyList())
        sent(tapped("Reply", " Use the spare one "))
        assertEquals(listOf(Triple(run.id, "q1", "Use the spare one")), home.answers.toList())
        assertEquals("Your answer was sent.", only().text())
        assertEquals(emptyList<Any>(), kept(t))
    }

    @Test fun aDoubleTapSendsOne() {
        val (_, _) = asked(); home.respondDelayMs = 500
        val yes = tapped("Yes"); val no = tapped("No")
        val all = listOf(send(yes), send(yes), send(no))
        until("answered") { all.all { it.isCompleted } }; settle()
        assertEquals(1, posts()); assertEquals(listOf("Yes (Recommended)"), home.answers.map { it.third })
        assertEquals(listOf("Your answer was sent."), texts())
        sent(no); assertEquals("a late one changes nothing", listOf("Your answer was sent."), texts()); assertEquals(1, posts())
    }

    @Test fun wordsTypedAfterAChoiceAreNotSentAndNotLost() {
        val (t, _) = asked(); home.respondDelayMs = 500
        val yes = tapped("Yes"); val reply = tapped("Reply", "Not on a Friday")
        val all = listOf(send(yes), send(reply))
        until("answered") { all.all { it.isCompleted } }; settle()
        assertEquals(1, posts()); assertEquals(listOf("q1" to "Not on a Friday"), kept(t))
    }

    /** Android may end the app right after it. */
    @Test fun wordsOfASecondTapAreSavedBeforeItIsDone() {
        asked(); val reply = tapped("Reply", "Not on a Friday")
        sent(tapped("Yes"))
        val j = send(reply); until("done") { j.isCompleted }
        var saved = emptyList<String>()
        Thread { saved = runBlocking { h.rawStore.drafts() }.values.flatMap { d -> d.answers.map { it.text } } }.apply { start(); join(5_000) }
        assertEquals(listOf("Not on a Friday"), saved)
    }

    private fun savedAnswers(): List<String> { var saved = listOf("not read"); Thread { saved = runBlocking { h.rawStore.drafts() }.values.flatMap { d -> d.answers.map { it.text } } }.apply { start(); join(5_000) }; return saved }

    /** Android may end the app right after it: words that arrived mustn't come back as not confirmed. */
    @Test fun wordsThatWereSentLeaveNoSavedCopyBehind() {
        asked(); val j = send(tapped("Reply", "Use the spare one")); until("done") { j.isCompleted }
        assertEquals(emptyList<String>(), savedAnswers()); assertEquals(1, posts())
    }

    /** The phone's storage can't be read: the tap still ends, and the words are in the app. */
    @Test fun aSecondTapEndsAlsoWhenTheDraftsCantBeRead() {
        val (t, _) = asked(); val reply = tapped("Reply", "Not on a Friday"); h.graph.notices.answeringFromNotice(reply.a.about)
        h.graph.drafts.javaClass.getDeclaredField("ready").apply { isAccessible = true }.set(h.graph.drafts, kotlinx.coroutines.CompletableDeferred<Unit>())
        val j = send(reply); until("done") { j.isCompleted }
        assertEquals(listOf("q1" to "Not on a Friday"), kept(t)); assertEquals(0, posts())
    }

    @Test fun anotherAgentsSameQuestionGetsNothing() {
        val cloud = FakeHermes()
        try {
            harness(second = cloud)
            val (_, mine) = running(); val (_, theirs) = running(cloud, agent = 1)
            for (r in listOf(mine, theirs)) r.clarify("q1", "Go through the bastion?", yesNo)
            until("both asked") { active().size == 2 }
            val yes = tapped("Yes", on = active().single { it.notification.text().startsWith("Cloud") }.notification)
            assertEquals("agent-1", yes.agent)
            sent(AnswerTap("agent-0", yes.session, yes.a, yes.words, typed = false)); assertEquals("not as the other agent's", 0, posts() + posts(cloud))
            var r: Answered? = null
            h.scope.launch { r = answer(h.graph, "agent-1", yes.a, yes.words, typed = false) }; until("answered") { r != null }
            assertEquals(Answered.Sent, r); assertEquals(listOf(Triple(theirs.id, "q1", "Yes (Recommended)")), cloud.answers.toList()); assertEquals(0, posts())
        } finally { cloud.close() }
    }

    @Test fun anAnswerOnItsWayFromTheChatIsTheOnlyOne() {
        val (t, _) = asked(); home.respondDelayMs = 1_000
        val reply = tapped("Reply", "Later")
        h.scope.launch { t.answer(t.state.value.prompts.single(), "No") }
        until("on its way") { posts() == 1 }
        sent(reply)
        assertEquals(1, posts())
        assertTrue(texts().toString(), "Another answer is on its way. This one wasn't sent.$inChat" in texts())
        until("the first arrived") { home.answers.map { it.third } == listOf("No") }
        assertEquals(listOf("q1" to "Later"), kept(t))
    }

    // ---- the phone, again ----

    @Test fun lockedSinceNothingIsSent() {
        val (t, _) = asked(); val yes = tapped("Reply", "Go"); guard().setIsDeviceLocked(true)
        sent(yes)
        assertEquals(0, posts()); assertEquals("Nothing was sent.$open$inBox", only().text()); assertEquals(listOf("q1" to "Go"), kept(t))
    }

    @Test fun theLockScreenStillGoingAwayIsWaitedFor() {
        asked(); val yes = tapped("Yes"); guard().setKeyguardLocked(true)
        val j = send(yes); ShadowLooper.idleMainLooper(); guard().setKeyguardLocked(false)
        until("answered") { j.isCompleted }
        assertEquals(1, home.answers.size)
    }

    @Test fun appLockTurnedOnSinceNothingIsSent() {
        asked(); val yes = tapped("Yes"); inThread { h.graph.store.updateSettings { it.copy(appLock = true) } }
        sent(yes)
        assertEquals(0, posts()); assertEquals("Nothing was sent.$open", only().text())
    }

    @Test fun noticeDetailsHiddenSinceNothingIsSent() { asked(); val yes = tapped("Yes"); Notifier.private = true; sent(yes); assertEquals(0, posts()); assertFalse("sent" in only().title() + only().text() + only().opened()) }

    @Test fun emptyWordsAreNotASkip() { asked(); sent(tapped("Reply", "  ")); assertEquals(0, posts()); assertEquals("Nothing was sent.$open", only().text()) }

    // ---- a question that isn't there any more ----

    @Test fun answeredElsewhereNothingIsSent() {
        val (t, run) = asked(); val reply = tapped("Reply", "Go")
        run.settle("q1"); until("settled") { t.state.value.prompts.isEmpty() }
        sent(reply)
        assertEquals(0, posts()); assertEquals("That question has closed. Nothing was sent.$inChat", only().text()); assertEquals(listOf("q1" to "Go"), kept(t))
    }

    @Test fun theNextQuestionNeverGetsTheAnswerAndStaysUp() {
        val (_, run) = asked(); val yes = tapped("Yes")
        run.settle("q1"); run.clarify("q2", "Delete the old disk?", yesNo)
        until("the next") { texts() == listOf("Homelab: Delete the old disk?") }
        sent(yes)
        assertEquals(0, posts())
        assertEquals(mapOf(null to "Homelab: Delete the old disk?", Notifier.ANSWER to "That question has closed. Nothing was sent."), active().associate { it.tag to it.notification.text() })
        assertEquals(listOf("Yes", "No", "Reply"), active().single { it.tag == null }.notification.labels())
    }

    /** The same number asking something else, a choice that isn't offered, another task, another address. */
    @Test fun onlyExactlyThatQuestion() {
        asked(); val yes = tapped("Yes")
        fun like(asked: Int = yes.a.asked, run: String = yes.a.runId, address: String = yes.a.address, generation: Int = yes.a.generation, words: String = yes.words, typed: Boolean = false): Answered {
            var r: Answered? = null
            h.scope.launch { r = answer(h.graph, "agent-0", Notifier.Answer(address, run, "q1", generation, asked, yes.a.about), words, typed) }
            until("answered") { r != null }; return r!!
        }
        assertEquals(Answered.Closed, like(asked = yes.a.asked + 1))
        assertEquals(Answered.Closed, like(asked = yes.a.asked + 1, words = "Go", typed = true))
        assertEquals(Answered.Closed, like(words = "Maybe"))
        assertEquals(Answered.Closed, like(generation = 9))
        assertEquals(Answered.InChat, like(address = "http://127.0.0.1:1"))
        assertEquals(Answered.InChat, like(run = "run_other"))
        assertEquals(0, posts())
        assertEquals("as it was, it goes", Answered.Sent, like())
    }

    @Test fun closedAsItArrivedIsNotCalledSent() {
        val (t, _) = asked(); home.alreadyResolved.set(true)
        sent(tapped("Reply", "Go"))
        assertEquals(1, posts()); assertEquals("That question had closed. Your answer may not count.$inChat", only().text()); assertEquals(listOf("q1" to "Go"), kept(t))
    }

    // ---- not known ----

    @Test fun anUnsureOneIsSaidAsUnsureNeverTriedAgainAndKept() {
        val (t, _) = asked(); home.approvalStatus.set(502)
        val reply = tapped("Reply", "Go")
        sent(reply); assertEquals(listOf("q1" to "Go"), kept(t))
        sent(reply); assertEquals("never tried twice", 1, posts())
        assertEquals("It isn't known whether your answer arrived. Open the chat to check.$inChat", only().text())
    }

    /** What the notice says of the words stays true when the answer arrives after all. */
    @Test fun oneStillOnItsWayIsUnsureAndItsWordsStay() {
        val (t, _) = asked(); val hold = CountDownLatch(1); home.respondHeld.set(hold)
        val j = send(tapped("Reply", "Go")); until("on its way") { posts() == 1 }
        later(8_000); until("said") { j.isCompleted }
        assertEquals("It isn't known whether your answer arrived. Open the chat to check.$inChat", only().text()); assertEquals(listOf("q1" to "Go"), kept(t))
        hold.countDown(); until("arrived") { home.answers.size == 1 && t.state.value.prompts.isEmpty() }; settle()
        assertEquals(listOf("q1" to "Go"), kept(t)); assertEquals(1, posts())
    }

    // ---- after Android closed the app ----

    private fun closed() { h.graph.runs.trackers.value.forEach { it.cancel() }; h.graph.runScope.cancel(); h.scope.cancel(); harness(restartOf = h, follows = false); until("its task is back") { h.graph.runs.trackers.value.isNotEmpty() }; settle() }

    @Test fun afterTheAppWasClosedItIsStillThatQuestion() {
        val (_, run) = asked(); val yes = tapped("Yes")
        closed(); assertTrue("nothing is followed", h.graph.runs.trackers.value.single().state.value.prompts.isEmpty())
        sent(yes)
        assertEquals(listOf(Triple(run.id, "q1", "Yes (Recommended)")), home.answers.toList())
        assertEquals(listOf("Your answer was sent."), texts())
    }

    @Test fun afterTheAppWasClosedAnOldQuestionGetsNothing() {
        val (_, run) = asked(); val yes = tapped("Yes")
        closed(); run.settle("q1"); run.clarify("q2", "Delete the old disk?", yesNo)
        sent(yes)
        assertEquals(0, posts()); assertTrue(texts().toString(), "That question has closed. Nothing was sent." in texts())
    }

    @Test fun afterTheAppWasClosedAndOfflineNothingIsSent() {
        asked(); val yes = tapped("Yes")
        closed(); home.reachable = false
        sent(yes)
        assertEquals(0, posts()); assertEquals("The agent couldn't be reached. Nothing was sent.$open", only().text())
    }

    /** Its status is being read, slowly: [meanwhile] comes in between. */
    private fun whileItsTaskIsRead(meanwhile: () -> Unit, then: String) {
        val (_, run) = asked(); val yes = tapped("Yes"); closed()
        val hold = CountDownLatch(1); run.statusHeld.set(hold)
        val j = send(yes); until("being read") { run.statusHeld.get() == null }
        meanwhile(); hold.countDown()
        until("answered") { j.isCompleted }; settle(1_500)
        assertEquals("not later either", 0, posts()); assertEquals(then, only().text())
    }

    @Test fun whatTakesTooLongBeforeTheSendIsNeverSent() = whileItsTaskIsRead({ later(6_400) }, "Nothing was sent.$open")
    @Test fun lockedWhileItsTaskWasReadNothingIsSent() = whileItsTaskIsRead({ guard().setIsDeviceLocked(true) }, "Nothing was sent.$open")
    @Test fun appLockTurnedOnWhileItsTaskWasReadNothingIsSent() = whileItsTaskIsRead({ inThread { h.graph.store.updateSettings { it.copy(appLock = true) } } }, "Nothing was sent.$open")

    @Test fun ofARemovedAgentNothingIsSentOrSaid() {
        asked(); val yes = tapped("Yes")
        inThread { h.graph.store.removeAgent("agent-0") }; until("removed") { h.graph.agents.value.isEmpty() }
        sent(yes)
        assertEquals(0, posts()); assertTrue(texts().toString(), texts().none { "sent" in it })
    }

    // ---- approvals: never ----

    /** Every notice an approval can have, as the app posts them: Deny (or Open with the lock on) at the most, never words, never an Allow. */
    @Test @Config(sdk = [30, 35]) fun noApprovalNoticeEverTakesAnAnswerOrAllows() {
        harness(); val (t, run) = running()
        val choices = listOf(listOf("once", "deny", "session", "always"), listOf("once", "deny"), listOf("once"), listOf("Yes", "No"), emptyList())
        val reading = buildJsonObject { put("summary", "Lists files"); put("risk", "low") }
        var n = 0
        for (private in listOf(false, true)) for (locked in listOf(false, true)) for (c in choices) for (timeout in listOf(null, 300)) for (why in listOf(null, reading)) {
            Notifier.private = private; guard().setKeyguardLocked(locked)
            val id = "p${n++}"; val case = "$id private=$private locked=$locked choices=$c timeout=$timeout"
            run.approval(id, "ls $id", "List", choices = c, timeoutS = timeout, explanation = why)
            until("asked: $case") { active().isNotEmpty() }
            checkApproval(case, only())
            run.settle(id); until("gone: $case") { active().isEmpty() && t.state.value.prompts.isEmpty() }
        }
        assertEquals(80, n)
    }

    @Test fun aBrowserScriptsNoticeOffersDenyAndReviewOnly() {
        harness(); val (_, run) = running(); run.approval("b1", "browser_exec <<'PY'\nprint(page_text())\nPY"); until("asked") { active().isNotEmpty() }
        checkApproval("a browser script", only()); assertEquals(listOf("Deny", "Review"), only().labels())
    }

    private fun checkApproval(case: String, n: Notification) {
        assertTrue("$case: ${n.labels()}", n.labels().all { it == "Deny" || it == "Review" })
        for (a in n.actions.orEmpty()) {
            assertTrue("$case: takes words", a.remoteInputs.isNullOrEmpty())
            assertNotEquals(case, AnswerReceiver::class.java.name, Shadows.shadowOf(a.actionIntent).savedIntent.component?.className)
        }
    }

    @Test fun anApprovalIsNeverAnswerableNorOneBesideAQuestion() {
        val p = Prompt(Prompt.Kind.Approval, "p1", 1, command = "ls", question = "Go?", choices = listOf("Yes", "No"))
        assertNull(answerable(p, "http://a", "r", "about", "chat"))
        harness(); val (t, _) = running(); settle()
        val q = Prompt(Prompt.Kind.Clarify, "q1", 1, question = "Which?", choices = listOf("a", "b"))
        states(listOf(t.state.value.copy(prompts = listOf(p, q)))); checkApproval("before a question", only())
        // Handed both by mistake, the notice keeps to Deny.
        Notifier.notice(h.context, Notifier.CH_ATTENTION, "x", "ls", "agent-0", "s9", deny = Notifier.Deny("http://a", "r", "p1", 1), answer = answerable(q, "http://a", "r", "about", "x"))
        checkApproval("both", active().single { it.notification.title() == "x" }.notification)
    }

    /** Were an approval's id ever put into an answer, it would reach no approval. */
    @Test fun anAnswerNamingAnApprovalReachesNothing() {
        harness(); val (t, run) = running()
        run.approval("p1", "ls", "List"); until("asked") { t.state.value.prompts.isNotEmpty() }
        val p = t.state.value.prompts.single()
        val a = Notifier.Answer(home.baseUrl, run.id, "p1", p.generation!!, listOf(p.question, p.choices, p.multiSelect).hashCode(), "about")
        for (typed in listOf(true, false)) { var r: Answered? = null; h.scope.launch { r = answer(h.graph, "agent-0", a, "once", typed) }; until("answered") { r != null }; assertEquals(Answered.Closed, r) }
        assertEquals(0, posts()); assertTrue(home.answers.isEmpty())
    }
}

/** Android lists a notice only some moments after it was posted: while [asOf] is set, its list is still that one. */
@org.robolectric.annotation.Implements(NotificationManager::class)
class LateList : org.robolectric.shadows.ShadowNotificationManager() {
    @org.robolectric.annotation.Implementation override fun getActiveNotifications(): Array<android.service.notification.StatusBarNotification> = asOf ?: super.getActiveNotifications()
    companion object { @Volatile var asOf: Array<android.service.notification.StatusBarNotification>? = null }
}
