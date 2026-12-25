package app.talaria.helpers

import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.MessageDto
import app.talaria.api.SessionDto
import app.talaria.data.chatKey
import app.talaria.history.FoundHelper
import app.talaria.history.HelperRows
import app.talaria.history.SentOff
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** #222: how a helper is, as far as the agent can say. Never more than it can: a helper that ended normally may have reported that the work failed. */
enum class HelperState {
    /** Its record is open, its report isn't in the chat, and the agent says that helpers are at work. */
    Working,
    /** One of those isn't so, or nothing new came from it for [HelperWatch.QUIET_MS]. */
    Silent,
    /** Open for ever: the agent restarted while it worked. */
    Restarted,
    Finished,
    Unfinished,
}

data class Helper(
    val id: String, /** The step that sent it ([SentOff.id]), and which of that step's helpers it is. */ val step: String, val nth: Int, val task: String,
    val startedAtMs: Long?, val endedAtMs: Long?, val lastSignMs: Long?, val messages: Int?, val state: HelperState,
) {
    val over: Boolean get() = state == HelperState.Restarted || state == HelperState.Finished || state == HelperState.Unfinished
    /** When nothing more came from it. */
    val overAtMs: Long? get() = if (!over) null else endedAtMs ?: lastSignMs ?: startedAtMs
}

/** What the last look at a chat's helpers found, at [atMs]. [old]: since then the agent hasn't answered. */
data class Helpers(val all: List<Helper> = emptyList(), val atMs: Long = 0, val old: Boolean = false) {
    val working: List<Helper> get() = all.filter { it.state == HelperState.Working }
    fun of(step: String): List<Helper> = all.filter { it.step == step }

    /** When the last of a step's helpers ended; null: one is still open, or wasn't found. */
    fun overAt(s: SentOff): Long? = of(s.id).takeIf { l -> l.isNotEmpty() && l.size >= s.count && l.all { it.over } }?.maxOf { it.overAtMs ?: 0 }

    /** Whether another look can tell more. [open]: the steps whose report isn't in the chat. */
    fun goesOn(open: List<SentOff>, nowMs: Long): Boolean = all.any { !it.over } || open.any { s ->
        if (of(s.id).isEmpty()) s.sentAt != null && nowMs - (s.sentAt * 1000).toLong() < NEW_MS // it may not be in the list yet
        else overAt(s).let { it != null && nowMs - it < LATE_MS }
    }

    companion object {
        const val NEW_MS = 60_000L
        /** Hermes puts a report in the chat within four minutes, or never (it was busy all that time): then it is fetched from the helper. */
        const val LATE_MS = 5 * 60_000L
    }
}

/**
 * #222: looks at the helpers of a chat, when it is told to ([look]): the agent sends no word when one begins or ends. One look at a
 * time for each agent. Nothing here has a timer, and nothing is kept on the phone.
 */
class HelperWatch(private val clients: (String) -> HermesClient?, @Volatile internal var now: () -> Long = System::currentTimeMillis) {
    private class Chat {
        val seen = MutableStateFlow(Helpers())
        /** The steps looked at so far: what they sent stays in the list once they are over. */
        val steps = LinkedHashMap<String, SentOff>()
        /** How a helper ended: its last row. It doesn't change. */
        val last = HashMap<String, MessageDto?>()
        /** Those cut off by a restart, with their last sign of life then. */
        val restarted = HashMap<String, Double?>()
        var askedMs: Long? = null
        /** Whether the agent has helpers at work; null: it didn't say. And how often in a row it had none. */
        var active: Int? = null
        var idle = 0
        /** Every helper found, by its chat, and its step: never forgotten, however many newer ones the agent has. */
        val found = LinkedHashMap<String, SessionDto>()
        val whose = HashMap<String, String>()
        val gone = HashSet<String>()
        /** The steps whose helpers were looked for further back. */
        val wide = HashSet<String>()
    }
    private val chats = ConcurrentHashMap<String, Chat>()
    private val turns = ConcurrentHashMap<String, Mutex>()
    private fun chat(agentId: String, sessionId: String) = chats.getOrPut(chatKey(agentId, sessionId)) { Chat() }

    fun seen(agentId: String, sessionId: String): StateFlow<Helpers> = chat(agentId, sessionId).seen
    /** The chat (or all of an agent's) is gone. */
    fun forget(prefix: String) { chats.keys.removeAll { it == prefix || prefix.endsWith("/") && it.startsWith(prefix) } }
    /** The last words of a helper that ended, whole. */
    fun lastRow(agentId: String, sessionId: String, helper: String): MessageDto? = chat(agentId, sessionId).last[helper]

    /**
     * Looks once at what became of [steps]. [ended]: the steps whose report is in the chat. [liveSince]: a task at work now, begun
     * then, has sent helpers off, and its step isn't in the chat's history yet. False: the agent didn't answer; what was found before stays.
     */
    suspend fun look(agentId: String, sessionId: String, steps: List<SentOff>, ended: Set<String>, liveSince: Double? = null): Boolean {
        val client = clients(agentId) ?: return false
        val c = chat(agentId, sessionId)
        return alone(agentId) {
            try { c.look(client, sessionId, steps, ended, liveSince); true }
            catch (_: ApiException) { c.seen.update { it.copy(old = true) }; false }
        }
    }

    /** One look at a time for each agent, also for the one with the app closed ([OpenHelpers]). */
    internal suspend fun <R> alone(agentId: String, look: suspend () -> R): R = turns.getOrPut(agentId) { Mutex() }.withLock { look() }

    private suspend fun Chat.look(client: HermesClient, sessionId: String, asked: List<SentOff>, ended: Set<String>, liveSince: Double?) {
        // Of a step whose row is no longer in the chat the phone knows no words: those it had stay.
        for (s in asked) { steps[s.id] = if (s.goals.any { it.isNotBlank() }) s else s.copy(goals = steps[s.id]?.goals ?: s.goals); s.helpers.forEach { whose.putIfAbsent(it, s.id) } }
        val over = steps.values.filter { it.over(ended) }.mapTo(HashSet()) { it.id }
        var kids = client.helpers(PAGE)
        find(kids, sessionId, liveSince)
        // Sent long ago, or many since: further back, once for each step.
        val short = asked.filter { s -> s.id !in over && s.id !in wide && whose.values.count { it == s.id } < s.count }
        if (kids.size >= PAGE && short.isNotEmpty()) { kids = client.helpers(FURTHER_BACK); find(kids, sessionId, liveSince); short.forEach { wide += it.id } }
        refresh(client, kids, over)
        var mine = find(kids, sessionId, liveSince)
        fun open() = mine.filter { it.session.ended_at == null && it.step !in over && !cutOff(it.session) }
        if (open().isEmpty()) idle = 0
        else if (idle > 0 || askedMs.let { it == null || now() - it >= HEALTH_MS }) {
            active = try { client.healthDetailed().activeDelegations } catch (e: ApiException) { if (e.kind == ApiException.Kind.NotFound) null else throw e }
            askedMs = now(); idle = if (active == 0) idle + 1 else 0
            // The last of them may have ended between the two answers.
            if (idle == 1) { kids = client.helpers(PAGE); find(kids, sessionId, liveSince); refresh(client, kids, over); mine = find(kids, sessionId, liveSince) }
        }
        for (h in mine) if (h.session.ended_at != null && h.session.id !in last) last[h.session.id] = client.messages(h.session.id, 1).data.lastOrNull()
        if (idle >= 2) open().forEach { restarted[it.session.id] = it.session.last_active }
        seen.value = Helpers(mine.map { h -> read(h, h.step in over) }, now())
    }

    /** This chat's helpers: those [found] before and those among [kids]. */
    private fun Chat.find(kids: List<SessionDto>, sessionId: String, liveSince: Double?): List<FoundHelper> {
        val all = LinkedHashMap(found); kids.forEach { all[it.id] = it.keepingPreview(found[it.id]) }
        val mine = HelperRows.match(all.values.toList(), sessionId, steps.values.toList(), whose)
        mine.forEach { whose[it.session.id] = it.step }
        val known = mine.mapTo(HashSet()) { it.session.id }
        // The agent's clock may be a little behind the phone's, by which the task began: not those that were over by then.
        fun sentSince(s: SessionDto, t: Double) = (s.started_at ?: 0.0).let { it >= t || it >= t - CLOCKS_S && (s.ended_at ?: t) >= t }
        val live = if (liveSince == null) emptyList() else all.values.filter { it.parent_session_id == sessionId && it.id !in known && sentSince(it, liveSince) }
            .sortedBy { it.started_at }.mapIndexed { i, s -> FoundHelper(s, LIVE, i, HelperRows.task(s)) }
        return (mine + live).onEach { found[it.session.id] = it.session }
    }

    /** The list has only the agent's newest: those found before that are still open, and aren't in it, are asked for one by one. */
    private suspend fun Chat.refresh(client: HermesClient, kids: List<SessionDto>, over: Set<String>) {
        val listed = kids.mapTo(HashSet()) { it.id }
        for (id in (found.keys + whose.keys).toList()) {
            val was = found[id]
            if (id in listed || id in gone || whose[id].let { it != null && it in over } || was?.ended_at != null || was != null && cutOff(was)) continue
            try {
                val now = client.helper(id).keepingPreview(was)
                // Asked for alone it doesn't say when it last did something: its last row does.
                found[id] = if (now.last_active != null) now else if (was?.last_active != null && now.ended_at == null && now.message_count == was.message_count) now.copy(last_active = was.last_active)
                    else client.messages(id, 1).data.lastOrNull().let { row -> if (now.ended_at != null) last[id] = row; now.copy(last_active = row?.timestamp ?: was?.last_active) }
            } catch (e: ApiException) { if (e.kind != ApiException.Kind.NotFound) throw e; gone += id; found -= id; whose -= id } // deleted on the agent
        }
    }

    /** Found to have been cut off, and nothing has come from it since (the agent's clock can be told a second or two differently from one answer to the next). */
    private fun Chat.cutOff(s: SessionDto) = s.id in restarted && (s.last_active ?: 0.0) - (restarted[s.id] ?: 0.0) < 5

    private fun Chat.read(h: FoundHelper, reported: Boolean): Helper {
        val s = h.session
        val sign = s.last_active ?: s.started_at
        val state = when {
            s.ended_at != null -> if (last[s.id]?.let(HelperRows::finished) == true) HelperState.Finished else HelperState.Unfinished
            // Its record stays open after the report only if the agent was cut off, and said so in the chat.
            reported || cutOff(s) -> HelperState.Restarted
            idle == 0 && (active ?: 0) > 0 && sign != null && now() - (sign * 1000).toLong() < QUIET_MS -> HelperState.Working
            else -> HelperState.Silent
        }
        fun ms(t: Double?) = t?.let { (it * 1000).toLong() }
        return Helper(s.id, h.step, h.nth, h.task, ms(s.started_at), ms(s.ended_at), ms(sign), s.message_count, state)
    }

    companion object {
        /** While they are looked at: how often, and while one's steps are. */
        const val EVERY_MS = 10_000L
        const val STEPS_EVERY_MS = 3_000L
        /** How often the agent is asked whether any helper is at work: every third look. */
        const val HEALTH_MS = 3 * EVERY_MS - 1_000
        const val QUIET_MS = 30 * 60_000L
        private const val PAGE = 30
        private const val FURTHER_BACK = 200
        /** The agent's clock is only corrected from this much on ([HermesClient]). */
        private const val CLOCKS_S = 30.0
        /** The step of a task still at work: its name isn't known yet. */
        const val LIVE = "live"
    }
}
