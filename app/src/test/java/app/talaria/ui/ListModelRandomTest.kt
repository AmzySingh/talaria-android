package app.talaria.ui

import app.talaria.api.HermesClient
import app.talaria.chat.ChatSource
import app.talaria.data.SavedOthers
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.list.ChatListModel
import app.talaria.ui.list.ChatRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * The real [ChatListModel] against made-up agents that hang, are away, or can't give their older pages, with pins and copies, retries
 * and new starts of the app. What [ListEdgeTest] proves of the lists put together has to hold for Talaria's own ones too, read as
 * the app reads them. The requests are answered in memory.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class ListModelRandomTest {
    private class Chat(val id: String, val source: String, var at: Double, val pinned: Boolean, val from: String? = null, val began: Double = at) {
        var root: String? = null
    }
    private class Agent(val id: String) {
        val chats = ArrayList<Chat>()
        @Volatile var down = false; @Volatile var hangs = false; @Volatile var olderFail = false; @Volatile var othersFail = false
        val fine get() = !down && !hangs && !olderFail && !othersFail
        fun well() { down = false; hangs = false; olderFail = false; othersFail = false }
        /** As Hermes answers: by date, at most 200, then the pinned ones the page missed. */
        fun list(from: Int, limit: Int, source: String?): String = synchronized(this) {
            val all = chats.filter { source == null || it.source == source }.sortedWith(compareByDescending<Chat> { it.at }.thenByDescending { it.id })
            val window = all.drop(from).take(limit.coerceAtMost(200)); val page = window + all.filter { it.pinned && it !in window }
            buildJsonObject {
                put("object", "list"); put("has_more", page.count { !it.pinned } >= limit)
                put("data", JsonArray(page.map { c -> buildJsonObject {
                    put("id", c.id); put("title", c.id); put("source", c.source); put("last_active", c.at); put("started_at", c.began); put("pinned", c.pinned)
                    c.from?.let { put("parent_session_id", it) }; c.root?.let { put("_lineage_root_id", it) }
                } }))
            }.toString()
        }
    }

    private val servers = List(3) { FakeHermes() }
    private val asked = AtomicInteger(0)
    @Volatile private var agents = emptyList<Agent>()
    private fun answer(r: Request): Response {
        val a = agents[servers.indexOfFirst { it.baseUrl.endsWith(":${r.url.port}") }]
        val list = r.url.encodedPath == "/api/sessions"
        asked.incrementAndGet()
        try {
            val source = r.url.queryParameter("source"); val from = r.url.queryParameter("offset")?.toInt() ?: 0
            if (list && a.hangs) { asked.decrementAndGet(); while (a.hangs) Thread.sleep(1); asked.incrementAndGet() } // not one that is waited for
            if (a.down) throw IOException("away")
            val refused = list && (from > 0 && a.olderFail || source != "api_server" && a.othersFail)
            val body = if (refused) """{"error":{"message":"boom"}}""" else if (list) a.list(from, r.url.queryParameter("limit")!!.toInt(), source) else """{"status":"ok","platforms":{"telegram":{},"discord":{}}}"""
            return Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(if (refused) 500 else 200).message("x").body(body.toResponseBody("application/json".toMediaType())).build()
        } finally { asked.decrementAndGet() }
    }

    private inner class World(val h: UiHarness, seed: Int) {
        val r = Random(seed); val told = ArrayList<String>()
        val mine = List(3) { Agent("agent-$it") }
        val rows = r.nextInt(3, 9)
        var clock = 1_000_000.0; var ids = 0
        /** Used, new or gone since: where such a one stands isn't known until it is read again. */
        val changed = HashSet<String>()
        var trouble = false
        lateinit var scope: CoroutineScope; lateinit var m: ChatListModel
        var top = true; var on: List<String> = emptyList()

        init {
            for (g in mine) for (s in listOf("api_server", "telegram", "local", "cron")) {
                val n = if (r.nextInt(5) == 0) 0 else r.nextInt(0, if (s == "cron") 260 else 110)
                val span = listOf(200, 3_000, 40_000).random(r); val pins = r.nextInt(3) == 0
                repeat(n) { g.chats += Chat("${s.take(3)}-$it", s, 100_000.0 - r.nextInt(span), pinned = pins && r.nextInt(12) == 0) }
                if (s == "telegram" || s == "local") g.chats.filter { it.source == s && r.nextInt(15) == 0 }.forEach { o ->
                    g.chats += Chat("copy-${o.id}", "api_server", if (r.nextBoolean()) o.at else o.at + r.nextInt(2_000), pinned = false, from = o.id, began = o.at).also { if (r.nextInt(3) == 0) it.root = "root-${o.id}" }
                }
            }
        }
        fun start() {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); m = ChatListModel(h.graph, scope); top = true; on = emptyList()
            m.askOthers(true); m.refresh(withHealth = false)
        }
        fun end() = scope.cancel()

        fun dated(): List<ChatRow> = m.rows(h.graph.agents.value).filter { !it.session.pinned }
        private fun key(c: ChatRow) = c.key
        fun see(at: Int) {
            val l = dated().map(::key); val from = at.coerceIn(0, maxOf(0, l.size - rows))
            top = from == 0; on = l.drop(from).take(rows); m.look(on, top)
        }
        /** The list keeps its place by the first chat on screen that is still there. */
        fun stays() { val l = dated().map(::key); see(if (top) 0 else on.map { l.indexOf(it) }.firstOrNull { it >= 0 } ?: 0) }

        /** Runs until nothing goes on any more, or [ms] of the phone's time have passed; the screen is looked at all the while. */
        fun run(what: String, ms: Long? = null, insertsAllowed: Boolean = false) {
            told += "$what | top $top on ${on.take(2)} | " + mine.joinToString(" ") { g -> (if (g.down) "down " else "") + (if (g.hangs) "hangs " else "") + (if (g.olderFail) "no older " else "") + if (g.othersFail) "no others" else "" }
            val children = scope.coroutineContext[Job]!!; var passed = 0L; val until = System.currentTimeMillis() + 60_000; var last: List<String>? = null; var quiet = 0
            while (true) {
                quiet = if (asked.get() == 0) quiet + 1 else 0; val step = if (quiet > 0) 100L else 0L
                ShadowLooper.idleMainLooper(step, TimeUnit.MILLISECONDS); passed += step
                val now = dated().map(::key); if (now != last) { look(what, now, insertsAllowed); last = now }
                if (if (ms != null) passed > ms && quiet > 5 && !m.loadingMore else quiet > 0 && children.children.count() <= 2) break
                assertTrue("$what: it never ends", System.currentTimeMillis() < until)
                Thread.sleep(0, 200_000)
            }
            told[told.lastIndex] += " -> ${last!!.size} rows, end ${m.end}, failed ${m.loadMoreFailed()}"
        }
        private fun look(what: String, now: List<String>, insertsAllowed: Boolean) {
            val have = now.toHashSet()
            val still = on.filter { it !in changed && it.replace("/", "/copy-") !in have }; val gone = still.filter { it !in have } // its copy stands for both
            if (top) { assertTrue("$what, at the top: $gone went for nothing", gone.isEmpty() || now.size >= on.size); return }
            assertTrue("$what: $gone went from the screen", gone.isEmpty())
            if (still.size > 1 && !insertsAllowed) {
                val between = now.subList(now.indexOf(still.first()), now.indexOf(still.last()) + 1).filter { it !in on && it !in changed }
                assertTrue("$what: $between came in between what is on screen", between.isEmpty())
            }
        }

        /** What the list has to hold of [g] in the end: its own, and those from elsewhere no copy stands for. */
        fun truth(g: Agent): Set<String> {
            val copies = g.chats.filter { it.from != null }.groupBy { it.from }
            return g.chats.filter { c -> !c.pinned || c.source != "api_server" }.filter { c -> c.source == "api_server" || ChatSource.isOther(c.source) && copies[c.id].orEmpty().let { l -> l.isEmpty() || l.none { c.at <= it.began } } }.mapTo(HashSet()) { chatKey(g.id, it.id) }
        }
        fun toTheEnd(what: String) { var n = 0; while (m.end != null) { assertTrue("$what: no end", n++ < 60); see(Int.MAX_VALUE); m.loadMore(); run(what, if (mine.any { it.hangs }) 300 else null) } }

        fun use() {
            val g = mine.random(r)
            synchronized(g) {
                val c = g.chats.filter { it.from == null }.randomOrNull(r)
                when (r.nextInt(3)) {
                    0 -> g.chats += Chat("new-${ids++}", listOf("api_server", "telegram", "cron").random(r), ++clock, pinned = false).also { changed += chatKey(g.id, it.id) }
                    1 -> c?.let { g.chats -= it; changed += chatKey(g.id, it.id); g.chats.filter { x -> x.from == it.id }.forEach { x -> changed += chatKey(g.id, x.id) } }
                    else -> c?.let { it.at = ++clock; changed += chatKey(g.id, it.id) }
                }
            }
        }
        fun step() {
            when (r.nextInt(14)) {
                0, 1 -> { m.refresh(withHealth = false); run("a return") }
                2 -> { see(0); m.refresh(withHealth = false, fresh = true); run("a pull") }
                3, 4 -> { see(r.nextInt(0, 90)); run("scrolled") }
                5, 6 -> { see(Int.MAX_VALUE); m.loadMore(); run("more") }
                7 -> { see(Int.MAX_VALUE); m.loadMore(userAsked = true); run("asked for", insertsAllowed = true) }
                8 -> { val g = mine.random(r); if (g.fine) { trouble = true; when (r.nextInt(3)) { 0 -> g.down = true; 1 -> g.olderFail = true; else -> g.othersFail = true } } else g.well() }
                9 -> hangs(anew = false)
                10 -> hangs(anew = true)
                11 -> { m.filter = if (m.filter == null) mine.random(r).id else null; top = true; on = emptyList(); run("filter"); see(0) }
                else -> use()
            }
            if (!trouble) assertFalse("nothing ever failed", m.loadMoreFailed())
            stays()
        }
        /** One takes its time: after 2 seconds nothing of the others waits for what the phone only had saved of it. */
        private fun hangs(anew: Boolean) {
            val g = mine.random(r); val was = trouble; g.well(); g.hangs = true
            if (anew) { end(); runBlocking { withContext(h.graph.cacheIo) { } }; m.filter = null; start() } else m.refresh(withHealth = false)
            run("${g.id} hangs", 2_500)
            if (anew) {
                stays(); if (!was) assertFalse("it only takes long", m.loadMoreFailed())
                toTheEnd("the others go on")
                if (r.nextBoolean()) for (o in mine) if (o.fine && ids == 0 && changed.isEmpty()) { val have = dated().mapTo(HashSet(), ::key); assertEquals("all of who answers", emptySet<String>(), truth(o) - have) }
            }
            if (r.nextInt(3) == 0) { trouble = true; g.down = true }
            g.hangs = false; run("${g.id} answers")
        }
        fun all() {
            start(); run("start"); see(0)
            repeat(14) { step() }
            // All is well again: at the top, read once more, it is right down to the end, and says that nothing is missing.
            mine.forEach { it.well() }; m.filter = null; see(0); m.refresh(withHealth = false); run("well again"); see(0); run("at the top"); m.refresh(withHealth = false, fresh = true); run("read anew"); see(0); run("at the top")
            assertFalse("nothing is missing", m.loadMoreFailed())
            changed.clear(); toTheEnd("to the end")
            val there = dated().map(::key); assertEquals("each once", there.size, there.toSet().size)
            assertEquals("missing", emptySet<String>(), mine.flatMap { truth(it) }.toSet() - there.toSet()); assertEquals("too many", emptySet<String>(), there.toSet() - mine.flatMap { truth(it) }.toSet())
        }
    }

    private fun tried(seeds: IntRange) {
        val http = HermesClient.defaultHttp().newBuilder().addInterceptor { answer(it.request()) }.build()
        val h = UiHarness("A" to servers[0], "B" to servers[1], "C" to servers[2], http = http)
        val until = System.currentTimeMillis() + 10_000; while (h.graph.agents.value.size < 3 && System.currentTimeMillis() < until) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
        val wrong = seeds.mapNotNull { seed ->
            runBlocking { withContext(h.graph.cacheIo) { h.graph.agents.value.forEach { h.graph.cache.putSessions(it.id, emptyList()); h.graph.cache.putOthers(it.id, SavedOthers()) } } }
            val w = World(h, seed); agents = w.mine
            try { w.all(); null } catch (e: Throwable) { "seed $seed: ${e.message?.take(300)}\n" + w.told.takeLast(5).joinToString("\n") { "    " + it.take(400) } } finally {
                w.mine.forEach { it.hangs = false }; w.end(); while (asked.get() > 0) Thread.sleep(1)
            }
        }
        if (wrong.isNotEmpty()) throw AssertionError("${wrong.size} of ${seeds.count()} went wrong:\n" + wrong.take(8).joinToString("\n"))
    }
    @Test fun manyMadeUpAgents() = tried(0 until 120)
}
