package app.talaria.ui

import android.os.Looper
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import app.talaria.run.AnswerCheck
import app.talaria.run.Timing
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.Random

/**
 * Random orders of everything that can happen around a reply, looked at after every single step of the main thread:
 * once something can be read for a question, something can always be read for it, and its reply is there at the end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class ReplyStaysPropertyTest {
    private val timing = Timing(answerGapsMs = listOf(40, 80, 160), endedGapsMs = listOf(40), reconnectBackoffMs = listOf(20, 40, 80))

    @Test fun whatWasReadIsNeverTakenAway() {
        val bad = (0 until 40).mapNotNull { seed -> FakeHermes().use { it.atOnce = true; Scene(it, Random(seed.toLong())).play()?.let { why -> "seed $seed: $why" } } }
        assertEquals(bad.joinToString("\n"), 0, bad.size)
    }

    /** A notice opened the chat again, and the screen under it is the first to read that the agent has the reply now: the one on top still shows it. */
    @Test fun whatTheScreenUnderneathReadsTakesNothingFromTheOneOnTop() = FakeHermes().use { local -> Scene(local, Random(1)).run {
        until("first load") { !screen.model.refreshing && !screen.model.loadingFirst }
        val reply = "Reply number 1 is this one."; val key = app.talaria.data.chatKey("agent-0", s.id); asked += "question 1"; replies["question 1"] = AnswerCheck.plain(reply)
        local.finalRowDelayMs = -1; screen.model.resend("question 1"); until("the task") { local.runs.isNotEmpty() && h.graph.runs.trackers.value.any { it.state.value.runId != null } }
        local.latestRun().let { it.delta(reply); it.finish(output = reply) }; until("kept") { h.graph.keptReplies.of(key).isNotEmpty() && h.graph.runs.trackers.value.isEmpty() && !screen.model.refreshing }
        val under = screen; val held = java.util.concurrent.CountDownLatch(1); local.messagesHeld.set(held); screen = Screen(); until("its rows are on their way") { local.messagesHeld.get() == null }
        with(local) { s.addMessage(msg("assistant", reply)) }; under.model.refreshLatest(); until("read underneath") { !under.model.refreshing && under.model.history.any { it.role == "assistant" } }; spin(100)
        assertEquals(null, failure)
        held.countDown(); until("read on top") { !screen.model.refreshing && screen.model.history.any { it.role == "assistant" } }; spin(100)
        assertEquals(null, failure); assertEquals("there once", 1, seen.getValue("question 1").let { AnswerCheck.plain(it).split(AnswerCheck.plain(reply)).size - 1 }); assertEquals("nothing is kept any more", 0, h.graph.keptReplies.of(key).size)
        under.job.cancel(); screen.job.cancel(); h.scope.cancel()
    } }

    /** The same, but the screen underneath hasn't taken in the task's end yet: the rows it reads first have the reply. */
    @Test fun norDoesTheTasksEndTakenInUnderneath() = FakeHermes().use { local -> Scene(local, Random(1)).run {
        until("first load") { !screen.model.refreshing && !screen.model.loadingFirst }
        val reply = "Reply number 1 is this one."; val key = app.talaria.data.chatKey("agent-0", s.id); asked += "question 1"; replies["question 1"] = AnswerCheck.plain(reply)
        local.finalRowDelayMs = -1; screen.model.resend("question 1"); until("the task") { local.runs.isNotEmpty() && h.graph.runs.trackers.value.any { it.state.value.runId != null } }
        val under = screen; val held = java.util.concurrent.CountDownLatch(1); local.messagesHeld.set(held); under.model.refreshLatest(); until("its rows are on their way") { local.messagesHeld.get() == null }
        screen = Screen(); until("read on top") { !screen.model.refreshing && !screen.model.loadingFirst }
        local.latestRun().let { it.delta(reply); it.finish(output = reply) }
        until("kept on top") { h.graph.keptReplies.of(key).isNotEmpty() && screen.model.liveRuns(h.graph.runs.trackers.value).isEmpty() && !screen.model.refreshing }; spin(100); assertEquals(null, failure)
        with(local) { s.addMessage(msg("assistant", reply)) }; held.countDown(); until("read underneath") { !under.model.refreshing && under.model.history.any { it.role == "assistant" } && under.model.liveRuns(h.graph.runs.trackers.value).isEmpty() }; spin(200)
        assertEquals(null, failure)
        screen.model.refreshLatest(); until("nothing is kept any more") { h.graph.keptReplies.of(key).isEmpty() }; spin(50); assertEquals(null, failure)
        under.job.cancel(); screen.job.cancel(); h.scope.cancel()
    } }

    /** What waited only for the screen underneath goes as that closes: not at the next read, when Hermes may have shortened the chat and nothing says any more that the agent has it. */
    @Test fun whatWaitedForAScreenGoesAsItCloses() = FakeHermes().use { local -> Scene(local, Random(1)).run {
        until("first load") { !screen.model.refreshing && !screen.model.loadingFirst }
        val reply = "Reply number 1 is this one."; val key = app.talaria.data.chatKey("agent-0", s.id); asked += "question 1"
        local.finalRowDelayMs = -1; screen.model.resend("question 1"); until("the task") { local.runs.isNotEmpty() && h.graph.runs.trackers.value.any { it.state.value.runId != null } }
        local.latestRun().let { it.delta(reply); it.finish(output = reply) }; until("kept") { h.graph.keptReplies.of(key).isNotEmpty() && h.graph.runs.trackers.value.isEmpty() && !screen.model.refreshing }
        val under = screen; with(local) { s.addMessage(msg("assistant", reply)) }; screen = Screen(); until("read on top") { !screen.model.refreshing && screen.model.history.any { it.role == "assistant" } }; spin(100)
        assertEquals("it waits", 1, h.graph.keptReplies.of(key).size)
        under.model.close(); under.job.cancel(); until("gone") { h.graph.keptReplies.of(key).isEmpty() }; spin(50); assertEquals(null, failure)
        with(local) { s.addMessage(msg("user", "question 2")); s.addMessage(msg("assistant", "Two.")) }; local.compact(s, 2); screen.model.close(); screen.job.cancel(); asked.clear(); seen.clear() /* question 1 is summarised now: it may go */; screen = Screen(); until("opened anew") { !screen.model.refreshing && screen.model.history.singleOrNull { it.role == "user" }?.text == "question 2" }
        spin(50); assertEquals(null, failure); assertEquals("nothing of before stands there by itself", listOf("question 2"), screen.model.shownTurns(emptyList()).map { it.userText })
        screen.job.cancel(); h.scope.cancel()
    } }

    private inner class Scene(val local: FakeHermes, val r: Random) {
        val s = local.newSession("Web server")
        val h = UiHarness("AtomGPU Agent" to local, timing = timing)
        val notes = mutableListOf<String>()
        inner class Screen { val job: Job = SupervisorJob(); val model = ChatModel(h.graph, CoroutineScope(job + Dispatchers.Main.immediate), Toaster(), "agent-0", SessionDto(s.id)) }
        var screen = Screen()
        val seen = HashMap<String, String>() // question to what could be read last
        var failure: String? = null

        /** What can be read for each question right now, as the screen would draw it. */
        fun look() {
            val live = screen.model.liveRuns(h.graph.runs.trackers.value)
            val turns = screen.model.shownTurns(live)
            val now = HashMap<String, String>()
            var q: String? = null
            for (t in turns) {
                if (t.userText in asked) q = t.userText // a steer or a notice in between belongs to the task before it
                q?.let { now[it] = now[it].orEmpty() + t.readable }
            }
            live.forEach { (_, u) -> now[u.userText] = now[u.userText].orEmpty() + u.readable }
            for ((k, v) in seen) if (v.isNotEmpty() && now[k].isNullOrEmpty() && failure == null) failure = "'$k' lost '$v' after $notes"
            // not just something: the whole reply, once it could be read (unless the agent rewrote it)
            for ((k, v) in replies) {
                val there = v in AnswerCheck.plain(now[k].orEmpty())
                if (k in whole && !there && failure == null) failure = "'$k' lost its reply: '${now[k]}' after $notes"
                if (there) whole += k
            }
            now.forEach { (k, v) -> if (v.isNotEmpty()) seen[k] = v }
        }
        val replies = HashMap<String, String>()
        val whole = HashSet<String>()
        val asked = mutableListOf<String>()
        fun spin(ms: Long) {
            val main = Shadows.shadowOf(Looper.getMainLooper()); val end = System.currentTimeMillis() + ms
            do { while (!main.isIdle) { main.runOneTask(); look() }; look(); Thread.sleep(2) } while (System.currentTimeMillis() < end && failure == null)
        }
        fun until(what: String, cond: () -> Boolean) { val end = System.currentTimeMillis() + 10_000; while (!cond() && failure == null) { if (System.currentTimeMillis() > end) { failure = "never: $what after $notes"; return }; spin(5) } }
        fun did(what: String, act: () -> Unit) { notes += what; act(); spin(r.nextInt(30).toLong()) }
        fun reopen(overlap: Boolean) {
            val old = screen
            if (overlap) { screen = Screen(); spin(r.nextInt(20).toLong()); old.model.close(); old.job.cancel() }
            else { old.model.close(); old.job.cancel(); Thread.sleep(r.nextInt(40).toLong()); seen.clear(); whole.clear(); screen = Screen() }
        }

        fun play(): String? {
            until("first load") { !screen.model.refreshing && !screen.model.loadingFirst }
            for (n in 1..3) { if (failure != null) break; task(n) }
            screen.job.cancel(); h.scope.cancel(); h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }
            return failure
        }

        fun task(n: Int) {
            val q = "question $n"; val reply = "Reply number $n is this one."
            local.finalRowDelayMs = listOf(0L, 0L, 30L, 150L, 400L, -1L)[r.nextInt(6)]
            local.messagesDelayMs = listOf(0L, 0L, 20L, 60L)[r.nextInt(4)]
            val runs = local.runs.size
            asked += q; did("ask (row after ${local.finalRowDelayMs})") { screen.model.resend(q) }
            until("run $n") { local.runs.size > runs && screen.model.liveRuns(h.graph.runs.trackers.value).any { it.second.userText == q && it.second.runId != null } }
            if (failure != null) return
            val run = local.latestRun(); var call = 0
            repeat(r.nextInt(5)) {
                when (r.nextInt(7)) {
                    0 -> did("delta") { run.delta("Working on it. ") }
                    1 -> did("step") { run.toolStart("c$n${++call}", "terminal", "ls"); spin(10); run.toolDone("c$n$call", "terminal") }
                    2 -> did("drop") { local.dropAllConnections() }
                    3 -> did("notification") { reopen(true) }
                    4 -> did("leave and return") { reopen(false) }
                    5 -> did("refresh") { screen.model.refreshLatest() }
                    6 -> did("steer") { screen.model.resend("also this") } // its row comes with the reply after it, as in Hermes
                }
            }
            if (failure != null) return
            val end = r.nextInt(8)
            if (end >= 3) replies[q] = AnswerCheck.plain(reply)
            if (end >= 2) did("reply") { run.delta(reply) }
            if (r.nextInt(3) == 0) did("drop at the end") { local.dropAllConnections() }
            if (r.nextInt(3) == 0) did("notification before the end") { reopen(true) }
            when (end) {
                0 -> did("failed") { run.finish("failed", output = "", usage = null, error = "boom", transcript = emptyList()) }
                1 -> did("stopped") { run.finish("cancelled", output = "", usage = null, transcript = emptyList()) }
                2 -> did("rewritten") { run.finish(output = "Other words for $n.") }
                3 -> did("with steps in the history") { run.finish(output = reply, transcript = listOf(local.toolCallMsg("x$n", "terminal", "{}", content = "Working on it."), local.toolResultMsg("x$n", "terminal", "ok"), local.msg("assistant", reply))) }
                else -> did("done") { run.finish(output = reply) }
            }
            Thread.sleep(r.nextInt(120).toLong()) // a busy phone
            if (r.nextInt(3) == 0) did("notification at the end") { reopen(true) }
            if (r.nextInt(4) == 0) did("refresh at the end") { screen.model.refreshLatest() }
            until("the end of $n") { h.graph.runs.trackers.value.all { it.state.value.synced } && !screen.model.refreshing }
            spin(60)
            // Hermes finishes writing one task before it takes the next: a late row is there by then.
            val rows = s.messages.size; if (local.finalRowDelayMs == 400L && end >= 2) until("late row") { s.messages.size > rows || s.messages.last()["role"].str() == "assistant" }
            val want = if (end >= 2) AnswerCheck.plain(if (end == 2) "Other words for $n." else reply) else null
            if (want != null && failure == null) {
                val shown = AnswerCheck.plain(seen[q].orEmpty())
                if (end != 2 && want !in shown) failure = "the reply to '$q' isn't there: '${seen[q]}' after $notes"
                else if (end == 2 && shown.isEmpty()) failure = "nothing for '$q'"
                else if (shown.windowed(want.length).count { it == want } > 1) failure = "the reply to '$q' is there twice: '${seen[q]}' after $notes"
            }
        }
    }
}
