package app.talaria.ui

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.talaria.api.SessionDto
import app.talaria.attach.Attached
import app.talaria.chat.ChatModel
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.RunTracker
import app.talaria.run.Timing
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.IOException
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean

/**
 * docs/SENDING.md in random order: taps, kills, lost answers, a proxy's errors, a full phone, a day that passes.
 * Whatever the order: never sent twice, never "Not sent" for what the agent has, every text in exactly one place.
 * Words added to a running task have no key: posted once at most, and if that isn't certain they are told as such, nothing else.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class SendMachineTest {
    private val timing = Timing(answerGapsMs = listOf(20), endedGapsMs = listOf(20), reconnectBackoffMs = listOf(20, 40), sendBackoffMs = listOf(60, 60), restartWaitMs = 300, unreachableAfterMs = 100_000)

    private class Full(val inner: DataStore<Preferences>, val full: AtomicBoolean) : DataStore<Preferences> {
        override val data = inner.data
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = if (full.get()) throw IOException("No space left on device") else inner.updateData(transform)
    }

    private inner class Machine(val seed: Int) {
        val r = Random(seed.toLong())
        /** Its own key: a closed machine's port can be given to the next one, and a late request of the last order must not count in this one. */
        val secret = "key-of-order-$seed-${System.nanoTime()}"
        val fake = FakeHermes(apiKey = secret)
        val full = AtomicBoolean()
        val chat = fake.newSession("x")
        val key = chatKey("agent-0", chat.id)
        var boot = 1
        var running = 1_000L
        val began = System.nanoTime()
        fun boot() = "$boot" to running + (System.nanoTime() - began) / 1_000_000
        var h = UiHarness("Homelab" to fake, timing = timing, boot = ::boot, wrap = { Full(it, full) })
        var screens = mutableListOf<ChatModel>()
        val log = mutableListOf<String>()
        var n = 0
        /** By marker: how often the owner sent it knowing that it had not arrived, or not at all yet; and how often knowing it may have. */
        val allowed = HashMap<String, Int>()
        val dropped = HashSet<String>()
        val other = FakeHermes(apiKey = secret)
        fun ui(f: () -> Unit) { f(); ShadowLooper.idleMainLooper() }
        fun spin(ms: Long) { val end = System.currentTimeMillis() + ms; do { ShadowLooper.idleMainLooper(10, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(5) } while (System.currentTimeMillis() < end) }
        fun screen() = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(chat.id)).also { screens += it }
        val m: ChatModel get() = screens.random(kotlin.random.Random(r.nextInt()))
        fun trackers() = h.graph.runs.trackers.value
        fun failed() = trackers().filter { it.state.value.sendFailed }
        fun did(s: String) { log += s }

        fun start() { until { h.graph.agents.value.isNotEmpty() && saved() }; screens.clear(); screen() }
        // A wait that runs out says so, with the steps so far: carrying on from a state nobody expected only fails somewhere else.
        fun until(ms: Long = 8_000, c: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!c()) { if (System.currentTimeMillis() > end) throw AssertionError("a wait ran out after: $log"); spin(10) } }
        /** Typing is saved 0.3 s later: here at once, or not at all (a full phone). Only what was saved must outlive a kill. */
        fun saved(): Boolean { var ok: Boolean? = null; h.scope.launch { ok = try { h.graph.drafts.flush() } catch (_: IOException) { false } }; until { ok != null }; return ok == true } // never blocks the main thread: what holds the lock may need it
        val unsaved = HashSet<String>()
        val secrets = mutableListOf<String>()
        val secretOf = HashMap<String, String>()
        val unsavedFiles = HashSet<String>()
        fun marks(t: String) = Regex("<m\\d+>").findAll(t).map { it.value }.toSet()

        fun tapSend(x: ChatModel) { x.mode = if (r.nextBoolean()) app.talaria.chat.ComposeMode.Queue else app.talaria.chat.ComposeMode.Steer; x.send() }
        /** Beside the main thread, which a write of the app's may be waiting for. */
        fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
        fun step() = when (r.nextInt(36)) {
            0, 1, 2 -> { val t = "<m${n++}>"; did("type $t"); ui { m.draft = listOf(m.draft, t).filter { it.isNotBlank() }.joinToString(" ") }; if (!saved()) unsaved += marks(m.draft); Unit }
            3, 4, 5, 6, 7 -> { did("send '${m.draft}'"); ui { tapSend(m) } }
            8 -> { did("send on two screens"); if (screens.size < 2) screen(); ui { screens.toList().forEach { tapSend(it) } } }
            9 -> { did("stop"); trackers().lastOrNull { it.state.value.outcome == null && !it.state.value.sendFailed }?.let { t -> h.scope.launch { t.stop() } } ?: Unit }
            10, 11 -> failed().lastOrNull()?.let { t -> did("put back ${t.state.value.userText} posted=${t.posted}"); if (t.posted) t.state.value.files.forEach { f -> secretOf[f.id]?.let { allowed[it] = (allowed[it] ?: 1) + 1 } }; if (t.posted) marks(t.state.value.userText + t.state.value.queued.orEmpty()).forEach { allowed[it] = (allowed[it] ?: 1) + 1 }; ui { m.takeBack(t) } } ?: Unit
            12 -> failed().lastOrNull()?.let { t -> did("retry"); ui { m.retrySend(t) } } ?: Unit
            13 -> { did("lose the next answer"); fake.dropRunPostAfterAdmit.set(1) }
            14 -> { val x = listOf(400, 403, 404, 408, 409, 413, 429, 499, 500, 502, 503, 504)[r.nextInt(12)]; did("$x from in between"); fake.answerAfterAdmit.set(x) }
            15 -> { did("offline"); fake.reachable = false; fake.dropAllConnections() }
            16, 17 -> { did("online"); fake.reachable = true }
            18 -> { did("finish"); fake.runs.values.filter { !it.terminal }.forEach { it.finish(output = "ok") } }
            19, 20 -> { val f = r.nextInt(3) == 0; did(if (f) "storage full" else "storage ok"); full.set(f) }
            21 -> { did("asleep for a day"); running += 25L * 3600_000; fake.forgetKeys() }
            22 -> { did("another address, and back"); apart { h.rawStore.updateAgent("agent-0") { it.copy(baseUrl = other.baseUrl) } }; spin(80); apart { h.rawStore.updateAgent("agent-0") { it.copy(baseUrl = fake.baseUrl) } } }
            23 -> { did("refused: busy"); fake.runPost429.set(1) }
            24 -> { did("lose the answer to the next addition"); fake.dropSteerAfterAccept.set(1) }
            25 -> { val x = listOf(400, 404, 408, 409, 500, 502)[r.nextInt(6)]; did("$x from in between for the next addition"); fake.steerAfterAccept.set(x) }
            26 -> { did("additions ${if (r.nextBoolean()) "slow" else "fast"}"); fake.steerDelayMs = if (fake.steerDelayMs > 0) 0 else 60 }
            30, 31 -> if (m.files.size < 3) { val sec = "SECRET${n++}x"; secrets += sec; did("attach $sec"); val before = m.files.size; runCatching { h.graph.attached.put("n.txt", Attached.Kind.Text, sec.toByteArray()) }.getOrNull()?.let { a -> secretOf[a.id] = sec; ui { h.graph.drafts.update(key) { d -> d.copy(files = d.files + a) } }; if (m.files.size == before) h.graph.attached.drop(listOf(a)); if (!saved()) unsavedFiles += a.id }; Unit } else Unit
            32 -> m.files.lastOrNull()?.let { a -> did("remove"); ui { m.detach(a) } } ?: Unit
            33 -> { did("a replayed run isn't there"); fake.replayedRunIsGone = !fake.replayedRunIsGone }
            27 -> { did("the task takes no more"); fake.runs.values.filter { !it.terminal }.forEach { it.steerOpen = r.nextBoolean() } }
            else -> kill(day = r.nextInt(3) == 0)
        }

        fun kill(day: Boolean) {
            did(if (day) "killed, and a day passes" else "killed")
            if (full.get()) unsaved += marks(m.draft) + trackers().flatMap { marks(it.state.value.userText + it.state.value.queued.orEmpty()) } else saved()
            trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); spin(60); full.set(false)
            if (day) { running += 25L * 3600_000; if (r.nextBoolean()) boot++; aDayPasses(); fake.forgetKeys() } else if (r.nextInt(5) == 0) boot++
            h = UiHarness("Homelab" to fake, restartOf = h, timing = timing, boot = ::boot, wrap = { Full(it, full) }); start()
        }
        private fun aDayPasses() = apart { h.rawStore.activeRuns().forEach { h.rawStore.putRun(it.copy(startedAtMs = it.startedAtMs - 25L * 3600_000)) } }

        fun quiet() { did("quiet"); full.set(false); fake.reachable = true; fake.dropRunPostAfterAdmit.set(0); fake.answerAfterAdmit.set(null); fake.runPost429.set(0); fake.dropSteerAfterAccept.set(0); fake.steerAfterAccept.set(null); fake.steerDelayMs = 0; fake.replayedRunIsGone = false; spin(150); repeat(60) { if (trackers().all { it.state.value.sendFailed || it.state.value.synced }) return@repeat; fake.runs.values.filter { !it.terminal }.forEach { it.finish(output = "ok") }; spin(60) }; spin(150); saved() }

        fun check(): String? {
            // never sent twice
            for (i in 0 until n) { val mark = "<m$i>"; val times = fake.runs.values.count { mark in it.input }; if (times > (allowed[mark] ?: 1)) return "$mark was done $times times" }
            // an addition is posted once at most, and one the task has is never in the box again by itself
            val added = h.graph.drafts.maybeAdded(key)
            for (w in fake.steers.toSet()) if (fake.steers.count { it == w } > 1 && marks(w).none { (allowed[it] ?: 1) > 1 }) return "'$w' was added twice"
            for (w in fake.steers) if (marks(w).any { it in h.graph.drafts[key].text }) return "'$w' was added, and is in the box as if it weren't"
            for (w in fake.steers) if (fake.runs.values.any { x -> marks(w).any { it in x.input && (allowed[it] ?: 1) < 2 } }) return "'$w' was added, and sent as a message too"
            for (a in added) if (marks(a.words).any { it in h.graph.drafts[key].text }) return "'${a.words}' may have been added, and is in the box"
            // what the agent has is never certain to be unsent
            for (t in failed()) if (!t.posted && fake.hasKey(t.idempotencyKey)) return "'${t.state.value.userText}' is shown as not sent, and the agent has it"
            // every text is somewhere
            val box = h.graph.drafts[key].text; val alive = trackers().joinToString { it.state.value.userText + it.state.value.queued.orEmpty() }; val done = added.joinToString { it.words } + fake.runs.values.joinToString { it.input } + fake.steers.joinToString() + other.runs.values.joinToString { it.input }
            for (i in 0 until n) { val mark = "<m$i>"; if (mark !in unsaved && mark in log.joinToString() && mark !in box && mark !in alive && mark !in done && mark !in h.graph.drafts[key].text) return "$mark is gone" }
            // the box and the messages never both have it, here or in storage
            for (i in 0 until n) { val mark = "<m$i>"; val here = (if (mark in box) 1 else 0) + failed().count { mark in it.state.value.userText + it.state.value.queued.orEmpty() }; if (here > 1) return "$mark is in $here places" }
            val inStorage = apart { h.rawStore.drafts().values.map { it.text } + h.rawStore.activeRuns().filter { it.failed }.map { it.userText + it.queued.orEmpty() } }
            for (i in 0 until n) { val mark = "<m$i>"; if (inStorage.count { mark in it } > 1) return "$mark is twice in storage" }
            // every attachment belongs to the box or to one message, here and in storage, and its bytes are there
            val mine = h.graph.drafts[key].files.map { it.id }; val theirs = failed().flatMap { it.state.value.files }.map { it.id }; val owned = mine + theirs
            if (owned.size != owned.toSet().size) return "owned twice: box $mine, messages $theirs"
            val stored = apart { h.rawStore.drafts().values.flatMap { it.files } + h.rawStore.activeRuns().flatMap { it.files } }.map { it.id }
            if (stored.size != stored.toSet().size) return "owned twice in storage"
            if (!stored.containsAll(owned - unsavedFiles)) return "not in storage: ${owned - stored.toSet()}"
            val disk = File(h.folder, "attached").list().orEmpty().toSet(); if (!disk.containsAll(owned)) return "bytes gone: ${owned - disk}"
            // none is sent twice or without its message, and nothing of it is readable on the phone
            for (sec in secrets) if (fake.runs.values.count { sec in it.input } > (allowed[sec] ?: 1)) return "$sec was sent twice"
            h.folder.walk().filter { it.isFile }.forEach { f -> val t = f.readBytes().toString(Charsets.ISO_8859_1); secrets.firstOrNull { it in t }?.let { return "$it is in ${f.name}" } }
            // another machine never hears of a task, or of a message that may have arrived
            other.requests.firstOrNull { "/run_" in it.path && it.header("authorization") == "Bearer $secret" }?.let { return "another machine got ${it.method} ${it.path}" }
            other.runs.values.firstOrNull { x -> marks(x.input).any { mk -> fake.runs.values.any { mk in it.input } && (allowed[mk] ?: 1) < 2 } }?.let { return "'${it.input}' was done on two machines" }
            return null
        }

        fun play(steps: Int): String? {
            start()
            repeat(steps) { step(); spin(r.nextInt(60).toLong()) }
            quiet()
            val wrong = check()
            trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); fake.close(); other.close()
            return wrong?.let { "seed $seed: $it\n  " + log.joinToString("\n  ") + "\n  == runs " + fake.runs.values.sortedBy { x -> x.id }.map { x -> "${x.input} ${x.status}" } + " steers " + fake.steers + " posts " + fake.requests.filter { x -> x.method == "POST" }.map { x -> x.path.takeLast(20) + " " + (x.header("idempotency-key")?.take(4) ?: "") } }
        }
    }

    @Test fun inAnyOrder() {
        val from = System.getenv("MACHINE_FROM")?.toInt() ?: 1; val seeds = System.getenv("MACHINE_SEEDS")?.toInt() ?: SEEDS
        val wrong = (from until from + seeds).mapNotNull { Machine(it).play(24) }
        assertTrue("${wrong.size} of $seeds:\n" + wrong.take(6).joinToString("\n"), wrong.isEmpty())
    }
    private companion object { const val SEEDS = 40 }
}
