package app.talaria.helpers

import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.MessageDto
import app.talaria.data.AppStore
import app.talaria.data.chatKey
import app.talaria.history.HelperRows
import app.talaria.history.SentOff
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

/** #222: a step whose helpers may still be at work, as the phone keeps it while the app is closed: names and times, never what they were asked or said. */
@Serializable
data class OpenStep(
    val agent: String, val chat: String, /** `delegation_id` */ val id: String, val count: Int = 1,
    val calledAt: Double? = null, val sentAt: Double? = null,
    /** Its helpers' chats; [over]: those that ended; [messages]: how long each was at the last look. */
    val helpers: List<String> = emptyList(), val over: Set<String> = emptySet(), val messages: Map<String, Int> = emptyMap(),
    /** The last sign of life of any of them. */
    val signMs: Long = 0,
    /** Since when the agent says that no helper is at work, though one of these is open. */
    val idleMs: Long? = null,
    /** How often in a row the agent didn't answer. */
    val missed: Int = 0,
    /** Its notice is being posted: closed by Android at that moment, the phone's own list tells whether it was. */
    val telling: Boolean = false,
    /** The names its report comes under, if more than its own ([SentOff.units]). */
    val units: List<String> = emptyList(),
    /** Its helpers were looked for further back: once. */
    val wide: Boolean = false,
    /** What became of it was on screen. */
    val read: Boolean = false,
) {
    val key: String get() = "$agent/$id"
    /** As the chat's own row said it, but for what they were asked: that isn't kept. */
    val sent: SentOff get() = SentOff(id, units.ifEmpty { listOf(id) }, List(count) { "" }, calledAt, sentAt, helpers, count)
}

/**
 * What is saved. [told]: the steps whose end the owner knows ("agent/delegation_id"), the newest last: never said again. [past]: those
 * of them whose report isn't in their chat, as far as the phone knows: Hermes may have dropped it, and may have summarised the step's own row away.
 */
@Serializable
data class HelperBook(val open: List<OpenStep> = emptyList(), val told: List<String> = emptyList(), val past: List<OpenStep> = emptyList()) {
    fun without(gone: (OpenStep) -> Boolean) = copy(open = open.filterNot(gone), past = past.filterNot(gone))
    fun of(agent: String, chat: String): List<OpenStep> = (past + open).filter { it.agent == agent && it.chat == chat }
}

enum class StepEnd { Reported, Unfinished, /** The agent restarted. */ Stopped, /** Nothing heard for a day: no longer looked at. */ NoNews }

/**
 * #222: the helpers still at work when the app is closed. Now and then ([app.talaria.notify.HelperJob]) their agents are asked, and the end of
 * each step is said once, ever: it counts as said when its notice was posted, or its report was on screen. While the app is open nothing is
 * asked here: the chat itself shows how they are ([HelperWatch]).
 */
class OpenHelpers(
    private val store: AppStore, private val scope: CoroutineScope, private val clients: (String) -> HermesClient?, private val watch: HelperWatch,
    private val away: () -> Boolean,
    private val isUp: (OpenStep) -> Boolean,
    /** Marks the chat unread and posts the notice, if the owner wants one. The words: what the helpers said. */
    private val tell: suspend (OpenStep, StepEnd, String?) -> Unit,
) {
    private val _book = MutableStateFlow(HelperBook())
    /** Changed only once it is saved. */
    val saved: StateFlow<HelperBook> get() = _book
    private var book: HelperBook
        get() = _book.value
        set(b) { _book.value = b }
    private val ready = CompletableDeferred<Unit>()
    private val writing = Mutex()
    private val gone = ConcurrentHashMap.newKeySet<String>()
    /** Those seen or said since the app started, also if that couldn't be saved. */
    private val known = ConcurrentHashMap.newKeySet<String>()
    private val _any = MutableStateFlow<Boolean?>(null)
    /** Whether there is anything to look at; null: not read yet. */
    val any: StateFlow<Boolean?> get() = _any
    internal val open: List<OpenStep> get() = book.open
    private fun isGone(s: OpenStep) = chatKey(s.agent, s.chat) in gone || "${s.agent}/" in gone

    init { scope.launch { book = AppStore.untilRead { store.helperBook() }.without(::isGone); _any.value = open.isNotEmpty(); ready.complete(Unit) } }

    /** False: the phone's storage is full, and all is as it was. */
    private suspend fun change(how: (HelperBook) -> HelperBook): Boolean {
        ready.await()
        return writing.withLock { withContext(NonCancellable) {
            val next = how(book).without(::isGone).let { it.copy(told = it.told.takeLast(TOLD), past = it.past.takeLast(PAST)) }
            if (next != book) { try { store.setHelperBook(next) } catch (_: java.io.IOException) { return@withContext false }; book = next; _any.value = next.open.isNotEmpty() }
            true
        } }
    }
    private suspend fun put(s: OpenStep) = change { b -> b.copy(open = b.open.map { if (it.key == s.key) s else it }) }
    /** The end of these is known. [forget]: nothing more can come of them that the chat hasn't. [all]: how many helpers there turned out to be. */
    private suspend fun over(keys: Set<String>, forget: Boolean = false, all: Int? = null) = change { closed(it, keys, forget = forget, all = all) }
    private fun closed(b: HelperBook, keys: Set<String>, read: Boolean = false, forget: Boolean = false, all: Int? = null): HelperBook {
        if (keys.isEmpty()) return b
        val these = (b.open + b.past).filter { it.key in keys }.distinctBy { it.key }.map { it.copy(telling = false, read = read || it.read, count = all ?: it.count) }
        return HelperBook(b.open.filterNot { it.key in keys }, b.told.filterNot { it in keys } + keys, b.past.filterNot { it.key in keys } + if (forget) emptyList() else these)
    }

    /** Steps of a chat whose report isn't in it. [found]: what a look at the chat found of them. */
    fun note(agentId: String, chat: String, steps: List<SentOff>, found: Helpers = Helpers()) { if (steps.isNotEmpty()) scope.launch { change { b -> noted(b, agentId, chat, steps, found) } } }

    private fun noted(b: HelperBook, agentId: String, chat: String, steps: List<SentOff>, found: Helpers): HelperBook {
        var out = b
        for (s in steps) {
            val key = "$agentId/${s.id}"; val sent = ((s.sentAt ?: continue) * 1000).toLong()
            if (key in b.told) continue
            val was = out.open.firstOrNull { it.key == key }
            if (was == null && watch.now() - sent > GIVE_UP_MS) continue // too old to wait for
            val theirs = found.of(s.id)
            val now = (was ?: OpenStep(agentId, chat, s.id, s.count, s.calledAt, s.sentAt, signMs = sent, units = s.units.takeIf { it != listOf(s.id) }.orEmpty())).let { o ->
                if (theirs.isEmpty()) o else o.copy(helpers = theirs.map { it.id }, messages = o.messages + theirs.mapNotNull { h -> h.messages?.let { h.id to it } }, signMs = maxOf(o.signMs, theirs.maxOf { it.lastSignMs ?: 0 }))
            }
            if (key in known) { out = HelperBook(out.open.filterNot { it.key == key }, out.told + key, out.past.filterNot { it.key == key } + now.copy(read = true)); continue }
            // Looked at every few seconds: saved only for what matters later.
            if (was == null) out = out.copy(open = out.open + now)
            else if (now.helpers != was.helpers || now.signMs - was.signMs > SIGN_MS) out = out.copy(open = out.open.map { if (it.key == key) now else it })
        }
        return out
    }

    /**
     * A task has ended, and these of its chat's steps are open: which chats their helpers have is asked once, while the phone still follows
     * the agent. [since]: it sent more off ([sent] in all) than its newest rows show, or those couldn't be read: read once more, back to when it began.
     */
    fun ended(agentId: String, chat: String, newest: List<SentOff>, since: Double? = null, sent: Int = 0) {
        if (newest.isEmpty() && since == null) return
        scope.launch {
            val client = clients(agentId)
            val steps = if (since == null || client == null) newest else (try { sentSince(client, chat, since, sent) } catch (_: ApiException) { emptyList() }).let { all -> all + newest.filter { n -> all.none { it.id == n.id } } }
            if (steps.isEmpty()) return@launch
            change { b -> noted(b, agentId, chat, steps, Helpers()) }
            if (client == null) return@launch
            try { watch.alone(agentId) { for (s in open.filter { it.agent == agentId && it.chat == chat && it.helpers.isEmpty() }) find(client, s, steps).let { if (it != s) put(it) } } } catch (_: ApiException) { } // asked again with the first look
        }
    }

    /**
     * The open steps in the chat's rows since then, or as soon as [want] of them are found, however many rows that are, within reason. Also
     * among those Hermes has summarised away: a chat can be shortened while its task still works. Small: long results of steps come cut, but
     * never that of a step that sent helpers off.
     */
    private suspend fun sentSince(client: HermesClient, chat: String, since: Double, want: Int): List<SentOff> {
        var rows = emptyList<MessageDto>(); var read = 0
        do {
            val page = client.messages(chat, ROWS, read, includeCompacted = true, toolPreviewChars = SHORT).data; val seen = rows.mapTo(HashSet()) { it.key }
            // Called through Hermes's tool that calls others, it is cut like any.
            rows = page.filter { it.key !in seen }.map { m -> if (m.role == "tool" && m.content_truncated && "\"dispatched\"" in m.text) m.copy(content = client.message(chat, m.key).content) else m } + rows
            read += page.size
        } while (page.size >= ROWS && read < MOST_ROWS && (page.first().timestamp ?: 0.0) >= since && HelperRows.sent(rows).count { (it.sentAt ?: 0.0) >= since } < want)
        val ended = HelperRows.ended(rows); return HelperRows.sent(rows).filterNot { it.over(ended) }.distinctBy { it.id }
    }

    private val lookedBack = ConcurrentHashMap.newKeySet<String>()
    /**
     * A chat that Hermes has shortened is opened, and [steps] are those its rows still have. If the agent has a helper of the last day that
     * belongs to none of them, nor to one kept here (its task ended while nobody followed it), its step is looked for among the summarised rows: once.
     */
    suspend fun lookBack(agentId: String, chat: String, steps: List<SentOff>) {
        ready.await()
        val client = clients(agentId) ?: return
        try { watch.alone(agentId) {
            val kept = book.of(agentId, chat); val day = (watch.now() - GIVE_UP_MS) / 1000.0
            val kids = client.helpers(PAGE).filter { it.parent_session_id == chat && (it.started_at ?: 0.0) > day }
            val theirs = kept.flatMap { it.helpers } + HelperRows.match(kids, chat, steps + kept.map { it.sent }).map { it.session.id }
            val lost = kids.filter { it.id !in theirs && "$agentId/${it.id}" !in lookedBack }
            if (lost.isNotEmpty()) {
                val found = sentSince(client, chat, lost.minOf { it.started_at ?: 0.0 } - 30, Int.MAX_VALUE)
                if (change { b -> noted(b, agentId, chat, found, Helpers()) }) lost.forEach { lookedBack += "$agentId/${it.id}" } // not saved: looked for again
            }
        } } catch (_: ApiException) { } // looked for when the chat is opened again
    }

    /**
     * On screen, with the app unlocked: nothing is left to say. [ended]: the names of the reports the chat has ([HelperRows.ended]), also
     * when the step's own row is no longer there; [late]: the steps whose end only the phone shows ([LateReports]).
     */
    fun seen(agentId: String, ended: Set<String>, late: Set<String> = emptySet()) {
        (ended + late).forEach { known += "$agentId/$it" }
        // Looked up in the same breath as it is changed: a step may just be being noted.
        scope.launch { change { b ->
            val (there, others) = (b.open + b.past).filter { it.agent == agentId }.partition { it.sent.over(ended) }
            val gone = there.mapTo(HashSet()) { it.key }; known += gone
            closed(closed(b, gone, forget = true), others.filter { it.id in late && !it.read }.mapTo(HashSet()) { it.key }, read = true)
        } }
    }

    /** Whether the end of [step] is still news: nobody has seen it in the chat. */
    fun isNews(agentId: String, step: String) = (book.open + book.past).any { it.agent == agentId && it.id == step && !it.read }

    fun drop(chat: String) { gone += chat; scope.launch { change { it } } }
    /** [remove] drops the saved ones with the agent; only once it has are they forgotten here. Nothing is written meanwhile. */
    suspend fun forgetAgent(id: String, remove: suspend () -> Unit) = writing.withLock { remove(); gone += "$id/"; book = book.without(::isGone); _any.value = open.isNotEmpty() }

    /** One look at all of them. Each agent on its own: a slow one keeps nobody waiting. */
    suspend fun check() {
        ready.await()
        coroutineScope { for (a in open.map { it.agent }.distinct()) launch { withTimeoutOrNull(AGENT_MS) { watch.alone(a) { check(a) } } } }
    }

    private suspend fun check(agentId: String) {
        val client = clients(agentId) ?: return
        var active: Int? = null; var asked = false
        for (key in open.filter { it.agent == agentId }.map { it.key }) {
            val was = open.firstOrNull { it.key == key } ?: continue
            if (!away()) return
            if (key in known || was.telling && isUp(was)) { over(setOf(key)); continue }
            try {
                var s = look(client, find(client, was)) ?: run { over(setOf(key), forget = true); null } ?: continue // deleted on the agent
                var end = if (s.helpers.size >= s.count && s.over.containsAll(s.helpers)) StepEnd.Reported else null
                if (end == null) {
                    if (!asked) { active = try { client.healthDetailed().activeDelegations } catch (e: ApiException) { if (e.kind == ApiException.Kind.NotFound) null else throw e }; asked = true }
                    val idle = s.idleMs; val now = watch.now()
                    if (active != 0) s = s.copy(idleMs = null)
                    else if (s.helpers.isNotEmpty() && s.over.containsAll(s.helpers)) end = StepEnd.Reported // the others never began
                    // The last of them may have ended between the two answers: the next look tells.
                    else if (idle == null || now < idle) s = s.copy(idleMs = now)
                    else if (now - idle >= IDLE_MS) { if (s.helpers.isNotEmpty()) end = StepEnd.Stopped else { over(setOf(key), forget = true); continue } } // none was ever found, and none is at work: nothing is known to say
                    if (end == null && now - s.signMs > GIVE_UP_MS) end = StepEnd.NoNews
                }
                if (end == null) { put(s); continue }
                var words: String? = null
                if (end == StepEnd.Reported) {
                    val last = s.helpers.associateWith { client.messages(it, 1).data.lastOrNull() }
                    if (last.values.all { it != null && HelperRows.finished(it) }) words = said(s, last) else end = StepEnd.Unfinished
                }
                say(s, end, words)
            } catch (_: ApiException) {
                // It doesn't answer: the others aren't asked for either. Only when that lasts is a day without news the end of it.
                for (o in open.filter { it.agent == agentId }) if (o.missed >= MISSED && watch.now() - o.signMs > GIVE_UP_MS) say(o, StepEnd.NoNews, null) else put(o.copy(missed = o.missed + 1))
                return
            }
        }
    }

    /** With the chats of its helpers, if they weren't known. [asked]: what they were asked, while that is known: steps sent off in the same moment are told apart by it. */
    private suspend fun find(client: HermesClient, s: OpenStep, asked: List<SentOff> = emptyList()): OpenStep {
        if (s.helpers.size >= s.count) return s
        val others = open.filter { it.agent == s.agent && it.chat == s.chat && it.key != s.key }
        val near = (listOf(s) + others.filter { it.helpers.size < it.count }).map { o -> asked.firstOrNull { it.id == o.id } ?: o.sent }
        val theirs = (others + book.past.filter { it.agent == s.agent && it.chat == s.chat && it.key != s.key }).flatMapTo(HashSet()) { it.helpers }
        var found = s.helpers
        suspend fun more(limit: Int): Int {
            val kids = client.helpers(limit)
            val of = HelperRows.match(kids.filterNot { it.id in theirs }, s.chat, near, s.helpers.associateWith { s.id }).filter { it.step == s.id }.map { it.session.id }
            // Never more than it sent: one too many is the next step's. And none that was found is given up.
            found = (if (of.containsAll(found)) of else (found + of).distinct()).take(s.count)
            return kids.size
        }
        val full = more(PAGE) >= PAGE
        if (found.size < s.count && !s.wide && full) more(FURTHER_BACK)
        return s.copy(helpers = found, wide = s.wide || found.size < s.count)
    }

    /** Null: they are gone from the agent. */
    private suspend fun look(client: HermesClient, was: OpenStep): OpenStep? {
        var s = was.copy(missed = 0)
        for (h in was.helpers) if (h !in s.over) {
            val now = try { client.helper(h) } catch (e: ApiException) {
                if (e.kind != ApiException.Kind.NotFound) throw e
                s = s.copy(helpers = s.helpers - h, count = s.count - 1); if (s.helpers.isEmpty()) return null
                continue
            }
            if (now.ended_at != null) s = s.copy(over = s.over + h)
            else now.message_count?.let { n -> if (n != s.messages[h]) s = s.copy(messages = s.messages + (h to n), signMs = watch.now()) }
        }
        return s
    }

    private fun said(s: OpenStep, last: Map<String, MessageDto?>): String =
        LateReports.words(s.helpers.mapIndexed { i, h -> Helper(h, s.id, i, "", null, null, null, null, HelperState.Finished) }) { last[it] }

    /** Once: written down first, then posted, then counted as said. If that can't be written, it is said another time. */
    private suspend fun say(s: OpenStep, end: StepEnd, words: String?) = withContext(NonCancellable) {
        if (!away() || s.key in known || open.none { it.key == s.key } || !put(s.copy(telling = true))) return@withContext
        tell(s, end, words)
        known += s.key
        over(setOf(s.key), all = s.helpers.size.takeIf { end == StepEnd.Reported || end == StepEnd.Unfinished })
    }

    companion object {
        const val GIVE_UP_MS = 24 * 60 * 60_000L
        /** The agent has to say twice, this far apart, that no helper is at work. */
        const val IDLE_MS = 30_000L
        private const val MISSED = 4
        private const val SIGN_MS = 60 * 60_000L
        private const val AGENT_MS = 2 * 60_000L
        private const val TOLD = 300
        private const val PAST = 50
        private const val ROWS = 100
        private const val MOST_ROWS = 1_000
        private const val SHORT = 200
        private const val PAGE = 30
        private const val FURTHER_BACK = 200
    }
}
